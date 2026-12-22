package org.lanrender.offlinekit;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.AssetManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;

public class KitService extends Service {
    static final String ACTION_START = "org.lanrender.offlinekit.action.START";
    private static final String CHANNEL_ID = "kit";
    private static final int NOTIF_ID = 41;
    private static final String TAG = "LanRenderKit";
    private final Object notifyLock = new Object();
    private long lastNotifyAt;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Kit ZIP download", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Progress while the offline kit ZIP is built");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || !ACTION_START.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (KitState.running) {
            stopSelf();
            return START_NOT_STICKY;
        }
        final Uri uri = intent.getData();
        if (uri == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        KitState.startRun();
        Notification n = buildNotification("Starting kit ZIP...", 0, true);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, n);
        }
        lastNotifyAt = 0;
        Thread worker = new Thread(new Runnable() {
            public void run() {
                runBuild(uri);
            }
        }, "lanrender-kit-builder");
        worker.start();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void runBuild(Uri uri) {
        File root = new File(getCacheDir(), "kitbuild");
        File kitDir = new File(root, "kit");
        File tmpDir = new File(root, "tmp");
        boolean ok = false;
        String error = null;
        try {
            KitBuilder.deleteTree(root);
            if (!kitDir.mkdirs() && !kitDir.isDirectory()) {
                throw new IOException("Cannot create the work folder");
            }
            extractKitAssets(kitDir);
            if (!tmpDir.mkdirs() && !tmpDir.isDirectory()) {
                throw new IOException("Cannot create the temp folder");
            }
            long free = tmpDir.getUsableSpace();
            if (free > 0 && free < 400L * 1024L * 1024L) {
                throw new IOException("Not enough free app storage (" + (free >> 20) + " MiB). Free at least 400 MiB and try again.");
            }
            ContentResolver cr = getContentResolver();
            OutputStream raw = cr.openOutputStream(uri, "w");
            if (raw == null) {
                throw new IOException("Cannot open the selected file for writing");
            }
            try {
                BufferedOutputStream bos = new BufferedOutputStream(raw, 1 << 20);
                KitBuilder.build(bos, tmpDir, kitDir, new KitBuilder.Progress() {
                    public void update(String phase, long doneBytes, long totalBytes, int doneFiles, int totalFiles) {
                        onProgress(phase, doneBytes, totalBytes, doneFiles, totalFiles);
                    }
                }, new KitBuilder.CancelCheck() {
                    public boolean isCancelled() {
                        return KitState.cancelRequested;
                    }
                });
                bos.flush();
                ok = true;
            } finally {
                try {
                    raw.close();
                } catch (IOException ignored) {
                }
            }
        } catch (KitBuilder.CancelledException ce) {
            error = "Cancelled.";
        } catch (Exception e) {
            Log.e(TAG, "Kit build failed", e);
            error = e.getMessage() == null ? e.toString() : e.getMessage();
            if (error.length() > 300) {
                error = error.substring(0, 300) + "...";
            }
        } finally {
            KitBuilder.deleteTree(root);
            if (!ok) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {
                }
            }
        }

        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        Notification finalNotification;
        if (ok) {
            KitState.finishSuccess();
            finalNotification = new Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Kit ZIP saved")
                    .setContentText("Copy it to the Windows 11 PC, unzip it, run START-HERE.bat, then use its one-line pairing command.")
                    .setContentIntent(contentIntent())
                    .setAutoCancel(true)
                    .build();
        } else {
            KitState.finishError(error == null ? "Stopped." : error);
            finalNotification = new Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("Kit ZIP not created")
                    .setContentText(KitState.error)
                    .setStyle(new Notification.BigTextStyle().bigText(KitState.error))
                    .setContentIntent(contentIntent())
                    .setAutoCancel(true)
                    .build();
        }
        stopForeground(true);
        nm.notify(NOTIF_ID, finalNotification);
        stopSelf();
    }

    private void extractKitAssets(File kitDir) throws IOException {
        AssetManager am = getAssets();
        for (String name : KitBuilder.KIT_FILES) {
            InputStream in = am.open(name);
            FileOutputStream out = new FileOutputStream(new File(kitDir, name));
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
            } finally {
                try {
                    out.close();
                } finally {
                    in.close();
                }
            }
        }
    }

    private void onProgress(String phase, long doneBytes, long totalBytes, int doneFiles, int totalFiles) {
        KitState.phase = phase == null ? "" : phase;
        KitState.doneBytes = doneBytes;
        KitState.totalBytes = totalBytes;
        KitState.doneFiles = doneFiles;
        KitState.totalFiles = totalFiles;
        long now = SystemClock.elapsedRealtime();
        if (now - lastNotifyAt < 700 && doneFiles < totalFiles) {
            return;
        }
        lastNotifyAt = now;
        synchronized (notifyLock) {
            if (!KitState.running) {
                return;
            }
            int permille = 0;
            boolean indeterminate = totalBytes <= 0;
            if (!indeterminate) {
                permille = (int) Math.min(1000L, (doneBytes * 1000L) / totalBytes);
            }
            String text = KitState.phase;
            if (!indeterminate) {
                text = text + "  (" + mib(doneBytes) + " / " + mib(totalBytes) + " MiB)";
            }
            Notification n = buildNotification(text, permille, indeterminate);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, n);
        }
    }

    private Notification buildNotification(String text, int permille, boolean indeterminate) {
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("LAN Render offline kit")
                .setContentText(text)
                .setContentIntent(contentIntent())
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        if (indeterminate) {
            b.setProgress(0, 0, true);
        } else {
            b.setProgress(1000, permille, false);
        }
        return b.build();
    }

    private PendingIntent contentIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static String mib(long bytes) {
        return String.format(Locale.US, "%.0f", bytes / 1048576.0);
    }
}
