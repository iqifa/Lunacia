package cn.qingyan.chat;

import android.Manifest;
import android.app.AlertDialog;
import android.app.SearchManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.media.projection.MediaProjectionManager;
import android.provider.AlarmClock;
import android.provider.OpenableColumns;
import android.view.WindowManager;
import java.io.InputStream;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONObject;

/** A separate chat lane leaves refresh and revocation responsive to the device. */
final class CloudController {
    static final int PICK_BOOK = 371, NOTIFICATIONS = 372;
    static final int MEDIA_AUDIO=373, PROJECTION=374;
    interface Sink { void post(String json); }
    private interface Work { void run() throws Exception; }
    private final MainActivity activity;
    private final Sink sink;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService chatWorker = Executors.newSingleThreadExecutor();
    private final ExecutorService nativeWorker = Executors.newSingleThreadExecutor();
    final NativeDevices devices;
    final NativeCapture capture;
    private volatile NativeRun nativeRun;
    private volatile long nativeGeneration;
    private volatile StudyRemote activeChat;
    private volatile long latestSeq;
    private final AtomicBoolean refreshQueued = new AtomicBoolean();
    private final Runnable refresh = this::refresh;
    private volatile StudyRemote active;
    private volatile boolean closed, resumed, disconnecting;
    private volatile CloudProfile profile;
    private CloudProfile picking, requesting;
    private AlertDialog dialog;
    private volatile JSONObject requests = new JSONObject();
    private PendingGrant pending;
    private volatile long approvalGeneration;

    private static final class PendingGrant {
        final CloudProfile profile;
        final PhoneAction request;
        final PhoneGrant grant;
        final long deadline, generation;
        boolean audioOk, askedAudio, asked;
        Intent projection;
        PendingGrant(CloudProfile profile, PhoneAction request, PhoneGrant grant, long generation) {
            this.profile=profile;
            this.request=request;
            this.grant=grant;
            this.generation=generation;
            this.deadline=SystemClock.elapsedRealtime()+grant.duration();
        }
    }

    CloudController(MainActivity activity, Sink sink) {
        this.activity = activity;
        this.sink = sink;
        devices=new NativeDevices(activity);
        capture=new NativeCapture(activity);
    }

    void resume(boolean visible) {
        resumed = visible;
        capture.resume(visible);
        if (Build.VERSION.SDK_INT >= 34)
            ScreenTaskService.setListener(visible ? () -> reply("device",null,null,null) : null);
        if (visible) {
            if (pending!=null) resumeApproval();
            CloudProfile current = profile;
            CloudStreamService.foreground(activity,current,refresh);
            if (current != null) {
                reply("device",null,null,null);
                if (current.enabled && !CloudJob.allowed(activity))
                    run("device",() -> {
                        setNotifications(require(current),false);
                        reply("device",null,null,null);
                    });
                refresh();
            }
        } else CloudStreamService.background(refresh);
    }

    // Invalidation bursts need at most one queued sync behind the current operation.
    private void refresh() {
        if (closed || disconnecting || profile == null || !refreshQueued.compareAndSet(false,true)) return;
        run("refresh",() -> {
            refreshQueued.set(false);
            if (profile != null && !disconnecting) sync("refresh",profile);
        });
    }

    void destroy() {
        closed = true;
        cancelApproval();
        endNative();
        devices.destroy();
        capture.destroy();
        nativeWorker.shutdownNow();
        CloudStreamService.background(refresh);
        if (dialog != null) dialog.dismiss();
        StudyRemote request = active;
        if (request != null) request.cancel();
        // An accepted grant still needs a stop/revoke if the activity went away before launch.
        worker.shutdown();
        request = activeChat;
        if (request != null) request.cancel();
        chatWorker.shutdownNow();
    }

    private void reply(String action, String error, JSONObject data, String notice) {
        if (closed) return;
        try {
            CloudProfile p = profile;
            JSONObject msg = new JSONObject().put("type","cloud").put("action",action)
                    .put("connected",p != null).put("origin",p == null ? "" : p.origin)
                    .put("enabled",p != null && p.enabled).put("ok",error == null)
                    .put("screenSupported",Build.VERSION.SDK_INT >= 34)
                    .put("screenConnected",Build.VERSION.SDK_INT >= 34 && ScreenTaskService.connected())
                    .put("screenRunning",Build.VERSION.SDK_INT >= 34 && ScreenTaskService.running());
            if (error != null) msg.put("error",error);
            if (data != null) msg.put("data",data);
            if (notice != null) msg.put("notice",notice);
            sink.post(msg.toString());
        } catch (Exception ignored) { /* An activity may have been destroyed. */ }
    }

