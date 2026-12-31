package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;

/** Bind each one-tap approval to the request shown in the last device view. */
final class PhoneAction {
    final String id, kind, target, reason, mode;
    final boolean nativeTool;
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
        kind = item.optString("kind");
        mode = item.optString("mode","task");
        if (!"task".equals(mode) && !("explore".equals(mode) && "screen_task".equals(kind))) throw invalid();
        issued = item.optLong("at",-1);
        expires = item.getLong("expires");
        target = item.optString("target","");
        reason = item.optString("reason",item.optString("text",""));
        nativeTool=Boolean.TRUE.equals(item.opt("native"));
        if (issued < 0 || target.length() > 200 || reason.length() > 1000 || unsafe(target) || unsafe(reason))
            throw invalid();
        if (nativeTool) {
            if (!"task".equals(mode) || reason.trim().isEmpty() || !allowed(kind,target)) throw invalid();
            return;
        }
        switch (kind) {
            case "web_search":
                if (!target.matches("[\\p{L}\\p{N}_ ·-]{2,80}") || target.trim().isEmpty())
                    throw invalid();
                break;
            case "alarms":
                if (!target.isEmpty() && !"clock".equals(target)) throw invalid();
                break;
            case "screen_task":
                if (reason.trim().isEmpty()) throw invalid();
                break;
            case "open_app":
                switch (target) {
                    case "wechat": case "bilibili": case "maps": case "browser": case "clock": break;
                    default: throw invalid();
                }
                break;
            default: throw invalid();
        }
    }

    private static boolean allowed(String kind,String target) {
        switch (kind) {
            case "flashlight": return "on".equals(target) || "off".equals(target);
            case "volume": return "up".equals(target) || "down".equals(target);
            case "battery": return "status".equals(target);
            case "camera": return "open".equals(target) || "photo".equals(target) || "look".equals(target);
            case "voice": return "listen".equals(target);
            case "location": return "approximate".equals(target);
            case "notifications": return "summary".equals(target);
            case "media": return target.matches("play|pause|next|previous|status");
            default: return false;
        }
    }

    private static boolean unsafe(String s) {
        return s.matches("(?s).*[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069].*");
    }

    static StudyRemote.Problem invalid() {
        return new StudyRemote.Problem("操作申请已失效、被更改或超出允许范围，请刷新查看。");
    }

    static JSONObject decision(String id, String decision) throws Exception {
        return new JSONObject().put("op","decision").put("id",id).put("decision",decision);
    }

    JSONObject approve() throws Exception {
        if ("screen_task".equals(kind))
            return new JSONObject().put("op","screen_start").put("requestId",id).put("approve",true);
        JSONObject cmd=decision(id,"approve");
        if (nativeTool) cmd.put("kind",kind).put("target",target);
        return cmd;
    }

    JSONObject verifyScreen(JSONObject data, long approvedAt, long now) throws Exception {
        return verifyScreen(data,approvedAt,now,null);
    }

    JSONObject verifyScreen(JSONObject data, long approvedAt, long now, PhoneGrant grant) throws Exception {
        PhoneAction approved = read(data,id,"approved",now);
        verify(approved,approvedAt,grant == null ? ScreenGuard.DURATION_MS : grant.duration());
        JSONObject screen = data.optJSONObject("screen");
        if (grant != null && (!grant.mode.equals(mode) || !grant.matches(screen)
                || screen.optLong("startedAt")+screen.optLong("maxDurationMs") != approved.expires)) throw invalid();
        String sessionId = data.optString("sessionId");
        if (!"screen_task".equals(kind) || screen == null || !sessionId.matches("[a-f0-9]{32}")
                || !sessionId.equals(screen.optString("sessionId")) || !id.equals(screen.optString("requestId"))
                || !"running".equals(screen.optString("status")) || screen.optInt("round",-1) != 0
                || !reason.equals(screen.optString("goal")) || !target.equals(screen.optString("target")))
            throw invalid();
        return screen;
    }

    void verify(PhoneAction approved, long approvedAt) throws Exception {
        // The server sets the grant duration. Allow a small amount of clock skew.
        long duration = "screen_task".equals(kind) ? ScreenGuard.DURATION_MS : 300_000L;
        verify(approved,approvedAt,duration);
    }

    private void verify(PhoneAction approved, long approvedAt, long duration) throws Exception {
        if (!id.equals(approved.id) || !kind.equals(approved.kind) || nativeTool!=approved.nativeTool
                || !mode.equals(approved.mode)
                || !target.equals(approved.target) || !reason.equals(approved.reason)
                || issued != approved.issued || approved.expires > approvedAt + duration + 30_000L)
            throw invalid();
    }
}
