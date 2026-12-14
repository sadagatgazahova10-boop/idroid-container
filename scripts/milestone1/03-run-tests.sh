#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1C: Direct-Exec guest verification via ikernel (0 daemons, no launchd/SpringBoard).
# Standalone & POSIX sh compatible (works in Android mksh/rish, Termux+rish, Linux/macOS+adb).
set -eu

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
LOG_DIR="$ROOT_DIR/build/milestone1"
mkdir -p "$LOG_DIR"

if [ -f "$ROOT_DIR/build/android/ikernel" ]; then
  IKERNEL="$ROOT_DIR/build/android/ikernel"
elif [ -f "$ROOT_DIR/bin/ikernel" ]; then
  IKERNEL="$ROOT_DIR/bin/ikernel"
else
  IKERNEL="$ROOT_DIR/build/android/ikernel"
fi

if [ -d "$ROOT_DIR/build/guest" ]; then
  GUEST_DIR="$ROOT_DIR/build/guest"
elif [ -d "$ROOT_DIR/bin/guest" ]; then
  GUEST_DIR="$ROOT_DIR/bin/guest"
else
  GUEST_DIR="$ROOT_DIR/build/guest"
fi

if [ -f "$ROOT_DIR/build/gpu/host/bin/gpu-host" ]; then
  GPU_OUT="$ROOT_DIR/build/gpu"
elif [ -f "$ROOT_DIR/gpu/host/bin/gpu-host" ]; then
  GPU_OUT="$ROOT_DIR/gpu"
else
  GPU_OUT="$ROOT_DIR/build/gpu"
fi

adb_cmd() {
  if [ -n "${ANDROID_SERIAL:-}" ]; then
    adb -s "$ANDROID_SERIAL" "$@"
  else
    adb "$@"
  fi
}

find_rish() {
  if [ -n "${RISH:-}" ] && [ -x "$RISH" ]; then echo "$RISH"; return 0; fi
  if command -v rish >/dev/null 2>&1; then command -v rish; return 0; fi
  for cand in "$ROOT_DIR/rish" "./rish" "${HOME:-}/rish" "/data/local/tmp/rish"; do
    if [ -x "$cand" ]; then echo "$cand"; return 0; fi
  done
  return 1
}

TRANSPORT="${IDROID_TRANSPORT:-auto}"
RISH_BIN=""
if [ "$TRANSPORT" = "auto" ]; then
  if [ -x /system/bin/getprop ] || [ -f /system/build.prop ]; then
    UID_NOW="$(id -u 2>/dev/null || echo 99999)"
    if [ "$UID_NOW" = "2000" ] || [ "$UID_NOW" = "0" ]; then
      TRANSPORT="local"
    elif RISH_BIN="$(find_rish)"; then
      TRANSPORT="rish"
    elif command -v adb >/dev/null 2>&1 && adb_cmd get-state >/dev/null 2>&1; then
      TRANSPORT="adb"
    else
      echo "error: running on Android (uid=$UID_NOW) without rish or active adb." >&2
      exit 1
    fi
  else
    TRANSPORT="adb"
  fi
fi

case "$TRANSPORT" in
  local) ;;
  rish)
    RISH_BIN="${RISH_BIN:-$(find_rish || true)}"
    if [ -z "$RISH_BIN" ]; then
      echo "error: IDROID_TRANSPORT=rish set, but rish binary not found." >&2
      exit 1
    fi
    ;;
  adb)
    command -v adb >/dev/null 2>&1 || { echo "error: adb not found in PATH." >&2; exit 1; }
    adb_cmd get-state >/dev/null 2>&1 || { echo "error: no authorized Android device found via adb." >&2; exit 1; }
    ;;
  *)
    echo "error: unknown IDROID_TRANSPORT=$TRANSPORT (use auto, local, rish, or adb)" >&2
    exit 1
    ;;
esac

