// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Clean-room parser for Apple Property Lists in both binary ("bplist00") and XML formats.
 */
public final class BinaryPlistParser {
    private static final byte[] MAGIC = "bplist00".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_DEPTH = 64;

    private BinaryPlistParser() { }

    public static boolean isBinaryPlist(byte[] data) {
        if (data == null || data.length < 8) return false;
        for (int i = 0; i < MAGIC.length; i++) {
            if (data[i] != MAGIC[i]) return false;
        }
        return true;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseDict(byte[] data) throws IOException {
        Object root = parse(data);
        if (root instanceof Map<?, ?>) {
            return (Map<String, Object>) root;
        }
        throw new IOException("Plist root is not a dictionary");
    }

    public static Object parse(byte[] data) throws IOException {
        if (data == null || data.length == 0) {
            throw new IOException("Empty plist data");
        }
        if (isBinaryPlist(data)) {
            return parseBinary(data);
        }
        return parseXml(data);
    }

    public static String getString(Map<String, Object> dict, String key) {
        if (dict == null) return null;
        Object v = dict.get(key);
        return v instanceof String ? (String) v : null;
    }

    @SuppressWarnings("unchecked")
    public static List<String> getStringList(Map<String, Object> dict, String key) {
        if (dict == null) return Collections.emptyList();
        Object v = dict.get(key);
        if (!(v instanceof List<?>)) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (Object item : (List<Object>) v) {
            if (item instanceof String) out.add((String) item);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> getMap(Map<String, Object> dict, String key) {
        if (dict == null) return null;
        Object v = dict.get(key);
        return v instanceof Map<?, ?> ? (Map<String, Object>) v : null;
    }

    private static Object parseBinary(byte[] data) throws IOException {
        if (data.length < 40) {
            throw new IOException("Truncated bplist00: " + data.length + " bytes");
        }
        int trailer = data.length - 32;
        int offsetIntSize = data[trailer + 6] & 0xFF;
        int objectRefSize = data[trailer + 7] & 0xFF;
        long numObjects = readBigEndianLong(data, trailer + 8, 8);
        long topObject = readBigEndianLong(data, trailer + 16, 8);
        long offsetTableOffset = readBigEndianLong(data, trailer + 24, 8);

        if (offsetIntSize < 1 || offsetIntSize > 8 || objectRefSize < 1 || objectRefSize > 8) {
            throw new IOException("Invalid bplist00 trailer sizes");
        }
        if (numObjects <= 0 || numObjects > 1_000_000L || topObject < 0 || topObject >= numObjects) {
            throw new IOException("Invalid bplist00 object counts");
        }
        long offsetTableBytes = numObjects * offsetIntSize;
        if (offsetTableOffset < 8 || offsetTableOffset + offsetTableBytes > trailer) {
            throw new IOException("bplist00 offset table out of bounds");
        }

        int count = (int) numObjects;
        int[] offsets = new int[count];
        int pos = (int) offsetTableOffset;
        for (int i = 0; i < count; i++) {
            long off = readBigEndianLong(data, pos + i * offsetIntSize, offsetIntSize);
            if (off < 8 || off >= offsetTableOffset) {
                throw new IOException("bplist00 object offset out of bounds: " + off);
            }
            offsets[i] = (int) off;
        }

        BinaryReader reader = new BinaryReader(data, offsets, objectRefSize, (int) offsetTableOffset);
        return reader.readObject((int) topObject, 0);
    }

    private static final class BinaryReader {
        private final byte[] data;
        private final int[] offsets;
        private final int refSize;
        private final int limit;

        BinaryReader(byte[] data, int[] offsets, int refSize, int limit) {
            this.data = data;
            this.offsets = offsets;
            this.refSize = refSize;
            this.limit = limit;
        }

        Object readObject(int objIndex, int depth) throws IOException {
            if (depth > MAX_DEPTH) throw new IOException("bplist00 nesting depth exceeded");
            if (objIndex < 0 || objIndex >= offsets.length) {
                throw new IOException("bplist00 invalid object ref: " + objIndex);
            }
            int pos = offsets[objIndex];
            ensure(pos, 1);
            int marker = data[pos] & 0xFF;
            int type = (marker >> 4) & 0x0F;
            int info = marker & 0x0F;

            switch (type) {
                case 0x0:
                    if (info == 0x8) return Boolean.FALSE;
                    if (info == 0x9) return Boolean.TRUE;
                    return null;
                case 0x1: {
                    int byteCount = 1 << info;
                    if (byteCount > 16) throw new IOException("Unsupported int width: " + byteCount);
                    ensure(pos + 1, byteCount);
                    if (byteCount == 16) return readBigEndianLong(data, pos + 9, 8);
                    return readBigEndianLong(data, pos + 1, byteCount);
                }
                case 0x2: {
                    int byteCount = 1 << info;
                    ensure(pos + 1, byteCount);
                    if (byteCount == 4) return (double) Float.intBitsToFloat((int) readBigEndianLong(data, pos + 1, 4));
                    if (byteCount == 8) return Double.longBitsToDouble(readBigEndianLong(data, pos + 1, 8));
                    throw new IOException("Unsupported real width: " + byteCount);
                }
                case 0x3:
                    ensure(pos + 1, 8);
                    return Double.longBitsToDouble(readBigEndianLong(data, pos + 1, 8));
                case 0x4: {
                    LengthResult len = readLength(pos, info);
                    ensure(len.nextPos, len.length);
                    byte[] out = new byte[len.length];
                    System.arraycopy(data, len.nextPos, out, 0, len.length);
                    return out;
                }
                case 0x5: {
                    LengthResult len = readLength(pos, info);
                    ensure(len.nextPos, len.length);
                    return new String(data, len.nextPos, len.length, StandardCharsets.US_ASCII);
                }
                case 0x6: {
                    LengthResult len = readLength(pos, info);
                    int byteLen = len.length * 2;
                    ensure(len.nextPos, byteLen);
                    return new String(data, len.nextPos, byteLen, StandardCharsets.UTF_16BE);
                }
                case 0x8: {
                    int byteCount = info + 1;
                    ensure(pos + 1, byteCount);
                    return readBigEndianLong(data, pos + 1, byteCount);
                }
                case 0xA: {
                    LengthResult len = readLength(pos, info);
                    int count = len.length;
                    ensure(len.nextPos, count * refSize);
                    List<Object> list = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        int ref = (int) readBigEndianLong(data, len.nextPos + i * refSize, refSize);
                        list.add(readObject(ref, depth + 1));
                    }
                    return list;
                }
                case 0xD: {
                    LengthResult len = readLength(pos, info);
                    int count = len.length;
                    ensure(len.nextPos, count * refSize * 2);
                    Map<String, Object> map = new LinkedHashMap<>(count);
                    int keysPos = len.nextPos;
                    int valsPos = keysPos + count * refSize;
                    for (int i = 0; i < count; i++) {
                        int keyRef = (int) readBigEndianLong(data, keysPos + i * refSize, refSize);
                        int valRef = (int) readBigEndianLong(data, valsPos + i * refSize, refSize);
                        Object k = readObject(keyRef, depth + 1);
                        Object v = readObject(valRef, depth + 1);
                        if (k != null) map.put(String.valueOf(k), v);
                    }
                    return map;
                }
                default:
                    throw new IOException("Unsupported bplist00 marker: 0x" + Integer.toHexString(marker));
            }
        }

        private LengthResult readLength(int markerPos, int info) throws IOException {
            if (info != 0x0F) return new LengthResult(info, markerPos + 1);
            ensure(markerPos + 1, 1);
            int intMarker = data[markerPos + 1] & 0xFF;
            if ((intMarker & 0xF0) != 0x10) {
                throw new IOException("Expected bplist00 length integer, got 0x" + Integer.toHexString(intMarker));
            }
            int byteCount = 1 << (intMarker & 0x0F);
            if (byteCount > 8) throw new IOException("Unsupported length int width: " + byteCount);
            ensure(markerPos + 2, byteCount);
            long length = readBigEndianLong(data, markerPos + 2, byteCount);
            if (length < 0 || length > Integer.MAX_VALUE / 4) {
                throw new IOException("Invalid bplist00 length: " + length);
            }
            return new LengthResult((int) length, markerPos + 2 + byteCount);
        }

        private void ensure(int start, int length) throws IOException {
            if (start < 0 || length < 0 || (long) start + length > limit) {
                throw new IOException("bplist00 out of bounds at " + start + " len=" + length);
            }
        }
    }

    private static final class LengthResult {
        final int length;
        final int nextPos;

        LengthResult(int length, int nextPos) {
            this.length = length;
            this.nextPos = nextPos;
        }
    }

    private static long readBigEndianLong(byte[] data, int offset, int length) {
        long value = 0;
        for (int i = 0; i < length; i++) {
            value = (value << 8) | (data[offset + i] & 0xFFL);
        }
        return value;
    }

    private static Object parseXml(byte[] data) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setValidating(false);
            factory.setExpandEntityReferences(false);
            try {
                factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
                factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
                factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            } catch (Exception ignored) { }
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
            Document doc = builder.parse(new ByteArrayInputStream(data));
            Element root = doc.getDocumentElement();
            if (root == null) throw new IOException("Empty XML plist");
            if ("plist".equals(root.getTagName())) {
                Element first = firstChildElement(root);
                if (first == null) return Collections.emptyMap();
                return parseXmlNode(first, 0);
            }
            return parseXmlNode(root, 0);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Failed to parse XML plist: " + e.getMessage(), e);
        }
    }

