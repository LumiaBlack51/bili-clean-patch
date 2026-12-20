#pragma once
#include "inference.h"
#include <cstdlib>
#include <cstring>
#include <unordered_map>

namespace ssn {
// Use the bundled device-specific HTP context only. Refuse silent CPU placement.
inline Ort::Session openHtp(Ort::Env& env,const string& lib,const string& graph) {
    env.RegisterExecutionProviderLibrary("QNNExecutionProvider",lib+"/libonnxruntime_providers_qnn.so");
    vector<Ort::ConstEpDevice> selected;
    for (auto d:env.GetEpDevices()) {
        if (string(d.EpName())=="QNNExecutionProvider" && d.Device().Type()==OrtHardwareDeviceType_NPU)
            selected.push_back(d);
    }
    if (selected.empty()) throw runtime_error("No QNN NPU");
    Ort::SessionOptions opts;
    opts.SetIntraOpNumThreads(1).SetInterOpNumThreads(1).SetGraphOptimizationLevel(ORT_ENABLE_BASIC);
    opts.AddConfigEntry("session.record_ep_graph_assignment_info","1");
    opts.AddConfigEntry("session.disable_cpu_ep_fallback","1");
    unordered_map<string,string> cfg={{"backend_path",lib+"/libQnnHtp.so"},
        {"enable_htp_fp16_precision","1"},{"htp_performance_mode","balanced"}};
    opts.AppendExecutionProvider_V2(env,selected,cfg);
    Ort::Session encoder(env,graph.c_str(),opts);
    bool assigned=false;
    for(auto partition:encoder.GetEpGraphAssignmentInfo()) {
        if(partition.GetEpName()!="QNNExecutionProvider") throw runtime_error("Non-HTP encoder partition");
        assigned=true;
    }
    if(!assigned) throw runtime_error("Missing HTP graph");
    return encoder;
}
} // namespace ssn
