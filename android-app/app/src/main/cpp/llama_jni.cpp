#include <jni.h>
#include <android/log.h>
#include <sys/system_properties.h>
#include <dlfcn.h>
#include <unistd.h>
#include <cstdio>
#include <thread>
#include <cstring>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>
#ifdef LIGHTHOUSE_VULKAN
#include <vulkan/vulkan.h>
#endif

#include "llama.h"
#include "gguf.h"
#include "speculative.h"

#define LOG_TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static std::unordered_map<std::string, std::atomic<bool>*> g_cancel_flags;
static constexpr int32_t PROMPT_BATCH = 512;

// On an OpenCL GPU one slice is one long burst of GPU work, and while it runs the screen cannot
// draw (a 512-token slice froze an Adreno 710 phone). Smaller slices with a short pause between
// them leave the GPU to the screen in between. Tunable for testing with
// `adb shell setprop debug.lighthouse.cl_slice 64` and `debug.lighthouse.cl_pause_ms 4`.
static constexpr int32_t OPENCL_PROMPT_SLICE = 64;
static constexpr int32_t OPENCL_SLICE_PAUSE_MS = 4;

/** An integer Android system property, or [fallback] when unset or out of [lo, hi]. */
static int32_t prop_int(const char* name, int32_t fallback, int32_t lo, int32_t hi) {
    char value[PROP_VALUE_MAX] = {0};
    if (__system_property_get(name, value) <= 0) return fallback;
    char* end = nullptr;
    long v = strtol(value, &end, 10);
    if (end == value || v < lo || v > hi) return fallback;
    return (int32_t)v;
}

// Cancels that came before their request reached native code (a client that left at once).
// Kept briefly, under g_mutex; a request starting with one of these ids stops right away.
static std::unordered_map<std::string, std::chrono::steady_clock::time_point> g_early_cancels;

// Registers [flag] for [req]; returns true when [req] was already cancelled. Call under g_mutex.
static bool register_cancel_flag(const std::string& req, std::atomic<bool>* flag) {
    g_cancel_flags[req] = flag;
    auto it = g_early_cancels.find(req);
    if (it == g_early_cancels.end()) return false;
    g_early_cancels.erase(it);
    flag->store(true);
    return true;
}

// CPU features of the ggml CPU variant picked for this phone, e.g. "DOTPROD FP16_VA MATMUL_INT8".
static std::string g_cpu_features;

// Loads the ggml backends (the best CPU variant for this CPU, Vulkan) from this library's folder.
static void load_backends() {
    Dl_info info{};
    if (dladdr(reinterpret_cast<void*>(&load_backends), &info) && info.dli_fname) {
        std::string path(info.dli_fname);
        size_t slash = path.rfind('/');
        ggml_backend_load_all_from_path(slash == std::string::npos ? "." : path.substr(0, slash).c_str());
    } else {
        ggml_backend_load_all();
    }
    ggml_backend_reg_t cpu = ggml_backend_reg_by_name("CPU");
    auto get = cpu ? reinterpret_cast<ggml_backend_get_features_t>(
        ggml_backend_reg_get_proc_address(cpu, "ggml_backend_get_features")) : nullptr;
    if (get) {
        for (ggml_backend_feature* f = get(cpu); f && f->name; ++f) {
            if (std::strcmp(f->value, "1") != 0 || std::strcmp(f->name, "NEON") == 0 || std::strcmp(f->name, "ARM_FMA") == 0) continue;
            if (!g_cpu_features.empty()) g_cpu_features += ' ';
            g_cpu_features += f->name;
        }
    }
    LOGI("ggml backends: %zu, CPU features: %s", ggml_backend_reg_count(),
         g_cpu_features.empty() ? "baseline ARMv8" : g_cpu_features.c_str());
}

// ggml writes fatal errors (GGML_ABORT) to stderr, which Android drops; copy it to logcat.
static void stderr_to_logcat() {
    static int fds[2];
    if (pipe(fds) != 0) return;
    setvbuf(stderr, nullptr, _IONBF, 0);
    dup2(fds[1], STDERR_FILENO);
    std::thread([] {
        char line[1024];
        ssize_t n;
        while ((n = read(fds[0], line, sizeof(line) - 1)) > 0) {
            line[n] = '\0';
            __android_log_write(ANDROID_LOG_ERROR, "llama.cpp", line);
        }
    }).detach();
}

extern "C" JNIEXPORT jint JNI_OnLoad(JavaVM*, void*) {
    stderr_to_logcat();
    load_backends();
    return JNI_VERSION_1_6;
}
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

// The context of the last finished request, kept so the next one can skip the part of its
// prompt it shares with it (a chat resends the whole conversation each turn; an agent resends
// the same long system prompt). tokens is exactly what the context's KV cache holds.
struct lh_cached_ctx {
    llama_context* ctx = nullptr;
    std::vector<llama_token> tokens;
    int32_t n_ctx = 0;
    int32_t n_batch = 0;
};