    private void run(String action, Work task) {
        if (closed) return;
        try {
            ("chat".equals(action)?chatWorker:worker).execute(() -> {
                if (closed && !"disconnect".equals(action)) return;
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

    private synchronized void complete(String action, CloudProfile p, JSONObject data, String notice) throws Exception {
        require(p);
        long seq=data.optLong("seq");
        if ("connect".equals(action) || seq>=latestSeq) {
            latestSeq=seq;
            requests = new JSONObject().put("requests",data.optJSONArray("requests"))
                    .put("features",data.optJSONObject("features"));
            NativeRun current=nativeRun;
            JSONObject flags=data.optJSONObject("features");
            boolean disabled=data.optBoolean("paused") || flags==null || !flags.optBoolean("phoneEnabled");
            boolean finished=false;
            if (current!=null && current.completed.get()) {
                // An SSE refresh can arrive before the POST returns. A completed receipt
                // must not cancel the upload or immediately turn a newly lit lamp off.
                for (int i=0; i<data.getJSONArray("requests").length(); i++) {
                    JSONObject r=data.getJSONArray("requests").getJSONObject(i);
                    if (current.action.id.equals(r.optString("id")) && ("done".equals(r.optString("status"))
                            || "failed".equals(r.optString("status")))) { finished=true; break; }
                }
            }
            if (disabled || (current!=null && !finished && !current.valid())) {
                activity.runOnUiThread(()->{
                    if (nativeRun==current && data.optLong("seq")>=latestSeq) endNative();
                });
            }
        }
        if (resumed) {
            try { profile = CloudProfile.markSeen(activity,p,data); }
            catch (Exception e) { notice = "已同步，但未能保存提醒进度。"; }
            CloudJob.clear(activity);
        }
        reply(action,null,data,notice);
    }

    /** Rebuild each permitted command. Never forward a whole WebView event. */
    void handle(JSONObject cmd) {
        String action = cmd.optString("action");
        if ("screen_stop".equals(action)) {
            stopScreen(cmd.optString("sessionId"));
            return;
        }
        if ("disconnect".equals(action)) {
            cancelApproval();
            endNative();
            disconnecting = true;
            if (Build.VERSION.SDK_INT >= 34) ScreenTaskService.stop("已断开云端连接。");
            StudyRemote request = active;
            if (request != null) request.cancel();
            request = activeChat;
            if (request != null) request.cancel();
        }
        if ("decision".equals(action) && "revoke".equals(cmd.optString("decision"))) {
            nativeGeneration++;
            NativeRun item=nativeRun;
            if (item!=null && item.action.id.equals(cmd.optString("id"))) endNative();
        }
        final long tapGeneration=nativeGeneration;
        run(action, () -> {
            if ("disconnect".equals(action)) {
                try {
                    synchronized (CloudProfile.class) {
                        CloudProfile.save(activity,null);
                        profile = null;
                        requests = new JSONObject();
                        CloudJob.disable(activity);
                    }
                    CloudStreamService.update(activity,null);
                } finally { disconnecting = false; }
                reply(action,null,null,"已断开设备连接。云端数据仍保留。");
                return;
            }
            if ("status".equals(action)) {
                profile = CloudProfile.load(activity);
                if (profile != null && profile.enabled && !CloudJob.allowed(activity)) {
                    setNotifications(profile,false);
                }
                String notice = null;
                if (profile != null && profile.enabled) {
                    try { CloudJob.schedule(activity); }
                    catch (Exception e) { notice = StudyRemote.friendly(e); }
                }
                CloudStreamService.update(activity,profile);
                reply(action,null,null,notice);
                if (profile != null) run("sync",() -> sync("sync",require(null)));
                return;
            }
            if ("connect".equals(action)) {
                connect(cmd);
                return;
            }
            CloudProfile p = require(null);
            String id = cmd.optString("id");
            switch (action) {
                case "clear_skills":
                    if (Build.VERSION.SDK_INT>=34 && ScreenTaskService.running()) throw error("请先停止操控。");
                    PhoneSkills.clear(activity);
                    reply(action,null,null,"本机操作技能已清除。");
                    break;
                case "sync": sync(action,p); break;
                case "chat":
                    String text = cmd.optString("text").trim();
                    String nonce = cmd.optString("nonce");
                    if (text.isEmpty() || text.length() > 4000) throw error("请输入 1 到 4000 个字符。");
                    if (!nonce.matches("[a-zA-Z0-9_-]{8,64}")) throw error("消息编号无效，请重新发送。");
                    StudyRemote stream=new StudyRemote();
                    activeChat=stream;
                    try {
                        require(p);
                        JSONObject payload=op("chat").put("text",text).put("nonce",nonce).put("stream",true);
                        JSONObject data=stream.request(p.origin,p.token,payload,chunk -> {
                            require(p);
                            sink.post(new JSONObject().put("type","delta").put("nonce",nonce)
                                    .put("text",chunk).toString());
                        });
                        complete(action,p,data,null);
                    } finally { activeChat=null; }
                    break;
                case "share":
                    complete(action,p,call(p,op("share").put("id",identifier(id))),null);
                    break;
                case "decision": decision(p,identifier(id),cmd.optString("decision"),cmd.optString("reason"),tapGeneration); break;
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

    private void sync(String action, CloudProfile p) throws Exception {
        String session = Build.VERSION.SDK_INT >= 34 ? ScreenTaskService.sessionFor(p) : null;
        JSONObject data = call(p,op("sync"));
        if (session != null) ScreenTaskService.reconcile(session,data);
        complete(action,p,data,null);
    }

    private void connect(JSONObject cmd) throws Exception {
        String origin = StudyRemote.normalize(cmd.optString("origin"));
        String token = cmd.optString("token").trim();
        if (token.isEmpty() && profile != null && origin.equals(profile.origin)) token = profile.token;
        CloudProfile candidate = new CloudProfile(origin,token,false,0);
        if (nativeRun!=null) throw error("请先结束本次手机操作再更换连接。");
        if (!candidate.matches(profile) && Build.VERSION.SDK_INT >= 34 && ScreenTaskService.running())
            throw error("请先停止操控，再更换连接。");
        JSONObject response = call(candidate,op("sync"));
        if (closed || disconnecting) throw error("已停止连接。");
        synchronized (CloudProfile.class) {
            CloudProfile latest = profile == null ? null : CloudProfile.load(activity);
            boolean same = candidate.matches(latest);
            CloudProfile next = new CloudProfile(origin,token,same && latest.enabled,
                    Math.max(CloudProfile.newest(response),same ? latest.seen : 0));
            CloudProfile.save(activity,next);
            profile = next;
            if (!same) CloudJob.disable(activity);
        }
        CloudStreamService.update(activity,profile);
        complete("connect",profile,response,"已连接云端。");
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
        boolean started = setNotifications(p,enable);
        String notice = !enable ? "已关闭后台连接与消息提醒。" : started ? "已开启后台实时连接与消息提醒。"
                : "系统暂时限制了后台实时连接，已保留定期同步。";
        reply("notify",null,null,notice);
    }

    private boolean setNotifications(CloudProfile p, boolean enable) throws Exception {
        synchronized (CloudProfile.class) {
            CloudProfile latest = CloudProfile.load(activity);
            if (!p.matches(latest)) throw error("云端配置已更改，请重试。");
            CloudProfile updated = new CloudProfile(p.origin,p.token,enable,latest.seen);
            if (enable) CloudJob.schedule(activity);
            try { CloudProfile.save(activity,updated); }
            catch (Exception failure) {
                if (enable) CloudJob.disable(activity);
                throw failure;
            }
            profile = updated;
            if (!enable) CloudJob.disable(activity);
        }
        return CloudStreamService.update(activity,profile);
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

    private void decision(CloudProfile p, String id, String choice, String reason, long tapGeneration) throws Exception {
        if ("reject".equals(choice) || "revoke".equals(choice)) {
            JSONObject cmd = PhoneAction.decision(id,choice);
            if ("reject".equals(choice)) cmd.put("reason",reason.trim());
            complete("decision",p,call(p,cmd),null);
            return;
        }
        if (!"approve".equals(choice) || !visible()) throw PhoneAction.invalid();
        long now = System.currentTimeMillis();
        PhoneAction action = PhoneAction.read(requests,id,"pending",now);
        if (action.nativeTool) {
            approveNative(p,action,now,tapGeneration);
        } else if ("screen_task".equals(action.kind)) {
            if (Build.VERSION.SDK_INT < 34) throw error("屏幕操控需要 Android 14 或更高版本。");
            if (!ScreenTaskService.connected())
                throw error("请在系统无障碍设置中开启「Lunacia 屏幕操控」，再点同意。");
            if (ScreenTaskService.running()) throw error("请先停止当前的屏幕操控。");
            JSONObject features=requests.optJSONObject("features");
            if (features==null || !features.optBoolean("phoneScope"))
                throw error("请先升级云端，当前版本不支持按应用和时长授权。");
            java.util.List<GrantPicker.Choice> choices=GrantPicker.inventory(activity,action);
            if (choices.isEmpty()) throw error("未找到可以授权的应用。");
            long generation=approvalGeneration;
            ui("decision",()->{
                if (pending!=null || generation!=approvalGeneration) throw PhoneAction.invalid();
                show(GrantPicker.create(activity,action,choices,features.optBoolean("audio"),grant->{
                    if (!visible() || generation!=approvalGeneration || !p.matches(profile)) {
                        reply("decision","申请已失效。",null,null);
                        return;
                    }
                    pending=new PendingGrant(p,action,grant,generation);
                    resumeApproval();
                },()->reply("decision",null,null,"未授权。")),"decision");
            });
        } else openLegacy(p,action,now);
    }

    // Serialize launch with the worker's other operations. Never wait on the UI thread.
    private boolean launchIfVisible(CloudProfile p, long expires, Callable<Boolean> task) {
        FutureTask<Boolean> launch = new FutureTask<>(() -> visible() && activity.hasWindowFocus()
                && p.matches(profile) && System.currentTimeMillis() < expires && task.call());
        activity.runOnUiThread(launch);
        try { return launch.get(); }
        catch (Exception unavailable) { return false; }
    }

    private void cancelApproval() {
        pending=null;
        approvalGeneration++;
    }

    void audioResult(boolean allowed) {
        if (pending==null || !pending.grant.audio) return;
        if (!allowed) {
            cancelApproval();
            reply("decision","未允许媒体音频。可取消勾选声音后再授权。",null,null);
        } else {
            pending.audioOk=true;
            resumeApproval();
        }
    }

    void projectionResult(Intent data) {
        if (pending==null || !pending.grant.audio || !pending.asked) return;
        if (data==null) {
            cancelApproval();
            reply("decision","没有取得系统授权，本次未启动。",null,null);
        } else {
            pending.projection=data;
            resumeApproval();
        }
    }

    @SuppressWarnings("deprecation")
    private void resumeApproval() {
        PendingGrant item=pending;
        if (item==null || !visible()) return;
        try {
            if (item.generation!=approvalGeneration || !item.profile.matches(profile)
                    || SystemClock.elapsedRealtime()>=item.deadline) throw PhoneAction.invalid();
            if (item.grant.audio && item.projection==null) {
                if (item.asked) return;
                if (!item.audioOk && activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                        != PackageManager.PERMISSION_GRANTED) {
                    if (item.askedAudio) return;
                    item.askedAudio=true;
                    activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},MEDIA_AUDIO);
                    return;
                }
                item.asked=true;
                activity.startActivityForResult(activity.getSystemService(MediaProjectionManager.class)
                        .createScreenCaptureIntent(),PROJECTION);
                return;
            }
            pending=null;
            run("decision",()->startScreen(item));
        } catch (Exception failure) {
            cancelApproval();
            reply("decision","无法取得本次授权，请重新选择应用和时长。",null,null);
        }
    }

    private void startScreen(PendingGrant item) throws Exception {
        CloudProfile p=require(item.profile);
        PhoneAction action=item.request;
        PhoneGrant grant=item.grant;
        long now=System.currentTimeMillis();
        PhoneAction current=PhoneAction.read(requests,action.id,"pending",now);
        if (!visible() || item.generation!=approvalGeneration || item.deadline<=SystemClock.elapsedRealtime()
                || !current.reason.equals(action.reason) || !current.kind.equals(action.kind)
                || !current.target.equals(action.target) || !current.mode.equals(grant.mode)
                || current.issued!=action.issued) throw PhoneAction.invalid();
        // Keep the response even on activity teardown so we can close the session by ID.
        JSONObject response = StudyRemote.call(p.origin,p.token,action.approve().put("scope",grant.json()));
        boolean started = false;
        try {
            JSONObject screen = action.verifyScreen(response,now,System.currentTimeMillis(),grant);
            started = launchIfVisible(p,now + grant.duration(),() -> item.generation==approvalGeneration &&
                    ScreenTaskService.beginCloud(activity,p.origin,p.token,screen.getString("sessionId"),grant,
                            Math.min(item.deadline-SystemClock.elapsedRealtime(),screen.getLong("maxDurationMs")),
                            item.projection,refresh));
        } finally {
            if (!started) {
                String reason = "屏幕操控未能启动，请确认 Lunacia 在前台且无障碍服务已连接。";
                String session = response.optString("sessionId");
                JSONObject stop = session.isEmpty() ? PhoneAction.decision(action.id,"revoke")
                        : stopCommand(session,reason);
                StudyRemote.call(p.origin,p.token,stop);
                refresh();
            }
        }
        if (!started) throw error("无法启动屏幕操控，已结束会话。请检查无障碍设置。");
        complete("decision",p,response,null);
    }

    private static JSONObject stopCommand(String sessionId, String reason) throws Exception {
        return op("screen_stop").put("sessionId",identifier(sessionId)).put("reason",reason);
    }

    // Emergency stop must not wait for a chat, book upload or screen inference.
    private void stopScreen(String sessionId) {
        cancelApproval();
        String reason = "用户在对话中停止操控。";
        if (Build.VERSION.SDK_INT >= 34 && ScreenTaskService.stop(reason)) {
            reply("screen_stop",null,null,"已停止操控。");
            return;
        }
        CloudProfile p = profile;
        if (sessionId.isEmpty() || p == null) {
            reply("screen_stop",null,null,null);
            refresh();
            return;
        }
        new Thread(() -> {
            String failure = null;
            try { StudyRemote.call(p.origin,p.token,stopCommand(sessionId,reason)); }
            catch (Exception e) { failure = StudyRemote.friendly(e); }
            if (p.matches(profile)) {
                reply("screen_stop",failure,null,failure == null ? "已停止操控。" : null);
                refresh();
            }
        },"cloud-stop").start();
    }

    // Native grants are transient. A sync, a replayed chat or a process restart never executes one.
    private final class NativeRun implements NativeDevices.Callback, NativeCapture.Callback {
        final CloudProfile bound;
        final PhoneAction action;
        final String grant;
        final long deadline;
        final AtomicBoolean completed=new AtomicBoolean();
        final StudyRemote upload=new StudyRemote();

        NativeRun(CloudProfile p,PhoneAction action,String grant,long deadline) {
            this.bound=p;this.action=action;this.grant=grant;this.deadline=deadline;
        }
        @Override public boolean valid() {
            if (closed || disconnecting || nativeRun!=this || !bound.matches(profile)
                    || SystemClock.elapsedRealtime()>=deadline) return false;
            try {
                PhoneAction latest=PhoneAction.read(requests,action.id,"approved",System.currentTimeMillis());
                action.verify(latest,System.currentTimeMillis());
                return latest.expires==action.expires;
            } catch (Exception invalid) { return false; }
        }
        @Override public void finish(boolean ok,String result) { finish(ok,result,null); }
        @Override public void finish(boolean ok,String result,String photo) {
            if (!completed.compareAndSet(false,true) || closed || nativeRun!=this) return;
            try {
                nativeWorker.execute(()-> {
                    try {
                        if (!valid()) return;
                        JSONObject body=op("native_result").put("id",action.id).put("kind",action.kind)
                                .put("target",action.target).put("success",ok).put("grant",grant).put("result",result);
                        if (photo!=null) body.put("image",photo);
                        JSONObject data=upload.request(bound.origin,bound.token,body);
                        if (nativeRun==this) nativeRun=null;
                        complete("native_result",bound,data,null);
                    } catch (Exception failure) {
                        if (nativeRun==this && bound.matches(profile))
                            reply("native_result","回执未确认，请刷新查看。不要重复执行。",null,null);
                    } finally {
                        if (nativeRun==this) nativeRun=null;
                        refresh();
                    }
                });
            } catch (RejectedExecutionException ignored) { /* Activity destroyed. */ }
        }
    }

    private void endNative() {
        NativeRun item=nativeRun;
        nativeRun=null;
        if (item!=null) item.upload.cancel();
        devices.stop();
        capture.stop();
    }

    void emergencyOff() {
        nativeGeneration++;
        NativeRun item=nativeRun;
        if (item!=null && "flashlight".equals(item.action.kind)) {
            endNative();
            run("refresh",()->syncAfterStop(item));
        }
        boolean sent=NativeDevices.emergencyOff(activity);
        reply("emergencyOff",sent?null:"请在系统快捷设置里关闭手电筒。",null,sent?"已请求关闭手电筒。":null);
    }
    private void syncAfterStop(NativeRun item) throws Exception {
        CloudProfile p=require(item.bound);
        try { call(p,PhoneAction.decision(item.action.id,"revoke")); }
        finally { refresh(); }
    }

    private void approveNative(CloudProfile p, PhoneAction action, long now, long tapGeneration) throws Exception {
        JSONObject features=requests.optJSONObject("features");
        if (tapGeneration!=nativeGeneration || nativeRun!=null || features==null || !features.optBoolean("nativeTools")
                || !features.optBoolean("phoneEnabled") || (Build.VERSION.SDK_INT>=34 && ScreenTaskService.running()))
            throw PhoneAction.invalid();
        long deadline=SystemClock.elapsedRealtime()+300_000L;
        long generation=approvalGeneration;
        JSONObject data=StudyRemote.call(p.origin,p.token,action.approve());
        String grant=data.optString("nativeGrant");
        data.remove("nativeGrant");
        boolean launched=false;
        try {
            PhoneAction approved=PhoneAction.read(data,action.id,"approved",System.currentTimeMillis());
            action.verify(approved,now);
            if (!grant.matches("[a-f0-9]{32}")) throw PhoneAction.invalid();
            complete("decision",p,data,null);
            launched=launchIfVisible(p,approved.expires,()-> {
                if (tapGeneration!=nativeGeneration || nativeRun!=null || generation!=approvalGeneration) return false;
                NativeRun item=new NativeRun(p,approved,grant,deadline);
                nativeRun=item;
                if (!item.valid()) { nativeRun=null; return false; }
                try {
                    if ("camera".equals(action.kind) || "voice".equals(action.kind)) capture.run(approved,item);
                    else devices.run(approved,item);
                } catch (RuntimeException failed) { item.finish(false,"该功能在当前设备上不可用。"); }
                return true;
            });
        } finally {
            if (!launched) {
                try { StudyRemote.call(p.origin,p.token,PhoneAction.decision(action.id,"revoke")); }
                finally { refresh(); }
            }
        }
        if (!launched) throw error("本次没有启动，请回到 Lunacia 前台重新申请。");
    }

    private void openLegacy(CloudProfile p, PhoneAction action, long now) throws Exception {
        JSONObject response = StudyRemote.call(p.origin,p.token,action.approve());
        PhoneAction approved;
        try {
            approved = PhoneAction.read(response,action.id,"approved",System.currentTimeMillis());
            action.verify(approved,now);
        } catch (Exception invalid) {
            StudyRemote.call(p.origin,p.token,PhoneAction.decision(action.id,"revoke"));
            refresh();
            throw PhoneAction.invalid();
        }
        boolean launched = launchIfVisible(p,approved.expires,() -> {
            activity.startActivity(intent(approved));
            return true;
        });
        JSONObject command = PhoneAction.decision(action.id,launched ? "done" : "revoke");
        if (launched) command.put("result","已打开目标，后续操作由你完成。");
        JSONObject updated;
        try { updated = StudyRemote.call(p.origin,p.token,command); }
        catch (Exception e) {
            throw error(launched ? "已打开，但云端状态未更新。请刷新，勿重复执行。"
                    : "未打开目标，云端状态未更新。请刷新并撤销授权。");
        }
        complete("decision",p,updated,launched ? "已打开目标，后续操作由你完成。"
                : "未打开目标，已撤销授权。请确认应用已安装且 Lunacia 在前台。");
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
