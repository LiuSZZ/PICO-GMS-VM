package top.niunaijun.blackbox.fake.service;

import android.content.Context;
import android.os.Bundle;

import java.lang.reflect.Method;
import java.util.ArrayList;

import black.android.content.pm.BRUserInfo;
import black.android.os.BRIUserManagerStub;
import black.android.os.BRServiceManager;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.hook.BinderInvocationStub;
import top.niunaijun.blackbox.fake.hook.MethodHook;
import top.niunaijun.blackbox.fake.hook.ProxyMethod;


public class IUserManagerProxy extends BinderInvocationStub {
    public IUserManagerProxy() {
        super(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected Object getWho() {
        return BRIUserManagerStub.get().asInterface(BRServiceManager.get().getService(Context.USER_SERVICE));
    }

    @Override
    protected void inject(Object baseInvocation, Object proxyInvocation) {
        replaceSystemService(Context.USER_SERVICE);
    }

    @Override
    public boolean isBadEnv() {
        return false;
    }

    @Override
    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
        try {
            return super.invoke(proxy, method, args);
        } catch (Throwable t) {
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException
                    ? ((java.lang.reflect.InvocationTargetException) t).getTargetException()
                    : t;
            if (cause instanceof SecurityException) {
                Class<?> ret = method.getReturnType();
                if (ret == boolean.class || ret == Boolean.class) return false;
                if (ret == int.class || ret == Integer.class) return 0;
                if (ret == long.class || ret == Long.class) return 0L;
                if (ret == java.util.List.class) return new ArrayList<>();
                if (ret == int[].class) return new int[0];
                if (ret == String[].class) return new String[0];
                if (ret == Bundle.class) return new Bundle();
                return null;
            }
            throw t;
        }
    }

    @ProxyMethod("getApplicationRestrictions")
    public static class GetApplicationRestrictions extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Privacy-first: never delegate per-app restrictions to the host.
            // Sandboxed apps normally do not have enterprise restrictions, and
            // Chromium-based browsers crash if the framework throws here.
            return new Bundle();
        }
    }

    @ProxyMethod("getApplicationRestrictionsForUser")
    public static class GetApplicationRestrictionsForUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            // Android 14+/16 paths may call the "*ForUser" variant directly.
            // Return an empty bundle rather than leaking host policy state or
            // surfacing a SecurityException for the sandbox package/uid pair.
            return new Bundle();
        }
    }

    @ProxyMethod("getProfileParent")
    public static class GetProfileParent extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            Object blackBox = BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
            return blackBox;
        }
    }

    @ProxyMethod("getUserInfo")
    public static class GetUserInfo extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            int userId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : BActivityThread.getUserId();
            return BRUserInfo.get()._new(userId, "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
        }
    }

    @ProxyMethod("getPrimaryUser")
    public static class GetPrimaryUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return BRUserInfo.get()._new(BActivityThread.getUserId(), "BlackBox", BRUserInfo.get().FLAG_PRIMARY());
        }
    }

    @ProxyMethod("isManagedProfile")
    public static class IsManagedProfile extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return false;
        }
    }

    @ProxyMethod("isDemoUser")
    public static class IsDemoUser extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return false;
        }
    }

    @ProxyMethod("getProfileIds")
    public static class GetProfileIds extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) {
            // UserManager.getUserProfiles() reaches this binder method on Android 13+.
            // Do not delegate a virtual user ID to the host UserManagerService: its
            // cross-user permission check rejects the sandbox caller and can crash
            // Chromium browsers during first-run. BlackBox has no host-profile
            // relationship for virtual users, so expose only this guest's own ID.
            int virtualUserId = BActivityThread.getUserId();
            int requestedUserId = args != null && args.length > 0 && args[0] instanceof Integer
                    ? (Integer) args[0] : virtualUserId;
            return requestedUserId == virtualUserId ? new int[]{virtualUserId} : new int[0];
        }
    }

    @ProxyMethod("getUsers")
    public static class getUsers extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return new ArrayList<>();
        }
    }

    @ProxyMethod("isUserUnlocked")
    public static class IsUserUnlocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return true;
        }
    }

    @ProxyMethod("isUserUnlockingOrUnlocked")
    public static class IsUserUnlockingOrUnlocked extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return true;
        }
    }

    @ProxyMethod("isUserRunning")
    public static class IsUserRunning extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return true;
        }
    }
}
