// JNI bridge between the Kotlin app and the tinyasr C API.
//
// tinyasr is compiled from the vendored Rust crate in native/tinyasr
// (`cargo build --features c-api --target <android-target>`) into a static
// library. This thin shim is linked with it into libtinyasr_android.so.
//
// The shim deliberately avoids the C++ standard library so it can be linked
// with the NDK clang driver directly (no extra STL .so needs to be packaged).

#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string.h>

#include "tinyasr.h"

#define LOG_TAG "TinyAsrJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

struct Engine {
    tinyasr_models *models;
    tinyasr_session *session;
};

void throw_illegal_state(JNIEnv *env, const char *message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message && message[0] ? message : "tinyasr error");
}

const char *jstr(JNIEnv *env, jstring value) {
    if (!value) return nullptr;
    return env->GetStringUTFChars(value, nullptr);
}

void release_jstr(JNIEnv *env, jstring value, const char *chars) {
    if (value && chars) env->ReleaseStringUTFChars(value, chars);
}

// Decodes standard UTF-8 (including 4-byte sequences -> UTF-16 surrogate pairs)
// into a Java string. NewStringUTF only accepts modified UTF-8, so it must not
// be used for the JSON returned by tinyasr.
jstring utf8_result(JNIEnv *env, const char *s) {
    if (!s) return nullptr;
    const size_t len = std::strlen(s);
    jchar *buf = static_cast<jchar *>(std::malloc((len + 1) * sizeof(jchar)));
    if (!buf) return nullptr;
    jsize out = 0;
    const unsigned char *p = reinterpret_cast<const unsigned char *>(s);
    while (*p) {
        uint32_t cp;
        unsigned char c = *p;
        if (c < 0x80) {
            cp = c;
            p += 1;
        } else if ((c & 0xE0) == 0xC0 && (p[1] & 0xC0) == 0x80) {
            cp = (static_cast<uint32_t>(c & 0x1F) << 6) | (p[1] & 0x3F);
            p += 2;
        } else if ((c & 0xF0) == 0xE0 && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80) {
            cp = (static_cast<uint32_t>(c & 0x0F) << 12) | (static_cast<uint32_t>(p[1] & 0x3F) << 6) |
                 (p[2] & 0x3F);
            p += 3;
        } else if ((c & 0xF8) == 0xF0 && (p[1] & 0xC0) == 0x80 && (p[2] & 0xC0) == 0x80 &&
                   (p[3] & 0xC0) == 0x80) {
            cp = (static_cast<uint32_t>(c & 0x07) << 18) | (static_cast<uint32_t>(p[1] & 0x3F) << 12) |
                 (static_cast<uint32_t>(p[2] & 0x3F) << 6) | (p[3] & 0x3F);
            p += 4;
        } else {
            cp = 0xFFFD;
            p += 1;
        }
        if (cp >= 0x10000) {
            cp -= 0x10000;
            buf[out++] = static_cast<jchar>(0xD800 + (cp >> 10));
            buf[out++] = static_cast<jchar>(0xDC00 + (cp & 0x3FF));
        } else {
            buf[out++] = static_cast<jchar>(cp);
        }
    }
    jstring res = env->NewString(buf, out);
    std::free(buf);
    return res;
}

