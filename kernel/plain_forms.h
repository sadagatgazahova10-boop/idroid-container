// SPDX-License-Identifier: GPL-3.0-or-later
// Plain instructions in place of the Armv8.3/v8.4/v8.5 ones a processor lacks, and where in a
// Mach-O image instructions lie. Nothing of the guest's process here, so that
// tests/host/plainformtest.cpp runs the same code.
#pragma once

#include <cstdint>
#include <cstring>

namespace idroid::plain_forms {

struct Lacks {
  bool address_pac = false;
  bool rcpc = false;
  bool cntpct = false;
  bool lrcpc2 = false;
  bool sb = false;
  bool dit = false;
};

// Decoded ARMv8.4 FEAT_LRCPC2 unscaled load-acquire / store-release instruction
// (LDAPUR{B,H,SB,SH,SW} / STLUR{B,H}).
struct Lrcpc2Op {
  bool valid = false;
  bool is_store = false;
  bool sign_extend = false;
  bool extend_64 = false;  // true for Xt destination (64-bit sign-extend), false for Wt (32-bit)
  unsigned bytes = 0;      // 1, 2, 4, or 8
  unsigned rn = 0;         // base register (31 = SP)
  unsigned rt = 0;         // target/source register (31 = XZR/WZR)
  int imm9 = 0;            // signed byte offset in [-256, 255]
};

inline Lrcpc2Op decode_lrcpc2(uint32_t w) {
  Lrcpc2Op op;
  if ((w & 0x3f200c00u) != 0x19000000u) return op;
  const unsigned size = (w >> 30) & 3u;
  const unsigned opc = (w >> 22) & 3u;
  // ARM ARM C6.2.104-C6.2.107 / C6.2.288:
  //   opc=00: STLUR{B,H} (all sizes 0..3)
  //   opc=01: LDAPUR{B,H} (all sizes 0..3, zero-extending)
  //   opc=10: LDAPURSB Xt (size=0), LDAPURSH Xt (size=1), LDAPURSW Xt (size=2); size=3 unallocated
  //   opc=11: LDAPURSB Wt (size=0), LDAPURSH Wt (size=1); size=2,3 unallocated
  if (opc == 2 && size == 3) return op;
  if (opc == 3 && size >= 2) return op;
  int imm9 = static_cast<int>((w >> 12) & 0x1ffu);
  if (imm9 & 0x100) imm9 -= 0x200;
  op.valid = true;
  op.is_store = (opc == 0);
  op.sign_extend = (opc >= 2);
  op.extend_64 = (opc == 2);
  op.bytes = 1u << size;
  op.rn = (w >> 5) & 31u;
  op.rt = w & 31u;
  op.imm9 = imm9;
  return op;
}

// The plain form of w, which does what ikernel does for it in software where the address keys are
// off (isa_compat.cpp), or 0 where it has none or is no such instruction: as plainPauth,
// plainLdapr, plainLrcpc2 and Options.NoPauth in tools/fwprep/cache.go have it for the shared
// cache.
inline uint32_t plain_form(uint32_t w, Lacks lacks) {
  if (lacks.address_pac) {
    if (w == 0xd65f0bffu || w == 0xd65f0fffu) return 0xd65f03c0u;  // RETAA, RETAB: RET
    const uint32_t branch = w & 0xffdff800u;
    if (branch == 0xd71f0800u || (branch == 0xd61f0800u && (w & 31) == 31))
      return 0xd61f0000u | (w & (1u << 21)) | (w & (31u << 5));  // B{L}RA{A,B}{Z}: B{L}R
    const uint32_t unary = w & 0xffffffe0u;
    if ((w & 0xffffe000u) == 0xdac10000u || ((w & 0xffffe000u) == 0xdac12000u && ((w >> 5) & 31) == 31) ||
        unary == 0xdac143e0u || unary == 0xdac147e0u)
      return 0xd503201fu;                    // PAC*, AUT*, XPACI, XPACD: NOP
    if ((w & 0xff200400u) == 0xf8200400u) {  // LDRA{A,B}
      const uint32_t regs = w & 0x3ffu;
      const int off = (static_cast<int>((w >> 12) & 0x1ff) - static_cast<int>((w >> 13) & 0x200)) * 8;
      const uint32_t imm9 = (static_cast<uint32_t>(off) & 0x1ff) << 12;
      if (w & (1u << 11))  // written back
        return ((w >> 5) & 31) == (w & 31) || off < -256 || off > 255 ? 0 : 0xf8400c00u | imm9 | regs;
      if (off >= 0) return 0xf9400000u | static_cast<uint32_t>(off / 8) << 10 | regs;
      return off >= -256 ? 0xf8400000u | imm9 | regs : 0;
    }
  }
  if (lacks.rcpc && (w & 0x3ffffc00u) == 0x38bfc000u) return 0x08dffc00u | (w & 0xc00003ffu);  // LDAPR: LDAR
  if (lacks.lrcpc2 && (w & 0x3f3ffc00u) == 0x19000000u) {
    // imm9 == 0 only; non-zero offsets and sign-extending loads stay for SIGILL emulation.
    const unsigned opc = (w >> 22) & 3u;
    if (opc == 0) return 0x089ffc00u | (w & 0xc00003ffu);  // STLUR{B,H} [Xn, #0]: STLR{B,H}
    if (opc == 1) return 0x08dffc00u | (w & 0xc00003ffu);  // LDAPUR{B,H} [Xn, #0]: LDAR{B,H}
  }
  if (lacks.sb && w == 0xd50330ffu) return 0xd503201fu;  // SB: NOP
  if (lacks.dit) {
    if ((w & 0xfffff0ffu) == 0xd503405fu || (w & 0xffffffe0u) == 0xd51b42a0u)
      return 0xd503201fu;  // MSR DIT, #imm / MSR DIT, Xt: NOP
    if ((w & 0xffffffe0u) == 0xd53b42a0u)
      return 0xaa1f03e0u | (w & 31u);  // MRS Xt, DIT: MOV Xt, XZR
  }
  if (lacks.cntpct) {
    const uint32_t op = w & 0xffffffe0u;
    if (op == 0xd53be020u || op == 0xd53be0a0u || op == 0xd53be0c0u)
      return 0xd53be040u | (w & 31u);  // CNTPCT_EL0 / CNTPCTSS_EL0 / CNTVCTSS_EL0: CNTVCT_EL0
  }
  return 0;
}

// Whether w may be what plain_form made of something.
inline bool is_plain(uint32_t w) {
  return w == 0xd65f03c0u || w == 0xd503201fu || (w & 0xffdffc1fu) == 0xd61f0000u ||
         (w & 0xffc00000u) == 0xf9400000u || (w & 0xffe00000u) == 0xf8400000u ||
         (w & 0x3ffffc00u) == 0x08dffc00u || (w & 0x3ffffc00u) == 0x089ffc00u ||
         (w & 0xffffffe0u) == 0xaa1f03e0u || (w & 0xffffffe0u) == 0xd53be040u;
}

// Protected by the caller's lock. Keep only complete instruction words.
// When the table fills, untracked code still uses per-instruction emulation.
struct CodeRanges {
  struct Range { uint64_t lo, hi; };
  static constexpr int kMax = 2048;
  Range ranges[kMax];
  int count = 0;

