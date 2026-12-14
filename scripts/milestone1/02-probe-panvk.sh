#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1B: Probe Mesa PanVK (libvulkan_panfrost.so) on Mali-G57 MC2 via gpu-host
# with M2V_SMALL_FLOOR=1 (512 workgroups, optional shaderOutputLayer), completely rootless.
# Standalone & POSIX sh compatible (works in Android mksh/rish, Termux+rish, Linux/macOS+adb).
set -eu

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
    [ -n "$RISH_BIN" ] || { echo "error: rish not found (set RISH=/path/to/rish)." >&2; exit 1; }
    ;;
  adb)
    command -v adb >/dev/null 2>&1 || { echo "error: adb not found in PATH." >&2; exit 1; }
    adb_cmd get-state >/dev/null 2>&1 || { echo "error: no authorized Android device found via adb." >&2; exit 1; }
    ;;
  *)
    echo "error: unknown IDROID_TRANSPORT=$TRANSPORT" >&2; exit 1 ;;
esac

dsh() {
  case "$TRANSPORT" in
    local) sh -c "$1" < /dev/null ;;
    rish)  "$RISH_BIN" -c "$1" < /dev/null ;;
    adb)   adb_cmd shell "$1" < /dev/null ;;
  esac
}

for rel in \
  host/bin/gpu-host \
  host/bin/reims-vgpu-compile \
  host/lib/libreims_vgpu.so \
  driver/libidroid_vulkan.so \
  driver/libvulkan_panfrost.so; do
  f="$GPU_OUT/$rel"
  if [ ! -f "$f" ]; then
    echo "error: missing $f" >&2
    exit 1
  fi
done

T="/data/local/tmp/idroid-m1/gpu"
echo "[1/3] Transport: $TRANSPORT | Staging gpu-host + PanVK stack from $GPU_OUT to $T/bin..."
# gpu-host use_driver() resolves libidroid_vulkan.so and libadrenotools hooks
# in the SAME directory as gpu-host (/proc/self/exe), matching Android nativeLibraryDir.
dsh "rm -rf $T/bin $T/lib && mkdir -p $T/bin $T/lib $T/tmp $T/.cache/mesa"

if [ "$TRANSPORT" = "rish" ]; then
  # Single compressed tar+base64 transfer into $T/bin (fast & immune to rish PTY/multi-call quirks)
  STAGE_TMP="$(mktemp -d 2>/dev/null || echo "$LOG_DIR/.stage-gpu-$$")"
  mkdir -p "$STAGE_TMP"
  trap 'rm -rf "$STAGE_TMP"' EXIT
  cp "$GPU_OUT/host/bin/gpu-host" "$STAGE_TMP/"
  cp "$GPU_OUT/host/bin/reims-vgpu-compile" "$STAGE_TMP/"
  cp "$GPU_OUT/host/lib/libreims_vgpu.so" "$STAGE_TMP/"
  for lib in "$GPU_OUT/driver/"*.so; do
    [ -f "$lib" ] && cp "$lib" "$STAGE_TMP/"
  done
  echo "  streaming GPU bundle via gzip+base64 (single rish call)..."
  if [ "$(tar -C "$STAGE_TMP" -cf - . | gzip -1 | base64 | "$RISH_BIN" -c "base64 -d | gzip -d | tar xf - -C '$T/bin' && cp '$T/bin/libreims_vgpu.so' '$T/lib/libreims_vgpu.so' && chmod 0755 '$T/bin/gpu-host' '$T/bin/reims-vgpu-compile' && [ -x '$T/bin/gpu-host' ] && [ -s '$T/bin/libvulkan_panfrost.so' ] && echo __STAGE_OK__" 2>/dev/null | tr -d "\r" | grep -c "__STAGE_OK__")" -lt 1 ]; then
    echo "error: failed to stage GPU stack into $T/bin via rish" >&2
    exit 1
  fi
elif [ "$TRANSPORT" = "local" ]; then
  cp "$GPU_OUT/host/bin/gpu-host" "$T/bin/gpu-host"
  cp "$GPU_OUT/host/bin/reims-vgpu-compile" "$T/bin/reims-vgpu-compile"
  cp "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/bin/libreims_vgpu.so"
  cp "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/lib/libreims_vgpu.so"
  for lib in "$GPU_OUT/driver/"*.so; do
    [ -f "$lib" ] && cp "$lib" "$T/bin/$(basename "$lib")"
  done
  chmod 0755 "$T/bin/gpu-host" "$T/bin/reims-vgpu-compile"
else
  adb_cmd push "$GPU_OUT/host/bin/gpu-host" "$T/bin/gpu-host" >/dev/null
  adb_cmd push "$GPU_OUT/host/bin/reims-vgpu-compile" "$T/bin/reims-vgpu-compile" >/dev/null
  adb_cmd push "$GPU_OUT/host/lib/libreims_vgpu.so" "$T/bin/libreims_vgpu.so" >/dev/null
  adb_cmd shell "cp $T/bin/libreims_vgpu.so $T/lib/libreims_vgpu.so" < /dev/null
  for lib in "$GPU_OUT/driver/"*.so; do
    [ -f "$lib" ] && adb_cmd push "$lib" "$T/bin/$(basename "$lib")" >/dev/null
  done
  adb_cmd shell "chmod 0755 $T/bin/gpu-host $T/bin/reims-vgpu-compile" < /dev/null
fi

echo "[2/3] Launching gpu-host probe with PanVK + M2V_SMALL_FLOOR=1..."
set +e
dsh "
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
  cat probe.log 2>/dev/null || true
  echo \"__PANVK_PROBE_OK__=\$OK\"
" > "$LOG_DIR/02-panvk-probe.log" 2>&1
set -e
cat "$LOG_DIR/02-panvk-probe.log"

echo ""
if tr -d "\r" < "$LOG_DIR/02-panvk-probe.log" | grep -q "^__PANVK_PROBE_OK__=1$"; then
  echo "[3/3] PanVK probe PASSED! Saved log to $LOG_DIR/02-panvk-probe.log"
else
  echo "[3/3] PanVK probe FAILED (did not reach 'gpu-host: listening on @idroid-m1-probe')."
  echo "Saved diagnostic log to $LOG_DIR/02-panvk-probe.log — send this log so we can tune Mali/PanVK or fallback."
  exit 1
fi
