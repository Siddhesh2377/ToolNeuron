# Inference Engine & `llama.cpp` Troubleshooting Guide

This guide documents how ToolNeuron runs local GGUF models via `libs/gguf_lib-release.aar`, how to diagnose and resolve model loading errors or generation hangs, and how to upgrade the underlying `llama.cpp` AAR.

---

## 1. Engine Overview & Supported GGUF Architectures

Local LLM, VLM, and dense RAG embedding inference run inside the isolated `:inference` process (`InferenceService`) using `GGMLEngine` from `libs/gguf_lib-release.aar`.

The bundled `libgguf_lib.so` (rebuilt on upstream-rebased `llama.cpp` in commit `7708976`, linked with `libunwind.a` ahead of `libpdfium.so`) supports modern GGUF architectures including:

- **Gemma**: `gemma3`, `gemma3n`, `gemma4`
- **Qwen**: `qwen2`, `qwen2moe`, `qwen2vl`, `qwen3`, `qwen3vl`, `qwen3next`, `qwen35`
- **Llama & Mistral**: `llama`, `llama4`, `mistral3`
- **Reasoning & Compact Models**: `deepseek` (DeepSeek-R1/V4), `glm4` / `glm4-moe`, `lfm2` / `lfm2moe`, `smollm3`, `phi3`, `minimax-m2` / `minimax-m3`, `gpt-oss`, `exaone`
- **Multimodal Vision**: `mtmd` vision projectors (`mmproj-*.gguf`) colocated in the model's VLM directory

---

## 2. Diagnosing Model Load Failures & Hangs

### Symptom A: Model fails to load or hangs during startup
1. **Disable `Memory Map (mmap)`** in **Model Config → Loading — Advanced (llama.cpp)**.
   - On some Android devices—especially when loading models via SAF (`content://` URIs) or FUSE-backed storage—`mmap` can stall, trigger slow page faults, or crash with `SIGBUS`. Turning `useMmap = false` reads weights sequentially instead.
2. **Lower `Context Size` and `Batch Size`**:
   - Start with `contextSize = 4096` (or `2048` on 6–8 GB RAM phones) and `batchSize = 256` or `512`.
   - Keep `KV Cache — Keys` and `KV Cache — Values` at `q8_0` (or `q4_0` on tight RAM) rather than `f16`.
3. **Check `Flash Attention` and `Backend Op Offload`**:
   - Most modern models run faster with `flashAttn = true` and `opOffload = true`, but certain quantizations or older SoC drivers can stall or emit corrupted tokens. Toggle either off per-model to isolate driver/kernel issues.
4. **Verify file integrity**:
   - `InferenceService.loadModel` validates that the file exists and is non-empty before invoking JNI. Partial downloads should be deleted and re-downloaded.
   - `InferenceClient.loadModel` / `loadModelFromUri` enforce a 180-second timeout so a wedged native load fails cleanly instead of spinning forever.

### Symptom B: Model starts generating, then stops or hangs forever without answering
1. **Process OOM / LMK Kill**:
   - If Android kills `:inference` mid-generation, `InferenceClient` now tracks every active stream in `ActiveGenerationRegistry` and immediately emits `InferenceEvent.Error(...)` and closes the flow instead of hanging the UI indefinitely.
   - Fix: choose a smaller quantization (`Q4_K_M` or `IQ4_XS`), lower `contextSize`, or disable `mlock`.
2. **Reasoning / Thinking Models (`Qwen3`, `DeepSeek-R1`, `Gemma 4`) looping or ignoring stop tokens**:
   - Open **Model Config → Prompt → Chat Template Override** and supply the model card's recommended Jinja chat template if the GGUF's embedded template is malformed.
   - In **Sampling — Advanced**, enable **DRY Multiplier** (`0.8`, `DRY Base = 1.75`, `DRY Allowed Length = 2`, `DRY Penalty Window = Full context`) to break repetition loops.
3. **Thermal Throttling Slowdowns**:
   - Enable **Thermal Auto-Throttling** (`autoThermalMode = true`) in **Loading — Advanced (llama.cpp)** so `GGMLEngine` steps down thread counts gracefully before the SoC throttles to a crawl.
   - Ensure `Thread Mode` is set to **Balanced** (`1`) rather than **Power saver** (`0`) unless battery savings are the priority.

---

## 3. Shared Configuration Defaults (`ModelConfigDefaults`)

Both `ModelConfigScreen` and `InferenceService` share `ModelConfigDefaults` / `GgufLoadOptions` so opening and saving Model Config never silently downgrades runtime settings:

| Parameter | JSON Key | Default | Range / Values |
| :--- | :--- | :--- | :--- |
| Context Size | `contextSize` | `4096` | `256..131072` (UI: `512..32768`) |
| Thread Mode | `threadMode` | `1` (Balanced) | `0` Power saver, `1` Balanced, `2` Performance |
| Manual Threads | `threads` | `0` (Auto) | `0..64` (UI: `0..16`) |
| Batch Size | `batchSize` | `512` | `64..4096` (UI: `128..2048`) |
| Flash Attention | `flashAttn` | `true` | `Boolean` |
| Memory Map | `useMmap` | `true` | `Boolean` |
| Lock in RAM | `useMlock` | `false` | `Boolean` |
| Backend Op Offload | `opOffload` | `true` | `Boolean` |
| KV Cache K / V | `cacheTypeK`, `cacheTypeV` | `"q8_0"` | `"f16"`, `"q8_0"`, `"q4_0"` |
| Thermal Auto-Mode | `autoThermalMode` | `false` | `Boolean` |
| Chat Template Override | `chatTemplate` | `""` (GGUF default) | Optional Jinja template string |
| DRY Penalty Window | `dryPenaltyLastN` | `-1` (Full context) | `-1` or `1..2048` |

---

## 4. Upgrading `libs/gguf_lib-release.aar`

The C++ source for `gguf_lib` (`llama.cpp-android`) is maintained in the companion `Ai-Systems-New` (`:gguf_lib`) repository, not inside `ToolNeuron2.0`. When upstream `llama.cpp` adds new model architectures or bug fixes:

1. Rebase `llama.cpp-android` on the target upstream `ggml-org/llama.cpp` tag in `Ai-Systems-New`.
2. Verify CMake links `libunwind.a` **ahead** of `libpdfium.so` (required so C++ exceptions inside `llama.cpp`—including ordinary model load failures—unwind cleanly instead of terminating `:inference`).
3. Build the release AAR for `arm64-v8a` and `x86_64`, and copy it to `libs/gguf_lib-release.aar`.
4. Run the JVM unit tests and on-device smoke tests:
   ```sh
   ./gradlew :app:testDebugUnitTest
   ./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.dark.tool_neuron.GgufBackendDeviceTest
   ```
