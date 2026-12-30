package cn.qingyan.chat;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Bundle;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One authorized application window. No display-wide capture or blind coordinate clicks. */
final class ScreenWindow {
    static final class Stop extends Exception {
        Stop(String reason) { super(reason); }
    }

    private static final int MAX_NODES = 1500;
    private static final int MAX_DEPTH = 48;
    private static final int MAX_TARGETS = 80;

    private final ArrayList<Control> targets = new ArrayList<>();
    private final Rect display = new Rect();
    private final Rect bounds = new Rect();
    final String pkg, appLabel;
    final int id;
    private int visited;
    final MediaEvidence media = new MediaEvidence();
    private int fingerprint;
    private String candidate="",candidateTag="";

    private static final class Control {
        final AccessibilityNodeInfo node;
        final Rect rect;
        final String label,tag;
        final int semantics;
        final String kind; // "click", "edit", "scroll"
        Control(AccessibilityNodeInfo node, Rect rect, String label, String kind) {
            this.node = node;
            this.rect = rect;
            this.label = label;
            this.kind = kind;
            String id=string(node.getViewIdResourceName());
            tag=id.substring(id.lastIndexOf('/')+1);
            semantics=signature();
        }
        int signature() {
            return java.util.Objects.hash(clean(node.getText()),clean(node.getContentDescription()),
                    clean(node.getHintText()),node.getViewIdResourceName(),node.isEditable(),node.isCheckable());
        }
        boolean refresh(Rect bounds) {
            if (!node.refresh() || !node.isEnabled() || !node.isVisibleToUser() || semantics!=signature()) return false;
            Rect actual=new Rect();
            node.getBoundsInScreen(actual);
            return actual.intersect(bounds) && rect.equals(actual);
        }
    }

    private static AccessibilityNodeInfo activeAny(AccessibilityService service) {
        AccessibilityNodeInfo node = service.getRootInActiveWindow();
        if (node == null) return null;
        AccessibilityWindowInfo window = node.getWindow();
        if (window == null || window.getDisplayId() != Display.DEFAULT_DISPLAY
                || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION || !window.isActive()
                || window.isInPictureInPictureMode()) return null;
        return node;
    }

    static boolean allowed(AccessibilityService service,PhoneGrant grant) {
        try {
            AccessibilityNodeInfo active=activeAny(service);
            return active!=null && grant.apps.contains(string(active.getPackageName()));
        } catch (RuntimeException unavailable) { return false; }
    }

    boolean current(AccessibilityService service) {
        try {
            AccessibilityNodeInfo active=activeAny(service);
            return active!=null && id==active.getWindowId() && pkg.equals(string(active.getPackageName()));
        } catch (RuntimeException unavailable) { return false; }
    }

    ScreenWindow(AccessibilityService service, PhoneGrant grant) throws Stop {
        DisplayMetrics dm = service.getResources().getDisplayMetrics();
        display.set(0,0,Math.max(1,dm.widthPixels),Math.max(1,dm.heightPixels));
        bounds.set(display);
        AccessibilityNodeInfo root = activeAny(service);
        if (root==null || root.getWindowId()<0) throw new Stop("无法确认应用窗口。");
        pkg = string(root.getPackageName());
        if (!grant.apps.contains(pkg)) throw new Stop("已离开获准应用。");
        PackageManager pm = service.getPackageManager();
        String title;
        try {
            title = clean(pm.getApplicationLabel(pm.getApplicationInfo(pkg,PackageManager.ApplicationInfoFlags.of(0))));
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) {
            title = pkg;
        }
        appLabel = title;
        id = root.getWindowId();
        AccessibilityWindowInfo window = root.getWindow();
        if (window==null) throw new Stop("窗口已关闭。");
        Rect wb = new Rect();
        window.getBoundsInScreen(wb);
        if (!wb.intersect(display)) throw new Stop("无法确认窗口位置。");
        bounds.set(wb);
        visit(root,0);
        if (!current(service)) throw new Stop("前台窗口已切换。");
    }

