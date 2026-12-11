package com.aima.tweak;

import android.app.Application;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam;

public final class Module implements IXposedHookLoadPackage {
    static final String TAG = "AimaTweak";
    static final String TARGET = "com.adb.useroperation";
    static final String MODULE = "com.aima.tweak";
    static final int TARGET_VERSION_CODE = 5090600; // 爱玛出行 5.9.6
    static final String AOT_PATCH_VERSION = "5090600";

    private static volatile Context sAppContext;
    private static volatile String sPatchedLibDir;
    private static volatile boolean sProbeDone;
    private static volatile boolean sProbeOk;

    @Override
    public void handleLoadPackage(LoadPackageParam lpparam) {
        if (!TARGET.equals(lpparam.packageName)) return;
        if (lpparam.processName != null && !TARGET.equals(lpparam.processName)) return;

        final ClassLoader cl = lpparam.classLoader;
        try {
            hookFlutter(cl);
        } catch (Throwable t) {
            log("hookFlutter failed", t);
        }
        try {
            hookApplication(cl);
        } catch (Throwable t) {
            log("hookApplication failed", t);
        }
        try {
            hookBle(cl);
        } catch (Throwable t) {
            log("hookBle failed", t);
        }
    }

    /**
     * Some vendor LSPosed builds ship an obfuscated/reduced XposedHelpers that lacks
     * the Class-based findAndHookMethod overload. Try the String+ClassLoader overload
     * first, then fall back to XposedBridge.hookAllMethods (these target methods are
     * not overloaded, or the overloads share the same callback behavior).
     */
    private static volatile boolean sApiLogged;

    private static void logApiSurface() {
        if (sApiLogged) return;
        sApiLogged = true;
        try {
            for (java.lang.reflect.Method m : XposedHelpers.class.getDeclaredMethods()) {
                log("API XH: " + m);
            }
        } catch (Throwable t) {
            log("API XH list failed", t);
        }
        try {
            for (java.lang.reflect.Method m : XposedBridge.class.getDeclaredMethods()) {
                log("API XB: " + m);
            }
        } catch (Throwable t) {
            log("API XB list failed", t);
        }
        try {
            for (java.lang.reflect.Method m : XC_MethodHook.class.getDeclaredMethods()) {
                log("API XC: " + m);
            }
            for (java.lang.reflect.Field f : XC_MethodHook.MethodHookParam.class.getDeclaredFields()) {
                log("API XP: " + f);
            }
        } catch (Throwable t) {
            log("API XC list failed", t);
        }
    }

    abstract static class SafeHook extends XC_MethodHook {
        protected void onBefore(MethodHookParam param) throws Throwable {}
        protected void onAfter(MethodHookParam param) throws Throwable {}

        @Override
        public final void beforeHookedMethod(MethodHookParam param) {
            try {
                onBefore(param);
            } catch (Throwable t) {
                log("before callback failed", t);
            }
        }

        @Override
        public final void afterHookedMethod(MethodHookParam param) {
            try {
                onAfter(param);
            } catch (Throwable t) {
                log("after callback failed", t);
            }
        }
    }

