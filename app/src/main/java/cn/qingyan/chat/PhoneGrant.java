package cn.qingyan.chat;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A snapshot of the owner’s choices in the native dialog. Never populated from a model response. */
final class PhoneGrant {
    final String mode;
    final List<String> apps;
    final int minutes;
    final boolean audio;
    final boolean dedicatedModel;

    static boolean allowedPackage(String pkg) {
        return pkg != null && pkg.length() <= 180 &&
                pkg.matches("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+") &&
                !Arrays.asList("com.android.settings","com.android.systemui","com.android.permissioncontroller",
                        "com.google.android.permissioncontroller","com.android.packageinstaller",
                        "com.google.android.packageinstaller","cn.qingyan.chat","cn.qingyan.chat.preview").contains(pkg);
    }

    PhoneGrant(String mode, List<String> apps, int minutes, boolean audio, boolean dedicatedModel) {
        if (!"task".equals(mode) && !"explore".equals(mode) || minutes < 1 || minutes > 15 ||
                apps == null || apps.isEmpty() || apps.size() > 3 || (audio && (!dedicatedModel || apps.size()!=1)))
            throw new IllegalArgumentException("授权范围不正确。");
        ArrayList<String> copy = new ArrayList<>();
        for (String name : apps) {
            if (!allowedPackage(name) || copy.contains(name)) throw new IllegalArgumentException("应用范围无效。");
            copy.add(name);
        }
        this.mode = mode;
        this.apps = Collections.unmodifiableList(copy);
        this.minutes = minutes;
        this.audio = audio;
        this.dedicatedModel = dedicatedModel;
    }

    String label() { return "task".equals(mode) ? "指定任务" : "自由探索"; }
    int rounds() { return "task".equals(mode) ? 30 : 60; }
    long duration() { return minutes * 60000L; }

    JSONObject json() throws JSONException {
        return new JSONObject().put("mode",mode).put("minutes",minutes).put("apps",new JSONArray(apps))
                .put("audio",audio).put("dedicatedModel",dedicatedModel);
    }

    boolean matches(JSONObject screen) {
        if (screen == null || screen.optInt("maxRounds")!=rounds() ||
                screen.optLong("maxDurationMs") <= 0 || screen.optLong("maxDurationMs") > duration()) return false;
        JSONObject scope = screen.optJSONObject("scope");
        if (scope == null || !mode.equals(scope.opt("mode")) || !Boolean.valueOf(audio).equals(scope.opt("audio"))
                || !Boolean.valueOf(dedicatedModel).equals(scope.opt("dedicatedModel"))
                || scope.optInt("minutes") != minutes) return false;
        JSONArray list = scope.optJSONArray("apps");
        if (list == null || list.length()!=apps.size()) return false;
        for (int i=0; i<list.length(); i++) if (!apps.get(i).equals(list.opt(i))) return false;
        return true;
    }
}
