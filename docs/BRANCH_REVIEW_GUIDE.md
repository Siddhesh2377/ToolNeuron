# Branch Review & Developer Guide

All work is organized into small, focused topic branches off `re-write` with atomic English commits. **No Pull Requests have been opened yet** so reviewers and developers can inspect each branch independently.

> **Graphify Isolation**: The personal fork knowledge graph lives exclusively on `chore/graphify-setup`. All four reviewer/developer branches below contain **zero** Graphify files.

---

## Topic Branches

### 1. `fix/about-credits-and-ui-bugs`
Focused UI and navigation bug fixes:
- **`CreditsScreen`**: Adds a 45s fallback duration when `MediaPlayer` fails to initialize, removes the full-viewport top/bottom blank grey spacers, enables manual scrolling, and pauses/resumes audio on lifecycle events instead of abruptly exiting.
- **`SettingsSectionScreen` & `SettingsViewModel`**: Renders previously dropped `snackbarMessage` notifications via an overlay `SnackbarHost` (no nested `Scaffold`), formats PIN lockout durations into human-readable text instead of raw epoch milliseconds, eliminates the initial `"Nothing to configure here yet."` flash, and removes the `AnimatedRow` height-hiding reset on `LazyColumn` recycle.
- **`TermsConditionsScreen` & `TNavigation`**: Allows system Back navigation when opened from **Settings → About → Terms of use** while keeping the back-block during mandatory first-run onboarding.
- **`HomeViewModel`**: Fixes `/search` prefix stripping to be case-insensitive (`/Search`, `/SEARCH`, `/search`) without hijacking words like `/searching`.
- **Tests**: Adds `LockoutFormattingTest` and `WebSearchInputParserTest`.

### 2. `fix/inference-loading-and-settings`
Inference reliability, hang prevention, and `llama.cpp` (`GGMLEngine`) settings parity:
- **`ModelConfigDefaults` & `GgufLoadOptions`**: Single source of truth for GGUF loading and sampling defaults (`threadMode = 1`, `flashAttn = true`, `batchSize = 512`, `useMmap = true`, `opOffload = true`), fixing the silent downgrade where opening and saving `ModelConfigScreen` reset models to Power Saver + Flash Attention OFF.
- **`ActiveGenerationRegistry` & `InferenceClient`**: Tracks all active generation streams (`generate`, `generateMultiTurn`, `compactConversation`, `generateVlm`) so `:inference` crashes/OOMs/unbinds emit `InferenceEvent.Error` and close immediately instead of hanging forever. Adds a 180s load timeout and stops generation on stream cancellation.
- **`InferenceService`**: Serializes `loadModel`, `loadModelFromFd`, and `unloadModel` with a coroutine `Mutex`, stops active generation before unloading, validates model file existence/size, adds FD diagnostics, and wires `threads`, `batchSize`, `useMmap`, `useMlock`, `opOffload`, `autoThermalMode`, and `chatTemplate` into `GGMLEngine`.
- **`ModelConfigScreen`**: Aligns defaults with `ModelConfigDefaults` and adds collapsible **Loading — Advanced (llama.cpp)** controls, **Chat Template Override**, and **DRY Penalty Window** (`dryPenaltyLastN`).
- **Tests**: Adds `ModelConfigDefaultsTest` and `ActiveGenerationRegistryTest`.

### 3. `test/unit-and-regression-suite`
Standalone JVM unit tests for previously untested core utilities:
- `VlmPathsTest` — projector discovery, case-insensitive matching, folder sanitization, and containment checks.
- `FormatUtilsTest` — parameter count and quantization tag extraction for modern GGUF filenames.
- `MarkdownStripperTest` — fenced code, inline code, links, headings, math delimiters, and HTML stripping.

### 4. `docs/english-architecture-and-guides`
Detailed English documentation:
- Updates `CLAUDE.md` (`minSdk 31`, `targetSdk 37`) and `README.md`.
- Adds `docs/ARCHITECTURE.md`, `docs/INFERENCE_TROUBLESHOOTING.md`, and this `docs/BRANCH_REVIEW_GUIDE.md`.

### 5. `chore/graphify-setup` *(Personal Fork Only)*
- Adds `.graphifyignore`, Antigravity agent rules/workflows (`.agents/`), and the generated Graphify knowledge graph (`graphify-out/`).

---

## Verification Commands

Run on any reviewer/developer branch:
```sh
./gradlew :app:testDebugUnitTest
./gradlew :app:compileDebugKotlin
```

Confirm Graphify isolation on any reviewer/developer branch:
```sh
git diff --name-only re-write..HEAD | grep -i graphify || echo "CLEAN"
```
