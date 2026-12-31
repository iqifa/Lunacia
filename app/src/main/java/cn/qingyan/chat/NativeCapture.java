package cn.qingyan.chat;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.speech.RecognizerIntent;
import android.util.Base64;
import android.view.WindowManager;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One approved action, one foreground interaction. No WebView access to media or URI grants. */
final class NativeCapture {
    interface Callback {
        boolean valid();
        void finish(boolean ok,String result,String imageBase64);
    }

    private final Activity owner;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final HashMap<String,Long> consumed=new HashMap<>();
    private Session current;
    private boolean closed,resumed;
    private static final int FIRST=830, LAST=849;
    // Reserve codes until a system reply arrives, including after stop or timeout.
    // A late voice recognition result must never be attached to a different turn.
    private static final boolean[] reserved=new boolean[LAST-FIRST+1];

    NativeCapture(Activity owner) { this.owner=owner; }

    void resume(boolean visible) { resumed=visible; }

    void run(PhoneAction action,Callback cb) {
        long now=System.currentTimeMillis();
        consumed.values().removeIf(expiry -> expiry<=now);
        if (closed || current!=null || !cb.valid() || consumed.containsKey(action.id)) {
            cb.finish(false,"本次申请已使用、失效或还有一项操作未结束。",null);
            return;
        }
        if (!resumed || !owner.hasWindowFocus()) {
            cb.finish(false,"请回到 Lunacia 前台后再操作。",null);
            return;
        }
        consumed.put(action.id,action.expires);
        Session item=new Session(action,cb);
        current=item;
        long remaining=Math.min(300_000L,action.expires-System.currentTimeMillis());
        if (remaining<=0) { item.timeout.run(); return; }
        main.postDelayed(item.timeout,remaining);
        item.start();
    }

    void permissions(int code) { received(code,true,0,null); }
    void result(int code,int result,Intent data) { received(code,false,result,data); }

    private void received(int code,boolean permission,int result,Intent data) {
        if (code<FIRST || code>LAST) return;
        reserved[code-FIRST]=false;
        Session item=current;
        if (item==null || item.waiting!=code || item.permission!=permission) return;
        item.waiting=0;
        // Results can arrive before onResume. Check the same grant after resuming.
        final long deadline=android.os.SystemClock.elapsedRealtime()+1500;
        main.post(new Runnable() {
          @Override public void run() {
            if (closed || current!=item) return;
            if (!resumed && android.os.SystemClock.elapsedRealtime()<deadline) {
                main.postDelayed(this,50);
                return;
            }
            if (!item.valid()) return;
            try {
                if (permission) item.camera();
                else if (result!=Activity.RESULT_OK) item.cancel();
                else if (item.speech) item.words(data);
                else if (item.saving) item.save(data);
                else item.captured();
            } catch (Exception e) {
                item.finish(false,"系统未返回可用的拍摄或识别结果。",null);
            }
          }
        });
    }

    void stop() { if (current!=null) current.cancel(); }

    void destroy() {
        closed=true;
        if (current!=null) current.release();
        io.shutdownNow();
    }

    private final class Session {
        final PhoneAction action;
        final Callback callback;
        final boolean speech;
        final Runnable timeout=() -> finish(false,"授权已到期，操作停止。",null);
        int waiting;
        boolean permission,saving;
        volatile boolean stopped;
        Uri output;
        RandomAccessFile photo;
        AlertDialog prompt;

        Session(PhoneAction action,Callback cb) {
            this.action=action;
            callback=cb;
            speech="voice".equals(action.kind);
        }

        boolean valid() {
            if (current!=this || closed) return false;
            KeyguardManager keyguard=owner.getSystemService(KeyguardManager.class);
            if (!resumed || owner.isDestroyed() || owner.isFinishing() || !callback.valid()
                    || (keyguard!=null && keyguard.isKeyguardLocked())
                    || action.expires<=System.currentTimeMillis()) {
                finish(false,"本次授权已结束，未分享内容。",null);
                return false;
            }
            return true;
        }

        void finish(boolean ok,String message,String encoded) {
            if (current!=this) return;
            if (ok && !valid()) return;
            release();
            callback.finish(ok,message,encoded);
        }

        void cancel() { finish(false,"操作已取消，未分享内容。",null); }

