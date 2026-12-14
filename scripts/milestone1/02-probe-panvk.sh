#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1B: Probe Mesa PanVK (libvulkan_panfrost.so) on Mali-G57 MC2 via gpu-host
# with M2V_SMALL_FLOOR=1 (512 workgroups, optional shaderOutputLayer), completely rootless.
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$REPO/build/milestone1"
GPU_OUT="$REPO/build/gpu"
mkdir -p "$OUT"

REQ=(
  "$GPU_OUT/host/bin/gpu-host"
  "$GPU_OUT/host/bin/reims-vgpu-compile"
  "$GPU_OUT/host/lib/libreims_vgpu.so"
  "$GPU_OUT/driver/libidroid_vulkan.so"
  "$GPU_OUT/driver/libvulkan_panfrost.so"
)
for f in "${REQ[@]}"; do
  if [ ! -f "$f" ]; then
    echo "error: missing $f" >&2
    echo "Build GPU stack first:" >&2
    echo "  scripts/build-gpu.sh lib bundle host" >&2
    echo "  PANVK=/path/to/libvulkan_panfrost.so PANVK_NOTICES=/path/to/NOTICE.txt scripts/build-gpu.sh driver" >&2
    exit 1
  fi
done

ADB_ARGS=()
[ -n "${ANDROID_SERIAL:-}" ] && ADB_ARGS+=(-s "$ANDROID_SERIAL")

T="/data/local/tmp/idroid-m1/gpu"
echo "[1/3] Pushing gpu-host + PanVK driver stack to $T..."
adb "${ADB_ARGS[@]}" shell "mkdir -p $T/bin $T/lib $T/driver $T/tmp $T/cache"
adb "${ADB_ARGS[@]}" push -q "$GPU_OUT/host/bin/gpu-host" "$T/bin/gpu-host"
adb "${ADB_ARGS[@]}" push -q "$GPU_OUT/host/bin/reims-vgpu-compile" "$T/bin/reims-vgpu-compile"
adb "${ADB_ARGS[@]}" push -q "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/lib/libreims_vgpu.so"
for lib in "$GPU_OUT/driver/"*.so; do
  adb "${ADB_ARGS[@]}" push -q "$lib" "$T/driver/$(basename "$lib")"
done
adb "${ADB_ARGS[@]}" shell "chmod 0755 $T/bin/gpu-host $T/bin/reims-vgpu-compile"

echo "[2/3] Launching gpu-host probe with PanVK + M2V_SMALL_FLOOR=1..."
adb "${ADB_ARGS[@]}" shell "
  cd $T && rm -f probe.log
  LD_LIBRARY_PATH=$T/lib \
  HOME=$T TMPDIR=$T/tmp \
  MESA_SHADER_CACHE_DIR=$T/cache \
  MESA_SHADER_CACHE_MAX_SIZE=512M \
  MESA_VK_ENABLE_SUBMIT_THREAD=1 \
  IDROID_VULKAN_DRIVER_DIR=$T/driver/ \
  IDROID_VULKAN_HOOK_DIR=$T/driver/ \
  IDROID_VULKAN_DRIVER_NAME=libvulkan_panfrost.so \
  PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 \
  M2V_SMALL_FLOOR=1 \
  $T/bin/gpu-host --driver $T/driver --surface-ram 512 -v @idroid-m1-probe > probe.log 2>&1 < /dev/null &
  H=\$!
  i=0
  while [ \$i -lt 100 ]; do
    grep -q 'listening on' probe.log 2>/dev/null && break
    kill -0 \$H 2>/dev/null || break
    sleep 0.1
    i=\$((i+1))
  done
  OK=0
  grep -q 'listening on' probe.log 2>/dev/null && OK=1
  kill \$H 2>/dev/null || true
  wait \$H 2>/dev/null || true
  cat probe.log
  [ \$OK -eq 1 ]
" | tee "$OUT/02-panvk-probe.log"

echo ""
echo "[3/3] PanVK probe PASSED. Saved log to $OUT/02-panvk-probe.log"
