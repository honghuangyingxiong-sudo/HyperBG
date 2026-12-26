#include <jni.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>

extern bool hyperbg_convert(const uint8_t *input, size_t len, int64_t *out, size_t count);

JNIEXPORT jboolean JNICALL
Java_com_ciallo_hyperbackground_diagnostics_DiagnosticTimes_convert(
        JNIEnv *env, jclass cls, jstring stamps, jlongArray results) {
    (void)cls;
    if (!stamps || !results) return JNI_FALSE;
    jsize n = (*env)->GetArrayLength(env, results);
    if (n < 1 || n > 1024 || (*env)->GetStringLength(env, stamps) != 23 * n ||
            (*env)->GetStringUTFLength(env, stamps) != 23 * n) return JNI_FALSE;
    const char *s = (*env)->GetStringUTFChars(env, stamps, NULL);
    if (!s) return JNI_FALSE;
    jlong *dst = (*env)->GetLongArrayElements(env, results, NULL);
    bool ok = dst && hyperbg_convert((const uint8_t *)s, 23u * n, dst, n);
    if (dst) (*env)->ReleaseLongArrayElements(env, results, dst, ok ? 0 : JNI_ABORT);
    (*env)->ReleaseStringUTFChars(env, stamps, s);
    return ok ? JNI_TRUE : JNI_FALSE;
}
