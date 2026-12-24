/*
 * Copyright (c) 2026 PICO-GMS-VM Contributors
 * Licensed under the MIT License (MIT but no Claude). See LICENSE in the project root.
 */
package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.os.ParcelFileDescriptor;
import android.system.Os;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

/**
 * Intercepts {@code IPackageInstaller} and {@code IPackageInstallerSession} calls made by
 * virtualized installers (such as Google Play Store) and redirects staged APK/split-APK writes
 * directly into BlackBox's virtual package installer.
 */
final class VirtualPackageInstallerProxy {
    private static final String TAG = "VirtualPkgInstaller";
    private static final int CMD_WRITE = 1;
    private static final int CMD_FSYNC = 2;
    private static final int CMD_CLOSE = 3;
    private static final int MSG_LENGTH = 8;

    private static volatile Boolean sRevocableFdEnabled;
    private static final List<Object> sCallbacks = new CopyOnWriteArrayList<>();

    private VirtualPackageInstallerProxy() {
    }

    static Object wrap(final Object hostInstaller) {
        if (hostInstaller == null || Proxy.isProxyClass(hostInstaller.getClass())) {
            return hostInstaller;
        }
        return Proxy.newProxyInstance(
                hostInstaller.getClass().getClassLoader(),
                MethodParameterUtils.getAllInterface(hostInstaller.getClass()),
                (proxy, method, args) -> {
                    String name = method.getName();
                    rewriteVirtualPackageArgs(args);

                    if ("registerCallback".equals(name) && args != null && args.length >= 1 && args[0] != null) {
                        if (!sCallbacks.contains(args[0])) {
                            sCallbacks.add(args[0]);
                        }
                        return invokeReal(hostInstaller, method, args);
                    }

                    if ("unregisterCallback".equals(name) && args != null && args.length >= 1 && args[0] != null) {
                        sCallbacks.remove(args[0]);
                        return invokeReal(hostInstaller, method, args);
                    }

                    if ("createSession".equals(name)) {
                        Object result = invokeReal(hostInstaller, method, args);
                        if (result instanceof Integer) {
                            int sessionId = (Integer) result;
                            String appPkg = extractAppPackageName(args);
                            initSessionDir(sessionId, appPkg);
                            Slog.i(TAG, "createSession id=" + sessionId + " appPkg=" + appPkg);
                        }
                        return result;
                    }

                    if ("openSession".equals(name) && args != null && args.length >= 1 && args[0] instanceof Integer) {
                        int sessionId = (Integer) args[0];
                        Object hostSession = invokeReal(hostInstaller, method, args);
                        if (hostSession == null) {
                            return null;
                        }
                        return wrapSession(hostInstaller, hostSession, sessionId);
                    }

                    if ("abandonSession".equals(name) && args != null && args.length >= 1 && args[0] instanceof Integer) {
                        int sessionId = (Integer) args[0];
                        deleteRecursively(getSessionDir(sessionId));
                        return invokeReal(hostInstaller, method, args);
                    }

                    if ("uninstall".equals(name) && args != null && args.length >= 1) {
                        String targetPkg = extractUninstallPackageName(args[0]);
                        int userId = BActivityThread.getUserId();
                        if (targetPkg != null && BlackBoxCore.get().isInstalled(targetPkg, userId)) {
                            IntentSender statusReceiver = findIntentSender(args);
                            Slog.i(TAG, "uninstall intercepted: pkg=" + targetPkg + " userId=" + userId);
                            new Thread(() -> {
                                try {
                                    BlackBoxCore.get().uninstallPackageAsUser(targetPkg, userId);
                                    if (statusReceiver != null) {
                                        sendInstallStatus(statusReceiver, -1, targetPkg, true, "DELETE_SUCCEEDED");
                                    }
                                } catch (Throwable t) {
                                    Slog.e(TAG, "Virtual uninstall failed for " + targetPkg, t);
                                    if (statusReceiver != null) {
                                        sendInstallStatus(statusReceiver, -1, targetPkg, false, t.getMessage());
                                    }
                                }
                            }, "vpkg-uninstall-" + targetPkg).start();
                            return null;
                        }
                    }

                    return invokeReal(hostInstaller, method, args);
                });
    }

