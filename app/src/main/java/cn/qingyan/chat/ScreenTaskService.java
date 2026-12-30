package cn.qingyan.chat;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.widget.Toast;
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
                              PhoneGrant grant, long remaining, Intent consent, Runnable completion) {
        ScreenTaskService service = bound;
        if (Build.VERSION.SDK_INT < 34 || Looper.myLooper() != Looper.getMainLooper()
                || service == null || service.current != null || context == null
                || sessionId == null || sessionId.isEmpty() || grant==null || remaining<=0) return false;
        Run run = service.new Run(origin,token,sessionId,grant,remaining,completion);
        service.current = run;
        try {
            service.listen(true);
            service.registerReceiver(run.screenOff,new IntentFilter(Intent.ACTION_SCREEN_OFF),RECEIVER_NOT_EXPORTED);
            run.overlay = new ScreenOverlay(service,() -> run.abort("用户结束了操控。"));
            run.main.postDelayed(run.timeout,run.guard.duration);
            if (grant.audio) PlaybackCaptureService.begin(context,sessionId,grant.apps.get(0),consent);
            run.watch();
            run.checkLease();
            run.open(grant.apps.get(0));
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

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        Run run=current;
        if (run!=null && run.entered && !run.asking && event.getEventType()==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getPackageName()!=null && !run.guard.grant.apps.contains(event.getPackageName().toString())
                && !ScreenWindow.allowed(this,run.guard.grant)) run.abort("已离开获准应用，停止操控。");
    }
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

    static boolean audioAllowed(String session,String pkg) {
        ScreenTaskService service=bound;
        Run run=service==null?null:service.current;
        return run!=null && run.guard.sessionId.equals(session) && run.guard.grant.audio
                && run.guard.grant.apps.get(0).equals(pkg) && run.licensed();
    }

    private final class Run {
        final Handler main = new Handler(Looper.getMainLooper());
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final StudyRemote remote = new StudyRemote();
        final String origin, token;
        final ScreenGuard guard;
        final Runnable completion;
        final Runnable timeout = () -> abort("本次授权时间已用完。");
        final ExecutorService leases=Executors.newSingleThreadExecutor();
        final StudyRemote heartbeat=new StudyRemote();
        volatile long acknowledged=SystemClock.elapsedRealtime();
        boolean entered,asking;
        ScreenWindow previous;
        boolean accepted;
        int failures;
        final BroadcastReceiver screenOff = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) { abort("已息屏，停止操控。"); }
        };
        ScreenOverlay overlay;
        String lastResult = "";
        int captureId;

        Run(String origin,String token,String sessionId,PhoneGrant grant,long remaining,Runnable completion) {
            this.origin = origin;
            this.token = token;
            this.guard = new ScreenGuard(sessionId,SystemClock.elapsedRealtime(),grant,remaining);
            this.completion = completion;
        }

        void release() {
            current = null;
            PlaybackCaptureService.end(guard.sessionId);
            heartbeat.cancel();
            leases.shutdownNow();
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
                else if (!licensed()) abort("暂时无法核对授权，停止操控。");
                else if (!getSystemService(PowerManager.class).isInteractive()
                        || getSystemService(KeyguardManager.class).isKeyguardLocked())
                    abort("已锁屏，停止操控。");
            } catch (RuntimeException failure) {
                abort("无法检查屏幕状态，停止操控。");
            }
            return current == this;
        }

        boolean licensed() {
            long now=SystemClock.elapsedRealtime();
            return current==this && !guard.expired(now) && now-acknowledged<12000;
        }

        void watch() {
            if (!alive()) return;
            overlay.clock(guard,SystemClock.elapsedRealtime());
            if (entered && !asking && !ScreenWindow.allowed(ScreenTaskService.this,guard.grant)) {
                abort("窗口已离开授权范围。");
                return;
            }
            main.postDelayed(this::watch,1000);
        }

        void checkLease() {
            if (!alive()) return;
            leases.execute(()->{
                try {
                    long sent=SystemClock.elapsedRealtime();
                    JSONObject result=heartbeat.request(origin,token,new JSONObject().put("op","screen_lease")
                            .put("sessionId",guard.sessionId));
                    if (!Boolean.TRUE.equals(result.opt("active")) || !guard.sessionId.equals(result.opt("sessionId"))
                            || result.optLong("remainingMs")<=0) {
                        main.post(this::done);
                        return;
                    }
                    acknowledged=sent;
                    main.postDelayed(this::checkLease,3500);
                } catch (Exception network) {
                    main.postDelayed(this::checkLease,1300);
                }
            });
        }

        void open(String name) {
            if (!guard.grant.apps.contains(name)) { abort("不能打开本次范围外的应用。"); return; }
            if (!alive()) return;
            try {
                Intent launch=getPackageManager().getLaunchIntentForPackage(name);
                if (launch==null || launch.getComponent()==null || !name.equals(launch.getComponent().getPackageName()))
                    throw new IllegalArgumentException();
                startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                lastResult="已请求打开 "+name;
                main.postDelayed(()->awaitApp(name,0),700);
            } catch (RuntimeException unavailable) { abort("无法打开所选应用。"); }
        }

        void awaitApp(String pkg,int retries) {
            if (!alive()) return;
            if (ScreenWindow.allowed(ScreenTaskService.this,guard.grant)) {
                try {
                    if (pkg.contentEquals(getRootInActiveWindow().getPackageName())) {
                        entered=true;
                        accepted=true;
                        capture();
                        return;
                    }
                } catch (RuntimeException ignored) { }
            }
            if (retries>=8) abort("未能进入指定应用，已停止。");
            else main.postDelayed(()->awaitApp(pkg,retries+1),450);
        }

        private final class Sample {
            final ScreenWindow frame;
            final String jpeg;
            final long start;
            String audio="";
            Sample(ScreenWindow frame,String jpeg) {
                this.frame=frame;
                this.jpeg=jpeg;
                start=SystemClock.elapsedRealtime();
            }
        }

        void capture() { capture(false,null); }

        void capture(boolean first,Sample sample) {
            if (!alive()) return;
            if (sample==null && !guard.beginRound(SystemClock.elapsedRealtime())) {
                abort("已达到操控上限。");
                return;
            }
            if (!ScreenWindow.allowed(ScreenTaskService.this,guard.grant)) { abort("已离开授权应用。"); return; }
            overlay.status(guard.round(),first?(guard.grant.audio?"正在观察画面和声音":"正在观察画面"):"正在看屏");
            worker.execute(()->{
                try {
                    if (!licensed()) return;
                    ScreenWindow frame=new ScreenWindow(ScreenTaskService.this,guard.grant);
                    if (sample!=null && (sample.frame.id!=frame.id || !sample.frame.pkg.equals(frame.pkg)))
                        throw new ScreenWindow.Stop("观察期间窗口发生变化。");
                    main.post(()->screenshot(frame,first,sample));
                } catch (ScreenWindow.Stop stop) { main.post(()->abort(stop.getMessage())); }
                catch (RuntimeException failure) { main.post(()->abort("无法读取当前窗口。")); }
            });
        }

        boolean valid(ScreenWindow frame) { return licensed() && frame.current(ScreenTaskService.this); }

        void screenshot(ScreenWindow frame,boolean first,Sample sample) {
            if (!alive()) return;
            if (!valid(frame)) { abort("截图前窗口已改变。"); return; }
            int ticket=++captureId;
            Runnable failed=()->{
                if (current!=this || captureId!=ticket) return;
                captureId++;
                abort("无法截取所选应用的窗口，已停止。");
            };
            TakeScreenshotCallback callback=new TakeScreenshotCallback() {
                @Override public void onFailure(int code) { failed.run(); }
                @Override public void onSuccess(ScreenshotResult result) {
                    if (ticket!=captureId || !alive() || !valid(frame)) {
                        result.getHardwareBuffer().close();
                        failed.run();
                        return;
                    }
                    main.removeCallbacks(failed);
                    captureId++;
                    worker.execute(()->step(frame,first,sample,result));
                }
            };
            main.postDelayed(failed,6000);
            try { takeScreenshotOfWindow(frame.id,getMainExecutor(),callback); }
            catch (RuntimeException blocked) { failed.run(); }
        }

        void observe(ScreenWindow frame,String jpeg) {
            Sample sample=new Sample(frame,jpeg);
            long until=sample.start+5000;
            if (guard.grant.audio) sample.audio=PlaybackCaptureService.sample(guard.sessionId,frame.pkg,until,()->valid(frame));
            while (SystemClock.elapsedRealtime()<until && valid(frame)) SystemClock.sleep(120);
            if (!valid(frame)) { main.post(()->abort("观察中断，已丢弃本次片段。")); return; }
            main.post(()->capture(false,sample));
        }

        void step(ScreenWindow frame,boolean first,Sample sample,ScreenshotResult result) {
            try {
                String jpeg=ScreenWindow.jpeg(result);
                if (!valid(frame)) { main.post(()->abort("窗口已改变，未上传。")); return; }
                if (first) { observe(frame,jpeg); return; }
                JSONObject body=guard.step(jpeg,frame.pkg,frame.appLabel,frame.nodes(),frame.screen(),lastResult);
                long ms=sample==null?0:SystemClock.elapsedRealtime()-sample.start;
                boolean sound=sample!=null && !sample.audio.isEmpty();
                if (sample!=null) {
                    JSONObject clip=new JSONObject().put("ms",ms).put("firstImage",new JSONObject()
                            .put("mime","image/jpeg").put("data",sample.jpeg));
                    if (sound) clip.put("audioPcm",sample.audio);
                    else if (guard.grant.audio) main.post(()->{
                        if (current==this) overlay.status(guard.round(),"没有有效声音，仅分析画面");
                    });
                    body.put("observation",clip);
                }
                String proof=frame.media.proof(sample==null?null:sample.frame.media,ms,sound);
                if (!proof.isEmpty()) body.put("playback",proof);
                if (previous!=null) {
                    boolean verified=accepted && (frame.different(previous) || !proof.isEmpty() && !previous.media.pause);
                    if (verified) previous.learn(ScreenTaskService.this,frame,proof);
                    failures=verified?0:failures+1;
                    body.put("actionVerified",verified);
                    previous=null;
                }
                body.put("stalled",failures>=2).put("skills",frame.skills(ScreenTaskService.this));
                if (!valid(frame)) { main.post(()->abort("授权已变化，未上传。")); return; }
                JSONObject response=remote.request(origin,token,body);
                main.post(()->accept(frame,response));
            } catch (OutOfMemoryError failure) {
                main.post(()->abort("当前设备无法处理该画面。"));
            } catch (Exception failure) {
                main.post(()->abort(StudyRemote.friendly(failure)));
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
                case "ask":
                    asking=true;
                    try { overlay.prompt(guard.round(),caption,this::answer); }
                    catch (RuntimeException failure) { abort("无法显示提问，停止操控。"); }
                    break;
                case "act":
                    if (!valid(frame)) { abort("操作前窗口已变化，停止操控。"); return; }
                    overlay.status(guard.round(),caption.isEmpty() ? "正在操作" : caption);
                    execute(response.optJSONObject("action"),frame);
                    break;
            }
        }

        void answer(String text, Boolean confirmed) {
            if (!alive() || !guard.answer(text,confirmed)) return;
            try {
                overlay.collapse();
                failures=0;
                overlay.status(guard.round(),"已收到回复");
                main.postDelayed(()->{asking=false; capture();},800);
            } catch (RuntimeException failure) { abort("无法收起提问，停止操控。"); }
        }

        void execute(JSONObject action, ScreenWindow frame) {
            try {
                ScreenGuard.Action step = new ScreenGuard.Action(action);
                previous=frame;
                accepted=false;
                switch (step.type) {
                    case "open_app": open(step.text); return;
                    case "home": abort("不能离开本次范围。"); return;
                    case "observe":
                        previous=null;
                        lastResult="在同一窗口观察前后画面";
                        main.postDelayed(()->capture(true,null),450);
                        return;
                    case "wait":
                        previous=null;
                        lastResult="已等待页面加载";
                        break;
                    default:
                        // Don't block the overlay stop button on a slow accessibility tree.
                        worker.execute(()->{
                            try {
                                if (!licensed()) return;
                                ScreenWindow fresh=new ScreenWindow(ScreenTaskService.this,guard.grant);
                                main.post(()->perform(frame,fresh,step));
                            } catch (ScreenWindow.Stop failure) { main.post(()->abort(failure.getMessage())); }
                            catch (RuntimeException unavailable) { main.post(()->abort("无法核对应用窗口。")); }
                        });
                        return;
                }
            } catch (IllegalArgumentException malformed) {
                lastResult = "操作未执行，请检查动作参数。";
            }
            main.postDelayed(this::capture,900);
        }

        void perform(ScreenWindow frame,ScreenWindow fresh,ScreenGuard.Action step) {
            if (!alive()) return;
            try {
                lastResult=frame.execute(ScreenTaskService.this,fresh,step,()->valid(fresh));
                accepted=true;
            } catch (SecurityException sensitive) {
                abort("涉及敏感操作，已交还手机。");
                return;
            } catch (ScreenWindow.Stop failure) {
                lastResult = "操作未执行：" + failure.getMessage();
            } catch (RuntimeException unavailable) {
                lastResult = "操作失败，请重新观察。";
            }
            main.postDelayed(this::capture,900);
        }
    }
}