// A loaded model and how many of its layers run on the GPU (0 = CPU only).
struct lh_model {
    llama_model* model;
    int32_t gpu_layers;
    bool opencl; // layers on the OpenCL GPU
    int32_t remote_layers = 0; // layers on other phones (mesh layer split)
    std::mutex cache_mutex;
    lh_cached_ctx cache; // empty while a request has it checked out
};

// Takes the cached context if it fits this request; requests running at the same time get
// their own fresh context instead.
static lh_cached_ctx take_cached(lh_model* m, int32_t need_ctx, int32_t n_batch) {
    std::lock_guard<std::mutex> lock(m->cache_mutex);
    lh_cached_ctx out;
    std::swap(out, m->cache);
    if (out.ctx && (out.n_ctx < need_ctx || out.n_batch != n_batch)) {
        llama_free(out.ctx);
        out = lh_cached_ctx{};
    }
    return out;
}

// Hands a context back for the next request; the newest one wins.
static void return_cached(lh_model* m, lh_cached_ctx c) {
    std::lock_guard<std::mutex> lock(m->cache_mutex);
    if (m->cache.ctx) llama_free(m->cache.ctx);
    m->cache = std::move(c);
}

// How many leading tokens two prompts share.
static size_t common_prefix(const std::vector<llama_token>& a, const std::vector<llama_token>& b) {
    size_t n = std::min(a.size(), b.size()), i = 0;
    while (i < n && a[i] == b[i]) ++i;
    return i;
}

// Size a new context for the request and a little more, so the next turn of the same
// conversation (a bit longer) still fits and keeps the cache.
static int32_t round_ctx(int64_t want, int32_t max_ctx) {
    int64_t rounded = (want + 1023) / 1024 * 1024;
    return (int32_t)(rounded < max_ctx ? rounded : max_ctx);
}

// The draft model's context for one request, holding the prompt (its cached start reused).
// Empty when it cannot be set up: the request then runs without a draft.
static lh_cached_ctx draft_context(lh_model* draft, int32_t n_ctx, int32_t n_batch, int32_t n_threads,
                                   const std::vector<llama_token>& prompt, std::atomic<bool>& cancelled) {
    lh_cached_ctx slot = take_cached(draft, n_ctx, n_batch);
    if (!slot.ctx) {
        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = (uint32_t)n_ctx;
        cparams.n_batch = (uint32_t)n_batch;
        cparams.n_ubatch = (uint32_t)n_batch;
        slot.ctx = llama_init_from_model(draft->model, cparams);
        if (!slot.ctx) return slot;
        slot.n_ctx = n_ctx;
        slot.n_batch = n_batch;
    }
    llama_set_n_threads(slot.ctx, n_threads, n_threads);
    llama_memory_t mem = llama_get_memory(slot.ctx);
    size_t reuse = common_prefix(slot.tokens, prompt);
    if ((reuse > 0 && llama_memory_seq_pos_min(mem, 0) > 0) || !llama_memory_seq_rm(mem, -1, (llama_pos)reuse, -1)) {
        llama_memory_clear(mem, true);
        reuse = 0;
    }
    slot.tokens.assign(prompt.begin(), prompt.begin() + (std::ptrdiff_t)reuse);
    for (size_t i = reuse; i < prompt.size() && !cancelled.load(); i += (size_t)n_batch) {
        int32_t n = (int32_t)std::min(prompt.size() - i, (size_t)n_batch);
        if (llama_decode(slot.ctx, llama_batch_get_one(const_cast<llama_token*>(prompt.data()) + i, n)) != 0) {
            llama_memory_clear(mem, true);
            slot.tokens.clear();
            return_cached(draft, std::move(slot));
            return lh_cached_ctx{};
        }
        slot.tokens.insert(slot.tokens.end(), prompt.begin() + (std::ptrdiff_t)i, prompt.begin() + (std::ptrdiff_t)i + n);
    }
    return slot;
}

// Context settings the GPU needs. Adreno's OpenCL compiler crashes (in its 64-bit integer
// emulation pass) on ggml's flash-attention kernel, killing the app, so attention runs
// without it there. Costs a little memory, nothing else.
static void apply_gpu_quirks(llama_context_params& cparams, const lh_model* m) {
    if (m && m->opencl) cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
}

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
// functions are null and loading a model crashes the app. Such GPUs are left out. (Mapping the
// 1.2 features to 1.1 extensions gets further, but Adreno 710's 1.1 driver then fails to build
// some of ggml's compute pipelines, so these GPUs stay on the CPU for now.)
static const std::unordered_set<std::string>& usable_vulkan_devices() {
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
                 VK_API_VERSION_MINOR(p.apiVersion), VK_API_VERSION_PATCH(p.apiVersion),
                 ok ? "" : " (below 1.2, not used)");
            if (ok) out.insert(p.deviceName);
        }
        vkDestroyInstance(instance, nullptr);
