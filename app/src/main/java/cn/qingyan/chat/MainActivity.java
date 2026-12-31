package cn.qingyan.chat;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/** The bundled document receives cloud snapshots over a single origin-bound message port. */
public final class MainActivity extends Activity {
    private static final String ORIGIN = "https://appassets.androidplatform.net";
    private FrameLayout root;
    private WebView web;
    private WebMessagePort port;
    private CloudController cloud;
    private volatile boolean closed;

    private static byte[] readBytes(InputStream input) throws java.io.IOException {
        try (InputStream src = input; ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = src.read(buffer)) != -1) data.write(buffer,0,n);
            return data.toByteArray();
        }
    }

    private String asset(String name) throws java.io.IOException {
        return new String(readBytes(getAssets().open(name)),StandardCharsets.UTF_8);
    }

    private String drawableData(int id) throws java.io.IOException {
        return Base64.encodeToString(readBytes(getResources().openRawResource(id)),Base64.NO_WRAP);
    }

    private boolean dark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    @SuppressWarnings("deprecation")
    private void colors() {
        boolean night = dark();
        int bg = night ? 0xff141522 : 0xfff8f9fe;
        web.setBackgroundColor(bg);
        root.setBackgroundColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController insets = getWindow().getInsetsController();
            int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                    WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if (insets != null) insets.setSystemBarsAppearance(night ? 0 : flags,flags);
        } else {
            getWindow().getDecorView().setSystemUiVisibility(night ? 0 :
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
        if (Build.VERSION.SDK_INT < 35) {
            getWindow().setStatusBarColor(bg);
            getWindow().setNavigationBarColor(bg);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @SuppressWarnings("deprecation")
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        cloud = new CloudController(this,this::post);
        root = new FrameLayout(this);
        web = new WebView(this);
        root.addView(web, new FrameLayout.LayoutParams(-1,-1));
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((view,insets) -> {
                Insets safe = insets.getInsets(WindowInsets.Type.systemBars() |
                        WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        setContentView(root);
        colors();
        web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        web.setSaveEnabled(false);
        web.setFilterTouchesWhenObscured(true);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setBlockNetworkLoads(true);
        settings.setAllowContentAccess(false);
        settings.setAllowFileAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setDomStorageEnabled(false);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return true;
            }
            @Override public void onPageFinished(WebView view, String url) {
                // Some WebViews report the history URL for loadDataWithBaseURL.
                // The actual receiver is restricted by postWebMessage's exact target origin.
                if (closed || port != null) return;
                WebMessagePort[] pair = view.createWebMessageChannel();
                port = pair[0];
                port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
                    @Override public void onMessage(WebMessagePort source, WebMessage event) {
                        if (closed || event.getData() == null) return;
                        String data = event.getData();
                        if (data.length() <= 1_200_000) dispatch(data);
                    }
                });
                view.postWebMessage(new WebMessage("qingyan", new WebMessagePort[]{pair[1]}), Uri.parse(ORIGIN));
                send("theme",dark() ? "dark" : "light");
                if (CloudJob.OPEN.equals(getIntent().getAction())) send("cloudOpen","");
            }
        });
        try {
            // Share the launcher artwork without enabling network or file access in WebView.
            String css = asset("app.css")
                    .replace("/* APP_PORTRAIT */",drawableData(R.drawable.lunacia_portrait))
                    .replace("/* APP_EXPRESSIONS */",drawableData(R.drawable.lunacia_expressions));
            String page = asset("index.html").replace("/* APP_CSS */",css)
                    .replace("/* APP_JS */",asset("app.js"));
            web.loadDataWithBaseURL(ORIGIN + "/",page,"text/html","UTF-8",ORIGIN + "/");
        } catch (Exception e) {
            Toast.makeText(this,"界面加载失败，请重新安装。",Toast.LENGTH_LONG).show();
        }
    }

    private void post(String json) {
        runOnUiThread(() -> {
            if (!closed && port != null) port.postMessage(new WebMessage(json));
        });
    }

    private void send(String type,String value) {
        try { post(new JSONObject().put("type",type).put("value",value).toString()); }
        catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    private void copy(String value) {
        runOnUiThread(() -> {
            if (closed) return;
            if (value.length() > 180000) {
                send("toast","内容过长，请长按文字分段复制。");
                return;
            }
            try {
                ClipboardManager clip = getSystemService(ClipboardManager.class);
                if (clip != null) {
                    clip.setPrimaryClip(ClipData.newPlainText("Lunacia",value));
                    if (Build.VERSION.SDK_INT < 33) send("toast","已复制");
                }
            } catch (RuntimeException unavailable) {
                send("toast","无法复制，请长按选取文字。");
            }
        });
    }

    private void dispatch(String data) {
        try {
            JSONObject cmd = new JSONObject(data);
            switch (cmd.getString("op")) {
                case "cloud": cloud.handle(cmd); break;
                case "copy": copy(cmd.getString("text")); break;
                case "exit": moveTaskToBack(true); break;
                case "accessibility": openSettings(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); break;
                case "listener": openSettings(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); break;
                case "emergencyOff": cloud.emergencyOff(); break;
                case "notifications":
                    openSettings(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()));
                    break;
                case "battery": openSettings(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); break;
            }
        } catch (JSONException invalid) {
            send("toast","无法读取操作，请重试。");
        }
    }

    private void openSettings(Intent intent) {
        if (!hasWindowFocus() || isFinishing()) return;
        try { startActivity(intent); }
        catch (RuntimeException unavailable) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package",getPackageName(),null)));
            } catch (RuntimeException ignored) { send("toast","请在系统设置中搜索 Lunacia。"); }
        }
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        colors();
        send("theme",dark() ? "dark" : "light");
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (port == null) super.onBackPressed();
        else send("back","");
    }

    @Override protected void onResume() {
        super.onResume();
        cloud.resume(true);
    }

    @Override protected void onPause() {
        cloud.resume(false);
        super.onPause();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (CloudJob.OPEN.equals(intent.getAction())) send("cloudOpen","");
    }

    @SuppressWarnings("deprecation")
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if (requestCode == CloudController.PICK_BOOK) {
            android.net.Uri uri = resultCode == RESULT_OK && data != null ? data.getData() : null;
            root.post(() -> cloud.picked(uri));
        } else if (requestCode==CloudController.PROJECTION)
            cloud.projectionResult(resultCode==RESULT_OK ? data : null);
        else if (requestCode>=830 && requestCode<=849)
            cloud.capture.result(requestCode,resultCode,data);
    }

    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(requestCode,permissions,results);
        if (requestCode == CloudController.NOTIFICATIONS)
            cloud.notificationResult(results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED);
        else if (requestCode==CloudController.MEDIA_AUDIO)
            cloud.audioResult(results.length>0 && results[0]==PackageManager.PERMISSION_GRANTED);
        else if (requestCode>=810 && requestCode<=829) cloud.devices.permissions(requestCode);
        else if (requestCode>=830 && requestCode<=849) cloud.capture.permissions(requestCode);
    }

    @Override public void onDestroy() {
        closed = true;
        cloud.destroy();
        if (port != null) port.close();
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
