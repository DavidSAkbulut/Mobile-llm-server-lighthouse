<p align="center">
  <img src="assets/emblem.jpg" alt="LLM-Mobile-Lighthouse emblem" width="180" />
</p>

<h1 align="center">LLM-Mobile-Lighthouse</h1>

<p align="center">
  <b>Turn an Android phone into a local LLM server for your network.</b><br />
  llama.cpp on the phone · OpenAI-compatible API · chat in any browser on the same Wi-Fi
</p>

<p align="center">
  <a href="https://github.com/DavidSAkbulut/Mobile-llm-server-lighthouse/releases/latest"><b>⬇ Download the latest APK</b></a>
  &nbsp;·&nbsp;
  <a href="https://github.com/DavidSAkbulut/Mobile-llm-server-lighthouse/releases/download/v1.5.1/Lighthouse-v1.5.1-arm64.apk">v1.5.1 (13.9 MB)</a>
  &nbsp;·&nbsp;
  <a href="https://davidsakbulut.github.io/Mobile-llm-server-lighthouse/"><b>🌐 Website</b></a>
  &nbsp;·&nbsp;
  <a href="https://huggingface.co/datasets/DavidSAkbulut/Mobile-llm-server-lighthouse"><b>🤗 Paper and mesh data</b></a>
</p>

<p align="center">
  <img src="docs/media/demo.gif" alt="Lighthouse on a phone: the Server tab, the model list, then a question answered by Qwen2.5 3B on the phone" width="300" />
  <br /><sub>Recorded on phone D (Snapdragon 865). Waiting and answer parts sped up, as marked.</sub>
</p>

---

## Download and install

