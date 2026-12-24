#include "decoder.h"
#include "funcube.h"
#include <android/native_activity.h>
#include <jni.h>
#include <thread>

// SatDump's Android build asks its own activity for the cache folder when it opens a finished picture.
// Any Context can answer that, so it gets ours. Only the first fields of android_app are ever read.
struct android_app
{
    void *userData, *onAppCmd, *onInputEvent;
    ANativeActivity *activity;
};
extern android_app *g_App;

namespace
{
    std::string str(JNIEnv *e, jstring s)
    {
        const char *c = e->GetStringUTFChars(s, nullptr);
        std::string r(c);
        e->ReleaseStringUTFChars(s, c);
        return r;
    }

    // Through bytes, because NewStringUTF aborts on text outside its own UTF-8 dialect.
    jbyteArray bytes(JNIEnv *e, const std::string &s)
    {
        jbyteArray a = e->NewByteArray(s.size());
        e->SetByteArrayRegion(a, 0, s.size(), (const jbyte *)s.data());
        return a;
    }
}

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_example_bandscope_Decoder_##name

FN(void, init)(JNIEnv *e, jobject, jobject context, jstring dir, jstring plugins)
{
    static ANativeActivity activity{};
    static android_app app{};
    e->GetJavaVM(&activity.vm);
    activity.clazz = e->NewGlobalRef(context);
    app.activity = &activity;
    g_App = &app;
    decoder::init(str(e, dir), str(e, plugins));
}

FN(jbyteArray, pipelinesJson)(JNIEnv *e, jobject) { return bytes(e, decoder::pipelines()); }
FN(jbyteArray, startJson)(JNIEnv *e, jobject, jstring id, jint rate, jdouble offset, jstring out)
{
    return bytes(e, decoder::start(str(e, id), rate, offset, str(e, out)));
}
FN(void, setOffset)(JNIEnv *, jobject, jdouble hz) { decoder::set_offset(hz); }
FN(void, updateOrbits)(JNIEnv *, jobject) { decoder::update_orbits(); }

FN(void, feed)(JNIEnv *e, jobject, jbyteArray buf, jint n, jboolean wait)
{
    jbyte *p = e->GetByteArrayElements(buf, nullptr);
    decoder::feed((const uint8_t *)p, n, wait);
    e->ReleaseByteArrayElements(buf, p, JNI_ABORT);
}

FN(jbyteArray, statusJson)(JNIEnv *e, jobject) { return bytes(e, decoder::status()); }
FN(jbyteArray, telemetryJson)(JNIEnv *e, jobject) { return bytes(e, funcube::telemetry()); }

FN(jint, constellation)(JNIEnv *e, jobject, jfloatArray out)
{
    std::vector<float> iq(e->GetArrayLength(out));
    int n = decoder::constellation(iq.data(), iq.size() / 2);
    e->SetFloatArrayRegion(out, 0, n * 2, iq.data());
    return n;
}

// ARGB rows, decoder::PICTURE_WIDTH wide, or null when nothing new has come in
FN(jintArray, picture)(JNIEnv *e, jobject, jint rows)
{
    std::vector<uint32_t> px;
    int filled = 0;
    if (!decoder::picture(px, rows, filled))
        return nullptr;
    jintArray a = e->NewIntArray(px.size());
    e->SetIntArrayRegion(a, 0, px.size(), (const jint *)px.data());
    return a;
}

FN(void, finish)(JNIEnv *, jobject)
{
    // The engine attaches and detaches the thread it runs on, which must not be one of Java's.
    std::thread(decoder::finish).join();
}

FN(void, rebuild)(JNIEnv *e, jobject, jstring id, jstring input, jdouble started)
{
    std::thread(decoder::rebuild, str(e, id), str(e, input), started).join();
}
