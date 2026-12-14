// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Clean-room SAF .ipa importer:
 *  - Extracts Payload/<App>.app safely (with Zip Slip protection)
 *  - Parses Info.plist (XML or bplist00)
 *  - Inspects Mach-O executable (arm64 + FairPlay cryptid check)
 *  - Extracts & normalizes Apple CgBI PNG app icon into icon.png
 */
final class IpaImporter {
    private static final long MAX_EXTRACT_BYTES = 4L * 1024L * 1024L * 1024L;

    private IpaImporter() { }

    static ContainerRecord importFromUri(Context context, ContainerStore store, Uri uri) throws IOException {
        String id = "mb-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        File containerDir = new File(store.containersRoot(), id);
        File payloadDir = new File(containerDir, "Payload");
        File dataDir = new File(containerDir, "data");
        if (!payloadDir.mkdirs() || !dataDir.mkdirs()) {
            ContainerStore.deleteTree(containerDir);
            throw new IOException("Не удалось создать директорию контейнера");
        }

        boolean ok = false;
        try {
            extractIpa(context, uri, containerDir);
            File appBundle = findAppBundle(payloadDir);
            if (appBundle == null) {
                throw new IOException("В архиве .ipa не найдена папка Payload/*.app");
            }

            File infoPlistFile = new File(appBundle, "Info.plist");
            if (!infoPlistFile.isFile()) {
                throw new IOException("В пакете " + appBundle.getName() + " отсутствует Info.plist");
            }
            Map<String, Object> info = BinaryPlistParser.parseDict(Files.readAllBytes(infoPlistFile.toPath()));

            String bundleId = firstNonEmpty(
                    BinaryPlistParser.getString(info, "CFBundleIdentifier"),
                    "unknown." + id);
            String displayName = firstNonEmpty(
                    BinaryPlistParser.getString(info, "CFBundleDisplayName"),
                    BinaryPlistParser.getString(info, "CFBundleName"),
                    stripAppSuffix(appBundle.getName()));
            String version = firstNonEmpty(
                    BinaryPlistParser.getString(info, "CFBundleShortVersionString"),
                    BinaryPlistParser.getString(info, "CFBundleVersion"),
                    "1.0");
            String executableName = firstNonEmpty(
                    BinaryPlistParser.getString(info, "CFBundleExecutable"),
                    stripAppSuffix(appBundle.getName()));

            File execFile = new File(appBundle, executableName);
            if (!execFile.isFile()) {
                throw new IOException("Исполняемый файл " + executableName + " не найден в " + appBundle.getName());
            }
            execFile.setExecutable(true, false);

            MachOInspector.Result machO = MachOInspector.inspect(execFile);
            if (!machO.validMachO) {
                throw new IOException("Файл " + executableName + " не является корректным Mach-O: " + machO.summary);
            }

            ContainerRecord record = new ContainerRecord();
            record.id = id;
            record.displayName = displayName;
            record.bundleId = bundleId;
            record.version = version;
            record.executableName = executableName;
            record.appBundleDirName = appBundle.getName();
            record.encrypted = machO.encrypted;
            record.cryptId = machO.cryptId;
            record.arm64 = machO.arm64;
            record.machOSummary = machO.summary;
            record.minOsVersion = firstNonEmpty(
                    machO.minOsVersion,
                    BinaryPlistParser.getString(info, "MinimumOSVersion"),
                    "");
            record.importedAtMs = System.currentTimeMillis();
            record.config = ContainerConfig.defaults();

            extractBestIcon(appBundle, info, record.iconFile(store.containersRoot()));

            store.upsert(record);
            ok = true;
            return record;
        } finally {
            if (!ok) {
                ContainerStore.deleteTree(containerDir);
            }
        }
    }

