package io.github.shmelsiniy.netcatty.android;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

/** Keeps the app process eligible to run while interactive SSH sessions are open. */
public final class SshForegroundService extends Service {
    private static final String CHANNEL = "ssh_sessions";
    private static boolean startPending;
    private static boolean stopRequested;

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
        }
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
