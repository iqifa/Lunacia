package cn.qingyan.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Native screen task launcher. Defaults to continuous autonomous control; app choice is optional. */
public final class ScreenTaskActivity extends Activity {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private int bg, surface, ink, muted, accent, soft;
    private ScrollView scroll;
    private LinearLayout result;
    private TextView status, destination, permission;
    private Button settings, choose, launchBtn, stop;
    private EditText task;
    private RadioButton operate, look;
    private AlertDialog popup;
    private ScreenTaskService.AppEntry selected;
    private Model model;
    private int session;
    private boolean foreground, busy;

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private <T extends View> T row(LinearLayout parent, T view, int space) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1,-2);
        params.topMargin = dp(space);
        parent.addView(view,params);
        return view;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout v = row(parent,new LinearLayout(this),16);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(18),dp(16),dp(18),dp(16));
        v.setBackground(shape(surface,20));
        return v;
    }

    private TextView label(LinearLayout parent, String text, int size, int color, int space) {
        TextView v = row(parent,new TextView(this),space);
        v.setText(text);
        v.setTextSize(size);
        v.setLineSpacing(dp(3),1);
        v.setTextColor(color);
        if (size >= 17) v.setTypeface(Typeface.DEFAULT_BOLD);
        return v;
    }

    private Button button(LinearLayout parent, String text, boolean primary, View.OnClickListener click) {
        Button b = row(parent,new Button(this),12);
        b.setText(text);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setMinHeight(dp(48));
        b.setSingleLine(false);
        b.setPadding(dp(12),dp(10),dp(12),dp(10));
        b.setTextColor(primary ? 0xffffffff : accent);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(0x275746d9),
                shape(primary ? 0xff6052df : soft,15), null));
        b.setOnClickListener(click);
        return b;
    }

    private RadioButton option(RadioGroup group, String text) {
        RadioButton b = new RadioButton(this);
        b.setId(View.generateViewId());
        b.setText(text);
        b.setTextColor(ink);
        b.setTextSize(15);
        b.setMinHeight(dp(46));
        b.setButtonTintList(ColorStateList.valueOf(accent));
        group.addView(b,new RadioGroup.LayoutParams(-1,-2));
        return b;
    }

    @Override protected void onCreate(Bundle state) {
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        if (dark) setTheme(android.R.style.Theme_Material_NoActionBar);
        super.onCreate(state);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        bg = dark ? 0xff141522 : 0xfff8f9fe;
        surface = dark ? 0xff212335 : 0xffffffff;
        ink = dark ? 0xfff3f4ff : 0xff1b2037;
        muted = dark ? 0xffb9bfd6 : 0xff5e647b;
        accent = dark ? 0xffbcb5ff : 0xff5849d8;
        soft = dark ? 0xff322f53 : 0xffefedff;
        scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        LinearLayout body = new LinearLayout(this);
        body.setPadding(dp(18),dp(8),dp(18),dp(28));
        body.setOrientation(LinearLayout.VERTICAL);
        body.setFocusableInTouchMode(true);
        scroll.addView(body);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            scroll.setOnApplyWindowInsetsListener((v,i) -> {
                Insets safe = i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
                v.setPadding(safe.left,safe.top,safe.right,safe.bottom);
                return WindowInsets.CONSUMED;
            });
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            WindowInsetsController insets = getWindow().getInsetsController();
            if (insets != null) insets.setSystemBarsAppearance(dark ? 0 : light,light);
        }
        Button back = button(body,"←  返回轻言",false,v -> finish());
        back.getLayoutParams().width = ViewGroup.LayoutParams.WRAP_CONTENT;
        label(body,"屏幕任务",26,ink,14);
        if (Build.VERSION.SDK_INT < 34) {
            label(body,"自主看屏与操控需要 Android 14 或更高版本。",15,muted,12);
            return;
        }
        label(body,"直接说目标即可，她会自动打开应用、点击、输入、滚动直到完成。",14,muted,6);

        result = card(body);
        result.setVisibility(View.GONE);
        label(result,"任务进度与结果",17,ink,0);
        status = label(result,"",15,ink,8);
        stop = button(result,"停止任务",false,v -> { ScreenTaskService.stopTask(); refresh(); });
        stop.setTextColor(dark ? 0xffff9ba6 : 0xffb6293e);

        LinearLayout draft = card(body);
        label(draft,"想让她做什么？",17,ink,0);
        task = row(draft,new EditText(this),10);
        task.setHint("例如：打开B站搜索明日方舟并点开第一个视频");
        task.setTextSize(16);
        task.setTextColor(ink);
        task.setHintTextColor(muted);
        task.setBackground(shape(bg,12));
        task.setPadding(dp(12),dp(12),dp(12),dp(12));
        task.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        task.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        task.setFilters(new InputFilter[]{new InputFilter.LengthFilter(600)});
        task.setGravity(Gravity.TOP | Gravity.START);
        task.setMinLines(2);

        label(draft,"起始应用（可选，留空自动识别）",15,muted,16);
        choose = button(draft,"自动识别（按任务内容自动打开 App）",false,v -> pickTarget());

        label(draft,"执行模式",15,muted,14);
        RadioGroup choices = row(draft,new RadioGroup(this),4);
        choices.setOrientation(RadioGroup.VERTICAL);
        operate = option(choices,"连续操控（自主打开应用、点击、输入、滚动、返回，最多 24 轮）");
        look = option(choices,"只看一帧，回答问题");
        choices.check(operate.getId());

        launchBtn = button(body,"立即开始",true,v -> startNow());

        LinearLayout setup = card(body);
        label(setup,"视觉模型",17,ink,0);
        destination = label(setup,"正在读取本机模型配置…",15,accent,6);
        permission = label(setup,"",16,ink,12);
        settings = button(setup,"打开无障碍设置",false,v -> {
            try { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
            catch (RuntimeException unavailable) { notice("请在系统设置中搜索「无障碍」，开启「轻言屏幕任务」。"); }
        });
        label(body,"运行中点击右上角红色「轻言 · 停止」可随时叫停，锁屏也会自动停止。",13,muted,12);
    }

    private void notice(String message) {
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();
    }

    private void refresh() {
        boolean ready = ScreenTaskService.connected(), running = ScreenTaskService.running();
        String text = ScreenTaskService.status();
        if (text == null) text = "";
        if (!text.contentEquals(status.getText())) status.setText(text);
        result.setVisibility(running || !text.isEmpty() ? View.VISIBLE : View.GONE);
        stop.setVisibility(running ? View.VISIBLE : View.GONE);
        String permissionText = ready ? "无障碍服务已连接" : "请开启「轻言屏幕任务」无障碍服务";
        if (!permissionText.contentEquals(permission.getText())) permission.setText(permissionText);
        settings.setEnabled(!running && !busy);
        choose.setEnabled(!running && !busy);
        launchBtn.setEnabled(!busy && !running && ready && model != null);
        String title = running ? "任务进行中" : busy ? "正在启动…" : model == null ? "请先在首页配置视觉模型"
                : !ready ? "请先开启无障碍服务" : "立即开始";
        if (!title.contentEquals(launchBtn.getText())) launchBtn.setText(title);
        launchBtn.setAlpha(launchBtn.isEnabled() ? 1 : .55f);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            refresh();
            scroll.postDelayed(this,1000);
        }
    };

    @Override protected void onResume() {
        super.onResume();
        if (Build.VERSION.SDK_INT < 34) return;
        foreground = true;
        busy = false;
        final int token = ++session;
        worker.execute(() -> {
            Model loaded = null;
            try { loaded = readModel(this,false); } catch (Exception ignored) { }
            Model current = loaded;
            runOnUiThread(() -> {
                if (!foreground || session != token) return;
                model = current;
                destination.setText(model == null ? "请返回首页，配置一个支持看图的模型。" : model.display());
                refresh();
            });
        });
        poll.run();
    }

    @Override protected void onPause() {
        foreground = false;
        scroll.removeCallbacks(poll);
        if (popup != null) popup.dismiss();
        super.onPause();
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    static final class Model {
        final String protocol, url, name, key;

        Model(String id, JSONObject profile, boolean needKey) throws Exception {
            protocol = "claude".equals(id) ? "anthropic" : "openai";
            url = profile.getString("endpoint");
            name = profile.getString("model");
            key = needKey ? profile.getString("key") : "";
            if (!ChatClient.validEndpoint(url) || URI.create(url).getRawQuery() != null || name.trim().isEmpty())
                throw new IllegalArgumentException();
        }

        String display() { return name + "  (" + URI.create(url).getRawAuthority() + ")"; }
    }

    static Model readModel(Activity context, boolean needKey) throws Exception {
        Vault vault = new Vault(context);
        String id = vault.read("active");
        if (id.isEmpty()) return null;
        return new Model(id,new JSONObject(vault.read("profile_" + id)),needKey);
    }

    private void pickTarget() {
        busy = true;
        refresh();
        int token = session;
        worker.execute(() -> {
            List<ScreenTaskService.AppEntry> apps;
            try { apps = ScreenTaskService.installedApps(this); }
            catch (RuntimeException e) { apps = new ArrayList<>(); }
            List<ScreenTaskService.AppEntry> items = apps;
            runOnUiThread(() -> {
                if (!foreground || session != token) return;
                busy = false;
                refresh();
                ArrayList<String> names = new ArrayList<>();
                names.add("自动识别（按任务内容自动打开 App）");
                for (ScreenTaskService.AppEntry app : items) names.add(app.label + "\n" + app.pkg);
                ArrayAdapter<String> adapter = new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,names) {
                    @Override public View getView(int position, View convert, ViewGroup parent) {
                        TextView item = (TextView)super.getView(position,convert,parent);
                        item.setSingleLine(false);
                        item.setTextSize(15);
                        item.setPadding(dp(20),dp(10),dp(20),dp(10));
                        return item;
                    }
                };
                AlertDialog dialog = new AlertDialog.Builder(this).setTitle("选择起始应用（可选）")
                        .setAdapter(adapter,(d,index) -> {
                            if (index == 0) {
                                selected = null;
                                choose.setText("自动识别（按任务内容自动打开 App）");
                            } else {
                                selected = items.get(index - 1);
                                choose.setText(selected.label + " (" + selected.pkg + ")");
                            }
                        }).setNegativeButton("取消",null).create();
                popup = dialog;
                dialog.setOnDismissListener(d -> { if (popup == dialog) popup = null; });
                dialog.show();
            });
        });
    }

    private void startNow() {
        String goal = task.getText().toString().trim();
        boolean actions = operate.isChecked();
        if (goal.isEmpty()) { task.setError("请输入想让她做的事"); task.requestFocus(); return; }
        if (!foreground || busy || !ScreenTaskService.connected() || ScreenTaskService.running()) return;
        busy = true;
        refresh();
        int token = session;
        ScreenTaskService.AppEntry picked = selected;
        worker.execute(() -> {
            Model loaded = null;
            try { loaded = readModel(this,true); } catch (Exception ignored) { }
            Model current = loaded;
            runOnUiThread(() -> {
                if (!foreground || token != session) return;
                busy = false;
                refresh();
                if (current == null) {
                    notice("未读取到模型配置，请先在首页配置视觉模型。");
                    return;
                }
                try {
                    task.clearFocus();
                    WindowInsetsController insets = getWindow().getInsetsController();
                    if (insets != null) insets.hide(WindowInsets.Type.ime());
                    Intent launch = picked == null ? null
                            : Intent.makeMainActivity(picked.component).setPackage(picked.pkg)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                    ScreenTaskService.begin(this,launch,picked == null ? "" : picked.pkg,goal,actions,
                            current.protocol,current.url,current.key,current.name);
                    scroll.scrollTo(0,0);
                    refresh();
                } catch (Exception e) {
                    notice("无法启动，请检查无障碍服务是否已开启。");
                }
            });
        });
    }
}
