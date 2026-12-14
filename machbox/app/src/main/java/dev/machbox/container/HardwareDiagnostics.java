// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

/**
 * In-APK hardware and PanVK probe running inside Android's untrusted_app sandbox.
 * Verifies:
 *  1. Embedded libp0probe.so (ARM64 ISA flags, seccomp trap by IP, 8..64 GiB VA + 0x180000000, memfd).
 *  2. Direct O_RDWR open of /dev/mali0 inside untrusted_app (critical check for HiOS / SELinux!).
 *  3. GpuHostRunner.probePanvk() (libgpuhost.so + libvulkan_panfrost.so + M2V_SMALL_FLOOR=1).
 */
final class HardwareDiagnostics {
    private static final String LIB_P0PROBE = "libp0probe.so";

    private HardwareDiagnostics() { }

    static final class Report {
        final boolean p0Ok;
        final boolean maliAccessibleInApp;
        final boolean panvkPassed;
        final String verdict;
        final String fullLog;

        Report(boolean p0Ok, boolean maliAccessibleInApp, boolean panvkPassed,
               String verdict, String fullLog) {
            this.p0Ok = p0Ok;
            this.maliAccessibleInApp = maliAccessibleInApp;
            this.panvkPassed = panvkPassed;
            this.verdict = verdict;
            this.fullLog = fullLog;
        }
    }

    static Report runAll(Context context) {
        StringBuilder log = new StringBuilder();
        log.append("=== Machbox In-APK Diagnostics (untrusted_app) ===\n");
        log.append("Device: ").append(Build.MANUFACTURER).append(' ')
                .append(Build.MODEL).append(" (").append(Build.DEVICE).append(")\n");
        log.append("Android: ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        log.append("SELinux / UID: uid=").append(android.os.Process.myUid())
                .append(" pid=").append(android.os.Process.myPid()).append('\n');
        String libsDir = context.getApplicationInfo().nativeLibraryDir;
        log.append("nativeLibraryDir: ").append(libsDir).append('\n');

        // Inventory key bundled binaries
        String[] expected = {
                LIB_P0PROBE, "libikernel.so", "libfwprep.so", "libidroidpanel.so",
                "libidroidrelay.so", "libgpuhost.so", "libreims_vgpu.so",
                "libreims_vgpu_compile.so", "libidroid_vulkan.so", "libvulkan_panfrost.so"
        };
        log.append("\n[1/4] Проверка нативных библиотек в APK:\n");
        for (String name : expected) {
            File f = new File(libsDir, name);
            log.append("  ").append(f.isFile() ? "OK     " : "MISSING").append("  ")
                    .append(name);
            if (f.isFile()) log.append(" (").append(f.length() / 1024).append(" KiB)");
            log.append('\n');
        }

        // Check /dev/mali0 directly inside untrusted_app
        log.append("\n[2/4] Проверка /dev/mali0 из untrusted_app (без rish/root):\n");
        boolean maliOk = false;
        String maliNote;
        try {
            FileDescriptor fd = Os.open("/dev/mali0", OsConstants.O_RDWR | OsConstants.O_CLOEXEC, 0);
            try {
                Os.close(fd);
            } catch (ErrnoException ignored) { }
            maliOk = true;
            maliNote = "/dev/mali0 открыт O_RDWR напрямую в untrusted_app — HiOS разрешает PanVK без rish!";
        } catch (ErrnoException e) {
            maliNote = "/dev/mali0 недоступен в untrusted_app (errno=" + e.errno
                    + ": " + e.getMessage() + ") — SELinux/HiOS ограничивает прямой доступ.";
        } catch (Throwable t) {
            maliNote = "Ошибка проверки /dev/mali0: " + t.getMessage();
        }
        log.append("  ").append(maliNote).append('\n');

        // Run embedded libp0probe.so
        log.append("\n[3/4] Запуск встроенного libp0probe.so:\n");
        boolean p0Ok = false;
        File p0 = new File(libsDir, LIB_P0PROBE);
        if (!p0.isFile()) {
            log.append("  MISSING: libp0probe.so не упакован в APK.\n");
        } else {
            try {
                Process p = new ProcessBuilder(p0.getPath())
                        .redirectErrorStream(true)
                        .start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    for (String line; (line = r.readLine()) != null; ) {
                        out.append(line).append('\n');
                    }
                }
                boolean done = p.waitFor(15, TimeUnit.SECONDS);
                if (!done) p.destroyForcibly();
                int rc = done ? p.exitValue() : -1;
                String text = out.toString();
                log.append(text);
                log.append("  p0probe exit=").append(rc).append('\n');
                p0Ok = (rc == 0 && text.contains("guest svc trapped=1"));
            } catch (IOException | InterruptedException e) {
                log.append("  Ошибка запуска p0probe: ").append(e.getMessage()).append('\n');
            }
        }

        // Run libgpuhost.so + PanVK probe
        log.append("\n[4/4] Запуск PanVK probe (libgpuhost.so + M2V_SMALL_FLOOR=1):\n");
        GpuHostRunner.ProbeResult gpu = GpuHostRunner.probePanvk(context);
        log.append("  Driver: ").append(gpu.driverUsed).append('\n');
        log.append("  Result: ").append(gpu.summary).append('\n');
        if (!gpu.logText.isEmpty()) {
            log.append("  --- gpu-host output ---\n").append(gpu.logText);
            if (!gpu.logText.endsWith("\n")) log.append('\n');
        }

        StringBuilder verdict = new StringBuilder();
        verdict.append(p0Ok ? "✓ p0probe & seccomp: OK\n" : "✗ p0probe & seccomp: ПРОБЛЕМА\n");
        verdict.append(maliOk
                ? "✓ /dev/mali0 в untrusted_app: РАЗРЕШЁН (без rish)\n"
                : "✗ /dev/mali0 в untrusted_app: ЗАБЛОКИРОВАН SELinux (нужен CPU/llvmpipe или shell)\n");
        verdict.append(gpu.passed
                ? "✓ PanVK gpu-host (M2V_SMALL_FLOOR=1): ГОТОВ"
                : "✗ PanVK gpu-host: НЕ ЗАПУСТИЛСЯ (см. лог)");

        return new Report(p0Ok, maliOk, gpu.passed, verdict.toString(), log.toString());
    }
}
