// ADB-only diagnostic for the same audio frontend, graphs and decoder as the app.
// Links only to public NDK APIs and the exact ONNX Runtime build packaged with SSN.
#include <android/NeuralNetworks.h>
#include <nnapi_provider_factory.h>
#include "audio.h"
#include <chrono>
#include <cstdio>
#include <map>
#include <sys/resource.h>
using namespace ssn;
using Clock = std::chrono::steady_clock;
static long ms(Clock::time_point start) {
    return chrono::duration_cast<chrono::milliseconds>(Clock::now()-start).count();
}
int main(int argc,char** argv) {
    setpriority(PRIO_PROCESS,0,14);
    setbuf(stdout,nullptr);
    uint32_t count=0;
    int status=ANeuralNetworks_getDeviceCount(&count);
    printf("NNAPI status=%d devices=%u\n",status,count);
    for(uint32_t i=0;i<count;i++) {
        ANeuralNetworksDevice* d=nullptr;
        const char* name="?";
        int32_t type=-1;
        if(ANeuralNetworks_getDevice(i,&d)!=0) continue;
        ANeuralNetworksDevice_getName(d,&name);
        ANeuralNetworksDevice_getType(d,&type);
        printf("Device %s type=%d\n",name,type);
    }
    try {
        Ort::Env env(ORT_LOGGING_LEVEL_ERROR,"SsnProbe");
        auto load=[&](const char* name,bool accel,bool strict) {
            Ort::SessionOptions options;
            options.SetIntraOpNumThreads(1).SetInterOpNumThreads(1).SetExecutionMode(ORT_SEQUENTIAL)
                .DisableCpuMemArena().DisableMemPattern().SetGraphOptimizationLevel(ORT_ENABLE_BASIC);
            options.AddConfigEntry("session.record_ep_graph_assignment_info","1");
            if(accel) Ort::ThrowOnError(OrtSessionOptionsAppendExecutionProvider_Nnapi(options,NNAPI_FLAG_CPU_DISABLED));
            if(strict) options.AddConfigEntry("session.disable_cpu_ep_fallback","1");
            Ort::Session s(env,name,options);
            map<string,size_t> counts;
            for(auto graph:s.GetEpGraphAssignmentInfo()) counts[graph.GetEpName()]+=graph.GetNodes().size();
            printf("%s (%s):",name,accel?"NNAPI requested":"CPU");
            for(auto [key,n]:counts) printf(" %s=%zu",key.c_str(),n);
            printf("\n");
            return s;
        };
        const char* encoder="sensevoice_encoder.onnx";
        const char* head="sponsor_head.onnx";
        for(auto name:{encoder,head}) {
            try {load(name,true,true);}
            catch(const exception& e) { printf("No-CPU %s rejected: %.380s\n",name,e.what()); }
        }
        for(bool accel:{true,false}) {
            try {
                auto start=Clock::now();
                auto enc=load(encoder,accel,false),classifier=load(head,accel,false);
                printf("Load ms=%ld\n",ms(start));
                for(int i=1;i+1<argc;i+=2) {
                    start=Clock::now();
                    Detector detector(enc,classifier,stod(argv[i+1]),[](){});
                    decode(detector,argv[i]);
                    auto result=detector.finish();
                    printf("%s %s ms=%ld intervals",accel?"NNAPI+ORT":"CPU",argv[i],ms(start));
                    for(auto n:result)printf(" %lld",(long long)n);
                    printf("\n");
                }
            } catch(const exception& e) {printf("Failed %s: %.320s\n",accel?"NNAPI":"CPU",e.what());}
        }
        return 0;
    } catch(const exception& e) {printf("Probe error: %.400s\n",e.what());return 1;}
}