        void release() {
            stopped=true;
            current=null;
            main.removeCallbacks(timeout);
            if (prompt!=null) prompt.dismiss();
            if (output!=null) detach();
            if (photo!=null) {
                try { photo.close(); } catch (IOException ignored) {}
            }
        }

        void detach() {
            photo=CaptureOutput.take(output);
            try { owner.revokeUriPermission(output,Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (RuntimeException ignored) {}
            output=null;
        }

        void launch(Intent intent) {
            if (!valid()) return;
            int index=0;
            while (index<reserved.length && reserved[index]) index++;
            if (index==reserved.length) {
                finish(false,"系统仍有未返回的请求，请稍后重试。",null);
                return;
            }
            waiting=FIRST+index;
            reserved[index]=true;
            permission=intent==null;
            try {
                if (permission) owner.requestPermissions(new String[]{Manifest.permission.CAMERA},waiting);
                else owner.startActivityForResult(intent,waiting);
            } catch (RuntimeException e) {
                reserved[index]=false;
                finish(false,speech?"设备没有可用的系统语音识别服务。":
                        saving?"无法打开系统保存窗口。":"无法启动系统相机，请检查相机权限。",null);
            }
        }

        void start() {
            if (!valid()) return;
            if (speech && "listen".equals(action.target)) {
                confirm("说一句话","系统语音识别服务可能联网处理声音。识别后请核对文字，再决定是否发给云端。Lunacia 不接收录音。",
                        "开始识别",null,() -> launch(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,true)
                                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS,1)));
            } else if ("camera".equals(action.kind) && ("open".equals(action.target)
                    || "photo".equals(action.target) || "look".equals(action.target))) {
                if (hasCameraPermission()) camera();
                else launch(null);
            } else finish(false,"无法执行这项操作。",null);
        }

        boolean hasCameraPermission() {
            return owner.checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED;
        }

