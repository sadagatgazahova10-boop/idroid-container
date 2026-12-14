// SPDX-License-Identifier: GPL-3.0-or-later
// Darwin hw.optional.arm.caps (CAP_BIT_NB = 80 -> 10 bytes) derived directly from Linux
// AT_HWCAP / AT_HWCAP2 bits so compiler-rt FMV (__init_cpu_features_resolver) and individual
// hw.optional.arm.FEAT_* sysctls never disagree on ARMv8.2-A hosts (e.g. Cortex-A76/A55).
#pragma once

#include <array>
#include <cstdint>

namespace idroid::arm_caps {

// Bit indices match XNU osfmk/arm/cpu_capabilities_public.h (CAP_BIT_*).
constexpr int kBitFlagM = 0;
constexpr int kBitFlagM2 = 1;
constexpr int kBitFHM = 2;
constexpr int kBitDotProd = 3;
constexpr int kBitSHA3 = 4;
constexpr int kBitRDM = 5;
constexpr int kBitLSE = 6;
constexpr int kBitSHA256 = 7;
constexpr int kBitSHA512 = 8;
constexpr int kBitSHA1 = 9;
constexpr int kBitAES = 10;
constexpr int kBitPMULL = 11;
constexpr int kBitSB = 13;
constexpr int kBitFRINTTS = 14;
constexpr int kBitLRCPC = 15;
constexpr int kBitLRCPC2 = 16;
constexpr int kBitFCMA = 17;
constexpr int kBitJSCVT = 18;
constexpr int kBitPAuth = 19;
constexpr int kBitDPB = 22;
constexpr int kBitDPB2 = 23;
constexpr int kBitBF16 = 24;
constexpr int kBitI8MM = 25;
constexpr int kBitLSE2 = 30;
constexpr int kBitDIT = 33;
constexpr int kBitFP16 = 34;
constexpr int kBitSSBS = 35;
constexpr int kBitBTI = 36;
constexpr int kBitAdvSIMD = 49;
constexpr int kBitAdvSIMDHPFPCvt = 50;
constexpr int kBitCRC32 = 51;

// Linux arch/arm64/include/uapi/asm/hwcap.h bit positions (stable kernel ABI).
struct LinuxHwcapBits {
  static constexpr uint64_t kAsimd = 1ull << 1;
  static constexpr uint64_t kAes = 1ull << 3;
  static constexpr uint64_t kPmull = 1ull << 4;
  static constexpr uint64_t kSha1 = 1ull << 5;
  static constexpr uint64_t kSha2 = 1ull << 6;
  static constexpr uint64_t kCrc32 = 1ull << 7;
  static constexpr uint64_t kAtomics = 1ull << 8;
  static constexpr uint64_t kFphp = 1ull << 9;
  static constexpr uint64_t kAsimdhp = 1ull << 10;
  static constexpr uint64_t kAsimdrdm = 1ull << 12;
  static constexpr uint64_t kJscvt = 1ull << 13;
  static constexpr uint64_t kFcma = 1ull << 14;
  static constexpr uint64_t kLrcpc = 1ull << 15;
  static constexpr uint64_t kDcpop = 1ull << 16;
  static constexpr uint64_t kSha3 = 1ull << 17;
  static constexpr uint64_t kAsimddp = 1ull << 20;
  static constexpr uint64_t kSha512 = 1ull << 21;
  static constexpr uint64_t kAsimdfhm = 1ull << 23;
  static constexpr uint64_t kDit = 1ull << 24;
  static constexpr uint64_t kUscat = 1ull << 25;
  static constexpr uint64_t kIlrcpc = 1ull << 26;
  static constexpr uint64_t kFlagm = 1ull << 27;
  static constexpr uint64_t kSsbs = 1ull << 28;
  static constexpr uint64_t kSb = 1ull << 29;
  static constexpr uint64_t kPaca = 1ull << 30;
};

struct LinuxHwcap2Bits {
  static constexpr uint64_t kDcpodp = 1ull << 0;
  static constexpr uint64_t kFlagm2 = 1ull << 7;
  static constexpr uint64_t kFrint = 1ull << 8;
  static constexpr uint64_t kI8mm = 1ull << 13;
  static constexpr uint64_t kBf16 = 1ull << 14;
  static constexpr uint64_t kBti = 1ull << 17;
};

inline std::array<uint8_t, 10> build_caps(uint64_t hw, uint64_t hw2) {
  std::array<uint8_t, 10> out{};
  const auto set = [&](int bit, bool on) {
    if (on && bit >= 0 && bit < 80) out[bit / 8] |= static_cast<uint8_t>(1u << (bit % 8));
  };
  // Always true on AArch64 baseline; also check HWCAP_ASIMD explicitly for host unit tests.
  set(kBitAdvSIMD, (hw & LinuxHwcapBits::kAsimd) != 0);
  set(kBitAdvSIMDHPFPCvt, (hw & LinuxHwcapBits::kAsimdhp) != 0);
  set(kBitCRC32, (hw & LinuxHwcapBits::kCrc32) != 0);
  set(kBitAES, (hw & LinuxHwcapBits::kAes) != 0);
  set(kBitPMULL, (hw & LinuxHwcapBits::kPmull) != 0);
  set(kBitSHA1, (hw & LinuxHwcapBits::kSha1) != 0);
  set(kBitSHA256, (hw & LinuxHwcapBits::kSha2) != 0);
  set(kBitSHA512, (hw & LinuxHwcapBits::kSha512) != 0);
  set(kBitSHA3, (hw & LinuxHwcapBits::kSha3) != 0);
  set(kBitLSE, (hw & LinuxHwcapBits::kAtomics) != 0);
  set(kBitLSE2, (hw & LinuxHwcapBits::kUscat) != 0);
  set(kBitFP16, (hw & LinuxHwcapBits::kFphp) != 0);
  set(kBitFHM, (hw & LinuxHwcapBits::kAsimdfhm) != 0);
  set(kBitDotProd, (hw & LinuxHwcapBits::kAsimddp) != 0);
  set(kBitRDM, (hw & LinuxHwcapBits::kAsimdrdm) != 0);
  set(kBitFCMA, (hw & LinuxHwcapBits::kFcma) != 0);
  set(kBitJSCVT, (hw & LinuxHwcapBits::kJscvt) != 0);
  set(kBitLRCPC, (hw & LinuxHwcapBits::kLrcpc) != 0);
  set(kBitLRCPC2, (hw & LinuxHwcapBits::kIlrcpc) != 0);
  set(kBitFlagM, (hw & LinuxHwcapBits::kFlagm) != 0);
  set(kBitFlagM2, (hw2 & LinuxHwcap2Bits::kFlagm2) != 0);
  set(kBitFRINTTS, (hw2 & LinuxHwcap2Bits::kFrint) != 0);
  set(kBitI8MM, (hw2 & LinuxHwcap2Bits::kI8mm) != 0);
  set(kBitBF16, (hw2 & LinuxHwcap2Bits::kBf16) != 0);
  set(kBitDIT, (hw & LinuxHwcapBits::kDit) != 0);
  set(kBitDPB, (hw & LinuxHwcapBits::kDcpop) != 0);
  set(kBitDPB2, (hw2 & LinuxHwcap2Bits::kDcpodp) != 0);
  set(kBitSB, (hw & LinuxHwcapBits::kSb) != 0);
  set(kBitSSBS, (hw & LinuxHwcapBits::kSsbs) != 0);
  set(kBitBTI, (hw2 & LinuxHwcap2Bits::kBti) != 0);
  set(kBitPAuth, (hw & LinuxHwcapBits::kPaca) != 0);
  // Never advertise SME/SME2/FPAC/PAuth2: keys are disabled and Apple SME ABI differs.
  return out;
}

inline bool has_cap(const std::array<uint8_t, 10>& caps, int bit) {
  return bit >= 0 && bit < 80 && ((caps[bit / 8] >> (bit % 8)) & 1u) != 0;
}

}  // namespace idroid::arm_caps
