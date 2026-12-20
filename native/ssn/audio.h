#pragma once
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <fcntl.h>
#include <unistd.h>
#include "inference.h"

namespace ssn {
static void require(bool ok,const char* msg) {
    if(!ok) throw runtime_error(msg);
}

// Low-pass before decimation. Polyphase windowed sinc, mono s16 -> 16 kHz float.
class Resampler {
    static constexpr int taps=32;
    array<array<float,taps>,256> weights{};
    Floats pending;
    int hz;
    int64_t cursor=0;
public:
    explicit Resampler(int inputRate):hz(inputRate) {
        require(hz>=8000 && hz<=96000,"Unsupported sample rate");
        double ratio=min(1.,double(rate)/hz);
        for(int i=0;i<256;i++) {
            double sum=0;
            for(int k=0;k<taps;k++) {
                double t=k-15-i/256.,a=pi*t*ratio;
                double v=(a==0?1.:sin(a)/a)*(.5+.5*cos(pi*t/16));
                sum+=v;weights[i][k]=v;
            }
            for(float& v:weights[i]) v/=sum;
        }
        pending.resize(15);
    }

    void push(Detector& detector,const int16_t *data,int n,int channels) {
        for(int i=0;i<n;i++) {
            float v=0;
            for(int c=0;c<channels;c++) v+=*data++;
            pending.push_back(v/(channels*32768.f));
        }
        while(cursor/rate+taps<=int64_t(pending.size())) {
            auto& w=weights[cursor%rate*256/rate];
            const float* x=pending.data()+cursor/rate;
            float sum=0;
            for(int k=0;k<taps;k++) sum+=w[k]*x[k];
            detector.pcm.push_back(sum);
            cursor+=hz;
        }
        pending.erase(pending.begin(),pending.begin()+cursor/rate);
        cursor%=rate;
    }
};

inline void decode(Detector& detector,const char* path) {
    using Extractor=unique_ptr<AMediaExtractor,decltype(&AMediaExtractor_delete)>;
    using Codec=unique_ptr<AMediaCodec,decltype(&AMediaCodec_delete)>;
    using Format=unique_ptr<AMediaFormat,decltype(&AMediaFormat_delete)>;
    Extractor src(AMediaExtractor_new(),AMediaExtractor_delete);
    int fd=open(path,O_RDONLY|O_CLOEXEC);
    require(src && fd>=0,"Media source unavailable");
    auto size=lseek(fd,0,SEEK_END);
    auto status=AMediaExtractor_setDataSourceFd(src.get(),fd,0,size);
    close(fd);
    require(status==AMEDIA_OK && AMediaExtractor_getTrackCount(src.get())==1,"Expected DASH audio");
    Format fmt(AMediaExtractor_getTrackFormat(src.get(),0),AMediaFormat_delete);
    const char* mime=nullptr;
    require(fmt && AMediaFormat_getString(fmt.get(),"mime",&mime) && string(mime)=="audio/mp4a-latm","Expected AAC");
    require(AMediaExtractor_selectTrack(src.get(),0)==AMEDIA_OK,"Missing audio track");
    // Never allocate a hardware decoder that could contend with playback.
    Codec codec(AMediaCodec_createCodecByName("c2.android.aac.decoder"),AMediaCodec_delete);
    if(!codec) codec.reset(AMediaCodec_createCodecByName("OMX.google.aac.decoder"));
    require(bool(codec),"No software AAC decoder");
    AMediaFormat_setInt32(fmt.get(),"priority",1);
    require(AMediaCodec_configure(codec.get(),fmt.get(),nullptr,nullptr,0)==AMEDIA_OK &&
        AMediaCodec_start(codec.get())==AMEDIA_OK,"Cannot start AAC decoder");
    bool eos=false;
    int channels=0,hz=0;
    int64_t count=0;
    unique_ptr<Resampler> resampler;
    int idle=0;
    for(int iter=0;;iter++) {
        if(iter%16==0) detector.check();
        require(++idle<500,"Audio timeout");
        if(!eos) {
            ssize_t i=AMediaCodec_dequeueInputBuffer(codec.get(),0);
            if(i>=0) {
                size_t cap=0;
                auto* buf=AMediaCodec_getInputBuffer(codec.get(),i,&cap);
                require(buf && cap,"Missing codec input");
                auto len=AMediaExtractor_readSampleData(src.get(),buf,cap);
                eos=len<0;
                require(eos || size_t(len)<=cap,"Oversized sample");
                auto pts=eos?0:AMediaExtractor_getSampleTime(src.get());
                require(AMediaCodec_queueInputBuffer(codec.get(),i,0,eos?0:len,pts,
                    eos?AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM:0)==AMEDIA_OK,"AAC input failed");
                if(!eos) AMediaExtractor_advance(src.get());
                idle=0;
            }
        }
        AMediaCodecBufferInfo info{};
        ssize_t j=AMediaCodec_dequeueOutputBuffer(codec.get(),&info,5000);
        if(j==AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED || (j>=0 && !resampler)) {
            Format out(AMediaCodec_getOutputFormat(codec.get()),AMediaFormat_delete);
            int32_t c=0,r=0,encoding=2;
            require(out && AMediaFormat_getInt32(out.get(),"channel-count",&c) &&
                AMediaFormat_getInt32(out.get(),"sample-rate",&r),"Invalid PCM");
            AMediaFormat_getInt32(out.get(),"pcm-encoding",&encoding);
            require(c>0 && c<=8 && encoding==2 && (!hz || hz==r),"Unsupported PCM");
            channels=c;hz=r;
            if(!resampler) resampler=make_unique<Resampler>(hz);
        }
        if(j<0) continue;
        idle=0;
        if(info.size>0) {
            size_t cap=0;
            const uint8_t* buf=AMediaCodec_getOutputBuffer(codec.get(),j,&cap);
            require(buf && info.offset>=0 && size_t(info.offset)+info.size<=cap &&
                info.size%(2*channels)==0,"Invalid PCM buffer");
            int n=info.size/(2*channels);
            count+=n;
            require(count<=(detector.duration+4)*hz,"Unexpected audio length");
            resampler->push(detector,reinterpret_cast<const int16_t*>(buf+info.offset),n,channels);
        }
        // Return each AAC output before entering a potentially slow inference
        // or a playback checkpoint that can wait for the foreground player.
        require(AMediaCodec_releaseOutputBuffer(codec.get(),j,false)==AMEDIA_OK,"Cannot release PCM");
        detector.consume();
        if(info.flags&AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) break;
    }
    AMediaCodec_stop(codec.get());
    require(resampler && count>=hz,"Missing PCM");
    int16_t tail[16]{};
    resampler->push(detector,tail,16,1);
}
} // namespace ssn
