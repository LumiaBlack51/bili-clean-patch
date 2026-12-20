// Android runner with optional on-device Qualcomm HTP encoder. The bridge never calls the player.
#include <android/asset_manager_jni.h>
#include <android/log.h>
#include "audio.h"
#include "htp.h"

using namespace ssn;

static Ort::Session session(Ort::Env& env,Ort::SessionOptions& opts,AAssetManager* assets,const char* name) {
    string path=string("ssn/")+name;
    unique_ptr<AAsset,decltype(&AAsset_close)> file(
        AAssetManager_open(assets,path.c_str(),AASSET_MODE_BUFFER),AAsset_close);
    require(bool(file),"Missing model asset");
    auto* data=AAsset_getBuffer(file.get());
    require(data!=nullptr,"Unreadable model asset");
    return Ort::Session(env,data,AAsset_getLength(file.get()),opts);
}

// Restore the app's existing DSP search path as soon as device initialization returns.
class ScopedDspPath {
    string prior;
    bool hadValue;
public:
    explicit ScopedDspPath(const string& dir) {
        const char* old=getenv("ADSP_LIBRARY_PATH");
        hadValue=old!=nullptr;
        if(old) prior=old;
        setenv("ADSP_LIBRARY_PATH",(dir+(hadValue?";"+prior:"")).c_str(),1);
    }
    ~ScopedDspPath() {
        if(hadValue) setenv("ADSP_LIBRARY_PATH",prior.c_str(),1);
        else unsetenv("ADSP_LIBRARY_PATH");
    }
};

static string utf8(JNIEnv* jni,jstring text) {
    const char* data=jni->GetStringUTFChars(text,nullptr);
    if(!data) throw runtime_error("Missing path");
    string value(data);
    jni->ReleaseStringUTFChars(text,data);
    return value;
}

static jlongArray run(JNIEnv* jni,jobject manager,jstring audio,jlong duration,jobject running,
                      jstring libraryDir,jstring graph) {
    try {
        require(duration>=6000 && duration<=7200000,"Invalid duration");
        auto* assets=AAssetManager_fromJava(jni,manager);
        require(assets!=nullptr,"Assets unavailable");
        auto method=jni->GetMethodID(jni->GetObjectClass(running),"getAsBoolean","()Z");
        require(method!=nullptr,"Cancellation unavailable");
        Check check=[&] {
            if(!jni->CallBooleanMethod(running,method) || jni->ExceptionCheck())
                throw runtime_error("Stopped");
        };
        check();
        Ort::Env env(ORT_LOGGING_LEVEL_ERROR,"BiliClean");
        Ort::SessionOptions opts;
        opts.SetIntraOpNumThreads(1).SetInterOpNumThreads(1).SetExecutionMode(ORT_SEQUENTIAL)
            .DisableCpuMemArena().DisableMemPattern().SetGraphOptimizationLevel(ORT_ENABLE_BASIC);
        opts.AddConfigEntry("session.intra_op.allow_spinning","0");
        const bool htp=libraryDir && graph && duration>=35000;
        auto enc=[&](){
            if(!htp) return session(env,opts,assets,"sensevoice_encoder.onnx");
            const string dir=utf8(jni,libraryDir);
            ScopedDspPath search(dir);
            return openHtp(env,dir,utf8(jni,graph));
        }();
        check();
        auto head=session(env,opts,assets,"sponsor_head.onnx");
        Detector detector(enc,head,duration/1000.,check);
        check();
        detector.htp=htp;
        const string path=utf8(jni,audio);
        decode(detector,path.c_str());
        auto results=detector.finish();
        __android_log_print(ANDROID_LOG_INFO,"BiliClean","SSN encoder=%s windows=%d head=CPU",
            htp?"QNN-HTP":"CPU",detector.encodedWindows);
        check();
        auto out=jni->NewLongArray(results.size());
        if(out && !results.empty()) jni->SetLongArrayRegion(out,0,results.size(),results.data());
        return out;
    } catch(const exception& e) {
        __android_log_print(ANDROID_LOG_WARN,"BiliClean","SSN: %.160s",e.what());
    } catch(...) {
        __android_log_write(ANDROID_LOG_WARN,"BiliClean","SSN unavailable");
    }
    return nullptr;
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_app_revanced_bilibili_clean_SponsorNative_detect(
    JNIEnv* jni,jclass,jobject manager,jstring audio,jlong duration,jobject running) {
    return run(jni,manager,audio,duration,running,nullptr,nullptr);
}

extern "C" JNIEXPORT jlongArray JNICALL
Java_app_revanced_bilibili_clean_SponsorNative_detectHtp(
    JNIEnv* jni,jclass,jobject manager,jstring audio,jlong duration,jobject running,jstring dir,jstring graph) {
    return run(jni,manager,audio,duration,running,dir,graph);
}
