# LLM-Mobile-Lighthouse — Architecture Overview

See the full design in `docs/` and the PDF specs in the project root.

## Key Design Decision: Unified AI Runtime

No Android UI component, WebGUI route, or API handler talks directly to llama.cpp or MLC LLM.
All inference goes through the `InferenceEngine` interface and `InferenceScheduler`.

This means swapping the inference backend (llama.cpp → MLC → ExecuTorch) never requires touching the server, WebGUI, or Android UI.

## Module Responsibilities

| Module | Responsibility |
|--------|---------------|
| `android-app/app` | Application entry, DI setup, navigation |
| `android-app/feature-*` | Each screen (Chat, Models, Server, Admin, Settings) |
| `android-app/core-ui` | Shared Compose components |
| `core/core-inference` | `InferenceEngine` interface + adapters |
| `core/core-model` | `ModelDescriptor`, `ModelRepository`, download pipeline |
| `core/core-scheduler` | `InferenceScheduler`, thermal throttling, queue |
| `core/core-session` | Conversation history, `SessionManager` |
| `server` | Ktor HTTP + WebSocket server, OpenAI routes, Admin routes |
| `webgui` | React + TypeScript SPA, served from Android assets |

## API Surfaces

```
/v1/models               GET  — list loaded models (OpenAI format)
/v1/chat/completions     POST — streaming SSE chat
/v1/completions          POST — text completion
/v1/embeddings           POST — embeddings (engine permitting)
/health                  GET  — liveness check
/admin/v1/status         GET  — system metrics
/admin/v1/models         GET  — model list with status
/admin/v1/models/load    POST — load a model into RAM
/admin/v1/models/unload  POST — unload from RAM
/ws/v1                   WS   — streaming alternative
```

## Foreground Service Pattern

```
Android Application
  └── LocalLLMForegroundService
        ├── InferenceManager
        ├── ModelManager
        ├── ApiServer (Ktor)
        ├── WebServer (static assets)
        └── ResourceMonitor
```

## V2.0 Mesh

Each device runs a `MeshAgent` that handles:
- mDNS node discovery
- Node registration / heartbeat
- Model capability advertisement
- Request routing (Coordinator picks the best node per request type)
