package com.aima.tweak;

import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Keeps the car BLE link alive while the app is in the background.
 *
 * The stock plugin only scans once (10s timeout) and lets FastBle retry a single time.
 * Once the car sleeps/disconnects, the phone never finds it again until the app is reopened.
 * This watchdog retries the plugin's own scan runnable with backoff, but only while the UI
 * is not resumed (the foreground path already has its own retry).
 */
final class BleKeeper {
    private static final String TAG = "AimaTweak";
    private static final Handler H = new Handler(Looper.getMainLooper());
    private static final long FIRST_DELAY = 8000L;

    private static volatile Object sManager;
    private static volatile boolean sForeground;
    private static volatile boolean sConnected;
    private static volatile int sAttempts;
    private static volatile long sLastAttempt;
    private static volatile boolean sStarted;
    private static volatile long sLastTune;
    private static volatile BroadcastReceiver sScreenReceiver;

    private static final Runnable TICK = new Runnable() {
        @Override
        public void run() {
            try {
                tick();
            } catch (Throwable t) {
                Log.w(TAG, "BleKeeper tick", t);
            } finally {
                H.postDelayed(this, 12000L);
            }
        }
    };

    private BleKeeper() {}

    /**
     * Screen-on is the best predictor that the user is about to long-press the vehicle switch.
     * Force an immediate retry instead of waiting for the 5-minute backoff.
     */
    static synchronized void registerScreenReceiver(final Context ctx) {
        if (ctx == null || sScreenReceiver != null) return;
        try {
            sScreenReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    Log.i(TAG, "screen wake -> force BLE retry");
                    sAttempts = 0;
                    sLastAttempt = 0;
                    H.removeCallbacks(SCAN_NOW);
                    H.post(SCAN_NOW);
                }
            };
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_SCREEN_ON);
            f.addAction(Intent.ACTION_USER_PRESENT);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(sScreenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                ctx.registerReceiver(sScreenReceiver, f);
            }
            Module.log("screen receiver registered");
        } catch (Throwable t) {
            Log.w(TAG, "register screen receiver failed", t);
            sScreenReceiver = null;
        }
    }

    private static final Runnable SCAN_NOW = new Runnable() {
        @Override
        public void run() {
            try { tick(); } catch (Throwable t) { Log.w(TAG, "force scan", t); }
        }
    };

    static void attach(Object manager) {
        if (manager == null) return;
        sManager = manager;
        if (!sStarted) {
            sStarted = true;
            H.removeCallbacks(TICK);
            H.postDelayed(TICK, FIRST_DELAY);
            Module.log("BLE watchdog attached");
        }
    }

    static boolean hasTarget() {
        Object m = sManager;
        if (m == null) return false;
        try {
            String mac = (String) field(m, "tBoxMac");
            return mac != null && mac.length() > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static void detach() {
        sManager = null;
        sConnected = false;
        sAttempts = 0;
        sLastAttempt = 0;
        if (sStarted) {
            sStarted = false;
            H.removeCallbacks(TICK);
            H.removeCallbacks(SCAN_NOW);
        }
    }

    static void reset() {
        sConnected = false;
        sAttempts = 0;
        sLastAttempt = 0;
    }

    static void setForeground(boolean foreground) {
        sForeground = foreground;
        if (!foreground) {
            // Returning to background: try quickly if the link dropped while pausing.
            sLastAttempt = 0;
        }
    }

    static void onStatus(String name) {
        if (name == null) return;
        if ("CONNECTED".equals(name)) {
            sConnected = true;
            sAttempts = 0;
            sLastAttempt = 0;
        } else if ("DISCONNECT".equals(name)) {
            sConnected = false;
            sAttempts = 0;
            sLastAttempt = 0;
        } else if ("SCAN_FAILED".equals(name) || "CONNECT_FAILED".equals(name)
                || "BLUETOOTH_OFF".equals(name)) {
            sConnected = false;
        }
    }

    static void tuneFastBle(ClassLoader cl) {
        long now = SystemClock.elapsedRealtime();
        if (now - sLastTune < 30000) return;
        sLastTune = now;
        try {
            Class<?> bm = Class.forName("com.clj.fastble.BleManager", false, cl);
            Method getInstance = bm.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object inst = getInstance.invoke(null);
            if (inst == null) return;
            // Stock is 1 retry / 9s. More retries + a longer connect window help when the car
            // sleeps and wakes again; the watchdog is the real fallback.
            Method setRetry = bm.getDeclaredMethod("setReConnectCount", int.class, long.class);
            setRetry.setAccessible(true);
            setRetry.invoke(inst, 5, 3000L);
            Method setTime = bm.getDeclaredMethod("setConnectOverTime", long.class);
            setTime.setAccessible(true);
            setTime.invoke(inst, 15000L);
            Log.i(TAG, "FastBle retry policy updated");
        } catch (Throwable t) {
            Log.w(TAG, "tuneFastBle failed", t);
        }
    }

    private static Object field(Object obj, String name) throws Exception {
        Field f = obj.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(obj);
    }

    private static void tick() {
        Object m = sManager;
        if (m == null) return;

        boolean connected = false;
        try {
            Object v = field(m, "isConnected");
            connected = v instanceof Boolean && (Boolean) v;
        } catch (Throwable ignored) {}
        if (connected) {
            sConnected = true;
            sAttempts = 0;
            return;
        }
        sConnected = false;

        if (sForeground) return; // The app's own foreground reconnect flow is in charge.

        String mac = null;
        try {
            mac = (String) field(m, "tBoxMac");
        } catch (Throwable ignored) {}
        if (mac == null || mac.length() == 0) return;

        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) return;
        try {
            if (!adapter.isEnabled()) return;
        } catch (Throwable t) {
            return; // BLUETOOTH_CONNECT not granted yet
        }

        long now = SystemClock.elapsedRealtime();
        long interval;
        if (sAttempts < 6) {
            interval = 12000L;
        } else if (sAttempts < 14) {
            interval = 60000L;
        } else {
            interval = 300000L;
        }
        if (sLastAttempt != 0 && now - sLastAttempt < interval) return;

        // Do not stack a second scan on top of one that is already running.
        try {
            Class<?> bm = Class.forName("com.clj.fastble.BleManager", false,
                    m.getClass().getClassLoader());
            Method getInstance = bm.getDeclaredMethod("getInstance");
            getInstance.setAccessible(true);
            Object inst = getInstance.invoke(null);
            Method isScanning = bm.getDeclaredMethod("isScanning");
            isScanning.setAccessible(true);
            Object scanning = isScanning.invoke(inst);
            if (Boolean.TRUE.equals(scanning)) return;
        } catch (Throwable ignored) {}

        Runnable scan = null;
        try {
            Object v = field(m, "scanRunable");
            if (v instanceof Runnable) scan = (Runnable) v;
        } catch (Throwable ignored) {}
        if (scan == null) return;

        sLastAttempt = now;
        sAttempts++;
        Log.i(TAG, "BLE watchdog rescan #" + sAttempts + " mac=" + mac);
        scan.run();
    }
}
