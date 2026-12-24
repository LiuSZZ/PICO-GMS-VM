/*
 * Copyright (c) 2026 PICO-GMS-VM Contributors
 * Licensed under the MIT License (MIT but no Claude). See LICENSE in the project root.
 */
package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.IBinder;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.utils.MethodParameterUtils;
import top.niunaijun.blackbox.utils.Slog;

public class ICrossProfileAppsProxy extends BinderInvocationStub {
    public static final String TAG = "ICrossProfileAppsProxy";
    private static final String SERVICE_NAME = Context.CROSS_PROFILE_APPS_SERVICE;

    public ICrossProfileAppsProxy() {
        super(BRServiceManager.get().getService(SERVICE_NAME));
    }

    @Override
    protected Object getWho() {
        try {
            IBinder binder = BRServiceManager.get().getService(SERVICE_NAME);
            if (binder == null) {
                return null;
            }
            Class<?> stubClass = Class.forName("android.content.pm.ICrossProfileApps$Stub");
            Method asInterface = stubClass.getMethod("asInterface", IBinder.class);
            return asInterface.invoke(null, binder);
        } catch (Throwable t) {
            Slog.w(TAG, "Failed to get ICrossProfileApps", t);
            return null;
        }
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(SERVICE_NAME);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        String name = method.getName();
        if ("getTargetUserProfiles".equals(name)) {
            return new ArrayList<>();
        }
        if ("canInteractAcrossProfiles".equals(name) || "canRequestInteractAcrossProfiles".equals(name)) {
            return false;
        }
        if (args != null) {
            MethodParameterUtils.replaceFirstAppPkg(args);
        }
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable t) {
            Class<?> ret = method.getReturnType();
            if (ret == boolean.class || ret == Boolean.class) return false;
            if (ret == int.class || ret == Integer.class) return 0;
            if (ret == java.util.List.class) return new ArrayList<>();
            return null;
        }
    }
}