1. Download **[Lighthouse-v1.5.1-arm64.apk](https://github.com/DavidSAkbulut/Mobile-llm-server-lighthouse/releases/download/v1.5.1/Lighthouse-v1.5.1-arm64.apk)** on the phone
   (all versions: [Releases](https://github.com/DavidSAkbulut/Mobile-llm-server-lighthouse/releases)).
2. Open it and allow installs from your browser or file manager when Android asks.
3. In the app, open **Models** and download **Qwen2.5 0.5B Instruct** (468 MB) to start.
4. On the **Server** tab, open the address shown (or scan the QR code) from a computer or another phone on the same Wi-Fi.

**Coming from v1.3.0 or older?** v1.4.0 is signed with a new key, so Android will not install it over an older version. Uninstall the old Lighthouse first (its downloaded models and settings are removed with it), then install the new version. v1.4.0 and later update directly.

---

## What it does

- **Chat on the phone itself**: the app opens on a **Chat** tab, the WebGUI inside the app. The message box sits on top of the keyboard, the paperclip opens the phone's file picker, and the app passes the API key itself.
- **Runs models on the phone** with llama.cpp, built through the NDK. Any GGUF model works. The CPU code is built in several variants (plain ARMv8, dotprod, fp16, i8mm, ARMv9); at startup the fastest one the phone's CPU supports is loaded, so new phones use dotprod/i8mm and old ones still run. The Server tab shows it, e.g. "CPU (fp16, dotprod)".
- **OpenAI-compatible API** on port 8080, so OpenCode, Continue, Cline and other OpenAI clients can use the phone as their model.
- **WebGUI**: chat and server status in any browser, at `http://lighthouse.local:8080` or the phone's IP. Nothing to install on the other device. Attach text files (code, notes, CSV, JSON; up to 20 MB) with the paperclip; the model reads their text. A file longer than the model can read at once is cut to its start plus the parts that best match the question (keyword ranking), shown as "6/669 parts" under the message.
- **OpenAI-compatible API** also covers `/v1/completions` (plain text completion, e.g. code autocomplete) and `/v1/embeddings` (vectors for search and RAG), with `stop` sequences on both completion endpoints.
- **Web search**, free and without a key: turn on **Web** next to the WebGUI message box. The phone searches DuckDuckGo (and Wikipedia's search API when DuckDuckGo is busy: it briefly blocks networks that search very often), the model answers from the results and cites them, and the sources are listed under the answer. Search words go from the phone to those sites; turn it off on the Server tab. Also available as `GET /admin/v1/search?q=...`.
- **Model manager**:
  - Download from a curated list (Qwen2.5, Llama 3.2, Gemma 3, SmolLM2, Qwen3). Downloads resume after interruptions.
  - Or import a `.gguf` file, or download one from a link.
  - Load and unload models from the app or the WebGUI. The last model loads again when the app starts.
- **Context window setting** (Models tab): Auto picks the largest size the phone's RAM allows (32K on 8 GB+). Set 4K-32K or any value; it applies to the next request without a reload.
- **GPU offload**: Vulkan when the phone's driver reports Vulkan 1.2 or newer. Adreno GPUs whose driver reports only Vulkan 1.1 (e.g. Adreno 710) can use llama.cpp's OpenCL backend instead, with the phone's own OpenCL driver. That path is **experimental and off by default**: on an Adreno 710 it was slower than the CPU, and while a long prompt is read the screen can freeze until it finishes. Turn it on in the Models tab. A GPU driver crash turns the GPU off for the next start, and the model runs on the CPU.
  - If the GPU can't start or load the model, the app falls back to the CPU on its own.
  - The Models tab has a switch to turn the GPU off.
- **Optional API key**: turn it on in the Server tab and apps must send it. The WebGUI asks for it once per browser.
- **Port setting** (Server tab): 8080 by default. Choose any port from 1024 to 65535 if another app already uses 8080; a running server moves to the new port at once.
- **Runs in the background** as a foreground service with a notification, so the server stays up with the screen off.

### Which model fits my phone?

| Phone RAM | Good models |
|-----------|-------------|
| 4–6 GB | 0.5B–1.7B (Qwen2.5 0.5B/1.5B, Llama 3.2 1B, Gemma 3 1B, SmolLM2 1.7B) |
| 6–8 GB | up to 3B (Llama 3.2 3B) |
| 8 GB+ | 4B (Qwen3 4B) and larger quantized models |

The app won't load a model file larger than 60% of the phone's memory.

### Coding agents (OpenCode, Cline, Continue)

These tools add long instructions and tool lists to every message, often 10,000+ tokens even for a one-word question. Set the context window to 16K or 32K. Long prompts are slow on a phone CPU (roughly 30-100 tokens per second to read), so the first reply can take minutes. A request longer than the context window gets `400 context_length_exceeded` with the token counts, so clients show the error instead of retrying.

---

## Use the API

The phone shows its address on the Server tab. Use `lighthouse.local` from computers, Macs and iPhones. Android browsers don't resolve `.local` names, so use the IP there.

```bash
curl http://lighthouse.local:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{
    "model": "qwen2.5-0.5b-instruct-q4_k_m",
    "messages": [{"role": "user", "content": "Hello!"}],
    "stream": true
  }'
```

The model id is the file name without `.gguf`; `GET /v1/models` lists the one that is loaded.

**OpenCode / Continue:**
```json
{
  "provider": "openai-compatible",
  "baseURL": "http://lighthouse.local:8080/v1",
  "apiKey": "lh-… (or any value while the key is off)",
  "model": "qwen2.5-0.5b-instruct-q4_k_m"
}
```

### API key

By default the API is open to anyone on the same network. To lock it, turn on **Require an API key** on the app's Server tab:

- **Making the key:** the app makes a random key (`lh-…`). Tap it to copy.
- **Sending it:** clients send it as `Authorization: Bearer <key>`. Without it, `/v1` and `/admin` answer `401`.
- **WebGUI:** the page still opens without the key. It asks for the key once and keeps it in that browser.
- **New key:** **Make a new key** replaces the old one at once. Clients using the old key get `401` until they get the new one.
- **Turning it off:** turning the switch off forgets the key and opens the API again.

The traffic is plain HTTP, so anyone on the same Wi-Fi who can watch the network can see the key. Use the server on networks you trust.

### Endpoints

| Method | Path | Description |
|--------|------|-------------|
| GET | `/v1/models` | The loaded model |
| GET | `/v1/models/{id}` | One model |
| POST | `/v1/chat/completions` | Chat, with streaming (SSE) and `stop` |
| POST | `/v1/completions` | Text completion of a raw prompt (no chat template), with streaming, `stop` and `echo` |
| POST | `/v1/embeddings` | One normalized vector per input string; `encoding_format` `float` or `base64`, `dimensions` |
| GET | `/admin/v1/search?q=` | Web search through the phone (DuckDuckGo, Wikipedia as fallback) |
| GET | `/admin/v1/status` | Addresses, uptime, queue, loaded model, CPU or GPU |
| GET | `/admin/v1/models` | Models on the phone |
| POST | `/admin/v1/models/{id}/load` | Load a model (replaces the loaded one) |
| POST | `/admin/v1/models/{id}/unload` | Unload a model |

**Embeddings:** any loaded model can make them. Chat models give usable vectors (mean pooled); a dedicated embedding model such as `nomic-embed-text-v1.5` (import its GGUF on the Models tab) gives better search results. The server holds one model at a time, so a phone serving chat and embeddings together uses the chat model for both.

```bash
curl http://lighthouse.local:8080/v1/embeddings \
  -H "Content-Type: application/json" \
  -d '{"model": "qwen2.5-0.5b-instruct-q4_k_m", "input": ["first text", "second text"]}'
```

---

## How it works

Every request takes the same path: Ktor → scheduler → `InferenceEngine`. Nothing calls llama.cpp directly, so other engines can be added behind the same interface. The design follows [Magnitude](https://github.com/magnitudedev/magnitude).

```
  Browser · OpenCode · any OpenAI client
                  │  Wi-Fi (port 8080)
┌─────────────────▼───────────────────────┐
│  Ktor server   OpenAI API · admin API   │
│                WebGUI (React)           │
├─────────────────────────────────────────┤
│  InferenceScheduler   queue, cancel     │
├─────────────────────────────────────────┤
│  InferenceEngine  →  llama.cpp (JNI)    │
│                      CPU or Vulkan GPU  │
└─────────────────────────────────────────┘
  Android app: Compose UI · model manager · foreground service · mDNS
```

### Project structure

```
Mobile-llm-server-lighthouse/
├── android-app/
│   ├── app/              # Activity, service, model manager, llama.cpp JNI (src/main/cpp)
│   ├── feature-server/   # Server tab: addresses, QR code, start/stop
│   ├── feature-models/   # Models tab: catalog, downloads, GPU switch
│   └── core-design/      # Theme
├── core/                 # Plain Kotlin/JVM, no Android
│   ├── core-inference/   # InferenceEngine + llama.cpp engine
│   ├── core-model/       # Model descriptors, repository, load/unload
│   ├── core-scheduler/   # Request queue and cancellation
│   └── core-network/     # LAN addresses, mDNS (lighthouse.local)
├── server/               # Ktor server: OpenAI + admin routes, serves the WebGUI
├── webgui/               # React + TypeScript + Vite
├── assets/               # Emblem and icon generator
└── docs/                 # Architecture notes
```

---

## Build from source

**Requirements:**
- JDK 17+ and Node.js 20+.
- For the APK: Android SDK and NDK 27.
- For the Vulkan backend, also:
  - Python 3, and internet access on the first build (llama.cpp fetches pinned Shaderc sources).
  - A C++ compiler for the build machine:
    - Windows: Visual Studio or Build Tools 2022 with the "Desktop development with C++" workload. It is found automatically.
    - Linux/macOS: gcc or clang.

```bash
# llama.cpp and Vulkan-Headers are submodules. On Windows pass core.longpaths: llama.cpp has very long paths.
git -c core.longpaths=true submodule update --init --depth 1

# APKs
./gradlew :android-app:app:assembleDebug     # arm64-v8a + x86_64 (emulator)
./gradlew :android-app:app:assembleRelease   # arm64-v8a only

# API server + WebGUI on the desktop JVM with a demo engine — no phone needed
./gradlew :server:runDev                             # http://localhost:8080
LIGHTHOUSE_API_KEY=secret ./gradlew :server:runDev   # require a Bearer key

# WebGUI with hot reload, proxied to the server above
cd webgui && npm install && npm run dev              # http://localhost:5173
```

Build notes:
- The first native build takes about 15 minutes; later builds take seconds to a few minutes.
- For a CPU-only build, pass `-DLIGHTHOUSE_VULKAN=OFF` to CMake in `android-app/app/build.gradle.kts`.
- Vite builds the WebGUI during the `:server` build and packages it as classpath resources, so the phone serves it from the same port as the API.

### Release signing

`assembleRelease` signs the APK when it finds a key. Put it in a git-ignored `keystore.properties` in the repo root:

```properties
storeFile=keystore/lighthouse-release.jks
storePassword=...
keyAlias=lighthouse
keyPassword=...
```

On CI, use these environment variables instead:
- `LIGHTHOUSE_KEYSTORE_FILE`
- `LIGHTHOUSE_KEYSTORE_PASSWORD`
- `LIGHTHOUSE_KEY_ALIAS`
- `LIGHTHOUSE_KEY_PASSWORD`

Without a key, it builds an unsigned APK.

Never commit the keystore. Keep a backup: every update must be signed with the same key.

---

## Roadmap

Lighthouse aims to make a personal AI server practical and affordable by turning Android phones into coordinated local inference devices: reuse the phones you have, connect them on one network, and use them through a single interface and an OpenAI-compatible API.

It grows in stages: a standalone phone server, then distributed inference across phones, then an on-device personal agent, then multilingual voice. Each stage is measured on real workloads to show whether more devices and features actually improve quality, responsiveness, reliability and total cost.

### Done so far

The core of a local AI server is in place: llama.cpp inference, the Android app, the React WebGUI, model management, OpenAI-compatible endpoints, request scheduling, cancellation and prefix caching. The [benchmarks](#benchmarks) and the speculative-decoding work are the starting point for further optimization.

**Done in v1.0.0**
- [x] llama.cpp on Android (NDK) with an OpenAI-compatible Ktor server
- [x] React WebGUI served over the LAN, `lighthouse.local` via mDNS
- [x] Model manager: curated downloads, import, load/unload
- [x] Vulkan GPU offload with CPU fallback

**Done in v1.1.0**
- [x] API key setting in the app

**Done in v1.2.0**
- [x] Context window setting; clear 400 error for too-long prompts (OpenCode, Cline)
- [x] Text file attachments in the WebGUI
- [x] No GPU crash on Vulkan 1.1 drivers; mobile-data addresses hidden

**Done in v1.3.0**
- [x] Web search in the WebGUI through Brave Search, with sources

**Done in v1.4.0**
- [x] `/v1/completions` and `/v1/embeddings`; `stop` sequences
- [x] Port setting on the Server tab
- [x] Web search without a key (DuckDuckGo, Wikipedia as fallback) replaces the Brave Search key
- [x] Chat tab: the WebGUI inside the app, as its home page, with file picking and keyboard-aware layout
- [x] Big attachments (up to 20 MB) cut to the parts matching the question
- [x] CPU variants picked at runtime (dotprod, fp16, i8mm): about 2x faster prompt reading on recent phones
- [x] Long prompts read in slices: Stop works while a prompt is being read; mild repeat penalty
- [x] OpenCL GPU backend for Adreno GPUs without Vulkan 1.2 (experimental, opt-in); flash attention off there (the Adreno OpenCL compiler crashes on it); a short GPU warm-up at load so a driver crash happens inside the guarded load

**Done in v1.4.1**
- [x] Chat tab keeps its conversations, model and settings when the server port changes (they were tied to the port before)
- [x] The chat page reloads by itself while the server opens a new port

**Done in v1.5.1**
- [x] Prefix cache: the last request's context is kept, so the next one reads only its new part (a chat resends the whole conversation each turn, an agent the same long system prompt). Measured: the second turn of a 740-token chat reads its prompt in 0.14 s instead of 2.7 s

**Done in v1.5.0**
- [x] Hugging Face search inside the app (Models tab: search, pick a GGUF file, download; gated and split models are left out)
- [x] The download list offers Q4_0 files: on the CPU they read prompts 2.7x faster than Q4_K_M (see [Benchmarks](#benchmarks))
- [x] Notice a client that disconnects during a non-streaming request: the model stops within seconds instead of running to the end
- [x] OpenCL keeps the screen responsive: the prompt goes to the GPU in 64-token slices with a short pause, so the phone no longer freezes. Still 2-7x slower than the CPU on an Adreno 710, so it stays experimental and off by default

**Done since v1.5.1 (next release)**
- [x] Speculative decoding: a small draft model guesses a few tokens and the main model checks them in one pass; answers stay identical. The app picks an installed model at most a quarter of the main model's size (Models tab, on by default, CPU only). Measured with Qwen2.5 0.5B as draft: Qwen2.5 3B answers 13% faster on short questions but 34% slower (phone A, Snapdragon 7s Gen 2, 12 GB) and 42% slower (phone B, Snapdragon 750G, 6 GB) when summarizing a 400-word text, where only half the guesses are kept; for 1.5B the draft is too slow to help, so none is used. Next: switch drafting off when a conversation's acceptance is too low

### Preparation for v2.0

- [ ] **End-to-end benchmarks over the network**, not only engine numbers: time to the first content token, prompt-processing and generation speed, total request time, memory, failures and sustained performance
- [ ] **Evaluation workloads**: translation, summarization, document questions, simple coding and multi-turn conversations; fresh and cached requests measured apart; answer quality judged next to speed
- [ ] Every published result names the device, model, quantization, backend, context length, software revision and test conditions
- [ ] **Voice input**: on-device transcription (whisper.cpp) and an OpenAI-compatible `/v1/audio/transcriptions`; record or attach audio in the chat and send the text on

### Test bench: rack-mount phone farm

A rack of phones is the controlled environment for building and measuring the cluster. It stays a development tool: everyday users should be able to run Lighthouse on a few phones without special mounting hardware.

- [ ] Removable, adjustable holders; tidy cabling with labeled power connections; reachable charging ports; active airflow
- [ ] Whole-rack energy measurement: phones, charging losses, network equipment and cooling
- [ ] Per-device temperature, free memory, charging state and performance where the phone exposes them; charging limits where the phone supports them
- [ ] USB first for provisioning and diagnostics; inference networking tested separately over Wi-Fi and supported wired links
- [ ] Start with two phones; grow to four and eight only when measurements show a benefit and the setup runs stable

### v2.0: Mesh LLM and coordinated inference

Design and projections are in the [paper](docs/paper/lighthouse-paper.pdf).

- [ ] Device discovery, explicit pairing, a cluster coordinator and one API entry point; the coordinator can run on a Lighthouse phone, so an always-on computer stays optional
- [ ] Devices report their models, capabilities, queue state, availability and measured speed; the scheduler uses them to assign work
- [ ] **Independent inference**: each phone holds a whole model and serves its own requests; phones can specialize in chat, embeddings or transcription
- [ ] **Layer-distributed inference**: a model too big for one phone's usable memory is split across devices with a dedicated inference-level transport and execution backend
- [ ] **Cross-device speculative decoding**: one phone runs the draft model, the main phone verifies the proposed tokens; kept only where end-to-end measurements show a gain
- [ ] Conversation affinity so prefix caches stay useful; session-aware cache management for several active conversations within set memory limits
- [ ] Full queues, cancellation and lost devices handled by the coordinator: requests that have not started generating are reassigned, interrupted distributed generations restart
- [ ] Comparison dashboard against one phone: single-conversation latency, total throughput and larger-model capacity reported separately, with projections clearly marked apart from measurements

### v3.0: On-device personal agent

Built on the existing inference, scheduling and cluster interfaces. The design follows [PalmClaw](https://github.com/ModalityDance/PalmClaw)'s ideas, written for Lighthouse (PalmClaw is AGPL-3.0, so its ideas are reused, not its code).

- [ ] First workflows: search local documents, summarize files, draft text, manage reminders the user approves
- [ ] Then persistent sessions, memory, skills (`SKILL.md`), scheduled tasks and MCP connections
- [ ] Android tools behind explicit permissions, a workspace boundary and confirmation for consequential actions
- [ ] Users can see which tools ran, which device did the work and whether an external service received any information
- [ ] Measured by task success, correctness, latency, resource use and recovery from interrupted operations

### v4.0: Multilingual voice conversation

- [ ] Speech recognition, conversation and speech synthesis combined into a hands-free, multilingual interface
- [ ] Compatible devices can share these stages; language detection, interruption, cancellation and recovery when a device drops out
- [ ] Measured by the delay from the end of the user's speech to the start of the spoken answer, plus transcription accuracy, answer quality and sustained energy use

### How success is judged

- Lighthouse is judged as personal infrastructure: representative daily tasks, with quality and responsiveness targets the user sets
- Cost compares reusing phones you already own with buying them: hardware, accessories, idle and active electricity, cooling, maintenance and replacement
- Energy and cost per successfully completed task, next to tokens per second

The goal is a personal AI server that is easy to assemble, useful for everyday work and open about what it can and cannot do. The phone farm shows where several phones add real value, and each stage follows reproducible evidence.

---

## Benchmarks

The measurements, method and an analytical model, with the design of a phone mesh derived from them, are written up as a paper: [Commodity Smartphones as LLM Inference Nodes (PDF)](docs/paper/lighthouse-paper.pdf). The raw measurements, including the mesh runs, are on [Hugging Face](https://huggingface.co/datasets/DavidSAkbulut/Mobile-llm-server-lighthouse).

**Phones measured** (named by hardware, not by model):

| | Phone A | Phone B | Phone C | Phone D |
|---|---|---|---|---|
| Processor | Snapdragon 7s Gen 2 | Snapdragon 750G | Exynos 9611 | Snapdragon 865 |
| CPU architecture | ARMv8.2-A, 4× Cortex-A78 2.40 GHz + 4× Cortex-A55 1.96 GHz | ARMv8.2-A, 2× Cortex-A77 2.21 GHz + 6× Cortex-A55 1.80 GHz | ARMv8.0-A (no dot product), 4× Cortex-A73 2.31 GHz + 4× Cortex-A53 1.74 GHz | ARMv8.2-A, 1× Cortex-A77 2.84 GHz + 3× Cortex-A77 2.42 GHz + 4× Cortex-A55 1.80 GHz |
| GPU | Adreno 710 | Adreno 619 | Mali-G72 MP3 | Adreno 650 |
| RAM | 12 GB | 6 GB | 4 GB | 6 GB |
| Storage | 256 GB | 64 GB | 128 GB | 128 GB |
| Android | 16 | 12 | 13 | 13 |

**Repeated runs on two phones** (December 2026): five runs each, a 496-token prompt whose first words change every run so
the prefix cache cannot help, CPU with four threads, measured with [`tools/bench/repeat.sh`](tools/bench/repeat.sh);
mean ± standard deviation in tokens per second.

| Model (Qwen2.5, Q4_0) | Phone A, prompt | Phone A, answer | Phone B, prompt | Phone B, answer |
|---|---|---|---|---|
| 0.5B | 348 ± 4 | 21.5 ± 3.8 | 74.3 ± 1.0 | 15.5 ± 0.1 |
| 1.5B | 112 ± 1 | 10.9 ± 0.6 | 24.8 ± 0.7 | 6.0 ± 0.2 |
| 3B | 48.6 ± 3.4 | 6.2 ± 0.2 | 12.3 ± 0.1 | 3.33 ± 0.04 |
| 3B with 0.5B draft | 46.1 ± 1.5 | 4.1 ± 0.3 | 12.3 ± 0.1 | 1.9 ± 0.1 |

The same 3B file on a laptop GTX 1650 Ti (Ollama, CUDA) answers at 57.2 tokens/s, 9x phone A. Phones are no match
for a GPU in speed; what they add is model memory, 7.1 GB usable on a 12 GB phone. The paper has the full comparison.

```bash
ADB=/path/to/adb LH_JSON=out.json tools/bench/repeat.sh qwen2.5-3b-instruct-q4_0 false 5   # model, draft, runs
```

The single-run table below is from an earlier build; it is kept for the GPU rows and the screen measurements.

Qwen2.5 0.5B Instruct on phone A (Snapdragon 7s Gen 2: 4× Cortex-A78 + 4× Cortex-A55, Adreno 710 GPU, 12 GB, Android 16), one
request with a 546-token prompt and a short answer, measured with [`tools/bench/bench.sh`](tools/bench/bench.sh)
(December 2026). "Slowest screenshot" is the longest the screen took to produce one frame
during the request: seconds mean the phone felt frozen.

| Runs on | File | Prompt reading | Answer | Slowest screenshot |
|---|---|---|---|---|
| CPU | Q4_K_M | 5.6 s (98 tok/s) | 21 tok/s | 1.3 s |
| CPU | **Q4_0** | **2.1 s (263 tok/s)** | 22 tok/s | 1.3 s |
| CPU | Q8_0 | 1.8 s (303 tok/s) | 18 tok/s | 1.3 s |
| OpenCL GPU, 64-token slices | Q4_K_M | 12.1 s | 11 tok/s | n/a |
| OpenCL GPU, 64-token slices | Q4_0 | 12.3 s | 10 tok/s | 0.65 s |
| OpenCL GPU, 64-token slices | Q8_0 | 10.9 s | 11 tok/s | 2.7 s |
| OpenCL GPU, 128-token slices | Q4_0 | 15.1 s | 10 tok/s | 2.5 s |
| OpenCL GPU, 256-token slices | Q4_0 | 15.7 s | 9 tok/s | 4.2 s |

What follows from it:
- On the CPU, Q4_0 reads prompts 2.7x faster than Q4_K_M (llama.cpp repacks Q4_0 for the CPU's
  dot-product instructions), so the download list offers Q4_0 files.
- On this phone's GPU every format is 2-7x slower than the CPU, so OpenCL stays experimental and
  off by default. Small slices with a pause keep the screen responsive; bigger ones are slower and
  freeze it.
- Why the GPU is slow here (OpenCL kernel timing, `-PclProfiling=true` debug build): the GPU is busy
  98% of the prompt time, so copies between CPU and GPU are not the cause. 40% goes to the K and V
  projections: llama.cpp uses its fast Adreno kernels only for weights with at least 512 output rows,
  and Qwen2.5 0.5B's have 128 (Qwen2.5 1.5B and Gemma 3 1B have 256; Llama 3.2 and Qwen3 are above
  512). Another 36% goes to attention, which runs without flash attention because Adreno's compiler
  crashes on that kernel. The matrix work on the fast kernels takes only 1.6 s of the 10.8 s.

To measure your own phone: install a debug build, put the model on it, then

```bash
ADB=/path/to/adb tools/bench/bench.sh qwen2.5-0.5b-instruct-q4_0 false 450        # CPU
ADB=/path/to/adb tools/bench/bench.sh qwen2.5-0.5b-instruct-q4_0 true 450 64 4    # GPU, 64-token slices, 4 ms pause
```

---

## License

[MIT](LICENSE). llama.cpp and the other bundled libraries keep their own licenses.
