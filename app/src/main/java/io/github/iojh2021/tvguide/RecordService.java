package io.github.iojh2021.tvguide;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Records in the background, independent of what is on the screen. */
public class RecordService extends Service {
    static final String STOP = "stop";
    static volatile boolean active;
    static volatile long startedAt;
    static volatile String result; // shown once by the screen

    private static volatile Recorder recorder;
    private PowerManager.WakeLock wake;
    private WifiManager.WifiLock wifi;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        if (i != null && STOP.equals(i.getAction())) {
            Recorder r = recorder;
            if (r != null) r.stop();
            if (!active) stopSelf();
            return START_NOT_STICKY;
        }
        Notification n = notice("در حال ضبط…", true);
        if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(2, n);
        if (i == null || active) {
            if (!active) stopSelf();
            return START_NOT_STICKY;
        }
        active = true;
        startedAt = System.currentTimeMillis();
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", i.getStringExtra("agent"));
        if (!text(i, "referrer").isEmpty()) headers.put("Referer", text(i, "referrer"));
        if (!text(i, "cookie").isEmpty()) headers.put("Cookie", text(i, "cookie"));
        recorder = new Recorder(headers);

        wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tvguide:record");
        wake.acquire(4 * 60 * 60 * 1000L);
        wifi = ((WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE))
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvguide:record");
        wifi.acquire();

        new Thread(() -> {
            String message;
            try { message = run(i); }
            catch (Exception e) { message = "ضبط ناموفق بود: " + e.getMessage(); }
            finish(message);
        }).start();
        return START_NOT_STICKY;
    }

    private static String text(Intent i, String key) {
        String s = i.getStringExtra(key);
        return s == null ? "" : s;
    }

    private String run(Intent i) throws Exception {
        File dir = new File(getExternalFilesDir(null), "rec");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no storage");
        String stamp = new SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(new Date());
        String name = text(i, "name").replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").trim() + " " + stamp;
        String url = text(i, "url"), sound = text(i, "audio");
        long limit = i.getIntExtra("minutes", 180) * 60_000L;
        Recorder r = recorder;

        File video = new File(dir, stamp + ".video"), audio = sound.isEmpty() ? null : new File(dir, stamp + ".audio");
        Thread second = null;
        final Exception[] soundError = new Exception[1];
        if (audio != null) {
            second = new Thread(() -> {
                try { r.record(sound, audio, limit); }
                catch (Exception e) { soundError[0] = e; }
            });
            second.start();
        }
        boolean fmp4;
        try { fmp4 = r.record(url, video, limit); }
        finally {
            r.stop();
            if (second != null) second.join();
        }

        getSystemService(NotificationManager.class).notify(2, notice("در حال آماده‌سازی فایل…", false));
        Uri folder = Uri.parse(text(i, "folder"));
        File mp4 = new File(dir, stamp + ".mp4");
        boolean withSound = audio != null && soundError[0] == null && audio.length() > 0;
        try {
            String kinds = Remux.toMp4(this, video, withSound ? audio : null, mp4, audio == null || withSound);
            save(folder, mp4, name + ".mp4", "video/mp4");
            video.delete();
            if (audio != null) audio.delete();
            mp4.delete();
            return "ضبط ذخیره شد: " + name + ".mp4"
                    + (audio != null && !withSound ? " (صدا دریافت نشد: " + soundError[0] + ")" : "")
                    + " [" + kinds + (audio != null ? "، صدای جدا" : "") + "]";
        } catch (IOException e) {
            // The codec does not fit in MP4: keep the broadcast data as it arrived.
            mp4.delete();
            String ext = fmp4 ? ".mp4" : ".ts", mime = fmp4 ? "video/mp4" : "video/mp2t";
            save(folder, video, name + ext, mime);
            if (withSound) save(folder, audio, name + " audio" + (fmp4 ? ".m4a" : ".aac"), fmp4 ? "audio/mp4" : "audio/aac");
            video.delete();
            if (audio != null) audio.delete();
            return "تبدیل به MP4 نشد؛ فایل اصلی ذخیره شد: " + name + ext + " (" + e.getMessage() + ")";
        }
    }

    private void save(Uri tree, File from, String name, String mime) throws Exception {
        Uri parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        Uri doc = DocumentsContract.createDocument(getContentResolver(), parent, mime, name);
        if (doc == null) throw new IllegalStateException("پوشه در دسترس نیست؛ دوباره انتخابش کنید");
        try (InputStream in = new FileInputStream(from); OutputStream out = getContentResolver().openOutputStream(doc)) {
            byte[] buf = new byte[65536];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
    }

    private void finish(String message) {
        result = message;
        active = false;
        recorder = null;
        if (wake != null && wake.isHeld()) wake.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        stopForeground(true);
        getSystemService(NotificationManager.class).notify(3, notice(message, false));
        stopSelf();
    }

    private Notification notice(String text, boolean canStop) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("record", "ضبط", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "record");
        } else b = new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_menu_save).setContentTitle("TV Guide").setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text));
        if (canStop) {
            PendingIntent stop = PendingIntent.getService(this, 4,
                    new Intent(this, RecordService.class).setAction(STOP),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, "پایان ضبط", stop).build());
        }
        return b.build();
    }
}