dsh() {
  case "$TRANSPORT" in
    local) sh -c "$1" < /dev/null ;;
    rish)  "$RISH_BIN" -c "$1" < /dev/null ;;
    adb)   adb_cmd shell "$1" < /dev/null ;;
  esac
}

dpush() {
  src="$1"
  dst="$2"
  case "$TRANSPORT" in
    local)
      cp "$src" "$dst"
      ;;
    rish)
      if [ "$("$RISH_BIN" -c "if [ -r '$src' ]; then cp '$src' '$dst' && echo __CP_OK__; fi" < /dev/null 2>/dev/null | tr -d "\r" | grep -c "__CP_OK__")" -ge 1 ]; then
        return 0
      fi
      ok=0
      for _try in 1 2; do
        if [ "$(base64 "$src" | "$RISH_BIN" -c "base64 -d > '$dst' && [ -s '$dst' ] && echo __PUSH_OK__" 2>/dev/null | tr -d "\r" | grep -c "__PUSH_OK__")" -ge 1 ]; then
          ok=1; break
        fi
        sleep 0.2
      done
      [ "$ok" -eq 1 ] || { echo "error: failed to transfer $src -> $dst via rish" >&2; exit 1; }
      ;;
    adb)
      adb_cmd push "$src" "$dst" >/dev/null
      ;;
  esac
}

ROOT="${IDROID_ROOT:-/data/local/tmp/idroid/root}"
T="/data/local/tmp/idroid-m1"
SKIP_GPU="${SKIP_GPU:-0}"

[ -f "$IKERNEL" ] || { echo "error: ikernel missing at $IKERNEL" >&2; exit 1; }

if [ "$(dsh "[ -d '$ROOT/usr/lib' ] && echo __ROOT_OK__" 2>/dev/null | tr -d "\r" | grep -c "__ROOT_OK__")" -lt 1 ]; then
  echo "error: prepared iOS root not found at $ROOT on device." >&2
  echo "Prepare it first with fwprep (build/android/fwprep or build/host/fwprep) and set IDROID_ROOT if elsewhere." >&2
  exit 1
fi

echo "[1/4] Transport: $TRANSPORT | Staging patched ikernel and available guest tests..."
dsh "mkdir -p $T/scratch $ROOT/usr/local/bin"
dpush "$IKERNEL" "$T/ikernel"
dsh "chmod 0755 $T/ikernel"

FOUND_GUEST=0
for bin in hello isa foundation metaldev metaltri; do
  if [ -f "$GUEST_DIR/$bin" ]; then
    dpush "$GUEST_DIR/$bin" "$ROOT/usr/local/bin/$bin"
    dsh "chmod 0755 $ROOT/usr/local/bin/$bin"
    FOUND_GUEST=1
  fi
done
if [ "$FOUND_GUEST" -eq 0 ]; then
  echo "error: no guest test binaries found in $GUEST_DIR" >&2
  exit 1
fi

