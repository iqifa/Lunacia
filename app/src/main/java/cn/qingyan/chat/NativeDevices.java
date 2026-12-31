package cn.qingyan.chat;

import android.Manifest;
import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.media.AudioManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** One foreground, owner-approved action. Never interprets conversation text. */
final class NativeDevices {
    interface Callback {
        boolean valid();
        void finish(boolean ok,String result);
    }

    private final Activity owner;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Set<String> consumed=new HashSet<>();
    private boolean destroyed;
    private Job active;
    private static final int FIRST_PERMISSION=810;
    // Cancelling a job cannot dismiss an Android permission dialog. Keep its code until Android replies.
    private final boolean[] reserved=new boolean[20];
    private Torch owned;

    NativeDevices(Activity owner) { this.owner=owner; }

    private boolean visible() {
        KeyguardManager keyguard=owner.getSystemService(KeyguardManager.class);
        return !destroyed && !owner.isFinishing() && !owner.isDestroyed() && owner.hasWindowFocus()
                && (keyguard==null || !keyguard.isKeyguardLocked());
    }

    private final class Job {
        final PhoneAction action;
        final Callback cb;
        final Runnable timeout=()->finish(false,"手机操作超时，未确认完成。");
        Runnable cleanup;
        int permission;
        String permissionName;
        boolean asked;

        Job(PhoneAction action,Callback cb) { this.action=action; this.cb=cb; }

        boolean authorized() {
            return active==this && !destroyed && System.currentTimeMillis()<action.expires && cb.valid();
        }

        boolean ready() {
            if (authorized() && visible()) return true;
            finish(false,"本次授权已失效或应用已离开前台。");
            return false;
        }

        void limit(long millis) {
            main.removeCallbacks(timeout);
            main.postDelayed(timeout,millis);
        }

        void finish(boolean ok,String message) {
            if (active!=this) return;
            active=null;
            main.removeCallbacks(timeout);
            if (cleanup!=null) {
                try { cleanup.run(); } catch (RuntimeException ignored) {}
                cleanup=null;
            }
            cb.finish(ok,message);
        }

        void ask(String name) {
            if (!ready()) return;
            if (asked) {
                finish(false,"未获得本次所需的系统权限。");
                return;
            }
            int slot=0;
            while (slot<reserved.length && reserved[slot]) slot++;
            if (slot==reserved.length) {
                finish(false,"系统仍有未返回的权限请求，请稍后重试。");
                return;
            }
            asked=reserved[slot]=true;
            permission=FIRST_PERMISSION+slot;
            permissionName=name;
            limit(60_000);
            try { owner.requestPermissions(new String[]{name},permission); }
            catch (RuntimeException failure) {
                reserved[slot]=false;
                finish(false,"无法请求系统权限。");
            }
        }

