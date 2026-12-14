#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1C: Direct-Exec guest verification via ikernel (0 daemons, no launchd/SpringBoard).
# Standalone: requires ONLY adb when run from milestone1-bundle.zip.
#
# Prerequisites on device:
#   - Minimal or full prepared iOS root at $IDROID_ROOT (default /data/local/tmp/idroid/root)
#     prepared with: fwprep cache -ldar -nopauth -nolse2 -nolrcpc2 <cache_dir>
#   - Set SKIP_GPU=1 to run CPU/ISA tests only.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
if [ -d "$ROOT_DIR/bin" ] && [ ! -d "$ROOT_DIR/.git" ]; then
  BIN_DIR="$ROOT_DIR/bin"
  GUEST_DIR="$ROOT_DIR/bin/guest"
  GPU_OUT="$ROOT_DIR/gpu"
  LOG_DIR="$ROOT_DIR/milestone1-logs"
else
  BIN_DIR="$ROOT_DIR/build/android"
  GUEST_DIR="$ROOT_DIR/build/guest"
  GPU_OUT="$ROOT_DIR/build/gpu"
  LOG_DIR="$ROOT_DIR/build/milestone1"
fi
mkdir -p "$LOG_DIR"

command -v adb >/dev/null 2>&1 || {
  echo "error: adb not found in PATH." >&2
  exit 1
}

ADB_ARGS=()
[ -n "${ANDROID_SERIAL:-}" ] && ADB_ARGS+=(-s "$ANDROID_SERIAL")

if ! adb "${ADB_ARGS[@]}" get-state >/dev/null 2>&1; then
  echo "error: no authorized Android device found via adb." >&2
  exit 1
fi

ROOT="${IDROID_ROOT:-/data/local/tmp/idroid/root}"
T="/data/local/tmp/idroid-m1"
SKIP_GPU="${SKIP_GPU:-0}"

IKERNEL="$BIN_DIR/ikernel"
[ -f "$IKERNEL" ] || { echo "error: ikernel missing at $IKERNEL" >&2; exit 1; }

if ! adb "${ADB_ARGS[@]}" shell "[ -d '$ROOT/usr/lib' ]" >/dev/null 2>&1; then
  echo "error: prepared iOS root not found at $ROOT on device." >&2
  echo "Prepare it first with fwprep (bin/fwprep-android or bin/fwprep-linux) and set IDROID_ROOT if elsewhere." >&2
  exit 1
fi

echo "[1/4] Pushing patched ikernel and available guest tests..."
adb "${ADB_ARGS[@]}" shell "mkdir -p $T/scratch $ROOT/usr/local/bin"
adb "${ADB_ARGS[@]}" push "$IKERNEL" "$T/ikernel" >/dev/null
adb "${ADB_ARGS[@]}" shell "chmod 0755 $T/ikernel"

FOUND_GUEST=0
for bin in hello isa foundation metaldev metaltri; do
  if [ -f "$GUEST_DIR/$bin" ]; then
    adb "${ADB_ARGS[@]}" push "$GUEST_DIR/$bin" "$ROOT/usr/local/bin/$bin" >/dev/null
    adb "${ADB_ARGS[@]}" shell "chmod 0755 $ROOT/usr/local/bin/$bin"
    FOUND_GUEST=1
  fi
done
if [ "$FOUND_GUEST" -eq 0 ]; then
  echo "error: no guest test binaries found in $GUEST_DIR" >&2
  exit 1
fi

run_direct() {
  local name="$1"
  echo "=== Direct-Exec: $name (0 daemons) ==="
  adb "${ADB_ARGS[@]}" shell "rm -rf $T/scratch/* && $T/ikernel --root $ROOT --scratch $T/scratch --panel-port 0 /usr/local/bin/$name" \
    | tee "$LOG_DIR/03-$name.log"
}

