package io.github.iojh2021.tvguide;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;

/** Keeps the player alive while another app is in front, with controls in the notification. */
public class PlaybackService extends Service {
    private static final String TOGGLE = "toggle", STOP = "stop";

    interface Controls {
        void toggle();
        void stopPlayback();
    }

    static Controls controls;
    private static PlaybackService instance;
    private static String title = "";
    private static boolean playing, wanted;
    private MediaSession session;

    static void show(Context context, String name, boolean isPlaying) {
        title = name;
        playing = isPlaying;
        wanted = true;
        if (instance != null) { instance.post(); return; }
        Intent i = new Intent(context, PlaybackService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
            else context.startService(i);
        } catch (RuntimeException e) {
            android.util.Log.w("TVGuide", "background playback not allowed", e);
        }
    }

    static void hide() {
        wanted = false;
        if (instance != null) {
            instance.stopForeground(true);
            instance.stopSelf();
            instance = null;
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        session = new MediaSession(this, "tvguide");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (!playing && controls != null) controls.toggle(); }
            @Override public void onPause() { if (playing && controls != null) controls.toggle(); }
            @Override public void onStop() { if (controls != null) controls.stopPlayback(); }
        });
        session.setActive(true);
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        String action = i == null ? null : i.getAction();
        if (TOGGLE.equals(action) && controls != null) controls.toggle();
        else if (STOP.equals(action) && controls != null) controls.stopPlayback();
        else {
            instance = this;
            post(); // a started foreground service must show its notification, even if stopping at once
            if (!wanted || controls == null) hide();
        }
        return START_NOT_STICKY;
    }

    private PendingIntent command(String action, int code) {
        return PendingIntent.getService(this, code, new Intent(this, PlaybackService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void post() {
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build());
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager.class).createNotificationChannel(
                    new NotificationChannel("play", "پخش", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "play");
        } else b = new Notification.Builder(this);
        Intent open = new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER);
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText("TV Guide")
                .setContentIntent(PendingIntent.getActivity(this, 1, open,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(new Notification.Action.Builder(
                        playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "مکث" : "پخش", command(TOGGLE, 2)).build())
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "بستن", command(STOP, 3)).build())
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1));
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        else startForeground(1, b.build());
    }

    /* Swiping the app away from recent apps ends playback. */
    @Override public void onTaskRemoved(Intent rootIntent) {
        if (controls != null) controls.stopPlayback();
        hide();
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        session.release();
        super.onDestroy();
    }
}