    private static void extractIpa(Context context, Uri uri, File containerDir) throws IOException {
        String canonicalBase = containerDir.getCanonicalPath() + File.separator;
        long totalBytes = 0;
        byte[] buf = new byte[64 * 1024];

        try (InputStream rawIn = context.getContentResolver().openInputStream(uri)) {
            if (rawIn == null) {
                throw new IOException("Не удалось открыть выбранный .ipa файл");
            }
            try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    String name = entry.getName();
                    if (name == null || !name.startsWith("Payload/")) {
                        zis.closeEntry();
                        continue;
                    }
                    File outFile = new File(containerDir, name);
                    String canonicalOut = outFile.getCanonicalPath();
                    if (!canonicalOut.startsWith(canonicalBase)) {
                        throw new IOException("Обнаружен небезопасный путь в архиве: " + name);
                    }
                    if (entry.isDirectory()) {
                        outFile.mkdirs();
                    } else {
                        File parent = outFile.getParentFile();
                        if (parent != null) parent.mkdirs();
                        try (FileOutputStream fos = new FileOutputStream(outFile)) {
                            int n;
                            while ((n = zis.read(buf)) > 0) {
                                totalBytes += n;
                                if (totalBytes > MAX_EXTRACT_BYTES) {
                                    throw new IOException("Размер распакованного .ipa превышает 4 ГБ");
                                }
                                fos.write(buf, 0, n);
                            }
                        }
                    }
                    zis.closeEntry();
                }
            }
        }
    }

    private static File findAppBundle(File payloadDir) {
        File[] children = payloadDir.listFiles();
        if (children == null) return null;
        for (File f : children) {
            if (f.isDirectory() && f.getName().toLowerCase(Locale.US).endsWith(".app")) {
                return f;
            }
        }
        return null;
    }

    private static void extractBestIcon(File appBundle, Map<String, Object> info, File dstIcon) {
        Set<String> prefixes = new LinkedHashSet<>();
        collectIconNames(info, "CFBundleIcons", prefixes);
        collectIconNames(info, "CFBundleIcons~ipad", prefixes);
        for (String name : BinaryPlistParser.getStringList(info, "CFBundleIconFiles")) {
            if (!name.isEmpty()) prefixes.add(name);
        }
        String single = BinaryPlistParser.getString(info, "CFBundleIconFile");
        if (single != null && !single.isEmpty()) prefixes.add(single);
        prefixes.add("AppIcon");
        prefixes.add("Icon");

        List<File> candidates = new ArrayList<>();
        Set<String> cleanPrefixes = new LinkedHashSet<>();
        for (String p : prefixes) {
            if (p == null) continue;
            String trimmed = p.trim();
            if (trimmed.isEmpty()) continue;
            // Support direct relative paths inside the .app bundle (e.g. "Icons/AppIcon.png")
            File direct = new File(appBundle, trimmed);
            if (direct.isFile() && direct.getName().toLowerCase(Locale.US).endsWith(".png")) {
                candidates.add(direct);
            }
            String lower = trimmed.toLowerCase(Locale.US);
            if (lower.endsWith(".png")) {
                trimmed = trimmed.substring(0, trimmed.length() - 4);
            }
            int slash = trimmed.lastIndexOf('/');
            if (slash >= 0 && slash + 1 < trimmed.length()) {
                trimmed = trimmed.substring(slash + 1);
            }
            if (!trimmed.isEmpty()) cleanPrefixes.add(trimmed);
        }

        File[] files = appBundle.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile()) continue;
                String name = f.getName();
                if (!name.toLowerCase(Locale.US).endsWith(".png")) continue;
                for (String p : cleanPrefixes) {
                    if (name.startsWith(p) && !candidates.contains(f)) {
                        candidates.add(f);
                        break;
                    }
                }
            }
        }
        if (candidates.isEmpty()) return;

        candidates.sort(Comparator
                .comparingInt((File f) -> scoreIconName(f.getName()))
                .thenComparingLong(File::length)
                .reversed());

        for (File candidate : candidates) {
            try {
                byte[] raw = Files.readAllBytes(candidate.toPath());
                if (!CgbiPngDecoder.isPng(raw)) continue;
                byte[] normalized = CgbiPngDecoder.normalize(raw);
                Files.write(dstIcon.toPath(), normalized);
                return;
            } catch (IOException ignored) { }
        }
    }

    private static void collectIconNames(Map<String, Object> info, String rootKey, Set<String> out) {
        Map<String, Object> icons = BinaryPlistParser.getMap(info, rootKey);
        if (icons == null) return;
        Map<String, Object> primary = BinaryPlistParser.getMap(icons, "CFBundlePrimaryIcon");
        if (primary == null) return;
        for (String s : BinaryPlistParser.getStringList(primary, "CFBundleIconFiles")) {
            if (!s.isEmpty()) out.add(s);
        }
        String iconName = BinaryPlistParser.getString(primary, "CFBundleIconName");
        if (iconName != null && !iconName.isEmpty()) out.add(iconName);
    }

    private static int scoreIconName(String name) {
        String lower = name.toLowerCase(Locale.US);
        int score = 0;
        if (lower.contains("@3x")) score += 300;
        else if (lower.contains("@2x")) score += 200;
        if (lower.contains("60x60") || lower.contains("76x76") || lower.contains("83.5")) score += 100;
        if (lower.contains("120") || lower.contains("180")) score += 150;
        return score;
    }

    private static String stripAppSuffix(String name) {
        if (name != null && name.toLowerCase(Locale.US).endsWith(".app")) {
            return name.substring(0, name.length() - 4);
        }
        return name != null ? name : "App";
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
