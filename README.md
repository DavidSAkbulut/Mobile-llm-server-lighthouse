# LLM-Mobile-Lighthouse

**Run large language models locally on your Android device — with a built-in OpenAI-compatible API server, React WebGUI, and Mesh networking.**

> v1.0 · Magnitude-Inspired AI Engine · MESH v2.0 Ready

---

## What is this?

A single Android APK that turns your phone or tablet into a self-hosted AI platform:

- **Local Inference** — llama.cpp (NDK), MLC LLM, ExecuTorch via a unified engine abstraction
- **OpenAI-Compatible API** — `POST /v1/chat/completions` for OpenCode, Continue, Cline and any other client
- **Built-in WebGUI** — full chat + admin portal served over your LAN, zero install on the client side
- **Hugging Face Integration** — search, download and manage GGUF models directly from the app
- **Mesh v2.0** — distribute inference across multiple Android devices on the same network

---

## Architecture

```
┌─────────────────────────────────────────┐
│  PRESENTATION                           │
│  Jetpack Compose (Admin UI / Chat)      │
│  React WebGUI  (LAN Browser Portal)    │
├─────────────────────────────────────────┤
│  APPLICATION SERVICES                   │
│  Chat · Model · API Gateway · Agent     │
├─────────────────────────────────────────┤
│  UNIFIED AI RUNTIME  ← core design      │
│  InferenceScheduler · EngineRegistry    │
├─────────────────────────────────────────┤
│  NATIVE RUNTIME                         │
│  llama.cpp (NDK)  │  MLC LLM            │
├─────────────────────────────────────────┤
│  INFRASTRUCTURE                         │
│  Ktor Server · Room/SQLite · OkHttp     │
└─────────────────────────────────────────┘
            ↓ Local Network
  PC Browser · OpenCode · Any API Client
```

---

## Project Structure

```
Mobile-llm-server-lighthouse/
├── android-app/            # Android application (Kotlin + Compose)
│   ├── app/                # Entry point
│   ├── feature-chat/       # Native chat UI
│   ├── feature-models/     # Model library screen
│   ├── feature-server/     # Server control screen
│   ├── feature-admin/      # Admin dashboard
│   ├── feature-settings/   # Settings
│   ├── core-ui/            # Shared Compose components
│   └── core-design/        # Theme and design system
├── core/                   # Platform-agnostic business logic
│   ├── core-inference/     # InferenceEngine interface + adapters
│   ├── core-model/         # ModelDescriptor, ModelRepository
│   ├── core-scheduler/     # InferenceScheduler
│   ├── core-session/       # SessionManager
│   ├── core-network/       # NetworkManager
│   └── core-storage/       # StorageManager
├── server/                 # Ktor HTTP server
│   ├── openai/             # /v1/chat/completions, /v1/models
│   ├── admin/              # /admin/v1/* endpoints
│   └── webgui/             # Static file serving
├── webgui/                 # React + TypeScript WebGUI
│   ├── src/
│   │   ├── components/
│   │   ├── pages/
│   │   └── api/
│   └── public/
├── mesh/                   # v2.0 Mesh LLM (future)
└── docs/                   # Architecture docs
```

---

## Supported Devices

| Profile | RAM | Use Case |
|---------|-----|----------|
| Basic | 4–6 GB | Web server, API, small CPU models (1–3B) |
| Standard | 6–8 GB | 3–7B quantized models |
| Advanced | 8–12 GB | 7B+ models, NPU acceleration |
| High Performance | 12 GB+ | Large quantized models |

**Minimum:** Android API 28, arm64-v8a

**GPU:** models are offloaded to the GPU through llama.cpp's Vulkan backend when the phone has a
Vulkan 1.2 GPU (Adreno, Mali, Xclipse, PowerVR). If the GPU cannot start or load the model, the app
falls back to the CPU on its own; the Models tab has a switch to turn the GPU off.

---

## OpenAI API Compatibility

