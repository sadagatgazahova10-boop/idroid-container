#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1A: Probe target Android device (Helio G100 / Cortex-A76+A55 / Mali-G57 MC2)
# Standalone: requires ONLY adb when run from milestone1-bundle.zip (uses ./build/milestone1/p0probe).
# Falls back to compiling spikes/p0probe.c with ANDROID_NDK only if no prebuilt binary is present.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
LOG_DIR="$ROOT_DIR/build/milestone1"
mkdir -p "$LOG_DIR"

command -v adb >/dev/null 2>&1 || {
  echo "error: adb not found in PATH. Install Android platform-tools first." >&2
  exit 1
}

ADB_ARGS=()
[ -n "${ANDROID_SERIAL:-}" ] && ADB_ARGS+=(-s "$ANDROID_SERIAL")

if ! adb "${ADB_ARGS[@]}" get-state >/dev/null 2>&1; then
  echo "error: no authorized Android device found via adb." >&2
  echo "Enable USB Debugging on your phone, connect via USB, accept the RSA prompt, and check: adb devices" >&2
  exit 1
fi

P0PROBE=""
if [ -f "$ROOT_DIR/build/milestone1/p0probe" ]; then
  P0PROBE="$ROOT_DIR/build/milestone1/p0probe"
elif [ -f "$ROOT_DIR/bin/p0probe" ]; then
  P0PROBE="$ROOT_DIR/bin/p0probe"
elif [ -f "$ROOT_DIR/spikes/p0probe.c" ]; then
  NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}"
  if [ -z "$NDK" ]; then
    echo "error: prebuilt build/milestone1/p0probe not found and ANDROID_NDK is not set." >&2
    echo "Download milestone1-bundle.zip from GitHub Actions, or export ANDROID_NDK=/path/to/ndk." >&2
    exit 1
  fi
  HOST_TAG="$(ls "$NDK/toolchains/llvm/prebuilt" | head -n 1)"
  CC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/aarch64-linux-android33-clang"
  [ -x "$CC" ] || { echo "error: clang not found at $CC" >&2; exit 1; }
  echo "[1/3] Building spikes/p0probe.c for Android arm64..."
  "$CC" -O2 -static "$ROOT_DIR/spikes/p0probe.c" -o "$LOG_DIR/p0probe"
  P0PROBE="$LOG_DIR/p0probe"
else
  echo "error: p0probe binary not found under $ROOT_DIR/build/milestone1/p0probe" >&2
  exit 1
fi

echo "[1/3] Using p0probe: $P0PROBE"
echo "[2/3] Pushing probe binaries to /data/local/tmp/idroid-m1/..."
adb "${ADB_ARGS[@]}" shell "mkdir -p /data/local/tmp/idroid-m1"
adb "${ADB_ARGS[@]}" push "$P0PROBE" /data/local/tmp/idroid-m1/p0probe >/dev/null
adb "${ADB_ARGS[@]}" shell "chmod 0755 /data/local/tmp/idroid-m1/p0probe"

UNIT_BINS=()
for t in plainformtest armcapstest; do
  CAND=""
  for p in \
    "$ROOT_DIR/build/milestone1/host-tests/$t" \
    "$ROOT_DIR/build/host/$t" \
    "$ROOT_DIR/bin/host-tests/$t"; do
    if [ -f "$p" ]; then
      CAND="$p"
      break
    fi
  done
  if [ -n "$CAND" ]; then
    adb "${ADB_ARGS[@]}" push "$CAND" "/data/local/tmp/idroid-m1/$t" >/dev/null
    adb "${ADB_ARGS[@]}" shell "chmod 0755 /data/local/tmp/idroid-m1/$t"
    UNIT_BINS+=("$t")
  fi
done

echo "[3/3] Running hardware, seccomp & ISA unit probes on device..."
{
  echo "=== Device Identity ==="
  adb "${ADB_ARGS[@]}" shell 'printf "model=%s android=%s sdk=%s abi=%s\n" "$(getprop ro.product.model)" "$(getprop ro.build.version.release)" "$(getprop ro.build.version.sdk)" "$(getprop ro.product.cpu.abi)"'
  adb "${ADB_ARGS[@]}" shell 'printf "hardware=%s platform=%s egl=%s vulkan=%s\n" "$(getprop ro.hardware)" "$(getprop ro.board.platform)" "$(getprop ro.hardware.egl)" "$(getprop ro.hardware.vulkan)"'
  echo "=== /dev/mali0 permissions ==="
  adb "${ADB_ARGS[@]}" shell 'ls -lZ /dev/mali0 2>&1 || ls -l /dev/mali0 2>&1 || true'
  echo "=== p0probe ==="
  adb "${ADB_ARGS[@]}" shell "/data/local/tmp/idroid-m1/p0probe"
  if [ "${#UNIT_BINS[@]}" -gt 0 ]; then
    echo "=== On-device ARM64 unit tests ==="
    for t in "${UNIT_BINS[@]}"; do
      printf "%s:\n" "$t"
      adb "${ADB_ARGS[@]}" shell "/data/local/tmp/idroid-m1/$t"
    done
  fi
} | tee "$LOG_DIR/01-device-probe.log"

echo ""
echo "Saved log to $LOG_DIR/01-device-probe.log"
