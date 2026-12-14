#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Clean-room Linux cross-compilation of minimal C guest tests (hello.c, isa.c)
# into arm64 Mach-O binaries using clang + ld64.lld without Xcode or Apple SDK files.
# Uses only minimal clean-room POSIX/Darwin ABI declarations and a tiny TBD v4 stub
# referencing /usr/lib/libSystem.B.dylib (resolved on-device from the user's iOS cache).
set -euo pipefail

REPO="$(cd "$(dirname "$0")/../.." && pwd)"
SDK="$REPO/build/guest-linux-sdk"
OUT="$REPO/build/guest"

command -v clang >/dev/null 2>&1 || { echo "error: clang not found" >&2; exit 1; }
command -v ld64.lld >/dev/null 2>&1 || { echo "error: ld64.lld not found (install lld)" >&2; exit 1; }

rm -rf "$SDK"
mkdir -p "$SDK/usr/include/sys" "$SDK/usr/lib" "$OUT"

cat > "$SDK/usr/include/stddef.h" <<'EOF'
#pragma once
typedef unsigned long size_t;
typedef long ssize_t;
typedef long ptrdiff_t;
#define NULL ((void *)0)
EOF

cat > "$SDK/usr/include/stdint.h" <<'EOF'
#pragma once
typedef signed char int8_t;
typedef short int16_t;
typedef int int32_t;
typedef long long int64_t;
typedef unsigned char uint8_t;
typedef unsigned short uint16_t;
typedef unsigned int uint32_t;
typedef unsigned long long uint64_t;
typedef long intptr_t;
typedef unsigned long uintptr_t;
#define UINT64_MAX 0xffffffffffffffffULL
#define UINT32_MAX 0xffffffffU
EOF

cat > "$SDK/usr/include/stdio.h" <<'EOF'
#pragma once
#include <stddef.h>
int printf(const char *fmt, ...);
int puts(const char *s);
EOF

cat > "$SDK/usr/include/unistd.h" <<'EOF'
#pragma once
#include <stddef.h>
typedef int pid_t;
pid_t getpid(void);
EOF

cat > "$SDK/usr/include/assert.h" <<'EOF'
#pragma once
void __assert_rtn(const char *func, const char *file, int line, const char *expr)
    __attribute__((noreturn));
#ifdef NDEBUG
#define assert(e) ((void)0)
#else
#define assert(e) ((e) ? (void)0 : __assert_rtn(__func__, __FILE__, __LINE__, #e))
#endif
EOF

cat > "$SDK/usr/include/sys/sysctl.h" <<'EOF'
#pragma once
#include <stddef.h>
int sysctlbyname(const char *name, void *oldp, size_t *oldlenp, void *newp, size_t newlen);
EOF

cat > "$SDK/usr/lib/libSystem.B.tbd" <<'EOF'
--- !tapi-tbd
tbd-version:     4
targets:         [ arm64-ios, arm64e-ios ]
install-name:    '/usr/lib/libSystem.B.dylib'
current-version: 1351
exports:
  - targets:     [ arm64-ios, arm64e-ios ]
    symbols:
      - _printf
      - _puts
      - _getpid
      - _sysctlbyname
      - _memset
      - _memcpy
      - _bzero
      - _exit
      - ___assert_rtn
      - ___stack_chk_fail
      - ___stack_chk_guard
      - dyld_stub_binder
...
EOF
ln -sf libSystem.B.tbd "$SDK/usr/lib/libSystem.tbd"

build_one() {
  local name="$1"
  local src="$REPO/tests/guest/$name.c"
  local obj="$SDK/$name.o"
  local bin="$OUT/$name"
  echo "Cross-compiling $name (arm64-apple-ios17.0 Mach-O)..."
  clang --target=arm64-apple-ios17.0 -march=armv8.3-a+pauth+rcpc+sha3 -O1 \
    -fno-stack-protector -nostdinc -isystem "$SDK/usr/include" \
    -c "$src" -o "$obj"
  ld64.lld -arch arm64 -platform_version ios 17.0 17.0 \
    -syslibroot "$SDK" -L"$SDK/usr/lib" -lSystem \
    -o "$bin" "$obj"
  chmod 0755 "$bin"
  file "$bin" || true
}

build_one hello
build_one isa
echo "Built Linux-cross Mach-O guest tests in $OUT:"
ls -la "$OUT/hello" "$OUT/isa"
