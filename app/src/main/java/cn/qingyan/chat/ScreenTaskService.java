package cn.qingyan.chat;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Android 14+ executor for a single, already approved cloud session. */
public final class ScreenTaskService extends AccessibilityService {
    private static volatile ScreenTaskService bound;
    private static Runnable listener;
    private volatile Run current;

    static boolean connected() { return bound != null; }
    static boolean running() {
        ScreenTaskService service = bound;
        return service != null && service.current != null;
    }

    static void setListener(Runnable observer) { listener = observer; }

    private static void changed() {
        if (listener != null) listener.run();
    }

    // Starting, ending and updating the overlay all happen on the main thread.
    static boolean beginCloud(Context context, String origin, String token, String sessionId,
                              String goal, String target, Runnable completion) {
        ScreenTaskService service = bound;
        if (Build.VERSION.SDK_INT < 34 || Looper.myLooper() != Looper.getMainLooper()
                || service == null || service.current != null || context == null
                || sessionId == null || sessionId.isEmpty()) return false;
        Run run = service.new Run(origin,token,sessionId,completion);
        service.current = run;
        try {
            service.listen(true);
            service.registerReceiver(run.screenOff,new IntentFilter(Intent.ACTION_SCREEN_OFF),RECEIVER_NOT_EXPORTED);
            run.overlay = new ScreenOverlay(service,() -> run.abort("用户结束了操控。"));
            run.main.postDelayed(run.timeout,ScreenGuard.DURATION_MS);
            run.open(target == null || target.trim().isEmpty() ? goal : target,true);
            changed();
            return true;
        } catch (RuntimeException failure) {
            run.release();
            return false; // Caller closes the approved session if local setup failed.
        }
    }

    static boolean stop(String reason) {
        if (!running()) return false;
        bound.current.abort(reason);
        return true;
    }

    // Capture the local session before sync. A slow job from an earlier session or account
    // must never dismiss a newly approved prompt.
    static String sessionFor(CloudProfile profile) {
        ScreenTaskService service = bound;
        Run run = service == null ? null : service.current;
        return run != null && run.origin.equals(profile.origin) && run.token.equals(profile.token)
                ? run.guard.sessionId : null;
    }

    static void reconcile(String sessionId, JSONObject data) {
        JSONObject screen = data.optJSONObject("screen");
        if (screen != null && "running".equals(screen.optString("status"))
                && sessionId.equals(screen.optString("sessionId"))) return;
        ScreenTaskService service = bound;
        Run run = service == null ? null : service.current;
        if (run != null && sessionId.equals(run.guard.sessionId)) run.main.post(run::done);
    }

    @Override protected void onServiceConnected() {
        bound = this;
        listen(false);
        changed();
    }

