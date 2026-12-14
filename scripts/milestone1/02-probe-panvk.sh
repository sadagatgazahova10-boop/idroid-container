#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1B: Probe Mesa PanVK (libvulkan_panfrost.so) on Mali-G57 MC2 via gpu-host
# with M2V_SMALL_FLOOR=1 (512 workgroups, optional shaderOutputLayer), completely rootless.
# Standalone: requires ONLY adb when run from milestone1-bundle.zip (reads ./build/gpu/).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
if [ -f "$ROOT_DIR/build/gpu/host/bin/gpu-host" ]; then
  GPU_OUT="$ROOT_DIR/build/gpu"
elif [ -f "$ROOT_DIR/gpu/host/bin/gpu-host" ]; then
  GPU_OUT="$ROOT_DIR/gpu"
else
  GPU_OUT="$ROOT_DIR/build/gpu"
fi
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
    echo "Download and unpack milestone1-bundle.zip from GitHub Actions, or build GPU stack with:" >&2
    echo "  scripts/gpu-sources.sh reims-vgpu metal2vulkan libadrenotools" >&2
    echo "  RVG_COMMITTED_METALLIBS=1 scripts/build-gpu.sh lib host" >&2
    echo "  SKIP_TURNIP=1 PANVK=/path/to/libvulkan_panfrost.so PANVK_NOTICES=/path/to/NOTICE.txt scripts/build-gpu.sh driver" >&2
    exit 1
  fi
done

T="/data/local/tmp/idroid-m1/gpu"
echo "[1/3] Pushing gpu-host + PanVK driver stack from $GPU_OUT to $T/bin..."
# gpu-host's use_driver() resolves libidroid_vulkan.so and libadrenotools hooks
# in the SAME directory as gpu-host (/proc/self/exe), matching Android's nativeLibraryDir.
adb "${ADB_ARGS[@]}" shell "rm -rf $T/bin $T/lib && mkdir -p $T/bin $T/lib $T/tmp $T/.cache/mesa"
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/bin/gpu-host" "$T/bin/gpu-host" >/dev/null
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/bin/reims-vgpu-compile" "$T/bin/reims-vgpu-compile" >/dev/null
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/bin/libreims_vgpu.so" >/dev/null
adb "${ADB_ARGS[@]}" push "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/lib/libreims_vgpu.so" >/dev/null
for lib in "$GPU_OUT/driver/"*.so; do
  [ -f "$lib" ] || continue
  adb "${ADB_ARGS[@]}" push "$lib" "$T/bin/$(basename "$lib")" >/dev/null
done
adb "${ADB_ARGS[@]}" shell "chmod 0755 $T/bin/gpu-host $T/bin/reims-vgpu-compile"

echo "[2/3] Launching gpu-host probe with PanVK + M2V_SMALL_FLOOR=1..."
set +e
adb "${ADB_ARGS[@]}" shell "
  cd $T && rm -f probe.log
  LD_LIBRARY_PATH=$T/bin:$T/lib \
  HOME=$T XDG_CACHE_HOME=$T/.cache \
  TMPDIR=$T/tmp \
  MESA_SHADER_CACHE_DIR=$T/.cache/mesa \
  MESA_SHADER_CACHE_MAX_SIZE=512M \
  M2V_SMALL_FLOOR=1 \
  $T/bin/gpu-host \
    --env IDROID_VULKAN_DRIVER_NAME=libvulkan_panfrost.so \
    --env PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 \
    --env MESA_VK_ENABLE_SUBMIT_THREAD=1 \
    --driver $T/bin \
    --surface-ram 512 \
    -v @idroid-m1-probe > probe.log 2>&1 < /dev/null &
  H=\$!
  OK=0
  i=0
  while [ \$i -lt 150 ]; do
    SAID=0
    grep -q 'gpu-host: listening on @idroid-m1-probe' probe.log 2>/dev/null && SAID=1
    if ! kill -0 \$H 2>/dev/null; then
      break
    fi
    if [ \$SAID -eq 1 ]; then
      OK=1
      break
    fi
    sleep 0.1
    i=\$((i+1))
  done
  kill \$H 2>/dev/null || true
  j=0
  while kill -0 \$H 2>/dev/null && [ \$j -lt 30 ]; do
    sleep 0.1
    j=\$((j+1))
  done
  kill -9 \$H 2>/dev/null || true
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
  echo "[3/3] PanVK probe did NOT reach 'gpu-host: listening on @idroid-m1-probe' (exit=$RC)."
  echo "Saved diagnostic log to $LOG_DIR/02-panvk-probe.log — send this log so we can tune Mali/PanVK or fallback."
  exit "$RC"
fi
