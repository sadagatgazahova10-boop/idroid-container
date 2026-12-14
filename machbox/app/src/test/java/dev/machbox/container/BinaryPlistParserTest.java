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
import static org.junit.Assert.assertNotNull;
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
    public void parsesCraftedBinaryPlist00WithNestedIconDictionary() throws Exception {
        byte[] bplist = buildSampleBinaryPlist();
        assertTrue(BinaryPlistParser.isBinaryPlist(bplist));
        Map<String, Object> dict = BinaryPlistParser.parseDict(bplist);
        assertEquals("dev.machbox.sample", BinaryPlistParser.getString(dict, "CFBundleIdentifier"));
        assertEquals("Мачбокс", BinaryPlistParser.getString(dict, "CFBundleDisplayName"));
        assertEquals(42L, dict.get("BuildNumber"));
        assertEquals(Boolean.TRUE, dict.get("Enabled"));

        Map<String, Object> icons = BinaryPlistParser.getMap(dict, "CFBundleIcons");
        assertNotNull(icons);
        Map<String, Object> primary = BinaryPlistParser.getMap(icons, "CFBundlePrimaryIcon");
        assertNotNull(primary);
        List<String> iconFiles = BinaryPlistParser.getStringList(primary, "CFBundleIconFiles");
        assertEquals(1, iconFiles.size());
        assertEquals("AppIcon60x60", iconFiles.get(0));
    }

    /**
     * Builds a valid bplist00 Info.plist dictionary with 15 objects including nested
     * CFBundleIcons -> CFBundlePrimaryIcon -> CFBundleIconFiles -> ["AppIcon60x60"].
     */
    private static byte[] buildSampleBinaryPlist() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("bplist00".getBytes(StandardCharsets.US_ASCII));

        int[] offsets = new int[16];

        // obj 0: root dict(5 entries): keys [1,3,5,7,9], vals [2,4,6,8,10]
        offsets[0] = out.size();
        out.write(0xD5);
        out.write(new byte[]{1, 3, 5, 7, 9, 2, 4, 6, 8, 10});

        offsets[1] = out.size();
        writeAscii(out, "CFBundleIdentifier");

        offsets[2] = out.size();
        writeAscii(out, "dev.machbox.sample");

        offsets[3] = out.size();
        writeAscii(out, "CFBundleDisplayName");

        offsets[4] = out.size();
        String ru = "Мачбокс";
        out.write(0x60 | ru.length());
        out.write(ru.getBytes(StandardCharsets.UTF_16BE));

        offsets[5] = out.size();
        writeAscii(out, "BuildNumber");

        offsets[6] = out.size();
        out.write(0x10);
        out.write(42);

        offsets[7] = out.size();
        writeAscii(out, "Enabled");

        offsets[8] = out.size();
        out.write(0x09);

        offsets[9] = out.size();
        writeAscii(out, "CFBundleIcons");

        offsets[10] = out.size();
        out.write(0xD1);
        out.write(new byte[]{11, 12});

        offsets[11] = out.size();
        writeAscii(out, "CFBundlePrimaryIcon");

        offsets[12] = out.size();
        out.write(0xD1);
        out.write(new byte[]{13, 14});

        offsets[13] = out.size();
        writeAscii(out, "CFBundleIconFiles");

        // obj 14: array(1 item) -> ref 15
        offsets[14] = out.size();
        out.write(0xA1);
        out.write(15);

        // obj 15: "AppIcon60x60"
        offsets[15] = out.size();
        writeAscii(out, "AppIcon60x60");

        // Offset table (2-byte offsets so any size > 255 works cleanly)
        int offsetTableOffset = out.size();
        for (int off : offsets) {
            out.write((off >>> 8) & 0xFF);
            out.write(off & 0xFF);
        }

        // 32-byte trailer
        out.write(new byte[6]); // unused
        out.write(2);           // offsetIntSize = 2
        out.write(1);           // objectRefSize = 1
        out.write(BinaryPlistParser.intToBigEndian(16, 8));                // numObjects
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
            out.write(0x10);
            out.write(b.length);
        }
        out.write(b);
    }
}
