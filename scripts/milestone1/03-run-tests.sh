#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1C: Direct-Exec guest verification via ikernel (0 daemons, no launchd/SpringBoard).
# Runs: isa, foundation, metaldev, metaltri on the connected Android device.
#
# Prerequisites on device:
#   - Minimal or full prepared iOS root at $ROOT (default /data/local/tmp/idroid/root)
#     prepared with: fwprep cache -ldar -nopauth -nolse2 -nolrcpc2 <cache_dir>
#   - Built host artifacts: build/android/ikernel, build/guest/{isa,foundation,metaldev,metaltri}
#   - Optional GPU test (set SKIP_GPU=1 to run CPU/ISA tests only):
#     build/gpu/{host,driver,bundle} (run 02-probe-panvk.sh first)
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$REPO/build/milestone1"
GPU_OUT="$REPO/build/gpu"
mkdir -p "$OUT"

ROOT="${IDROID_ROOT:-/data/local/tmp/idroid/root}"
T="/data/local/tmp/idroid-m1"
SKIP_GPU="${SKIP_GPU:-0}"

[ -f "$REPO/build/android/ikernel" ] || { echo "error: build/android/ikernel missing (run scripts/build.sh)" >&2; exit 1; }
for bin in isa foundation; do
  [ -f "$REPO/build/guest/$bin" ] || { echo "error: build/guest/$bin missing (run scripts/build-guest.sh on macOS)" >&2; exit 1; }
done

ADB_ARGS=()
[ -n "${ANDROID_SERIAL:-}" ] && ADB_ARGS+=(-s "$ANDROID_SERIAL")

echo "[1/4] Pushing patched ikernel and guest tests..."
adb "${ADB_ARGS[@]}" shell "mkdir -p $T/scratch $ROOT/usr/local/bin"
adb "${ADB_ARGS[@]}" push -q "$REPO/build/android/ikernel" "$T/ikernel"
adb "${ADB_ARGS[@]}" shell "chmod 0755 $T/ikernel"
for bin in isa hello foundation metaldev metaltri; do
  if [ -f "$REPO/build/guest/$bin" ]; then
    adb "${ADB_ARGS[@]}" push -q "$REPO/build/guest/$bin" "$ROOT/usr/local/bin/$bin"
    adb "${ADB_ARGS[@]}" shell "chmod 0755 $ROOT/usr/local/bin/$bin"
  fi
done

run_direct() {
  local name="$1"
  echo "=== Direct-Exec: $name (0 daemons) ==="
  adb "${ADB_ARGS[@]}" shell "rm -rf $T/scratch/* && $T/ikernel --root $ROOT --scratch $T/scratch --panel-port 0 /usr/local/bin/$name" \
    | tee "$OUT/03-$name.log"
}

echo "[2/4] Running CPU / ARMv8.2-A ISA test (isa)..."
run_direct isa

echo "[3/4] Running Objective-C / Foundation / dyld_shared_cache test (foundation)..."
run_direct foundation

if [ "$SKIP_GPU" = "1" ]; then
  echo "[4/4] SKIP_GPU=1 set — skipping metaldev / metaltri."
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
  echo '--- metaldev ---'
  rm -rf $T/scratch/*
  $T/ikernel --root $ROOT --scratch $T/scratch --panel-port 0 --gpu @idroid-m1-gpu /usr/local/bin/metaldev
  echo '--- metaltri ---'
  rm -rf $T/scratch/*
  $T/ikernel --root $ROOT --scratch $T/scratch --panel-port 0 --gpu @idroid-m1-gpu /usr/local/bin/metaltri
  RC=\$?
  kill \$H 2>/dev/null || true
  wait \$H 2>/dev/null || true
  exit \$RC
" | tee "$OUT/03-metal.log"

adb "${ADB_ARGS[@]}" shell "cat $T/gpu/m1-host.log" > "$OUT/03-gpu-host.log" 2>/dev/null || true
echo ""
echo "Milestone 1 PASSED! Logs saved under $OUT/"