    private static Object wrapSession(final Object hostInstaller, final Object hostSession, final int sessionId) {
        final List<Thread> activeBridges = new CopyOnWriteArrayList<>();
        return Proxy.newProxyInstance(
                hostSession.getClass().getClassLoader(),
                MethodParameterUtils.getAllInterface(hostSession.getClass()),
                (proxy, method, args) -> {
                    String name = method.getName();

                    if ("openWrite".equals(name) && args != null && args.length >= 3 && args[0] instanceof String) {
                        String splitName = (String) args[0];
                        long offsetBytes = ((Number) args[1]).longValue();
                        long lengthBytes = ((Number) args[2]).longValue();
                        return handleOpenWrite(sessionId, splitName, offsetBytes, lengthBytes, activeBridges);
                    }

                    if ("openRead".equals(name) && args != null && args.length >= 1 && args[0] instanceof String) {
                        File f = getSplitFile(sessionId, (String) args[0]);
                        if (f.isFile()) {
                            return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                        }
                        return invokeReal(hostSession, method, args);
                    }

                    if ("getNames".equals(name)) {
                        String[] localNames = listLocalSplitNames(sessionId);
                        if (localNames.length > 0) {
                            return localNames;
                        }
                        return invokeReal(hostSession, method, args);
                    }

                    if ("removeSplit".equals(name) && args != null && args.length >= 1 && args[0] instanceof String) {
                        File f = getSplitFile(sessionId, (String) args[0]);
                        if (f.exists()) {
                            //noinspection ResultOfMethodCallIgnored
                            f.delete();
                            return null;
                        }
                        return invokeReal(hostSession, method, args);
                    }

                    if ("commit".equals(name)) {
                        IntentSender statusReceiver = findIntentSender(args);
                        File[] stagedFiles = listLocalSplitFiles(sessionId);
                        if (statusReceiver != null && (stagedFiles.length > 0 || !activeBridges.isEmpty())) {
                            final int userId = BActivityThread.getUserId();
                            Slog.i(TAG, "commit intercepted: session=" + sessionId
                                    + " files=" + stagedFiles.length + " userId=" + userId);
                            Thread installThread = new Thread(() -> performVirtualCommit(
                                    hostInstaller, sessionId, userId, statusReceiver, activeBridges),
                                    "vpkg-install-" + sessionId);
                            installThread.start();
                            return null;
                        }
                        return invokeReal(hostSession, method, args);
                    }

                    if ("abandon".equals(name)) {
                        deleteRecursively(getSessionDir(sessionId));
                        return invokeReal(hostSession, method, args);
                    }

                    return invokeReal(hostSession, method, args);
                });
    }

    private static ParcelFileDescriptor handleOpenWrite(
            int sessionId,
            String splitName,
            long offsetBytes,
            long lengthBytes,
            List<Thread> activeBridges) throws IOException {
        File filesDir = getSessionFilesDir(sessionId);
        if (!filesDir.exists() && !filesDir.mkdirs()) {
            throw new IOException("Failed to create session dir: " + filesDir);
        }
        File targetFile = getSplitFile(sessionId, splitName);
        Slog.i(TAG, "openWrite session=" + sessionId + " name=" + splitName
                + " offset=" + offsetBytes + " len=" + lengthBytes);

        if (isRevocableFdEnabled()) {
            ParcelFileDescriptor pfd = ParcelFileDescriptor.open(
                    targetFile,
                    ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE);
            if (offsetBytes > 0) {
                try {
                    Os.lseek(pfd.getFileDescriptor(), offsetBytes, android.system.OsConstants.SEEK_SET);
                } catch (Exception e) {
                    pfd.close();
                    throw new IOException("lseek failed", e);
                }
            }
            return pfd;
        }

        ParcelFileDescriptor[] pair = ParcelFileDescriptor.createSocketPair();
        final ParcelFileDescriptor serverSocket = pair[0];
        final ParcelFileDescriptor clientSocket = pair[1];
        RandomAccessFile raf = new RandomAccessFile(targetFile, "rw");
        if (offsetBytes > 0) {
            raf.seek(offsetBytes);
        }
        Thread bridgeThread = new Thread(
                () -> runFileBridge(serverSocket, raf, sessionId, splitName),
                "vpkg-bridge-" + sessionId + "-" + sanitizeFileName(splitName));
        activeBridges.add(bridgeThread);
        bridgeThread.start();
        return clientSocket;
    }