        void camera() {
            if (!valid()) return;
            if (!hasCameraPermission()) {
                finish(false,"未获得相机权限。",null);
                return;
            }
            try {
                if ("open".equals(action.target)) {
                    owner.startActivity(new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA));
                    finish(true,"已请求系统打开相机，没有读取照片。",null);
                    return;
                }
                output=CaptureOutput.create(owner);
                Intent capture=new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT,output)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);
                capture.setClipData(ClipData.newRawUri("photo",output));
                launch(capture);
            } catch (Exception e) {
                finish(false,"系统相机不可用，未获取照片。",null);
            }
        }

        void words(Intent data) {
            ArrayList<String> options=data==null?null:data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            String text=options==null || options.isEmpty() || options.get(0)==null?"":
                    options.get(0).replaceAll("[\\p{Cc}\\p{Cf}]"," ").trim();
            if (text.isEmpty() || text.length()>500) {
                finish(false,"未识别出有效的短句，请重试。",null);
                return;
            }
            confirm("将这段文字发给云端？",text,"发送文字",null,() -> finish(true,text,null));
        }

        void captured() throws IOException {
            detach();
            if (photo==null || photo.length()<4 || photo.length()>48_000_000L) {
                finish(false,"相机未返回可用照片，未分享内容。",null);
                return;
            }
            if ("photo".equals(action.target)) {
                photo.seek(0);
                if (photo.readUnsignedShort()!=0xffd8) {
                    finish(false,"相机没有返回 JPEG 图片，未保存。",null);
                    return;
                }
                saving=true;
                launch(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/jpeg").putExtra(Intent.EXTRA_LOCAL_ONLY,true)
                        .putExtra(Intent.EXTRA_TITLE,"Lunacia-"+System.currentTimeMillis()+".jpg"));
                return;
            }
            io.execute(() -> {
                try {
                    byte[] jpeg=preview(photo);
                    Bitmap image=BitmapFactory.decodeByteArray(jpeg,0,jpeg.length);
                    if (image==null) throw new IOException();
                    String encoded=Base64.encodeToString(jpeg,Base64.NO_WRAP);
                    photo.close();
                    main.post(() -> {
                        if (valid()) confirm("发送这张照片？","仅将预览中的压缩照片发送到你的云端及视觉模型。已去除原始照片的位置等元数据。",
                                "发送照片",image,() -> finish(true,"已确认分享一张照片。",encoded));
                    });
                } catch (Exception | OutOfMemoryError e) {
                    main.post(() -> finish(false,"无法读取或压缩照片，未分享内容。",null));
                }
            });
        }

        void save(Intent data) {
            Uri destination=data==null?null:data.getData();
            if (destination==null || !"content".equals(destination.getScheme()) ||
                    (data.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0) {
                finish(false,"没有可写入的保存位置。",null);
                return;
            }
            io.execute(() -> {
                try {
                    if (stopped) return;
                    try (OutputStream out=owner.getContentResolver().openOutputStream(destination,"wt")) {
                        if (out==null) throw new IOException();
                        byte[] chunk=new byte[65536];
                        photo.seek(0);
                        long remaining=photo.length();
                        if (remaining<4 || remaining>48_000_000L) throw new IOException();
                        while (remaining>0 && !stopped) {
                            int n=photo.read(chunk,0,(int)Math.min(chunk.length,remaining));
                            if (n<=0) throw new IOException();
                            out.write(chunk,0,n);
                            remaining-=n;
                        }
                    }
                    main.post(() -> finish(true,"照片已保存到你选择的位置，未向云端发送照片。",null));
                } catch (Exception e) {
                    main.post(() -> finish(false,"照片保存失败，请检查保存位置和可用空间。",null));
                }
            });
        }

        void confirm(String title,String note,String accept,Bitmap image,Runnable onAccept) {
            if (!valid()) return;
            AlertDialog.Builder builder=new AlertDialog.Builder(owner).setTitle(title).setMessage(note)
                    .setPositiveButton(accept,(dialog,which) -> { if (valid()) onAccept.run(); })
                    .setNegativeButton("取消",(dialog,which) -> cancel())
                    .setOnCancelListener(dialog -> cancel());
            if (image!=null) {
                ImageView preview=new ImageView(owner);
                preview.setImageBitmap(image);
                preview.setAdjustViewBounds(true);
                preview.setMaxHeight(owner.getResources().getDisplayMetrics().heightPixels/3);
                preview.setContentDescription("待发送的照片");
                builder.setView(preview);
            }
            try {
                prompt=builder.create();
                if (prompt.getWindow()!=null) prompt.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                prompt.show();
                prompt.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
            } catch (RuntimeException e) {
                finish(false,"未能显示确认窗口，已取消分享。",null);
            }
        }
    }

    /** Bound decoded pixels, normalize orientation and strip EXIF by encoding only pixels.
     * The same JPEG is used for the preview and upload. No gallery item is inserted. */
    private static byte[] preview(RandomAccessFile source) throws IOException {
        BitmapFactory.Options options=new BitmapFactory.Options();
        source.seek(0);
        options.inJustDecodeBounds=true;
        BitmapFactory.decodeFileDescriptor(source.getFD(),null,options);
        int size=Math.max(options.outWidth,options.outHeight);
        if (size>32000 || Math.min(options.outWidth,options.outHeight)<1) throw new IOException();
        source.seek(0);
        int orientation=ExifInterface.ORIENTATION_NORMAL;
        try {
            orientation=new ExifInterface(source.getFD()).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
        } catch (IOException ignored) {}
        options.inJustDecodeBounds=false;
        options.inSampleSize=1;
        while (size/options.inSampleSize>1920) options.inSampleSize*=2;
        source.seek(0);
        Bitmap image=BitmapFactory.decodeFileDescriptor(source.getFD(),null,options);
        if (image==null) throw new IOException();
        Matrix transform=new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1,1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1,-1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(270); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: transform.setRotate(90); transform.postScale(-1,1); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: transform.setRotate(270); transform.postScale(-1,1); break;
        }
        float scale=Math.min(1f,1280f/Math.max(image.getWidth(),image.getHeight()));
        transform.postScale(scale,scale);
        Bitmap scaled=Bitmap.createBitmap(image,0,0,image.getWidth(),image.getHeight(),transform,true);
        if (scaled!=image) image.recycle();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try {
            for (int quality:new int[]{86,72,55,40}) {
                bytes.reset();
                if (scaled.compress(Bitmap.CompressFormat.JPEG,quality,bytes) && bytes.size()<=480000)
                    return bytes.toByteArray();
            }
            throw new IOException();
        } finally { scaled.recycle(); }
    }
}
