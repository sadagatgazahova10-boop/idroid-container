// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class BinaryPlistParserTest {

    @Test
    public void parsesXmlInfoPlist() throws Exception {
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!DOCTYPE plist PUBLIC \"-//Apple//DTD PLIST 1.0//EN\" "
                + "\"http://www.apple.com/DTDs/PropertyList-1.0.dtd\">\n"
                + "<plist version=\"1.0\"><dict>\n"
                + "  <key>CFBundleDisplayName</key><string>DemoApp</string>\n"
                + "  <key>CFBundleIdentifier</key><string>com.example.demo</string>\n"
                + "  <key>CFBundleExecutable</key><string>DemoBin</string>\n"
                + "  <key>CFBundleShortVersionString</key><string>2.1.0</string>\n"
                + "  <key>LSRequiresIPhoneOS</key><true/>\n"
                + "  <key>CFBundleIconFiles</key><array><string>AppIcon60x60</string></array>\n"
                + "</dict></plist>";
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        assertFalse(BinaryPlistParser.isBinaryPlist(bytes));
        Map<String, Object> dict = BinaryPlistParser.parseDict(bytes);
        assertEquals("DemoApp", BinaryPlistParser.getString(dict, "CFBundleDisplayName"));
        assertEquals("com.example.demo", BinaryPlistParser.getString(dict, "CFBundleIdentifier"));
        assertEquals("DemoBin", BinaryPlistParser.getString(dict, "CFBundleExecutable"));
        assertEquals(Boolean.TRUE, dict.get("LSRequiresIPhoneOS"));
        List<String> icons = BinaryPlistParser.getStringList(dict, "CFBundleIconFiles");
        assertEquals(1, icons.size());
        assertEquals("AppIcon60x60", icons.get(0));
    }

    @Test
    public void parsesCraftedBinaryPlist00() throws Exception {
        byte[] bplist = buildSampleBinaryPlist();
        assertTrue(BinaryPlistParser.isBinaryPlist(bplist));
        Map<String, Object> dict = BinaryPlistParser.parseDict(bplist);
        assertEquals("dev.machbox.sample", BinaryPlistParser.getString(dict, "CFBundleIdentifier"));
        assertEquals("Мачбокс", BinaryPlistParser.getString(dict, "CFBundleDisplayName"));
        assertEquals(42L, dict.get("BuildNumber"));
        assertEquals(Boolean.TRUE, dict.get("Enabled"));
    }

    /**
     * Builds a valid minimal bplist00 dictionary with 9 objects:
     * 0: dict(4 entries) -> keys [1,3,5,7], vals [2,4,6,8]
     * 1: ASCII "CFBundleIdentifier" (len 18 -> extended length!)
     * 2: ASCII "dev.machbox.sample" (len 18 -> extended length!)
     * 3: ASCII "CFBundleDisplayName" (len 19)
     * 4: UTF-16BE "Мачбокс" (7 chars)
     * 5: ASCII "BuildNumber" (11 chars)
     * 6: int 42
     * 7: ASCII "Enabled" (7 chars)
     * 8: bool true
     */
    private static byte[] buildSampleBinaryPlist() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));

        int[] offsets = new int[9];

        // obj 0: dict with 4 entries (marker 0xD4), 1-byte refs
        offsets[0] = out.size();
        out.write(0xD4);
        out.write(new byte[]{1, 3, 5, 7, 2, 4, 6, 8});

        // obj 1: ASCII "CFBundleIdentifier"
        offsets[1] = out.size();
        writeAscii(out, "CFBundleIdentifier");

        // obj 2: ASCII "dev.machbox.sample"
        offsets[2] = out.size();
        writeAscii(out, "dev.machbox.sample");

        // obj 3: ASCII "CFBundleDisplayName"
        offsets[3] = out.size();
        writeAscii(out, "CFBundleDisplayName");

        // obj 4: UTF-16BE "Мачбокс" (7 UTF-16 code units -> 0x67)
        offsets[4] = out.size();
        String ru = "Мачбокс";
        out.write(0x60 | ru.length());
        out.write(ru.getBytes(StandardCharsets.UTF_16BE));

        // obj 5: ASCII "BuildNumber"
        offsets[5] = out.size();
        writeAscii(out, "BuildNumber");

        // obj 6: 1-byte int 42 (0x10, 42)
        offsets[6] = out.size();
        out.write(0x10);
        out.write(42);

        // obj 7: ASCII "Enabled"
        offsets[7] = out.size();
        writeAscii(out, "Enabled");

        // obj 8: true (0x09)
        offsets[8] = out.size();
        out.write(0x09);

        // Offset table (1-byte offsets since total < 255)
        int offsetTableOffset = out.size();
        for (int off : offsets) {
            out.write(off & 0xFF);
        }

        // 32-byte trailer
        out.write(new byte[6]); // unused
        out.write(1);           // offsetIntSize = 1
        out.write(1);           // objectRefSize = 1
        out.write(BinaryPlistParser.intToBigEndian(9, 8));                 // numObjects
        out.write(BinaryPlistParser.intToBigEndian(0, 8));                 // topObject
        out.write(BinaryPlistParser.intToBigEndian(offsetTableOffset, 8)); // offsetTableOffset

        return out.toByteArray();
    }

    private static void writeAscii(ByteArrayOutputStream out, String s) throws IOException {
        byte[] b = s.getBytes(StandardCharsets.US_ASCII);
        if (b.length < 15) {
            out.write(0x50 | b.length);
        } else {
            out.write(0x5F);
            out.write(0x10); // 1-byte length int
            out.write(b.length);
        }
        out.write(b);
    }
}