    private static void runFileBridge(
            ParcelFileDescriptor serverSocket,
            RandomAccessFile raf,
            int sessionId,
            String splitName) {
        byte[] hdr = new byte[MSG_LENGTH];
        byte[] buf = new byte[65536];
        try (ParcelFileDescriptor sock = serverSocket;
             InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(sock);
             OutputStream out = new FileOutputStream(sock.getFileDescriptor())) {
            while (readFully(in, hdr, 0, MSG_LENGTH)) {
                ByteBuffer bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN);
                int cmd = bb.getInt(0);
                if (cmd == CMD_WRITE) {
                    int remaining = bb.getInt(4);
                    while (remaining > 0) {
                        int n = in.read(buf, 0, Math.min(buf.length, remaining));
                        if (n < 0) {
                            throw new IOException("Unexpected EOF during CMD_WRITE");
                        }
                        raf.write(buf, 0, n);
                        remaining -= n;
                    }
                } else if (cmd == CMD_FSYNC) {
                    raf.getFD().sync();
                    out.write(hdr, 0, MSG_LENGTH);
                    out.flush();
                } else if (cmd == CMD_CLOSE) {
                    raf.getFD().sync();
                    raf.close();
                    out.write(hdr, 0, MSG_LENGTH);
                    out.flush();
                    return;
                } else {
                    Slog.w(TAG, "Unknown FileBridge cmd=" + cmd + " session=" + sessionId);
                    break;
                }
            }
        } catch (Throwable t) {
            Slog.e(TAG, "FileBridge error session=" + sessionId + " split=" + splitName, t);
        } finally {
            try {
                raf.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void performVirtualCommit(
            Object hostInstaller,
            int sessionId,
            int userId,
            IntentSender statusReceiver,
            List<Thread> activeBridges) {
        String savedPkg = readSavedAppPackageName(sessionId);
        File sessionDir = getSessionDir(sessionId);
        try {
            for (Thread t : activeBridges) {
                try {
                    t.join(15000);
                } catch (InterruptedException ignored) {
                }
            }

            File[] files = listLocalSplitFiles(sessionId);
            if (files.length == 0) {
                sendInstallStatus(statusReceiver, sessionId, savedPkg, false, "No APK files staged in session");
                return;
            }

            File installSource;
            List<File> apkFiles = new ArrayList<>();
            for (File f : files) {
                if (!f.isFile()) continue;
                String lower = f.getName().toLowerCase();
                if (lower.endsWith(".dm") || lower.endsWith(".idsig")
                        || lower.endsWith(".fsv_sig") || lower.endsWith(".prof")) {
                    Slog.i(TAG, "Skipping non-APK metadata file: " + f.getName());
                    continue;
                }
                apkFiles.add(f);
            }
            if (apkFiles.isEmpty()) {
                sendInstallStatus(statusReceiver, sessionId, savedPkg, false, "No APK files staged in session");
                return;
            }
            if (apkFiles.size() == 1) {
                File single = apkFiles.get(0);
                if (single.getName().endsWith(".apk")) {
                    installSource = single;
                } else {
                    installSource = new File(sessionDir, "base.apk");
                    if (!single.renameTo(installSource)) {
                        copyFile(single, installSource);
                    }
                }
            } else {
                installSource = new File(sessionDir, "bundle.apks");
                packApksBundle(apkFiles, savedPkg, installSource);
            }

            Slog.i(TAG, "Installing virtual package from " + installSource.getAbsolutePath()
                    + " (" + installSource.length() + " bytes, splits=" + files.length + ")");
            InstallResult result = BlackBoxCore.get().installPackageAsUser(installSource, userId);
            String pkgName = (result != null && result.packageName != null && !result.packageName.isEmpty())
                    ? result.packageName
                    : savedPkg;
            boolean ok = result != null && result.success;
            String msg = ok
                    ? "INSTALL_SUCCEEDED"
                    : (result != null && result.msg != null ? result.msg : "INSTALL_FAILED");
            Slog.i(TAG, "Virtual install finished: session=" + sessionId
                    + " pkg=" + pkgName + " ok=" + ok + " msg=" + msg);

            sendInstallStatus(statusReceiver, sessionId, pkgName, ok, msg);
        } catch (Throwable t) {
            Slog.e(TAG, "Virtual commit failed for session=" + sessionId, t);
            sendInstallStatus(statusReceiver, sessionId, savedPkg, false, t.getMessage());
        } finally {
            try {
                Method abandon = hostInstaller.getClass().getMethod("abandonSession", int.class);
                abandon.invoke(hostInstaller, sessionId);
            } catch (Throwable ignored) {
            }
            deleteRecursively(sessionDir);
        }
    }

    private static void sendInstallStatus(
            IntentSender statusReceiver,
            int sessionId,
            String packageName,
            boolean success,
            String message) {
        try {
            Intent fillIn = new Intent();
            fillIn.putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId);
            if (packageName != null && !packageName.isEmpty()) {
                fillIn.putExtra(PackageInstaller.EXTRA_PACKAGE_NAME, packageName);
            }
            fillIn.putExtra(
                    PackageInstaller.EXTRA_STATUS,
                    success ? PackageInstaller.STATUS_SUCCESS : PackageInstaller.STATUS_FAILURE);
            fillIn.putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, message != null ? message : "");
            Context ctx = BlackBoxCore.getContext();
            statusReceiver.sendIntent(ctx, 0, fillIn, null, null);
        } catch (Throwable t) {
            Slog.e(TAG, "Failed to deliver install status for session=" + sessionId, t);
        }
        for (Object cb : sCallbacks) {
            try {
                Method onFinished = cb.getClass().getMethod("onSessionFinished", int.class, boolean.class);
                onFinished.invoke(cb, sessionId, success);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void packApksBundle(List<File> files, String savedPkg, File outApks) throws IOException {
        byte[] buf = new byte[65536];
        File baseFile = null;
        for (File f : files) {
            String n = f.getName();
            if ("base.apk".equalsIgnoreCase(n) || "base".equalsIgnoreCase(n)
                    || (savedPkg != null && (n.equals(savedPkg) || n.equals(savedPkg + ".apk")))) {
                baseFile = f;
                break;
            }
        }
        if (baseFile == null) {
            // Fallback: pick first file that PackageManager recognizes as a valid base APK
            for (File f : files) {
                try {
                    if (BlackBoxCore.getPackageManager().getPackageArchiveInfo(f.getAbsolutePath(), 0) != null) {
                        baseFile = f;
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(outApks)))) {
            zos.setLevel(0);
            for (File f : files) {
                if (!f.isFile()) continue;
                String entryName;
                if (f.equals(baseFile)) {
                    entryName = "base.apk";
                } else {
                    entryName = f.getName();
                    if (!entryName.toLowerCase().endsWith(".apk")) {
                        entryName = entryName + ".apk";
                    }
                    if (!entryName.startsWith("split_")) {
                        entryName = "split_" + entryName;
                    }
                }
                ZipEntry entry = new ZipEntry(entryName);
                zos.putNextEntry(entry);
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
            }
        }
    }

    private static void copyFile(File src, File dst) throws IOException {
        byte[] buf = new byte[65536];
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        }
    }

    private static boolean readFully(InputStream in, byte[] dst, int off, int len) throws IOException {
        int total = 0;
        while (total < len) {
            int n = in.read(dst, off + total, len - total);
            if (n < 0) {
                return false;
            }
            total += n;
        }
        return true;
    }

    private static boolean isRevocableFdEnabled() {
        Boolean cached = sRevocableFdEnabled;
        if (cached != null) {
            return cached;
        }
        boolean enabled = false;
        try {
            Field f = PackageInstaller.class.getDeclaredField("ENABLE_REVOCABLE_FD");
            f.setAccessible(true);
            enabled = f.getBoolean(null);
        } catch (Throwable ignored) {
        }
        sRevocableFdEnabled = enabled;
        return enabled;
    }

    private static void rewriteVirtualPackageArgs(Object[] args) {
        if (args == null) return;
        String hostPkg = BlackBoxCore.getHostPkg();
        int userId = BActivityThread.getUserId();
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof String && BlackBoxCore.get().isInstalled((String) args[i], userId)) {
                args[i] = hostPkg;
            }
        }
    }

    private static Object invokeReal(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException() != null ? e.getTargetException() : e;
        }
    }

