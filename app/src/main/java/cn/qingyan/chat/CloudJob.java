package cn.qingyan.chat;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;

/** Explicit opt-in polling. This component cannot execute phone requests. */
public final class CloudJob extends JobService {
    private static final String CHANNEL = "cloud_messages_v2";
    static final String OPEN = "cn.qingyan.chat.OPEN_CLOUD";
    private static final int ID = 2103;
    private volatile StudyRemote current;

    static boolean allowed(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(CHANNEL);
        return manager.areNotificationsEnabled() &&
                (channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE);
    }

    static void schedule(Context ctx) throws Exception {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "云端新消息",
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        ctx.getSystemService(NotificationManager.class).createNotificationChannel(channel);
        if (!allowed(ctx)) throw new StudyRemote.Problem("请在系统设置中允许轻言的云端新消息通知。");
        JobInfo job = new JobInfo.Builder(ID, new ComponentName(ctx, CloudJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60 * 1000L).setPersisted(true).build();
        if (ctx.getSystemService(JobScheduler.class).schedule(job) != JobScheduler.RESULT_SUCCESS)
            throw new StudyRemote.Problem("系统暂时无法启用定期同步，请稍后再试。");
    }

    static void disable(Context ctx) {
        ctx.getSystemService(JobScheduler.class).cancel(ID);
        clear(ctx);
    }

    static void clear(Context ctx) {
        ctx.getSystemService(NotificationManager.class).cancel(ID);
    }

    @Override public boolean onStartJob(JobParameters params) {
        StudyRemote request = new StudyRemote();
        current = request;
        new Thread(() -> {
            try {
                CloudProfile profile = CloudProfile.load(this);
                if (profile == null || !profile.enabled || !allowed(this)) return;
                JSONObject response = request.request(profile.origin,profile.token,new JSONObject().put("op","sync"));
                if (response.optBoolean("quiet")) return;
                synchronized (CloudProfile.class) {
                    CloudProfile fresh = CloudProfile.load(this);
                    if (current != request || !profile.matches(fresh) || !fresh.enabled
                            || !allowed(this) || CloudProfile.newest(response) <= fresh.seen) return;
                    notifyGeneric();
                    CloudProfile.markSeen(this,fresh,response);
                }
            } catch (Exception ignored) {
                // No retries or account details in notifications. Wait until the next scheduled poll.
            } finally {
                new Handler(Looper.getMainLooper()).post(() -> {
                    if (current == request) {
                        current = null;
                        jobFinished(params,false);
                    }
                });
            }
        }, "cloud-inbox").start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        StudyRemote request = current;
        current = null;
        if (request != null) request.cancel();
        return false;
    }

    @SuppressLint("MissingPermission")
    private void notifyGeneric() {
        if (!allowed(this)) return;
        Intent open = new Intent(this,MainActivity.class).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent click = PendingIntent.getActivity(this,ID,open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this,CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("轻言")
                .setContentText("有一条新消息，打开轻言查看。")
                .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
                .setContentIntent(click).build();
        getSystemService(NotificationManager.class).notify(ID,notification);
    }
}
