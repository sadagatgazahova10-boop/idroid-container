// SPDX-License-Identifier: GPL-3.0-or-later

package dev.machbox.container;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Launches and supervises a single Machbox .ipa container on top of the shared iOS runtime
 * (libikernel.so + optional GpuHostRunner).
 */
final class ContainerKernel {
    private static Process ikernelProcess;
    private static Process gpuProcess;
    private static volatile int activePanelPort = PanelLink.PORT;

    private ContainerKernel() { }

    static final class LaunchResult {
        final boolean started;
        final boolean gpuActive;
        final int panelPort;
        final String message;

        LaunchResult(boolean started, boolean gpuActive, int panelPort, String message) {
            this.started = started;
            this.gpuActive = gpuActive;
            this.panelPort = panelPort;
            this.message = message;
        }
    }

    static synchronized LaunchResult start(Context context, ContainerRecord record,
                                           ContainerStore store, RuntimeManager runtime) {
        stopAll();

        String libs = context.getApplicationInfo().nativeLibraryDir;
        File ikernel = new File(libs, "libikernel.so");
        if (!ikernel.isFile()) {
            return new LaunchResult(false, false, 0, "В APK отсутствует libikernel.so");
        }
        if (!runtime.isReady()) {
            return new LaunchResult(false, false, 0,
                    "Общая база iOS не установлена. Перейдите во вкладку Runtime и установите .ipsw.");
        }

        File root = runtime.rootDir();
        File containerAppSrc = record.appBundleDir(store.containersRoot());
        File containerData = record.dataDir(store.containersRoot());
        if (!containerAppSrc.isDirectory()) {
            return new LaunchResult(false, false, 0,
                    "Файлы приложения не найдены: " + containerAppSrc.getName());
        }
        containerData.mkdirs();

        // Stage the .app bundle inside guest root at /private/var/containers/Machbox/<id>/<App>.app
        File guestAppDir = new File(root, "private/var/containers/Machbox/" + record.id + "/" + record.appBundleDirName);
        File guestDataDir = new File(root, "private/var/containers/Machbox/" + record.id + "/data");
        String guestAppPath = "/private/var/containers/Machbox/" + record.id + "/" + record.appBundleDirName;
        String guestExecPath = guestAppPath + "/" + record.executableName;
        String guestDataPath = "/private/var/containers/Machbox/" + record.id + "/data";

        try {
            syncAppLinkOrCopy(containerAppSrc, guestAppDir);
            syncAppLinkOrCopy(containerData, guestDataDir);
            writeKioskTargetEnv(root, record, guestAppPath, guestExecPath, guestDataPath);
        } catch (IOException e) {
            return new LaunchResult(false, false, 0,
                    "Не удалось подготовить контейнер в root: " + e.getMessage());
        }

        // Apply matching launchd profile before booting
        if (record.config.launchMode == ContainerConfig.LaunchMode.KIOSK) {
            runtime.applyLaunchdProfile("container");
        } else if (record.config.launchMode == ContainerConfig.LaunchMode.FULL_IOS) {
            runtime.applyLaunchdProfile("full");
        }

        // Start PanVK / Vulkan GPU host if requested
        File gpuLog = new File(runtime.runtimeHome(), "gpu-host.log");
        gpuProcess = GpuHostRunner.startForContainer(context, record.config, gpuLog);
        boolean gpuActive = (gpuProcess != null);

        int port = findFreePortPair();
        activePanelPort = port;

        List<String> cmd = new ArrayList<>();
        cmd.add(ikernel.getPath());
        Collections.addAll(cmd, "--root", root.getPath());
        Collections.addAll(cmd, "--phone-display", "390x844@3");
        if (gpuActive) {
            cmd.addAll(GpuHostRunner.ikernelGpuFlags(record.config));
        } else {
            Collections.addAll(cmd,
                    "--refresh", String.valueOf(record.config.refreshHz),
                    "--system-env", "CA_DISABLE_ASYNCHRONOUS=1");
        }
        if (port != PanelLink.PORT) {
            Collections.addAll(cmd, "--panel-port", String.valueOf(port));
        }

        // Pass container identity variables to the guest environment
        Collections.addAll(cmd,
                "--system-env", "MACHBOX_APP_BUNDLE=" + guestAppPath,
                "--system-env", "MACHBOX_APP_EXEC=" + guestExecPath,
                "--system-env", "MACHBOX_BUNDLE_ID=" + record.bundleId,
                "--system-env", "MACHBOX_CONTAINER_DATA=" + guestDataPath);

        if (record.config.launchMode == ContainerConfig.LaunchMode.DIRECT_EXEC) {
            cmd.add(guestExecPath);
        } else {
            cmd.add("/sbin/launchd");
        }

        File ikernelLog = new File(runtime.runtimeHome(), "ikernel.log");
        ikernelLog.delete();
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd)
                    .directory(runtime.runtimeHome())
                    .redirectErrorStream(true)
                    .redirectOutput(ikernelLog);
            pb.environment().put("LD_LIBRARY_PATH", libs);
            ikernelProcess = pb.start();
            String modeDesc = record.config.launchMode.shortLabel
                    + " · " + (gpuActive ? "GPU (PanVK)" : "CPU Software")
                    + " · " + record.config.refreshHz + " Гц";
            return new LaunchResult(true, gpuActive, port, modeDesc);
        } catch (IOException e) {
            stopAll();
            return new LaunchResult(false, false, 0, "Не удалось запустить ikernel: " + e.getMessage());
        }
    }

    static synchronized void stopAll() {
        if (ikernelProcess != null) {
            ikernelProcess.destroyForcibly();
            ikernelProcess = null;
        }
        killAppChildBinaries();
        if (gpuProcess != null) {
            GpuHostRunner.stopProcess(gpuProcess);
            gpuProcess = null;
        }
    }

    static boolean isAlive() {
        Process p = ikernelProcess;
        return p != null && p.isAlive();
    }

    static String readLogs(RuntimeManager runtime) {
        StringBuilder sb = new StringBuilder();
        File ik = new File(runtime.runtimeHome(), "ikernel.log");
        File gp = new File(runtime.runtimeHome(), "gpu-host.log");
        String ikTail = GpuHostRunner.readTail(ik, 16 * 1024);
        String gpTail = GpuHostRunner.readTail(gp, 8 * 1024);
        if (!gpTail.isEmpty()) {
            sb.append("=== gpu-host.log ===\n").append(gpTail).append("\n\n");
        }
        sb.append("=== ikernel.log ===\n");
        sb.append(ikTail.isEmpty() ? "(пока пусто)" : ikTail);
        return sb.toString();
    }

    private static void writeKioskTargetEnv(File root, ContainerRecord record,
                                            String appPath, String execPath, String dataPath) throws IOException {
        File cfg = new File(root, "private/var/mobile/Library/Machbox/target.env");
        File parent = cfg.getParentFile();
        if (parent != null) parent.mkdirs();
        String content = "MACHBOX_APP_BUNDLE=" + appPath + "\n"
                + "MACHBOX_APP_EXEC=" + execPath + "\n"
                + "MACHBOX_BUNDLE_ID=" + record.bundleId + "\n"
                + "MACHBOX_CONTAINER_DATA=" + dataPath + "\n";
        Files.write(cfg.toPath(), content.getBytes(StandardCharsets.UTF_8));
    }

    private static void syncAppLinkOrCopy(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null) parent.mkdirs();
        if (Files.isSymbolicLink(dst.toPath())) {
            dst.delete();
        }
        if (!dst.exists()) {
            try {
                Os.symlink(src.getAbsolutePath(), dst.getAbsolutePath());
                return;
            } catch (ErrnoException ignored) {
                // Fall back to recursive copy if symlink is disallowed
            }
            copyTree(src, dst);
        }
    }

    private static void copyTree(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] list = src.listFiles();
            if (list != null) {
                for (File child : list) {
                    copyTree(child, new File(dst, child.getName()));
                }
            }
            return;
        }
        byte[] buf = new byte[32 * 1024];
        try (FileInputStream in = new FileInputStream(src);
             FileOutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (src.canExecute()) dst.setExecutable(true, false);
    }

    private static int findFreePortPair() {
        for (int p = PanelLink.PORT; p < PanelLink.PORT + 32; p += 2) {
            if (canBind(p) && canBind(p + 1)) return p;
        }
        return PanelLink.PORT;
    }

    private static boolean canBind(int port) {
        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(true);
            ss.bind(new InetSocketAddress("127.0.0.1", port));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void killAppChildBinaries() {
        File[] entries = new File("/proc").listFiles();
        if (entries == null) return;
        int self = android.os.Process.myPid();
        int uid = android.os.Process.myUid();
        List<Integer> gpuPids = new ArrayList<>();
        for (File e : entries) {
            int pid;
            try {
                pid = Integer.parseInt(e.getName());
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (pid == self) continue;
            try {
                if (Os.stat(e.getPath()).st_uid != uid) continue;
                String exe = Os.readlink("/proc/" + pid + "/exe");
                if (exe.endsWith("/libikernel.so")) {
                    android.os.Process.killProcess(pid);
                } else if (exe.endsWith("/" + GpuHostRunner.LIB_GPUHOST)) {
                    gpuPids.add(pid);
                } else {
                    for (String bin : GpuHostRunner.HELPER_BINS) {
                        if (exe.endsWith("/" + bin)) android.os.Process.killProcess(pid);
                    }
                }
            } catch (ErrnoException ignored) { }
        }
        for (int pid : gpuPids) {
            try {
                Os.kill(pid, OsConstants.SIGTERM);
            } catch (ErrnoException ignored) { }
        }
    }
}
