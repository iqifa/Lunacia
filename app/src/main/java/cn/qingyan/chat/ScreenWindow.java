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

/** Resilient snapshot of the current foreground window with gesture fallback. */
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

    private static final class Control {
        final AccessibilityNodeInfo node;
        final Rect rect;
        final String label;
        final String kind; // "click", "edit", "scroll"
        Control(AccessibilityNodeInfo node, Rect rect, String label, String kind) {
            this.node = node;
            this.rect = rect;
            this.label = label;
            this.kind = kind;
        }
    }

    private static AccessibilityNodeInfo activeAny(AccessibilityService service) {
        AccessibilityNodeInfo node = service.getRootInActiveWindow();
        if (node == null) return null;
        AccessibilityWindowInfo window = node.getWindow();
        if (window != null && (window.getDisplayId() != Display.DEFAULT_DISPLAY
                || window.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)) return null;
        return node;
    }

    static ScreenWindow inspect(AccessibilityService service) {
        return new ScreenWindow(service);
    }

    private ScreenWindow(AccessibilityService service) {
        DisplayMetrics dm = service.getResources().getDisplayMetrics();
        display.set(0,0,Math.max(1,dm.widthPixels),Math.max(1,dm.heightPixels));
        bounds.set(display);
        AccessibilityNodeInfo root = activeAny(service);
        if (root == null) {
            pkg = appLabel = "";
            id = -1;
            return;
        }
        pkg = string(root.getPackageName());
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
        if (window != null) {
            Rect wb = new Rect();
            window.getBoundsInScreen(wb);
            if (wb.intersect(display)) bounds.set(wb);
        }
        try {
            visit(root,0);
        } catch (RuntimeException ignored) {
            // Keep any controls already gathered instead of aborting the run.
        }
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

    JSONObject screen(boolean fullDisplay) throws JSONException {
        return new JSONObject().put("width",display.width()).put("height",display.height())
                .put("captureBounds",box(fullDisplay ? display : bounds))
                .put("coordinates","屏幕像素，左上角为原点，bounds 为 [左,上,右,下]。tap 用 x,y，"
                        + "控件用 target 指定节点 id，input 用 text，open_app 用 target 指定应用名或包名。");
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

    private String visit(AccessibilityNodeInfo node, int depth) {
        if (++visited > MAX_NODES || depth > MAX_DEPTH || targets.size() >= MAX_TARGETS) return "";
        boolean visible = node.isVisibleToUser();
        String own = clean(node.getText());
        String desc = clean(node.getContentDescription());
        String hint = clean(node.getHintText());
        String viewId = string(node.getViewIdResourceName());
        String tag = viewId.substring(viewId.lastIndexOf('/')+1);
        Rect rect = new Rect();
        node.getBoundsInScreen(rect);
        String name = !own.isEmpty() ? own : (!desc.isEmpty() ? desc : hint);

        StringBuilder children = new StringBuilder();
        boolean nestedAction = false;
        int childCount = Math.min(node.getChildCount(),200);
        for (int i = 0; i < childCount && visited < MAX_NODES && targets.size() < MAX_TARGETS; i++) {
            AccessibilityNodeInfo child;
            try { child = node.getChild(i); } catch (RuntimeException e) { continue; }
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

    /** An inference can take many seconds. Never reuse stale nodes or coordinates on a new window. */
    String execute(AccessibilityService service, ScreenGuard.Action step) throws Stop {
        AccessibilityNodeInfo root = activeAny(service);
        DisplayMetrics dm = service.getResources().getDisplayMetrics();
        if ((root == null ? -1 : root.getWindowId()) != id || display.width() != dm.widthPixels
                || display.height() != dm.heightPixels || (root != null && !pkg.equals(string(root.getPackageName()))))
            throw new Stop("前台窗口已切换。");
        if ("back".equals(step.type)) {
            if (!service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) throw new Stop("无法返回。");
        } else if ("tap".equals(step.type)) {
            if (!display.contains(step.x,step.y)) throw new Stop("坐标超出屏幕。");
            tapGesture(service,step.x,step.y);
        } else {
            if (step.target > targets.size()) throw new Stop("控件编号超出范围。");
            Control c = step.target == 0 ? null : targets.get(step.target-1);
            if (c != null) {
                Rect rect = new Rect();
                if (!c.node.refresh() || !c.node.isVisibleToUser() || !c.node.isEnabled())
                    throw new Stop("控件已不可用。");
                c.node.getBoundsInScreen(rect);
                if (!rect.intersect(bounds) || !rect.equals(c.rect)) throw new Stop("控件位置已改变。");
            }
            switch (step.type) {
                case "click":
                    if (c == null) throw new Stop("请指定可点击控件。");
                    if (!c.node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                        tapGesture(service,c.rect.exactCenterX(),c.rect.exactCenterY());
                    break;
                case "input":
                    AccessibilityNodeInfo node = c != null ? c.node :
                            (root == null ? null : root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT));
                    if (node == null || !node.isEditable()) throw new Stop("未找到可输入的文本框。");
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,step.text);
                    if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args)) throw new Stop("文本输入失败。");
                    break;
                case "scroll_forward": case "scroll_backward":
                    boolean forward = "scroll_forward".equals(step.type);
                    if (c == null || !c.node.performAction(forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD))
                        swipeGesture(service,c == null ? bounds : c.rect,forward);
                    break;
                default: throw new Stop("不支持的操作。");
            }
        }
        return step.type + " 已执行";
    }

    private static void tapGesture(AccessibilityService service, float x, float y) throws Stop {
        Path path = new Path();
        path.moveTo(x,y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path,0,60))
                .build();
        if (!service.dispatchGesture(gesture,null,null)) throw new Stop("系统未接受手势。");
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
