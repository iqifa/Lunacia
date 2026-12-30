package cn.qingyan.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import java.util.Arrays;
import java.util.function.BooleanSupplier;

/** One opted-in media projection. No virtual display, file, AudioSource or microphone fallback. */
public final class PlaybackCaptureService extends Service {
    private static final String CHANNEL="lunacia_media";
    private static final int ID=4903, RATE=16000;
    private static volatile PlaybackCaptureService active;
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private String session, pkg;
    private int uid;
    private final MediaProjection.Callback callback=new MediaProjection.Callback() {
        @Override public void onStop() { finishSession("已收回系统媒体授权。"); }
    };

    static void begin(Context context,String session,String pkg,Intent consent) {
        if (consent==null || active!=null) throw new IllegalStateException();
        context.startForegroundService(new Intent(context,PlaybackCaptureService.class)
                .putExtra("session",session).putExtra("pkg",pkg).putExtra("consent",consent));
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        if (intent==null) { stopSelf(startId); return START_NOT_STICKY; }
        String requested=intent.getStringExtra("session");
        if ("stop".equals(intent.getAction())) {
            if (session!=null && session.equals(requested)) finishSession("已从通知中停止。");
            else if (active==null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        String app=intent.getStringExtra("pkg");
        if (!ScreenTaskService.audioAllowed(requested,app) || active!=null) {
            if (active==null) stopSelf(startId);
            return START_NOT_STICKY;
        }
        session=requested;
        pkg=app;
        try {
            NotificationManager manager=getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"应用媒体观察",NotificationManager.IMPORTANCE_LOW));
            PendingIntent stop=PendingIntent.getService(this,ID,new Intent(this,PlaybackCaptureService.class)
                    .setAction("stop").putExtra("session",session),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            Notification note=new Notification.Builder(this,CHANNEL)
                    .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true)
                    .setContentTitle("Lunacia · 已允许应用内声音")
                    .setContentText("观察时采样，点击停止本次操控").setContentIntent(stop)
                    .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    .addAction(new Notification.Action.Builder(null,"停止操控",stop).build()).build();
            startForeground(ID,note,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            ApplicationInfo info=getPackageManager().getApplicationInfo(pkg,0);
            uid=info.uid;
            String[] associated=getPackageManager().getPackagesForUid(uid);
            if (uid<10000 || associated==null || associated.length!=1 || !pkg.equals(associated[0])
                    || getPackageManager().getPackageInfo(pkg,0).sharedUserId!=null) throw new SecurityException();
            Intent consent=intent.getParcelableExtra("consent",Intent.class);
            projection=getSystemService(MediaProjectionManager.class).getMediaProjection(android.app.Activity.RESULT_OK,consent);
            projection.registerCallback(callback,main);
            active=this;
        } catch (Exception unavailable) {
            finishSession("系统未允许仅采集这个应用的声音。可取消声音后重试。");
        }
        return START_NOT_STICKY;
    }

    private void finishSession(String why) {
        if (ScreenTaskService.audioAllowed(session,pkg)) ScreenTaskService.stop(why);
        closeProjection();
        stopSelf();
    }

    static void end(String id) {
        PlaybackCaptureService service=active;
        if (service!=null && service.session.equals(id)) {
            service.closeProjection();
            service.stopSelf();
        }
    }

    private void closeProjection() {
        if (active==this) active=null;
        MediaProjection current=projection;
        projection=null;
        if (current!=null) {
            try { current.unregisterCallback(callback); } catch (RuntimeException ignored) { }
            try { current.stop(); } catch (RuntimeException ignored) { }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
    }

    @Override public void onDestroy() {
        boolean lost=active==this;
        closeProjection();
        if (lost && ScreenTaskService.audioAllowed(session,pkg)) ScreenTaskService.stop("系统已结束媒体采集。");
        super.onDestroy();
    }

    // Worker thread. The caller checks the current window and lease throughout this capture.
    static String sample(String id,String pkg,long until,BooleanSupplier valid) {
        PlaybackCaptureService service=active;
        if (service==null || !service.session.equals(id) || !service.pkg.equals(pkg)) return "";
        AudioRecord record=null;
        byte[] raw=new byte[6*RATE*2];
        try {
            AudioPlaybackCaptureConfiguration config=new AudioPlaybackCaptureConfiguration.Builder(service.projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUid(service.uid).build();
            int mono=AudioFormat.CHANNEL_IN_MONO,pcm=AudioFormat.ENCODING_PCM_16BIT;
            int minimum=AudioRecord.getMinBufferSize(RATE,mono,pcm);
            if (minimum<1 || !valid.getAsBoolean() || active!=service) return "";
            record=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(config)
                    .setAudioFormat(new AudioFormat.Builder().setEncoding(pcm).setChannelMask(mono).setSampleRate(RATE).build())
                    .setBufferSizeInBytes(Math.max(minimum*2,32000)).build();
            record.startRecording();
            int size=0;
            while (size<raw.length && SystemClock.elapsedRealtime()<until) {
                if (active!=service || !valid.getAsBoolean()) return "";
                int n=record.read(raw,size,Math.min(6400,raw.length-size),AudioRecord.READ_NON_BLOCKING);
                if (n<0) return "";
                size+=n;
                if (n==0) SystemClock.sleep(80);
            }
            if (!MediaEvidence.audible(raw,size) || active!=service || !valid.getAsBoolean()) return "";
            return Base64.encodeToString(raw,0,size,Base64.NO_WRAP);
        } catch (RuntimeException blocked) {
            return "";
        } finally {
            if (record!=null) {
                try { record.stop(); } catch (RuntimeException ignored) { }
                record.release();
            }
            Arrays.fill(raw,(byte)0);
        }
    }
}
