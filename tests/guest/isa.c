// SPDX-License-Identifier: GPL-3.0-or-later

#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <sys/sysctl.h>

static void check_conversion(uint64_t bits, uint32_t expected, unsigned exact, uint64_t flags) {
  uint64_t value = UINT64_MAX, status;
  unsigned z;
  asm volatile("msr fpsr, xzr\n\t"
               "fmov d0, %3\n\t"
               "fjcvtzs %w0, d0\n\t"
               "cset %w1, eq\n\t"
               "mrs %2, fpsr"
               : "+&r"(value), "=&r"(z), "=r"(status) : "r"(bits) : "v0", "cc");
  assert(value == expected && z == exact && (status & 0x9f) == flags);
}

// FEAT_SHA3. The two lanes differ, and the last XAR overwrites its own input.
// The same program exercises the hardware and ikernel's SIGILL path on older CPUs.
__attribute__((target("sha3"))) static void check_sha3(void) {
  typedef uint64_t pair __attribute__((vector_size(16)));
  const pair a = {0x0123456789abcdefull, 0xdeadbeef0f0f0f0full};
  const pair b = {0x8665522110040833ull, 0x6789abcde1234567ull};
  const pair c = {0x00ff00ff11223344ull, 0x8f82cc667e513291ull};
  pair eor3, bcax, rax1, xar0, xar29, xar63 = a;
  asm volatile("eor3 %0.16b, %6.16b, %7.16b, %8.16b\n\t"
               "bcax %1.16b, %6.16b, %7.16b, %8.16b\n\t"
               "rax1 %2.2d, %6.2d, %7.2d\n\t"
               "xar %3.2d, %6.2d, %7.2d, #0\n\t"
               "xar %4.2d, %6.2d, %7.2d, #29\n\t"
               "xar %5.2d, %5.2d, %7.2d, #63"
               : "=&w"(eor3), "=&w"(bcax), "=&w"(rax1), "=&w"(xar0), "=&w"(xar29), "+w"(xar63)
               : "w"(a), "w"(b), "w"(c));
  for (int i = 0; i < 2; ++i) {
    uint64_t x = a[i] ^ b[i];
    assert(eor3[i] == (x ^ c[i]));
    assert(bcax[i] == (a[i] ^ (b[i] & ~c[i])));
    assert(rax1[i] == (a[i] ^ ((b[i] << 1) | (b[i] >> 63))));
    assert(xar0[i] == x);
    assert(xar29[i] == ((x >> 29) | (x << 35)));
    assert(xar63[i] == ((x >> 63) | (x << 1)));
  }
}

static void check_pointer_auth(void) {
  uint64_t loaded, code, repeated;
  uint64_t values[] = {0, 123};
  uint64_t* base = values;
  asm volatile("adr x9, 1f\n\t"
               "pacia x9, %4\n\t"
               "braa x9, %4\n\t"
               "brk #0\n"
               "1: ldraa %0, [%3, #8]!\n\t"
               "pacga %1, %0, %4\n\t"
               "pacga %2, %0, %4"
               : "=&r"(loaded), "=&r"(code), "=&r"(repeated), "+&r"(base)
               : "r"(0ull) : "x9", "memory");
  assert(loaded == values[1] && base == values + 1);
  assert(code == repeated && (uint32_t)code == 0);
}

static void check_pointer_auth_forms(void) {
  const uint64_t pointer = 0x0000000123456780ull;
  uint64_t a = pointer, b = pointer, c = pointer, d = pointer;
  asm volatile("pacib %0, %3\n\t"
               "autib %0, %3\n\t"
               "pacda %0, %3\n\t"
               "autda %0, %3\n\t"
               "pacdb %1, %3\n\t"
               "autdb %1, %3\n\t"
               "paciza %2\n\t"
               "autiza %2\n\t"
               "pacizb %2\n\t"
               "autizb %2"
               : "+r"(a), "+r"(b), "+r"(c)
               : "r"(0ull));
  asm volatile("xpaci %0\n\txpacd %0" : "+r"(d));
  assert(a == pointer && b == pointer && c == pointer && d == pointer);
}