#endif
        return out;
    }();
    return names;
}

static bool is_gpu(ggml_backend_dev_t dev) {
    auto type = ggml_backend_dev_type(dev);
    return type == GGML_BACKEND_DEVICE_TYPE_GPU || type == GGML_BACKEND_DEVICE_TYPE_IGPU;
}

static bool is_opencl(ggml_backend_dev_t dev) {
    ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(dev);
    return reg && std::strcmp(ggml_backend_reg_name(reg), "OpenCL") == 0;
}

// True when ggml-opencl found a GPU: it only takes those it has kernels for (Adreno).
static bool has_opencl_gpu() {
    static const bool found = [] {
        for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
            ggml_backend_dev_t dev = ggml_backend_dev_get(i);
            if (is_gpu(dev) && is_opencl(dev)) return true;
        }
        return false;
    }();
    return found;
}

// The GPU backend to use. OpenCL first: on Adreno it has Qualcomm's own kernels and works on
// drivers that report only Vulkan 1.1. Vulkan otherwise (Mali, Xclipse, ...), on 1.2+ drivers.
// Never both: they would be the same physical GPU twice.
static bool usable_gpu(ggml_backend_dev_t dev) {
    if (!is_gpu(dev)) return false;
    if (has_opencl_gpu()) return is_opencl(dev);
    const char* desc = ggml_backend_dev_description(dev);
    return desc && usable_vulkan_devices().count(desc) > 0;
}

static bool has_gpu() {
    init_backend();
    if (g_gpu_failed.load()) return false;
    for (size_t i = 0; i < ggml_backend_dev_count(); ++i) {
        if (usable_gpu(ggml_backend_dev_get(i))) return true;
    }
    return false;
}

// Runs a few tokens through a model just loaded on the GPU. GPU drivers compile their kernels
// on first use, and a driver bug there kills the process (seen: Adreno's OpenCL compiler).
// Doing it now keeps that inside the app's guarded model load, which then turns the GPU off,
// instead of crashing on every first request. Returns false when the GPU cannot run it.
static bool gpu_warm_up(const lh_model& m) {
    llama_context_params cparams = llama_context_default_params();
    apply_gpu_quirks(cparams, &m);
    cparams.n_ctx = 64;
    cparams.n_batch = 16;
    cparams.n_ubatch = 16;
    llama_context* ctx = llama_init_from_model(m.model, cparams);
    if (!ctx) return false;
    const llama_vocab* vocab = llama_model_get_vocab(m.model);
    std::vector<llama_token> tokens(16, llama_vocab_bos(vocab) >= 0 ? llama_vocab_bos(vocab) : 0);
    // A batch (prompt kernels), then one token (generation kernels).
    bool ok = llama_decode(ctx, llama_batch_get_one(tokens.data(), (int32_t)tokens.size())) == 0 &&
              llama_decode(ctx, llama_batch_get_one(tokens.data(), 1)) == 0;
    llama_free(ctx);
    return ok;
}

// gpuLayers: 0 = CPU only, < 0 = all layers on the GPU. A GPU load that fails is retried on the CPU.
JNIEXPORT jlong JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeLoadModel(
        JNIEnv* env, jobject, jstring modelPath, jint /*contextLength*/, jint gpuLayers, jint /*threads*/) {
    init_backend();
    std::string path = jstring_to_std(env, modelPath);
#ifdef LIGHTHOUSE_CL_PROFILING
    // llama.cpp writes cl_profiling.csv into the working directory, which is "/" in an app:
    // use the app's files folder (the models folder's parent) instead.
    {
        std::string dir = path.substr(0, path.find_last_of('/'));
        dir = dir.substr(0, dir.find_last_of('/'));
        if (chdir(dir.c_str()) == 0) LOGI("OpenCL profiling: writing cl_profiling.csv to %s", dir.c_str());
    }
#endif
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
        bool opencl = std::any_of(gpus.begin(), gpus.end(), [](ggml_backend_dev_t d) { return d && is_opencl(d); });
        if (model && !gpu_warm_up(lh_model{model, gpuLayers, opencl})) {
            LOGE("GPU could not run the model, using the CPU from now on");
            llama_model_free(model);
            model = nullptr;
        }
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
    bool opencl = on_gpu && std::any_of(gpus.begin(), gpus.end(), [](ggml_backend_dev_t d) { return d && is_opencl(d); });
    auto* m = new lh_model();
    m->model = model;
    m->gpu_layers = gpu;
    m->opencl = opencl;
    return reinterpret_cast<jlong>(m);
}

// ---- Layer split across phones (ggml RPC) ----------------------------------------------------

static constexpr int32_t SPLIT_UBATCH = 128;
// The endpoints are local ends of encrypted tunnels (127.0.0.1:port) that the app opened to the
// other phones; ggml-rpc itself has neither encryption nor authentication.

