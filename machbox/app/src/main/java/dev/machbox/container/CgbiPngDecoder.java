// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Clean-room decoder for Apple "CgBI" crushed PNG icons inside .ipa archives.
 */
public final class CgbiPngDecoder {
    private static final byte[] PNG_SIG = {
            (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private CgbiPngDecoder() { }

    public static boolean isPng(byte[] data) {
        if (data == null || data.length < 8) return false;
        for (int i = 0; i < 8; i++) if (data[i] != PNG_SIG[i]) return false;
        return true;
    }

    public static boolean isCgbiPng(byte[] data) {
        if (!isPng(data) || data.length < 20) return false;
        return data[12] == 'C' && data[13] == 'g' && data[14] == 'B' && data[15] == 'I';
    }

    public static byte[] normalize(byte[] data) throws IOException {
        if (!isPng(data)) throw new IOException("Not a PNG image");
        if (!isCgbiPng(data)) return data;

        int pos = 8;
        byte[] ihdr = null;
        ByteArrayOutputStream rawIdat = new ByteArrayOutputStream();
        List<Chunk> extraChunks = new ArrayList<>();

        while (pos + 12 <= data.length) {
            int length = readIntBE(data, pos);
            String type = new String(data, pos + 4, 4, StandardCharsets.US_ASCII);
            if (length < 0 || pos + 12L + length > data.length) {
                throw new IOException("Truncated PNG chunk: " + type);
            }
            int payloadStart = pos + 8;
            if ("CgBI".equals(type)) {
                // strip
            } else if ("IHDR".equals(type)) {
                if (length != 13) throw new IOException("Invalid IHDR length: " + length);
                ihdr = new byte[13];
                System.arraycopy(data, payloadStart, ihdr, 0, 13);
            } else if ("IDAT".equals(type)) {
                rawIdat.write(data, payloadStart, length);
            } else if ("IEND".equals(type)) {
                break;
            } else if ("pHYs".equals(type) || "sRGB".equals(type) || "gAMA".equals(type)) {
                byte[] copy = new byte[length];
                System.arraycopy(data, payloadStart, copy, 0, length);
                extraChunks.add(new Chunk(type, copy));
            }
            pos += 12 + length;
        }

        if (ihdr == null) throw new IOException("CgBI PNG missing IHDR");
        int width = readIntBE(ihdr, 0);
        int height = readIntBE(ihdr, 4);
        int bitDepth = ihdr[8] & 0xFF;
        int colorType = ihdr[9] & 0xFF;
        int interlace = ihdr[12] & 0xFF;
        if (width <= 0 || height <= 0 || width > 8192 || height > 8192) {
            throw new IOException("Invalid PNG dimensions: " + width + "x" + height);
        }
        if (bitDepth != 8 || (colorType != 6 && colorType != 2) || interlace != 0) {
            throw new IOException("Unsupported CgBI format");
        }

        int bpp = (colorType == 6) ? 4 : 3;
        int rowBytes = width * bpp;
        int expectedLen = height * (1 + rowBytes);
        byte[] inflated = inflateRaw(rawIdat.toByteArray(), expectedLen);
        if (inflated.length < expectedLen) throw new IOException("Decompressed CgBI scanlines too short");

        byte[] prevRow = new byte[rowBytes];
        byte[] curRow = new byte[rowBytes];
        byte[] outScanlines = new byte[expectedLen];

        for (int y = 0; y < height; y++) {
            int inRowOff = y * (1 + rowBytes);
            int filter = inflated[inRowOff] & 0xFF;
            reconstructRow(filter, inflated, inRowOff + 1, prevRow, curRow, bpp);
            int outRowOff = y * (1 + rowBytes);
            outScanlines[outRowOff] = 0;
            if (bpp == 4) {
                for (int x = 0; x < rowBytes; x += 4) {
                    int b = curRow[x] & 0xFF;
                    int g = curRow[x + 1] & 0xFF;
                    int r = curRow[x + 2] & 0xFF;
                    int a = curRow[x + 3] & 0xFF;
                    if (a == 0) {
                        r = 0; g = 0; b = 0;
                    } else if (a < 255) {
                        r = Math.min(255, (r * 255 + (a / 2)) / a);
                        g = Math.min(255, (g * 255 + (a / 2)) / a);
                        b = Math.min(255, (b * 255 + (a / 2)) / a);
                    }
                    outScanlines[outRowOff + 1 + x] = (byte) r;
                    outScanlines[outRowOff + 1 + x + 1] = (byte) g;
                    outScanlines[outRowOff + 1 + x + 2] = (byte) b;
                    outScanlines[outRowOff + 1 + x + 3] = (byte) a;
                }
            } else {
                for (int x = 0; x < rowBytes; x += 3) {
                    outScanlines[outRowOff + 1 + x] = curRow[x + 2];
                    outScanlines[outRowOff + 1 + x + 1] = curRow[x + 1];
                    outScanlines[outRowOff + 1 + x + 2] = curRow[x];
                }
            }
            byte[] tmp = prevRow;
            prevRow = curRow;
            curRow = tmp;
        }

        byte[] standardIdat = deflateZlib(outScanlines);
        ByteArrayOutputStream out = new ByteArrayOutputStream(standardIdat.length + 128);
        out.write(PNG_SIG);
        writeChunk(out, "IHDR", ihdr);
        for (Chunk c : extraChunks) writeChunk(out, c.type, c.payload);
        writeChunk(out, "IDAT", standardIdat);
        writeChunk(out, "IEND", new byte[0]);
        return out.toByteArray();
    }

    private static void reconstructRow(int filter, byte[] src, int srcOff,
                                       byte[] prev, byte[] cur, int bpp) throws IOException {
        int len = cur.length;
        switch (filter) {
            case 0: System.arraycopy(src, srcOff, cur, 0, len); break;
            case 1:
                for (int i = 0; i < len; i++) {
                    int left = i >= bpp ? (cur[i - bpp] & 0xFF) : 0;
                    cur[i] = (byte) ((src[srcOff + i] & 0xFF) + left);
                }
                break;
            case 2:
                for (int i = 0; i < len; i++) {
                    cur[i] = (byte) ((src[srcOff + i] & 0xFF) + (prev[i] & 0xFF));
                }
                break;
            case 3:
                for (int i = 0; i < len; i++) {
                    int left = i >= bpp ? (cur[i - bpp] & 0xFF) : 0;
                    int up = prev[i] & 0xFF;
                    cur[i] = (byte) ((src[srcOff + i] & 0xFF) + ((left + up) >>> 1));
                }
                break;
            case 4:
                for (int i = 0; i < len; i++) {
                    int a = i >= bpp ? (cur[i - bpp] & 0xFF) : 0;
                    int b = prev[i] & 0xFF;
                    int c = i >= bpp ? (prev[i - bpp] & 0xFF) : 0;
                    cur[i] = (byte) ((src[srcOff + i] & 0xFF) + paeth(a, b, c));
                }
                break;
            default:
                throw new IOException("Unsupported PNG filter type: " + filter);
        }
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a);
        int pb = Math.abs(p - b);
        int pc = Math.abs(p - c);
        if (pa <= pb && pa <= pc) return a;
        return pb <= pc ? b : c;
    }

    private static byte[] inflateRaw(byte[] compressed, int hintSize) throws IOException {
        Inflater inflater = new Inflater(true);
        try {
            inflater.setInput(compressed);
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, hintSize));
            byte[] buf = new byte[8192];
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n > 0) out.write(buf, 0, n);
                else if (inflater.needsInput() || inflater.needsDictionary()) break;
            }
            return out.toByteArray();
        } catch (DataFormatException e) {
            throw new IOException("Raw inflate failed on CgBI IDAT: " + e.getMessage(), e);
        } finally {
            inflater.end();
        }
    }

    private static byte[] deflateZlib(byte[] raw) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, false);
        try {
            deflater.setInput(raw);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(128, raw.length / 2));
            byte[] buf = new byte[8192];
            while (!deflater.finished()) {
                int n = deflater.deflate(buf);
                if (n > 0) out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    static void writeChunk(ByteArrayOutputStream out, String type, byte[] payload) throws IOException {
        byte[] typeBytes = type.getBytes(StandardCharsets.US_ASCII);
        out.write(intToBE(payload.length));
        out.write(typeBytes);
        out.write(payload);
        CRC32 crc = new CRC32();
        crc.update(typeBytes);
        crc.update(payload);
        out.write(intToBE((int) crc.getValue()));
    }

    private static int readIntBE(byte[] data, int off) {
        return ((data[off] & 0xFF) << 24)
                | ((data[off + 1] & 0xFF) << 16)
                | ((data[off + 2] & 0xFF) << 8)
                | (data[off + 3] & 0xFF);
    }

    private static byte[] intToBE(int v) {
        return ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(v).array();
    }

    private static final class Chunk {
        final String type;
        final byte[] payload;
        Chunk(String type, byte[] payload) { this.type = type; this.payload = payload; }
    }
}
