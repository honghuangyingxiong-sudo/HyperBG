#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <stdatomic.h>
#include <android/log.h>

extern void hb_glass(const float (*in)[11], bool highlight, float (*out)[42]);
extern int32_t hb_name(const uint16_t *s, size_t len);
extern bool hb_copy(int32_t in, int32_t out, int64_t size);

// Only the first successful operation on each path emits a marker, never any input.
static void note(atomic_bool *seen, const char *event) {
    if (!atomic_load_explicit(seen, memory_order_relaxed) &&
        !atomic_exchange_explicit(seen, true, memory_order_relaxed)) {
        __android_log_write(ANDROID_LOG_INFO, "HyperBackgroundCards", event);
    }
}
#define BRIDGE(sym) Java_com_ciallo_hyperbackground_render_RenderCore_##sym
JNIEXPORT jfloatArray JNICALL BRIDGE(glassNative)(JNIEnv *e, jclass c, jfloatArray in, jboolean highlight) {
    (void)c;
    if (!in || (*e)->GetArrayLength(e, in) != 11) return NULL;
    jfloat input[11], output[42];
    (*e)->GetFloatArrayRegion(e, in, 0, 11, input);
    if ((*e)->ExceptionCheck(e)) return NULL;
    hb_glass(&input, highlight == JNI_TRUE, &output);
    jfloatArray result = (*e)->NewFloatArray(e, 42);
    if (result) {
        (*e)->SetFloatArrayRegion(e, result, 0, 42, output);
        static atomic_bool seen;
        note(&seen, "v175 Rust glass template");
    }
    return result;
}
JNIEXPORT jint JNICALL BRIDGE(nameNative)(JNIEnv *e, jclass c, jstring name) {
    (void)c;
    if (!name) return -1;
    jsize n = (*e)->GetStringLength(e,name);
    if (n < 0 || n > 256) return -1;
    jchar buf[256];
    (*e)->GetStringRegion(e,name,0,n,buf);
    if ((*e)->ExceptionCheck(e)) return -1;
    int bits = hb_name(buf, (size_t)n);
    static atomic_bool seen;
    if (bits >= 0) note(&seen, "v175 Rust card classifier");
    return bits;
}
JNIEXPORT jboolean JNICALL BRIDGE(copyNative)(JNIEnv *e, jclass c, jint in, jint out, jlong size) {
    (void)c; (void)e;
    if (!hb_copy(in,out,size)) return JNI_FALSE;
    static atomic_bool seen;
    note(&seen, "v175 Rust media transfer");
    return JNI_TRUE;
}
