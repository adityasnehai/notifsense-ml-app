#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>
#include <mutex>
#include <string>
#include <vector>

#if defined(NOTIFSENSE_USE_LLAMA)
#include "llama.h"
#endif

namespace {

constexpr const char* kTag = "llama_jni";
constexpr int32_t kMinCtxTokens = 256;
constexpr int32_t kMaxCtxTokens = 4096;
constexpr int32_t kMaxBatchTokens = 512;
constexpr size_t kMaxOutputChars = 1024;

struct RuntimeHandle {
    std::string model_path;
    int threads = 1;
    int ctx_tokens = 1024;
#if defined(NOTIFSENSE_USE_LLAMA)
    llama_model* model = nullptr;
    llama_context* context = nullptr;
    const llama_vocab* vocab = nullptr;
#endif
};

jlong to_jlong(RuntimeHandle* handle) {
    return reinterpret_cast<jlong>(handle);
}

RuntimeHandle* from_jlong(jlong value) {
    return reinterpret_cast<RuntimeHandle*>(value);
}

std::string from_jstring(JNIEnv* env, jstring value) {
    if (env == nullptr || value == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

void log_message(int priority, const char* message) {
    __android_log_print(priority, kTag, "%s", message != nullptr ? message : "<null>");
}

#if defined(NOTIFSENSE_USE_LLAMA)
std::once_flag g_backend_init_flag;

int32_t clamp_ctx_tokens(int32_t ctx_tokens) {
    return std::clamp(ctx_tokens, kMinCtxTokens, kMaxCtxTokens);
}

int32_t clamp_threads(int32_t threads) {
    return std::clamp(threads, 1, 8);
}

std::vector<llama_token> tokenize_prompt(const llama_vocab* vocab, const std::string& prompt) {
    if (vocab == nullptr || prompt.empty()) {
        return {};
    }

    std::vector<llama_token> tokens(static_cast<size_t>(prompt.size()) + 8);
    int32_t count = llama_tokenize(
        vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        true,
        true
    );
    if (count == std::numeric_limits<int32_t>::min()) {
        return {};
    }
    if (count < 0) {
        const int32_t required = -count;
        tokens.resize(static_cast<size_t>(required));
        count = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true
        );
        if (count != required) {
            return {};
        }
    }

    tokens.resize(static_cast<size_t>(count));
    return tokens;
}

bool decode_tokens(llama_context* context, const std::vector<llama_token>& tokens) {
    if (context == nullptr || tokens.empty()) {
        return false;
    }

    int32_t n_batch = static_cast<int32_t>(llama_n_batch(context));
    if (n_batch <= 0) {
        n_batch = 64;
    }
    n_batch = std::min(n_batch, kMaxBatchTokens);

    for (size_t offset = 0; offset < tokens.size(); offset += static_cast<size_t>(n_batch)) {
        const int32_t chunk = static_cast<int32_t>(
            std::min(tokens.size() - offset, static_cast<size_t>(n_batch))
        );
        llama_batch batch = llama_batch_get_one(
            const_cast<llama_token*>(tokens.data() + offset),
            chunk
        );
        if (llama_decode(context, batch) != 0) {
            return false;
        }
    }
    return true;
}

std::string token_to_piece(const llama_vocab* vocab, llama_token token) {
    if (vocab == nullptr) {
        return {};
    }

    std::string piece;
    piece.resize(32);
    int n_chars = llama_token_to_piece(vocab, token, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
    if (n_chars < 0) {
        const int needed = -n_chars;
        piece.resize(static_cast<size_t>(needed));
        n_chars = llama_token_to_piece(vocab, token, piece.data(), static_cast<int32_t>(piece.size()), 0, false);
    }
    if (n_chars <= 0) {
        return {};
    }
    piece.resize(static_cast<size_t>(n_chars));
    return piece;
}

llama_sampler* create_sampler(float temperature, float top_p) {
    llama_sampler_chain_params params = llama_sampler_chain_default_params();
    params.no_perf = true;
    llama_sampler* sampler = llama_sampler_chain_init(params);
    if (sampler == nullptr) {
        return nullptr;
    }

    const float t = std::clamp(temperature, 0.0f, 1.5f);
    const float p = std::clamp(top_p, 0.1f, 1.0f);
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(p, 1));
    if (t <= 0.01f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(t));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }
    return sampler;
}

void free_runtime(RuntimeHandle* runtime) {
    if (runtime == nullptr) {
        return;
    }
    if (runtime->context != nullptr) {
        llama_free(runtime->context);
        runtime->context = nullptr;
    }
    if (runtime->model != nullptr) {
        llama_model_free(runtime->model);
        runtime->model = nullptr;
    }
    runtime->vocab = nullptr;
}
#endif

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notifsense_llm_LlamaNativeBridge_nativeSupportsBackend(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
#if defined(NOTIFSENSE_USE_LLAMA)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_notifsense_llm_LlamaNativeBridge_nativeInit(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring modelPath,
    jint threads,
    jint ctxTokens
) {
    if (env == nullptr) {
        return 0L;
    }

    const std::string path = from_jstring(env, modelPath);
    if (path.empty()) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "nativeInit called with empty model path.");
        return 0L;
    }

#if !defined(NOTIFSENSE_USE_LLAMA)
    (void)threads;
    (void)ctxTokens;
    log_message(ANDROID_LOG_WARN, "nativeInit: llama backend unavailable in this build.");
    return 0L;
