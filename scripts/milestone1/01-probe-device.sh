#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1A: Probe target Android device (Helio G100 / Cortex-A76+A55 / Mali-G57 MC2)
# over ADB without root: Linux kernel, AT_HWCAP/2, ARMv8.2-8.5 ISA traps, seccomp, /dev/mali0.
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$REPO/build/milestone1"
mkdir -p "$OUT"

NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}"
if [ -z "$NDK" ]; then
  echo "error: set ANDROID_NDK to your Android NDK path (e.g. export ANDROID_NDK=\$HOME/Android/Sdk/ndk/27.2.12479018)" >&2
  exit 1
fi

HOST_TAG="$(ls "$NDK/toolchains/llvm/prebuilt" | head -n 1)"
CC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/aarch64-linux-android33-clang"
[ -x "$CC" ] || { echo "error: clang not found at $CC" >&2; exit 1; }

echo "[1/3] Building spikes/p0probe.c for Android arm64..."
"$CC" -O2 -static "$REPO/spikes/p0probe.c" -o "$OUT/p0probe"

ADB_ARGS=()
[ -n "${ANDROID_SERIAL:-}" ] && ADB_ARGS+=(-s "$ANDROID_SERIAL")

echo "[2/3] Pushing p0probe to /data/local/tmp/idroid-m1/..."
adb "${ADB_ARGS[@]}" shell "mkdir -p /data/local/tmp/idroid-m1"
adb "${ADB_ARGS[@]}" push -q "$OUT/p0probe" /data/local/tmp/idroid-m1/p0probe
adb "${ADB_ARGS[@]}" shell "chmod 0755 /data/local/tmp/idroid-m1/p0probe"

echo "[3/3] Running hardware & seccomp probe..."
{
  echo "=== Device Identity ==="
  adb "${ADB_ARGS[@]}" shell 'printf "model=%s android=%s sdk=%s abi=%s\n" "$(getprop ro.product.model)" "$(getprop ro.build.version.release)" "$(getprop ro.build.version.sdk)" "$(getprop ro.product.cpu.abi)"'
  adb "${ADB_ARGS[@]}" shell 'printf "hardware=%s platform=%s egl=%s vulkan=%s\n" "$(getprop ro.hardware)" "$(getprop ro.board.platform)" "$(getprop ro.hardware.egl)" "$(getprop ro.hardware.vulkan)"'
  echo "=== p0probe ==="
  adb "${ADB_ARGS[@]}" shell "/data/local/tmp/idroid-m1/p0probe"
} | tee "$OUT/01-device-probe.log"

echo ""
echo "Saved log to $OUT/01-device-probe.log"