static void check_pointer_auth_branches(void) {
  uint64_t got = 0;
  asm volatile("adr x9, 1f\n\t"
               "mov x10, #7\n\t"
               "braaz x9\n\t"
               "brk #0\n"
               "1: mov %0, x10"
               : "=&r"(got) : : "x9", "x10");
  assert(got == 7);
  asm volatile("adr x9, 1f\n\t"
               "blraaz x9\n\t"
               "b 2f\n"
               "1: mov x10, #9\n\t"
               "ret\n"
               "2: mov %0, x10"
               : "=&r"(got) : : "x9", "x10", "x30");
  assert(got == 9);
  asm volatile("adr x9, 1f\n\t"
               "mov x30, x9\n\t"
               "retaa\n\t"
               "brk #0\n"
               "1: mov %0, #11"
               : "=&r"(got) : : "x9", "x30");
  assert(got == 11);
}

static void check_ldapr(void) {
  uint8_t byte = 0x5a;
  uint16_t half = 0x1234;
  uint32_t word = 0x89abcdefu;
  uint64_t dword = 0x0123456789abcdefull;
  uint32_t b, h, w;
  uint64_t d;
  asm volatile("ldaprb %w0, [%4]\n\t"
               "ldaprh %w1, [%5]\n\t"
               "ldapr %w2, [%6]\n\t"
               "ldapr %3, [%7]"
               : "=&r"(b), "=&r"(h), "=&r"(w), "=&r"(d)
               : "r"(&byte), "r"(&half), "r"(&word), "r"(&dword)
               : "memory");
  assert(b == 0x5a && h == 0x1234 && w == 0x89abcdefu && d == 0x0123456789abcdefull);
}

static void check_ldraa(void) {
  static uint64_t table[300];
  for (unsigned i = 0; i < sizeof table / sizeof table[0]; ++i) table[i] = 0x1000 + i;
  uint64_t value;
  uint64_t* base = &table[33];
  asm volatile("ldraa %0, [%1, #-264]" : "=&r"(value) : "r"(base) : "memory");
  assert(value == table[0]);
  base = &table[0];
  asm volatile("ldrab %0, [%1, #2040]" : "=&r"(value) : "r"(base) : "memory");
  assert(value == table[255]);
  base = &table[10];
  asm volatile("ldraa %0, [%1, #-8]!" : "=&r"(value), "+r"(base) : : "memory");
  assert(value == table[9] && base == &table[9]);
  uint64_t code;
  asm volatile("pacga %0, %1, sp" : "=r"(code) : "r"(0x1234567890abcdefull));
  assert((uint32_t)code == 0);
}

