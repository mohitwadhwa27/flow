// JNI bridge to llama.cpp (for Gemma 3 1B-it).
//
// Built against llama.cpp b4875 (first tag with Gemma 3 support). Note the
// early-2025 vocab refactor: tokenize / token_to_piece / is_eog / n_vocab now
// take a `const llama_vocab*` (from llama_model_get_vocab) rather than the model.
//
// Real implementation when compiled with WISPR_REAL_GEMMA=1 (CMake's
// WISPR_GEMMA_STUB=OFF). Otherwise compiles a stub that strips the chat
// template wrapper and returns the input verbatim — useful while llama.cpp
// isn't wired in.

#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <android/log.h>

#define TAG "wispr-gemma"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#ifdef WISPR_REAL_GEMMA
#include "llama.h"

namespace {

struct GemmaCtx {
    llama_model*       model   = nullptr;
    const llama_vocab* vocab   = nullptr;
    llama_context*     lctx    = nullptr;
    llama_sampler*     sampler = nullptr;
    int                n_ctx   = 1024;
    int                n_threads = 4;
};

std::mutex g_lock;
std::once_flag g_backend_once;

inline GemmaCtx* as_ctx(jlong h) { return reinterpret_cast<GemmaCtx*>(h); }

}  // namespace
#endif

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_wispr_clone_GemmaBridge_nativeInit(
    JNIEnv* env, jobject /*thiz*/, jstring jPath, jint nCtx, jint nThreads) {

    const char* path = env->GetStringUTFChars(jPath, nullptr);

#ifdef WISPR_REAL_GEMMA
    std::call_once(g_backend_once, []() { llama_backend_init(); });

    auto* g = new GemmaCtx();
    g->n_ctx     = nCtx > 0    ? nCtx     : 1024;
    g->n_threads = nThreads > 0 ? nThreads : 4;

    LOGI("gemma init: %s n_ctx=%d threads=%d", path, g->n_ctx, g->n_threads);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;   // CPU on Android
    g->model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(jPath, path);
    if (!g->model) {
        LOGE("llama_model_load_from_file returned null");
        delete g;
        return 0;
    }
    g->vocab = llama_model_get_vocab(g->model);

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx           = g->n_ctx;
    cp.n_batch         = 256;
    cp.n_threads       = g->n_threads;
    cp.n_threads_batch = g->n_threads;
    g->lctx = llama_init_from_model(g->model, cp);
    if (!g->lctx) {
        LOGE("llama_init_from_model returned null");
        llama_model_free(g->model);
        delete g;
        return 0;
    }

    // Greedy sampler — deterministic cleanup, no creativity needed.
    g->sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(g->sampler, llama_sampler_init_greedy());

    LOGI("gemma loaded: vocab=%d", llama_vocab_n_tokens(g->vocab));
    return reinterpret_cast<jlong>(g);
#else
    LOGI("gemma init (stub): %s n_ctx=%d threads=%d", path, nCtx, nThreads);
    env->ReleaseStringUTFChars(jPath, path);
    return reinterpret_cast<jlong>(new int(1));
#endif
}

JNIEXPORT jstring JNICALL
Java_com_wispr_clone_GemmaBridge_nativeGenerate(
    JNIEnv* env, jobject /*thiz*/, jlong ctxHandle, jstring jPrompt, jint maxTokens) {

    const char* prompt = env->GetStringUTFChars(jPrompt, nullptr);
    std::string input(prompt);
    env->ReleaseStringUTFChars(jPrompt, prompt);

#ifdef WISPR_REAL_GEMMA
    if (ctxHandle == 0) return env->NewStringUTF("");
    auto* g = as_ctx(ctxHandle);
    LOGI("gemma generate: prompt=%zu bytes, max=%d", input.size(), maxTokens);

    std::lock_guard<std::mutex> guard(g_lock);

    // Tokenize. parse_special=true so <start_of_turn> / <end_of_turn> map to
    // their dedicated token IDs (Gemma's chat template).
    std::vector<llama_token> toks(input.size() + 16);
    int n_tok = llama_tokenize(
        g->vocab, input.c_str(), (int)input.size(),
        toks.data(), (int)toks.size(),
        /*add_special=*/true, /*parse_special=*/true);
    if (n_tok < 0) {
        // Buffer was too small; resize and retry.
        toks.resize(-n_tok);
        n_tok = llama_tokenize(
            g->vocab, input.c_str(), (int)input.size(),
            toks.data(), (int)toks.size(), true, true);
    }
    if (n_tok <= 0) {
        LOGE("llama_tokenize failed: %d", n_tok);
        return env->NewStringUTF("");
    }
    toks.resize(n_tok);

    if (n_tok >= g->n_ctx) {
        LOGW("prompt too long: %d tokens, n_ctx=%d", n_tok, g->n_ctx);
        return env->NewStringUTF("");
    }

    // Clear KV cache between turns (we don't carry context across calls).
    llama_kv_cache_clear(g->lctx);

    // Decode prompt. llama_batch_get_one auto-tracks positions in b4404+.
    llama_batch batch = llama_batch_get_one(toks.data(), n_tok);
    if (llama_decode(g->lctx, batch) != 0) {
        LOGE("llama_decode (prompt) failed");
        return env->NewStringUTF("");
    }

    // Generation loop.
    std::string out;
    int budget = (maxTokens > 0) ? maxTokens : 256;
    for (int i = 0; i < budget; ++i) {
        llama_token id = llama_sampler_sample(g->sampler, g->lctx, -1);
        if (llama_vocab_is_eog(g->vocab, id)) break;

        char piece[64];
        int len = llama_token_to_piece(g->vocab, id, piece, sizeof(piece),
                                       /*lstrip=*/0, /*special=*/false);
        if (len > 0) out.append(piece, len);

        llama_batch nb = llama_batch_get_one(&id, 1);
        if (llama_decode(g->lctx, nb) != 0) {
            LOGW("llama_decode (gen) failed at i=%d", i);
            break;
        }
    }

    // Strip leading whitespace Gemma sometimes emits.
    while (!out.empty() && (out.front() == ' ' || out.front() == '\n' || out.front() == '\t'))
        out.erase(out.begin());

    LOGI("gemma generate done: %zu chars: '%.120s'", out.size(), out.c_str());
    return env->NewStringUTF(out.c_str());
#else
    LOGI("gemma generate (stub): prompt=%zu bytes, max=%d", input.size(), maxTokens);
    std::string marker = "Input:\n";
    auto pos = input.rfind(marker);
    if (pos != std::string::npos) {
        std::string tail = input.substr(pos + marker.size());
        auto end = tail.find("<end_of_turn>");
        if (end != std::string::npos) tail = tail.substr(0, end);
        return env->NewStringUTF(tail.c_str());
    }
    return env->NewStringUTF("[stub clean]");
#endif
}

JNIEXPORT void JNICALL
Java_com_wispr_clone_GemmaBridge_nativeRelease(JNIEnv* /*env*/, jobject /*thiz*/, jlong ctxHandle) {
#ifdef WISPR_REAL_GEMMA
    if (ctxHandle == 0) return;
    auto* g = as_ctx(ctxHandle);
    LOGI("gemma release");
    if (g->sampler) llama_sampler_free(g->sampler);
    if (g->lctx)    llama_free(g->lctx);
    if (g->model)   llama_model_free(g->model);
    delete g;
#else
    LOGI("gemma release (stub)");
    delete reinterpret_cast<int*>(ctxHandle);
#endif
}

}  // extern "C"