```bash
curl http://192.168.1.x:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "Authorization: Bearer YOUR_API_KEY" \
  -d '{
    "model": "llama-3-8b",
    "messages": [{"role": "user", "content": "Hello!"}],
    "stream": true
  }'
```

**OpenCode / Continue config:**
```json
{
  "provider": "openai-compatible",
  "baseURL": "http://192.168.1.x:8080/v1",
  "apiKey": "sk-local-android-llm",
  "model": "llama-3-8b"
}
```

---

## Endpoints

| Method | Path | Description |
|--------|------|-------------|
| GET | `/v1/models` | List loaded models |
| POST | `/v1/chat/completions` | Chat (streaming SSE) |
| POST | `/v1/completions` | Text completion |
| POST | `/v1/embeddings` | Embeddings (engine permitting) |
| GET | `/health` | Server health check |
| GET | `/admin/v1/status` | System status |
| GET | `/admin/v1/models` | Model management |
| POST | `/admin/v1/models/{id}/load` | Load a model (replaces the loaded one) |
| POST | `/admin/v1/models/{id}/unload` | Unload a model |

---

## Development

Requirements: JDK 17+, Node.js 20+, Android SDK + NDK (for the APK only).

The APK's Vulkan backend also needs, at build time:
- Python 3 and internet access on the first build (llama.cpp fetches pinned Shaderc sources);
- a C++ compiler for the build machine: on Windows, Visual Studio or Build Tools 2022 with the
  "Desktop development with C++" workload (found automatically); on Linux/macOS, gcc or clang.

Pass `-DLIGHTHOUSE_VULKAN=OFF` to CMake (in `android-app/app/build.gradle.kts`) for a CPU-only build.

```bash
# llama.cpp and Vulkan-Headers are submodules. On Windows pass core.longpaths: llama.cpp has very long paths.
git -c core.longpaths=true submodule update --init --depth 1

# API server + WebGUI on the desktop JVM with a demo engine — no phone needed
./gradlew :server:runDev                        # http://localhost:8080
LIGHTHOUSE_API_KEY=secret ./gradlew :server:runDev   # require a Bearer key

# WebGUI with hot reload, proxied to the server above
cd webgui && npm install && npm run dev         # http://localhost:5173
```

The WebGUI is built by Vite during the `:server` build and packaged as classpath resources,
so the phone serves it from the same port as the API.

### Release signing

`./gradlew :android-app:app:assembleRelease` signs the APK when it finds a key, either in a
git-ignored `keystore.properties` in the repo root:

```properties
storeFile=keystore/lighthouse-release.jks
storePassword=...
keyAlias=lighthouse
keyPassword=...
```

or in the `LIGHTHOUSE_KEYSTORE_FILE`, `LIGHTHOUSE_KEYSTORE_PASSWORD`, `LIGHTHOUSE_KEY_ALIAS` and
`LIGHTHOUSE_KEY_PASSWORD` environment variables (for CI). Without either it builds an unsigned APK.
Never commit the keystore; keep a backup, since updates must be signed with the same key.

---

## Roadmap

- [x] Architecture design
- [x] UI mockup (interactive HTML)
- [x] v1.0 — llama.cpp NDK + Ktor API server
- [x] v1.1 — Hugging Face downloader + model manager
- [x] v1.2 — React WebGUI (Open WebUI inspired)
- [x] v1.3 — Vulkan GPU offload with CPU fallback
- [ ] v1.4 — MLC LLM engine adapter
- [ ] v2.0 — Mesh LLM distributed inference

---

## References

- [Magnitude](https://github.com/magnitudedev/magnitude) — Architecture inspiration
- [Open WebUI](https://github.com/open-webui/open-webui) — WebGUI reference
- [llama.cpp](https://github.com/ggerganov/llama.cpp) — Inference engine
- [MLC LLM](https://github.com/mlc-ai/mlc-llm) — GPU-accelerated inference
- [local-llms-on-android](https://github.com/dineshsoudagar/local-llms-on-android)
- [termux-llm](https://github.com/orailnoor/termux-llm)

---

## License

MIT
