#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Milestone 1A: Probe target Android device (Helio G100 / Cortex-A76+A55 / Mali-G57 MC2)
# Standalone & POSIX sh compatible (works in Android mksh/rish, Termux+rish, Linux/macOS+adb).
set -eu

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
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

# Always redirect stdin from /dev/null on non-pipe rish calls so Shizuku never eats pasted terminal commands.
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
    local) cp "$src" "$dst" ;;
    rish)
      if [ "$("$RISH_BIN" -c "if [ -r '$src' ]; then cp '$src' '$dst' && echo __CP_OK__; fi" < /dev/null 2>/dev/null | tr -d "\r" | grep -c "__CP_OK__")" -ge 1 ]; then
        return 0
      fi
      ok=0
      for _try in 1 2; do
        if [ "$(base64 "$src" | "$RISH_BIN" -c "base64 -d > '$dst' && [ -s '$dst' ] && echo __PUSH_OK__" 2>/dev/null | tr -d "\r" | grep -c "__PUSH_OK__")" -ge 1 ]; then
          ok=1
          break
        fi
        sleep 0.2
      done
      if [ "$ok" -ne 1 ]; then
        echo "error: failed to transfer $src -> $dst via rish" >&2
        exit 1
      fi
      ;;
    adb) adb_cmd push "$src" "$dst" >/dev/null ;;
  esac
}

P0PROBE=""
if [ -f "$ROOT_DIR/build/milestone1/p0probe" ]; then
  P0PROBE="$ROOT_DIR/build/milestone1/p0probe"
elif [ -f "$ROOT_DIR/bin/p0probe" ]; then
  P0PROBE="$ROOT_DIR/bin/p0probe"
elif [ -f "$ROOT_DIR/spikes/p0probe.c" ]; then
  NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-}}"
  [ -n "$NDK" ] || { echo "error: prebuilt p0probe not found and ANDROID_NDK not set." >&2; exit 1; }
  HOST_TAG="$(ls "$NDK/toolchains/llvm/prebuilt" | head -n 1)"
  CC="$NDK/toolchains/llvm/prebuilt/$HOST_TAG/bin/aarch64-linux-android33-clang"
  "$CC" -O2 -static "$ROOT_DIR/spikes/p0probe.c" -o "$LOG_DIR/p0probe"
  P0PROBE="$LOG_DIR/p0probe"
else
  echo "error: p0probe binary not found under $ROOT_DIR/build/milestone1/p0probe" >&2
  exit 1
fi

echo "[1/3] Transport: $TRANSPORT | p0probe: $P0PROBE"
echo "[2/3] Staging probe binaries to /data/local/tmp/idroid-m1/..."
dsh "mkdir -p /data/local/tmp/idroid-m1"
dpush "$P0PROBE" "/data/local/tmp/idroid-m1/p0probe"

UNIT_BINS=""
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
    dpush "$CAND" "/data/local/tmp/idroid-m1/$t"
    UNIT_BINS="$UNIT_BINS $t"
  fi
done
dsh "chmod 0755 /data/local/tmp/idroid-m1/p0probe $(for t in $UNIT_BINS; do printf "/data/local/tmp/idroid-m1/%s " "$t"; done)"

echo "[3/3] Running hardware, seccomp & ISA unit probes on device..."
dsh "
  echo '=== Device Identity ==='
  printf \"model=%s android=%s sdk=%s abi=%s\n\" \"\$(getprop ro.product.model)\" \"\$(getprop ro.build.version.release)\" \"\$(getprop ro.build.version.sdk)\" \"\$(getprop ro.product.cpu.abi)\"
  printf \"hardware=%s platform=%s egl=%s vulkan=%s\n\" \"\$(getprop ro.hardware)\" \"\$(getprop ro.board.platform)\" \"\$(getprop ro.hardware.egl)\" \"\$(getprop ro.hardware.vulkan)\"
  echo '=== /dev/mali0 permissions ==='
  ls -lZ /dev/mali0 2>&1 || ls -l /dev/mali0 2>&1 || true
  echo '=== p0probe ==='
  /data/local/tmp/idroid-m1/p0probe
  echo '=== On-device ARM64 unit tests ==='
  for t in $UNIT_BINS; do
    echo \"--- \$t ---\"
    /data/local/tmp/idroid-m1/\$t
  done
" > "$LOG_DIR/01-device-probe.log" 2>&1
cat "$LOG_DIR/01-device-probe.log"

echo ""
echo "Saved log to $LOG_DIR/01-device-probe.log"
