// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Manages the shared iOS base runtime (dyld shared cache + minimal system root) under files/runtime/.
 * Supports installing from a local .ipsw (SAF SCM_RIGHTS FD handoff to libfwprep.so) with
 * -minimal (~5-6 GB) and -profile container flags, as well as downloading iPhone14,7 IPSW members.
 */
final class RuntimeManager {
    static final String DEVICE_MODEL = "iPhone14,7";
    static final String IOS_VERSION = "27.2.1 (24B156)";
    static final String IPSW_URL =
            "https://updates.cdn-apple.com/2026FallFCS/c88fcdd7-5c0b-4f57-81f3-42fc081327fc/"
                    + "iPhone14,7_27.2.1_24B156_Restore.ipsw";
    static final String[] IPSW_MEMBERS = {
            "Firmware/all_flash/DeviceTree.d27ap.im4p",
            "141-09773-235.dmg.aea",
            "141-10327-223.dmg.aea"
    };

    interface Callback {
        void onProgress(int percent, String stage, String logLine);
        void onFinished(boolean ok, String message);
    }

    private final Context context;
    private volatile Process activeProcess;
    private volatile boolean cancelled;

    RuntimeManager(Context context) {
        this.context = context.getApplicationContext();
    }

    File runtimeHome() {
        File dir = new File(context.getFilesDir(), "runtime");
        dir.mkdirs();
        return dir;
    }

    File rootDir() {
        return new File(runtimeHome(), "root");
    }

    File firmwareDir() {
        File dir = new File(runtimeHome(), "firmware");
        dir.mkdirs();
        return dir;
    }

    boolean isReady() {
        return new File(rootDir(), "sbin/launchd").isFile();
    }

    boolean isMinimalInstalled() {
        return new File(rootDir(), "System/Library/Caches/idroid/.machbox-minimal").isFile();
    }

    String installedProfile() {
        File marker = new File(rootDir(), "System/Library/Caches/idroid/.machbox-profile");
        if (!marker.isFile()) return "full";
        try {
            return new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "full";
        }
    }

    String statusSummary() {
        if (!isReady()) {
            return "Общая системная база нужна один раз для запуска всех контейнеров. Выберите локальный файл .ipsw или скачайте образ напрямую.";
        }
        String mode = isMinimalInstalled() ? "компактный режим (~5–6 ГБ)" : "полный режим";
        String prof = "container".equals(installedProfile()) ? "контейнерный профиль" : "полный профиль";
        return "iOS " + IOS_VERSION + " (" + DEVICE_MODEL + ") · " + mode + " · " + prof + ".";
    }

    void cancel() {
        cancelled = true;
        Process p = activeProcess;
        if (p != null) p.destroyForcibly();
    }

    void clearRuntime() {
        cancel();
        ContainerStore.deleteTree(rootDir());
        ContainerStore.deleteTree(new File(runtimeHome(), "root.new"));
        ContainerStore.deleteTree(firmwareDir());
    }