static ggml_backend_reg_t rpc_backend() {
    init_backend();
    return ggml_backend_reg_by_name("RPC");
}

// The model's layer count from its GGUF header, without loading the weights.
static int32_t gguf_layer_count(const std::string& path) {
    gguf_init_params params{ /*no_alloc*/ true, /*ctx*/ nullptr };
    gguf_context* ctx = gguf_init_from_file(path.c_str(), params);
    if (!ctx) return 0;
    int32_t n = 0;
    int64_t arch = gguf_find_key(ctx, "general.architecture");
    if (arch >= 0) {
        std::string key = std::string(gguf_get_val_str(ctx, arch)) + ".block_count";
        int64_t id = gguf_find_key(ctx, key.c_str());
        if (id >= 0) n = (int32_t)gguf_get_val_u32(ctx, id);
    }
    gguf_free(ctx);
    return n;
}

// shares[i]: the fraction of the layers the phone behind endpoints[i] takes; the rest stay on
// this CPU. llama.cpp gives the last device the last layers and the output layer, the heaviest
// part with the largest compute buffer, so the app lists the phone with the most room last.
JNIEXPORT jlong JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeLoadModelSplit(
        JNIEnv* env, jobject, jstring modelPath, jobjectArray endpoints, jfloatArray shares) {
    ggml_backend_reg_t rpc = rpc_backend();
    if (!rpc) {
        LOGE("This build has no RPC backend");
        return 0L;
    }
    using add_server_t = ggml_backend_reg_t (*)(const char*);
    auto add_server = reinterpret_cast<add_server_t>(ggml_backend_reg_get_proc_address(rpc, "ggml_backend_rpc_add_server"));
    if (!add_server) return 0L;
    std::string path = jstring_to_std(env, modelPath);

    std::vector<ggml_backend_dev_t> devices;
    std::vector<float> device_share;
    jsize count = env->GetArrayLength(endpoints);
    if (env->GetArrayLength(shares) != count) return 0L;
    std::vector<float> share_of(count);
    env->GetFloatArrayRegion(shares, 0, count, share_of.data());
    for (jsize i = 0; i < count; ++i) {
        auto js = (jstring)env->GetObjectArrayElement(endpoints, i);
        std::string endpoint = jstring_to_std(env, js);
        env->DeleteLocalRef(js);
        ggml_backend_reg_t reg = add_server(endpoint.c_str());
        if (!reg) {
            LOGE("Layer phone at %s did not answer", endpoint.c_str());
            return 0L;
        }
        size_t n_dev = ggml_backend_reg_dev_count(reg);
        for (size_t d = 0; d < n_dev; ++d) {
            devices.push_back(ggml_backend_reg_dev_get(reg, d));
            device_share.push_back(std::max(share_of[i], 0.0f) / (float)n_dev);
        }
    }
    if (devices.empty() || devices.size() > llama_max_devices()) return 0L;
    devices.push_back(nullptr);
    float share = 0.0f;
    for (float s : device_share) share += s;

    int32_t n_layer = gguf_layer_count(path);
    if (n_layer <= 0) {
        LOGE("Cannot read the layer count of %s", path.c_str());
        return 0L;
    }
    share = std::min(std::max(share, 0.0f), 1.0f);
    int32_t remote = std::min(std::max((int32_t)(n_layer * share + 0.5f), 1), n_layer);
    // Proportions between the phones; without them llama.cpp would go by each one's free memory.
    std::vector<float> split(llama_max_devices(), 0.0f);
    for (size_t d = 0; d < device_share.size(); ++d) split[d] = device_share[d];

    llama_model_params mparams = llama_model_default_params();
    mparams.devices = devices.data();
    mparams.tensor_split = split.data();
    mparams.n_gpu_layers = remote; // the "offloaded" layers go to the RPC devices
    llama_model* model = llama_model_load_from_file(path.c_str(), mparams);
    if (!model) {
        LOGE("Split load failed: %s", path.c_str());
        return 0L;
    }
    LOGI("Model split: %d of %d layers on %d other phone(s)", remote, n_layer, (int)count);
    auto* m = new lh_model();
    m->model = model;
    m->gpu_layers = 0;
    m->opencl = false;
    m->remote_layers = remote;
    return reinterpret_cast<jlong>(m);
}

JNIEXPORT jint JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeModelRemoteLayers(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    return m ? m->remote_layers : 0;
}

