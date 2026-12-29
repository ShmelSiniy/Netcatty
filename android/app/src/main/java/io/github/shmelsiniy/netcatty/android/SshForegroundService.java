package io.github.shmelsiniy.netcatty.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.wifi.WifiManager;
import android.os.IBinder;
import android.os.PowerManager;

/** Keeps the app process eligible to run while interactive SSH sessions are open. */
public final class SshForegroundService extends Service {
    private static final String CHANNEL = "ssh_sessions";
    private static boolean startPending;
    private static boolean stopRequested;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private ConnectivityManager.NetworkCallback networkCallback;

    static void start(Context context) {
        stopRequested = false;
        startPending = true;
        try {
            context.startForegroundService(new Intent(context, SshForegroundService.class));
        } catch (RuntimeException refused) {
            startPending = false;
        }
    }

    static void stop(Context context) {
        if (startPending) stopRequested = true;
        else context.stopService(new Intent(context, SshForegroundService.class));
    }

    @Override public void onCreate() {
        super.onCreate();
        Lang.init(this);
        watchNetwork();
    }

    private void watchNetwork() {
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            private Network current;

            @Override public void onAvailable(Network network) {
                if (current != null && !current.equals(network)) {
                    BackgroundTrace.recordNetworkChange(android.os.SystemClock.elapsedRealtime());
                }
                current = network;
            }

            @Override public void onLost(Network network) {
                BackgroundTrace.recordNetworkChange(android.os.SystemClock.elapsedRealtime());
            }
        };
        try {
            getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(callback);
            networkCallback = callback;
        } catch (RuntimeException refused) {
            networkCallback = null;
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, Tr.t("SSH sessions"), NotificationManager.IMPORTANCE_LOW));
        Intent launch = new Intent(this, MainActivity.class)
                .setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, 0, launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.netcatty_icon)
                .setContentTitle("Netcatty SSH")
                .setContentText(Tr.t("SSH sessions are active"))
                .setContentIntent(open).setOngoing(true).build();
        startForeground(41, notification);
        startPending = false;
        if (stopRequested) {
            stopRequested = false;
            stopSelf();
        } else {
            holdLocks();
        }
        return START_NOT_STICKY;
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        MainActivity.closeAll();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        releaseLocks();
        if (networkCallback != null) {
            getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback);
            networkCallback = null;
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void holdLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "netcatty:ssh");
            wakeLock.setReferenceCounted(false);
        }
        if (wifiLock == null) {
            wifiLock = getApplicationContext().getSystemService(WifiManager.class)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "netcatty:ssh");
            wifiLock.setReferenceCounted(false);
        }
        wakeLock.acquire();
        wifiLock.acquire();
    }

    private void releaseLocks() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