    private void listen(boolean enable) {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return;
        int flags = AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        info.flags = enable ? info.flags | flags : info.flags & ~flags;
        info.eventTypes = enable ? AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                | AccessibilityEvent.TYPE_WINDOWS_CHANGED : 0;
        setServiceInfo(info);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() {
        if (current != null) current.abort("无障碍服务已中断。");
    }

    @Override public boolean onUnbind(Intent intent) {
        disconnect();
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        disconnect();
        super.onDestroy();
    }

    private void disconnect() {
        if (bound == this) bound = null;
        if (current != null) current.abort("无障碍服务已断开。");
        else changed();
    }

    private static final Map<String,String[]> ALIASES = new HashMap<>();
    static {
        ALIASES.put("微信", new String[]{"com.tencent.mm","wechat"});
        ALIASES.put("wechat", new String[]{"com.tencent.mm","微信"});
        ALIASES.put("b站", new String[]{"tv.danmaku.bili","哔哩哔哩","bilibili"});
        ALIASES.put("哔哩哔哩", new String[]{"tv.danmaku.bili","bilibili"});
        ALIASES.put("bilibili", new String[]{"tv.danmaku.bili","哔哩哔哩"});
        ALIASES.put("高德", new String[]{"com.autonavi.minimap","高德地图"});
        ALIASES.put("地图", new String[]{"com.autonavi.minimap","com.baidu.BaiduMap","com.google.android.apps.maps"});
        ALIASES.put("maps", new String[]{"com.autonavi.minimap","com.baidu.BaiduMap","com.google.android.apps.maps"});
        ALIASES.put("天气", new String[]{"com.coloros.weather2","weather"});
        ALIASES.put("小红书", new String[]{"com.xingin.xhs"});
        ALIASES.put("抖音", new String[]{"com.ss.android.ugc.aweme"});
        ALIASES.put("qq", new String[]{"com.tencent.mobileqq"});
        ALIASES.put("知乎", new String[]{"com.zhihu.android"});
        ALIASES.put("美团", new String[]{"com.sankuai.meituan"});
        ALIASES.put("淘宝", new String[]{"com.taobao.taobao"});
        ALIASES.put("京东", new String[]{"com.jingdong.app.mall"});
        ALIASES.put("识货", new String[]{"com.hupu.shihuo"});
        ALIASES.put("虎扑", new String[]{"com.hupu.games"});
        ALIASES.put("闹钟", new String[]{"com.coloros.alarmclock","clock","alarm"});
        ALIASES.put("时钟", new String[]{"com.coloros.alarmclock","clock"});
        ALIASES.put("clock", new String[]{"com.coloros.alarmclock","闹钟","时钟"});
        ALIASES.put("浏览器", new String[]{"com.heytap.browser","com.android.chrome","browser"});
        ALIASES.put("browser", new String[]{"com.heytap.browser","com.android.chrome","浏览器"});
        ALIASES.put("日历", new String[]{"com.coloros.calendar","calendar"});
        ALIASES.put("设置", new String[]{"com.android.settings"});
    }

    /** Match launcher activities only. Ambiguous goals can be resolved by the next cloud step. */
    private Intent resolveLaunch(String query) {
        if (query == null || query.trim().isEmpty()) return null;
        String q = query.trim().toLowerCase(Locale.ROOT);
        PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        String[] hints = ALIASES.get(q);
        ComponentName match = null;
        int best = 0;
        for (ResolveInfo info : pm.queryIntentActivities(launcher,PackageManager.ResolveInfoFlags.of(0))) {
            if (info.activityInfo == null) continue;
            String pkg = info.activityInfo.packageName;
            String label = info.loadLabel(pm).toString().trim().toLowerCase(Locale.ROOT);
            int score = 0;
            if (pkg.equalsIgnoreCase(q)) score = 100;
            else if (label.equals(q)) score = 90;
            else if (hints != null) {
                for (String hint : hints) {
                    if (pkg.equalsIgnoreCase(hint) || label.equalsIgnoreCase(hint)) { score = 80; break; }
                }
            } else if (label.length() >= 2 && (q.startsWith("打开" + label) || q.startsWith("进入" + label))) {
                score = Math.min(70,label.length());
            }
            if (score > best) {
                best = score;
                match = new ComponentName(pkg,info.activityInfo.name);
            }
        }
        return match == null ? null : Intent.makeMainActivity(match)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    private final class Run {
        final Handler main = new Handler(Looper.getMainLooper());
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final StudyRemote remote = new StudyRemote();
        final String origin, token;
        final ScreenGuard guard;
        final Runnable completion;
        final Runnable timeout = () -> abort("已达 8 分钟上限。");
        final BroadcastReceiver screenOff = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { abort("已息屏，停止操控。"); }
        };
        ScreenOverlay overlay;
        String lastResult = "";
        int captureId;

        Run(String origin, String token, String sessionId, Runnable completion) {
            this.origin = origin;
            this.token = token;
            this.guard = new ScreenGuard(sessionId,SystemClock.elapsedRealtime());
            this.completion = completion;
        }

        void release() {
            current = null;
            main.removeCallbacksAndMessages(null);
            remote.cancel();
            // A queued JPEG conversion still owns its HardwareBuffer and must close it.
            worker.shutdown();
            if (overlay != null) overlay.remove();
            try { unregisterReceiver(screenOff); } catch (RuntimeException ignored) { }
            try { listen(false); } catch (RuntimeException ignored) { }
            changed();
        }

        void done() {
            if (current != this) return;
            release();
            Toast.makeText(ScreenTaskService.this,"Lunacia 已结束操控",Toast.LENGTH_SHORT).show();
            if (completion != null) completion.run();
        }

        void abort(String reason) {
            if (current != this) return;
            release();
            // Never queue stop behind a stalled screen_step or a service-owned executor.
            new Thread(() -> {
                try {
                    JSONObject stop = new JSONObject().put("op","screen_stop")
                            .put("sessionId",guard.sessionId).put("reason",reason);
                    new StudyRemote().request(origin,token,stop);
                } catch (Exception failure) {
                    main.post(() -> Toast.makeText(ScreenTaskService.this,
                            "本机已停止，请回到聊天确认云端状态。",Toast.LENGTH_SHORT).show());
                } finally {
                    if (completion != null) main.post(completion);
                }
            },"cloud-screen-stop").start();
            Toast.makeText(ScreenTaskService.this,reason,Toast.LENGTH_SHORT).show();
        }

        boolean alive() {
            if (current != this) return false;
            try {
                if (guard.expired(SystemClock.elapsedRealtime())) timeout.run();
                else if (!getSystemService(PowerManager.class).isInteractive()
                        || getSystemService(KeyguardManager.class).isKeyguardLocked())
                    abort("已锁屏，停止操控。");
            } catch (RuntimeException failure) {
                abort("无法检查屏幕状态，停止操控。");
            }
            return current == this;
        }

        void open(String name, boolean initial) {
            worker.execute(() -> {
                Intent resolved;
                try { resolved = resolveLaunch(name); }
                catch (RuntimeException unavailable) { resolved = null; }
                Intent launch = resolved;
                main.post(() -> {
                    if (!alive()) return;
                    try {
                        if (launch != null) {
                            startActivity(launch);
                            lastResult = "已请求打开 " + launch.getComponent().getPackageName();
                        } else if (initial) {
                            lastResult = performGlobalAction(GLOBAL_ACTION_HOME) ? "已返回桌面" : "保持当前画面";
                        } else lastResult = "open_app 未找到应用";
                    } catch (RuntimeException unavailable) { lastResult = "无法打开应用"; }
                    main.postDelayed(this::capture,1300);
                });
            });
        }

        void capture() {
            if (!alive()) return;
            if (!guard.beginRound(SystemClock.elapsedRealtime())) {
                abort("已达到操控上限。");
                return;
            }
            overlay.status(guard.round(),"正在看屏");
            worker.execute(() -> {
                try {
                    ScreenWindow frame = ScreenWindow.inspect(ScreenTaskService.this);
                    main.post(() -> screenshot(frame,frame.id < 0));
                } catch (RuntimeException failure) { main.post(() -> abort("无法读取当前窗口。")); }
            });
        }

        void screenshot(ScreenWindow frame, boolean fullDisplay) {
            if (!alive()) return;
            int ticket = ++captureId;
            Runnable failed = () -> {
                if (current != this || captureId != ticket) return;
                captureId++;
                if (fullDisplay) abort("无法截取画面，已停止操控。");
                else main.postDelayed(() -> screenshot(frame,true),500);
            };
            TakeScreenshotCallback callback = new TakeScreenshotCallback() {
                @Override public void onFailure(int code) { failed.run(); }

                @Override public void onSuccess(ScreenshotResult result) {
                    if (ticket != captureId || !alive()) {
                        result.getHardwareBuffer().close();
                        return;
                    }
                    main.removeCallbacks(failed);
                    captureId++;
                    worker.execute(() -> step(frame,fullDisplay,result));
                }
            };
            // Some devices never deliver a callback for a restricted window.
            main.postDelayed(failed,6000);
            try {
                if (fullDisplay) takeScreenshot(Display.DEFAULT_DISPLAY,getMainExecutor(),callback);
                else takeScreenshotOfWindow(frame.id,getMainExecutor(),callback);
            } catch (RuntimeException failure) { failed.run(); }
        }

        void step(ScreenWindow frame, boolean fullDisplay, ScreenshotResult result) {
            String jpeg;
            try {
                jpeg = ScreenWindow.jpeg(result);
            } catch (ScreenWindow.Stop | RuntimeException | OutOfMemoryError failure) {
                if (fullDisplay) main.post(() -> abort("无法处理画面，已停止操控。"));
                else main.postDelayed(() -> screenshot(frame,true),500);
                return;
            }
            try {
                if (current != this) return;
                JSONObject body = guard.step(jpeg,frame.pkg,frame.appLabel,frame.nodes(),
                        frame.screen(fullDisplay),lastResult);
                JSONObject response = remote.request(origin,token,body);
                main.post(() -> accept(frame,response));
            } catch (OutOfMemoryError failure) {
                main.post(() -> abort("无法处理画面，已停止操控。"));
            } catch (Exception failure) {
                main.post(() -> abort(StudyRemote.friendly(failure)));
            }
        }

        void accept(ScreenWindow frame, JSONObject response) {
            if (!alive()) return;
            if (!guard.accept(response,SystemClock.elapsedRealtime())) {
                abort("看屏会话或返回步骤无效。");
                return;
            }
            String caption = response.optString("caption");
            String mode = response.optString("decision");
            switch (mode) {
                case "done":
                    done();
                    break;
                case "ask": case "confirm":
                    String kind = "confirm".equals(mode) ? response.optString("confirm_kind") : "";
                    try { overlay.prompt(guard.round(),caption,kind,this::answer); }
                    catch (RuntimeException failure) { abort("无法显示提问，停止操控。"); }
                    break;
                case "act":
                    overlay.status(guard.round(),caption.isEmpty() ? "正在操作" : caption);
                    execute(response.optJSONObject("action"),frame);
                    break;
            }
        }

        void answer(String text, Boolean confirmed) {
            if (!alive() || !guard.answer(text,confirmed)) return;
            try {
                overlay.collapse();
                overlay.status(guard.round(),"已收到回复");
                main.postDelayed(this::capture,800);
            } catch (RuntimeException failure) { abort("无法收起提问，停止操控。"); }
        }

        void execute(JSONObject action, ScreenWindow frame) {
            try {
                ScreenGuard.Action step = new ScreenGuard.Action(action);
                switch (step.type) {
                    case "open_app": open(step.text,false); return;
                    case "home":
                        lastResult = performGlobalAction(GLOBAL_ACTION_HOME) ? "已返回桌面" : "无法返回桌面";
                        break;
                    case "wait": lastResult = "已等待页面加载"; break;
                    default: lastResult = frame.execute(ScreenTaskService.this,step);
                }
            } catch (ScreenWindow.Stop failure) {
                lastResult = "操作未执行：" + failure.getMessage();
            } catch (IllegalArgumentException malformed) {
                lastResult = "操作未执行，请检查动作参数。";
            } catch (RuntimeException unavailable) {
                lastResult = "操作失败，请重新观察。";
            }
            main.postDelayed(this::capture,1200);
        }
    }
}
