// SPDX-License-Identifier: GPL-3.0-or-later
// Host test of kernel/arm_caps.h: verifies XNU CAP_BIT_* encoding for ARMv8.2-A (Helio G100 /
// Cortex-A76+A55) and full ARMv8.5+ hosts.
#include <cstdio>
#include "../../kernel/arm_caps.h"

using namespace idroid::arm_caps;

namespace {
int g_fails;
void check(bool ok, const char* what) {
  printf("  %-58s %s\n", what, ok ? "ok" : "FAIL");
  if (!ok) ++g_fails;
}
}  // namespace

int main() {
  printf("arm_caps (Helio G100 / Cortex-A76+A55 ARMv8.2-A profile):\n");
  const uint64_t g100_hw = LinuxHwcapBits::kAsimd | LinuxHwcapBits::kAes | LinuxHwcapBits::kPmull |
                           LinuxHwcapBits::kSha1 | LinuxHwcapBits::kSha2 | LinuxHwcapBits::kCrc32 |
                           LinuxHwcapBits::kAtomics | LinuxHwcapBits::kFphp | LinuxHwcapBits::kAsimdhp |
                           LinuxHwcapBits::kAsimdrdm | LinuxHwcapBits::kAsimddp | LinuxHwcapBits::kDcpop;
  const auto caps = build_caps(g100_hw, 0);
  check(has_cap(caps, kBitAdvSIMD), "AdvSIMD (bit 49) set");
  check(has_cap(caps, kBitAdvSIMDHPFPCvt), "AdvSIMD_HPFPCvt (bit 50) set");
  check(has_cap(caps, kBitCRC32), "CRC32 (bit 51) set");
  check(has_cap(caps, kBitLSE), "FEAT_LSE (bit 6) set");
  check(has_cap(caps, kBitFP16), "FEAT_FP16 (bit 34) set");
  check(has_cap(caps, kBitDotProd), "FEAT_DotProd (bit 3) set");
  check(has_cap(caps, kBitAES) && has_cap(caps, kBitSHA256), "AES/SHA256 set");
  check(!has_cap(caps, kBitPAuth), "FEAT_PAuth (bit 19) clear");
  check(!has_cap(caps, kBitLRCPC), "FEAT_LRCPC (bit 15) clear");
  check(!has_cap(caps, kBitLRCPC2), "FEAT_LRCPC2 (bit 16) clear");
  check(!has_cap(caps, kBitLSE2), "FEAT_LSE2 (bit 30) clear");
  check(!has_cap(caps, kBitJSCVT), "FEAT_JSCVT (bit 18) clear");
  check(!has_cap(caps, kBitSHA3), "FEAT_SHA3 (bit 4) clear");
  check(!has_cap(caps, kBitFRINTTS), "FEAT_FRINTTS (bit 14) clear");
  check(!has_cap(caps, kBitSB) && !has_cap(caps, kBitDIT), "FEAT_SB / FEAT_DIT clear");
  // Verify SME/FPAC are never advertised even if all bits are set.
  const auto all = build_caps(~0ull, ~0ull);
  check(!has_cap(all, 21) && !has_cap(all, 40) && !has_cap(all, 41), "FPAC/SME/SME2 stay clear");
  check(has_cap(all, kBitFRINTTS) && has_cap(all, kBitLRCPC2) && has_cap(all, kBitSB),
        "FRINTTS/LRCPC2/SB set when host HWCAP reports them");
  printf("armcapstest: %s\n", g_fails ? "FAILED" : "all ok");
  return g_fails ? 1 : 0;
}