    private static String extractAppPackageName(Object[] args) {
        if (args == null || args.length == 0 || args[0] == null) {
            return null;
        }
        try {
            Field f = args[0].getClass().getField("appPackageName");
            Object val = f.get(args[0]);
            return val instanceof String ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractUninstallPackageName(Object arg) {
        if (arg == null) return null;
        if (arg instanceof String) return (String) arg;
        try {
            Method m = arg.getClass().getMethod("getPackageName");
            Object val = m.invoke(arg);
            return val instanceof String ? (String) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static IntentSender findIntentSender(Object[] args) {
        if (args == null) return null;
        for (Object arg : args) {
            if (arg instanceof IntentSender) {
                return (IntentSender) arg;
            }
        }
        return null;
    }

    private static File getSessionDir(int sessionId) {
        return new File(new File(BlackBoxCore.getContext().getCacheDir(), "vpkg_sessions"), String.valueOf(sessionId));
    }

    private static File getSessionFilesDir(int sessionId) {
        return new File(getSessionDir(sessionId), "files");
    }

    private static File getSplitFile(int sessionId, String splitName) {
        return new File(getSessionFilesDir(sessionId), sanitizeFileName(splitName));
    }

    private static String sanitizeFileName(String name) {
        if (name == null || name.isEmpty()) {
            return "base";
        }
        return name.replace('/', '_').replace('\\', '_');
    }

    private static void initSessionDir(int sessionId, String appPkg) {
        File dir = getSessionDir(sessionId);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        if (appPkg != null && !appPkg.isEmpty()) {
            try (FileOutputStream fos = new FileOutputStream(new File(dir, "pkg.txt"))) {
                fos.write(appPkg.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            }
        }
    }

    private static String readSavedAppPackageName(int sessionId) {
        File f = new File(getSessionDir(sessionId), "pkg.txt");
        if (!f.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] data = new byte[(int) Math.min(f.length(), 1024)];
            int n = fis.read(data);
            return n > 0 ? new String(data, 0, n, StandardCharsets.UTF_8).trim() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File[] listLocalSplitFiles(int sessionId) {
        File dir = getSessionFilesDir(sessionId);
        File[] files = dir.listFiles(File::isFile);
        return files != null ? files : new File[0];
    }

    private static String[] listLocalSplitNames(int sessionId) {
        File[] files = listLocalSplitFiles(sessionId);
        List<String> names = new ArrayList<>(files.length);
        for (File f : files) {
            names.add(f.getName());
        }
        return names.toArray(new String[0]);
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursively(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