        void execute() {
            if (!ready()) return;
            String target=action.target;
            limit(4_000);
            try {
                switch (action.kind) {
                    case "flashlight":
                        if (!"on".equals(target) && !"off".equals(target)) break;
                        new Torch(this,"on".equals(target)).begin();
                        return;
                    case "battery":
                        if (!"status".equals(target)) break;
                        BatteryManager battery=owner.getSystemService(BatteryManager.class);
                        int level=battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                        if (level<0 || level>100) finish(false,"设备无法提供当前电量。");
                        else finish(true,"手机电量 "+level+"%，"+(battery.isCharging()?"正在充电。":"当前未充电。"));
                        return;
                    case "volume":
                        if (!"up".equals(target) && !"down".equals(target)) break;
                        volume(this,"up".equals(target));
                        return;
                    case "media": case "notifications":
                        boolean media="media".equals(action.kind);
                        if (media && !"status".equals(target)) {
                            mediaButton(this,target);
                            return;
                        }
                        // The media session list uses the same explicit notification access grant.
                        if (!media && !"summary".equals(target)) break;
                        String report=NativeNotifications.read(media);
                        if (ready()) finish(report!=null,report==null ? NativeNotifications.ACCESS : report);
                        return;
                    case "location":
                        if (!"approximate".equals(target)) break;
                        if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION))
                            ask(Manifest.permission.ACCESS_COARSE_LOCATION);
                        else locate(this);
                        return;
                }
                finish(false,"手机不支持这项申请。");
            } catch (SecurityException denied) {
                finish(false,"系统未允许本次操作。");
            } catch (Exception unavailable) {
                finish(false,"设备暂时无法执行或确认这项操作。");
            }
        }
    }

    void run(PhoneAction action,Callback cb) {
        if (destroyed || active!=null || !consumed.add(action.id)) {
            cb.finish(false,"申请已使用或设备正在处理其他操作。");
            return;
        }
        active=new Job(action,cb);
        active.execute();
    }

    private boolean granted(String permission) {
        return owner.checkSelfPermission(permission)==PackageManager.PERMISSION_GRANTED;
    }

    void permissions(int code) {
        if (code<FIRST_PERMISSION || code>=FIRST_PERMISSION+reserved.length) return;
        reserved[code-FIRST_PERMISSION]=false;
        Job job=active;
        if (job==null || job.permission!=code) return;
        job.permission=0;
        if (!granted(job.permissionName)) {
            job.finish(false,"未获得本次所需的系统权限。");
            return;
        }
        // Android can call this before onResume and the window focus callback.
        main.post(()->resume(job,SystemClock.elapsedRealtime()+1500));
    }

    private void resume(Job job,long deadline) {
        if (job.authorized() && !visible() && SystemClock.elapsedRealtime()<deadline) {
            main.postDelayed(()->resume(job,deadline),50);
        } else if (job.ready()) job.execute();
    }

    void stop() {
        if (Looper.myLooper()!=Looper.getMainLooper()) { main.post(this::stop); return; }
        if (owned!=null) owned.release(true);
        if (active!=null) active.finish(false,"已取消手机操作。");
    }

    void destroy() {
        destroyed=true;
        stop();
        main.removeCallbacksAndMessages(null);
    }

    private void volume(Job job,boolean up) {
        AudioManager audio=owner.getSystemService(AudioManager.class);
        if (audio.isVolumeFixed()) {
            job.finish(false,"设备使用固定音量，无法调节。");
            return;
        }
        int stream=AudioManager.STREAM_MUSIC, before=audio.getStreamVolume(stream);
        if (!job.ready()) return;
        audio.adjustStreamVolume(stream,up ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,AudioManager.FLAG_SHOW_UI);
        int after=audio.getStreamVolume(stream);
        boolean changed=up ? after>before : after<before;
        job.finish(changed,(changed ? "媒体音量已调整" : "未确认媒体音量变化")+"，当前 "+after+"/"+audio.getStreamMaxVolume(stream)+"。");
    }

    private void mediaButton(Job job,String target) {
        int key;
        String label;
        switch (target) {
            case "play": key=KeyEvent.KEYCODE_MEDIA_PLAY; label="播放"; break;
            case "pause": key=KeyEvent.KEYCODE_MEDIA_PAUSE; label="暂停"; break;
            case "next": key=KeyEvent.KEYCODE_MEDIA_NEXT; label="下一首"; break;
            case "previous": key=KeyEvent.KEYCODE_MEDIA_PREVIOUS; label="上一首"; break;
            default: job.finish(false,"不支持这项媒体操作。"); return;
        }
        AudioManager audio=owner.getSystemService(AudioManager.class);
        if (!job.ready()) return;
        long at=SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(at,at,KeyEvent.ACTION_DOWN,key,0));
        audio.dispatchMediaKeyEvent(new KeyEvent(at,at,KeyEvent.ACTION_UP,key,0));
        job.finish(true,"已向系统发送「"+label+"」媒体按键，播放器是否响应尚未确认。");
    }

    private static String flashId(CameraManager cameras) throws Exception {
        String fallback=null;
        for (String id:cameras.getCameraIdList()) {
            CameraCharacteristics c=cameras.getCameraCharacteristics(id);
            if (!Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE))) continue;
            if (Integer.valueOf(CameraCharacteristics.LENS_FACING_BACK).equals(c.get(CameraCharacteristics.LENS_FACING))) return id;
            if (fallback==null) fallback=id;
        }
        return fallback;
    }

    /** Explicit local emergency stop only. A true result means the OS accepted the off request. */
    static boolean emergencyOff(Context context) {
        try {
            CameraManager cameras=context.getSystemService(CameraManager.class);
            String id=flashId(cameras);
            if (id==null) return false;
            cameras.setTorchMode(id,false);
            return true;
        } catch (Exception ignored) { return false; }
    }

    private final class Torch extends CameraManager.TorchCallback {
        final Job job;
        final boolean on;
        final CameraManager cameras=owner.getSystemService(CameraManager.class);
        final Runnable expiry=()->release(true);
        String id;
        boolean sent,closed;

        Torch(Job job,boolean on) { this.job=job; this.on=on; }

        void begin() throws Exception {
            id=flashId(cameras);
            if (id==null) { job.finish(false,"没有可用的手电筒。"); return; }
            job.cleanup=()->release(sent && on);
            cameras.registerTorchCallback(this,main);
        }

        void release(boolean switchOff) {
            if (closed) return;
            closed=true;
            main.removeCallbacks(expiry);
            if (owned==this) owned=null;
            try { cameras.unregisterTorchCallback(this); } catch (RuntimeException ignored) {}
            if (switchOff) {
                try { cameras.setTorchMode(id,false); } catch (Exception ignored) {}
            }
        }

        @Override public void onTorchModeUnavailable(String camera) {
            if (closed || !id.equals(camera)) return;
            if (owned==this) release(false);
            else job.finish(false,"手电筒不可用，摄像头可能正在使用。");
        }

        @Override public void onTorchModeChanged(String camera,boolean enabled) {
            if (closed || !id.equals(camera)) return;
            if (owned==this) {
                if (!enabled) release(false); // Never switch off a later use by another app.
                return;
            }
            if (!job.ready()) return;
            if (enabled==on) {
                if (on && sent) {
                    if (owned!=null) owned.release(false);
                    owned=this;
                    job.cleanup=null;
                    main.postDelayed(expiry,120_000);
                    job.finish(true,"手电筒已亮起，约两分钟后自动关闭。");
                } else job.finish(true,on ? "手电筒原本已开，未改变状态。" : "已确认手电筒关闭。");
                return;
            }
            if (sent) return;
            try {
                cameras.setTorchMode(id,on);
                sent=true;
            } catch (SecurityException denied) {
                // Most devices support torch without opening the camera. Ask only if the OS requires it.
                release(false);
                if (!granted(Manifest.permission.CAMERA)) job.ask(Manifest.permission.CAMERA);
                else job.finish(false,"系统未允许控制手电筒。");
            } catch (Exception ex) {
                job.finish(false,"手电筒不可用，请检查摄像头是否被占用。");
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void locate(Job job) {
        LocationManager locations=owner.getSystemService(LocationManager.class);
        String provider=LocationManager.NETWORK_PROVIDER;
        if (!Geocoder.isPresent() || !locations.isProviderEnabled(provider)) {
            job.finish(false,"设备没有可用的网络定位或城市解析服务。");
            return;
        }
        if (!job.ready()) return;
        job.limit(16_000);
        if (Build.VERSION.SDK_INT>=30) {
            CancellationSignal cancel=new CancellationSignal();
            job.cleanup=cancel::cancel;
            locations.getCurrentLocation(provider,cancel,main::post,value->city(job,value));
        } else {
            LocationListener listener=new LocationListener() {
                public void onLocationChanged(Location value) { city(job,value); }
                public void onProviderDisabled(String id) { job.finish(false,"网络定位不可用。"); }
                public void onProviderEnabled(String id) {}
                public void onStatusChanged(String id,int status,Bundle extras) {}
            };
            job.cleanup=()->locations.removeUpdates(listener);
            locations.requestSingleUpdate(provider,listener,Looper.getMainLooper());
        }
    }

    @SuppressWarnings("deprecation")
    private void city(Job job,Location location) {
        if (!job.ready()) return;
        if (location==null || !granted(Manifest.permission.ACCESS_COARSE_LOCATION)
                || SystemClock.elapsedRealtimeNanos()-location.getElapsedRealtimeNanos()>120_000_000_000L) {
            job.finish(false,"未能获取近期的粗略位置。");
            return;
        }
        // Only rounded coordinates go to the OS geocoder. The result never contains coordinates or streets.
        double lat=Math.rint(location.getLatitude()*10)/10;
        double lon=Math.rint(location.getLongitude()*10)/10;
        Geocoder geocoder=new Geocoder(owner.getApplicationContext());
        Thread query=new Thread(()->{
            String city=null;
            try {
                List<Address> addresses=geocoder.getFromLocation(lat,lon,1);
                if (addresses!=null && !addresses.isEmpty()) {
                    Address address=addresses.get(0);
                    city=address.getLocality();
                    if (city==null || city.isEmpty()) city=address.getAdminArea();
                }
            } catch (Exception ignored) {}
            String name=city;
            main.post(()->{
                if (!job.ready()) return;
                if (!granted(Manifest.permission.ACCESS_COARSE_LOCATION) || name==null
                        || !name.matches("[\\p{L}\\p{M} ·.'’()-]{1,40}")) job.finish(false,"未能确认所在城市。");
                else job.finish(true,"粗略定位显示所在城市或地区可能是「"+name+"」。");
            });
        },"Lunacia-city");
        Runnable cancel=job.cleanup;
        job.cleanup=()->{ query.interrupt(); if (cancel!=null) cancel.run(); };
        query.start();
    }
}
