// Phone smoke probe for a static-shape encoder, never used by the player.
#include <onnxruntime_cxx_api.h>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <map>
#include <string>
#include <vector>
#include <sys/resource.h>
using namespace std;
using Clock=chrono::steady_clock;
long ms(Clock::time_point start) {return chrono::duration_cast<chrono::milliseconds>(Clock::now()-start).count();}
int main(int argc,char**argv) {
    setpriority(PRIO_PROCESS,0,14);
    setbuf(stdout,nullptr);
    try {
        Ort::Env env(ORT_LOGGING_LEVEL_WARNING,"SSN-HTP");
        env.RegisterExecutionProviderLibrary("QNNExecutionProvider","libonnxruntime_providers_qnn.so");
        vector<Ort::ConstEpDevice> devices;
        for(auto d:env.GetEpDevices()){
            printf("EP %s device=%d\n",d.EpName(),int(d.Device().Type()));
            if(string(d.EpName())=="QNNExecutionProvider" && d.Device().Type()==OrtHardwareDeviceType_NPU)
                devices.push_back(d);
        }
        if(devices.empty()) throw runtime_error("No QNN NPU device");
        Ort::SessionOptions opt;
        opt.SetIntraOpNumThreads(1).SetInterOpNumThreads(1).SetGraphOptimizationLevel(ORT_ENABLE_BASIC);
        opt.AddConfigEntry("session.record_ep_graph_assignment_info","1");
        if(argc>2) {
            opt.AddConfigEntry("ep.context_enable","1");
            opt.AddConfigEntry("ep.context_file_path",argv[2]);
        }
        unordered_map<string,string> cfg={{"backend_type","htp"},{"enable_htp_fp16_precision","1"},{"htp_performance_mode","balanced"}};
        opt.AppendExecutionProvider_V2(env,devices,cfg);
        if(argc<2) return 0;
        auto start=Clock::now();
        Ort::Session s(env,argv[1],opt);
        map<string,size_t> counts;
        for(auto graph:s.GetEpGraphAssignmentInfo())counts[graph.GetEpName()]+=graph.GetNodes().size();
        printf("Load ms=%ld",ms(start));
        for(auto [k,v]:counts)printf(" %s=%zu",k.c_str(),v);
        printf("\n");
        if(counts["QNNExecutionProvider"]==0) throw runtime_error("Not offloaded");
        int32_t n=567; int64_t shape[]={1,n,560},one=1;
        vector<float> input(n*560);
        for(int i=0;i<n*560;i++)input[i]=sin(i*.1)*cos(i*.01);
        auto cpu=Ort::MemoryInfo::CreateCpu(OrtArenaAllocator,OrtMemTypeDefault);
        Ort::Value values[]={Ort::Value::CreateTensor<float>(cpu,input.data(),input.size(),shape,3),
                            Ort::Value::CreateTensor<int32_t>(cpu,&n,1,&one,1)};
        const char* names[]={"speech","speech_lengths"}; const char* outputs[]={"encoder_out"};
        auto run=[&](Ort::Session& session) {
            auto t=Clock::now();
            auto o=session.Run(Ort::RunOptions{nullptr},names,values,session.GetInputCount(),outputs,1);
            auto* data=o[0].GetTensorData<float>();
            size_t size=o[0].GetTensorTypeAndShapeInfo().GetElementCount();
            printf("Run ms=%ld elements=%zu\n",ms(t),size);
            return vector<float>(data,data+size);
        };
        auto out=run(s);run(s);run(s);
        Ort::SessionOptions refOpt;refOpt.SetIntraOpNumThreads(1);
        Ort::Session ref(env,"sensevoice_encoder.onnx",refOpt);
        auto expected=run(ref);
        if(expected.size()!=out.size())throw runtime_error("wrong size");
        double a=0,b=0,c=0,mae=0;
        for(size_t i=0;i<out.size();i++){
            a+=out[i]*out[i];b+=expected[i]*expected[i];c+=out[i]*expected[i];mae+=abs(out[i]-expected[i]);
        }
        double cosSim=c/sqrt(a*b);
        printf("MAE=%g cosine=%g\n",mae/out.size(),cosSim);
        return cosSim>.99?0:2;
    }catch(const exception& e){printf("Rejected: %.1000s\n",e.what());return 1;}
}
