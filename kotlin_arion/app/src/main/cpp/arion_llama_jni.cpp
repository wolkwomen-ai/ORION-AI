#include <jni.h>
#include <android/log.h>
#include "llama.h"
#include <algorithm>
#include <cstdint>
#include <mutex>
#include <string>
#include <vector>

#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "ARION_LLAMA", __VA_ARGS__)

struct ArionContext {
    llama_model* model = nullptr;
    llama_context* context = nullptr;
    const llama_vocab* vocab = nullptr;
    std::mutex mutex;
};

static std::once_flag backend_once;

extern "C" JNIEXPORT jlong JNICALL
Java_uz_arion_ai_ArionLlamaEngine_nativeLoadModel(
    JNIEnv* env, jobject, jstring jpath, jint threads, jint context_size) {
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return 0;
    std::call_once(backend_once, [] { llama_backend_init(); });

    auto* state = new ArionContext();
    llama_model_params model_params = llama_model_default_params();
    state->model = llama_model_load_from_file(path, model_params);
    env->ReleaseStringUTFChars(jpath, path);
    if (!state->model) {
        LOGE("GGUF model load failed");
        delete state;
        return 0;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(std::max(512, context_size));
    ctx_params.n_batch = 128;
    ctx_params.n_threads = std::max(1, threads);
    ctx_params.n_threads_batch = std::max(1, threads);
    state->context = llama_init_from_model(state->model, ctx_params);
    if (!state->context) {
        llama_model_free(state->model);
        delete state;
        return 0;
    }
    state->vocab = llama_model_get_vocab(state->model);
    return reinterpret_cast<jlong>(state);
}

extern "C" JNIEXPORT jstring JNICALL
Java_uz_arion_ai_ArionLlamaEngine_nativeGenerate(
    JNIEnv* env, jobject, jlong handle, jstring jprompt, jint max_tokens) {
    auto* state = reinterpret_cast<ArionContext*>(handle);
    if (!state || !state->context || !state->vocab) return env->NewStringUTF("Lokal model yuklanmagan.");
    const char* prompt_chars = env->GetStringUTFChars(jprompt, nullptr);
    if (!prompt_chars) return env->NewStringUTF("Savol matnini o‘qib bo‘lmadi.");
    const std::string prompt(prompt_chars);
    env->ReleaseStringUTFChars(jprompt, prompt_chars);

    std::lock_guard<std::mutex> guard(state->mutex);
    const int32_t needed = -llama_tokenize(state->vocab, prompt.c_str(),
        static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (needed <= 0 || needed > 8192) return env->NewStringUTF("Savol kontekst hajmidan katta.");
    std::vector<llama_token> tokens(static_cast<size_t>(needed));
    const int32_t token_count = llama_tokenize(state->vocab, prompt.c_str(),
        static_cast<int32_t>(prompt.size()), tokens.data(), needed, true, true);
    if (token_count < 0) return env->NewStringUTF("Savol tokenlarga ajratilmadi.");
    tokens.resize(static_cast<size_t>(token_count));
    // Keep the prompt below the 1024-token context on low-RAM Android phones.
    if (tokens.size() > 900) tokens.erase(tokens.begin(), tokens.end() - 900);

    llama_memory_clear(llama_get_memory(state->context), true);
    // Decode prompts in <=128-token batches to reduce temporary memory use.
    llama_batch batch = llama_batch_init(128, 0, 1);
    bool prompt_ok = true;
    for (int32_t offset = 0; offset < static_cast<int32_t>(tokens.size()); offset += 128) {
        const int32_t count = std::min(128, static_cast<int32_t>(tokens.size()) - offset);
        for (int32_t i = 0; i < count; ++i) {
            const int32_t position = offset + i;
            batch.token[i] = tokens[static_cast<size_t>(position)];
            batch.pos[i] = position;
            batch.n_seq_id[i] = 1;
            batch.seq_id[i][0] = 0;
            batch.logits[i] = (position == static_cast<int32_t>(tokens.size()) - 1);
        }
        batch.n_tokens = count;
        if (llama_decode(state->context, batch) != 0) {
            prompt_ok = false;
            break;
        }
    }
    if (!prompt_ok) {
        llama_batch_free(batch);
        return env->NewStringUTF("Model savolni qayta ishlay olmadi.");
    }

    auto sampler_params = llama_sampler_chain_default_params();
    llama_sampler* sampler = llama_sampler_chain_init(sampler_params);
    llama_sampler_chain_add(sampler, llama_sampler_init_penalties(64, 1.12f, 0.0f, 0.0f));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(0.88f, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(0.60f));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(42));

    std::string output;
    const int32_t limit = std::max(16, std::min(512, static_cast<int32_t>(max_tokens)));
    int32_t position = static_cast<int32_t>(tokens.size());
    for (int32_t step = 0; step < limit; ++step) {
        const llama_token token = llama_sampler_sample(sampler, state->context, -1);
        llama_sampler_accept(sampler, token);
        if (llama_vocab_is_eog(state->vocab, token)) break;

        char piece[256];
        const int32_t piece_size = llama_token_to_piece(state->vocab, token, piece,
            sizeof(piece), 0, true);
        if (piece_size > 0) output.append(piece, static_cast<size_t>(piece_size));

        batch.token[0] = token;
        batch.pos[0] = position++;
        batch.n_seq_id[0] = 1;
        batch.seq_id[0][0] = 0;
        batch.logits[0] = true;
        batch.n_tokens = 1;
        if (llama_decode(state->context, batch) != 0) break;
    }
    llama_sampler_free(sampler);
    llama_batch_free(batch);
    if (output.empty()) output = "Model javob yarata olmadi.";
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_uz_arion_ai_ArionLlamaEngine_nativeFreeModel(JNIEnv*, jobject, jlong handle) {
    auto* state = reinterpret_cast<ArionContext*>(handle);
    if (!state) return;
    if (state->context) llama_free(state->context);
    if (state->model) llama_model_free(state->model);
    delete state;
}