    private static String string(CharSequence value) { return value == null ? "" : value.toString(); }

    private static String clean(CharSequence value) {
        if (value == null) return "";
        String s = value.length() > 240 ? value.subSequence(0,240).toString() : value.toString();
        return s.replaceAll("[\\p{Cc}\\p{Cf}\\p{Z}]+"," ").trim();
    }

    private static JSONArray box(Rect r) {
        return new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom);
    }

    JSONObject screen() throws JSONException {
        return new JSONObject().put("width",display.width()).put("height",display.height())
                .put("captureBounds",box(bounds))
                .put("coordinates","屏幕像素，左上角为原点，bounds 为 [左,上,右,下]。tap 用 x,y，"
                        + "优先用 target 指定节点 id，tap 也要落在可识别控件。search 用 text，open_app 用授权包名。");
    }

    JSONArray nodes() throws JSONException {
        JSONArray list = new JSONArray();
        for (Control c : targets) {
            list.put(new JSONObject().put("id",list.length()+1).put("type",c.kind)
                    .put("text",c.label).put("bounds",box(c.rect)));
        }
        return list;
    }

    private void add(AccessibilityNodeInfo node, Rect rect, String kind, String label) {
        if (targets.size() >= MAX_TARGETS) return;
        String safeLabel = label.length() > 64 ? label.substring(0,64) + "…" : label;
        targets.add(new Control(node,rect,safeLabel,kind));
    }

    private String visit(AccessibilityNodeInfo node, int depth) throws Stop {
        if (++visited > MAX_NODES || depth > MAX_DEPTH) throw new Stop("控件过多，无法确认画面安全。");
        boolean visible = node.isVisibleToUser();
        if (visible && node.isPassword()) throw new Stop("已遇到密码输入框，交还手机。");
        if (visible && node.getPackageName()!=null && !pkg.equals(node.getPackageName().toString()))
            throw new Stop("发现来自其他应用的内容，交还手机。");
        String own = clean(node.getText());
        String desc = clean(node.getContentDescription());
        String hint = clean(node.getHintText());
        String viewId = string(node.getViewIdResourceName());
        String tag = viewId.substring(viewId.lastIndexOf('/')+1);
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        String name = !own.isEmpty() ? own : (!desc.isEmpty() ? desc : hint);
        if (visible) {
            if (node.isEditable() && MediaEvidence.sensitive(hint+" "+desc+" "+tag))
                throw new Stop("已遇到敏感输入框，交还手机。");
            media.see(tag,name,node.isClickable(),node.isEditable());
            if (node.isEditable() && MediaEvidence.isSearch(hint,tag)) media.searchField=true;
            if (node.isClickable() || node.isEditable())
                fingerprint=31*fingerprint+java.util.Objects.hash(tag,name,rect,node.isSelected(),node.isChecked());
        }

        StringBuilder children = new StringBuilder();
        boolean nestedAction = false;
        int childCount = node.getChildCount();
        if (childCount>MAX_NODES) throw new Stop("控件过多。");
        for (int i = 0; i < childCount; i++) {
            AccessibilityNodeInfo child;
            child = node.getChild(i);
            if (child == null) continue;
            String text = visit(child,depth+1);
            if (child.isClickable() || child.isEditable()) nestedAction = true;
            if (children.length() <= 80 && !text.isEmpty()) {
                if (children.length() > 0) children.append(' ');
                children.append(text);
            }
        }
        if (!visible) return "";
        String nested = children.toString().trim();
        if (name.isEmpty()) name = nested;
        if (node.isClickable() && !nested.isEmpty()) fingerprint=31*fingerprint+nested.hashCode();
        if (!node.isEnabled() || !rect.intersect(bounds)) return name;

        if (node.isEditable()) {
            add(node,rect,"edit",name.isEmpty() ? (tag.isEmpty() ? "输入框" : tag) : name);
        } else if (node.isScrollable() && (node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
                || node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD))) {
            add(node,rect,"scroll",name.isEmpty() ? "滚动区域" : name);
        } else if (!nestedAction && (node.isClickable() || node.isCheckable())) {
            String label = name.isEmpty() ? (tag.isEmpty() ? "按钮" : tag) : name;
            add(node,rect,"click",label);
        }
        return name;
    }

    boolean different(ScreenWindow old) {
        return old!=null && (id!=old.id || !pkg.equals(old.pkg) || fingerprint!=old.fingerprint);
    }

    void learn(AccessibilityService service,ScreenWindow after,String proof) {
        if (candidate.isEmpty() || !pkg.equals(after.pkg)) return;
        if (("play".equals(candidate) && !media.pause && !proof.isEmpty()) ||
                ("search_box".equals(candidate) && !media.searchField && after.media.searchField))
            PhoneSkills.remember(service,pkg,candidate,candidateTag);
    }

    private Control known(AccessibilityService service,String name) {
        String tag=PhoneSkills.known(service,pkg,name);
        if (tag.isEmpty()) return null;
        Control match=null;
        for (Control item:targets) if ("click".equals(item.kind) && tag.equals(item.tag)
                && name.equals(MediaEvidence.skill(item.label,item.tag))) {
            if (match!=null) return null;
            match=item;
        }
        return match;
    }

    JSONArray skills(AccessibilityService service) {
        JSONArray result=new JSONArray();
        for (String role:new String[]{"play","search_box"}) if (known(service,role)!=null) result.put(role);
        return result;
    }

    private Control choose(AccessibilityService service,ScreenGuard.Action step) throws Stop {
        if ("skill".equals(step.type)) return known(service,step.text);
        if ("tap".equals(step.type)) {
            if (!bounds.contains(step.x,step.y)) throw new Stop("坐标超出应用窗口。");
            Control chosen=null;
            for (Control item:targets) if (!"scroll".equals(item.kind) && item.rect.contains(step.x,step.y)) {
                if (chosen!=null) throw new Stop("坐标对应多个控件。");
                chosen=item;
            }
            return chosen;
        }
        if (step.target>targets.size()) throw new Stop("控件编号超出范围。");
        if (step.target>0) return targets.get(step.target-1);
        for (Control item:targets) if ("edit".equals(item.kind) && item.node.isFocused()) return item;
        return null;
    }

    /** Resolve the same node again after model latency. Never dispatch a coordinate from a stale screenshot. */
    String execute(AccessibilityService service, ScreenWindow fresh, ScreenGuard.Action step,
                   java.util.function.BooleanSupplier valid) throws Stop {
        if (id!=fresh.id || !pkg.equals(fresh.pkg) || !bounds.equals(fresh.bounds) || !valid.getAsBoolean())
            throw new Stop("前台窗口已切换。");
        if ("back".equals(step.type)) {
            if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) throw new Stop("无法返回。");
            return "已请求返回";
        }
        boolean scroll=step.type.startsWith("scroll_");
        Control prior=scroll && step.target==0?null:choose(service,step);
        Control c=scroll && step.target==0?null:fresh.choose(service,step);
        if (prior==null || c==null) {
            if (!scroll || step.target!=0) throw new Stop("没有唯一可用的控件。");
        } else {
            if (!prior.node.equals(c.node) || !prior.kind.equals(c.kind) || !prior.rect.equals(c.rect)
                    || !prior.label.equals(c.label) || !prior.tag.equals(c.tag) || prior.semantics!=c.semantics
                    || !c.refresh(bounds) || c.node.getWindowId()!=id)
                throw new Stop("控件已经改变。");
            if (!scroll && (c.node.isPassword() || MediaEvidence.sensitive(c.label)
                    || MediaEvidence.sensitive(clean(c.node.getContentDescription()))
                    || MediaEvidence.sensitive(clean(c.node.getText()))
                    || MediaEvidence.sensitive(c.tag.replace('_',' '))))
                throw new SecurityException("需要本人处理。");
        }
        if (!valid.getAsBoolean()) throw new Stop("前台窗口已切换。");
        switch (step.type) {
            case "click": case "tap": case "skill":
                if ("scroll".equals(c.kind) || "按钮".equals(c.label) || c.label.isEmpty() || c.label.equals(c.tag)
                        && !MediaEvidence.isSearch("",c.tag) && !c.tag.matches("(?i).*(?:video|play|item|cover|title).*"))
                    throw new Stop("无法识别该按钮的作用。");
                if (!c.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) throw new Stop("点击未被控件接受。");
                candidate=MediaEvidence.skill(c.label,c.tag);
                candidateTag=c.tag;
                break;
            case "input": case "search":
                if (!c.node.isEditable() || !MediaEvidence.isSearch(clean(c.node.getContentDescription())+" "+clean(c.node.getHintText()),c.tag))
                    throw new Stop("只允许在可识别的搜索框中输入。");
                c.node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                if (!valid.getAsBoolean() || !c.node.refresh() || c.node.isPassword() || !c.node.isEditable()
                        || !MediaEvidence.isSearch(clean(c.node.getContentDescription())+" "+clean(c.node.getHintText()),c.tag))
                    throw new Stop("搜索框已改变。");
                Bundle args=new Bundle();
                args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,step.text);
                if (!c.node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args)) throw new Stop("文本输入失败。");
                if ("search".equals(step.type)) {
                    if (!valid.getAsBoolean() || !c.node.refresh() || !c.node.isFocused()
                            || !step.text.equals(string(c.node.getText())) || c.node.isPassword()
                            || !MediaEvidence.isSearch(clean(c.node.getHintText()),c.tag)
                            || !c.node.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER)
                            || !c.node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()))
                        return "已填写，尚未提交，请检查并点击搜索按钮。";
                }
                break;
            case "scroll_forward": case "scroll_backward":
                boolean forward="scroll_forward".equals(step.type);
                if (c!=null && !"scroll".equals(c.kind)) throw new Stop("目标不是滚动区域。");
                if (c==null || !c.node.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                    if (!valid.getAsBoolean()) throw new Stop("前台窗口已切换。");
                    swipeGesture(service,c==null?bounds:c.rect,forward);
                }
                break;
            default: throw new Stop("不支持的操作。");
        }
        return step.type+" 已请求，待核对下个画面";
    }

    private static void swipeGesture(AccessibilityService service, Rect area, boolean forward) throws Stop {
        float x = area.exactCenterX();
        float startY = area.top + area.height() * (forward ? 0.72f : 0.28f);
        float endY = area.top + area.height() * (forward ? 0.28f : 0.72f);
        Path path = new Path();
        path.moveTo(x,startY);
        path.lineTo(x,endY);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path,0,320))
                .build();
        if (!service.dispatchGesture(gesture,null,null)) throw new Stop("系统未接受手势。");
    }

    static String jpeg(AccessibilityService.ScreenshotResult result) throws Stop {
        try (HardwareBuffer buffer = result.getHardwareBuffer()) {
            Bitmap hardware = Bitmap.wrapHardwareBuffer(buffer,result.getColorSpace());
            if (hardware == null) throw new Stop("无法读取画面。");
            Bitmap pixels = null, image = null;
            try {
                if ((long)hardware.getWidth()*hardware.getHeight() > 24_000_000L) throw new Stop("画面尺寸过大。");
                pixels = hardware.copy(Bitmap.Config.ARGB_8888,false);
                if (pixels == null) throw new Stop("无法读取画面。");
                float scale = Math.min(1f,1080f/Math.max(pixels.getWidth(),pixels.getHeight()));
                image = Bitmap.createScaledBitmap(pixels,Math.max(1,Math.round(pixels.getWidth()*scale)),
                        Math.max(1,Math.round(pixels.getHeight()*scale)),true);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                if (!image.compress(Bitmap.CompressFormat.JPEG,70,bytes) || bytes.size()>1_800_000)
                    throw new Stop("画面压缩失败或尺寸过大。");
                return Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP);
            } finally {
                if (image != null && image != pixels) image.recycle();
                if (pixels != null) pixels.recycle();
                hardware.recycle();
            }
        }
    }
}
