package app.tvfiles;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import app.tvfiles.ui.MainActivity;

/** Keeps the process, CPU and Wi-Fi awake during transfers, sharing or background receiving. */
public final class TransferService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    private final Runnable check = new Runnable() {
        @Override public void run() {
            // A computer may start using the shared page at any moment, so stay reachable.
            boolean busy = !App.get().jobs().active().isEmpty() || App.get().web().on();
            hold(busy);
            if (!busy && !App.get().settings().background()) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
            } else {
                handler.postDelayed(this, 2000);
            }
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        wake = getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvfiles:transfer");
        wake.setReferenceCounted(false);
        wifi = getApplicationContext().getSystemService(WifiManager.class)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "tvfiles:transfer");
        wifi.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(
                new NotificationChannel("transfers", "Transfers", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, "transfers")
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle("TV Files")
                .setContentText("Transferring, sharing or ready to receive")
                .setContentIntent(open)
                .setOngoing(true)
                .build();
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (RuntimeException e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        handler.removeCallbacks(check);
        handler.postDelayed(check, 1000);
        return START_NOT_STICKY;
    }

    private void hold(boolean on) {
        if (on) {
            wake.acquire(10 * 60 * 1000L);
            wifi.acquire();
        } else {
            if (wake.isHeld()) wake.release();
            if (wifi.isHeld()) wifi.release();
        }
    }

    @Override public void onDestroy() {
        handler.removeCallbacks(check);
        hold(false);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
