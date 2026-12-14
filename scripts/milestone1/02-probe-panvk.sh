#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1B: Probe Mesa PanVK (libvulkan_panfrost.so) on Mali-G57 MC2 via gpu-host
# with M2V_SMALL_FLOOR=1 (512 workgroups, optional shaderOutputLayer), completely rootless.
# Standalone: requires ONLY adb when run from milestone1-bundle.zip.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
if [ -d "$ROOT_DIR/gpu" ]; then
  GPU_OUT="$ROOT_DIR/gpu"
  LOG_DIR="$ROOT_DIR/milestone1-logs"
else
  GPU_OUT="$ROOT_DIR/build/gpu"
  LOG_DIR="$ROOT_DIR/build/milestone1"
fi
mkdir -p "$LOG_DIR"

command -v adb >/dev/null 2>&1 || {
  echo "error: adb not found in PATH. Install Android platform-tools first." >&2
  exit 1
}

ADB_ARGS=()
[ -n "${ANDROID_SERIAL:-}" ] && ADB_ARGS+=(-s "$ANDROID_SERIAL")

if ! adb "${ADB_ARGS[@]}" get-state >/dev/null 2>&1; then
  echo "error: no authorized Android device found via adb." >&2
  echo "Enable USB Debugging on your phone, connect via USB, and check: adb devices" >&2
  exit 1
fi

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
    echo "Download milestone1-bundle.zip from GitHub Actions, or build GPU stack with:" >&2
    echo "  scripts/gpu-sources.sh reims-vgpu metal2vulkan libadrenotools" >&2
    echo "  RVG_COMMITTED_METALLIBS=1 scripts/build-gpu.sh lib host" >&2
    echo "  SKIP_TURNIP=1 PANVK=/path/to/libvulkan_panfrost.so PANVK_NOTICES=/path/to/NOTICE.txt scripts/build-gpu.sh driver" >&2
    exit 1
  fi
done

T="/data/local/tmp/idroid-m1/gpu"
echo "[1/3] Pushing gpu-host + PanVK driver stack from $GPU_OUT to $T..."
adb "${ADB_ARGS[@]}" shell "mkdir -p $T/bin $T/lib $T/driver $T/tmp $T/cache"
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/bin/gpu-host" "$T/bin/gpu-host" >/dev/null
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/bin/reims-vgpu-compile" "$T/bin/reims-vgpu-compile" >/dev/null
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/lib/libreims_vgpu.so" >/dev/null
for lib in "$GPU_OUT/driver/"*.so; do
  [ -f "$lib" ] || continue
  adb "${ADB_ARGS[@]}" push "$lib" "$T/driver/$(basename "$lib")" >/dev/null
done
adb "${ADB_ARGS[@]}" shell "chmod 0755 $T/bin/gpu-host $T/bin/reims-vgpu-compile"

echo "[2/3] Launching gpu-host probe with PanVK + M2V_SMALL_FLOOR=1..."
set +e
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
" | tee "$LOG_DIR/02-panvk-probe.log"
RC=${PIPESTATUS[0]}
set -e

echo ""
if [ "$RC" -eq 0 ]; then
  echo "[3/3] PanVK probe PASSED! Saved log to $LOG_DIR/02-panvk-probe.log"
else
  echo "[3/3] PanVK probe did NOT reach 'listening on' (exit=$RC)."
  echo "Saved diagnostic log to $LOG_DIR/02-panvk-probe.log — send this log so we can tune Mali/PanVK or stock Vulkan fallback."
  exit "$RC"
fi
