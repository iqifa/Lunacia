package cn.qingyan.chat;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Button;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android 14+ autonomous screen & app controller.
 * Supports full screen observation, clicking, gesture tap, text input, scrolling,
 * navigation (back/home), and switching/opening any installed app on demand.
 */
public final class ScreenTaskService extends AccessibilityService {
    interface Completion { void onFinished(String result, boolean success); }

    private static ScreenTaskService bound;
    private static String message = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Run current;
    private Button indicator;
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { stopTask(); }
    };
    private boolean listening;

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

    static boolean connected() { return bound != null; }
    static boolean running() { return bound != null && bound.current != null; }
    static String status() { return message; }
    static void stopTask() {
        ScreenTaskService service = bound;
        if (service == null || service.current == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Run run = service.current;
            if (run != null) run.finish("已手动停止。",false);
        } else {
            service.main.post(ScreenTaskService::stopTask);
        }
    }

    static final class AppEntry {
        final ComponentName component;
        final String pkg;
        final String label;
        AppEntry(ComponentName component, String pkg, String label) {
            this.component = component;
            this.pkg = pkg;
            this.label = label;
        }
    }

    @SuppressWarnings("deprecation")
    static List<AppEntry> installedApps(Context context) {
        PackageManager pm = context.getPackageManager();
        HashSet<String> seen = new HashSet<>();
        seen.add(context.getPackageName());
        ArrayList<AppEntry> list = new ArrayList<>();
        Intent mainIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo r : pm.queryIntentActivities(mainIntent,0)) {
            if (r.activityInfo == null) continue;
            String pkg = r.activityInfo.packageName;
            if (!ScreenGuard.allowedPackage(pkg) || !seen.add(pkg)) continue;
            String title = r.loadLabel(pm).toString().replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]"," ").trim();
            if (title.length() > 48) title = title.substring(0,48) + "…";
            list.add(new AppEntry(new ComponentName(pkg,r.activityInfo.name),pkg,title));
        }
        list.sort((a,b) -> a.label.compareToIgnoreCase(b.label));
        return list;
    }

    static Intent resolveLaunch(Context context, String query) {
        if (query == null || query.trim().isEmpty()) return null;
        String q = query.trim().toLowerCase(Locale.ROOT);
        PackageManager pm = context.getPackageManager();
        // 1. Direct package match
        if (q.contains(".") && ScreenGuard.allowedPackage(q)) {
            Intent direct = pm.getLaunchIntentForPackage(q);
            if (direct != null) return direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        }
        List<AppEntry> apps = installedApps(context);
        // 2. Exact label match
        for (AppEntry app : apps) {
            if (app.label.toLowerCase(Locale.ROOT).equals(q)) return makeIntent(app);
        }
        // 3. Alias table match (both direct query or query mentioning alias)
        for (Map.Entry<String,String[]> entry : ALIASES.entrySet()) {
            if (q.contains(entry.getKey())) {
                for (String hint : entry.getValue()) {
                    String h = hint.toLowerCase(Locale.ROOT);
                    for (AppEntry app : apps) {
                        if (app.pkg.toLowerCase(Locale.ROOT).equals(h)
                                || app.pkg.toLowerCase(Locale.ROOT).contains(h)
                                || app.label.toLowerCase(Locale.ROOT).contains(h)) {
                            return makeIntent(app);
                        }
                    }
                }
            }
        }
        // 4. Label substring match (prefer longest matching label so "高德地图" beats "地图")
        AppEntry best = null;
        for (AppEntry app : apps) {
            String l = app.label.toLowerCase(Locale.ROOT);
            if (l.length() >= 2 && (q.contains(l) || l.contains(q))) {
                if (best == null || l.length() > best.label.length()) best = app;
            }
        }
        if (best != null) return makeIntent(best);
        return null;
    }

    private static Intent makeIntent(AppEntry app) {
        return Intent.makeMainActivity(app.component).setPackage(app.pkg)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    @Override protected void onServiceConnected() {
        bound = this;
        listen(false);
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

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // Do not aggressively abort on transient window changes; watch() monitors state.
    }

    @Override public void onInterrupt() { stopTask(); }
    @Override public boolean onUnbind(Intent intent) {
        disconnect();
        return super.onUnbind(intent);
    }
    @Override public void onDestroy() {
        disconnect();
        worker.shutdownNow();
        super.onDestroy();
    }

    private void disconnect() {
        if (current != null) current.finish("服务已断开，任务已结束。",false);
        if (bound == this) bound = null;
    }

    static void begin(Activity activity, Intent launch, String pkg, String task, boolean actions,
                      String protocol, String url, String key, String model) throws Exception {
        begin(activity,launch,pkg,task,actions,protocol,url,key,model,null);
    }

    static void begin(Activity activity, Intent launch, String pkg, String task, boolean actions,
                      String protocol, String url, String key, String model, Completion completion) throws Exception {
        if (Looper.myLooper() != Looper.getMainLooper() || activity == null
                || activity.isFinishing() || activity.isDestroyed()
                || !connected() || running()
                || task == null || task.trim().isEmpty() || task.length() > 600
                || !ChatClient.validEndpoint(url)) throw new IllegalStateException();
        ScreenTaskService service = bound;
        Intent targetIntent = launch != null ? launch : resolveLaunch(service,task);
        String expectedPkg = pkg != null && !pkg.isEmpty() ? pkg
                : (targetIntent != null && targetIntent.getPackage() != null ? targetIntent.getPackage() : "");
        Run run = service.new Run(expectedPkg,task.trim(),actions,new ScreenPlanner(protocol,url,key,model),completion);
        service.current = run;
        try {
            service.listen(true);
            service.registerReceiver(service.screenOff,new IntentFilter(Intent.ACTION_SCREEN_OFF),RECEIVER_NOT_EXPORTED);
            service.listening = true;
            service.showStop();
            message = targetIntent != null ? "正在打开应用并准备操作…" : "正在回到桌面并准备操作…";
            if (targetIntent != null) {
                activity.startActivity(targetIntent);
            } else {
                service.performGlobalAction(GLOBAL_ACTION_HOME);
            }
            service.main.postDelayed(run::watch,400);
        } catch (RuntimeException e) {
            run.finish("无法启动任务，已停止。",false);
            throw e;
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void showStop() {
        Button v = new Button(this);
        v.setText("轻言  ·  停止");
        v.setTextSize(14);
        v.setMinHeight(dp(44));
        v.setPadding(dp(14),dp(6),dp(14),dp(6));
        v.setTextColor(0xffffffff);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xdca32241);
        bg.setCornerRadius(dp(22));
        v.setBackground(bg);
        v.setOnClickListener(ignore -> stopTask());
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2,-2,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.END;
        p.x = dp(10);
        p.y = dp(48);
        getSystemService(WindowManager.class).addView(v,p);
        indicator = v;
    }

    private void reset() {
        if (indicator != null) {
            try { getSystemService(WindowManager.class).removeViewImmediate(indicator); }
            catch (RuntimeException ignored) { }
            indicator = null;
        }
        if (listening) {
            try { unregisterReceiver(screenOff); } catch (RuntimeException ignored) { }
            listening = false;
        }
        try { listen(false); } catch (RuntimeException ignored) { }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }
    private interface Work { void run() throws Exception; }

    private final class Run {
        final String initialPkg, task;
        final boolean actions;
        final ScreenPlanner planner;
        final Completion completion;
        final long started = now();
        final ScreenGuard guard;
        final StringBuilder history = new StringBuilder();
        boolean opened;
        int captureRetries;

        Run(String initialPkg, String task, boolean actions, ScreenPlanner planner, Completion completion) {
            this.initialPkg = initialPkg;
            this.task = task;
            this.actions = actions;
            this.planner = planner;
            this.completion = completion;
            guard = new ScreenGuard(started,actions);
        }

        void finish(String result, boolean success) {
            if (current != this) return;
            current = null;
            planner.cancel();
            reset();
            message = result;
            Log.i("QingyanScreen","finish success=" + success + " msg=" + result);
            Toast.makeText(ScreenTaskService.this,
                    success ? "轻言任务已完成" : "屏幕任务已结束，请回到轻言查看",
                    Toast.LENGTH_LONG).show();
            if (completion != null) {
                try { completion.onFinished(result,success); } catch (RuntimeException ignored) { }
            }
        }

        boolean alive() {
            if (current != this) return false;
            try {
                PowerManager power = getSystemService(PowerManager.class);
                KeyguardManager keyguard = getSystemService(KeyguardManager.class);
                if (guard.expired(now())) finish("已到 5 分钟上限，任务已停止。",false);
                else if (power == null || !power.isInteractive()
                        || keyguard == null || keyguard.isKeyguardLocked())
                    finish("设备已锁屏，任务已停止。",false);
            } catch (RuntimeException error) { finish("运行状态检查失败，已停止。",false); }
            return current == this;
        }

        void watch() {
            if (!alive()) return;
            if (!opened) {
                String activePkg = ScreenWindow.activePackage(ScreenTaskService.this);
                boolean leftSelf = !activePkg.isEmpty() && !activePkg.equals(getPackageName());
                boolean matched = !initialPkg.isEmpty() && initialPkg.equals(activePkg);
                if (matched || (initialPkg.isEmpty() && leftSelf) || (now() - started >= 2500 && leftSelf)) {
                    opened = true;
                    main.postDelayed(this::capture,900);
                } else if (now() - started >= 9000) {
                    // Start anyway on whatever screen is visible
                    opened = true;
                    main.postDelayed(this::capture,300);
                }
            } else {
                // If user manually returned to Qingyan after task started, stop cleanly
                String activePkg = ScreenWindow.activePackage(ScreenTaskService.this);
                if (getPackageName().equals(activePkg)) {
                    finish("已返回轻言，任务已停止。",false);
                    return;
                }
            }
            main.postDelayed(this::watch,500);
        }

        void background(Work work) {
            worker.execute(() -> {
                try {
                    work.run();
                } catch (ScreenWindow.Stop | ScreenPlanner.Problem e) {
                    String safe = e.getMessage();
                    main.post(() -> finish(safe,false));
                } catch (Exception | OutOfMemoryError e) {
                    main.post(() -> finish("本轮处理异常，已停止。",false));
                }
            });
        }

        void capture() {
            if (!alive()) return;
            if (!guard.beginRound(now())) { finish("已达到本轮次数上限（24 轮），已停止。",false); return; }
            captureRetries = 0;
            Log.i("QingyanScreen","round " + guard.round() + " capture start");
            message = actions ? "第 " + guard.round() + " 轮，正在查看并分析屏幕…" : "正在查看屏幕…";
            if (indicator != null) indicator.setText("轻言 " + (actions ? guard.round() + "/24" : "看图") + " · 看屏");
            background(() -> {
                if (current != this) return;
                ScreenWindow snap = new ScreenWindow(ScreenTaskService.this);
                Log.i("QingyanScreen","round " + guard.round() + " pkg=" + snap.pkg + " winId=" + snap.id + " controls=" + snap.targets.size());
                main.post(() -> screenshot(snap,false));
            });
        }

        void screenshot(ScreenWindow snap, boolean fullDisplay) {
            if (!alive()) return;
            TakeScreenshotCallback cb = new TakeScreenshotCallback() {
                @Override public void onFailure(int code) {
                    if (!alive()) return;
                    if (code == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT && captureRetries < 2) {
                        captureRetries++;
                        main.postDelayed(() -> screenshot(snap,fullDisplay),950);
                        return;
                    }
                    if (!fullDisplay) {
                        // Fallback to full display capture if single-window capture fails on OEM ROM
                        main.postDelayed(() -> screenshot(snap,true),350);
                        return;
                    }
                    if (captureRetries < 2) {
                        captureRetries++;
                        main.postDelayed(() -> screenshot(snap,true),950);
                        return;
                    }
                    finish("系统拒绝截屏（可能当前页面开启了禁止截屏），任务已停止。",false);
                }

                @Override public void onSuccess(ScreenshotResult result) {
                    if (!alive()) {
                        result.getHardwareBuffer().close();
                        return;
                    }
                    try {
                        background(() -> {
                            String jpeg = ScreenWindow.jpeg(result);
                            if (current != Run.this) return;
                            main.post(() -> plan(snap,jpeg));
                        });
                    } catch (RuntimeException rejected) {
                        result.getHardwareBuffer().close();
                        finish("无法处理本轮画面，已停止。",false);
                    }
                }
            };
            try {
                if (!fullDisplay && snap.id >= 0) {
                    takeScreenshotOfWindow(snap.id,getMainExecutor(),cb);
                } else {
                    takeScreenshot(Display.DEFAULT_DISPLAY,getMainExecutor(),cb);
                }
            } catch (RuntimeException failure) {
                if (!fullDisplay) screenshot(snap,true);
                else finish("无法截取当前画面，已停止。",false);
            }
        }

        void plan(ScreenWindow frame, String jpeg) {
            if (!alive()) return;
            background(() -> {
                if (current != this || guard.expired(now())) return;
                String ctx = "当前应用包名：" + (frame.pkg.isEmpty() ? "未知" : frame.pkg) + "\n" + frame.choices();
                ScreenPlanner.Step step = planner.next(task,history.toString(),ctx,jpeg,actions);
                if (current != this) return;
                main.post(() -> accept(frame,step));
            });
        }

        void accept(ScreenWindow frame, ScreenPlanner.Step step) {
            if (!alive()) return;
            Log.i("QingyanScreen","round " + guard.round() + " step=" + step.action + " target=" + step.target + " xy=" + step.x + "," + step.y);
            if (!guard.allowStep(step.action,frame.attemptKey(step),now())) {
                finish("连续重复同一操作或已达轮次上限，已停止。",false);
                return;
            }
            if ("done".equals(step.action)) {
                finish("已完成：\n" + step.text,true);
                return;
            }
            if ("manual".equals(step.action)) {
                finish("已交回给你：\n" + step.text,false);
                return;
            }
            if (indicator != null) indicator.setText("轻言 " + guard.round() + "/24 · " + step.action);
            if ("wait".equals(step.action)) {
                history.append("wait\n");
                main.postDelayed(this::capture,1500);
                return;
            }
            if ("home".equals(step.action)) {
                performGlobalAction(GLOBAL_ACTION_HOME);
                history.append("home\n");
                main.postDelayed(this::capture,1200);
                return;
            }
            if ("open_app".equals(step.action)) {
                Intent nextApp = resolveLaunch(ScreenTaskService.this,step.text);
                if (nextApp == null) {
                    history.append("open_app 失败(未找到): ").append(step.text).append('\n');
                    main.postDelayed(this::capture,1100);
                    return;
                }
                try {
                    startActivity(nextApp);
                    history.append("open_app ").append(step.text).append('\n');
                    main.postDelayed(this::capture,1800);
                } catch (RuntimeException e) {
                    history.append("open_app 无法打开: ").append(step.text).append('\n');
                    main.postDelayed(this::capture,1100);
                }
                return;
            }
            try {
                String log = frame.execute(ScreenTaskService.this,step);
                history.append(log).append('\n');
            } catch (ScreenWindow.Stop stop) {
                history.append("执行失败: ").append(stop.getMessage()).append('\n');
            } catch (RuntimeException failure) {
                history.append("操作异常，重试观察\n");
            }
            main.postDelayed(this::capture,1200);
        }
    }
}
