#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <mutex>
#include <string>
#include <vector>
#include "llama.h"

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ARION-LLAMA", __VA_ARGS__)

static std::mutex g_mutex;
static llama_model *g_model = nullptr;
static llama_context *g_ctx = nullptr;
static const llama_vocab *g_vocab = nullptr;
static bool g_backend_ready = false;
static uint32_t g_ctx_limit = 0;

static void release_locked() {
    if (g_ctx) { llama_free(g_ctx); g_ctx = nullptr; }
    if (g_model) { llama_model_free(g_model); g_model = nullptr; }
    g_vocab = nullptr;
    g_ctx_limit = 0;
}

static void throw_java(JNIEnv *env, const char *message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls) env->ThrowNew(cls, message);
}

extern "C" JNIEXPORT jstring JNICALL
Java_uz_arion_ai_ArionLlamaNative_nativeLoadModel(
        JNIEnv *env, jobject, jstring path_value, jint context_tokens) {
    if (!path_value) { throw_java(env, "Model fayli ko'rsatilmagan"); return nullptr; }
    const char *path = env->GetStringUTFChars(path_value, nullptr);
    if (!path) return nullptr;
    std::lock_guard<std::mutex> lock(g_mutex);
    release_locked();
    if (!g_backend_ready) { llama_backend_init(); g_backend_ready = true; }

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0; // A17 uchun CPU rejimi; GPU/NPU tezlatish alohida tekshiriladi.
    g_model = llama_model_load_from_file(path, mp);
    env->ReleaseStringUTFChars(path_value, path);
    if (!g_model) { throw_java(env, "GGUF modelini yuklab bo'lmadi. Fayl, RAM va model mosligini tekshiring."); return nullptr; }

    g_vocab = llama_model_get_vocab(g_model);
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(std::clamp(context_tokens, 512, 4096));
    g_ctx_limit = cp.n_ctx;
    cp.n_batch = std::min<uint32_t>(cp.n_ctx, 512);
    cp.n_ubatch = std::min<uint32_t>(cp.n_batch, 512);
    g_ctx = llama_init_from_model(g_model, cp);
    if (!g_ctx) {
        release_locked();
        throw_java(env, "Model uchun kontekst yaratilmadi. RAM yetishmasligi mumkin.");
        return nullptr;
    }
    return env->NewStringUTF(llama_model_get_vocab(g_model) ? "READY" : "ERROR");
}

extern "C" JNIEXPORT jstring JNICALL
Java_uz_arion_ai_ArionLlamaNative_nativeGenerate(
        JNIEnv *env, jobject, jstring prompt_value, jint max_new_tokens) {
    if (!prompt_value) { throw_java(env, "Savol bo'sh"); return nullptr; }
    const char *prompt_chars = env->GetStringUTFChars(prompt_value, nullptr);
    if (!prompt_chars) return nullptr;
    std::string prompt(prompt_chars);
    env->ReleaseStringUTFChars(prompt_value, prompt_chars);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_model || !g_ctx || !g_vocab) {
        throw_java(env, "ARION lokal modeli hali yuklanmagan");
        return nullptr;
    }
    const int32_t n_prompt = -llama_tokenize(g_vocab, prompt.c_str(),
            static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (n_prompt <= 0) { throw_java(env, "Savol tokenlarga ajratilmadi"); return nullptr; }
    const int32_t limit = std::clamp(max_new_tokens, 1, 512);
    const uint32_t n_ctx = g_ctx_limit;
    if (static_cast<uint64_t>(n_prompt) + limit > n_ctx) {
        throw_java(env, "Savol va javob uzunligi model kontekstidan oshib ketdi");
        return nullptr;
    }

    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt));
    if (llama_tokenize(g_vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
            tokens.data(), n_prompt, true, true) < 0) {
        throw_java(env, "Savol tokenizatsiyasi bajarilmadi"); return nullptr;
    }

    llama_batch_ext *batch = llama_batch_ext_init(g_ctx);
    if (!batch) { throw_java(env, "Inference batch ajratilmadi"); return nullptr; }
    llama_batch_ext_clear(batch);
    for (int32_t i = 0; i < n_prompt; ++i) {
        int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[i]);
        llama_pos pos = i;
        llama_batch_ext_set_pos(batch, idx, &pos);
    }
    llama_batch_ext_set_output_logits(batch, n_prompt - 1, true);

    std::string output;
    bool failed = llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0;
    int32_t position = n_prompt;
    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    llama_sampler *sampler = llama_sampler_chain_init(sp);
    if (!sampler) failed = true;
    if (sampler) llama_sampler_chain_add(sampler, llama_sampler_init_greedy());

    for (int i = 0; !failed && i < limit; ++i) {
        llama_token token = llama_sampler_sample(sampler, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, token)) break;
        char piece[512];
        int n = llama_token_to_piece(g_vocab, token, piece, sizeof(piece), 0, true);
        if (n < 0) { failed = true; break; }
        output.append(piece, static_cast<size_t>(n));

        llama_batch_ext_clear(batch);
        int32_t idx = llama_batch_ext_add_token(batch, 0, token);
        llama_pos pos = position++;
        llama_batch_ext_set_pos(batch, idx, &pos);
        llama_batch_ext_set_output_logits(batch, idx, true);
        if (llama_process(g_ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) failed = true;
    }

    if (sampler) llama_sampler_free(sampler);
    llama_batch_ext_free(batch);
    if (failed) { throw_java(env, "ARION lokal modelida inference xatosi yuz berdi"); return nullptr; }
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_uz_arion_ai_ArionLlamaNative_nativeRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    release_locked();
}
