package cn.qingyan.chat;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One stream shared by the visible activity and the optional foreground service. */
public final class CloudStreamService extends Service {
    private static final int ONLINE_ID = 3103;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // Serialize account changes and listener ownership. Never do network or vault I/O under this lock.
    private static CloudProfile profile;
    private static CloudStreamService service;
    private static boolean starting;
    private static Subscription active;
    private static volatile Runnable refresh;

    static boolean visible() { return refresh != null; }

    static synchronized void foreground(Context context, CloudProfile account, Runnable callback) {
        refresh = callback;
        if (account != null) update(context,account);
        else listen(context); // Still loading the credential.
    }

    static synchronized void background(Runnable callback) {
        if (refresh != callback) return;
        refresh = null;
        if (service == null && !starting) unsubscribe();
        // A foreground sync may still be in flight, so recheck the seen cursor on handoff.
        else if (active != null) active.invalidate();
    }

    static synchronized boolean update(Context context, CloudProfile next) {
        profile = next;
        Intent intent = new Intent(context,CloudStreamService.class);
        boolean accepted = true;
        if (next != null && next.enabled) {
            if (service == null && !starting) {
                try { starting = context.startForegroundService(intent) != null; }
                catch (RuntimeException blocked) {
                    // Keep the periodic job and the in-app stream. Retry on the next resume.
                    starting = false;
                }
                accepted = starting;
            }
        } else if (service != null || starting) {
            starting = false;
            // A pending start must promote itself before stopping. onStartCommand rechecks profile.
            if (service != null) service.stopSelf();
            service = null;
        }
        listen(context);
        return accepted;
    }

    private static void listen(Context context) {
        if (profile == null || (!visible() && service == null && !starting)) {
            unsubscribe();
            return;
        }
        if (active != null && profile.matches(active.account)) return;
        unsubscribe();
        active = new Subscription(context.getApplicationContext(),profile);
        active.start();
    }

    private static void unsubscribe() {
        if (active != null) active.shutdown();
        active = null;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (Build.VERSION.SDK_INT >= 34)
                startForeground(ONLINE_ID,CloudJob.online(this),ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING);
            else startForeground(ONLINE_ID,CloudJob.online(this));
        } catch (RuntimeException blocked) {
            synchronized (CloudStreamService.class) {
                starting = false;
                if (service == this) service = null;
                listen(this);
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        synchronized (CloudStreamService.class) {
            starting = false;
            service = this;
            if (profile != null) update(this,profile);
            else new Thread(() -> restore(startId),"cloud-restore").start();
        }
        return START_STICKY;
    }

    // A sticky restart has no activity or extras. Read the encrypted account off the main thread.
    private void restore(int startId) {
        try {
            CloudProfile saved = CloudProfile.load(this);
            synchronized (CloudStreamService.class) {
                if (service == this && profile == null) update(this,saved);
            }
        } catch (Exception unavailable) {
            stopSelf(startId);
        }
    }

    @Override public void onDestroy() {
        synchronized (CloudStreamService.class) {
            if (service == this) {
                service = null;
                listen(this);
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    private static final class Subscription extends Thread implements StudyRemote.EventListener {
        private static final int[] DELAYS = {2,5,15,30};
        final CloudProfile account;
        private final Context app;
        private final StudyRemote events = new StudyRemote(), inbox = new StudyRemote();
        private final ScheduledExecutorService delivery = Executors.newSingleThreadScheduledExecutor();
        private long since;
        private int retry;
        private boolean firstFrame, scheduled;

        Subscription(Context app, CloudProfile account) {
            super("cloud-events");
            this.app = app;
            this.account = account;
        }

        void shutdown() {
            events.cancel();
            inbox.cancel();
            interrupt();
            delivery.shutdownNow();
        }

        @Override public void run() {
            while (!events.cancelled()) {
                firstFrame = true;
                try { events.streamEvents(account.origin,account.token,since,this); }
                catch (Exception disconnected) { /* Reconnect on errors and normal EOF alike. */ }
                if (events.cancelled()) return;
                try { TimeUnit.SECONDS.sleep(DELAYS[retry]); }
                catch (InterruptedException cancelled) { return; }
                retry = Math.min(retry + 1,DELAYS.length - 1);
            }
        }

        @Override public void onHeartbeat() {
            retry = 0;
            // The server can restart with an empty replay buffer. Catch up once, not on every ping.
            if (firstFrame) invalidate();
            firstFrame = false;
        }

        @Override public void onEvent(long id, String event, String data) {
            since = id;
            retry = 0;
            firstFrame = false;
            switch (event) {
                case "message": case "request": case "screen": case "state": invalidate(); break;
                default: break;
            }
        }

        // A single cloud commit can emit several frames. Keep at most one follow-up sync queued.
        private void invalidate() {
            synchronized (CloudStreamService.class) {
                if (active != this || scheduled) return;
                scheduled = true;
                delivery.schedule(this::sync,150,TimeUnit.MILLISECONDS);
            }
        }

        private void sync() {
            synchronized (CloudStreamService.class) {
                if (active != this) return;
                scheduled = false;
            }
            if (visible()) {
                MAIN.post(() -> {
                    Runnable callback;
                    synchronized (CloudStreamService.class) {
                        if (active != this) return;
                        callback = refresh;
                    }
                    if (callback != null) callback.run();
                    else invalidate();
                });
            } else {
                try { CloudJob.sync(app,account,inbox); }
                catch (Exception unavailable) { /* Next event or periodic sync will catch up. */ }
            }
        }
    }
}