    /**
     * Installs shared iOS base from a user-selected local .ipsw via SAF SCM_RIGHTS handoff.
     */
    void installFromLocalIpsw(Uri ipswUri, boolean minimal, Callback cb) {
        cancelled = false;
        File home = runtimeHome();
        File root = rootDir();
        File staging = new File(home, "root.new");
        ContainerStore.deleteTree(staging);

        String libs = context.getApplicationInfo().nativeLibraryDir;
        File fwprep = new File(libs, "libfwprep.so");
        File ikernel = new File(libs, "libikernel.so");
        if (!fwprep.isFile() || !ikernel.isFile()) {
            cb.onFinished(false, "В APK отсутствуют libfwprep.so или libikernel.so");
            return;
        }

        File socketPath = new File(home, "ipsw-" + UUID.randomUUID().toString().substring(0, 12) + ".sock");
        File fwprepLog = new File(home, "fwprep.log");

        try (ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(ipswUri, "r")) {
            if (pfd == null) {
                cb.onFinished(false, "Не удалось открыть локальный .ipsw");
                return;
            }
            try {
                Os.lseek(pfd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
            } catch (android.system.ErrnoException e) {
                cb.onFinished(false, "Выберите локальный файл .ipsw с поддержкой seek");
                return;
            }

            List<String> cmd = new ArrayList<>();
            cmd.add(fwprep.getPath());
            cmd.add("install");
            cmd.add("-firmware");
            cmd.add(firmwareDir().getPath());
            cmd.add("-root");
            cmd.add(staging.getPath());
            cmd.add("-ikernel");
            cmd.add(ikernel.getPath());
            cmd.add("-device");
            cmd.add(DEVICE_MODEL);
            if (minimal) {
                cmd.add("-minimal");
                cmd.add("-profile");
                cmd.add("container");
            } else {
                cmd.add("-profile");
                cmd.add("full");
            }
            cmd.add("-local-ipsw");
            cmd.add("-local-ipsw-socket");
            cmd.add(socketPath.getAbsolutePath());

            cb.onProgress(2, "Запуск fwprep (" + (minimal ? "-minimal -profile container" : "full") + ")…",
                    "cmd: " + String.join(" ", cmd));

            ProcessBuilder pb = new ProcessBuilder(cmd)
                    .directory(home)
                    .redirectError(fwprepLog);
            pb.environment().put("LD_LIBRARY_PATH", libs);
            activeProcess = pb.start();

            sendFirmwareFd(socketPath, pfd);

            boolean finished = false;
            String lastError = null;
            int pct = 5;
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(activeProcess.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.startsWith("step ")) {
                        String step = line.substring(5).trim();
                        if ("system".equals(step)) pct = 15;
                        else if ("cryptex".equals(step)) pct = 50;
                        else if ("cache".equals(step)) pct = 75;
                        else if ("registry".equals(step)) pct = 88;
                        else if ("data".equals(step)) pct = 94;
                        else if ("done".equals(step)) {
                            pct = 100;
                            finished = true;
                        }
                        cb.onProgress(pct, "Этап: " + step, line);
                    } else if (line.startsWith("error ")) {
                        lastError = line.substring(6).trim();
                        cb.onProgress(pct, "Ошибка fwprep", line);
                    } else if (line.startsWith("progress ")) {
                        cb.onProgress(pct, "Распаковка и патч Shared Cache…", line);
                    }
                }
            }
            int rc = activeProcess.waitFor();
            if (cancelled) {
                ContainerStore.deleteTree(staging);
                cb.onFinished(false, "Установка отменена");
                return;
            }
            if (rc != 0 || !finished) {
                ContainerStore.deleteTree(staging);
                String tail = GpuHostRunner.readTail(fwprepLog, 4096);
                cb.onFinished(false, (lastError != null ? lastError : "fwprep завершился с кодом " + rc)
                        + (tail.isEmpty() ? "" : "\n" + tail));
                return;
            }
            if (root.exists()) ContainerStore.deleteTree(root);
            if (!staging.renameTo(root)) {
                cb.onFinished(false, "Не удалось переименовать " + staging.getName() + " в root");
                return;
            }
            cb.onFinished(true, "База iOS успешно установлена (" + (minimal ? "minimal + container" : "full") + ")!");
        } catch (IOException | InterruptedException e) {
            ContainerStore.deleteTree(staging);
            cb.onFinished(false, "Ошибка установки: " + e.getMessage());
        } finally {
            activeProcess = null;
            socketPath.delete();
        }
    }

    /**
     * Downloads the required IPSW members via HTTP Range requests into firmware/ and runs fwprep install.
     */
    void downloadAndInstall(boolean minimal, Callback cb) {
        cancelled = false;
        cb.onProgress(1, "Подключение к Apple CDN (IPSW ZIP central directory)…",
                "GET Range " + IPSW_URL);
        try {
            downloadMembersFromCdn(cb);
            if (cancelled) {
                cb.onFinished(false, "Загрузка отменена");
                return;
            }
            installFromDownloadedMembers(minimal, cb);
        } catch (IOException e) {
            cb.onFinished(false, "Ошибка загрузки IPSW: " + e.getMessage());
        }
    }

    private void downloadMembersFromCdn(Callback cb) throws IOException {
        long fileSize = fetchContentLength(IPSW_URL);
        if (fileSize <= 65536) throw new IOException("Неверный размер IPSW: " + fileSize);

        long tailLen = Math.min(256 * 1024L, fileSize);
        byte[] tail = fetchRange(IPSW_URL, fileSize - tailLen, fileSize - 1);
        long[] cd = locateCentralDirectory(tail, fileSize - tailLen);
        if (cd == null) throw new IOException("Не найден ZIP Central Directory в IPSW");

        byte[] cdBytes = fetchRange(IPSW_URL, cd[0], cd[0] + cd[1] - 1);
        for (int idx = 0; idx < IPSW_MEMBERS.length; idx++) {
            if (cancelled) return;
            String member = IPSW_MEMBERS[idx];
            String baseName = member.substring(member.lastIndexOf('/') + 1);
            File dst = new File(firmwareDir(), baseName);
            long[] loc = findZipMember(cdBytes, member);
            if (loc == null) throw new IOException("В IPSW не найден компонент " + member);
            long localHeaderOff = loc[0];
            long compSize = loc[1];

            if (dst.isFile() && dst.length() == compSize) {
                cb.onProgress(5 + (idx + 1) * 20, "Уже загружен: " + baseName, "cached: " + baseName);
                continue;
            }

            byte[] lfh = fetchRange(IPSW_URL, localHeaderOff, localHeaderOff + 30 - 1);
            ByteBuffer bb = ByteBuffer.wrap(lfh).order(ByteOrder.LITTLE_ENDIAN);
            int nameLen = bb.getShort(26) & 0xFFFF;
            int extraLen = bb.getShort(28) & 0xFFFF;
            long dataStart = localHeaderOff + 30L + nameLen + extraLen;

            cb.onProgress(5 + idx * 20, "Загрузка " + baseName + " (" + (compSize >> 20) + " МиБ)…",
                    "Downloading " + baseName + " (" + compSize + " bytes)");
            streamRangeToFile(IPSW_URL, dataStart, compSize, dst, idx, cb);
        }
    }

    private void installFromDownloadedMembers(boolean minimal, Callback cb) {
        File home = runtimeHome();
        File root = rootDir();
        File staging = new File(home, "root.new");
        ContainerStore.deleteTree(staging);
        String libs = context.getApplicationInfo().nativeLibraryDir;

        List<String> cmd = new ArrayList<>();
        cmd.add(new File(libs, "libfwprep.so").getPath());
        cmd.add("install");
        cmd.add("-firmware");
        cmd.add(firmwareDir().getPath());
        cmd.add("-root");
        cmd.add(staging.getPath());
        cmd.add("-ikernel");
        cmd.add(new File(libs, "libikernel.so").getPath());
        cmd.add("-device");
        cmd.add(DEVICE_MODEL);
        if (minimal) {
            cmd.add("-minimal");
            cmd.add("-profile");
            cmd.add("container");
        } else {
            cmd.add("-profile");
            cmd.add("full");
        }
        File fwprepLog = new File(home, "fwprep.log");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd)
                    .directory(home)
                    .redirectError(fwprepLog);
            pb.environment().put("LD_LIBRARY_PATH", libs);
            activeProcess = pb.start();
            boolean finished = false;
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(activeProcess.getInputStream(), StandardCharsets.UTF_8))) {
                for (String line; (line = r.readLine()) != null; ) {
                    if (line.contains("step done")) finished = true;
                    cb.onProgress(85, "Подготовка root (fwprep)…", line);
                }
            }
            int rc = activeProcess.waitFor();
            if (rc != 0 || !finished) {
                ContainerStore.deleteTree(staging);
                cb.onFinished(false, "fwprep завершился с ошибкой (" + rc + ")\n"
                        + GpuHostRunner.readTail(fwprepLog, 4096));
                return;
            }
            if (root.exists()) ContainerStore.deleteTree(root);
            if (!staging.renameTo(root)) {
                cb.onFinished(false, "Не удалось активировать root");
                return;
            }
            cb.onFinished(true, "Загрузка и установка базы iOS завершены!");
        } catch (IOException | InterruptedException e) {
            ContainerStore.deleteTree(staging);
            cb.onFinished(false, "Ошибка fwprep: " + e.getMessage());
        } finally {
            activeProcess = null;
        }
    }

    /** Switches launchd profile (container vs full) on an already-installed root. */
    void applyLaunchdProfile(String profile) {
        if (!isReady()) return;
        String libs = context.getApplicationInfo().nativeLibraryDir;
        File fwprep = new File(libs, "libfwprep.so");
        if (!fwprep.isFile()) return;
        try {
            Process p = new ProcessBuilder(
                    fwprep.getPath(), "job",
                    "-root", rootDir().getPath(),
                    "-profile", profile)
                    .directory(runtimeHome())
                    .redirectErrorStream(true)
                    .start();
            p.waitFor();
            File marker = new File(rootDir(), "System/Library/Caches/idroid/.machbox-profile");
            File parent = marker.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(marker.toPath(), (profile + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException ignored) { }
    }

    private void sendFirmwareFd(File socketPath, ParcelFileDescriptor pfd)
            throws IOException, InterruptedException {
        long deadline = System.nanoTime() + 15_000_000_000L;
        IOException last = null;
        while (!cancelled && activeProcess != null && activeProcess.isAlive() && System.nanoTime() < deadline) {
            try (LocalSocket socket = new LocalSocket()) {
                try {
                    socket.connect(new LocalSocketAddress(
                            socketPath.getAbsolutePath(), LocalSocketAddress.Namespace.FILESYSTEM));
                } catch (IOException e) {
                    last = e;
                    Thread.sleep(50);
                    continue;
                }
                if (socket.getPeerCredentials().getUid() != android.os.Process.myUid()) {
                    throw new IOException("Unexpected peer UID on firmware socket");
                }
                socket.setFileDescriptorsForSend(new FileDescriptor[]{pfd.getFileDescriptor()});
                socket.getOutputStream().write(1);
                socket.getOutputStream().flush();
                return;
            }
        }
        throw new IOException("Не удалось передать дескриптор .ipsw в fwprep", last);
    }

    private static long fetchContentLength(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("HEAD");
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(15_000);
        try {
            return conn.getContentLengthLong();
        } finally {
            conn.disconnect();
        }
    }

    private static byte[] fetchRange(String urlStr, long start, long end) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        try (InputStream in = conn.getInputStream()) {
            int expected = (int) (end - start + 1);
            byte[] buf = new byte[expected];
            int off = 0;
            while (off < expected) {
                int n = in.read(buf, off, expected - off);
                if (n < 0) break;
                off += n;
            }
            return buf;
        } finally {
            conn.disconnect();
        }
    }

    private void streamRangeToFile(String urlStr, long start, long size, File dst, int idx, Callback cb)
            throws IOException {
        File part = new File(dst.getPath() + ".part");
        long have = part.isFile() ? part.length() : 0;
        if (have > size) {
            part.delete();
            have = 0;
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestProperty("Range", "bytes=" + (start + have) + "-" + (start + size - 1));
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(60_000);
        try (InputStream in = conn.getInputStream();
             FileOutputStream fos = new FileOutputStream(part, have > 0)) {
            byte[] buf = new byte[64 * 1024];
            long done = have;
            long lastReport = 0;
            int n;
            while (!cancelled && (n = in.read(buf)) > 0) {
                fos.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport > 1000) {
                    lastReport = now;
                    int memberPct = (int) ((done * 100L) / Math.max(1L, size));
                    int overall = 5 + idx * 20 + (memberPct * 20) / 100;
                    cb.onProgress(overall, String.format(Locale.US, "%s: %d%% (%d / %d МиБ)",
                            dst.getName(), memberPct, done >> 20, size >> 20), "");
                }
            }
        } finally {
            conn.disconnect();
        }
        if (!cancelled) {
            if (dst.exists()) dst.delete();
            if (!part.renameTo(dst)) throw new IOException("Не удалось сохранить " + dst.getName());
        }
    }

    private static long[] locateCentralDirectory(byte[] tail, long tailOffset) {
        ByteBuffer bb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = tail.length - 22; i >= 0; i--) {
            if (bb.getInt(i) == 0x06054b50) {
                long cdSize = bb.getInt(i + 12) & 0xFFFFFFFFL;
                long cdOff = bb.getInt(i + 16) & 0xFFFFFFFFL;
                if (cdOff == 0xFFFFFFFFL || cdSize == 0xFFFFFFFFL) {
                    // ZIP64 EOCD locator sits 20 bytes before EOCD
                    int loc = i - 20;
                    if (loc >= 0 && bb.getInt(loc) == 0x07064b50) {
                        long z64Off = bb.getLong(loc + 8);
                        int rel = (int) (z64Off - tailOffset);
                        if (rel >= 0 && rel + 56 <= tail.length && bb.getInt(rel) == 0x06064b50) {
                            cdSize = bb.getLong(rel + 40);
                            cdOff = bb.getLong(rel + 48);
                        }
                    }
                }
                return new long[]{cdOff, cdSize};
            }
        }
        return null;
    }

    private static long[] findZipMember(byte[] cd, String targetName) {
        ByteBuffer bb = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN);
        int pos = 0;
        while (pos + 46 <= cd.length) {
            if (bb.getInt(pos) != 0x02014b50) break;
            long compSize = bb.getInt(pos + 20) & 0xFFFFFFFFL;
            long uncompSize = bb.getInt(pos + 24) & 0xFFFFFFFFL;
            int nameLen = bb.getShort(pos + 28) & 0xFFFF;
            int extraLen = bb.getShort(pos + 30) & 0xFFFF;
            int commentLen = bb.getShort(pos + 32) & 0xFFFF;
            long localOff = bb.getInt(pos + 42) & 0xFFFFFFFFL;
            String name = new String(cd, pos + 46, nameLen, StandardCharsets.UTF_8);

            if (targetName.equals(name)) {
                if (compSize == 0xFFFFFFFFL || uncompSize == 0xFFFFFFFFL || localOff == 0xFFFFFFFFL) {
                    int exPos = pos + 46 + nameLen;
                    int exEnd = exPos + extraLen;
                    while (exPos + 4 <= exEnd) {
                        int id = bb.getShort(exPos) & 0xFFFF;
                        int sz = bb.getShort(exPos + 2) & 0xFFFF;
                        exPos += 4;
                        if (id == 0x0001) {
                            int cur = exPos;
                            if (uncompSize == 0xFFFFFFFFL && cur + 8 <= exPos + sz) {
                                uncompSize = bb.getLong(cur);
                                cur += 8;
                            }
                            if (compSize == 0xFFFFFFFFL && cur + 8 <= exPos + sz) {
                                compSize = bb.getLong(cur);
                                cur += 8;
                            }
                            if (localOff == 0xFFFFFFFFL && cur + 8 <= exPos + sz) {
                                localOff = bb.getLong(cur);
                            }
                            break;
                        }
                        exPos += sz;
                    }
                }
                return new long[]{localOff, compSize};
            }
            pos += 46 + nameLen + extraLen + commentLen;
        }
        return null;
    }
}
