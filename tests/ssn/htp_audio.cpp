#include "audio.h"
#include "htp.h"
#include <chrono>
#include <sys/resource.h>
#include <cstdio>
#include <dlfcn.h>
#include <unistd.h>
using namespace ssn;
using Clock=chrono::steady_clock;
int main(int argc,char**argv) {
    setpriority(PRIO_PROCESS,0,14);
    setbuf(stdout,nullptr);
    // Android apps already have a Binder pool. This shell-only runner needs
    // one to receive asynchronous Codec2 replies on devices such as SM8750.
    auto binder = dlopen("libbinder_ndk.so", RTLD_NOW);
    if (binder) {
        auto startPool = reinterpret_cast<void(*)()>(dlsym(binder, "ABinderProcess_startThreadPool"));
        if (startPool) startPool();
    }
    char path[4096];
    getcwd(path,sizeof(path));
    setenv("ADSP_LIBRARY_PATH",path,1);
    try {
        Ort::Env env(ORT_LOGGING_LEVEL_ERROR,"SSN-HTP");
        Ort::SessionOptions opt;
        opt.SetIntraOpNumThreads(1).SetInterOpNumThreads(1).SetGraphOptimizationLevel(ORT_ENABLE_BASIC)
            .DisableCpuMemArena().DisableMemPattern();
        auto enc=openHtp(env,path,string(path)+"/hybrid.onnx");
        Ort::Session head(env,"sponsor_head.onnx",opt);
        for(int i=1;i+1<argc;i+=2) {
            auto start=Clock::now();
            Detector detector(enc,head,stod(argv[i+1]),[](){});
            detector.htp=true;
            decode(detector,argv[i]);
            auto out=detector.finish();
            printf("HTP encoder + CPU head %s windows=%d ms=%lld intervals",argv[i],detector.encodedWindows,
                   (long long)chrono::duration_cast<chrono::milliseconds>(Clock::now()-start).count());
            for(auto n:out)printf(" %lld",(long long)n);
            printf("\n");
        }
    }catch(const exception& e){printf("Failed: %.700s\n",e.what());return 1;}
}
