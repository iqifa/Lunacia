package cn.qingyan.chat;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.CheckedTextView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The application inventory stays on the device. No checkbox is preselected. */
final class GrantPicker {
    interface Listener { void accept(PhoneGrant grant); }
    static final class Choice {
        final String pkg, title;
        final boolean suggested;
        Choice(String pkg, String title, String target) {
            this.pkg=pkg;
            this.title=title;
            suggested=(!target.isEmpty() && (title.contains(target)||target.contains(title)||pkg.equals(target))) ||
                    ("tv.danmaku.bili".equals(pkg) && target.toLowerCase(Locale.ROOT).matches(".*(bilibili|b站|哔哩).*"));
        }
        @Override public String toString() { return title+"\n"+pkg; }
    }

    static List<Choice> inventory(Activity activity, PhoneAction request) {
        PackageManager pm=activity.getPackageManager();
        Set<String> excluded=new HashSet<>();
        excluded.add(activity.getPackageName());
        for (ResolveInfo info:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME),0)) excluded.add(info.activityInfo.packageName);
        ArrayList<Choice> result=new ArrayList<>();
        for (ResolveInfo info:pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER),0)) {
            String pkg=info.activityInfo.packageName;
            if (!PhoneGrant.allowedPackage(pkg)||!excluded.add(pkg)) continue;
            String title=info.loadLabel(pm).toString().replaceAll("[\\p{Cc}\\p{Cf}]","").trim();
            if (title.length()>32) title=title.substring(0,32);
            result.add(new Choice(pkg,title.isEmpty()?pkg:title,request.target));
        }
        result.sort((a,b)->a.suggested==b.suggested ? a.title.compareToIgnoreCase(b.title) : a.suggested?-1:1);
        return result;
    }

    static AlertDialog create(Activity activity,PhoneAction request, List<Choice> options,
                              boolean dedicated, Listener accept, Runnable cancel) {
        int unit=Math.max(1,Math.round(activity.getResources().getDisplayMetrics().density*4));
        LinearLayout panel=new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(5*unit,2*unit,5*unit,0);
        LinearLayout details=new LinearLayout(activity);
        details.setOrientation(LinearLayout.VERTICAL);
        TextView purpose=new TextView(activity);
        purpose.setText(request.reason);
        purpose.setTextSize(16);
        details.addView(purpose);
        TextView hint=new TextView(activity);
        hint.setText("仅本次 · 选 1 至 3 个应用，先打开第一个勾选的应用。目标、控件和窗口画面将经云端发送至"
                +(dedicated?" Gemini 视听模型。":"当前聊天模型。")+"可随时停止。");
        hint.setTextSize(13);
        hint.setPadding(0,unit,0,unit);
        details.addView(hint);
        ListView list=new ListView(activity);
        list.addHeaderView(details,null,false);
        list.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        list.setFilterTouchesWhenObscured(true);
        list.setAdapter(new ArrayAdapter<Choice>(activity,android.R.layout.simple_list_item_multiple_choice,options) {
            @Override public View getView(int i,View reuse,ViewGroup parent) {
                CheckedTextView v=(CheckedTextView)super.getView(i,reuse,parent);
                v.setSingleLine(false);
                v.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1,-2));
                v.setMinHeight(13*unit);
                v.setTextSize(14);
                v.setPadding(0,unit,unit,unit);
                return v;
            }
        });
        int height=activity.getWindowManager().getCurrentWindowMetrics().getBounds().height();
        panel.addView(list,new LinearLayout.LayoutParams(-1,Math.max(24*unit,Math.min(86*unit,height-84*unit))));
        TextView summary=new TextView(activity);
        summary.setTextSize(14);
        panel.addView(summary);
        SeekBar duration=new SeekBar(activity);
        duration.setMax(14);
        duration.setProgress(4);
        duration.setFilterTouchesWhenObscured(true);
        panel.addView(duration);
        CheckBox audio=new CheckBox(activity);
        audio.setText("允许发送此应用的媒体声音片段。需系统授权，不采集麦克风。");
        audio.setTextSize(13);
        audio.setEnabled(false);
        audio.setFilterTouchesWhenObscured(true);
        if (dedicated) panel.addView(audio);
        ArrayList<String> chosen=new ArrayList<>();
        String mode="explore".equals(request.mode)?"自由探索":"指定任务";
        AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(mode+" · 选择范围")
                .setView(panel).setNegativeButton("取消",(d,w)->cancel.run())
                .setPositiveButton("仅本次允许",null).create();
        Runnable render=()->{
            boolean single=chosen.size()==1;
            if (!single) audio.setChecked(false);
            audio.setEnabled(dedicated && single);
            ArrayList<String> names=new ArrayList<>();
            for (String name:chosen) for (Choice choice:options) if (name.equals(choice.pkg)) {
                names.add(choice.title.length()>8?choice.title.substring(0,8)+"…":choice.title);
                break;
            }
            summary.setText("最多 "+(duration.getProgress()+1)+" 分钟  ·  "+
                    (names.isEmpty()?"请选择应用":android.text.TextUtils.join("、",names)));
            if (dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!chosen.isEmpty());
        };
        duration.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
            @Override public void onProgressChanged(SeekBar bar,int value,boolean user) { render.run(); }
        });
        list.setOnItemClickListener((parent,view,position,id)->{
            if (position<1 || position>options.size()) return;
            String pkg=options.get(position-1).pkg;
            if (!list.isItemChecked(position)) chosen.remove(pkg);
            else if (chosen.size()<3) chosen.add(pkg);
            else list.setItemChecked(position,false);
            render.run();
        });
        dialog.setOnShowListener(d->{
            render.run();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if (chosen.isEmpty()||!dialog.getWindow().getDecorView().hasWindowFocus()) return;
                PhoneGrant grant=new PhoneGrant(request.mode,chosen,duration.getProgress()+1,audio.isChecked(),dedicated);
                dialog.dismiss();
                accept.accept(grant);
            });
        });
        return dialog;
    }
}