// Pins the calling thread to the SoC's big cores (cpu_capacity close to the
// maximum) and returns how many there are; 0 if the capacities are unreadable.
int pin_to_big_cores() {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        std::snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = std::fopen(path, "r");
        if (!f) break;
        if (std::fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        std::fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    if (n <= 0 || max <= 0) return 0;
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0 && big < n) sched_setaffinity(0, sizeof set, &set);
    return big;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeVersion(JNIEnv *, jobject) {
    return static_cast<jint>(tinyasr_version());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativePinBigCores(JNIEnv *, jobject) {
    return static_cast<jint>(pin_to_big_cores());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeLoad(
        JNIEnv *env, jobject, jstring asr_path, jstring vad_path, jstring para_path) {
    const char *asr = jstr(env, asr_path);
    const char *vad = jstr(env, vad_path);
    const char *para = jstr(env, para_path);
    jlong result = 0;

    if (!asr || !vad) {
        throw_illegal_state(env, "model paths are null");
    } else {
        char err[512] = {0};
        tinyasr_models *models = tinyasr_load_file(asr, vad, err, sizeof(err));
        if (!models) {
            LOGW("tinyasr_load_file failed: %s", err);
            throw_illegal_state(env, err[0] ? err : "tinyasr_load_file failed");
        } else {
            LOGI("tinyasr %u model loaded: %s", tinyasr_version(), asr);
            if (para && para[0]) {
                char perr[512] = {0};
                if (tinyasr_set_para_file(models, para, perr, sizeof(perr))) {
                    LOGI("tinypar loaded");
                } else {
                    // Paragraphing is optional - carry on without it.
                    LOGW("tinyasr_set_para_file failed: %s", perr);
                }
            }
            Engine *engine = static_cast<Engine *>(std::malloc(sizeof(Engine)));
            if (!engine) {
                tinyasr_free(models);
                throw_illegal_state(env, "out of memory");
            } else {
                engine->models = models;
                engine->session = nullptr;
                result = reinterpret_cast<jlong>(engine);
            }
        }
    }

    release_jstr(env, asr_path, asr);
    release_jstr(env, vad_path, vad);
    release_jstr(env, para_path, para);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeFree(JNIEnv *, jobject, jlong handle) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine) return;
    if (engine->session) tinyasr_session_free(engine->session);
    if (engine->models) tinyasr_free(engine->models);
    std::free(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeSetThreads(
        JNIEnv *env, jobject, jlong handle, jint threads) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->models) {
        throw_illegal_state(env, "engine is not loaded");
        return;
    }
    if (engine->session) {
        throw_illegal_state(env, "cannot change threads while a session is active");
        return;
    }
    tinyasr_set_threads(engine->models, threads > 0 ? static_cast<uint32_t>(threads) : 1);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeChunkMs(JNIEnv *, jobject, jlong handle) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->models) return 0;
    return static_cast<jint>(tinyasr_chunk_ms(engine->models));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeLanguages(JNIEnv *env, jobject, jlong handle) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->models) return env->NewStringUTF("");
    uint32_t count = tinyasr_lang_count(engine->models);
    char buf[512];
    size_t used = 0;
    buf[0] = 0;
    for (uint32_t i = 0; i < count; i++) {
        const char *code = tinyasr_lang(engine->models, i);
        if (!code || !code[0]) continue;
        size_t n = std::strlen(code);
        if (used + n + 2 >= sizeof(buf)) break;
        if (used) buf[used++] = ',';
        std::memcpy(buf + used, code, n);
        used += n;
        buf[used] = 0;
    }
    return utf8_result(env, buf);
}

extern "C" JNIEXPORT void JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeSessionNew(
        JNIEnv *env, jobject, jlong handle, jstring lang) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->models) {
        throw_illegal_state(env, "engine is not loaded");
        return;
    }
    const char *code = jstr(env, lang);
    if (!code || !code[0]) {
        release_jstr(env, lang, code);
        throw_illegal_state(env, "language is empty");
        return;
    }
    if (engine->session) {
        tinyasr_session_free(engine->session);
        engine->session = nullptr;
    }
    char err[512] = {0};
    // beam = 1 (greedy, lowest latency for live subtitles), low_cpu = 1.
    tinyasr_session *session = tinyasr_session_new(
            engine->models, code, nullptr, 1, 1, err, sizeof(err));
    release_jstr(env, lang, code);
    if (!session) {
        throw_illegal_state(env, err[0] ? err : "tinyasr_session_new failed");
        return;
    }
    engine->session = session;
}

extern "C" JNIEXPORT void JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeSessionFree(JNIEnv *, jobject, jlong handle) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->session) return;
    tinyasr_session_free(engine->session);
    engine->session = nullptr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativeSessionFinish(JNIEnv *env, jobject, jlong handle) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->session) return nullptr;
    return utf8_result(env, tinyasr_session_finish(engine->session));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_tinyasr_overlay_asr_TinyAsrNative_nativePush(
        JNIEnv *env, jobject, jlong handle, jfloatArray samples) {
    Engine *engine = reinterpret_cast<Engine *>(handle);
    if (!engine || !engine->session || !samples) return nullptr;
    jsize n = env->GetArrayLength(samples);
    if (n <= 0) return nullptr;
    jfloat *pcm = env->GetFloatArrayElements(samples, nullptr);
    if (!pcm) return nullptr;
    const char *json = tinyasr_session_push(engine->session, pcm, static_cast<size_t>(n));
    jstring out = utf8_result(env, json);
    env->ReleaseFloatArrayElements(samples, pcm, JNI_ABORT);
    return out;
}
