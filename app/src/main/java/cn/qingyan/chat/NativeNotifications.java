package cn.qingyan.chat;

import android.app.Notification;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Process;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** No notification event processing or storage. A phone-approved request reads one snapshot. */
public final class NativeNotifications extends NotificationListenerService {
    static final String ACCESS = "如需使用，请在系统设置的「通知使用权」中允许 Lunacia，再单独批准本次操作。";
    private static NativeNotifications connected;

    @Override public void onListenerConnected() { connected=this; }

    @Override public void onListenerDisconnected() {
        if (connected==this) connected=null;
    }

    @Override public void onDestroy() {
        onListenerDisconnected();
        super.onDestroy();
    }

    // Called on the same main thread as the system callbacks.
    static String read(boolean media) {
        NativeNotifications service=connected;
        if (service==null) return null;
        return media ? service.playback() : service.summary();
    }

    /** Treat app-supplied labels as untrusted data. Never send a package ID as fallback. */
    private String label(String pkg) {
        PackageManager pm=getPackageManager();
        try {
            String name=pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString()
                    .replaceAll("[^\\p{L}\\p{M}\\p{N} ·+._-]","").trim();
            if (!name.isEmpty() && name.length()<=32) return name;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {}
        return "未识别应用";
    }

    private String details(MediaController controller, String state) {
        String prefix="媒体会话"+state+"，应用为「"+label(controller.getPackageName())+"」";
        MediaMetadata metadata=controller.getMetadata();
        String title=metadata==null ? null : metadata.getString(MediaMetadata.METADATA_KEY_TITLE);
        // A title can be a local file path, URL or an account identifier. Do not send partial paths.
        if (title==null || title.length()>64 || title.trim().isEmpty()
                || !title.matches("[\\p{L}\\p{M}\\p{N} ·+,'’()（）《》、，。！!?_-]+")
                || title.matches(".*\\p{N}{5,}.*")) return prefix+"。";
        return prefix+"，标题为「"+title.trim()+"」。";
    }

    private String playback() {
        MediaSessionManager sessions=getSystemService(MediaSessionManager.class);
        if (sessions==null) return null;
        ComponentName listener=new ComponentName(this,NativeNotifications.class);
        List<MediaController> controllers=sessions.getActiveSessions(listener);
        MediaController paused=null;
        for (MediaController c:controllers) {
            PlaybackState state=c.getPlaybackState();
            if (state==null) continue;
            if (state.getState()==PlaybackState.STATE_PLAYING)
                return details(c,"正在播放");
            if (paused==null && state.getState()==PlaybackState.STATE_PAUSED) paused=c;
        }
        return paused==null ? "未发现正在播放或已暂停的媒体会话。" :
                details(paused,"已暂停");
    }

    private static boolean shareable(Notification n) {
        if (n==null || n.visibility!=Notification.VISIBILITY_PUBLIC ||
                (n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_ONGOING_EVENT |
                        Notification.FLAG_FOREGROUND_SERVICE))!=0) return false;
        // Explicit category allowlist. Omit messages, calls, mail, system alerts and unknown categories.
        String c=n.category;
        return Notification.CATEGORY_SOCIAL.equals(c) || Notification.CATEGORY_PROMO.equals(c)
                || Notification.CATEGORY_RECOMMENDATION.equals(c) || Notification.CATEGORY_EVENT.equals(c)
                || Notification.CATEGORY_TRANSPORT.equals(c);
    }

    private String summary() {
        StatusBarNotification[] active=getActiveNotifications();
        if (active==null) return null;
        long now=System.currentTimeMillis();
        List<StatusBarNotification> recent=new ArrayList<>();
        for (StatusBarNotification item:active) {
            if (item==null || !Process.myUserHandle().equals(item.getUser())
                    || getPackageName().equals(item.getPackageName())) continue;
            long age=now-item.getPostTime();
            if (age>=0 && age<86_400_000L && shareable(item.getNotification())) recent.add(item);
        }
        if (recent.isEmpty()) return "近 24 小时仍在通知栏中的通知里，没有符合分享条件的公开通知。";
        recent.sort((a,b)->Long.compare(b.getPostTime(),a.getPostTime()));
        Map<String,Integer> counts=new LinkedHashMap<>();
        for (StatusBarNotification item:recent) {
            String pkg=item.getPackageName();
            if (counts.size()<5 || counts.containsKey(pkg)) counts.put(pkg,counts.getOrDefault(pkg,0)+1);
        }
        List<String> groups=new ArrayList<>();
        for (Map.Entry<String,Integer> e:counts.entrySet())
            groups.add("「"+label(e.getKey())+"」"+e.getValue()+" 条");
        return "近 24 小时仍在通知栏的可分享公开通知，最多列最近五个应用。"+String.join("，",groups)+"。";
    }
}
