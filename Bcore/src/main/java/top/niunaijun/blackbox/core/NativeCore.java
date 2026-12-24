package top.niunaijun.blackbox.core;


import android.os.Process;
import android.util.Log;

import androidx.annotation.Keep;

import java.io.File;
import java.util.List;

import dalvik.system.DexFile;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.utils.compat.DexFileCompat;

import top.niunaijun.blackbox.core.system.JarManager;
import top.niunaijun.blackbox.utils.Slog;


public class NativeCore {
    public static final String TAG = "NativeCore";

    static {

        System.loadLibrary("blackbox");
    }

    public static native void init(int apiLevel);

    public static native void enableIO();

    public static native void addIORule(String targetPath, String relocatePath);

    public static native void hideXposed();

    public static native boolean disableHiddenApi();
    
    public static native boolean disableResourceLoading();

    public static native void enableChromiumLinkerReservationCompatibility(String nativeLibraryDirectory);

    public static native void setDeviceSpoof(
            String manufacturer,
            String brand,
            String model,
            String device,
            String product,
            String fingerprint,
            String serial
    );


    private static final java.util.concurrent.ConcurrentHashMap<Integer, Integer> sPidToBuidCache =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static int resolveVirtualUidByPid(int pid) {
        if (pid <= 0) {
            return -1;
        }
        if (pid == Process.myPid()) {
            return Process.myUid();
        }
        Integer cached = sPidToBuidCache.get(pid);
        if (cached != null) {
            return cached;
        }
        try {
            java.io.File cmdlineFile = new java.io.File("/proc/" + pid + "/cmdline");
            if (!cmdlineFile.exists()) {
                return -1;
            }
            byte[] buf = new byte[256];
            int len;
            try (java.io.FileInputStream fis = new java.io.FileInputStream(cmdlineFile)) {
                len = fis.read(buf);
            }
            if (len <= 0) {
                return -1;
            }
            int end = 0;
            while (end < len && buf[end] != 0) {
                end++;
            }
            String procName = new String(buf, 0, end, java.nio.charset.StandardCharsets.UTF_8).trim();
            if (procName.isEmpty()) {
                return -1;
            }
            int colonIdx = procName.indexOf(':');
            String pkgName = colonIdx > 0 ? procName.substring(0, colonIdx) : procName;
            if (pkgName.startsWith("com.google.android.gms.")) {
                pkgName = "com.google.android.gms";
            } else if (pkgName.startsWith("com.google.process.")) {
                pkgName = "com.google.android.gsf";
            }
            if (pkgName.equals(BlackBoxCore.getHostPkg())) {
                // BlackBox :black system server / host proxy
                return Process.myUid();
            }
            android.content.pm.ApplicationInfo ai = BlackBoxCore.getBPackageManager()
                    .getApplicationInfo(pkgName, 0, top.niunaijun.blackbox.app.BActivityThread.getUserId());
            if (ai != null && ai.uid > 0) {
                sPidToBuidCache.put(pid, ai.uid);
                return ai.uid;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    @Keep
    public static int getCallingUid(int origCallingUid) {
        try {
            
            if (origCallingUid > 0 && origCallingUid < Process.FIRST_APPLICATION_UID)
                return origCallingUid;
            
            if (origCallingUid > Process.LAST_APPLICATION_UID)
                return origCallingUid;

            if (origCallingUid == BlackBoxCore.getHostUid()) {
                // First resolve the TRUE calling virtual UID via kernel-verified Binder.getCallingPid()
                int callingPid = android.os.Binder.getCallingPid();
                int resolvedUid = resolveVirtualUidByPid(callingPid);
                if (resolvedUid > 0) {
                    return resolvedUid;
                }

                String appPackageName = BlackBoxCore.getAppPackageName();
                if (appPackageName != null && appPackageName.equals("com.google.android.gms")) {
                    try {
                        for (StackTraceElement element : Thread.currentThread().getStackTrace()) {
                            String cls = element.getClassName();
                            if (cls.contains("AccountAuthenticator")
                                    || cls.contains("DefaultAuthDelegateChimeraService")) {
                                return Process.myUid();
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                
                
                
                if (appPackageName != null && appPackageName.equals("com.google.android.webview")){
                    return Process.myUid();
                }
                
                
                try {
                    int callingBUid = BlackBoxCore.getCallingBUid();
                    if (callingBUid > 0 && callingBUid < Process.LAST_APPLICATION_UID) {
                        return callingBUid;
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error getting calling BUid: " + e.getMessage());
                }

                // When BlackBox's own system service (:black, e.g. BAccountManagerService) calls
                // into GmsCore's AccountAuthenticator, callingBUid is <= 0 because the caller is
                // the virtual system server rather than a guest app. Return Process.myUid() so
                // GmsCore's 0p check (Binder.getCallingUid() == Process.myUid()) succeeds cleanly.
                if (appPackageName != null && appPackageName.equals("com.google.android.gms")) {
                    return Process.myUid();
                }
                
                
                try {
                    StackTraceElement[] stackTrace = Thread.currentThread().getStackTrace();
                    for (StackTraceElement element : stackTrace) {
                        String className = element.getClassName();
                        String methodName = element.getMethodName();
                        
                        
                        if ((className.contains("Settings") || className.contains("FeatureFlag")) &&
                            (methodName.contains("getString") || methodName.contains("getInt") || 
                             methodName.contains("getLong") || methodName.contains("getFloat"))) {
                            
                            Log.d(TAG, "System settings access detected, using system UID to prevent mismatch");
                            
                            return Process.SYSTEM_UID; 
                        }
                    }
                } catch (Exception e) {
                    Log.w(TAG, "Error analyzing stack trace for UID resolution: " + e.getMessage());
                }
                
                
                return BlackBoxCore.getHostUid();
            }
            return origCallingUid;
        } catch (Exception e) {
            Log.e(TAG, "Error in getCallingUid: " + e.getMessage());
            
            return Process.myUid();
        }
    }

    @Keep
    public static String redirectPath(String path) {
        return IOCore.get().redirectPath(path);
    }

    @Keep
    public static File redirectPath(File path) {
        return IOCore.get().redirectPath(path);
    }

    @Keep
    public static long[] loadEmptyDex() {
        try {
            File emptyJar = JarManager.getInstance().getEmptyJar();
            if (emptyJar == null) {
                Log.w(TAG, "Empty JAR not available, attempting sync initialization");
                JarManager.getInstance().initializeSync();
                emptyJar = JarManager.getInstance().getEmptyJar();
            }
            
            if (emptyJar == null || !emptyJar.exists()) {
                Log.e(TAG, "Empty JAR file not found or invalid");
                return new long[]{};
            }
            
            DexFile dexFile = new DexFile(emptyJar);
            List<Long> cookies = DexFileCompat.getCookies(dexFile);
            long[] longs = new long[cookies.size()];
            for (int i = 0; i < cookies.size(); i++) {
                longs[i] = cookies.get(i);
            }
            Log.d(TAG, "Successfully loaded empty DEX with " + cookies.size() + " cookies");
            return longs;
        } catch (Exception e) {
            Log.e(TAG, "Failed to load empty DEX", e);
        }
        return new long[]{};
    }
    
    
    private static long[] createFallbackEmptyDex() {
        try {
            Slog.d(TAG, "Creating fallback empty DEX");
            
            
            
            byte[] emptyDexBytes = createMinimalDexBytes();
            
            
            File tempDexFile = File.createTempFile("fallback_empty", ".dex");
            tempDexFile.deleteOnExit();
            
            java.io.FileOutputStream fos = new java.io.FileOutputStream(tempDexFile);
            fos.write(emptyDexBytes);
            fos.close();
            
            
            DexFile dexFile = new DexFile(tempDexFile);
            List<Long> cookies = DexFileCompat.getCookies(dexFile);
            
            if (cookies != null && !cookies.isEmpty()) {
                long[] longs = new long[cookies.size()];
                for (int i = 0; i < cookies.size(); i++) {
                    longs[i] = cookies.get(i);
                }
                
                Slog.d(TAG, "Successfully created fallback empty DEX with " + cookies.size() + " cookies");
                return longs;
            }
            
        } catch (Exception e) {
            Slog.e(TAG, "Error creating fallback empty DEX: " + e.getMessage());
        }
        
        
        Slog.w(TAG, "Returning empty DEX array as last resort");
        return new long[]{};
    }
    
    
    private static byte[] createMinimalDexBytes() {
        
        
        
        
        
        byte[] dexHeader = {
            'd', 'e', 'x', '\n',  
            0x30, 0x33, 0x35, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x70, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00,  
            0x00, 0x00, 0x00, 0x00   
        };
        
        return dexHeader;
    }
}