  bool contains(uint64_t pc) const {
    for (int i = 0; i < count; ++i)
      if (pc >= ranges[i].lo && pc < ranges[i].hi) return true;
    return false;
  }

  void add(uint64_t lo, uint64_t hi) {
    lo = (lo + 3) & ~3ull;
    hi &= ~3ull;
    if (lo >= hi) return;
    // Even a one-word gap between instruction sections can hold data.
    if (count && ranges[count - 1].hi == lo) ranges[count - 1].hi = hi;
    else if (count < kMax) ranges[count++] = {lo, hi};
  }

  void forget(uint64_t lo, uint64_t hi) {
    if (lo >= hi) return;
    lo &= ~3ull;
    hi = (hi + 3) & ~3ull;
    for (int i = 0; i < count;) {
      Range& r = ranges[i];
      if (r.lo >= hi || r.hi <= lo) { ++i; continue; }
      if (r.lo < lo) {
        if (hi < r.hi && count < kMax) ranges[count++] = {hi, r.hi};
        r.hi = lo;
        ++i;
      } else if (hi < r.hi) {
        r.lo = hi;
        ++i;
      } else {
        r = ranges[--count];
      }
    }
  }

  void copy(uint64_t src, uint64_t dst, uint64_t len) {
    forget(dst, dst + len);
    if ((src ^ dst) & 3) return;
    const int n = count;
    for (int i = 0; i < n; ++i) {
      const Range r = ranges[i];
      const uint64_t lo = r.lo > src ? r.lo : src, hi = r.hi < src + len ? r.hi : src + len;
      if (lo < hi) add(lo - src + dst, hi - src + dst);
    }
  }
};

// Calls each(lo, hi) for every section of instructions of the arm64 Mach-O image whose header is
// mapped at `header` with the `len` bytes of its file after it; for nothing in other bytes.
template <class F>
void each_code_section(uint64_t header, uint64_t len, F each) {
  if (len < 32) return;
  const auto* h = reinterpret_cast<const uint8_t*>(header);
  const auto u32 = [&](uint64_t o) { uint32_t v; memcpy(&v, h + o, 4); return v; };
  const auto u64 = [&](uint64_t o) { uint64_t v; memcpy(&v, h + o, 8); return v; };
  if (u32(0) != 0xfeedfacfu || u32(4) != 0x0100000cu) return;  // MH_MAGIC_64, CPU_TYPE_ARM64
  const uint32_t ncmds = u32(16);
  const uint64_t end = 32ull + u32(20);
  if (end > len) return;
  static constexpr char kCoreCrypto[] = "/usr/lib/system/libcorecrypto.dylib";
  for (uint32_t k = 0, cmd_at = 32; k < ncmds && cmd_at + 8 <= end; ++k) {
    const uint32_t cmd = u32(cmd_at), size = u32(cmd_at + 4);
    if (size < 8 || cmd_at + size > end) return;
    if (cmd == 0xd && size >= 24) {  // LC_ID_DYLIB: FIPS self-test hashes __TEXT
      const uint32_t name_off = u32(cmd_at + 8);
      if (name_off >= 24 && name_off + sizeof(kCoreCrypto) <= size &&
          memcmp(h + cmd_at + name_off, kCoreCrypto, sizeof(kCoreCrypto)) == 0)
        return;
    }
    cmd_at += size;
  }
  bool have_slide = false;
  uint64_t slide = 0, at = 32;
  for (uint32_t k = 0; k < ncmds && at + 8 <= end; ++k) {
    const uint32_t cmd = u32(at), size = u32(at + 4);
    if (size < 8 || at + size > end) return;
    if (cmd == 0x19 && size >= 72) {                         // LC_SEGMENT_64
      if (!have_slide && u64(at + 40) == 0 && u64(at + 48)) {  // the one that maps the header
        slide = header - u64(at + 24);
        have_slide = true;
      }
      const uint32_t nsects = u32(at + 64);
      for (uint32_t s = 0; have_slide && s < nsects && 72 + (s + 1) * 80ull <= size; ++s) {
        const uint64_t o = at + 72 + s * 80ull;
        const uint64_t lo = (u64(o + 32) + slide + 3) & ~3ull, hi = u64(o + 32) + slide + u64(o + 40);
        // S_ATTR_PURE_INSTRUCTIONS or S_ATTR_SOME_INSTRUCTIONS
        if ((u32(o + 64) & 0x80000400u) && lo >= header && hi <= header + len && lo < hi) each(lo, hi);
      }
    }
    at += size;
  }
}

}  // namespace idroid::plain_forms
