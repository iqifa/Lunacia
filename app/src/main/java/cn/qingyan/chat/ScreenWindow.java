package cn.qingyan.chat;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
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

/** Resilient snapshot of the current foreground window with gesture fallback. */
final class ScreenWindow {
    static final class Stop extends Exception {
        Stop(String reason) { super(reason); }
    }

    private static final int MAX_NODES = 1500;
    private static final int MAX_DEPTH = 48;
    private static final int MAX_TARGETS = 80;

    final ArrayList<Control> targets = new ArrayList<>();
    private final StringBuilder controls = new StringBuilder();
    private final StringBuilder summary = new StringBuilder();
    final Rect bounds = new Rect();
    final String pkg;
    final int id;
    private int visited;

    static final class Control {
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

    static AccessibilityNodeInfo activeAny(AccessibilityService service) {
        AccessibilityNodeInfo node = service.getRootInActiveWindow();
        if (node == null) return null;
        AccessibilityWindowInfo window = node.getWindow();
        if (window != null && window.getDisplayId() != Display.DEFAULT_DISPLAY) return null;
        return node;
    }

    static String activePackage(AccessibilityService service) {
        AccessibilityNodeInfo node = activeAny(service);
        return node == null ? "" : string(node.getPackageName());
    }

    ScreenWindow(AccessibilityService service) {
        DisplayMetrics dm = service.getResources().getDisplayMetrics();
        bounds.set(0,0,Math.max(1,dm.widthPixels),Math.max(1,dm.heightPixels));
        AccessibilityNodeInfo root = activeAny(service);
        if (root == null) {
            pkg = "";
            id = -1;
            return;
        }
        pkg = string(root.getPackageName());
        id = root.getWindowId();
        AccessibilityWindowInfo window = root.getWindow();
        if (window != null) {
            Rect wb = new Rect();
            window.getBoundsInScreen(wb);
            if (!wb.isEmpty()) bounds.set(wb);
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

    private static int unit(int value, int size) {
        if (size <= 0) return 0;
        return Math.max(0,Math.min(999,Math.round(999f * value / size)));
    }

    private String box(Rect r) {
        return "[" + unit(r.left-bounds.left,bounds.width()) + "," + unit(r.top-bounds.top,bounds.height())
                + "," + unit(r.right-bounds.left,bounds.width()) + "," + unit(r.bottom-bounds.top,bounds.height()) + "]";
    }

    private void add(AccessibilityNodeInfo node, Rect rect, String kind, String label) {
        if (targets.size() >= MAX_TARGETS) return;
        String safeLabel = label.length() > 64 ? label.substring(0,64) + "…" : label;
        targets.add(new Control(node,new Rect(rect),safeLabel,kind));
        controls.append(targets.size()).append(' ').append(kind).append(' ')
                .append(box(rect)).append(' ').append(safeLabel).append('\n');
    }

    private String visit(AccessibilityNodeInfo node, int depth) {
        if (++visited > MAX_NODES || depth > MAX_DEPTH) return "";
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
        for (int i = 0; i < childCount && visited <= MAX_NODES; i++) {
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
        if (summary.length() < 4096 && !own.isEmpty()) summary.append(own).append('|');
        if (!node.isEnabled() || rect.isEmpty() || !Rect.intersects(rect,bounds)) return name;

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

    String choices() { return controls.toString(); }

    String attemptKey(ScreenPlanner.Step step) {
        int sig = (pkg + ":" + controls.toString() + ":" + summary.toString()).hashCode();
        if ("tap".equals(step.action)) return sig + ":" + step.x + "," + step.y;
        if ("input".equals(step.action)) return sig + ":" + step.target + ":" + step.text;
        return sig + ":" + step.target;
    }

    String execute(AccessibilityService service, ScreenPlanner.Step step) throws Stop {
        if ("back".equals(step.action)) {
            service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
            return "back";
        }
        if ("tap".equals(step.action)) {
            float px = bounds.left + bounds.width() * (step.x / 999f);
            float py = bounds.top + bounds.height() * (step.y / 999f);
            tapGesture(service,px,py);
            return "tap [" + step.x + "," + step.y + "]";
        }
        if ("scroll_forward".equals(step.action) || "scroll_backward".equals(step.action)) {
            boolean forward = "scroll_forward".equals(step.action);
            if (step.target >= 1 && step.target <= targets.size()) {
                Control c = targets.get(step.target - 1);
                try {
                    if (c.node.refresh() && c.node.performAction(forward
                            ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                            : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                        return step.action + " " + c.label;
                    }
                } catch (RuntimeException ignored) { }
            }
            swipeGesture(service,bounds,forward);
            return step.action + " (gesture)";
        }
        if ("input".equals(step.action)) {
            AccessibilityNodeInfo node = null;
            Rect rect = null;
            String label = "输入框";
            if (step.target >= 1 && step.target <= targets.size()) {
                Control c = targets.get(step.target - 1);
                node = c.node;
                rect = c.rect;
                label = c.label;
            } else {
                node = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            }
            if (node != null) {
                try {
                    node.refresh();
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
                    node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                    Bundle args = new Bundle();
                    args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,step.text);
                    if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,args)) {
                        return "input " + label + " = " + step.text;
                    }
                } catch (RuntimeException ignored) { }
            }
            if (rect != null) {
                tapGesture(service,rect.exactCenterX(),rect.exactCenterY());
                return "tap-input " + label;
            }
            throw new Stop("未找到可输入的文本框。");
        }
        if ("click".equals(step.action)) {
            if (step.target < 1 || step.target > targets.size()) throw new Stop("控件编号超出范围。");
            Control c = targets.get(step.target - 1);
            try {
                if (c.node.refresh() && c.node.isVisibleToUser()
                        && c.node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                    return "click " + c.label;
                }
            } catch (RuntimeException ignored) { }
            tapGesture(service,c.rect.exactCenterX(),c.rect.exactCenterY());
            return "click(gesture) " + c.label;
        }
        throw new Stop("不支持的操作：" + step.action);
    }

    private static void tapGesture(AccessibilityService service, float x, float y) {
        Path path = new Path();
        path.moveTo(x,y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path,0,60))
                .build();
        service.dispatchGesture(gesture,null,null);
    }

    private static void swipeGesture(AccessibilityService service, Rect area, boolean forward) {
        float x = area.exactCenterX();
        float startY = area.top + area.height() * (forward ? 0.72f : 0.28f);
        float endY = area.top + area.height() * (forward ? 0.28f : 0.72f);
        Path path = new Path();
        path.moveTo(x,startY);
        path.lineTo(x,endY);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path,0,320))
                .build();
        service.dispatchGesture(gesture,null,null);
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
                if (!image.compress(Bitmap.CompressFormat.JPEG,78,bytes) || bytes.size()>1_800_000)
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
