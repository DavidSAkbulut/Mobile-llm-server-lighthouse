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
| POST | `/admin/v1/models/load` | Load a model |
| POST | `/admin/v1/models/unload` | Unload a model |

---

## Development

Requirements: JDK 17+, Node.js 20+, Android SDK + NDK (for the APK only).

```bash
# llama.cpp lives in a submodule. On Windows pass core.longpaths, its web UI has very long paths.
git -c core.longpaths=true submodule update --init --depth 1

# API server + WebGUI on the desktop JVM with a demo engine — no phone needed
./gradlew :server:runDev                        # http://localhost:8080
LIGHTHOUSE_API_KEY=secret ./gradlew :server:runDev   # require a Bearer key

# WebGUI with hot reload, proxied to the server above
cd webgui && npm install && npm run dev         # http://localhost:5173
```

The WebGUI is built by Vite during the `:server` build and packaged as classpath resources,
so the phone serves it from the same port as the API.

---

## Roadmap

- [x] Architecture design
- [x] UI mockup (interactive HTML)
- [ ] v1.0 — llama.cpp NDK + Ktor API server
- [ ] v1.1 — Hugging Face downloader + model manager
- [ ] v1.2 — React WebGUI (Open WebUI inspired)
- [ ] v1.3 — MLC LLM engine adapter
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