int main(void) {
  check_conversion(0x4045000000000000ull, 42, 1, 0);
  check_conversion(0xc045c00000000000ull, 0xffffffd5u, 0, 1 << 4);
  check_conversion(0x8000000000000000ull, 0, 0, 0);  // Negative zero.
  check_conversion(0x41f0000000300000ull, 3, 0, 1);  // Wraps past 2^32.
  check_conversion(0x7ff8000000000000ull, 0, 0, 1);  // NaN.

  uint64_t fpcr;
  asm volatile("mrs %0, fpcr" : "=r"(fpcr));
  asm volatile("msr fpcr, %0" : : "r"(fpcr | (1ull << 24)));
  check_conversion(1, 0, 0, 1 << 7);  // Flush a subnormal input to zero.
  asm volatile("msr fpcr, %0" : : "r"(fpcr));

  check_sha3();
  check_pointer_auth();
  check_pointer_auth_forms();
  check_pointer_auth_branches();
  check_ldapr();
  check_ldraa();
  // ARMv8.4 FEAT_LRCPC2 (LDAPUR/STLUR): zero-offset and non-zero offsets, signed/unsigned, unaligned.
  {
    uint8_t buf[32] __attribute__((aligned(8))) = {0};
    uint8_t* mid = buf + 16;
    uint64_t xval = 0x1122334455667788ull, xout = 0;
    uint32_t wval = 0xdeadbeefu, wout = 0;
    uint64_t sb_x = 0, sb_w = 0, sh_x = 0, sh_w = 0, sw_x = 0;
    // stlur x1, [x0, #0]  (0xd9000001) & ldapur x2, [x0, #0] (0xd9400002)
    register uint8_t* r0 asm("x0") = mid;
    register uint64_t r1 asm("x1") = xval;
    register uint64_t r2 asm("x2") = 0;
    asm volatile(".inst 0xd9000001\n\t.inst 0xd9400002" : "=r"(r2) : "r"(r0), "r"(r1) : "memory");
    xout = r2;
    assert(xout == xval);
    // stlur w1, [x0, #-4] (imm9=-4 -> 0x1fc << 12 -> 0x991fc001) & ldapur w2, [x0, #-4] (0x995fc002)
    r1 = wval;
    asm volatile(".inst 0x991fc001\n\t.inst 0x995fc002" : "=r"(r2) : "r"(r0), "r"(r1) : "memory");
    wout = (uint32_t)r2;
    assert(wout == wval);
    // Sign-extending loads at negative offsets: buf[15] = 0xfe (-2), buf[12..13] = 0x8001 (-32767)
    buf[15] = 0xfe;
    buf[12] = 0x01; buf[13] = 0x80;
    // ldapursb x2, [x0, #-1] (size=0, opc=2, imm9=-1: 0x199ff002)
    // ldapursb w2, [x0, #-1] (size=0, opc=3, imm9=-1: 0x19dff002)
    asm volatile(".inst 0x199ff002" : "=r"(r2) : "r"(r0) : "memory"); sb_x = r2;
    asm volatile(".inst 0x19dff002" : "=r"(r2) : "r"(r0) : "memory"); sb_w = r2;
    assert(sb_x == 0xfffffffffffffffeull && sb_w == 0x00000000fffffffeull);
    // ldapursh x2, [x0, #-4] (size=1, opc=2, imm9=-4: 0x599fc002)
    // ldapursh w2, [x0, #-4] (size=1, opc=3, imm9=-4: 0x59dfc002)
    asm volatile(".inst 0x599fc002" : "=r"(r2) : "r"(r0) : "memory"); sh_x = r2;
    asm volatile(".inst 0x59dfc002" : "=r"(r2) : "r"(r0) : "memory"); sh_w = r2;
    assert(sh_x == 0xffffffffffff8001ull && sh_w == 0x00000000ffff8001ull);
    // ldapursw x2, [x0, #-4] (size=2, opc=2, imm9=-4: 0x999fc002) -> sign-extends 0xdeadbeef
    // Put 0xdeadbeef back at mid-4 first (buf[12..13] overwrote its low half)
    r1 = wval;
    asm volatile(".inst 0x991fc001\n\t.inst 0x999fc002" : "=r"(r2) : "r"(r0), "r"(r1) : "memory");
    sw_x = r2;
    assert(sw_x == 0xffffffffdeadbeefull);
  }
  // ARMv8.5 SB, ARMv8.4 DIT, ARMv8.6 CNTPCTSS_EL0 / CNTVCTSS_EL0
  {
    uint64_t dit_val = 0x1234, t1 = 0, t2 = 0;
    register uint64_t r2 asm("x2") = dit_val;
    asm volatile(".inst 0xd50330ff\n\t"   // sb
                 ".inst 0xd503415f\n\t"   // msr dit, #1
                 ".inst 0xd51b42a2\n\t"   // msr dit, x2
                 ".inst 0xd53b42a2"       // mrs x2, dit
                 : "+r"(r2) :: "memory");
    dit_val = r2;
    assert(dit_val == 0 || dit_val == (1ull << 24));
    asm volatile(".inst 0xd53be0a2" : "=r"(r2)); t1 = r2;  // mrs x2, cntpctss_el0
    asm volatile(".inst 0xd53be0c2" : "=r"(r2)); t2 = r2;  // mrs x2, cntvctss_el0
    assert(t1 > 0 && t2 >= t1);
  }
  // hw.optional.arm.caps sysctl blob
  {
    uint8_t caps[10] = {0};
    size_t len = sizeof caps;
    assert(sysctlbyname("hw.optional.arm.caps", caps, &len, NULL, 0) == 0 && len == 10);
    // AdvSIMD (bit 49) and LSE (bit 6) must be set on any supported host.
    assert((caps[6 / 8] & (1u << (6 % 8))) != 0);
    assert((caps[49 / 8] & (1u << (49 % 8))) != 0);
  }
  puts("done");
}
