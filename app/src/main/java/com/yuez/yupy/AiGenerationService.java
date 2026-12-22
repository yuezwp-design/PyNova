package com.yuez.yupy;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Foreground keep-alive for one AI generation turn. The turn itself
 * runs on AiActivity's process-wide session executor; this service
 * only stops Android from treating the process as idle background
 * work while tools jump between pages (or the user leaves the app),
 * which previously let the system destroy AiActivity / kill the
 * process mid-turn and the chat never came back. Started when a
 * turn begins (chat is foreground then, so FGS start is legal) and
 * stopped on every terminal path (done / error / stop / failure).
 */
public class AiGenerationService extends Service {

    private static final String CHANNEL = "yupy_ai_gen";
    private PowerManager.WakeLock wakeLock;
    private static final int NOTIF_ID = 1002;

    public static void start(Context ctx) {
        try {
            Intent intent = new Intent(ctx, AiGenerationService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } catch (Exception ignored) {
            // Keep-alive is best-effort; generation still runs.
        }
    }

    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, AiGenerationService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            NotificationManager manager = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager != null && Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(new NotificationChannel(
                        CHANNEL, I18n.t(this, "AI 生成"), NotificationManager.IMPORTANCE_LOW));
            }
            Intent open = new Intent(this, AiActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL)
                    : new Notification.Builder(this);
            Notification notification = builder
                    .setSmallIcon(R.drawable.ic_sparkle)
                    .setContentTitle(I18n.t(this, "AI 正在生成"))
                    .setContentText(I18n.t(this, "跳页检查中，执行完自动回到 AI 对话"))
                    .setContentIntent(pending)
                    .setOngoing(true)
                    .build();
            // Partial wake lock for the turn: screen-off / doze
            // froze the network thread mid-stream on long
            // self-checks, which looked like random interruption.
            try {
                PowerManager pm = (PowerManager)
                        getSystemService(POWER_SERVICE);
                if (pm != null) {
                    if (wakeLock != null && wakeLock.isHeld()) {
                        wakeLock.release();
                    }
                    wakeLock = pm.newWakeLock(
                            PowerManager.PARTIAL_WAKE_LOCK,
                            "PyNova:ai-generation");
                    wakeLock.setReferenceCounted(false);
                    wakeLock.acquire(30 * 60 * 1000L);
                }
            } catch (Exception ignored) {
            }
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, notification);
            }
        } catch (Exception e) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        wakeLock = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