// Serves this phone's CPU and RAM to another phone's split model. Blocks for good: run it in a
// process of its own and kill that process to stop. endpoint must be a 127.0.0.1 address.
JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeServeLayers(
        JNIEnv* env, jobject, jstring endpoint, jint threads) {
    ggml_backend_reg_t rpc = rpc_backend();
    ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    if (!rpc || !cpu) {
        LOGE("Cannot serve layers: no RPC backend or CPU device");
        return;
    }
    using start_t = void (*)(const char*, const char*, size_t, size_t, ggml_backend_dev_t*);
    auto start = reinterpret_cast<start_t>(ggml_backend_reg_get_proc_address(rpc, "ggml_backend_rpc_start_server"));
    if (!start) return;
    std::string ep = jstring_to_std(env, endpoint);
    if (ep.rfind("127.0.0.1:", 0) != 0) {
        LOGE("Layer server must listen on 127.0.0.1 only");
        return;
    }
    LOGI("Serving layers on %s", ep.c_str());
    start(ep.c_str(), nullptr, (size_t)(threads > 0 ? threads : 4), 1, &cpu);
}

JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeUnloadModel(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    if (!m) return;
    if (m->cache.ctx) llama_free(m->cache.ctx);
    llama_model_free(m->model);
    delete m;
}

