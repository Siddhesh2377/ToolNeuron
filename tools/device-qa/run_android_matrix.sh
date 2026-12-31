#!/usr/bin/env bash
# Boot each tn_api<API> AVD headlessly, run device_qa.py, stop it, then aggregate.
#
# Usage:
#   ./run_android_matrix.sh [--apk PATH] [--apis "29 30 33 35"] [--profile full|core]
#                            [--out DIR] [--port-base 5580]
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
EMULATOR="$SDK/emulator/emulator"
ADB="${ADB:-adb}"

APK="$REPO/app/build/outputs/apk/debug/app-debug.apk"
APIS="29 30 33 35"
PROFILE="full"
STAMP="$(date +%Y%m%d_%H%M%S)"
OUT="$HERE/results/matrix_$STAMP"
PORT=5580

while [[ $# -gt 0 ]]; do
  case "$1" in
    --apk) APK="$2"; shift 2 ;;
    --apis) APIS="$2"; shift 2 ;;
    --profile) PROFILE="$2"; shift 2 ;;
    --out) OUT="$2"; shift 2 ;;
    --port-base) PORT="$2"; shift 2 ;;
    -h|--help)
      sed -n '2,8p' "$0"; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
done

if [[ ! -x "$EMULATOR" ]]; then
  echo "ERROR: emulator not found at $EMULATOR" >&2
  exit 1
fi
if [[ ! -f "$APK" ]]; then
  echo "ERROR: APK not found: $APK" >&2
  exit 1
fi
mkdir -p "$OUT"
echo "APK: $APK"
echo "APIs: $APIS | profile: $PROFILE | output: $OUT"

wait_boot() {
  local serial="$1" timeout="${2:-240}" deadline
  deadline=$(( $(date +%s) + timeout ))
  while [[ $(date +%s) -lt $deadline ]]; do
    if [[ "$("$ADB" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; then
      if "$ADB" -s "$serial" shell pm path android 2>/dev/null | grep -q '^package:'; then
        return 0
      fi
    fi
    sleep 2
  done
  return 1
}

OVERALL=0
for API in $APIS; do
  AVD="tn_api${API}"
  if ! "$EMULATOR" -list-avds | grep -qx "$AVD"; then
    echo "==> Skipping API $API: AVD $AVD not found. Run ./install_android_versions.sh first." >&2
    mkdir -p "$OUT/api$API"
    echo "missing-avd" > "$OUT/api$API/exit_code.txt"
    OVERALL=1
    PORT=$((PORT + 2))
    continue
  fi
  SERIAL="emulator-${PORT}"
  RUN_DIR="$OUT/api${API}"
  mkdir -p "$RUN_DIR"
  echo
  echo "==> [API $API] starting $AVD on $SERIAL"
  "$EMULATOR" -avd "$AVD" -port "$PORT" \
    -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics \
    -gpu swiftshader_indirect -memory 3072 \
    -netdelay none -netspeed full \
    > "$RUN_DIR/emulator.log" 2>&1 &
  EMU_PID=$!

  if ! wait_boot "$SERIAL" 240; then
    echo "ERROR: emulator $SERIAL did not boot in 240s; see $RUN_DIR/emulator.log" >&2
    echo "boot-timeout" > "$RUN_DIR/exit_code.txt"
    kill "$EMU_PID" 2>/dev/null || true
    "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || true
    wait "$EMU_PID" 2>/dev/null || true
    OVERALL=1
    PORT=$((PORT + 2))
    continue
  fi

  # Keep normal animation scales: the Credits screen relies on a timed scroll.
  "$ADB" -s "$SERIAL" shell settings put global window_animation_scale 1 >/dev/null 2>&1 || true
  "$ADB" -s "$SERIAL" shell settings put global transition_animation_scale 1 >/dev/null 2>&1 || true
  "$ADB" -s "$SERIAL" shell settings put global animator_duration_scale 1 >/dev/null 2>&1 || true
  "$ADB" -s "$SERIAL" shell input keyevent 82 >/dev/null 2>&1 || true

  set +e
  PYTHONUNBUFFERED=1 python3 -u "$HERE/device_qa.py" \
    --serial "$SERIAL" \
    --apk "$APK" \
    --output-dir "$RUN_DIR" \
    --profile "$PROFILE" \
    --adb "$ADB"
  CODE=$?
  set -e
  echo "$CODE" > "$RUN_DIR/exit_code.txt"
  echo "==> [API $API] device_qa exit=$CODE"

  "$ADB" -s "$SERIAL" emu kill >/dev/null 2>&1 || true
  for _ in $(seq 1 20); do
    if ! kill -0 "$EMU_PID" 2>/dev/null; then break; fi
    sleep 1
  done
  if kill -0 "$EMU_PID" 2>/dev/null; then
    kill "$EMU_PID" 2>/dev/null || true
  fi
  wait "$EMU_PID" 2>/dev/null || true

  if [[ "$CODE" -eq 1 ]]; then OVERALL=1; fi
  PORT=$((PORT + 2))
done

python3 "$HERE/matrix_summary.py" "$OUT" || true
echo
echo "Matrix output: $OUT"
exit "$OVERALL"
