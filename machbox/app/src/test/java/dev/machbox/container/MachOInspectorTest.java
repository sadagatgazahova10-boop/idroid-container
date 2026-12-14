// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MachOInspectorTest {

    @Test
    public void detectsDecryptedArm64ThinMachO() {
        byte[] bin = buildThinArm64(0, (17 << 16) | (4 << 8));
        MachOInspector.Result r = MachOInspector.inspectBytes(bin);
        assertTrue(r.validMachO);
        assertTrue(r.arm64);
        assertTrue(r.hasEncryptionCommand);
        assertEquals(0, r.cryptId);
        assertFalse(r.encrypted);
        assertEquals("17.4", r.minOsVersion);
    }

    @Test
    public void detectsFairPlayEncryptedArm64MachO() {
        byte[] bin = buildThinArm64(1, (16 << 16));
        MachOInspector.Result r = MachOInspector.inspectBytes(bin);
        assertTrue(r.validMachO);
        assertTrue(r.arm64);
        assertTrue(r.hasEncryptionCommand);
        assertEquals(1, r.cryptId);
        assertTrue(r.encrypted);
    }

    @Test
    public void selectsArm64SliceFromFatUniversalBinary() {
        byte[] arm64Slice = buildThinArm64(0, (18 << 16));
        int sliceOffset = 64;
        ByteBuffer fat = ByteBuffer.allocate(sliceOffset + arm64Slice.length).order(ByteOrder.BIG_ENDIAN);
        fat.putInt(0xCAFEBABE); // FAT_MAGIC
        fat.putInt(2);          // 2 slices
        // Slice 0: x86_64
        fat.putInt(0x01000007);
        fat.putInt(3);
        fat.putInt(4096);
        fat.putInt(128);
        fat.putInt(14);
        // Slice 1: arm64
        fat.putInt(MachOInspector.CPU_TYPE_ARM64);
        fat.putInt(0);
        fat.putInt(sliceOffset);
        fat.putInt(arm64Slice.length);
        fat.putInt(14);

        fat.position(sliceOffset);
        fat.put(arm64Slice);

        MachOInspector.Result r = MachOInspector.inspectBytes(fat.array());
        assertTrue(r.validMachO);
        assertTrue(r.arm64);
        assertFalse(r.encrypted);
        assertEquals("18.0", r.minOsVersion);
    }

    private static byte[] buildThinArm64(int cryptId, int minOsPacked) {
        int headerSize = 32;
        int cryptCmdSize = 24;   // LC_ENCRYPTION_INFO_64
        int buildCmdSize = 24;   // LC_BUILD_VERSION
        int sizeofcmds = cryptCmdSize + buildCmdSize;
        ByteBuffer bb = ByteBuffer.allocate(headerSize + sizeofcmds).order(ByteOrder.LITTLE_ENDIAN);
        // mach_header_64
        bb.putInt(0xFEEDFACF);                    // magic
        bb.putInt(MachOInspector.CPU_TYPE_ARM64); // cputype
        bb.putInt(0);                             // cpusubtype
        bb.putInt(2);                             // MH_EXECUTE
        bb.putInt(2);                             // ncmds
        bb.putInt(sizeofcmds);                    // sizeofcmds
        bb.putInt(0);                             // flags
        bb.putInt(0);                             // reserved

        // LC_ENCRYPTION_INFO_64 (0x2c)
        bb.putInt(0x2C);
        bb.putInt(cryptCmdSize);
        bb.putInt(0x4000);  // cryptoff
        bb.putInt(0x10000); // cryptsize
        bb.putInt(cryptId); // cryptid
        bb.putInt(0);       // pad

        // LC_BUILD_VERSION (0x32)
        bb.putInt(0x32);
        bb.putInt(buildCmdSize);
        bb.putInt(2);           // PLATFORM_IOS
        bb.putInt(minOsPacked); // minos
        bb.putInt(minOsPacked); // sdk
        bb.putInt(0);           // ntools

        return bb.array();
    }
}
