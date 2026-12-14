#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SRC="$ROOT_DIR/guest/kioskhost/idroid-kioskhost.c"
OUT="${1:-$ROOT_DIR/build/kioskhost/idroid-kioskhost}"

mkdir -p "$(dirname "$OUT")"

if [ -z "${IOS_SDK_ROOT:-}" ] || [ ! -d "$IOS_SDK_ROOT" ]; then
    echo "build-kioskhost-linux: IOS_SDK_ROOT not set; running host syntax check only."
    if command -v cc >/dev/null 2>&1; then
        cc -fsyntax-only -Wall -Wextra -Werror "$SRC"
        echo "build-kioskhost-linux: syntax check OK."
    fi
    exit 0
fi

clang -target arm64-apple-ios17.0 \
    -isysroot "$IOS_SDK_ROOT" \
    -fuse-ld=lld \
    -O2 -Wall -Wextra -Werror \
    "$SRC" -o "$OUT"
echo "build-kioskhost-linux: built $OUT"
