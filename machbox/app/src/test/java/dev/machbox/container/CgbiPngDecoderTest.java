// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CgbiPngDecoderTest {

    @Test
    public void convertsCgbiPremultipliedBgraToStandardRgbaPngWithValidCrc() throws Exception {
        // 2x2 RGBA image:
        // Row 0 (Sub filter):
        //   (0,0): straight RGBA=(200,100,40,128) -> premultiplied BGRA=(20,50,100,128)
        //   (1,0): straight RGBA=(10,220,250,255) -> premultiplied BGRA=(250,220,10,255)
        // Row 1 (Up filter):
        //   (0,1): straight RGBA=(0,0,0,0)        -> premultiplied BGRA=(0,0,0,0)
        //   (1,1): straight RGBA=(255,64,32,255)  -> premultiplied BGRA=(32,64,255,255)
        byte[] r0p0 = new byte[]{20, 50, 100, (byte) 128};
        byte[] r0p1 = new byte[]{(byte) 250, (byte) 220, 10, (byte) 255};
        byte[] r1p0 = new byte[]{0, 0, 0, 0};
        byte[] r1p1 = new byte[]{32, 64, (byte) 255, (byte) 255};

        byte[] row0 = new byte[8];
        System.arraycopy(r0p0, 0, row0, 0, 4);
        System.arraycopy(r0p1, 0, row0, 4, 4);

        byte[] row1 = new byte[8];
        System.arraycopy(r1p0, 0, row1, 0, 4);
        System.arraycopy(r1p1, 0, row1, 4, 4);

        ByteArrayOutputStream scanlines = new ByteArrayOutputStream();
        // Row 0 with Sub filter (1)
        scanlines.write(1);
        scanlines.write(r0p0);
        for (int i = 0; i < 4; i++) {
            scanlines.write((r0p1[i] & 0xFF) - (r0p0[i] & 0xFF));
        }
        // Row 1 with Up filter (2)
        scanlines.write(2);
        for (int i = 0; i < 8; i++) {
            scanlines.write((row1[i] & 0xFF) - (row0[i] & 0xFF));
        }

        byte[] rawDeflated = deflateRaw(scanlines.toByteArray());
        byte[] cgbiPng = buildCgbiPng(2, 2, 6, rawDeflated);

        assertTrue(CgbiPngDecoder.isPng(cgbiPng));
        assertTrue(CgbiPngDecoder.isCgbiPng(cgbiPng));

        byte[] standardPng = CgbiPngDecoder.normalize(cgbiPng);
        assertTrue(CgbiPngDecoder.isPng(standardPng));
        assertFalse(CgbiPngDecoder.isCgbiPng(standardPng));
        verifyAllChunkCrcsAndStructure(standardPng, 2, 2, 6);

        // Inflate standard zlib IDAT and verify every RGBA pixel across both rows
        byte[] idat = extractChunk(standardPng, "IDAT");
        byte[] decoded = inflateZlib(idat);
        assertEquals(2 * 9, decoded.length);

        // Row 0 filter None
        assertEquals(0, decoded[0]);
        // (0,0) un-premultiplied: r=(100*255+64)/128=199, g=100, b=40, a=128
        assertEquals(199, decoded[1] & 0xFF);
        assertEquals(100, decoded[2] & 0xFF);
        assertEquals(40, decoded[3] & 0xFF);
        assertEquals(128, decoded[4] & 0xFF);
        // (1,0) opaque RGBA = (10, 220, 250, 255)
        assertEquals(10, decoded[5] & 0xFF);
        assertEquals(220, decoded[6] & 0xFF);
        assertEquals(250, decoded[7] & 0xFF);
        assertEquals(255, decoded[8] & 0xFF);

        // Row 1 filter None
        assertEquals(0, decoded[9]);
        // (0,1) transparent RGBA = (0, 0, 0, 0)
        assertEquals(0, decoded[10] & 0xFF);
        assertEquals(0, decoded[11] & 0xFF);
        assertEquals(0, decoded[12] & 0xFF);
        assertEquals(0, decoded[13] & 0xFF);
        // (1,1) opaque RGBA = (255, 64, 32, 255)
        assertEquals(255, decoded[14] & 0xFF);
        assertEquals(64, decoded[15] & 0xFF);
        assertEquals(32, decoded[16] & 0xFF);
        assertEquals(255, decoded[17] & 0xFF);
    }

    @Test
    public void convertsCgbi24BitBgrToStandardRgbPng() throws Exception {
        // 1x1 RGB (colorType=2): BGR = (30, 120, 240) -> RGB = (240, 120, 30)
        byte[] scanline = new byte[]{0, 30, 120, (byte) 240};
        byte[] cgbiPng = buildCgbiPng(1, 1, 2, deflateRaw(scanline));

        byte[] standardPng = CgbiPngDecoder.normalize(cgbiPng);
        assertFalse(CgbiPngDecoder.isCgbiPng(standardPng));
        verifyAllChunkCrcsAndStructure(standardPng, 1, 1, 2);

        byte[] decoded = inflateZlib(extractChunk(standardPng, "IDAT"));
        assertEquals(4, decoded.length);
        assertEquals(0, decoded[0]);
        assertEquals(240, decoded[1] & 0xFF);
        assertEquals(120, decoded[2] & 0xFF);
        assertEquals(30, decoded[3] & 0xFF);
    }

    @Test
    public void passesStandardPngThroughUnchanged() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        CgbiPngDecoder.writeChunk(out, "IHDR", buildIhdr(1, 1, 6));
        CgbiPngDecoder.writeChunk(out, "IEND", new byte[0]);
        byte[] input = out.toByteArray();

        assertFalse(CgbiPngDecoder.isCgbiPng(input));
        assertArrayEquals(input, CgbiPngDecoder.normalize(input));
    }

    private static void verifyAllChunkCrcsAndStructure(byte[] png, int wantW, int wantH, int wantColorType) {
        int pos = 8;
        boolean sawIhdr = false;
        boolean sawIdat = false;
        boolean sawIend = false;
        while (pos + 12 <= png.length) {
            int len = ByteBuffer.wrap(png, pos, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            String type = new String(png, pos + 4, 4, StandardCharsets.US_ASCII);
            assertFalse("CgBI chunk must be stripped", "CgBI".equals(type));
            int expectedCrc = ByteBuffer.wrap(png, pos + 8 + len, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            CRC32 crc = new CRC32();
            crc.update(png, pos + 4, 4 + len);
            assertEquals("CRC mismatch for chunk " + type, expectedCrc, (int) crc.getValue());
            if ("IHDR".equals(type)) {
                assertFalse("IHDR must be first chunk", sawIhdr || sawIdat || sawIend);
                sawIhdr = true;
                ByteBuffer bb = ByteBuffer.wrap(png, pos + 8, len).slice().order(ByteOrder.BIG_ENDIAN);
                assertEquals(wantW, bb.getInt(0));
                assertEquals(wantH, bb.getInt(4));
                assertEquals(wantColorType, bb.get(9) & 0xFF);
            } else if ("IDAT".equals(type)) {
                sawIdat = true;
            } else if ("IEND".equals(type)) {
                sawIend = true;
            }
            pos += 12 + len;
        }
        assertTrue("Missing IHDR", sawIhdr);
        assertTrue("Missing IDAT", sawIdat);
        assertTrue("Missing IEND", sawIend);
        assertEquals(png.length, pos);
    }

    private static byte[] buildCgbiPng(int w, int h, int colorType, byte[] rawIdat) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        CgbiPngDecoder.writeChunk(out, "CgBI", new byte[]{0x50, 0x00, 0x20, 0x02});
        CgbiPngDecoder.writeChunk(out, "IHDR", buildIhdr(w, h, colorType));
        CgbiPngDecoder.writeChunk(out, "IDAT", rawIdat);
        CgbiPngDecoder.writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static byte[] buildIhdr(int w, int h, int colorType) {
        ByteBuffer bb = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN);
        bb.putInt(w);
        bb.putInt(h);
        bb.put((byte) 8);         // bitDepth
        bb.put((byte) colorType); // 6=RGBA, 2=RGB
        bb.put((byte) 0);         // compression
        bb.put((byte) 0);         // filter
        bb.put((byte) 0);         // interlace
        return bb.array();
    }

    private static byte[] deflateRaw(byte[] input) {
        Deflater d = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        try {
            d.setInput(input);
            d.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            while (!d.finished()) {
                int n = d.deflate(buf);
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            d.end();
        }
    }

    private static byte[] inflateZlib(byte[] input) throws Exception {
        Inflater inf = new Inflater(false);
        try {
            inf.setInput(input);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            while (!inf.finished()) {
                int n = inf.inflate(buf);
                if (n > 0) out.write(buf, 0, n);
                else if (inf.needsInput()) break;
            }
            return out.toByteArray();
        } finally {
            inf.end();
        }
    }

    private static byte[] extractChunk(byte[] png, String wantType) {
        int pos = 8;
        while (pos + 12 <= png.length) {
            int len = ByteBuffer.wrap(png, pos, 4).order(ByteOrder.BIG_ENDIAN).getInt();
            String type = new String(png, pos + 4, 4, StandardCharsets.US_ASCII);
            if (wantType.equals(type)) {
                byte[] res = new byte[len];
                System.arraycopy(png, pos + 8, res, 0, len);
                return res;
            }
            pos += 12 + len;
        }
        throw new AssertionError("Chunk not found: " + wantType);
    }
}
