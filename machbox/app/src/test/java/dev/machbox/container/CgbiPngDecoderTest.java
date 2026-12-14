// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CgbiPngDecoderTest {

    @Test
    public void convertsCgbiPremultipliedBgraToStandardRgbaPng() throws Exception {
        // 2x1 RGBA image:
        // Pixel 0: straight RGBA = (200, 100, 40, 128) -> premultiplied BGRA = (20, 50, 100, 128)
        // Pixel 1: straight RGBA = (10, 220, 250, 255) -> premultiplied BGRA = (250, 220, 10, 255)
        // Use PNG Sub filter (type 1) to test scanline filter reconstruction too!
        byte[] px0 = new byte[]{20, 50, 100, (byte) 128};
        byte[] px1 = new byte[]{(byte) 250, (byte) 220, 10, (byte) 255};
        byte[] scanline = new byte[1 + 8];
        scanline[0] = 1; // Sub filter
        System.arraycopy(px0, 0, scanline, 1, 4);
        for (int i = 0; i < 4; i++) {
            scanline[5 + i] = (byte) ((px1[i] & 0xFF) - (px0[i] & 0xFF));
        }

        byte[] rawDeflated = deflateRaw(scanline);
        byte[] cgbiPng = buildCgbiPng(2, 1, rawDeflated);

        assertTrue(CgbiPngDecoder.isPng(cgbiPng));
        assertTrue(CgbiPngDecoder.isCgbiPng(cgbiPng));

        byte[] standardPng = CgbiPngDecoder.normalize(cgbiPng);
        assertTrue(CgbiPngDecoder.isPng(standardPng));
        assertFalse(CgbiPngDecoder.isCgbiPng(standardPng));

        // Inflate standard zlib IDAT from output PNG and verify exact RGBA pixels
        byte[] idat = extractChunk(standardPng, "IDAT");
        byte[] decoded = inflateZlib(idat);
        assertEquals(9, decoded.length);
        assertEquals(0, decoded[0]); // filter None

        // Pixel 0 un-premultiplied: r=(100*255+64)/128=199, g=(50*255+64)/128=100, b=(20*255+64)/128=40, a=128
        assertEquals(199, decoded[1] & 0xFF);
        assertEquals(100, decoded[2] & 0xFF);
        assertEquals(40, decoded[3] & 0xFF);
        assertEquals(128, decoded[4] & 0xFF);

        // Pixel 1 opaque: RGBA = (10, 220, 250, 255)
        assertEquals(10, decoded[5] & 0xFF);
        assertEquals(220, decoded[6] & 0xFF);
        assertEquals(250, decoded[7] & 0xFF);
        assertEquals(255, decoded[8] & 0xFF);
    }

    @Test
    public void passesStandardPngThroughUnchanged() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        CgbiPngDecoder.writeChunk(out, "IHDR", buildIhdr(1, 1));
        CgbiPngDecoder.writeChunk(out, "IEND", new byte[0]);
        byte[] input = out.toByteArray();

        assertFalse(CgbiPngDecoder.isCgbiPng(input));
        assertArrayEquals(input, CgbiPngDecoder.normalize(input));
    }

    private static byte[] buildCgbiPng(int w, int h, byte[] rawIdat) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A});
        CgbiPngDecoder.writeChunk(out, "CgBI", new byte[]{0x50, 0x00, 0x20, 0x02});
        CgbiPngDecoder.writeChunk(out, "IHDR", buildIhdr(w, h));
        CgbiPngDecoder.writeChunk(out, "IDAT", rawIdat);
        CgbiPngDecoder.writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static byte[] buildIhdr(int w, int h) {
        ByteBuffer bb = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN);
        bb.putInt(w);
        bb.putInt(h);
        bb.put((byte) 8); // bitDepth
        bb.put((byte) 6); // RGBA
        bb.put((byte) 0); // compression
        bb.put((byte) 0); // filter
        bb.put((byte) 0); // interlace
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
