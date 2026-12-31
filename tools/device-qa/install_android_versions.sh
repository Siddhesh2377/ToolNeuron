#!/usr/bin/env bash
# Install Android 10 / 11 / 13 / 15 emulator images and create one AVD per API.
#
# Usage:
#   ./install_android_versions.sh [api ...]       # default: 29 30 33 35
#   ANDROID_API_IMAGES="29 30 33 35" ./install_android_versions.sh
#
# Requires Android SDK cmdline-tools (sdkmanager + avdmanager) and emulator.
# Each AVD is named tn_api<API> and uses the google_apis/x86_64 image.
set -euo pipefail

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager"
AVDMANAGER="$SDK/cmdline-tools/latest/bin/avdmanager"
if [[ ! -x "$SDKMANAGER" ]]; then
  SDKMANAGER="$(command -v sdkmanager || true)"
fi
if [[ ! -x "$AVDMANAGER" ]]; then
  AVDMANAGER="$(command -v avdmanager || true)"
fi
if [[ -z "$SDKMANAGER" || -z "$AVDMANAGER" ]]; then
  echo "ERROR: sdkmanager/avdmanager not found. Set ANDROID_SDK_ROOT or install Android cmdline-tools." >&2
  exit 1
fi
if [[ ! -x "$SDK/emulator/emulator" ]]; then
  echo "ERROR: emulator not found at $SDK/emulator/emulator" >&2
  exit 1
fi

if [[ $# -gt 0 ]]; then
  APIS=("$@")
else
  # shellcheck disable=SC2206
  APIS=(${ANDROID_API_IMAGES:-29 30 33 35})
fi

declare -A IMAGE_NAME=(
  [29]="Android 10"
  [30]="Android 11"
  [33]="Android 13"
  [35]="Android 15"
)

for API in "${APIS[@]}"; do
  IMG="system-images;android-${API};google_apis;x86_64"
  PLATFORM="platforms;android-${API}"
  IMG_DIR="$SDK/system-images/android-${API}/google_apis/x86_64"
  if [[ ! -d "$IMG_DIR" ]]; then
    echo "==> Installing ${IMAGE_NAME[$API]:-Android API $API} image ($IMG)"
    yes | "$SDKMANAGER" "$PLATFORM" "$IMG" >/tmp/tn_sdk_install_api${API}.log 2>&1 || {
      echo "ERROR: sdkmanager failed; see /tmp/tn_sdk_install_api${API}.log" >&2
      tail -20 /tmp/tn_sdk_install_api${API}.log >&2
      exit 1
    }
    echo "    installed."
  else
    echo "==> Image already installed: ${IMAGE_NAME[$API]:-Android API $API} ($API)"
    # Make sure the matching platform is present too.
    if [[ ! -d "$SDK/platforms/android-${API}" ]]; then
      yes | "$SDKMANAGER" "$PLATFORM" >/tmp/tn_sdk_install_api${API}.log 2>&1 || true
    fi
  fi

  AVD="tn_api${API}"
  if "$AVDMANAGER" list avd 2>/dev/null | grep -q "Name: ${AVD}$"; then
    echo "==> AVD already exists: $AVD"
  else
    echo "==> Creating AVD $AVD (Pixel 5 profile)"
    echo "no" | "$AVDMANAGER" create avd -n "$AVD" -k "$IMG" -d pixel_5 --force >/tmp/tn_avd_create_api${API}.log 2>&1 || {
      echo "ERROR: avdmanager failed; see /tmp/tn_avd_create_api${API}.log" >&2
      tail -20 /tmp/tn_avd_create_api${API}.log >&2
      exit 1
    }
  fi

  CFG="$HOME/.android/avd/${AVD}.avd/config.ini"
  if [[ -f "$CFG" ]]; then
    # Normalize settings that make headless UI automation more reliable.
    python3 - "$CFG" <<'PY'
import sys
from pathlib import Path
p = Path(sys.argv[1])
lines = p.read_text().splitlines()
want = {
    "hw.keyboard": "yes",
    "hw.ramSize": "3072",
    "vm.heapSize": "512",
    "hw.gpu.enabled": "yes",
    "hw.gpu.mode": "swiftshader_indirect",
}
seen = set()
out = []
for line in lines:
    if "=" in line:
        key = line.split("=", 1)[0].strip()
        if key in want:
            out.append(f"{key}={want[key]}")
            seen.add(key)
            continue
    out.append(line)
for key, val in want.items():
    if key not in seen:
        out.append(f"{key}={val}")
p.write_text("\n".join(out) + "\n")
PY
  fi
  echo "    AVD ready: $AVD"
done

echo
echo "Installed AVDs:"
"$SDK/emulator/emulator" -list-avds | grep '^tn_api' || true
echo
echo "Next: ./run_android_matrix.sh --apis \"${APIS[*]}\""
