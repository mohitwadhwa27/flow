// JNI bridge to whisper.cpp.
//
// Real implementation when compiled with WISPR_REAL_WHISPER=1 (CMake's
// WISPR_WHISPER_STUB=OFF). Otherwise compiles a stub that returns placeholder
// text, so the rest of the project still builds end-to-end.

#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <cmath>
#include <cstdio>
#include <unistd.h>
#include <android/log.h>

#define TAG "wispr-whisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#ifdef WISPR_REAL_WHISPER
#include "whisper.h"

namespace {
    std::mutex g_lock;  // whisper is not thread-safe across calls on one ctx

    inline whisper_context* as_ctx(jlong h) {
        return reinterpret_cast<whisper_context*>(h);
    }

    // Map "auto" / "" -> nullptr (whisper interprets as auto-detect).
    inline const char* lang_or_null(const char* s) {
        if (!s || !*s) return nullptr;
        if (std::string("auto") == s) return nullptr;
        return s;
    }

    // Pick a thread count that matches the SoC's *fast* cluster only.
    //
    // big.LITTLE phones expose all cores, but scheduling whisper onto the slow
    // little cores stalls the whole batch on the slowest worker. We read each
    // core's max frequency and count those within 85% of the peak — that isolates
    // the performance cores: ~2 on a Snapdragon 695 (2x A78), ~6 on an 8 Gen 3
    // (X4 + A720s, excluding the A520 efficiency cores). Falls back to half the
    // online CPUs (clamped 2..6) if cpufreq isn't readable.
    int detect_perf_threads() {
        long freqs[64];
        int n = 0;
        long peak = 0;
        for (int i = 0; i < 64; ++i) {
            char path[128];
            std::snprintf(path, sizeof(path),
                "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
            FILE* f = std::fopen(path, "r");
            if (!f) break;  // no cpu%d -> we've counted them all
            long v = 0;
            if (std::fscanf(f, "%ld", &v) == 1) {
                freqs[n++] = v;
                if (v > peak) peak = v;
            }
            std::fclose(f);
        }
        if (n == 0 || peak == 0) {
            long online = sysconf(_SC_NPROCESSORS_ONLN);
            int t = (online > 0) ? static_cast<int>(online / 2) : 4;
            if (t < 2) t = 2;
            if (t > 6) t = 6;
            return t;
        }
        long threshold = static_cast<long>(peak * 0.85);
        int big = 0;
        for (int i = 0; i < n; ++i) if (freqs[i] >= threshold) ++big;
        if (big < 1) big = 1;
        if (big > 8) big = 8;
        return big;
    }
}
#endif

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_wispr_clone_WhisperBridge_nativeInit(JNIEnv* env, jobject /*thiz*/, jstring jPath) {
    const char* path = env->GetStringUTFChars(jPath, nullptr);

#ifdef WISPR_REAL_WHISPER
    LOGI("whisper init: %s", path);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;  // Android: CPU NEON path. GPU/Vulkan = future work.
    whisper_context* ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(jPath, path);
    if (!ctx) {
        LOGE("whisper_init_from_file_with_params returned null");
        return 0;
    }
    return reinterpret_cast<jlong>(ctx);
#else
    LOGI("whisper init (stub): %s", path);
    env->ReleaseStringUTFChars(jPath, path);
    return reinterpret_cast<jlong>(new int(1));
#endif
}

JNIEXPORT jstring JNICALL
Java_com_wispr_clone_WhisperBridge_nativeTranscribe(
    JNIEnv* env, jobject /*thiz*/,
    jlong ctxHandle, jfloatArray jSamples, jstring jLang) {

    jsize n = env->GetArrayLength(jSamples);
    const char* lang = env->GetStringUTFChars(jLang, nullptr);

#ifdef WISPR_REAL_WHISPER
    if (ctxHandle == 0) {
        env->ReleaseStringUTFChars(jLang, lang);
        return env->NewStringUTF("");
    }
    if (n <= 0) {
        env->ReleaseStringUTFChars(jLang, lang);
        return env->NewStringUTF("");
    }

    // Copy samples into a local buffer (whisper reads them during whisper_full).
    std::vector<float> samples(n);
    env->GetFloatArrayRegion(jSamples, 0, n, samples.data());

    // Audio level diagnostics — peak + RMS. If both are near-zero the mic
    // captured silence; whisper will (correctly) emit no segments.
    {
        float peak = 0.0f;
        double sumsq = 0.0;
        for (int i = 0; i < n; ++i) {
            float s = samples[i];
            float a = s < 0 ? -s : s;
            if (a > peak) peak = a;
            sumsq += (double)s * (double)s;
        }
        double rms = (n > 0) ? std::sqrt(sumsq / n) : 0.0;
        LOGI("audio levels: peak=%.4f rms=%.4f (n=%d)", peak, rms, n);
    }

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    // Match the thread count to the SoC's fast cluster (see detect_perf_threads):
    // 2 on a Snapdragon 695, ~6 on an 8 Gen 3. Oversubscribing onto little cores
    // stalls the batch; undersubscribing leaves flagship cores idle.
    p.n_threads        = detect_perf_threads();
    p.translate        = false;
    p.no_context       = true;
    p.no_timestamps    = true;
    // single_segment helps short clips — without it whisper expects 30s windows
    // and may emit no output for sub-window audio.
    p.single_segment   = true;
    p.print_special    = false;
    p.print_progress   = false;
    p.print_realtime   = false;
    p.print_timestamps = false;
    // suppress_blank discards "<blank>" tokens which can wipe a whole short
    // transcript when language detection is uncertain. Disable for short clips.
    p.suppress_blank   = false;
    p.language         = lang_or_null(lang);
    p.detect_language  = (p.language == nullptr);
    LOGI("whisper params: lang=%s detect_language=%d single_segment=%d n_threads=%d",
         p.language ? p.language : "(auto)", p.detect_language, p.single_segment, p.n_threads);

    LOGI("whisper transcribe: %d samples (%.2fs), lang=%s",
         n, n / 16000.0f, p.language ? p.language : "auto");

    std::string out;
    int n_seg = 0;
    {
        std::lock_guard<std::mutex> g(g_lock);
        whisper_context* ctx = as_ctx(ctxHandle);
        int rc = whisper_full(ctx, p, samples.data(), n);
        if (rc != 0) {
            LOGE("whisper_full failed: %d", rc);
        } else {
            n_seg = whisper_full_n_segments(ctx);
            for (int i = 0; i < n_seg; ++i) {
                const char* seg = whisper_full_get_segment_text(ctx, i);
                if (seg) out += seg;
            }
        }
    }
    LOGI("whisper transcribe done: %d segments, %zu chars: '%.120s'",
         n_seg, out.size(), out.c_str());

    // Trim leading space whisper often emits.
    while (!out.empty() && (out.front() == ' ' || out.front() == '\t')) out.erase(out.begin());

    env->ReleaseStringUTFChars(jLang, lang);
    return env->NewStringUTF(out.c_str());
#else
    LOGI("whisper transcribe (stub): %d samples, lang=%s", n, lang);
    env->ReleaseStringUTFChars(jLang, lang);
    std::string out = "[stub transcript: " + std::to_string(n) + " samples]";
    return env->NewStringUTF(out.c_str());
#endif
}

JNIEXPORT void JNICALL
Java_com_wispr_clone_WhisperBridge_nativeRelease(JNIEnv* /*env*/, jobject /*thiz*/, jlong ctxHandle) {
#ifdef WISPR_REAL_WHISPER
    if (ctxHandle != 0) {
        LOGI("whisper release");
        whisper_free(as_ctx(ctxHandle));
    }
#else
    LOGI("whisper release (stub)");
    delete reinterpret_cast<int*>(ctxHandle);
#endif
}

}  // extern "C"
