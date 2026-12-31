#!/usr/bin/env bash
# Run the portable ToolNeuron ADB QA suite against one connected device.
#
# Usage:
#   ./run_device_qa.sh [APK] [extra device_qa.py args...]
#
# With one device online the serial is auto-detected. With more than one,
# pass:  ./run_device_qa.sh app-debug.apk --serial <adb-serial>
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"

APK="${1:-$REPO/app/build/outputs/apk/debug/app-debug.apk}"
if [[ $# -gt 0 ]]; then shift; fi

STAMP="$(date +%Y%m%d_%H%M%S)"
OUT="${QA_OUTPUT_DIR:-$HERE/results/run_$STAMP}"
mkdir -p "$OUT"

exec python3 "$HERE/device_qa.py" --apk "$APK" --output-dir "$OUT" "$@"
