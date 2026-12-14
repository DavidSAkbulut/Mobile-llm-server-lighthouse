#include <jni.h>
#include <android/log.h>
#include <string>
#include <vector>
#include <atomic>
#include <unordered_map>
#include <mutex>

#include "llama.h"
#include "llama-cpp.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// Active generation contexts keyed by requestId
struct GenerationContext {
    llama_model* model = nullptr;
    llama_context* ctx = nullptr;
    std::atomic<bool> cancelled{false};
};

static std::unordered_map<std::string, llama_model*> g_models;
static std::unordered_map<std::string, GenerationContext*> g_active;
static std::mutex g_mutex;

extern "C" {

// ─── Model loading ────────────────────────────────────────────────────────────

JNIEXPORT jlong JNICALL
Java_com_januam_localllm_inference_engines_llamacpp_LlamaCppJni_nativeLoadModel(
        JNIEnv* env, jobject /*obj*/,
        jstring modelPath, jint contextLength, jint gpuLayers, jint threads)
{
    llama_backend_init();

    const char* path = env->GetStringUTFChars(modelPath, nullptr);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = gpuLayers;

    llama_model* model = llama_model_load_from_file(path, mparams);
    env->ReleaseStringUTFChars(modelPath, path);

    if (!model) {
        LOGE("Failed to load model");
        return 0L;
    }

    LOGI("Model loaded: n_params=%lld", (long long)llama_model_n_params(model));
    return reinterpret_cast<jlong>(model);
}

JNIEXPORT void JNICALL
Java_com_januam_localllm_inference_engines_llamacpp_LlamaCppJni_nativeUnloadModel(
        JNIEnv* /*env*/, jobject /*obj*/, jlong modelHandle)
{
    auto* model = reinterpret_cast<llama_model*>(modelHandle);
    if (model) {
        llama_model_free(model);
        LOGI("Model unloaded");
    }
}

// ─── Generation ───────────────────────────────────────────────────────────────

// Callback interface (called from Kotlin via JNI)
// tokenCallback(String token) → returns false to cancel
JNIEXPORT void JNICALL
Java_com_januam_localllm_inference_engines_llamacpp_LlamaCppJni_nativeGenerate(
        JNIEnv* env, jobject /*obj*/,
        jlong modelHandle,
        jstring requestId,
        jstring prompt,
        jint contextLength,
        jint threads,
        jfloat temperature,
        jfloat topP,
        jint maxTokens,
        jobject callback)   // LlamaCppJni.TokenCallback
{
    auto* model = reinterpret_cast<llama_model*>(modelHandle);
    if (!model) {
        LOGE("nativeGenerate: null model handle");
        return;
    }

    const char* reqId = env->GetStringUTFChars(requestId, nullptr);
    const char* promptStr = env->GetStringUTFChars(prompt, nullptr);
    std::string req(reqId), pmt(promptStr);
    env->ReleaseStringUTFChars(requestId, reqId);
    env->ReleaseStringUTFChars(prompt, promptStr);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(contextLength);
    cparams.n_threads = threads > 0 ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;

    llama_context* ctx = llama_new_context_with_model(model, cparams);
    if (!ctx) {
        LOGE("Failed to create context for request %s", req.c_str());
        return;
    }

    // Register active context for cancellation
    auto* gctx = new GenerationContext{model, ctx, false};
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_active[req] = gctx;
    }

    // Tokenize prompt
    const llama_vocab* vocab = llama_model_get_vocab(model);
    std::vector<llama_token> tokens(pmt.size() + 64);
    int n_tokens = llama_tokenize(vocab, pmt.c_str(), (int)pmt.size(),
                                   tokens.data(), (int)tokens.size(), true, true);
    if (n_tokens < 0) {
        LOGE("Tokenization failed");
        goto cleanup;
    }
    tokens.resize(n_tokens);

    {
        // Fill context batch
        llama_batch batch = llama_batch_get_one(tokens.data(), (int)tokens.size());
        if (llama_decode(ctx, batch) != 0) {
            LOGE("llama_decode failed on prompt");
            goto cleanup;
        }

        // Look up callback method
        jclass cbClass = env->GetObjectClass(callback);
        jmethodID onTokenId = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)Z");
        jmethodID onDoneId  = env->GetMethodID(cbClass, "onDone", "(II)V");

        llama_sampler* sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

        int n_generated = 0;
        while (n_generated < maxTokens && !gctx->cancelled.load()) {
            llama_token token = llama_sampler_sample(sampler, ctx, -1);
            llama_sampler_accept(sampler, token);

            if (llama_token_is_eog(vocab, token)) break;

            // Decode token to string
            char buf[256] = {};
            int len = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, true);
            if (len > 0) {
                buf[len] = '\0';
                jstring jToken = env->NewStringUTF(buf);
                jboolean cont = env->CallBooleanMethod(callback, onTokenId, jToken);
                env->DeleteLocalRef(jToken);
                if (!cont) break;
            }

            llama_token arr[1] = {token};
            llama_batch next = llama_batch_get_one(arr, 1);
            if (llama_decode(ctx, next) != 0) {
                LOGE("llama_decode failed on token %d", n_generated);
                break;
            }
            ++n_generated;
        }

        llama_sampler_free(sampler);
        env->CallVoidMethod(callback, onDoneId,
                            (jint)tokens.size(), (jint)n_generated);
    }

cleanup:
    llama_free(ctx);
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_active.erase(req);
    }
    delete gctx;
}

JNIEXPORT void JNICALL
Java_com_januam_localllm_inference_engines_llamacpp_LlamaCppJni_nativeCancel(
        JNIEnv* env, jobject /*obj*/, jstring requestId)
{
    const char* reqId = env->GetStringUTFChars(requestId, nullptr);
    std::string req(reqId);
    env->ReleaseStringUTFChars(requestId, reqId);

    std::lock_guard<std::mutex> lock(g_mutex);
    auto it = g_active.find(req);
    if (it != g_active.end()) {
        it->second->cancelled.store(true);
        LOGI("Cancelled request: %s", req.c_str());
    }
}

JNIEXPORT jlong JNICALL
Java_com_januam_localllm_inference_engines_llamacpp_LlamaCppJni_nativeModelMemoryBytes(
        JNIEnv* /*env*/, jobject /*obj*/, jlong modelHandle)
{
    auto* model = reinterpret_cast<llama_model*>(modelHandle);
    if (!model) return 0L;
    return static_cast<jlong>(llama_model_size(model));
}

} // extern "C"
