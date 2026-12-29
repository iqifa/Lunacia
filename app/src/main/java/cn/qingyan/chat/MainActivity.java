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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Only the bundled document is allowed. Local chat and cloud requests use separate native clients. */
public final class MainActivity extends Activity {
    private static final String ORIGIN = "https://appassets.androidplatform.net";
    private final ExecutorService state = Executors.newSingleThreadExecutor();
    private final ExecutorService network = Executors.newFixedThreadPool(2);
    private FrameLayout root;
    private WebView web;
    private WebMessagePort port;
    private CloudController cloud;
    private ChatBook book;
    private volatile ChatClient current;
    private volatile boolean closed;

    private String asset(String name) throws Exception {
        try (InputStream src = getAssets().open(name); ByteArrayOutputStream data = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int n;
            while ((n = src.read(buffer)) != -1) data.write(buffer,0,n);
            return data.toString(StandardCharsets.UTF_8.name());
        }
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
                        if (data.length() > 2000000) return;
                        state.execute(() -> dispatch(data));
                    }
                });
                view.postWebMessage(new WebMessage("qingyan", new WebMessagePort[]{pair[1]}), Uri.parse(ORIGIN));
                send("theme",dark() ? "dark" : "light");
                if (CloudJob.OPEN.equals(getIntent().getAction())) send("cloudOpen","");
            }
        });
        try {
            String page = asset("index.html").replace("/* APP_CSS */",asset("app.css"))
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
                    clip.setPrimaryClip(ClipData.newPlainText("轻言",value));
                    if (Build.VERSION.SDK_INT < 33) send("toast","已复制");
                }
            } catch (RuntimeException unavailable) {
                send("toast","无法复制，请长按选取文字。");
            }
        });
    }

    private void dispatch(String data) {
        if (closed) return;
        String op = "";
        try {
            JSONObject cmd = new JSONObject(data);
            op = cmd.getString("op");
            if ("screenTask".equals(op)) {
                // This opens an empty native form only. Web content cannot grant consent or supply a task.
                runOnUiThread(() -> {
                    if (!closed && hasWindowFocus() && !isFinishing())
                        startActivity(new Intent(this,ScreenTaskActivity.class));
                });
                return;
            }
            if ("cloud".equals(op)) { cloud.handle(cmd); return; }
            String id = cmd.optString("id");
            if ("copy".equals(op)) { copy(cmd.getString("text")); return; }
            if ("exit".equals(op)) { runOnUiThread(() -> moveTaskToBack(true)); return; }
            if ("cancel".equals(op)) {
                ChatClient task = current;
                if (task != null) {
                    current = null;
                    task.cancel();
                    send("stopped","已停止生成");
                }
                return;
            }
            if (current != null) { send("toast","请先停止生成"); return; }
            if (book == null) book = new ChatBook(new Vault(this),new JSONArray(asset("providers.json")));
            switch (op) {
                case "load": break;
                case "select": book.select(id); break;
                case "configure": book.configure(cmd); break;
                case "forget": book.forget(id); break;
                case "clear": book.clear(id); break;
                case "ask": start(book.request(id,cmd.getString("text"))); return;
                default: return;
            }
            post(book.snapshot().put("action",op).toString());
        } catch (Exception e) {
            String msg = e instanceof ChatBook.InputError ? e.getMessage() : "无法读写本机加密数据，请检查设备存储或重启应用。";
            send("ask".equals(op) ? "failed" : "error",msg);
        }
    }

    private void start(ChatBook.Request req) {
        ChatClient task = new ChatClient();
        current = task;
        network.execute(() -> {
            StringBuilder answer = new StringBuilder();
            StringBuilder pending = new StringBuilder();
            long[] last = {0};
            String error = "";
            try {
                task.run(req.protocol,req.url,req.key,req.model,req.messages,delta -> {
                    answer.append(delta);
                    pending.append(delta);
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now-last[0] >= 40) {
                        chunk(task,pending.toString());
                        pending.setLength(0);
                        last[0] = now;
                    }
                });
            } catch (Exception e) { error = ChatClient.friendly(e); }
            if (pending.length() > 0) chunk(task,pending.toString());
            String failure = error;
            if (!closed && task == current) enqueue(() -> {
                if (task != current || closed) return;
                current = null;
                if (!failure.isEmpty()) { send("failed",failure); return; }
                try {
                    book.commit(req,answer.toString(),task.getReasoning());
                    send("done","");
                } catch (Exception e) {
                    send("failed","回复未保存，未加入下次对话。请检查本机存储。");
                }
            });
        });
    }

    private void enqueue(Runnable action) {
        try { state.execute(action); }
        catch (java.util.concurrent.RejectedExecutionException e) { if (!closed) throw e; }
    }

    private void chunk(ChatClient task,String delta) {
        if (!closed && task == current) enqueue(() -> {
            if (current == task && !closed) send("delta",delta);
        });
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        colors();
        send("theme",dark() ? "dark" : "light");
    }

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
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(requestCode,permissions,results);
        if (requestCode == CloudController.NOTIFICATIONS)
            cloud.notificationResult(results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED);
    }

    @Override public void onDestroy() {
        closed = true;
        cloud.destroy();
        ChatClient task = current;
        if (task != null) task.cancel();
        state.shutdownNow();
        network.shutdownNow();
        if (port != null) port.close();
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }
}
