// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Launches and probes the bundled gpu-host (libgpuhost.so) with PanVK (Mali-G57 MC2),
 * system Vulkan, or optional llvmpipe, using M2V_SMALL_FLOOR=1 and explicit --surface-ram.
 */
final class GpuHostRunner {
    static final String SOCKET = "@dev.machbox.container.gpu";
    static final String PROBE_SOCKET = "@dev.machbox.container.gpu-probe";

    static final String LIB_GPUHOST = "libgpuhost.so";
    static final String LIB_RELAY = "libidroidrelay.so";
    static final String LIB_SHIM = "libidroid_vulkan.so";
    static final String LIB_PANVK = "libvulkan_panfrost.so";
    static final String LIB_LLVMPIPE = "libvulkan_lvp.so";
    static final String[] HELPER_BINS = {
            LIB_RELAY,
            "libreims_vgpu.so",
            "libreims_vgpu_compile.so"
    };

    private GpuHostRunner() { }

    static final class ProbeResult {
        final boolean passed;
        final String driverUsed;
        final String summary;
        final String logText;

        ProbeResult(boolean passed, String driverUsed, String summary, String logText) {
            this.passed = passed;
            this.driverUsed = driverUsed;
            this.summary = summary;
            this.logText = logText;
        }
    }

    static boolean hasGpuHost(Context context) {
        if (Build.VERSION.SDK_INT < 30) return false;
        File libs = new File(context.getApplicationInfo().nativeLibraryDir);
        return new File(libs, LIB_GPUHOST).isFile();
    }

    static boolean hasPanvk(Context context) {
        File libs = new File(context.getApplicationInfo().nativeLibraryDir);
        return new File(libs, LIB_SHIM).isFile() && new File(libs, LIB_PANVK).isFile();
    }

    static boolean hasLlvmpipe(Context context) {
        File libs = new File(context.getApplicationInfo().nativeLibraryDir);
        return new File(libs, LIB_SHIM).isFile() && new File(libs, LIB_LLVMPIPE).isFile();
    }

    /**
     * Runs an isolated gpu-host probe on PROBE_SOCKET inside untrusted_app.
     * Tries PanVK + M2V_SMALL_FLOOR=1 first (proven on TECNO CLA6 Mali-G57 MC2),
     * then falls back to the system Vulkan driver with M2V_SMALL_FLOOR=1.
     */
    static ProbeResult probePanvk(Context context) {
        if (!hasGpuHost(context)) {
            return new ProbeResult(false, "none", "В APK отсутствует libgpuhost.so (или Android < 11)", "");
        }
        String libs = context.getApplicationInfo().nativeLibraryDir;
        File workDir = new File(context.getFilesDir(), "gpu-probe");
        File tmpDir = new File(workDir, "tmp");
        File logFile = new File(workDir, "probe.log");
        tmpDir.mkdirs();
        logFile.delete();

        boolean tryPanvk = hasPanvk(context);
        if (tryPanvk) {
            ProbeResult r = runSingleProbe(libs, workDir, logFile, "PanVK (" + LIB_PANVK + ")",
                    buildCommand(libs, ContainerConfig.GraphicsMode.AUTO_PANVK, 512, false, PROBE_SOCKET), true);
            if (r.passed) return r;
            // Also try system driver for diagnostic comparison
            ProbeResult sys = runSingleProbe(libs, workDir, logFile, "System Vulkan",
                    buildSystemCommand(libs, 512, false, PROBE_SOCKET), true);
            if (sys.passed) return sys;
            return new ProbeResult(false, "PanVK -> System",
                    "gpu-host не открыл устройство (PanVK и системный Vulkan)", readTail(logFile, 16 * 1024));
        }

        return runSingleProbe(libs, workDir, logFile, "System Vulkan (PanVK не упакован)",
                buildSystemCommand(libs, 512, false, PROBE_SOCKET), true);
    }

    private static ProbeResult runSingleProbe(String libs, File workDir, File logFile,
                                              String driverLabel, List<String> cmd, boolean smallFloor) {
        long fromOffset = logFile.isFile() ? logFile.length() : 0L;
        Process proc = null;
        try {
            proc = launchProcess(cmd, workDir, logFile, libs, smallFloor);
            boolean ready = waitForListening(proc, logFile, fromOffset, PROBE_SOCKET, 15_000);
            stopProcess(proc);
            String text = readFrom(logFile, fromOffset, 16 * 1024);
            if (ready) {
                return new ProbeResult(true, driverLabel,
                        "gpu-host успешно запустился (" + PROBE_SOCKET + ")", text);
            }
            return new ProbeResult(false, driverLabel,
                    "gpu-host не достиг состояния listening", text);
        } catch (IOException | InterruptedException e) {
            if (proc != null) stopProcess(proc);
            return new ProbeResult(false, driverLabel, "Ошибка запуска gpu-host: " + e.getMessage(),
                    readFrom(logFile, fromOffset, 16 * 1024));
        }
    }