JNIEXPORT jboolean JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeGpuFailed(JNIEnv*, jobject) {
    return g_gpu_failed.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeCpuFeatures(JNIEnv* env, jobject) {
    return env->NewStringUTF(g_cpu_features.c_str());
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

// GPUs ggml can use, one "description\tmemoryBytes\tbackend" entry each ("Vulkan" or "OpenCL").
// Empty without an OpenCL (Adreno) or Vulkan 1.2 GPU.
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
        out.push_back(std::string(desc ? desc : ggml_backend_dev_name(dev)) + "\t" + std::to_string(total_mem) +
                      "\t" + ggml_backend_reg_name(ggml_backend_dev_backend_reg(dev)));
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
// through callback.onToken([B)Z; returning false stops generation. A non-null rawPrompt is used
// as is (/v1/completions); otherwise roles/contents go through the model's chat template.
// True when the model file at draftPath can guess tokens for modelHandle's model (same family
// vocabulary). Reads only the file's vocabulary, so a wrong candidate costs no full load.
JNIEXPORT jboolean JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeDraftCompatible(
        JNIEnv* env, jobject, jlong modelHandle, jstring draftPath) {
    lh_model* m = as_model(modelHandle);
    if (!m) return JNI_FALSE;
    std::string path = jstring_to_std(env, draftPath);
    static ggml_backend_dev_t no_devices[] = { nullptr };
    llama_model_params mparams = llama_model_default_params();
    mparams.vocab_only = true;
    mparams.n_gpu_layers = 0;
    mparams.devices = no_devices;
    llama_model* draft = llama_model_load_from_file(path.c_str(), mparams);
    if (!draft) return JNI_FALSE;
    bool ok = lh_vocab_compatible(m->model, draft);
    llama_model_free(draft);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeGenerate(
        JNIEnv* env, jobject,
        jlong modelHandle, jlong draftHandle, jstring requestId,
        jobjectArray roles, jobjectArray contents, jstring rawPrompt,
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

    std::string prompt = rawPrompt != nullptr ? jstring_to_std(env, rawPrompt) : format_chat(model, roleVec, contentVec);
    if (prompt.empty()) { fail(rawPrompt != nullptr ? "The prompt is empty" : "Failed to apply chat template"); return; }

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
    // The KV cache grows with n_ctx: allocate what this request can use, rounded up a little.
    int64_t want = (int64_t)n_prompt + (maxTokens > 0 ? maxTokens : 2048) + 1;
    int32_t need_ctx = (int32_t)(want < max_ctx ? want : max_ctx);

    // The prompt is read in slices of this size: a long one (a big attached file) then needs far
    // less memory than one huge batch, and a cancel is noticed between slices.
    const bool on_opencl = handle && handle->opencl;
    const int32_t slice = on_opencl ? prop_int("debug.lighthouse.cl_slice", OPENCL_PROMPT_SLICE, 8, PROMPT_BATCH) : PROMPT_BATCH;
    const int32_t pause_ms = on_opencl ? prop_int("debug.lighthouse.cl_pause_ms", OPENCL_SLICE_PAUSE_MS, 0, 100) : 0;
    const int32_t n_batch = slice;
    const int32_t n_threads = threads > 0 ? threads : 4;

    std::atomic<bool> cancelled{false};
    // Lets llama.cpp stop mid-slice too; returns true to abort.
    auto abort_cb = [](void* flag) { return static_cast<std::atomic<bool>*>(flag)->load(); };

    // Registered before the (possibly slow) context setup so an early cancel is not lost.
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        register_cancel_flag(req, &cancelled);
    }
    auto unregister = [&] {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_cancel_flags.erase(req);
    };

    lh_cached_ctx slot = take_cached(handle, need_ctx, n_batch);
    if (!slot.ctx && !cancelled.load()) {
        llama_context_params cparams = llama_context_default_params();
        apply_gpu_quirks(cparams, handle);
        slot.n_ctx = round_ctx(want, max_ctx);
        slot.n_batch = n_batch;
        cparams.n_ctx = (uint32_t)slot.n_ctx;
        cparams.n_batch = (uint32_t)n_batch;
        // A split model: each lending phone keeps a compute buffer the size of one micro-batch;
        // smaller ones cost some prompt speed but let phones with little RAM take part.
        cparams.n_ubatch = (uint32_t)(handle && handle->remote_layers > 0 ? std::min(n_batch, SPLIT_UBATCH) : n_batch);
        slot.ctx = llama_init_from_model(model, cparams);
    }
    llama_context* ctx = slot.ctx;
    if (!ctx) {
        unregister();
        fail(cancelled.load() ? "cancelled:The request was cancelled" : "Failed to create llama context");
        return;
    }
    const int32_t n_ctx = slot.n_ctx;
    llama_set_n_threads(ctx, n_threads, n_threads);
    llama_set_abort_callback(ctx, abort_cb, &cancelled);

    // Keep the part of the KV cache this prompt shares with the last one, drop the rest. At least
    // one prompt token is always read again: its logits pick the first answer token.
    size_t reuse = common_prefix(slot.tokens, tokens);
    if (reuse >= (size_t)n_prompt) reuse = (size_t)n_prompt - 1;
    llama_memory_t mem = llama_get_memory(ctx);
    // A sliding-window cache (Gemma 3) has already dropped its oldest positions once a
    // conversation outgrew the window, and some caches (recurrent) cannot cut in the middle:
    // those start over.
    if (reuse > 0 && llama_memory_seq_pos_min(mem, 0) > 0) reuse = 0;
    if (!llama_memory_seq_rm(mem, -1, (llama_pos)reuse, -1)) {
        llama_memory_clear(mem, true);
        reuse = 0;
    }
    slot.tokens.assign(tokens.begin(), tokens.begin() + (std::ptrdiff_t)reuse);

    llama_sampler* sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    // A mild repeat penalty keeps small models from looping on one phrase.
    llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(sampler, llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.1f, 0.0f, 0.0f));
    llama_sampler_chain_add(sampler, llama_sampler_init_top_p(topP, 1));
    llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
    llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));

    int n_generated = 0;
    std::string pending;
    bool ok = true;
    const auto t_start = std::chrono::steady_clock::now();
    for (int32_t i = (int32_t)reuse; ok && i < n_prompt && !cancelled.load(); i += n_batch) {
        int32_t n = n_prompt - i < n_batch ? n_prompt - i : n_batch;
        int rc = llama_decode(ctx, llama_batch_get_one(tokens.data() + i, n));
        if (rc != 0) { if (!cancelled.load()) fail("llama_decode failed on prompt"); ok = false; break; }
        slot.tokens.insert(slot.tokens.end(), tokens.begin() + i, tokens.begin() + i + n);
        if (pause_ms > 0 && i + n < n_prompt) std::this_thread::sleep_for(std::chrono::milliseconds(pause_ms));
    }
    const auto t_prompt = std::chrono::steady_clock::now();
    // Cancelled before any answer: report it, not an empty success.
    if (ok && cancelled.load()) {
        fail("cancelled:The request was cancelled");
        ok = false;
    }

    // Hands one answer token to the callback; false once the client stops listening.
    auto emit = [&](llama_token token) -> bool {
        char piece[256];
        int len = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (len > 0) pending.append(piece, len);
        size_t ready = complete_utf8_prefix(pending);
        if (ready == 0) return true;
        jbyteArray bytes = env->NewByteArray((jsize)ready);
        env->SetByteArrayRegion(bytes, 0, (jsize)ready, reinterpret_cast<const jbyte*>(pending.data()));
        jboolean keepGoing = env->CallBooleanMethod(callback, onToken, bytes);
        env->DeleteLocalRef(bytes);
        pending.erase(0, ready);
        return keepGoing;
    };

    lh_model* draft = as_model(draftHandle);
    lh_cached_ctx dslot;
    lh_spec_stats spec;
    // The draft runs on the CPU beside a main model on the CPU; with the main model on the GPU
    // its guesses would not pay off.
    if (ok && draft && handle->gpu_layers == 0) dslot = draft_context(draft, n_ctx, n_batch, n_threads, tokens, cancelled);

    if (ok && dslot.ctx) {
        llama_set_abort_callback(dslot.ctx, abort_cb, &cancelled);
        lh_spec_params sp;
        // Test switches, set with adb shell setprop like the OpenCL ones above.
        sp.max_guesses = prop_int("debug.lighthouse.spec_max", sp.max_guesses, 0, 16);
        sp.min_guess_prob = (float)prop_int("debug.lighthouse.spec_pmin", (int32_t)(sp.min_guess_prob * 100), 0, 100) / 100.0f;
        sp.probe_rounds = prop_int("debug.lighthouse.spec_probe", sp.probe_rounds, 0, 64);
        if (!lh_generate_speculative(ctx, slot.tokens, dslot.ctx, dslot.tokens, sampler, vocab,
                                     maxTokens, n_ctx, n_batch, sp, cancelled, emit, spec)) {
            if (!cancelled.load()) fail("llama_decode failed during generation");
            ok = false;
        }
        n_generated = spec.generated;
        llama_set_abort_callback(dslot.ctx, nullptr, nullptr);
    } else {
        while (ok && n_generated < maxTokens && n_prompt + n_generated < n_ctx && !cancelled.load()) {
            llama_token token = llama_sampler_sample(sampler, ctx, -1);
            if (llama_vocab_is_eog(vocab, token)) break;
            bool keepGoing = emit(token);
            if (!keepGoing) break;
            ++n_generated;
            if (llama_decode(ctx, llama_batch_get_one(&token, 1)) != 0) {
                if (!cancelled.load()) fail("llama_decode failed during generation");
                ok = false;
                break;
            }
            slot.tokens.push_back(token);
        }
    }
    if (dslot.ctx) {
        if (!ok) { llama_memory_clear(llama_get_memory(dslot.ctx), true); dslot.tokens.clear(); }
        return_cached(draft, std::move(dslot));
    }

    const auto t_end = std::chrono::steady_clock::now();
    auto ms = [](auto a, auto b) { return (long long)std::chrono::duration_cast<std::chrono::milliseconds>(b - a).count(); };
    LOGI("timing: %s slice %d pause %d ms | prompt %d tok (%zu cached) in %lld ms | gen %d tok in %lld ms | draft %d/%d kept",
         on_opencl ? "opencl" : (handle && handle->gpu_layers > 0 ? "gpu" : "cpu"), n_batch, pause_ms,
         n_prompt, reuse, ms(t_start, t_prompt), n_generated, ms(t_prompt, t_end), spec.accepted, spec.drafted);
    if (spec.rounds > 0) {
        LOGI("draft: %d rounds | guessing %lld ms | checking %lld ms (%lld ms a round) | off at %d",
             spec.rounds, (long long)(spec.draft_us / 1000), (long long)(spec.check_us / 1000),
             (long long)(spec.check_us / 1000 / spec.rounds), spec.draft_off_at);
    }

    llama_sampler_free(sampler);
    // The abort flag lives on this stack frame: unhook it before the context outlives it.
    llama_set_abort_callback(ctx, nullptr, nullptr);
    if (!ok) {
        // A failed or cancelled decode leaves the cache in an unknown state.
        llama_memory_clear(mem, true);
        slot.tokens.clear();
    }
    return_cached(handle, std::move(slot));
    unregister();
    if (ok) env->CallVoidMethod(callback, onDone, (jint)n_prompt, (jint)n_generated);
}