echo "[2/4] Running CPU / ARMv8.2-A ISA guest tests..."
for bin in hello isa; do
  if [ -f "$GUEST_DIR/$bin" ]; then
    run_direct "$bin"
  fi
done

echo "[3/4] Running Objective-C / Foundation test (if present)..."
if [ -f "$GUEST_DIR/foundation" ]; then
  run_direct foundation
else
  echo "  (skipped: foundation not in $GUEST_DIR — requires iOS SDK / macOS to compile ObjC)"
fi

if [ "$SKIP_GPU" = "1" ]; then
  echo "[4/4] SKIP_GPU=1 set — skipping metaldev / metaltri."
  exit 0
fi

if [ ! -f "$GUEST_DIR/metaldev" ] && [ ! -f "$GUEST_DIR/metaltri" ]; then
  echo "[4/4] Skipping Metal guest tests (metaldev/metaltri not in $GUEST_DIR — requires iOS SDK / macOS)."
  echo "CPU/ISA Direct-Exec tests PASSED! Logs saved under $LOG_DIR/"
  exit 0
fi

echo "[4/4] Running Metal-over-PanVK tests (metaldev, metaltri)..."
if [ -d "$GPU_OUT/bundle/reims-graphics.bundle" ]; then
  B="$ROOT/System/Library/Extensions/reims-graphics.bundle"
  adb "${ADB_ARGS[@]}" shell "mkdir -p $B/_CodeSignature"
  (cd "$GPU_OUT/bundle/reims-graphics.bundle" && COPYFILE_DISABLE=1 tar cf - .) \
    | adb "${ADB_ARGS[@]}" exec-in tar xf - -C "$B"
fi

adb "${ADB_ARGS[@]}" shell "
  cd $T/gpu && rm -f m1-host.log
  LD_LIBRARY_PATH=$T/gpu/lib \
  HOME=$T/gpu TMPDIR=$T/gpu/tmp \
  MESA_SHADER_CACHE_DIR=$T/gpu/cache \
  MESA_SHADER_CACHE_MAX_SIZE=512M \
  MESA_VK_ENABLE_SUBMIT_THREAD=1 \
  IDROID_VULKAN_DRIVER_DIR=$T/gpu/driver/ \
  IDROID_VULKAN_HOOK_DIR=$T/gpu/driver/ \
  IDROID_VULKAN_DRIVER_NAME=libvulkan_panfrost.so \
  PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 \
  M2V_SMALL_FLOOR=1 \
  $T/gpu/bin/gpu-host --driver $T/gpu/driver --surface-ram 512 -v @idroid-m1-gpu > m1-host.log 2>&1 < /dev/null &
  H=\$!
  i=0
  while [ \$i -lt 100 ]; do
    grep -q 'listening on' m1-host.log 2>/dev/null && break
    kill -0 \$H 2>/dev/null || break
    sleep 0.1
    i=\$((i+1))
  done
  if ! grep -q 'listening on' m1-host.log 2>/dev/null; then
    echo 'gpu-host failed to start:'
    cat m1-host.log
    kill \$H 2>/dev/null || true
    exit 1
  fi
  RC=0
  for bin in metaldev metaltri; do
    if [ -x $ROOT/usr/local/bin/\$bin ]; then
      echo \"--- \$bin ---\"
      rm -rf $T/scratch/*
      $T/ikernel --root $ROOT --scratch $T/scratch --panel-port 0 --gpu @idroid-m1-gpu /usr/local/bin/\$bin || RC=\$?
    fi
  done
  kill \$H 2>/dev/null || true
  wait \$H 2>/dev/null || true
  exit \$RC
" | tee "$LOG_DIR/03-metal.log"

adb "${ADB_ARGS[@]}" shell "cat $T/gpu/m1-host.log" > "$LOG_DIR/03-gpu-host.log" 2>/dev/null || true
echo ""
echo "Milestone 1 PASSED! Logs saved under $LOG_DIR/"
