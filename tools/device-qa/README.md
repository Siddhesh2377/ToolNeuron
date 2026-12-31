# ToolNeuron device QA

A host-side Python + adb runner that installs the debug APK on a connected Android device, drives the app through uiautomator text/content-desc nodes, and records a pass/fail report. There are no fixed pixel coordinates, so it works across screen sizes and Android 10 through 17.

The runner is destructive by default. It uninstalls the app before installing the APK, sets up a PIN, and runs the panic wipe at the end. Use it on a QA device only. Pass `--keep-data` if you do not want the app uninstalled first.

## Requirements

- Host: Python 3.8+ and `adb` on `PATH`
- Device: Android 10+ (API 29+), unlocked, USB or wireless debugging authorised
- Device locale: English (the runner matches the app's English UI strings)

## Quick start on one device

```bash
cd tools/device-qa
./run_device_qa.sh ../../app/build/outputs/apk/debug/app-debug.apk
```

With one device online, the serial is detected automatically. With more than one device, pass `--serial`:

```bash
./run_device_qa.sh ../../app/build/outputs/apk/debug/app-debug.apk --serial emulator-5554
```

The default APK path is `app/build/outputs/apk/debug/app-debug.apk`, so `./run_device_qa.sh` works without arguments after a debug build.

Useful flags:

```bash
./run_device_qa.sh --help
./run_device_qa.sh app.apk --profile core    # skip online plugin/runtime tests
./run_device_qa.sh app.apk --keep-data       # install without uninstalling
```

## Tests in the suite

| ID | Flow |
|---|---|
| ONBOARD-01 | Fresh install onboarding: Terms, Dev Notes, PIN setup, theme, skip packs/RAG, Home |
| AUTH-01 | Background and relaunch shows PIN lock; correct PIN unlocks |
| AUTH-07 | HOME then relaunch after 200 ms still enforces PIN lock |
| ABOUT-01 | Terms opened from About returns to About on Back |
| CREDITS-01 | Credits survives landscape/portrait rotation; Back returns to chat |
| PRIV-02 | Panic PIN equal to the real PIN is rejected inline |
| PRIV-02B | Distinct panic PIN saves and shows Change/Remove panic PIN |
| PRIV-07 | Change PIN requires a re-entry confirmation step |
| AUTH-09 | Real PIN still unlocks while a panic PIN is armed |
| HF-04 | Invalid repository path shows inline error and adds nothing |
| SRV-02 | Invalid port shows validation and disables Start |
| STOR-05 | Voice models Browse opens Store filtered to voice repos |
| STOR-04 | Vision models Browse opens Store filtered to VLM repos |
| STOR-02 | Cache Clean opens confirmation and clears cache |
| IMPORT-01 | Local model import survives lock/unlock and shows the type picker |
| PLUG-05 | Rapid Install taps create one plugin with no staging or path error |
| PLUG-08 | Uninstall asks for confirmation; Cancel keeps the plugin |
| PLUG-04 | Backgrounded plugin container re-locks the app |
| IMG-01 | Image runtime reaches ready (arm64) or clean failure with Retry (x86_64), never stuck |
| PANIC-04 | Panic wipe removes plugin artifacts and shows Vault wiped |
| PANIC-03 | Relaunch after wipe starts fresh onboarding |

Each case scans logcat for `FATAL EXCEPTION`, native crashes, ANRs, and app process death. Online cases (plugins, image runtime) become `SKIP` when the test device has no network. If the APK's `minSdk` is newer than the device API, the runner records `COMPAT-01` as `BLOCKED` with the installer error and exits with code 2.

## Reports

Each run writes to `results/run_<timestamp>/`:

- `report.html` for browser viewing
- `report.md`, `results.csv`, `results.json`
- `report.xlsx` when `openpyxl` is available on the host
- `logs/<case>.log` and `shots/<case>.png` for failures and crashes

Exit codes: `0` when everything passed or skipped, `1` when any case failed, `2` for setup errors or an incompatible APK.

## Android 10 / 11 / 13 / 15 emulators

Install one system image per API and create `tn_api<API>` AVDs using the Pixel 5 profile and `google_apis` x86_64 images:

```bash
cd tools/device-qa
./install_android_versions.sh             # API 29, 30, 33, 35
# or choose versions:
./install_android_versions.sh 29 30 33 35
```

The API mapping is Android 10 (29), Android 11 (30), Android 13 (33), and Android 15 (35). The script needs Android SDK command-line tools (`sdkmanager`, `avdmanager`) and the emulator package. It skips images and AVDs that already exist.

Run all versions headlessly, one at a time, then build a combined matrix report:

```bash
./run_android_matrix.sh \
  --apk ../../app/build/outputs/apk/debug/app-debug.apk \
  --apis "29 30 33 35" \
  --profile full
```

Output goes to `results/matrix_<timestamp>/`:

- `api29/`, `api30/`, `api33/`, `api35/` with the full per-device report
- `matrix_summary.md`, `.html`, `.csv`, `.xlsx`, `.json`

The production build declares `minSdk = 31` (Android 12), so an unmodified APK installs on Android 13 and 15 and reports `COMPAT-01 BLOCKED` on Android 10 and 11.

To run the full suite on Android 10 and 11 too, build a debug QA APK with the lower manifest floor. This does not change the production floor:

```bash
./build_qa_apk.sh 29
# writes results/qa-apk/ToolNeuron-debug-minSdk29.apk
./run_android_matrix.sh \
  --apk results/qa-apk/ToolNeuron-debug-minSdk29.apk \
  --apis "29 30" --profile full
```

`build_qa_apk.sh` passes `-Ptn.qaMinSdk=29` to Gradle. The same switch works for a single device with `./run_device_qa.sh results/qa-apk/ToolNeuron-debug-minSdk29.apk`.

## Verified matrix

Run on 2026-12-30 with the debug build from this branch:

| Android | API | Emulator image | APK | Result |
|---|---|---|---|---|
| 10 | 29 | google_apis x86_64 | QA APK built with `-Ptn.qaMinSdk=29` | 21 / 21 PASS |
| 11 | 30 | google_apis x86_64 | QA APK built with `-Ptn.qaMinSdk=29` | 21 / 21 PASS |
| 13 | 33 | google_apis x86_64 | standard debug APK (`minSdk 31`) | 21 / 21 PASS |
| 15 | 35 | google_apis x86_64 | standard debug APK (`minSdk 31`) | 21 / 21 PASS |

The combined report is in `results/android_matrix_20261230/` (`matrix_summary.xlsx`, `.html`, `.md`, `.csv`, `.json`).

## Notes

- On x86_64 emulators the arm64-only `libai_sherpa.so` and `libai_sd.so` are missing. The runner skips voice tests and treats the image runtime's "failed + Retry" state as a pass. On arm64 devices it expects "ready".
- Rooted `google_apis` emulator images show a one-time "Root access detected" warning before Terms. The runner taps "I understand" and continues.
- The only device dependencies are `adb`, `uiautomator`, and shell input events. No custom IME or root is needed.
- A normal run finishes with the app back at fresh onboarding after the panic wipe. With `--keep-data`, the app stays installed and locked.
