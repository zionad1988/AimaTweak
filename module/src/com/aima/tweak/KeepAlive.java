package com.aima.tweak;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

final class KeepAlive {
    private static final String TAG = "AimaTweak";
    private static volatile long sLastStart;
    private static volatile long sLastErrorLog;

    private KeepAlive() {}

    static void start(Context ctx, String reason) {
        if (ctx == null) return;
        long now = System.currentTimeMillis();
        // Avoid hammering startForegroundService on every callback.
        if (now - sLastStart < 5000) return;
        try {
            Intent i = new Intent();
            i.setClassName("com.adb.useroperation", "io.flutter.plugins.HeartbeatService");
            // Only used to keep the process + wake lock alive. The heartbeat itself can be slow.
            i.putExtra("interval", 600000L);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
            sLastStart = now;
            Log.i(TAG, "HeartbeatService start requested (" + reason + ")");
        } catch (Throwable t) {
            // Background FGS start restriction on Android 12+. The next onResume/onBleStatus retries.
            if (now - sLastErrorLog > 30000) {
                sLastErrorLog = now;
                Log.w(TAG, "start HeartbeatService failed (" + reason + ")", t);
            }
        }
    }
}