#else
    std::call_once(g_backend_init_flag, [] {
        llama_backend_init();
        log_message(ANDROID_LOG_INFO, "llama backend initialized.");
    });

    auto* runtime = new RuntimeHandle();
    runtime->model_path = path;
    runtime->threads = clamp_threads(threads);
    runtime->ctx_tokens = clamp_ctx_tokens(ctxTokens);

    llama_model_params model_params = llama_model_default_params();
    model_params.n_gpu_layers = 0;
    model_params.use_mmap = true;
    model_params.use_mlock = false;

    runtime->model = llama_model_load_from_file(path.c_str(), model_params);
    if (runtime->model == nullptr) {
        log_message(ANDROID_LOG_ERROR, "nativeInit: failed to load GGUF model.");
        delete runtime;
        return 0L;
    }

    llama_context_params context_params = llama_context_default_params();
    context_params.n_ctx = static_cast<uint32_t>(runtime->ctx_tokens);
    context_params.n_batch = static_cast<uint32_t>(std::min(runtime->ctx_tokens, kMaxBatchTokens));
    context_params.n_ubatch = context_params.n_batch;
    context_params.n_threads = runtime->threads;
    context_params.n_threads_batch = runtime->threads;
    context_params.no_perf = true;

    runtime->context = llama_init_from_model(runtime->model, context_params);
    if (runtime->context == nullptr) {
        log_message(ANDROID_LOG_ERROR, "nativeInit: failed to create llama context.");
        free_runtime(runtime);
        delete runtime;
        return 0L;
    }

    runtime->vocab = llama_model_get_vocab(runtime->model);
    if (runtime->vocab == nullptr) {
        log_message(ANDROID_LOG_ERROR, "nativeInit: failed to read model vocab.");
        free_runtime(runtime);
        delete runtime;
        return 0L;
    }

    return to_jlong(runtime);
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notifsense_llm_LlamaNativeBridge_nativeGenerate(
    JNIEnv* env,
    jobject /*thiz*/,
    jlong handle,
    jstring prompt,
    jint maxTokens,
    jfloat temperature,
    jfloat topP,
    jstring stop
) {
    if (env == nullptr) {
        return nullptr;
    }

    auto* runtime = from_jlong(handle);
    if (runtime == nullptr) {
        return nullptr;
    }

    const std::string prompt_text = from_jstring(env, prompt);
    const std::string stop_text = from_jstring(env, stop);
    if (prompt_text.empty()) return nullptr;

#if !defined(NOTIFSENSE_USE_LLAMA)
    (void)maxTokens;
    (void)temperature;
    (void)topP;
    (void)stop_text;
    return nullptr;
#else
    if (runtime->context == nullptr || runtime->model == nullptr || runtime->vocab == nullptr) {
        return nullptr;
    }

    llama_memory_clear(llama_get_memory(runtime->context), false);
    llama_set_n_threads(runtime->context, runtime->threads, runtime->threads);

    auto prompt_tokens = tokenize_prompt(runtime->vocab, prompt_text);
    if (prompt_tokens.empty()) {
        log_message(ANDROID_LOG_WARN, "nativeGenerate: failed to tokenize prompt.");
        return nullptr;
    }

    const uint32_t context_window = llama_n_ctx(runtime->context);
    if (context_window <= 8) {
        return nullptr;
    }
    const size_t max_prompt_tokens = static_cast<size_t>(context_window - 8);
    if (prompt_tokens.size() > max_prompt_tokens) {
        prompt_tokens.erase(prompt_tokens.begin(), prompt_tokens.end() - static_cast<std::ptrdiff_t>(max_prompt_tokens));
    }

    if (!decode_tokens(runtime->context, prompt_tokens)) {
        log_message(ANDROID_LOG_WARN, "nativeGenerate: prompt decode failed.");
        return nullptr;
    }

    llama_sampler* sampler = create_sampler(temperature, topP);
    if (sampler == nullptr) {
        return nullptr;
    }

    const int32_t token_limit = std::clamp(static_cast<int32_t>(maxTokens), 1, 128);
    std::string generated;
    generated.reserve(static_cast<size_t>(token_limit * 8));

    for (int32_t i = 0; i < token_limit; ++i) {
        const llama_token next_token = llama_sampler_sample(sampler, runtime->context, -1);
        if (next_token == LLAMA_TOKEN_NULL || llama_vocab_is_eog(runtime->vocab, next_token)) {
            break;
        }

        llama_sampler_accept(sampler, next_token);
        generated += token_to_piece(runtime->vocab, next_token);

        if (!stop_text.empty()) {
            const std::size_t stop_index = generated.find(stop_text);
            if (stop_index != std::string::npos) {
                generated.erase(stop_index);
                break;
            }
        }
        if (generated.size() >= kMaxOutputChars) {
            break;
        }

        llama_token token_for_decode = next_token;
        llama_batch batch = llama_batch_get_one(&token_for_decode, 1);
        if (llama_decode(runtime->context, batch) != 0) {
            break;
        }
    }

    llama_sampler_free(sampler);
    if (generated.empty()) {
        return nullptr;
    }
    return env->NewStringUTF(generated.c_str());
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_notifsense_llm_LlamaNativeBridge_nativeFree(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong handle
) {
    auto* runtime = from_jlong(handle);
#if defined(NOTIFSENSE_USE_LLAMA)
    free_runtime(runtime);
#endif
    delete runtime;
}
