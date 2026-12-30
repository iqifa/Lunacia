package cn.qingyan.chat;

import android.accessibilityservice.AccessibilityService;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** A single accessibility window keeps the emergency stop visible even during a prompt. */
final class ScreenOverlay {
    interface Reply { void submit(String text, Boolean confirmed); }

    private final AccessibilityService service;
    private final WindowManager windows;
    private final WindowManager.LayoutParams layout;
    private final LinearLayout card;
    private final TextView status;
    private String caption="准备中";
    private final Button stop;

    ScreenOverlay(AccessibilityService service, Runnable onStop) {
        this.service = service;
        windows = service.getSystemService(WindowManager.class);
        layout = new WindowManager.LayoutParams(-2,-2,WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.END;
        layout.x = layout.y = dp(8);
        card = new LinearLayout(service);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(6),dp(4),dp(6),dp(4));
        card.setBackground(shape(0xf5222337,22));
        card.setElevation(dp(5));
        LinearLayout bar = new LinearLayout(service);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        status = new TextView(service);
        status.setTextColor(0xffffffff);
        status.setTextSize(14);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setMaxWidth(dp(188));
        status.setPadding(dp(10),0,dp(8),0);
        status.setText("Lunacia · 准备中");
        bar.addView(status,new LinearLayout.LayoutParams(-2,-2,1));
        stop = button("停止",0xffbc2748,v -> onStop.run());
        bar.addView(stop);
        card.addView(bar,-1,-2);
        windows.addView(card,layout);
    }

    private int dp(int n) {
        return Math.round(n * service.getResources().getDisplayMetrics().density);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private Button button(String text, int color, View.OnClickListener onClick) {
        Button b = new Button(service);
        b.setText(text);
        b.setTextColor(0xffffffff);
        b.setTextSize(14);
        b.setMinWidth(dp(54));
        b.setMinHeight(dp(42));
        b.setPadding(dp(10),dp(4),dp(10),dp(4));
        b.setBackground(shape(color,18));
        b.setFilterTouchesWhenObscured(true);
        b.setOnClickListener(onClick);
        return b;
    }

    void status(int round, String caption) {
        this.caption=caption;
        int i=status.getText().toString().indexOf('\n');
        if (i>0) status.setText(status.getText().toString().substring(0,i)+"\n"+caption);
    }

    void clock(ScreenGuard guard,long now) {
        long seconds=(guard.remaining(now)+999)/1000;
        String mode=guard.grant.label()+(guard.grant.audio?" · 声音":"");
        status.setText(mode+"  "+seconds/60+":"+((seconds%60)<10?"0":"")+seconds%60
                +"  "+guard.round()+"/"+guard.limit+"\n"+caption);
    }

    void prompt(int round, String caption, Reply reply) {
        status(round,"等待回复");
        stop.setText("结束操控");
        LinearLayout body = new LinearLayout(service);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(10),dp(6),dp(10),dp(10));
        TextView title = new TextView(service);
        title.setText("她想问你");
        title.setTextColor(0xffc3baff);
        title.setTextSize(17);
        body.addView(title);
        TextView detail = new TextView(service);
        detail.setText(caption);
        detail.setTextColor(0xffffffff);
        detail.setTextSize(16);
        detail.setPadding(0,dp(6),0,dp(8));
        body.addView(detail);

        EditText input = new EditText(service);
        input.setTextColor(0xff24253a);
        input.setHintTextColor(0xff65657a);
        input.setHint("输入回复，请勿提供密码或验证码");
        input.setMaxLines(3);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(800)});
        input.setBackground(shape(0xfff5f4ff,12));
        input.setPadding(dp(10),dp(10),dp(10),dp(10));
        body.addView(input,-1,-2);

        LinearLayout actions = new LinearLayout(service);
        actions.setPadding(0,dp(10),0,0);
        Button secondary = button("继续",0xff494961,v -> reply.submit("继续",null));
        Button primary = button("发送回复",0xff6253ce,v -> reply.submit(input.getText().toString(),null));
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0,-2,1);
        left.rightMargin = dp(8);
        actions.addView(secondary,left);
        actions.addView(primary,new LinearLayout.LayoutParams(0,-2,1));
        body.addView(actions,-1,-2);
        ScrollView scroll = new ScrollView(service);
        scroll.addView(body,-1,-2);
        card.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        layout.width = Math.min(dp(360),service.getResources().getDisplayMetrics().widthPixels-dp(16));
        layout.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        windows.updateViewLayout(card,layout);
    }

    void collapse() {
        hideKeyboard();
        card.removeViewAt(1);
        stop.setText("停止");
        layout.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        layout.width = WindowManager.LayoutParams.WRAP_CONTENT;
        windows.updateViewLayout(card,layout);
    }

    private void hideKeyboard() {
        if (card.getChildCount() < 2) return;
        try {
            service.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(card.getWindowToken(),0);
        } catch (RuntimeException ignored) { }
    }

    void remove() {
        hideKeyboard();
        try { windows.removeViewImmediate(card); } catch (RuntimeException ignored) { }
    }
}
