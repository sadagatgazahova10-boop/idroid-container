// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Clean-room Mach-O inspector for .ipa executables (thin 64/32 and fat/universal binaries).
 */
public final class MachOInspector {
    public static final int CPU_TYPE_ARM64 = 0x0100000C;

    private static final int MH_MAGIC_64_LE = 0xFEEDFACF;
    private static final int MH_CIGAM_64_BE = 0xCFFAEDFE;
    private static final int MH_MAGIC_32_LE = 0xFEEDFACE;
    private static final int MH_CIGAM_32_BE = 0xCEFAEDFE;
    private static final int FAT_MAGIC_BE = 0xCAFEBABE;
    private static final int FAT_MAGIC_64_BE = 0xCAFEBABF;

    private static final int LC_ENCRYPTION_INFO = 0x21;
    private static final int LC_ENCRYPTION_INFO_64 = 0x2C;
    private static final int LC_VERSION_MIN_IPHONEOS = 0x25;
    private static final int LC_BUILD_VERSION = 0x32;

    private MachOInspector() { }

    public static final class Result {
        public final boolean validMachO;
        public final boolean arm64;
        public final boolean hasEncryptionCommand;
        public final int cryptId;
        public final boolean encrypted;
        public final String minOsVersion;
        public final String summary;

        Result(boolean validMachO, boolean arm64, boolean hasEncryptionCommand,
               int cryptId, String minOsVersion, String summary) {
            this.validMachO = validMachO;
            this.arm64 = arm64;
            this.hasEncryptionCommand = hasEncryptionCommand;
            this.cryptId = cryptId;
            this.encrypted = hasEncryptionCommand && cryptId != 0;
            this.minOsVersion = minOsVersion;
            this.summary = summary;
        }
    }

