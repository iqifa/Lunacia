package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;

/** Immutable details checked against both sync and approval responses. */
final class PhoneAction {
    final String id, kind, target, reason, description;
    final long issued, expires;

    static PhoneAction read(JSONObject data, String id, String status, long now) throws Exception {
        JSONArray list = data.optJSONArray("requests");
        JSONObject item = null;
        for (int i=0; list != null && i<list.length(); i++) {
            JSONObject row = list.optJSONObject(i);
            if (row != null && id.equals(row.optString("id"))) {
                if (item != null) throw invalid();
                item = row;
            }
        }
        if (item == null || !status.equals(item.optString("status")) ||
                item.optLong("expires") <= now) throw invalid();
        return new PhoneAction(item);
    }

    private PhoneAction(JSONObject item) throws Exception {
        id = item.getString("id");
        kind = item.getString("kind");
        issued = item.getLong("at");
        expires = item.getLong("expires");
        target = item.optString("target","");
        reason = item.optString("reason","");
        if (target.length() > 200 || reason.length() > 1000 || unsafe(target) || unsafe(reason))
            throw invalid();
        switch (kind) {
            case "web_search":
                if (!target.matches("[\\p{L}\\p{N}_ ·-]{2,80}") || target.trim().isEmpty())
                    throw invalid();
                description = "将以下关键词交给手机搜索应用\n「" + target + "」";
                break;
            case "alarms":
                if (!target.isEmpty() && !"clock".equals(target)) throw invalid();
                description = "打开闹钟编辑器，时间和保存由你决定";
                break;
            case "screen_task":
                if (reason.trim().isEmpty()) throw invalid();
                description = "自主操控手机：" + (target.isEmpty() ? "自动识别应用" : "打开「" + target + "」");
                break;
            case "open_app":
                switch (target) {
                    case "wechat": description = "打开微信"; break;
                    case "bilibili": description = "打开哔哩哔哩"; break;
                    case "maps": description = "打开已安装的地图应用"; break;
                    case "browser": description = "打开浏览器"; break;
                    case "clock": description = "打开手机闹钟列表"; break;
                    default: throw invalid();
                }
                break;
            default: throw invalid();
        }
    }

    private static boolean unsafe(String s) {
        return s.matches("(?s).*[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069].*");
    }

    static StudyRemote.Problem invalid() {
        return new StudyRemote.Problem("操作申请已失效、被更改或超出允许范围，请刷新查看。");
    }

    void verify(PhoneAction approved, long approvedAt, int minutes) throws Exception {
        if (minutes < 1 || minutes > 10 || !id.equals(approved.id) || !kind.equals(approved.kind)
                || !target.equals(approved.target) || !reason.equals(approved.reason)
                || issued != approved.issued || approved.expires > approvedAt + minutes * 60_000L + 30_000L)
            throw invalid();
    }
}