    /**
     * Starts gpu-host for a running container according to its ContainerConfig.
     * Returns the running Process, or null if CPU software rendering is selected or GPU startup fails.
     */
    static Process startForContainer(Context context, ContainerConfig cfg, File logFile) {
        if (cfg == null || cfg.graphicsMode == ContainerConfig.GraphicsMode.CPU_SOFTWARE) {
            return null;
        }
        if (!hasGpuHost(context)) return null;

        String libs = context.getApplicationInfo().nativeLibraryDir;
        File workDir = logFile.getParentFile() != null ? new File(logFile.getParentFile(), "gpu") : context.getFilesDir();
        new File(workDir, "tmp").mkdirs();
        logFile.delete();

        List<String> cmd;
        if (cfg.graphicsMode == ContainerConfig.GraphicsMode.LLVMPIPE && hasLlvmpipe(context)) {
            cmd = buildCommand(libs, ContainerConfig.GraphicsMode.LLVMPIPE, cfg.surfaceRamMb, true, SOCKET);
        } else if (hasPanvk(context)) {
            cmd = buildCommand(libs, ContainerConfig.GraphicsMode.AUTO_PANVK, cfg.surfaceRamMb, true, SOCKET);
        } else {
            cmd = buildSystemCommand(libs, cfg.surfaceRamMb, true, SOCKET);
        }

        try {
            long fromOffset = logFile.isFile() ? logFile.length() : 0L;
            Process p = launchProcess(cmd, workDir, logFile, libs, cfg.smallFloor);
            if (waitForListening(p, logFile, fromOffset, SOCKET, 15_000)) {
                return p;
            }
            stopProcess(p);
        } catch (IOException | InterruptedException ignored) { }
        return null;
    }

    static List<String> ikernelGpuFlags(ContainerConfig cfg) {
        List<String> flags = new ArrayList<>();
        Collections.addAll(flags,
                "--gpu", SOCKET,
                "--refresh", String.valueOf(cfg != null ? cfg.refreshHz : 60),
                "--gpu-not", "cameracaptured");
        return flags;
    }

    static void stopProcess(Process proc) {
        if (proc == null) return;
        proc.destroy();
        try {
            if (proc.waitFor(2, TimeUnit.SECONDS)) return;
        } catch (InterruptedException ignored) { }
        proc.destroyForcibly();
        try {
            proc.waitFor(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) { }
    }

    static String readTail(File file, int maxBytes) {
        if (file == null || !file.isFile()) return "";
        long len = file.length();
        long from = Math.max(0L, len - maxBytes);
        return readFrom(file, from, maxBytes);
    }

    private static List<String> buildCommand(String libs, ContainerConfig.GraphicsMode mode,
                                             int surfaceRamMb, boolean withDisplay, String socket) {
        List<String> cmd = new ArrayList<>();
        cmd.add(new File(libs, LIB_GPUHOST).getPath());
        if (mode == ContainerConfig.GraphicsMode.LLVMPIPE) {
            Collections.addAll(cmd,
                    "--env", "IDROID_VULKAN_DRIVER_NAME=" + LIB_LLVMPIPE,
                    "--driver", libs);
        } else {
            Collections.addAll(cmd,
                    "--env", "IDROID_VULKAN_DRIVER_NAME=" + LIB_PANVK,
                    "--env", "PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1",
                    "--env", "MESA_VK_ENABLE_SUBMIT_THREAD=1",
                    "--driver", libs);
        }
        Collections.addAll(cmd, "--surface-ram", String.valueOf(surfaceRamMb), "-v");
        if (withDisplay) {
            Collections.addAll(cmd,
                    "--mode", "1170x2532",
                    "--display", new File(libs, LIB_RELAY).getPath());
        }
        cmd.add(socket);
        return cmd;
    }

    private static List<String> buildSystemCommand(String libs, int surfaceRamMb,
                                                   boolean withDisplay, String socket) {
        List<String> cmd = new ArrayList<>();
        cmd.add(new File(libs, LIB_GPUHOST).getPath());
        Collections.addAll(cmd, "--surface-ram", String.valueOf(surfaceRamMb), "-v");
        if (withDisplay) {
            Collections.addAll(cmd,
                    "--mode", "1170x2532",
                    "--display", new File(libs, LIB_RELAY).getPath());
        }
        cmd.add(socket);
        return cmd;
    }

    private static Process launchProcess(List<String> cmd, File workDir, File logFile,
                                         String libs, boolean smallFloor) throws IOException {
        File mesaCache = new File(workDir, ".cache/mesa");
        File tmpDir = new File(workDir, "tmp");
        mesaCache.mkdirs();
        tmpDir.mkdirs();

        ProcessBuilder pb = new ProcessBuilder(cmd)
                .directory(workDir)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logFile));
        pb.environment().put("HOME", workDir.getPath());
        pb.environment().put("XDG_CACHE_HOME", new File(workDir, ".cache").getPath());
        pb.environment().put("MESA_SHADER_CACHE_DIR", mesaCache.getPath());
        pb.environment().put("MESA_SHADER_CACHE_MAX_SIZE", "512M");
        pb.environment().put("TMPDIR", tmpDir.getPath());
        pb.environment().put("LD_LIBRARY_PATH", libs);
        if (smallFloor) {
            pb.environment().put("M2V_SMALL_FLOOR", "1");
        }
        return pb.start();
    }

    private static boolean waitForListening(Process proc, File logFile, long fromOffset,
                                            String socket, long timeoutMs) throws InterruptedException {
        String marker = "gpu-host: listening on " + socket;
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String snippet = readFrom(logFile, fromOffset, 64 * 1024);
            boolean ready = snippet.contains(marker);
            if (!proc.isAlive()) return false;
            if (ready) return true;
            Thread.sleep(100);
        }
        return false;
    }

    private static String readFrom(File file, long fromOffset, int maxBytes) {
        if (file == null || !file.isFile()) return "";
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long len = raf.length();
            if (fromOffset >= len) return "";
            long toRead = Math.min(maxBytes, len - fromOffset);
            raf.seek(fromOffset);
            byte[] buf = new byte[(int) toRead];
            raf.readFully(buf);
            return new String(buf, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
