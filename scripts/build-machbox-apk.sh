#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Stages all native ARM64 binaries (including gpu-host + PanVK unconditionally on Linux),
# compiles Machbox JNI + p0probe + display-relay, runs Gradle JVM unit tests,
# and assembles build/apk/Machbox-debug.apk.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
NDK="${ANDROID_NDK:-$SDK/ndk/29.0.14206865}"
NDK_HOST="$(ls "$NDK/toolchains/llvm/prebuilt" | head -n 1)"
NDK_BIN="$NDK/toolchains/llvm/prebuilt/$NDK_HOST/bin"
CC29="$NDK_BIN/aarch64-linux-android29-clang"
CC33="$NDK_BIN/aarch64-linux-android33-clang"
STRIP="$NDK_BIN/llvm-strip"

JNI_OUT="machbox/app/src/main/jniLibs/arm64-v8a"
ASSETS_OUT="machbox/app/src/main/assets"
rm -rf "$JNI_OUT" "$ASSETS_OUT"
mkdir -p "$JNI_OUT" "$ASSETS_OUT" build/apk

echo "[1/5] Compiling Machbox native panel JNI, display-relay, and p0probe..."
"$CC29" -O2 -Wall -Wextra -shared -fPIC \
    -o "$JNI_OUT/libidroidpanel.so" \
    machbox/app/jni/display.c \
    -landroid -lnativewindow -llog -ldl

"$CC29" -O2 -Wall -Wextra -fPIE -pie \
    -o "$JNI_OUT/libidroidrelay.so" \
    tools/display-relay.c

"$CC33" -O2 -Wall -Wextra -fPIE -pie \
    -o "$JNI_OUT/libp0probe.so" \
    spikes/p0probe.c

echo "[2/5] Staging ikernel, fwprep, gpu-host, and PanVK driver stack..."
test -f build/android/ikernel
cp build/android/ikernel "$JNI_OUT/libikernel.so"

test -f build/android/fwprep
cp build/android/fwprep "$JNI_OUT/libfwprep.so"

# Package GPU host and PanVK unconditionally on Linux so Machbox can run the
# in-APK PanVK probe and Mali-G57 hardware rendering without requiring macOS/Xcode.
if [ -f build/gpu/host/bin/gpu-host ]; then
    "$STRIP" -o "$JNI_OUT/libgpuhost.so" build/gpu/host/bin/gpu-host
    "$STRIP" -o "$JNI_OUT/libreims_vgpu.so" build/gpu/host/lib/libreims_vgpu.so
    "$STRIP" -o "$JNI_OUT/libreims_vgpu_compile.so" build/gpu/host/bin/reims-vgpu-compile
fi

if [ -d build/gpu/driver ]; then
    for so in build/gpu/driver/*.so; do
        [ -f "$so" ] && cp "$so" "$JNI_OUT/"
    done
fi

if [ -f LICENSE ]; then
    cp LICENSE "$ASSETS_OUT/LICENSE"
fi
if [ -f build/gpu/driver/LICENSES.txt ]; then
    cp build/gpu/driver/LICENSES.txt "$ASSETS_OUT/NOTICES.txt"
fi

echo "[3/5] Native libraries staged into $JNI_OUT:"
ls -lh "$JNI_OUT"

echo "[4/5] Running Machbox JVM unit tests and assembling Debug APK via Gradle..."
GRADLE_CMD="${GRADLE_CMD:-gradle}"
(
    cd machbox
    "$GRADLE_CMD" --no-daemon --stacktrace :app:testDebugUnitTest :app:assembleDebug
)

APK_SRC="machbox/app/build/outputs/apk/debug/app-debug.apk"
APK_DST="build/apk/Machbox-debug.apk"
test -f "$APK_SRC"
cp "$APK_SRC" "$APK_DST"
(cd build/apk && sha256sum Machbox-debug.apk > Machbox-debug.apk.sha256)

echo "[5/5] Verifying packaged arm64-v8a libraries inside $APK_DST:"
unzip -l "$APK_DST" | grep 'lib/arm64-v8a/'
for req in libikernel.so libfwprep.so libp0probe.so libidroidpanel.so libidroidrelay.so \
           libgpuhost.so libreims_vgpu.so libreims_vgpu_compile.so \
           libidroid_vulkan.so libvulkan_panfrost.so; do
    if ! unzip -l "$APK_DST" | grep -q "lib/arm64-v8a/$req"; then
        echo "ERROR: required library $req missing from $APK_DST" >&2
        exit 1
    fi
done

echo "SUCCESS: Built $APK_DST ($(du -h "$APK_DST" | cut -f1))"
