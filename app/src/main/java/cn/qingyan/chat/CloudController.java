package cn.qingyan.chat;

import android.Manifest;
import android.app.AlertDialog;
import android.app.SearchManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.AlarmClock;
import android.provider.OpenableColumns;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.json.JSONObject;

/** Native boundary for a single cloud account. No provider API or chat history is accessible here. */
final class CloudController {
    static final int PICK_BOOK = 371, NOTIFICATIONS = 372;
    interface Sink { void post(String json); }
    private interface Work { void run() throws Exception; }
    private final MainActivity activity;
    private final Sink sink;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile StudyRemote active;
    private volatile boolean closed, resumed, disconnecting;
    private volatile CloudProfile profile;
    private CloudProfile picking, requesting;
    private AlertDialog dialog;

    CloudController(MainActivity activity, Sink sink) {
        this.activity = activity;
        this.sink = sink;
    }

    void resume(boolean visible) { resumed = visible; }

    void destroy() {
        closed = true;
        if (dialog != null) dialog.dismiss();
        StudyRemote request = active;
        if (request != null) request.cancel();
        worker.shutdownNow();
    }

    private void reply(String action, String error, JSONObject data, String notice) {
        if (closed) return;
        try {
            CloudProfile p = profile;
            JSONObject msg = new JSONObject().put("type","cloud").put("action",action)
                    .put("connected",p != null).put("origin",p == null ? "" : p.origin)
                    .put("enabled",p != null && p.enabled).put("ok",error == null);
            if (error != null) msg.put("error",error);
            if (data != null) msg.put("data",data);
            if (notice != null) msg.put("notice",notice);
            sink.post(msg.toString());
        } catch (Exception ignored) { /* An activity may have been destroyed. */ }
    }

    private void run(String action, Work task) {
        if (closed) return;
        try {
            worker.execute(() -> {
                if (closed) return;
                try { task.run(); }
                catch (Exception e) { reply(action,StudyRemote.friendly(e),null,null); }
            });
        } catch (RejectedExecutionException ignored) { /* destroyed */ }
    }

    private boolean visible() {
        return !closed && !disconnecting && resumed && !activity.isFinishing() && !activity.isDestroyed();
    }

    private void ui(String action, Work task) {
        activity.runOnUiThread(() -> {
            if (!visible()) {
                reply(action,"请回到应用前台后重试。",null,null);
                return;
            }
            try { task.run(); }
            catch (Exception e) { reply(action,"无法打开系统界面，请检查设备后重试。",null,null); }
        });
    }

    private static StudyRemote.Problem error(String message) { return new StudyRemote.Problem(message); }

    private CloudProfile require(CloudProfile expected) throws Exception {
        if (disconnecting || profile == null || (expected != null && !expected.matches(profile)))
            throw error("请先连接云端，或在服务更改后重新操作。");
        return profile;
    }

    private JSONObject call(CloudProfile p, JSONObject body) throws Exception {
        StudyRemote request = new StudyRemote();
        active = request;
        try {
            if (closed || disconnecting) throw error("已停止连接。");
            return request.request(p.origin,p.token,body);
        } finally { active = null; }
    }

    private static JSONObject op(String name) throws Exception { return new JSONObject().put("op",name); }

    private void complete(String action, CloudProfile p, JSONObject data, String notice) throws Exception {
        require(p);
        if (resumed) {
            CloudProfile.markSeen(activity,p,data);
            CloudJob.clear(activity);
        }
        reply(action,null,data,notice);
    }

    /** Rebuild each permitted command. Never forward a whole WebView event. */
    void handle(JSONObject cmd) {
        String action = cmd.optString("action");
        if ("disconnect".equals(action)) {
            disconnecting = true;
            StudyRemote request = active;
            if (request != null) request.cancel();
        }
        run(action, () -> {
            if ("disconnect".equals(action)) {
                try {
                    synchronized (CloudProfile.class) {
                        CloudJob.disable(activity);
                        CloudProfile.save(activity,null);
                        profile = null;
                    }
                } finally { disconnecting = false; }
                reply(action,null,null,"已断开设备连接。云端数据仍保留。");
                return;
            }
            profile = CloudProfile.load(activity);
            if ("status".equals(action)) {
                if (profile != null && profile.enabled && !CloudJob.allowed(activity)) {
                    setNotifications(profile,false);
                }
                reply(action,null,null,null);
                if (profile != null) {
                    CloudProfile p = profile;
                    run("sync",() -> sync(require(p)));
                }
                return;
            }
            if ("connect".equals(action)) {
                connect(cmd);
                return;
            }
            CloudProfile p = require(null);
            String id = cmd.optString("id");
            switch (action) {
                case "sync": sync(p); break;
                case "chat":
                    String text = cmd.optString("text").trim();
                    String nonce = cmd.optString("nonce");
                    if (text.isEmpty() || text.length() > 4000) throw error("请输入 1 到 4000 个字符。");
                    if (!nonce.matches("[a-zA-Z0-9_-]{8,64}")) throw error("消息编号无效，请重新发送。");
                    complete(action,p,call(p,op("chat").put("text",text).put("nonce",nonce)),null);
                    break;
                case "share":
                    complete(action,p,call(p,op("share").put("id",identifier(id))),null);
                    break;
                case "decision": decision(p, identifier(id),cmd.optString("decision")); break;
                case "remove_book":
                    complete(action,p,call(p,op("remove_book")),null);
                    break;
                case "book": ui(action,() -> chooseBook(p)); break;
                case "notify": notifications(p,cmd.optBoolean("enabled")); break;
                default: throw error("不支持此云端操作。");
            }
        });
    }

