# ToolNeuron 2.0 — Architecture Guide

ToolNeuron is an offline-first, privacy-focused Android AI assistant built with Kotlin, Jetpack Compose (Material 3 Expressive), Hilt, and C++17/JNI native libraries. There are no Google Play Services dependencies, no telemetry SDKs, and no cloud backends.

---

## 1. Multi-Process Runtime Architecture

ToolNeuron splits UI, local inference, and the optional LAN HTTP server into three isolated Android processes so native memory pressure, OOM kills, or GPU/CPU driver faults in inference never corrupt the encrypted UI vault.

```mermaid
flowchart LR
    subgraph APP[":app Process (UI + Vault)"]
        UI["Compose UI & ViewModels"]
        HXS["HXS Encrypted Vaults + Keystore DEK"]
        IC["InferenceClient (AIDL)"]
        SC["ServerController (AIDL)"]
    end

    subgraph INF[":inference Process (Foreground Service)"]
        IS["InferenceService"]
        GGML["GGMLEngine (llama.cpp + VLM + mtmd)"]
        RAG["RAGEngine (Embeddings + pdfium)"]
        VOICE["sherpa-onnx (TTS / STT)"]
        SD["StableDiffusionManager (QNN / MNN)"]
    end

    subgraph SRV[":server Process (Foreground Service)"]
        RS["RemoteServerService"]
        HTTP["NativeServer (cpp-httplib)"]
        REG["ServerEngineRegistry (Lazy Engines)"]
    end

    UI --> HXS
    UI --> IC
    UI --> SC
    IC <-->|IInferenceService AIDL| IS
    IS --> GGML
    IS --> RAG
    IS --> VOICE
    IS --> SD
    SC <-->|IRemoteServerService AIDL| RS
    RS --> HTTP
    HTTP --> REG
```

### Key Process Invariants
- **`:app`** owns the Android Keystore DEK, all HXS encrypted vaults (`app_prefs/`, `chat_store_v2/`, `chat_documents_meta_v1/`, `rag_keyword_v1/`, `download_history_v1/`), Hilt DI, and Compose UI.
- **`:inference`** (`InferenceService`, `stopWithTask="true"`) hosts `GGMLEngine`, `RAGEngine`, `sherpa-onnx`, and `StableDiffusionManager`. Binary payloads (images, audio, RAG bytes) cross AIDL via `ParcelFileDescriptor` pipes rather than inline Binder buffers.
- **`:server`** (`RemoteServerService`, `stopWithTask="false"`) runs an OpenAI-compatible HTTP server (`cpp-httplib`) with lazy per-capability engine instances. It never opens HXS directly; bearer tokens and config are pushed over AIDL.

---

## 2. Gradle Module Map (11 Modules)

| Module | Layer | Responsibility |
| :--- | :--- | :--- |
| `:app` | Android App | Compose UI, ViewModels (`com.dark.tool_neuron.viewmodel`), Hilt DI, AIDL services/clients. Only module that runs R8 minification. |
| `:hxs` | C++17 / JNI | Schema-free encrypted KV store (`libhxs.so`) with LZ4 compression, WAL (`HXSW`), RB-tree indexes, and native BM25 keyword search. |
| `:hxs_encryptor` | C++17 / JNI | Cryptography & integrity (`libhxs_encryptor.so`) using BoringSSL + liboqs: AES-256-GCM, ChaCha20-Poly1305, Argon2id, HKDF, X25519+ML-KEM-768, Ed25519+ML-DSA-65, `PolicyEngine`, `AuthNative`, `BootIntegrity`. |
| `:native-server` | C++17 / JNI | Embedded OpenAI-compatible HTTP server (`cpp-httplib` v0.18.5 + `nlohmann/json` v3.11.3). |
| `:download_manager` | C++17 / JNI | Privacy-focused resumable foreground downloader (`HxdManager` / `HxdService`) using POSIX file I/O and SHA-256 verification. |
| `:networking` | C++17 / JNI | `WebNative` backed by curl-impersonate + bundled `cacert.pem` for HuggingFace Explorer and single-shot `/search`. |
| `:plugin-api` | Kotlin | Pure-Kotlin contract (`Plugin`, `PluginContext`, `PluginCapability`, `OnnxApi`, `HxsApi`, `NetworkApi`). |
| `:plugin-exc` | Android Lib | Sandboxed plugin host (`DexClassLoader`, `CapabilityGate`, `PluginRegistry`, `PluginDock`, ONNX Runtime). |
| `:plugins:notes` | Plugin | First-party notes plugin packaged via `./gradlew :plugins:notes:packagePlugin`. |
| `:plugins:counter` | Plugin | First-party counter sample plugin. |
| `:plugins:expense` | Plugin | First-party expense classifier plugin with bundled ONNX model. |

### Prebuilt AARs (`libs/`)
- `libs/gguf_lib-release.aar` — `GGMLEngine`, `RAGEngine`, `HardwareEngine` (`llama.cpp-android` + `mtmd` VLM + `pdfium`).
- `libs/ai_sherpa-release.aar` — `sherpa-onnx` offline TTS (VITS/Kokoro) and STT (Whisper).
- `libs/ai_sd-release.aar` — On-device Stable Diffusion (QNN NPU + MNN CPU).
- `libs/tn_security-release.aar` — Structured native crash, error, and event reporting (`TnSecurity`).

---

## 3. UI & Persistence Conventions

- **Single `Scaffold`**: `AppScaffold` is the top-level scaffold. Screens receive `innerPadding: PaddingValues` and render `Box` / `Column` / `LazyColumn` directly, using overlay `SnackbarHost`s instead of nested `Scaffold`s.
- **HXS-Only Storage**: No `SharedPreferences`, Room, or DataStore. The only intentional non-HXS files are `app_bootstrap/k.bin` (wrapped Keystore DEK) and content-addressed encrypted RAG source blobs.
- **ViewModel Placement**: All `@HiltViewModel` classes live in `com.dark.tool_neuron.viewmodel`.
