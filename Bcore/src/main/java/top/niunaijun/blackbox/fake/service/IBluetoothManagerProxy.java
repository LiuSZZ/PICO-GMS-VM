/*
 * Copyright (c) 2026 PICO-GMS-VM Contributors
 * Licensed under the MIT License (MIT but no Claude). See LICENSE in the project root.
 */
package top.niunaijun.blackbox.fake.service;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothProfile;
import android.os.IBinder;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;
import top.niunaijun.blackbox.utils.compat.ContextCompat;

/**
 * Proxies {@code bluetooth_manager} and {@code IBluetooth} (both via {@link #inject} on
 * {@link BluetoothAdapter}'s cached service field and by wrapping the {@code IBinder} returned
 * from {@code IBluetoothManager.registerAdapter}) so virtualized processes (such as
 * Chromium/WebView's {@code AudioManagerAndroid}) do not crash with
 * {@code SecurityException: Calling uid does not match source uid} when Bluetooth is enabled on
 * physical PICO headsets.
 */
public class IBluetoothManagerProxy extends BinderInvocationStub {
    public static final String TAG = "IBluetoothManagerProxy";
    private static final String SERVICE_NAME = "bluetooth_manager";
    private static final String IBLUETOOTH_DESCRIPTOR = "android.bluetooth.IBluetooth";

    public IBluetoothManagerProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
            if (binder == null) {
                return null;
            }
            Class<?> stubClass = Class.forName("android.bluetooth.IBluetoothManager$Stub");
            Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, binder);
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to get IBluetoothManager", t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
        wrapExistingBluetoothAdapterService();
        Slog.i(TAG, "Injected IBluetoothManagerProxy");
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        fixAttributionSourcesInArgs(args);
        String name = method.getName();
        try {
            Object result = super.invoke(proxy, method, args);
            if (result != null) {
                if (isBluetoothInterface(result)) {
                    Slog.i(TAG, "Wrapping returned IBluetooth from " + name);
                    return wrapBluetooth(result);
                }
                if (result instanceof IBinder && ("registerAdapter".equals(name) || "getBluetoothService".equals(name))) {
                    IBinder rawBinder = (IBinder) result;
                    Object wrappedIBluetooth = asWrappedBluetooth(rawBinder);
                    if (wrappedIBluetooth != null) {
                        Slog.i(TAG, "Wrapping returned IBluetooth IBinder from " + name);
                        return wrapBluetoothBinder(rawBinder, wrappedIBluetooth);
                    }
                }
            }
            return result;
        } catch (Throwable t) {
            if (isSecurityException(t)) {
                Slog.w(TAG, "Suppressed SecurityException in IBluetoothManager." + name + ": " + t.getMessage());
                return defaultValueFor(method.getReturnType());
            }
            throw t;
        }
    }

    private static Object asWrappedBluetooth(IBinder rawBinder) {
        try {
            Class<?> stubClass = Class.forName("android.bluetooth.IBluetooth$Stub");
            Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
            Object realBluetooth = asInterface.invoke(null, rawBinder);
            if (realBluetooth != null) {
                return wrapBluetooth(realBluetooth);
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to wrap IBluetooth from IBinder: " + t.getMessage());
        }
        return null;
    }

    private static IBinder wrapBluetoothBinder(final IBinder rawBinder, final Object wrappedIBluetooth) {
        return (IBinder) Proxy.newProxyInstance(
                IBinder.class.getClassLoader(),
                new Class<?>[]{IBinder.class},
                (p, m, mArgs) -> {
                    if ("queryLocalInterface".equals(m.getName()) && mArgs != null && mArgs.length == 1
                            && IBLUETOOTH_DESCRIPTOR.equals(mArgs[0])) {
                        return wrappedIBluetooth;
                    }
                    try {
                        return m.invoke(rawBinder, mArgs);
                    } catch (InvocationTargetException e) {
                        throw e.getTargetException() != null ? e.getTargetException() : e;
                    }
                });
    }

    private static void wrapExistingBluetoothAdapterService() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) {
                return;
            }
            Field serviceField = BluetoothAdapter.class.getDeclaredField("mService");
            serviceField.setAccessible(true);
            Object current = serviceField.get(adapter);
            if (current != null && !Proxy.isProxyClass(current.getClass())) {
                serviceField.set(adapter, wrapBluetooth(current));
                Slog.i(TAG, "Wrapped BluetoothAdapter.mService");
            }
        } catch (Throwable t) {
            Slog.w(TAG, "Could not wrap existing BluetoothAdapter.mService: " + t.getMessage());
        }
    }

    private static boolean isBluetoothInterface(Object obj) {
        if (Proxy.isProxyClass(obj.getClass())) {
            return false;
        }
        for (Class<?> iface : MethodParameterUtils.getAllInterface(obj.getClass())) {
            if (IBLUETOOTH_DESCRIPTOR.equals(iface.getName())) {
                return true;
            }
        }
        return false;
    }

    private static Object wrapBluetooth(final Object realBluetooth) {
        return Proxy.newProxyInstance(
                realBluetooth.getClass().getClassLoader(),
                MethodParameterUtils.getAllInterface(realBluetooth.getClass()),
                (p, m, mArgs) -> {
                    fixAttributionSourcesInArgs(mArgs);
                    try {
                        return m.invoke(realBluetooth, mArgs);
                    } catch (InvocationTargetException e) {
                        Throwable cause = e.getTargetException() != null ? e.getTargetException() : e;
                        if (isSecurityException(cause)) {
                            Slog.w(TAG, "Suppressed SecurityException in IBluetooth." + m.getName() + ": " + cause.getMessage());
                            if ("getProfileConnectionState".equals(m.getName())) {
                                return BluetoothProfile.STATE_DISCONNECTED;
                            }
                            return defaultValueFor(m.getReturnType());
                        }
                        throw cause;
                    }
                });
    }

    private static void fixAttributionSourcesInArgs(Object[] args) {
        if (args == null) return;
        String hostPkg = BlackBoxCore.getHostPkg();
        int hostUid = BlackBoxCore.getHostUid();
        for (Object arg : args) {
            if (arg != null && arg.getClass().getName().contains("AttributionSource")) {
                try {
                    ContextCompat.fixAttributionSourceState(arg, hostPkg, hostUid);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean isSecurityException(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth++ < 6) {
            if (cur instanceof SecurityException) {
                return true;
            }
            String msg = cur.getMessage();
            if (msg != null && msg.contains("doesn't match source uid")) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static Object defaultValueFor(Class<?> ret) {
        if (ret == boolean.class || ret == Boolean.class) return false;
        if (ret == int.class || ret == Integer.class) return 0;
        if (ret == long.class || ret == Long.class) return 0L;
        if (ret == float.class || ret == Float.class) return 0f;
        if (ret == double.class || ret == Double.class) return 0d;
        return null;
    }
}