    private static Object parseXmlNode(Element el, int depth) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("XML plist nesting depth exceeded");
        switch (el.getTagName()) {
            case "dict": {
                Map<String, Object> map = new LinkedHashMap<>();
                String currentKey = null;
                NodeList children = el.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node n = children.item(i);
                    if (!(n instanceof Element)) continue;
                    Element child = (Element) n;
                    if ("key".equals(child.getTagName())) {
                        currentKey = child.getTextContent();
                    } else if (currentKey != null) {
                        map.put(currentKey, parseXmlNode(child, depth + 1));
                        currentKey = null;
                    }
                }
                return map;
            }
            case "array": {
                List<Object> list = new ArrayList<>();
                NodeList children = el.getChildNodes();
                for (int i = 0; i < children.getLength(); i++) {
                    Node n = children.item(i);
                    if (n instanceof Element) list.add(parseXmlNode((Element) n, depth + 1));
                }
                return list;
            }
            case "string":
            case "date":
                return el.getTextContent();
            case "integer":
                try { return Long.parseLong(el.getTextContent().trim()); }
                catch (NumberFormatException e) { return el.getTextContent().trim(); }
            case "real":
                try { return Double.parseDouble(el.getTextContent().trim()); }
                catch (NumberFormatException e) { return el.getTextContent().trim(); }
            case "true":
                return Boolean.TRUE;
            case "false":
                return Boolean.FALSE;
            case "data":
                try { return Base64.getDecoder().decode(el.getTextContent().replaceAll("\\s+", "")); }
                catch (IllegalArgumentException e) { return new byte[0]; }
            default:
                return el.getTextContent();
        }
    }

    private static Element firstChildElement(Element parent) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element) return (Element) n;
        }
        return null;
    }

    static byte[] intToBigEndian(long value, int bytes) {
        byte[] all = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(value).array();
        byte[] out = new byte[bytes];
        System.arraycopy(all, 8 - bytes, out, 0, bytes);
        return out;
    }
}
