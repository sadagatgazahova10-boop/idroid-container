// SPDX-License-Identifier: GPL-3.0-or-later

// The plain forms ikernel writes over the instructions a processor lacks, and the sections of an
// image it looks for them in (kernel/plain_forms.h). The cases are those of
// tools/fwprep/cache_test.go: the two must do the same to the same instruction.
#include <cstdio>
#include <vector>

#include "../../kernel/plain_forms.h"

using namespace idroid::plain_forms;

namespace {

int g_fails;

void check(bool ok, const char* what) {
  printf("  %-60s %s\n", what, ok ? "ok" : "FAIL");
  if (!ok) ++g_fails;
}

struct Case {
  const char* name;
  uint32_t in, want;
};

constexpr Case kPauth[] = {
    {"retab", 0xd65f0fffu, 0xd65f03c0u},
    {"retaa", 0xd65f0bffu, 0xd65f03c0u},
    {"braa x9, x13 -> br x9", 0xd71f092du, 0xd61f0120u},
    {"blrab x1, x2 -> blr x1", 0xd73f0c22u, 0xd63f0020u},
    {"braaz x3 -> br x3", 0xd61f087fu, 0xd61f0060u},
    {"blrabz x4 -> blr x4", 0xd63f0c9fu, 0xd63f0080u},
    {"pacia x9, x13", 0xdac101a9u, 0xd503201fu},
    {"autdb x1, x2", 0xdac11c41u, 0xd503201fu},
    {"paciza x5", 0xdac123e5u, 0xd503201fu},
    {"autdzb x6", 0xdac13fe6u, 0xd503201fu},
    {"ldraa x0, [x1, #8] -> ldr", 0xf8201420u, 0xf9400420u},
    {"ldrab x2, [sp, #4088] -> ldr", 0xf8bff7e2u, 0xf947ffe2u},
    {"ldraa x0, [x1, #-8] -> ldur", 0xf87ff420u, 0xf85f8020u},
    {"ldrab x0, [sp, #-256] -> ldur", 0xf8fe07e0u, 0xf85003e0u},
    {"ldraa x0, [x1, #-264]: no LDR takes it", 0xf87df420u, 0u},
    {"ldraa x0, [x1, #-4096]: no LDR takes it", 0xf8600420u, 0u},
    {"ldraa x0, [x1, #8]! -> ldr pre-index", 0xf8201c20u, 0xf8408c20u},
    {"ldraa x0, [x1, #-256]! -> ldr pre-index", 0xf87e0c20u, 0xf8500c20u},
    {"ldraa x0, [x1, #248]! -> ldr pre-index", 0xf821fc20u, 0xf84f8c20u},
    {"ldraa x0, [x1, #256]!: no LDR takes it", 0xf8220c20u, 0u},
    {"xpacd x17", 0xdac147f1u, 0xd503201fu},
    {"xpaci x0", 0xdac143e0u, 0xd503201fu},
    {"pacga x0, x1, x2: left", 0x9ac23020u, 0u},
    {"fjcvtzs w0, d1: left", 0x1e7e0020u, 0u},
    {"pacibsp: a hint, left", 0xd503237fu, 0u},
    {"ret", 0xd65f03c0u, 0u},
};

constexpr Case kRcpc[] = {
    {"ldapr x0, [x1] -> ldar", 0xf8bfc020u, 0xc8dffc20u},
    {"ldapr w2, [x3] -> ldar", 0xb8bfc062u, 0x88dffc62u},
    {"ldaprh w4, [x5] -> ldarh", 0x78bfc0a4u, 0x48dffca4u},
    {"ldaprb w6, [x7] -> ldarb", 0x38bfc0e6u, 0x08dffce6u},
    {"ldar x0, [x1]: left", 0xc8dffc20u, 0},
};

constexpr Case kCntpct[] = {
    {"mrs x0, cntpct_el0 -> cntvct_el0", 0xd53be020u, 0xd53be040u},
    {"mrs x30, cntpct_el0 -> cntvct_el0", 0xd53be03eu, 0xd53be05eu},
    {"mrs xzr, cntpct_el0 -> cntvct_el0", 0xd53be03fu, 0xd53be05fu},
    {"mrs x2, cntpctss_el0 -> cntvct_el0", 0xd53be0a2u, 0xd53be042u},
    {"mrs x3, cntvctss_el0 -> cntvct_el0", 0xd53be0c3u, 0xd53be043u},
    {"mrs x0, cntvct_el0: left", 0xd53be040u, 0},
    {"mrs x0, cntfrq_el0: left", 0xd53be000u, 0},
};

constexpr Case kLrcpc2[] = {
    {"stlurb w0, [x1, #0] -> stlrb", 0x19000020u, 0x089ffc20u},
    {"stlurh w2, [x3, #0] -> stlrh", 0x59000062u, 0x489ffc62u},
    {"stlur w4, [x5, #0] -> stlr", 0x990000a4u, 0x889ffca4u},
    {"stlur x6, [x7, #0] -> stlr", 0xd90000e6u, 0xc89ffce6u},
    {"ldapurb w0, [x1, #0] -> ldarb", 0x19400020u, 0x08dffc20u},
    {"ldapurh w2, [x3, #0] -> ldarh", 0x59400062u, 0x48dffc62u},
    {"ldapur w4, [x5, #0] -> ldar", 0x994000a4u, 0x88dffca4u},
    {"ldapur x6, [x7, #0] -> ldar", 0xd94000e6u, 0xc8dffce6u},
    {"ldapur x0, [x1, #8]: non-zero imm9 left", 0xd9408020u, 0},
    {"stlur x0, [x1, #-8]: non-zero imm9 left", 0xd91f8020u, 0},
    {"ldapursb x0, [x1, #0]: sign-ext left", 0x19800020u, 0},
    {"ldapursw x0, [x1, #0]: sign-ext left", 0x99800020u, 0},
    {"stlr x0, [x1]: left", 0xc89ffc20u, 0},
};

constexpr Case kSb[] = {
    {"sb -> nop", 0xd50330ffu, 0xd503201fu},
    {"dsb sy: left", 0xd5033f9fu, 0},
};

constexpr Case kDit[] = {
    {"msr dit, #1 -> nop", 0xd503415fu, 0xd503201fu},
    {"msr dit, x2 -> nop", 0xd51b42a2u, 0xd503201fu},
    {"mrs x2, dit -> mov x2, xzr", 0xd53b42a2u, 0xaa1f03e2u},
    {"mrs xzr, dit -> mov xzr, xzr", 0xd53b42bfu, 0xaa1f03ffu},
};

void test_decode_lrcpc2() {
  printf("decode_lrcpc2:\n");
  auto a = decode_lrcpc2(0xd91f8020u);  // stlur x0, [x1, #-8]
  check(a.valid && a.is_store && !a.sign_extend && a.bytes == 8 && a.rn == 1 && a.rt == 0 && a.imm9 == -8,
        "stlur x0, [x1, #-8]");
  auto b = decode_lrcpc2(0x199ff002u);  // ldapursb x2, [x0, #-1]
  check(b.valid && !b.is_store && b.sign_extend && b.extend_64 && b.bytes == 1 && b.rn == 0 && b.rt == 2 && b.imm9 == -1,
        "ldapursb x2, [x0, #-1] (64-bit sign-extend)");
  auto c = decode_lrcpc2(0x19dff002u);  // ldapursb w2, [x0, #-1]
  check(c.valid && !c.is_store && c.sign_extend && !c.extend_64 && c.bytes == 1 && c.rn == 0 && c.rt == 2 && c.imm9 == -1,
        "ldapursb w2, [x0, #-1] (32-bit sign-extend)");
  auto d = decode_lrcpc2(0x999fc002u);  // ldapursw x2, [x0, #-4]
  check(d.valid && !d.is_store && d.sign_extend && d.extend_64 && d.bytes == 4 && d.imm9 == -4,
        "ldapursw x2, [x0, #-4]");
  auto inv1 = decode_lrcpc2(0xd9800000u);  // opc=2, size=3 (unallocated)
  auto inv2 = decode_lrcpc2(0x99c00000u);  // opc=3, size=2 (unallocated)
  auto inv3 = decode_lrcpc2(0xd9c00000u);  // opc=3, size=3 (unallocated)
  check(!inv1.valid && !inv2.valid && !inv3.valid, "unallocated opc/size combinations rejected");
}

template <size_t N>
void test_cases(const char* what, const Case (&cases)[N], Lacks lacks) {
  bool right = true, known = true, none = true;
  for (const Case& c : cases) {
    const uint32_t got = plain_form(c.in, lacks);
    if (got != c.want) {
      printf("  %s: %#010x -> %#010x, want %#010x\n", c.name, c.in, got, c.want);
      right = false;
    }
    if (got && (!is_plain(got) || is_plain(c.in) || plain_form(got, lacks))) known = false;
    if (plain_form(c.in, {})) none = false;
  }
  printf("%s:\n", what);
  check(right, "each has its plain form, or none");
  check(known, "which is known for one, and is left when met again");
  check(none, "a processor that lacks nothing keeps them");
}

// An image's header and load commands: __TEXT (the header's segment) with code, with data that
// looks like code, and with a stub section whose end is past the file.
void test_sections() {
  std::vector<uint64_t> words(0x400);
  auto* b = reinterpret_cast<uint8_t*>(words.data());
  const uint64_t at = reinterpret_cast<uint64_t>(b), len = words.size() * 8, base = 0x100000000ull;
  const auto put = [&](uint64_t o, uint32_t v) { memcpy(b + o, &v, 4); };
  const auto put64 = [&](uint64_t o, uint64_t v) { memcpy(b + o, &v, 8); };
  const uint32_t seg = 72 + 3 * 80;
  put(0, 0xfeedfacfu);
  put(4, 0x0100000cu);
  put(16, 2);
  put(20, 16 + seg);
  put(32, 0x1b);  // LC_UUID, cut short: skipped by its size
  put(36, 16);
  const uint64_t lc = 48;
  put(lc, 0x19);
  put(lc + 4, seg);
  put64(lc + 24, base);
  put64(lc + 32, len);
  put64(lc + 48, len);
  put(lc + 64, 3);
  const auto section = [&](int i, uint64_t addr, uint64_t size, uint32_t flags) {
    const uint64_t o = lc + 72 + i * 80;
    put64(o + 32, addr);
    put64(o + 40, size);
    put(o + 64, flags);
  };
  section(0, base + 0x1000, 0x100, 0x80000400u);
  section(1, base + 0x1100, 0x100, 0);
  section(2, base + 0x1f00, 0x200, 0x80000408u);
  std::vector<uint64_t> got;
  const auto each = [&](uint64_t lo, uint64_t hi) { got.insert(got.end(), {lo - at, hi - at}); };
  printf("sections:\n");
  each_code_section(at, len, each);
  check(got == std::vector<uint64_t>{0x1000, 0x1100}, "the code inside the file, and nothing else");
  got.clear();
  each_code_section(at, 40, each);
  check(got.empty(), "nothing where the load commands are cut off");
  put(lc + 4, 4);
  each_code_section(at, len, each);
  check(got.empty(), "nothing of a load command with no size");
  put(lc + 4, seg);
  put(0, 0xbebafecau);
  each_code_section(at, len, each);
  check(got.empty(), "nothing in bytes that are no arm64 Mach-O");
}

void test_corecrypto_kept() {
  std::vector<uint64_t> words(0x400);
  auto* b = reinterpret_cast<uint8_t*>(words.data());
  const uint64_t at = reinterpret_cast<uint64_t>(b), len = words.size() * 8, base = 0x100000000ull;
  const auto put = [&](uint64_t o, uint32_t v) { memcpy(b + o, &v, 4); };
  const auto put64 = [&](uint64_t o, uint64_t v) { memcpy(b + o, &v, 8); };
  static constexpr char kName[] = "/usr/lib/system/libcorecrypto.dylib";
  const uint32_t id_size = (24 + sizeof(kName) + 7) & ~7u;
  const uint32_t seg = 72 + 80;
  put(0, 0xfeedfacfu);
  put(4, 0x0100000cu);
  put(16, 2);
  put(20, id_size + seg);
  put(32, 0xd);  // LC_ID_DYLIB
  put(36, id_size);
  put(40, 24);
  memcpy(b + 32 + 24, kName, sizeof(kName));
  const uint64_t lc = 32 + id_size;
  put(lc, 0x19);
  put(lc + 4, seg);
  put64(lc + 24, base);
  put64(lc + 32, len);
  put64(lc + 48, len);
  put(lc + 64, 1);
  put64(lc + 72 + 32, base + 0x1000);
  put64(lc + 72 + 40, 0x100);
  put(lc + 72 + 64, 0x80000400u);
  std::vector<uint64_t> got;
  each_code_section(at, len, [&](uint64_t lo, uint64_t hi) { got.push_back(lo); got.push_back(hi); });
  check(got.empty(), "libcorecrypto.dylib sections stay excluded");
}

void test_ranges() {
  CodeRanges code;
  code.add(0x1000, 0x1010);
  code.add(0x1014, 0x1020);
  check(code.contains(0x100c) && !code.contains(0x1010) && code.contains(0x1014),
        "one word of data between sections stays untouched");
  code.copy(0x1001, 0x2001, 0x1e);
  check(!code.contains(0x2000) && code.contains(0x2004) && !code.contains(0x2010) &&
        code.contains(0x2018) && !code.contains(0x201c), "only complete words in an unaligned remap");
  code.copy(0x1001, 0x2000, 0x20);
  check(!code.contains(0x2004), "a shifted remap drops the old image and adds no instructions");
  code.forget(0x1005, 0x1007);
  check(code.contains(0x1000) && !code.contains(0x1004) && code.contains(0x1008),
        "forgetting a partial instruction splits its range at word boundaries");
}

}  // namespace

int main() {
  test_cases("without PAuth", kPauth, {.address_pac = true, .rcpc = false, .cntpct = false});
  test_cases("without RCpc", kRcpc, {.address_pac = false, .rcpc = true, .cntpct = false});
  test_cases("trapped CNTPCT_EL0", kCntpct, {.cntpct = true});
  test_cases("without LRCPC2", kLrcpc2, {.lrcpc2 = true});
  test_cases("without SB", kSb, {.sb = true});
  test_cases("without DIT", kDit, {.dit = true});
  test_decode_lrcpc2();
  test_sections();
  test_corecrypto_kept();
  test_ranges();
  printf("plainformtest: %s\n", g_fails ? "FAILED" : "all ok");
  return g_fails ? 1 : 0;
}