    private static boolean reflectiveBridgeHook(Class<?> target, String methodName,
                                                  XC_MethodHook cb) {
        try {
            for (java.lang.reflect.Method m : XposedBridge.class.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 3) continue;
                if (p[0] != Class.class || p[1] != String.class || !p[2].isInstance(cb)) continue;
                try {
                    m.setAccessible(true);
                    m.invoke(null, target, methodName, cb);
                    return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean reflectiveFindHook(String className, ClassLoader cl,
                                                String methodName, Object[] all) {
        try {
            for (java.lang.reflect.Method m : XposedHelpers.class.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                try {
                    if (!XC_MethodHook.Unhook.class.isAssignableFrom(m.getReturnType())) continue;
                    if (p.length == 4 && p[0] == String.class && p[1] == ClassLoader.class
                            && p[2] == String.class && p[3] == Object[].class) {
                        m.setAccessible(true);
                        m.invoke(null, className, cl, methodName, all);
                        return true;
                    }
                    if (p.length == 3 && p[0] == Class.class && p[1] == String.class
                            && p[2] == Object[].class) {
                        Class<?> c = Class.forName(className, false, cl);
                        m.setAccessible(true);
                        m.invoke(null, c, methodName, all);
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void hook(String className, ClassLoader cl, String methodName,
                              Object... paramsAndCallback) {
        Object cbObj = paramsAndCallback.length > 0
                ? paramsAndCallback[paramsAndCallback.length - 1] : null;
        if (!(cbObj instanceof XC_MethodHook)) {
            log("hook has no callback: " + className + "#" + methodName);
            return;
        }
        XC_MethodHook cb = (XC_MethodHook) cbObj;
        Throwable last = null;

        // This vendor LSPosed build obfuscates/reduces XposedHelpers, so not every
        // findAndHookMethod overload exists. Try the broad entry points in order and
        // stay quiet until one works (otherwise a fallback log would look like a crash).
        try {
            Class<?> c = XposedHelpers.findClass(className, cl);
            XposedBridge.hookAllMethods(c, methodName, cb);
            log("hooked: " + className + "#" + methodName);
            return;
        } catch (Throwable t) {
            last = t;
        }
        try {
            Class<?> c = XposedHelpers.findClass(className, cl);
            boolean any = false;
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(methodName)) continue;
                try {
                    m.setAccessible(true);
                    XposedBridge.hookMethod(m, cb);
                    any = true;
                } catch (Throwable t) {
                    last = t;
                }
            }
            if (any) {
                log("hooked (hookMethod): " + className + "#" + methodName);
                return;
            }
        } catch (Throwable t) {
            last = t;
        }
        try {
            XposedHelpers.findAndHookMethod(className, cl, methodName, paramsAndCallback);
            log("hooked (string overload): " + className + "#" + methodName);
            return;
        } catch (Throwable t) {
            last = t;
        }
        try {
            Class<?> c = XposedHelpers.findClass(className, cl);
            XposedHelpers.findAndHookMethod(c, methodName, paramsAndCallback);
            log("hooked (class overload): " + className + "#" + methodName);
            return;
        } catch (Throwable t) {
            last = t;
        }
        try {
            Class<?> c = XposedHelpers.findClass(className, cl);
            if (reflectiveBridgeHook(c, methodName, cb)) {
                log("hooked (reflective bridge): " + className + "#" + methodName);
                return;
            }
            if (reflectiveFindHook(className, cl, methodName, paramsAndCallback)) {
                log("hooked (reflective find): " + className + "#" + methodName);
                return;
            }
        } catch (Throwable t) {
            last = t;
        }
        log("all hook APIs failed for " + className + "#" + methodName,
                last != null ? last : new RuntimeException("unknown"));
    }

    private static void hookFlutter(final ClassLoader cl) {
        // Capture the app context and prepare the patched AOT library before the engine starts.
        hook(
                "io.flutter.embedding.engine.loader.FlutterLoader", cl,
                "startInitialization", Context.class,
                new SafeHook() {
                    @Override
                    protected void onBefore(MethodHookParam param) {
                        Context ctx = (Context) param.args[0];
                        if (ctx == null) return;
                        sAppContext = ctx.getApplicationContext() != null
                                ? ctx.getApplicationContext() : ctx;
                        preparePatchedLib(sAppContext);
                    }
                });

        // The loader builds two aot-shared-library-name args (bare name + full path).
        // Replace the full path with our probed patched copy. The ICU path is left untouched.
        hook(
                "io.flutter.embedding.engine.FlutterJNI", cl, "init",
                Context.class, String[].class, String.class, String.class, String.class, long.class,
                new SafeHook() {
                    @Override
                    protected void onBefore(MethodHookParam param) {
                        String dir = sPatchedLibDir;
                        if (dir == null || !sProbeOk) return;
                        Object a = param.args.length > 1 ? param.args[1] : null;
                        if (!(a instanceof String[])) return;
                        String[] old = (String[]) a;
                        String patched = dir + java.io.File.separator + "libapp.so";
                        String prefix = "--aot-shared-library-name=";
                        // Flutter puts *all* values into application_library_path and tries
                        // them in order. The first stock value is the bare "libapp.so",
                        // which resolves to the APK and wins before the full path is tried.
                        // Replace every occurrence, in place: some hook shims pass the
                        // original array straight to the native method, so replacing the
                        // whole Object[] is less reliable than mutating its element.
                        for (int i = 0; i < old.length; i++) {
                            if (old[i] != null && old[i].startsWith(prefix)) {
                                old[i] = prefix + patched;
                            }
                        }
                        log("Flutter AOT args -> " + java.util.Arrays.toString(old));
                    }
                });
    }

    private static synchronized void preparePatchedLib(Context ctx) {
        if (sProbeDone) return;
        sProbeDone = true;
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(TARGET, 0);
            final int versionCode = pi.versionCode;
            log("target versionCode=" + versionCode);

            // Preferred for the version this module was built against: the bundled,
            // already-verified AOT snapshot.
            if (versionCode == TARGET_VERSION_CODE) {
                ApplicationInfo ai = pm.getApplicationInfo(MODULE, 0);
                String libDir = ai.nativeLibraryDir;
                if (libDir != null && libDir.length() != 0) {
                    java.io.File app = new java.io.File(libDir, "libapp.so");
                    if (app.isFile() && probeLoad(ctx, app.getAbsolutePath())) {
                        sPatchedLibDir = libDir;
                        sProbeOk = true;
                        log("using bundled patched AOT: " + libDir);
                        return;
                    }
                    log("bundled AOT probe failed, will try on-device patch");
                } else {
                    log("module nativeLibraryDir is empty");
                }
            }

            // Version-agnostic best effort: extract the installed version's own
            // libapp.so, find the nine sites by masked signatures, patch and probe.
            // If the tab code changed, this logs and leaves the original lib alone.
            String dyn = DynamicPatcher.patch(ctx, versionCode);
            if (dyn != null) {
                sPatchedLibDir = dyn;
                sProbeOk = true;
                log("using on-device patched AOT: " + dyn);
                return;
            }
            log("tab patch skipped: no matching patch for version " + versionCode
                    + " (BLE hooks remain active)");
        } catch (Throwable t) {
            log("preparePatchedLib failed", t);
        }
    }

    /**
     * Probe the load using a class that lives in the *target app's* class loader.
     * The linker namespace is selected by the caller's class loader, so calling
     * System.load() directly from this module class would test the wrong namespace.
     * Netty's NativeLibraryUtil.loadLibrary(path, true) -> System.load(path).
     */
    static boolean probeLoad(Context ctx, String path) {
        try {
            Class<?> util = XposedHelpers.findClass(
                    "io.netty.util.internal.NativeLibraryUtil", ctx.getClassLoader());
            java.lang.reflect.Method m = util.getDeclaredMethod(
                    "loadLibrary", String.class, boolean.class);
            m.setAccessible(true);
            m.invoke(null, path, true);
            Log.i(TAG, "app-namespace load OK: " + path);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "app-namespace load failed: " + path, t);
            XposedBridge.log(t);
            return false;
        }
    }

    private static boolean copyFromModule(Context ctx, String name, java.io.File dst) {
        java.io.InputStream in = null;
        java.io.OutputStream out = null;
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(MODULE, 0);
            String src = new java.io.File(ai.nativeLibraryDir, name).getAbsolutePath();
            java.io.File srcFile = new java.io.File(src);
            if (dst.isFile() && dst.length() == srcFile.length()) return true;
            in = new java.io.FileInputStream(srcFile);
            out = new java.io.FileOutputStream(dst);
            byte[] buf = new byte[128 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            // Make sure the copied library is executable for the linker.
            dst.setReadable(true, false);
            dst.setExecutable(true, false);
            return dst.length() == srcFile.length();
        } catch (Throwable t) {
            log("copy " + name + " failed", t);
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
        }
    }

    private static void hookApplication(final ClassLoader cl) {
        XposedHelpers.findClass("com.adb.useroperation.AimaApplication", cl);
        hook("com.adb.useroperation.AimaApplication", cl,
                "onCreate", new SafeHook() { @Override protected void onAfter(MethodHookParam param) {
                Context ctx = (Context) param.thisObject;
                if (ctx != null) {
                    sAppContext = ctx;
                    KeepAlive.start(ctx, "app");
                    BleKeeper.registerScreenReceiver(ctx);
                }
            }
        });

        XposedHelpers.findClass("io.flutter.plugins.MainActivity", cl);
        hook("io.flutter.plugins.MainActivity", cl,
                "onResume", new SafeHook() { @Override protected void onAfter(MethodHookParam param) {
                Context ctx = (Context) param.thisObject;
                if (ctx != null) {
                    sAppContext = ctx;
                    KeepAlive.start(ctx, "resume");
                }
                BleKeeper.setForeground(true);
            }
        });
        hook("io.flutter.plugins.MainActivity", cl,
                "onPause", new SafeHook() { @Override protected void onBefore(MethodHookParam param) {
                BleKeeper.setForeground(false);
            }
        });

        // Keep the foreground notification useful instead of the navigation wording.
        XposedHelpers.findClass("io.flutter.plugins.HeartbeatService", cl);
        // Do not let a navigation-end (or other UI) call tear down our background wake lock
        // while a vehicle BLE target is configured.
        hook("io.flutter.plugins.HeartbeatService", cl,
                "stopHeartbeat", new SafeHook() { @Override protected void onBefore(MethodHookParam param) {
                if (!BleKeeper.hasTarget()) return;
                // startHeartbeat() calls stopHeartbeat() to replace its own timer, and
                // onDestroy() calls it while tearing the service down. Only block the
                // external/UI "stop" path.
                boolean internal = false;
                for (StackTraceElement e : new Throwable().getStackTrace()) {
                    String m = e.getMethodName();
                    if ("startHeartbeat".equals(m) || "onDestroy".equals(m)) {
                        internal = true;
                        break;
                    }
                }
                if (!internal) {
                    param.result = null;
                    param.returnEarly = true;
                    log("keep HeartbeatService alive (BLE target present)");
                }
            }
        });

        hook("io.flutter.plugins.HeartbeatService", cl,
                "createNotification", new SafeHook() { @Override protected void onAfter(MethodHookParam param) {
                Object result = param.result;
                if (!(result instanceof android.app.Notification)) return;
                android.app.Notification n = (android.app.Notification) result;
                if (n.extras == null) return;
                n.extras.putCharSequence(android.app.Notification.EXTRA_TITLE, "爱玛蓝牙钥匙已就绪");
                n.extras.putCharSequence(android.app.Notification.EXTRA_TEXT,
                        "应用在后台保持蓝牙连接，长按车辆开关即可启动");
            }
        });
    }

    private static void hookBle(final ClassLoader cl) {
        XposedHelpers.findClass(
                "com.aimatech.adb_bluetooth_plugin.manager.AdbBleManager", cl);
        Class<?> status = XposedHelpers.findClass(
                "com.aimatech.adb_bluetooth_plugin.manager.BleStatus", cl);

        hook("com.aimatech.adb_bluetooth_plugin.manager.AdbBleManager", cl,
                "init", Application.class, new SafeHook() { @Override protected void onAfter(MethodHookParam param) {
                KeepAlive.start(sAppContext, "ble-init");
                BleKeeper.attach(param.thisObject);
                BleKeeper.tuneFastBle(param.thisObject.getClass().getClassLoader());
            }
        });

        try {
            hook(
                    "com.aimatech.adb_bluetooth_plugin.manager.AdbBleManager", cl, "initBle",
                    String.class, String.class, String.class, String.class, String.class,
                    "kotlin.jvm.functions.Function1", "kotlin.jvm.functions.Function2",
                    new SafeHook() {
                        @Override
                        protected void onAfter(MethodHookParam param) {
                            BleKeeper.reset();
                            BleKeeper.attach(param.thisObject);
                        }
                    });
        } catch (Throwable t) {
            log("initBle hook failed (signature?)", t);
        }

        hook(
                "com.aimatech.adb_bluetooth_plugin.manager.AdbBleManager", cl,
                "uploadBleStatus", status, new SafeHook() { @Override protected void onAfter(MethodHookParam param) {
                Object st = param.args[0];
                String name = st instanceof Enum
                        ? ((Enum<?>) st).name() : String.valueOf(st);
                BleKeeper.onStatus(name);
            }
        });

        hook(
                "com.aimatech.adb_bluetooth_plugin.manager.AdbBleManager", cl,
                "onDestroy", String.class, new SafeHook() { @Override protected void onAfter(MethodHookParam param) {
                String reason = param.args != null && param.args.length > 0
                        ? String.valueOf(param.args[0]) : "";
                if (reason.equals("unpair") || reason.equals("other")
                        || reason.startsWith("clearBLE")) {
                    // User unbound / switched vehicle / cleared cache: stop auto-reconnecting
                    // until the next initBle() for a real target.
                    BleKeeper.detach();
                } else {
                    // Bluetooth off/on and similar: keep the watchdog, it checks adapter state.
                    BleKeeper.attach(param.thisObject);
                }
            }
        });
    }

    static void log(String s) {
        Log.i(TAG, s);
        XposedBridge.log("AimaTweak: " + s);
    }

    static void log(String s, Throwable t) {
        Log.w(TAG, s, t);
        XposedBridge.log("AimaTweak: " + s + ": " + t);
        XposedBridge.log(t);
    }
}