    public static Result inspect(File binaryFile) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(binaryFile, "r")) {
            long len = raf.length();
            if (len < 32) return invalid("Файл слишком мал для Mach-O (" + len + " Б)");
            int magicBE = raf.readInt();
            long sliceOffset = 0;
            long sliceSize = len;

            if (magicBE == FAT_MAGIC_BE || magicBE == FAT_MAGIC_64_BE) {
                boolean fat64 = (magicBE == FAT_MAGIC_64_BE);
                int nfat = raf.readInt();
                if (nfat <= 0 || nfat > 64) return invalid("Некорректный fat-заголовок (nfat=" + nfat + ")");
                long foundOffset = -1;
                long foundSize = 0;
                for (int i = 0; i < nfat; i++) {
                    int cpuType = raf.readInt();
                    raf.readInt();
                    long offset;
                    long size;
                    if (fat64) {
                        offset = raf.readLong();
                        size = raf.readLong();
                        raf.readInt();
                        raf.readInt();
                    } else {
                        offset = raf.readInt() & 0xFFFFFFFFL;
                        size = raf.readInt() & 0xFFFFFFFFL;
                        raf.readInt();
                    }
                    if (cpuType == CPU_TYPE_ARM64) {
                        foundOffset = offset;
                        foundSize = size;
                        break;
                    }
                }
                if (foundOffset < 0) return new Result(true, false, false, 0, "", "Universal Mach-O без arm64-слайса");
                sliceOffset = foundOffset;
                sliceSize = Math.min(foundSize, len - foundOffset);
            }

            if (sliceOffset < 0 || sliceOffset + 32 > len) return invalid("Слайс Mach-O выходит за пределы файла");
            int readLen = (int) Math.min(sliceSize, 256 * 1024);
            byte[] headerBytes = new byte[readLen];
            raf.seek(sliceOffset);
            raf.readFully(headerBytes);
            return inspectSlice(headerBytes);
        }
    }

    public static Result inspectBytes(byte[] data) {
        if (data == null || data.length < 32) return invalid("Слишком короткий Mach-O буфер");
        ByteBuffer be = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        int magicBE = be.getInt(0);
        if (magicBE == FAT_MAGIC_BE || magicBE == FAT_MAGIC_64_BE) {
            boolean fat64 = (magicBE == FAT_MAGIC_64_BE);
            int nfat = be.getInt(4);
            if (nfat <= 0 || nfat > 64) return invalid("Некорректный fat-заголовок");
            int entrySize = fat64 ? 32 : 20;
            for (int i = 0; i < nfat; i++) {
                int base = 8 + i * entrySize;
                if (base + entrySize > data.length) break;
                int cpuType = be.getInt(base);
                long offset = fat64 ? be.getLong(base + 8) : (be.getInt(base + 8) & 0xFFFFFFFFL);
                long size = fat64 ? be.getLong(base + 16) : (be.getInt(base + 12) & 0xFFFFFFFFL);
                if (cpuType == CPU_TYPE_ARM64) {
                    if (offset < 0 || offset + 32 > data.length) return invalid("Слайс arm64 усечён");
                    int sliceLen = (int) Math.min(size, data.length - offset);
                    byte[] slice = new byte[sliceLen];
                    System.arraycopy(data, (int) offset, slice, 0, sliceLen);
                    return inspectSlice(slice);
                }
            }
            return new Result(true, false, false, 0, "", "Universal Mach-O без arm64-слайса");
        }
        return inspectSlice(data);
    }

    private static Result inspectSlice(byte[] slice) {
        if (slice.length < 28) return invalid("Усечённый заголовок Mach-O");
        ByteBuffer le = ByteBuffer.wrap(slice).order(ByteOrder.LITTLE_ENDIAN);
        int magicLE = le.getInt(0);
        boolean is64;
        ByteOrder order;
        if (magicLE == MH_MAGIC_64_LE) { is64 = true; order = ByteOrder.LITTLE_ENDIAN; }
        else if (magicLE == MH_CIGAM_64_BE) { is64 = true; order = ByteOrder.BIG_ENDIAN; }
        else if (magicLE == MH_MAGIC_32_LE) { is64 = false; order = ByteOrder.LITTLE_ENDIAN; }
        else if (magicLE == MH_CIGAM_32_BE) { is64 = false; order = ByteOrder.BIG_ENDIAN; }
        else return invalid("Неизвестный Mach-O magic: 0x" + Integer.toHexString(magicLE));

        ByteBuffer buf = ByteBuffer.wrap(slice).order(order);
        int headerSize = is64 ? 32 : 28;
        if (slice.length < headerSize) return invalid("Усечённый заголовок Mach-O");
        int cpuType = buf.getInt(4);
        int ncmds = buf.getInt(16);
        int sizeofcmds = buf.getInt(20);
        boolean isArm64 = (cpuType == CPU_TYPE_ARM64);

        boolean hasCrypt = false;
        int cryptId = 0;
        String minOs = "";

        int pos = headerSize;
        int end = (int) Math.min((long) slice.length, (long) headerSize + Math.max(0, sizeofcmds));
        for (int i = 0; i < ncmds && pos + 8 <= end; i++) {
            int cmd = buf.getInt(pos);
            int cmdSize = buf.getInt(pos + 4);
            if (cmdSize < 8 || pos + cmdSize > end) break;
            if ((cmd == LC_ENCRYPTION_INFO_64 || cmd == LC_ENCRYPTION_INFO) && cmdSize >= 20) {
                hasCrypt = true;
                cryptId = buf.getInt(pos + 16);
            } else if (cmd == LC_BUILD_VERSION && cmdSize >= 24 && minOs.isEmpty()) {
                minOs = decodePackedVersion(buf.getInt(pos + 12));
            } else if (cmd == LC_VERSION_MIN_IPHONEOS && cmdSize >= 16 && minOs.isEmpty()) {
                minOs = decodePackedVersion(buf.getInt(pos + 8));
            }
            pos += cmdSize;
        }

        String summary;
        if (!isArm64) summary = "Не arm64 (cpuType=0x" + Integer.toHexString(cpuType) + ")";
        else if (hasCrypt && cryptId != 0) summary = "Зашифрован App Store (FairPlay cryptid=" + cryptId + ")";
        else summary = "arm64, расшифрован (cryptid=0)" + (minOs.isEmpty() ? "" : ", iOS " + minOs + "+");
        return new Result(true, isArm64, hasCrypt, cryptId, minOs, summary);
    }

    private static String decodePackedVersion(int v) {
        return ((v >>> 16) & 0xFFFF) + "." + ((v >>> 8) & 0xFF);
    }

    private static Result invalid(String reason) {
        return new Result(false, false, false, 0, "", reason);
    }
}
