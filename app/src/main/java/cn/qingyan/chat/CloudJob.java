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

/** The periodic fallback and the live connection share one notification cursor. */
public final class CloudJob extends JobService {
    private static final String CHANNEL = "cloud_messages_v3";
    private static final String ONLINE = "cloud_online_v3";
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

    private static void channels(Context ctx) {
        NotificationManager manager = ctx.getSystemService(NotificationManager.class);
        NotificationChannel channel = new NotificationChannel(CHANNEL,"她的消息与申请",
                NotificationManager.IMPORTANCE_HIGH);
        channel.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        manager.createNotificationChannel(channel);
        NotificationChannel online = new NotificationChannel(ONLINE,"在线状态（可折叠隐藏图标）",
                NotificationManager.IMPORTANCE_MIN);
        online.setSound(null,null);
        online.enableVibration(false);
        online.enableLights(false);
        online.setShowBadge(false);
        manager.createNotificationChannel(online);
    }

    static void schedule(Context ctx) throws Exception {
        channels(ctx);
        if (!allowed(ctx)) throw new StudyRemote.Problem("请在系统设置中允许 Lunacia 的云端新消息通知。");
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
                if (profile == null || !profile.enabled) return;
                channels(this);
                sync(this,profile,request);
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

    private static PendingIntent openChat(Context ctx) {
        Intent open = new Intent(ctx,MainActivity.class).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(ctx,ID,open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static Notification online(Context ctx) {
        channels(ctx);
        return new Notification.Builder(ctx,ONLINE)
                .setSmallIcon(android.R.drawable.stat_notify_chat)
                .setContentTitle("Lunacia · 实时陪伴在线")
                .setContentIntent(openChat(ctx)).setOnlyAlertOnce(true).setOngoing(true).build();
    }

    @SuppressLint("MissingPermission")
    static void sync(Context ctx, CloudProfile profile, StudyRemote request) throws Exception {
        if (CloudStreamService.visible() || request.cancelled() || !allowed(ctx)) return;
        String session = Build.VERSION.SDK_INT >= 34 ? ScreenTaskService.sessionFor(profile) : null;
        JSONObject response = request.request(profile.origin,profile.token,new JSONObject().put("op","sync"));
        if (session != null) ScreenTaskService.reconcile(session,response);
        CloudInbox inbox = new CloudInbox(response,System.currentTimeMillis());
        if (!inbox.shouldNotify(profile.seen)) return;
        synchronized (CloudProfile.class) {
            CloudProfile fresh = CloudProfile.load(ctx);
            if (request.cancelled() || CloudStreamService.visible() || !profile.matches(fresh) ||
                    !fresh.enabled || !allowed(ctx) || !inbox.shouldNotify(fresh.seen)) return;
            String text = inbox.pending > fresh.seen ? "有新的手机操控申请，点按查看。" : "收到她的新消息，点按查看。";
            Notification notification = new Notification.Builder(ctx,CHANNEL)
                    .setSmallIcon(android.R.drawable.stat_notify_chat).setContentTitle("Lunacia")
                    .setContentText(text).setCategory(Notification.CATEGORY_MESSAGE)
                    .setVisibility(Notification.VISIBILITY_PRIVATE).setAutoCancel(true)
                    .setContentIntent(openChat(ctx)).build();
            ctx.getSystemService(NotificationManager.class).notify(ID,notification);
            CloudProfile.save(ctx,new CloudProfile(fresh.origin,fresh.token,true,inbox.newest));
        }
    }
}
