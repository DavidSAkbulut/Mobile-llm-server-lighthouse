#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#ifdef LIGHTHOUSE_VULKAN
#include <vulkan/vulkan.h>
#endif

#include "llama.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static std::unordered_map<std::string, std::atomic<bool>*> g_cancel_flags;
static std::mutex g_mutex;
static std::once_flag g_backend_once;

static std::string jstring_to_std(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

// Length of the longest prefix of `s` that ends on a complete UTF-8 code point.
// Token pieces can split multi-byte characters (Turkish letters, emoji), so we hold
// back the incomplete tail until the next piece arrives.
static size_t complete_utf8_prefix(const std::string& s) {
    size_t i = s.size();
    size_t back = 0;
    while (i > 0 && back < 4) {
        unsigned char c = static_cast<unsigned char>(s[i - 1]);
        if ((c & 0xC0) != 0x80) {
            size_t need = (c & 0x80) == 0 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : 4;
            return (back + 1 >= need) ? s.size() : i - 1;
        }
        --i;
        ++back;
    }
    return s.size();
}

static std::string format_chat(const llama_model* model,
                               const std::vector<std::string>& roles,
                               const std::vector<std::string>& contents) {
    std::vector<llama_chat_message> msgs;
    size_t total = 0;
    for (size_t i = 0; i < roles.size(); ++i) {
        msgs.push_back({roles[i].c_str(), contents[i].c_str()});
        total += contents[i].size();
    }

    // Model's own template from GGUF metadata; ChatML when the model ships none.
    const char* tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl == nullptr) tmpl = "chatml";

    std::vector<char> buf(total * 2 + 256);
    int32_t n = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t)buf.size());
    if (n > (int32_t)buf.size()) {
        buf.resize(n);
        n = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t)buf.size());
    }
    if (n < 0) {
        LOGE("Chat template not supported, falling back to ChatML");
        n = llama_chat_apply_template("chatml", msgs.data(), msgs.size(), true, buf.data(), (int32_t)buf.size());
    }
    return n > 0 ? std::string(buf.data(), n) : std::string();
}

extern "C" {

// A loaded model and how many of its layers run on the GPU (0 = CPU only).
struct lh_model {
    llama_model* model;
    int32_t gpu_layers;
};

static lh_model* as_model(jlong handle) { return reinterpret_cast<lh_model*>(handle); }

// llama.cpp and ggml log to stderr, which Android drops; send it to logcat instead.
static void log_to_logcat(ggml_log_level level, const char* text, void*) {
    int prio = level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR
             : level == GGML_LOG_LEVEL_WARN  ? ANDROID_LOG_WARN
             : level == GGML_LOG_LEVEL_DEBUG ? ANDROID_LOG_DEBUG : ANDROID_LOG_INFO;
    __android_log_write(prio, "llama.cpp", text);
}

static void init_backend() {
    std::call_once(g_backend_once, [] {
        llama_log_set(log_to_logcat, nullptr);
        llama_backend_init();
    });
}

// Set when the GPU failed to load a model; later loads go straight to the CPU.
static std::atomic<bool> g_gpu_failed{false};

// Names of GPUs whose driver reports Vulkan 1.2 or newer. ggml-vulkan only checks the instance
// version, then uses 1.2 features on any device: on a 1.1 driver (seen on Adreno 710) those
// functions are null and loading a model crashes the app. Such GPUs are left out.
static const std::unordered_set<std::string>& vulkan12_devices() {
    static const std::unordered_set<std::string> names = [] {
        std::unordered_set<std::string> out;
#ifdef LIGHTHOUSE_VULKAN
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo info{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        info.pApplicationInfo = &app;
        VkInstance instance = VK_NULL_HANDLE;
        if (vkCreateInstance(&info, nullptr, &instance) != VK_SUCCESS) return out;
        uint32_t count = 0;
        vkEnumeratePhysicalDevices(instance, &count, nullptr);
        std::vector<VkPhysicalDevice> devices(count);
        vkEnumeratePhysicalDevices(instance, &count, devices.data());
        for (VkPhysicalDevice d : devices) {
            VkPhysicalDeviceProperties p;
            vkGetPhysicalDeviceProperties(d, &p);
            bool ok = p.apiVersion >= VK_API_VERSION_1_2;
            LOGI("Vulkan device %s: API %u.%u.%u%s", p.deviceName, VK_API_VERSION_MAJOR(p.apiVersion),
                 VK_API_VERSION_MINOR(p.apiVersion), VK_API_VERSION_PATCH(p.apiVersion), ok ? "" : " (below 1.2, not used)");
            if (ok) out.insert(p.deviceName);
        }
        vkDestroyInstance(instance, nullptr);
#endif
        return out;
    }();
    return names;
}

static bool usable_gpu(ggml_backend_dev_t dev) {
    auto type = ggml_backend_dev_type(dev);
    if (type != GGML_BACKEND_DEVICE_TYPE_GPU && type != GGML_BACKEND_DEVICE_TYPE_IGPU) return false;
    const char* desc = ggml_backend_dev_description(dev);
    return desc && vulkan12_devices().count(desc) > 0;
}

static bool has_gpu() {
    init_backend();
    if (g_gpu_failed.load()) return false;
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        if (usable_gpu(ggml_backend_dev_get(i))) return true;
    }
    return false;
}

// gpuLayers: 0 = CPU only, < 0 = all layers on the GPU. A GPU load that fails is retried on the CPU.
JNIEXPORT jlong JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeLoadModel(
        JNIEnv* env, jobject, jstring modelPath, jint /*contextLength*/, jint gpuLayers, jint /*threads*/) {
    init_backend();
    std::string path = jstring_to_std(env, modelPath);
    bool want_gpu = gpuLayers != 0 && has_gpu();

    static ggml_backend_dev_t no_devices[] = { nullptr };
    llama_model* model = nullptr;
    std::vector<ggml_backend_dev_t> gpus;
    if (want_gpu) {
        for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
            if (usable_gpu(ggml_backend_dev_get(i))) gpus.push_back(ggml_backend_dev_get(i));
        }
        gpus.push_back(nullptr);
        llama_model_params mparams = llama_model_default_params();
        mparams.devices = gpus.data();
        mparams.n_gpu_layers = gpuLayers;
        model = llama_model_load_from_file(path.c_str(), mparams);
        if (!model) {
            LOGE("GPU load failed, using the CPU from now on: %s", path.c_str());
            g_gpu_failed.store(true);
        }
    }
    bool on_gpu = model != nullptr;
    if (!model) {
        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = 0;
        mparams.devices = no_devices;
        model = llama_model_load_from_file(path.c_str(), mparams);
    }
    if (!model) {
        LOGE("Failed to load model: %s", path.c_str());
        return 0L;
    }
    int32_t n_layer = llama_model_n_layer(model);
    int32_t gpu = on_gpu ? (gpuLayers < 0 || gpuLayers > n_layer ? n_layer : gpuLayers) : 0;
    LOGI("Model loaded: n_params=%llu, gpu layers %d/%d", (unsigned long long)llama_model_n_params(model), gpu, n_layer);
    return reinterpret_cast<jlong>(new lh_model{model, gpu});
}

JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeUnloadModel(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    if (!m) return;
    llama_model_free(m->model);
    delete m;
}

JNIEXPORT jboolean JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeGpuFailed(JNIEnv*, jobject) {
    return g_gpu_failed.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeModelContextTrain(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    return m ? llama_model_n_ctx_train(m->model) : 0;
}

JNIEXPORT jint JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeModelGpuLayers(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    return m ? m->gpu_layers : 0;
}

// GPUs ggml can use, one "description\tmemoryBytes" entry each. Empty without a Vulkan 1.2 GPU.
JNIEXPORT jobjectArray JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeGpuDevices(JNIEnv* env, jobject) {
    init_backend();
    std::vector<std::string> out;
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!usable_gpu(dev)) continue;
        size_t free_mem = 0, total_mem = 0;
        ggml_backend_dev_memory(dev, &free_mem, &total_mem);
        const char* desc = ggml_backend_dev_description(dev);
        out.push_back(std::string(desc ? desc : ggml_backend_dev_name(dev)) + "\t" + std::to_string(total_mem));
    }
    jobjectArray arr = env->NewObjectArray((jsize)out.size(), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < out.size(); ++i) {
        jstring s = env->NewStringUTF(out[i].c_str());
        env->SetObjectArrayElement(arr, (jsize)i, s);
        env->DeleteLocalRef(s);
    }
    return arr;
}
// Blocks the calling thread until generation ends. Tokens are delivered as UTF-8 bytes
// through callback.onToken([B)Z; returning false stops generation.
JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeGenerate(
        JNIEnv* env, jobject,
        jlong modelHandle, jstring requestId,
        jobjectArray roles, jobjectArray contents,
        jint contextLength, jint threads,
        jfloat temperature, jfloat topP, jint maxTokens,
        jobject callback) {
    lh_model* handle = as_model(modelHandle);
    llama_model* model = handle ? handle->model : nullptr;
    jclass cbClass = env->GetObjectClass(callback);
    jmethodID onToken = env->GetMethodID(cbClass, "onToken", "([B)Z");
    jmethodID onDone = env->GetMethodID(cbClass, "onDone", "(II)V");
    jmethodID onError = env->GetMethodID(cbClass, "onError", "(Ljava/lang/String;)V");

    auto fail = [&](const char* msg) {
        LOGE("%s", msg);
        jstring jmsg = env->NewStringUTF(msg);
        env->CallVoidMethod(callback, onError, jmsg);
        env->DeleteLocalRef(jmsg);
    };

    if (!model) { fail("No model loaded"); return; }

    std::string req = jstring_to_std(env, requestId);
    std::vector<std::string> roleVec, contentVec;
    jsize n_msgs = env->GetArrayLength(roles);
    for (jsize i = 0; i < n_msgs; ++i) {
        auto r = (jstring)env->GetObjectArrayElement(roles, i);
        auto c = (jstring)env->GetObjectArrayElement(contents, i);
        roleVec.push_back(jstring_to_std(env, r));
        contentVec.push_back(jstring_to_std(env, c));
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }

    std::string prompt = format_chat(model, roleVec, contentVec);
    if (prompt.empty()) { fail("Failed to apply chat template"); return; }

    const llama_vocab* vocab = llama_model_get_vocab(model);
    int n_prompt = -llama_tokenize(vocab, prompt.c_str(), (int32_t)prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> tokens(n_prompt);
    if (llama_tokenize(vocab, prompt.c_str(), (int32_t)prompt.size(), tokens.data(), n_prompt, true, true) < 0) {
        fail("Tokenization failed");
        return;
    }
    // contextLength is the most this phone allows; the model's own limit may be lower.
    int32_t max_ctx = contextLength;
    int32_t n_ctx_train = llama_model_n_ctx_train(model);
    if (n_ctx_train > 0 && n_ctx_train < max_ctx) max_ctx = n_ctx_train;
    if (n_prompt >= max_ctx) {
        // "context_length_exceeded:" lets the engine tell this apart from other errors.
        std::string msg = "context_length_exceeded:The request is " + std::to_string(n_prompt) +
            " tokens, but this model on this phone accepts at most " + std::to_string(max_ctx - 1) +
            ". Shorten the conversation or the system prompt.";
        fail(msg.c_str());
        return;
    }
    // Allocate only what this request can use: the KV cache grows with n_ctx.
    int64_t want = (int64_t)n_prompt + (maxTokens > 0 ? maxTokens : 2048) + 1;
    int32_t n_ctx = (int32_t)(want < max_ctx ? want : max_ctx);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = (uint32_t)n_ctx;
    cparams.n_batch = (uint32_t)n_prompt;
    cparams.n_threads = threads > 0 ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;

    llama_context* ctx = llama_init_from_model(model, cparams);
    if (!ctx) { fail("Failed to create llama context"); return; }

    std::atomic<bool> cancelled{false};
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_cancel_flags[req] = &cancelled;
    }

    llama_sampler* sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    int n_generated = 0;
    std::string pending;
    bool ok = llama_decode(ctx, llama_batch_get_one(tokens.data(), n_prompt)) == 0;
    if (!ok) fail("llama_decode failed on prompt");

    while (ok && n_generated < maxTokens && n_prompt + n_generated < n_ctx && !cancelled.load()) {
        llama_token token = llama_sampler_sample(sampler, ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) break;

        char piece[256];
        int len = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (len > 0) pending.append(piece, len);

        size_t ready = complete_utf8_prefix(pending);
        if (ready > 0) {
            jbyteArray bytes = env->NewByteArray((jsize)ready);
            env->SetByteArrayRegion(bytes, 0, (jsize)ready, reinterpret_cast<const jbyte*>(pending.data()));
            jboolean keepGoing = env->CallBooleanMethod(callback, onToken, bytes);
            env->DeleteLocalRef(bytes);
            pending.erase(0, ready);
            if (!keepGoing) break;
        }

        ++n_generated;
        if (llama_decode(ctx, llama_batch_get_one(&token, 1)) != 0) {
            fail("llama_decode failed during generation");
            ok = false;
        }
    }

    llama_sampler_free(sampler);
    llama_free(ctx);
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_cancel_flags.erase(req);
    }
    if (ok) env->CallVoidMethod(callback, onDone, (jint)n_prompt, (jint)n_generated);
}

JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeCancel(
        JNIEnv* env, jobject, jstring requestId) {
    std::string req = jstring_to_std(env, requestId);
    std::lock_guard<std::mutex> lock(g_mutex);
    auto it = g_cancel_flags.find(req);
    if (it != g_cancel_flags.end()) it->second->store(true);
}

JNIEXPORT jlong JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeModelMemoryBytes(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    return m ? (jlong)llama_model_size(m->model) : 0L;
}

} // extern "C"
