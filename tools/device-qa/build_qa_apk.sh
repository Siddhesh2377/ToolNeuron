#!/usr/bin/env bash
# Build a debug QA APK with a lower minSdk for older-Android testing.
# The production minSdk in app/build.gradle.kts stays unchanged.
#
# Usage: ./build_qa_apk.sh [minSdk] [output.apk]
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
MIN="${1:-29}"
OUT="${2:-$HERE/results/qa-apk/ToolNeuron-debug-minSdk${MIN}.apk}"

cd "$REPO"
./gradlew assembleDebug -Ptn.qaMinSdk="$MIN" -x lint --offline
mkdir -p "$(dirname "$OUT")"
cp "$REPO/app/build/outputs/apk/debug/app-debug.apk" "$OUT"
echo "QA APK: $OUT"