static void throw_java(JNIEnv* env, const std::string& msg) {
    LOGE("%s", msg.c_str());
    env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), msg.c_str());
}

static std::vector<llama_token> tokenize_text(const llama_vocab* vocab, const std::string& text) {
    int n = -llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), nullptr, 0, true, true);
    std::vector<llama_token> tokens(n > 0 ? n : 0);
    if (n > 0 && llama_tokenize(vocab, text.c_str(), (int32_t)text.size(), tokens.data(), n, true, true) < 0) tokens.clear();
    return tokens;
}

static llama_context* embedding_context(const lh_model* handle, int32_t n_ctx, int32_t threads, enum llama_pooling_type pooling) {
    llama_model* model = handle->model;
    llama_context_params cparams = llama_context_default_params();
    apply_gpu_quirks(cparams, handle);
    cparams.n_ctx = (uint32_t)n_ctx;
    cparams.n_batch = (uint32_t)n_ctx;
    cparams.n_ubatch = (uint32_t)n_ctx; // non-causal (BERT-style) models need the whole input in one ubatch
    cparams.n_seq_max = 1;
    cparams.embeddings = true;
    cparams.pooling_type = pooling;
    cparams.n_threads = threads > 0 ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;
    return llama_init_from_model(model, cparams);
}

// One pooled embedding (not normalized) per text. tokenCountOut[0] receives the tokens read.
// Embedding models (nomic-embed, bge, Qwen3-Embedding) use their own pooling; chat models have none,
// so they get mean pooling. Errors throw IllegalStateException with "code:message".
JNIEXPORT jobjectArray JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeEmbed(
        JNIEnv* env, jobject, jlong modelHandle, jstring requestId, jobjectArray texts, jint contextLength, jint threads, jintArray tokenCountOut) {
    lh_model* handle = as_model(modelHandle);
    if (!handle) { throw_java(env, "model_not_loaded:No model loaded"); return nullptr; }
    llama_model* model = handle->model;
    if (llama_model_has_encoder(model) && llama_model_has_decoder(model)) {
        throw_java(env, "unsupported_model:Encoder-decoder models cannot make embeddings");
        return nullptr;
    }
    const llama_vocab* vocab = llama_model_get_vocab(model);

    int32_t max_ctx = contextLength;
    int32_t n_ctx_train = llama_model_n_ctx_train(model);
    if (n_ctx_train > 0 && n_ctx_train < max_ctx) max_ctx = n_ctx_train;

    std::vector<std::vector<llama_token>> inputs;
    size_t longest = 1;
    jsize n_texts = env->GetArrayLength(texts);
    long total_tokens = 0;
    for (jsize i = 0; i < n_texts; ++i) {
        auto t = (jstring)env->GetObjectArrayElement(texts, i);
        std::string text = jstring_to_std(env, t);
        env->DeleteLocalRef(t);
        std::vector<llama_token> tokens = tokenize_text(vocab, text);
        if (tokens.empty()) { throw_java(env, "invalid_input:Input " + std::to_string(i) + " is empty"); return nullptr; }
        if ((int32_t)tokens.size() > max_ctx) {
            throw_java(env, "context_length_exceeded:Input " + std::to_string(i) + " is " + std::to_string(tokens.size()) +
                " tokens, but this model on this phone accepts at most " + std::to_string(max_ctx) + ".");
            return nullptr;
        }
        longest = tokens.size() > longest ? tokens.size() : longest;
        total_tokens += (long)tokens.size();
        inputs.push_back(std::move(tokens));
    }

    llama_context* ctx = embedding_context(handle, (int32_t)longest, threads, LLAMA_POOLING_TYPE_UNSPECIFIED);
    if (ctx && llama_pooling_type(ctx) == LLAMA_POOLING_TYPE_NONE) {
        llama_free(ctx);
        ctx = embedding_context(handle, (int32_t)longest, threads, LLAMA_POOLING_TYPE_MEAN);
    }
    if (!ctx) { throw_java(env, "engine_error:Failed to create the embedding context"); return nullptr; }
    if (llama_pooling_type(ctx) == LLAMA_POOLING_TYPE_RANK) {
        llama_free(ctx);
        throw_java(env, "unsupported_model:This is a reranking model; it cannot make embeddings");
        return nullptr;
    }

    const int32_t n_embd = llama_model_n_embd_out(model);
    jobjectArray out = env->NewObjectArray((jsize)inputs.size(), env->FindClass("[F"), nullptr);
    if (!out) { llama_free(ctx); return nullptr; } // OutOfMemoryError is pending

    std::string req = jstring_to_std(env, requestId);
    std::atomic<bool> cancelled{false};
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        register_cancel_flag(req, &cancelled);
    }
    std::string error;
    for (size_t i = 0; i < inputs.size() && error.empty(); ++i) {
        if (cancelled.load()) { error = "cancelled:The request was cancelled"; break; }
        llama_memory_clear(llama_get_memory(ctx), true);
        if (llama_decode(ctx, llama_batch_get_one(inputs[i].data(), (int32_t)inputs[i].size())) < 0) {
            error = "engine_error:llama_decode failed on input " + std::to_string(i);
            break;
        }
        const float* embd = llama_get_embeddings_seq(ctx, 0);
        if (!embd) { error = "engine_error:The model returned no embedding"; break; }
        jfloatArray row = env->NewFloatArray(n_embd);
        if (!row) { error = "oom"; break; }
        env->SetFloatArrayRegion(row, 0, n_embd, embd);
        env->SetObjectArrayElement(out, (jsize)i, row);
        env->DeleteLocalRef(row);
    }
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_cancel_flags.erase(req);
    }
    llama_free(ctx);
    if (error == "oom") return nullptr; // OutOfMemoryError is pending
    if (!error.empty()) { throw_java(env, error); return nullptr; }

    jint count = (jint)total_tokens;
    if (tokenCountOut && env->GetArrayLength(tokenCountOut) > 0) env->SetIntArrayRegion(tokenCountOut, 0, 1, &count);
    return out;
}

JNIEXPORT void JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeCancel(
        JNIEnv* env, jobject, jstring requestId) {
    std::string req = jstring_to_std(env, requestId);
    std::lock_guard<std::mutex> lock(g_mutex);
    auto it = g_cancel_flags.find(req);
    if (it != g_cancel_flags.end()) {
        it->second->store(true);
        return;
    }
    // Not started yet, or already finished (the engine also cancels after a normal end): remember
    // it for a minute, dropping old entries so finished requests do not pile up.
    auto now = std::chrono::steady_clock::now();
    for (auto e = g_early_cancels.begin(); e != g_early_cancels.end();) {
        e = now - e->second > std::chrono::minutes(1) ? g_early_cancels.erase(e) : std::next(e);
    }
    g_early_cancels[req] = now;
}

JNIEXPORT jlong JNICALL
Java_io_github_davidsakbulut_lighthouse_inference_engines_llamacpp_LlamaCppJni_nativeModelMemoryBytes(
        JNIEnv*, jobject, jlong modelHandle) {
    lh_model* m = as_model(modelHandle);
    return m ? (jlong)llama_model_size(m->model) : 0L;
}

} // extern "C"