    private static String identifier(String id) throws Exception {
        if (!id.matches("[a-zA-Z0-9._~-]{1,128}")) throw error("记录编号无效，请刷新。");
        return id;
    }

    private void sync(CloudProfile p) throws Exception {
        complete("sync",p,call(p,op("sync")),null);
    }

    private void connect(JSONObject cmd) throws Exception {
        String origin = StudyRemote.normalize(cmd.optString("origin"));
        String token = cmd.optString("token").trim();
        if (token.isEmpty() && profile != null && origin.equals(profile.origin)) token = profile.token;
        CloudProfile candidate = new CloudProfile(origin,token,false,0);
        JSONObject response = call(candidate,op("sync"));
        if (closed || disconnecting) throw error("已停止连接。");
        synchronized (CloudProfile.class) {
            boolean same = candidate.matches(profile);
            CloudProfile next = new CloudProfile(origin,token,same && profile.enabled,
                    Math.max(CloudProfile.newest(response),same ? profile.seen : 0));
            CloudProfile.save(activity,next);
            profile = next;
            if (!same) CloudJob.disable(activity);
        }
        reply("connect",null,response,"已连接云端。");
    }

    private void notifications(CloudProfile p, boolean enable) throws Exception {
        if (enable && Build.VERSION.SDK_INT >= 33 &&
                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ui("notify",() -> {
                if (requesting != null) { reply("notify","请先完成通知授权。",null,null); return; }
                requesting = p;
                activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},NOTIFICATIONS);
            });
        } else finishNotifications(p,enable);
    }

    void notificationResult(boolean granted) {
        CloudProfile p = requesting;
        requesting = null;
        if (p == null || !granted) {
            reply("notify","未获得通知权限，仍可打开应用查看新消息。",null,null);
            return;
        }
        run("notify",() -> finishNotifications(require(p),true));
    }

    private void finishNotifications(CloudProfile p, boolean enable) throws Exception {
        setNotifications(p,enable);
        reply("notify",null,null,enable ? "已启用后台新消息提醒。" : "已关闭后台同步和通知。");
    }

    private void setNotifications(CloudProfile p, boolean enable) throws Exception {
        synchronized (CloudProfile.class) {
            CloudProfile latest = CloudProfile.load(activity);
            if (!p.matches(latest)) throw error("云端配置已更改，请重试。");
            CloudProfile updated = new CloudProfile(p.origin,p.token,enable,latest.seen);
            if (enable) CloudJob.schedule(activity);
            else CloudJob.disable(activity);
            try { CloudProfile.save(activity,updated); }
            catch (Exception failure) {
                if (enable) CloudJob.disable(activity);
                throw failure;
            }
            profile = updated;
        }
    }

    @SuppressWarnings("deprecation")
    private void chooseBook(CloudProfile p) {
        if (picking != null) { reply("book","请先完成文件选择。",null,null); return; }
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,false);
        activity.startActivityForResult(pick,PICK_BOOK);
        picking = p;
    }

    void picked(Uri uri) {
        CloudProfile p = picking;
        picking = null;
        if (p == null || uri == null || !"content".equals(uri.getScheme())) {
            reply("book","已取消导入。",null,null);
            return;
        }
        run("book",() -> {
            require(p);
            final String name, text;
            try {
                String field = OpenableColumns.DISPLAY_NAME;
                try (Cursor cursor = activity.getContentResolver().query(uri,new String[]{field},null,null,null)) {
                    String filename = cursor != null && cursor.moveToFirst() ? cursor.getString(0) : null;
                    if (filename == null || filename.trim().isEmpty()) throw new IllegalArgumentException();
                    name = filename.replaceAll("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069/\\\\]","_");
                }
                try (InputStream stream = activity.getContentResolver().openInputStream(uri)) {
                    text = BookReader.read(stream,name);
                }
            } catch (Exception e) { throw error(BookReader.friendly(e)); }
            String title = name.substring(0,Math.min(name.length(),100));
            ui("book",() -> {
                String details = title + "\n共 " + text.length() + " 个字符。\n\n将提取的正文上传至 " + p.origin
                        + "，供云端模型阅读。请确认你有权上传此书。";
                AlertDialog confirm = new AlertDialog.Builder(activity).setTitle("上传书籍？").setMessage(details)
                        .setNegativeButton("取消",(d,w) -> reply("book","已取消上传。",null,null))
                        .setPositiveButton("上传",(d,w) -> run("book",() -> {
                            require(p);
                            JSONObject command = op("book").put("name",title).put("text",text);
                            complete("book",p,call(p,command),null);
                        })).create();
                show(confirm,"book");
            });
        });
    }

    private void show(AlertDialog confirm, String action) {
        if (dialog != null && dialog.isShowing()) { reply(action,"请先处理当前确认。",null,null); return; }
        dialog = confirm;
        confirm.setOnCancelListener(d -> reply(action,"已取消操作。",null,null));
        confirm.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        confirm.show();
        confirm.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private static JSONObject choice(String id, String decision, int minutes) throws Exception {
        return op("decision").put("id",id).put("decision",decision).put("minutes",minutes);
    }

    private void decision(CloudProfile p, String id, String decision) throws Exception {
        if ("reject".equals(decision) || "revoke".equals(decision)) {
            complete("decision",p,call(p,choice(id,decision,1)),null);
            return;
        }
        if (!"approve".equals(decision)) throw PhoneAction.invalid();
        JSONObject sync = call(p,op("sync"));
        PhoneAction action = PhoneAction.read(sync,id,"pending",System.currentTimeMillis());
        ui("decision",() -> {
            int[] durations = {1,5,10};
            int[] selected = {1};
            AlertDialog.Builder builder = new AlertDialog.Builder(activity);
            ScrollView scroll = new ScrollView(builder.getContext());
            LinearLayout panel = new LinearLayout(builder.getContext());
            int pad = Math.round(20 * activity.getResources().getDisplayMetrics().density);
            panel.setPadding(pad,pad/2,pad,0);
            panel.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(panel);
            TextView detail = new TextView(builder.getContext());
            detail.setTextSize(16);
            detail.setText(action.description + "\n\n任务与理由：" + action.reason
                    + "\n\n授权有效期");
            panel.addView(detail);
            RadioGroup choices = new RadioGroup(builder.getContext());
            panel.addView(choices);
            for (int duration : durations) {
                RadioButton option = new RadioButton(builder.getContext());
                option.setId(android.view.View.generateViewId());
                option.setText(duration + " 分钟");
                option.setFilterTouchesWhenObscured(true);
                option.setOnCheckedChangeListener((button,checked) -> { if (checked) selected[0]=duration; });
                choices.addView(option);
                if (duration == 5) { selected[0] = 5; option.setChecked(true); }
            }
            AlertDialog confirm = builder.setTitle("允许这次操作？").setView(scroll)
                    .setNegativeButton("取消",(d,w) -> reply("decision","未授权。",null,null))
                    .setPositiveButton("仅允许这一次",(d,w) -> run("decision",() -> approve(p,action,selected[0])))
                    .create();
            show(confirm,"decision");
        });
    }

    private void approve(CloudProfile p, PhoneAction action, int minutes) throws Exception {
        require(p);
        long now = System.currentTimeMillis();
        if (!visible() || action.expires <= now) throw PhoneAction.invalid();
        long deadline = android.os.SystemClock.elapsedRealtime() + minutes * 60_000L;
        JSONObject response = call(p,choice(action.id,"approve",minutes));
        PhoneAction approved;
        try {
            approved = PhoneAction.read(response,action.id,"approved",System.currentTimeMillis());
            action.verify(approved,now,minutes);
        } catch (Exception invalid) {
            try { call(p,choice(action.id,"revoke",1)); } catch (Exception ignored) { }
            throw PhoneAction.invalid();
        }
        boolean wantAuto = "screen_task".equals(approved.kind)
                || ("open_app".equals(approved.kind) && Build.VERSION.SDK_INT >= 34 && ScreenTaskService.connected());
        if (wantAuto) {
            if (Build.VERSION.SDK_INT < 34) {
                try { call(p,choice(action.id,"revoke",1)); } catch (Exception ignored) { }
                throw error("自主操控屏幕需要 Android 14 或更高版本。");
            }
            if (!ScreenTaskService.connected()) {
                try { call(p,choice(action.id,"revoke",1)); } catch (Exception ignored) { }
                throw error("请先在「屏幕任务」中开启「轻言屏幕任务」无障碍服务。");
            }
            ScreenTaskActivity.Model vision;
            try { vision = ScreenTaskActivity.readModel(activity,true); }
            catch (Exception e) { vision = null; }
            if (vision == null) {
                if ("screen_task".equals(approved.kind)) {
                    try { call(p,choice(action.id,"revoke",1)); } catch (Exception ignored) { }
                    throw error("请先在首页配置一个支持看图的视觉模型。");
                }
                wantAuto = false;
            }
            if (wantAuto) {
                final ScreenTaskActivity.Model chosen = vision;
                final String goal = approved.reason.isEmpty() ? ("打开" + approved.target) : approved.reason;
                activity.runOnUiThread(() -> {
                    boolean started = false;
                    String failReason = "";
                    if (visible() && p.matches(profile) && System.currentTimeMillis() < approved.expires
                            && android.os.SystemClock.elapsedRealtime() < deadline) {
                        try {
                            Intent targetIntent = null;
                            if ("open_app".equals(approved.kind)) {
                                try { targetIntent = intent(approved); } catch (Exception ignored) { }
                            }
                            if (targetIntent == null) targetIntent = ScreenTaskService.resolveLaunch(activity,approved.target);
                            if (targetIntent == null) targetIntent = ScreenTaskService.resolveLaunch(activity,goal);
                            String pkg = targetIntent != null && targetIntent.getPackage() != null
                                    ? targetIntent.getPackage() : "";
                            android.util.Log.i("QingyanScreen","Cloud starting screen task kind=" + approved.kind
                                    + " target=" + approved.target + " resolvedPkg=" + pkg);
                            ScreenTaskService.begin(activity,targetIntent,pkg,goal,true,
                                    chosen.protocol,chosen.url,chosen.key,chosen.name,
                                    (resultText, ok) -> run("decision",() -> {
                                        require(p);
                                        JSONObject cmd = choice(action.id,"done",minutes)
                                                .put("result",resultText == null ? "" : resultText);
                                        complete("decision",p,call(p,cmd),null);
                                    }));
                            started = true;
                        } catch (Exception e) {
                            failReason = e.getClass().getSimpleName() + ": " + e.getMessage();
                            android.util.Log.e("QingyanScreen","Cloud start failed",e);
                        }
                    } else {
                        failReason = "activity not visible or grant expired";
                        android.util.Log.w("QingyanScreen","Cloud start skipped: " + failReason);
                    }
                    if (!started) {
                        final String detail = failReason;
                        run("decision",() -> {
                            require(p);
                            JSONObject updated = call(p,choice(action.id,"revoke",minutes));
                            complete("decision",p,updated,"无法启动屏幕操控任务（" + detail + "），请确认无障碍已连接。");
                        });
                    }
                });
                return;
            }
        }
        activity.runOnUiThread(() -> {
            boolean started = false;
            if (visible() && p.matches(profile) && System.currentTimeMillis() < approved.expires
                    && android.os.SystemClock.elapsedRealtime() < deadline) {
                try {
                    activity.startActivity(intent(approved));
                    started = true;
                } catch (Exception ignored) { /* Missing app, unsupported intent, or device restriction. */ }
            }
            boolean launched = started;
            run("decision",() -> {
                require(p);
                JSONObject updated;
                try { updated = call(p,choice(action.id,launched ? "done" : "revoke",minutes)); }
                catch (Exception e) {
                    throw error(launched ? "已打开，但云端状态未更新。请刷新，勿重复执行。"
                            : "未打开目标，云端状态未更新。请刷新并撤销授权。");
                }
                complete("decision",p,updated,launched ? "已打开目标，后续操作由你完成。"
                        : "未打开目标，已撤销授权。请确认应用已安装且轻言在前台。");
            });
        });
    }

    private Intent launch(String... packages) throws Exception {
        for (String name : packages) {
            Intent intent = activity.getPackageManager().getLaunchIntentForPackage(name);
            if (intent != null) return intent;
        }
        throw PhoneAction.invalid();
    }

    private Intent intent(PhoneAction request) throws Exception {
        switch (request.kind) {
            case "web_search":
                return new Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY,request.target);
            case "alarms":
                // Omitting the time opens the editor. Never schedule an alarm in the background.
                return new Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_SKIP_UI,false);
            case "open_app":
                switch (request.target) {
                    case "wechat": return launch("com.tencent.mm");
                    case "bilibili": return launch("tv.danmaku.bili");
                    case "maps": return launch("com.autonavi.minimap","com.baidu.BaiduMap","com.google.android.apps.maps");
                    case "browser": return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN,Intent.CATEGORY_APP_BROWSER);
                    case "clock": return new Intent(AlarmClock.ACTION_SHOW_ALARMS);
                }
        }
        throw PhoneAction.invalid();
    }
}
