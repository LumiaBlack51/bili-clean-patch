// SponsorSkipperNet v1.6, dynamic CPU or static HTP encoder. Keep at most four minutes of embeddings.
#pragma once
#include <onnxruntime_cxx_api.h>
#include <functional>
#include "segments.h"

namespace ssn {
using Check = function<void()>;
struct Detector {
    static constexpr int chunk=30*rate, overlap=2*rate, window=960, stride=720;
    Ort::MemoryInfo cpu=Ort::MemoryInfo::CreateCpu(OrtArenaAllocator,OrtMemTypeDefault);
    Ort::Session& encoder;
    Ort::Session& head;
    const double duration;
    Check check;
    Frontend frontend;
    Floats pcm, features, acoustic;
    int context=0, base=0, written=0;
    Scores scores[2];
    bool htp = false;
    int encodedWindows = 0;
    static constexpr int htpSamples = 34 * rate;

    Detector(Ort::Session& enc,Ort::Session& classifier,double seconds,Check callback):
        encoder(enc),head(classifier),duration(seconds),check(callback) {
        pcm.reserve(chunk+10*rate);
        features.reserve(window*512);
        acoustic.reserve(window*8);
    }
    Ort::Value tensor(Floats& data,int n,int dim) {
        int64_t shape[]={1,n,dim};
        return Ort::Value::CreateTensor<float>(cpu,data.data(),data.size(),shape,dim?3:2);
    }
    void classify(bool final) {
        int n=features.size()/512;
        if(n<=0) return;
        check();
        Floats pos(n*3), mask(n,1);
        double total=max(duration,(base+n)*.25);
        for(int i=0;i<n;i++) {
            double t=(base+i+.5)*.25;
            pos[3*i]=t/total; pos[3*i+1]=min(1.,t/600);
            pos[3*i+2]=min(1.,(total-t)/600);
        }
        const char* inputs[]={"feats","acoustic_feats","pos_feats","mask"};
        const char* outputs[]={"frame_probs","boundary_probs","offset_preds","video_probs"};
        Ort::Value tensors[]={tensor(features,n,512),tensor(acoustic,n,8),tensor(pos,n,3),tensor(mask,n,0)};
        auto result=head.Run(Ort::RunOptions{nullptr},inputs,tensors,4,outputs,4);
        const float *p=result[0].GetTensorData<float>(),*b=result[1].GetTensorData<float>(),
                    *o=result[2].GetTensorData<float>(),*v=result[3].GetTensorData<float>();
        // Overlap by a minute and use the prediction with more context at each seam.
        int until=final?n:(window+stride)/2;
        for(int c=0;c<2;c++) {
            Scores& z=scores[c];
            z.video=max(z.video,v[c]);
            for(int i=written-base;i<until;i++) {
                int j=i*5+c;
                z.p.push_back(p[j]); z.start.push_back(b[2*j]); z.end.push_back(b[2*j+1]);
                z.left.push_back(o[2*j]);z.right.push_back(o[2*j+1]);
            }
        }
        written=base+until;
        if(!final) {
            base+=stride;
            features.erase(features.begin(),features.begin()+stride*512);
            acoustic.erase(acoustic.begin(),acoustic.begin()+stride*8);
        }
    }

    void encode(int samples,int keep) {
        check();
        int frames=1+(samples-400)/160;
        Floats mel(frames*80);
        for(int t=0;t<frames;t++) {
            if(t%512==0) check();
            frontend.frame(pcm.data()+160*t,mel.data()+80*t);
        }
        Floats stacked=Frontend::lfr(mel,frames);
        int32_t len=stacked.size()/560;
        int64_t one=1;
        Ort::Value tensors[]={tensor(stacked,len,560),
            Ort::Value::CreateTensor<int32_t>(cpu,&len,1,&one,1)};
        const char* inputs[]={"speech","speech_lengths"};
        const char* outputs[]={"encoder_out"};
        check();
        if (htp && len!=567) throw runtime_error("Unexpected HTP window");
        auto result=encoder.Run(Ort::RunOptions{nullptr},inputs,tensors,htp?1:2,outputs,1);
        encodedWindows++;
        const auto* data=result[0].GetTensorData<float>();
        if(result[0].GetTensorTypeAndShapeInfo().GetElementCount()!=size_t(len)*512)
            throw runtime_error("Invalid encoder output");
        int idx=0;
        for(int s=context;s<context+keep;s+=step) {
            if(features.size()==window*512) classify(false);
            int e=min(s+step,context+keep);
            while(idx<len && idx*960+480<s) idx++;
            int begin=idx;
            while(idx<len && idx*960+480<e) idx++;
            size_t f=features.size(),a=acoustic.size();
            features.resize(f+512);
            acoustic.resize(a+8);
            if(idx>begin) {
                for(int i=begin;i<idx;i++) for(int k=0;k<512;k++) features[f+k]+=data[i*512+k];
                for(int k=0;k<512;k++) features[f+k]/=(idx-begin);
            } else if(f) copy_n(features.data()+f-512,512,features.data()+f);
            if(e-s>=step/2) {
                Frontend::acoustic(pcm.data()+s,e-s,mel,max(0,s/160-1),
                    min(frames,s/160+24),acoustic.data()+a);
            } else if(a) copy_n(acoustic.data()+a-8,8,acoustic.data()+a);
        }
    }
    // HTP uses a fixed 34-second graph. Keep 30 seconds per call and use real
    // adjacent audio as context. Align the last window to EOF, not zero padding.
    void consumeHtp(bool final) {
        // Count the retained left context towards the 34 s input. Otherwise
        // a valid full window near EOF is shifted off the regular frame grid.
        while (int(pcm.size())-max(0,context-overlap)>=htpSamples) {
            int start=max(0,context-overlap);
            if(start>0) pcm.erase(pcm.begin(),pcm.begin()+start);
            context-=start;
            encode(htpSamples,chunk);
            context+=chunk;
        }
        if(final) {
            const int total=int(pcm.size()), keep=total-context;
            if(total<htpSamples) throw runtime_error("Audio shorter than HTP graph");
            if(keep>0) {
                pcm.erase(pcm.begin(),pcm.begin()+total-htpSamples);
                context=htpSamples-keep;
                encode(htpSamples,keep);
            }
            classify(true);
        }
    }
    void consume(bool final=false) {
        if(htp) {consumeHtp(final);return;}
        while(int(pcm.size())>=context+chunk+6*rate) {
            encode(context+chunk+overlap,chunk);
            pcm.erase(pcm.begin(),pcm.begin()+context+chunk-overlap);
            context=overlap;
        }
        if(final) {
            int n=pcm.size();
            if(n>context && n>=400) encode(n,n-context);
            classify(true);
        }
    }
    vector<int64_t> finish() {
        consume(true);
        if(abs(written*.25-duration)>3.0) throw runtime_error("Audio duration mismatch");
        vector<int64_t> results;
        for(int c=0;c<2;c++) scores[c].decode(c,results);
        return results;
    }
};
} // namespace ssn