run_direct() {
  name="$1"
  echo "=== Direct-Exec: $name (0 daemons) ==="
  set +e
  dsh "rm -rf $T/scratch/* && $T/ikernel --root $ROOT --scratch $T/scratch --panel-port 0 /usr/local/bin/$name; echo __GUEST_RC__=\$?" > "$LOG_DIR/03-$name.log" 2>&1
  set -e
  cat "$LOG_DIR/03-$name.log"
  if ! tr -d "\r" < "$LOG_DIR/03-$name.log" | grep -q "^__GUEST_RC__=0$"; then
    return 1
  fi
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
for rel in \
  host/bin/gpu-host \
  host/bin/reims-vgpu-compile \
  host/lib/libreims_vgpu.so \
  driver/libidroid_vulkan.so \
  driver/libvulkan_panfrost.so; do
  f="$GPU_OUT/$rel"
  [ -f "$f" ] || { echo "error: missing GPU binary $f" >&2; exit 1; }
done

dsh "rm -rf $T/gpu/bin $T/gpu/lib && mkdir -p $T/gpu/bin $T/gpu/lib $T/gpu/tmp $T/gpu/.cache/mesa"
dpush "$GPU_OUT/host/bin/gpu-host" "$T/gpu/bin/gpu-host"
dpush "$GPU_OUT/host/bin/reims-vgpu-compile" "$T/gpu/bin/reims-vgpu-compile"
dpush "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/gpu/bin/libreims_vgpu.so"
dsh "cp $T/gpu/bin/libreims_vgpu.so $T/gpu/lib/libreims_vgpu.so"
for lib in "$GPU_OUT/driver/"*.so; do
  [ -f "$lib" ] || continue
  dpush "$lib" "$T/gpu/bin/$(basename "$lib")"
done
dsh "chmod 0755 $T/gpu/bin/gpu-host $T/gpu/bin/reims-vgpu-compile"

if [ -d "$GPU_OUT/bundle/reims-graphics.bundle" ]; then
  B="$ROOT/System/Library/Extensions/reims-graphics.bundle"
  dsh "mkdir -p $B/_CodeSignature"
  case "$TRANSPORT" in
    local)
      cp -R "$GPU_OUT/bundle/reims-graphics.bundle/." "$B/"
      ;;
    rish)
      (cd "$GPU_OUT/bundle/reims-graphics.bundle" && COPYFILE_DISABLE=1 tar cf - . | base64) \
        | "$RISH_BIN" -c "base64 -d | tar xf - -C '$B'"
      ;;
    adb)
      (cd "$GPU_OUT/bundle/reims-graphics.bundle" && COPYFILE_DISABLE=1 tar cf - .) \
        | adb_cmd exec-in tar xf - -C "$B"
      ;;
  esac
fi

set +e
dsh "
  cd $T/gpu && rm -f m1-host.log
  LD_LIBRARY_PATH=$T/gpu/bin:$T/gpu/lib \
  HOME=$T/gpu XDG_CACHE_HOME=$T/gpu/.cache \
  TMPDIR=$T/gpu/tmp \
  MESA_SHADER_CACHE_DIR=$T/gpu/.cache/mesa \
  MESA_SHADER_CACHE_MAX_SIZE=512M \
  M2V_SMALL_FLOOR=1 \
  $T/gpu/bin/gpu-host \
    --env IDROID_VULKAN_DRIVER_NAME=libvulkan_panfrost.so \
    --env PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1 \
    --env MESA_VK_ENABLE_SUBMIT_THREAD=1 \
    --driver $T/gpu/bin \
    --surface-ram 512 \
    -v @idroid-m1-gpu > m1-host.log 2>&1 < /dev/null &
  H=\$!
  READY=0
  i=0
  while [ \$i -lt 150 ]; do
    SAID=0
    grep -q 'gpu-host: listening on @idroid-m1-gpu' m1-host.log 2>/dev/null && SAID=1
    if ! kill -0 \$H 2>/dev/null; then break; fi
    if [ \$SAID -eq 1 ]; then READY=1; break; fi
    sleep 0.1
    i=\$((i+1))
  done
  if [ \$READY -ne 1 ]; then
    echo 'gpu-host failed to start:'
    cat m1-host.log 2>/dev/null || true
    kill \$H 2>/dev/null || true
    echo __METAL_RC__=1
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
  echo __METAL_RC__=\$RC
" > "$LOG_DIR/03-metal.log" 2>&1
set -e
cat "$LOG_DIR/03-metal.log"

dsh "cat $T/gpu/m1-host.log" > "$LOG_DIR/03-gpu-host.log" 2>/dev/null || true
if ! tr -d "\r" < "$LOG_DIR/03-metal.log" | grep -q "^__METAL_RC__=0$"; then
  exit 1
fi
echo ""
echo "Milestone 1 PASSED! Logs saved under $LOG_DIR/"
