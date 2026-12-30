package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One device turn per cloud decision. A prompt suspends capture until answered. */
final class ScreenGuard {
    static final int MAX_ROUNDS = 30;
    static final long DURATION_MS = 480_000L;
    private enum Phase { READY, WAITING, ASK, DONE }

    final String sessionId;
    private final long start;
    final PhoneGrant grant;
    final long duration;
    final int limit;
    private Phase phase = Phase.READY;
    private int rounds;
    private String userReply = "";

    ScreenGuard(String sessionId, long start) {
        this(sessionId,start,null,DURATION_MS);
    }

    ScreenGuard(String sessionId, long start, PhoneGrant grant, long duration) {
        this.sessionId = sessionId;
        this.start = start;
        this.grant = grant;
        this.limit = grant == null ? MAX_ROUNDS : grant.rounds();
        this.duration = grant == null ? DURATION_MS : Math.min(grant.duration(),duration);
    }

    long remaining(long now) { return now < start ? 0 : Math.max(0,duration-(now-start)); }
    boolean expired(long now) { return remaining(now)==0; }
    int round() { return rounds; }

    boolean beginRound(long now) {
        if (phase != Phase.READY || expired(now) || rounds >= limit) return false;
        phase = Phase.WAITING;
        rounds++;
        return true;
    }

    JSONObject step(String jpeg, String pkg, String appLabel, JSONArray nodes,
                    JSONObject screen, String lastResult) throws JSONException {
        if (phase != Phase.WAITING || (grant != null && !grant.apps.contains(pkg))) throw new IllegalStateException();
        JSONObject body = new JSONObject().put("op","screen_step").put("sessionId",sessionId).put("round",rounds)
                .put("image",new JSONObject().put("mime","image/jpeg").put("data",jpeg))
                .put("pkg",pkg).put("appLabel",appLabel).put("nodes",nodes).put("screen",screen)
                .put("lastActionResult",lastResult);
        if (!userReply.isEmpty()) body.put("userReply",userReply);
        return body;
    }

    boolean accept(JSONObject response, long now) {
        JSONObject screen = response.optJSONObject("screen");
        if (phase != Phase.WAITING || expired(now) || screen == null
                || !sessionId.equals(response.optString("sessionId"))
                || !sessionId.equals(screen.optString("sessionId"))) return false;
        String decision = response.optString("decision");
        String nextKind = response.optString("confirm_kind");
        phase = Phase.DONE;
        // Expiry and an external stop can finish without incrementing the cloud round.
        if ("done".equals(decision)) return "done".equals(screen.optString("status"));
        if (!nextKind.isEmpty() || grant != null && !grant.matches(screen)) return false;
        if (!"running".equals(screen.optString("status")) || rounds >= limit
                || rounds != screen.optInt("round")) return false;
        switch (decision) {
            case "act":
                if (response.optJSONObject("action")==null) return false;
                phase = Phase.READY;
                break;
            case "ask":
                if (response.optString("caption").trim().isEmpty()) return false;
                phase = Phase.ASK;
                break;
            default: return false;
        }
        userReply = "";
        return true;
    }

    boolean answer(String text, Boolean choice) {
        if (choice!=null || phase!=Phase.ASK) return false;
        userReply = text.trim();
        // The server requires a non-empty reply for an ask, including the continue button.
        if (userReply.isEmpty()) userReply = "继续";
        phase = Phase.READY;
        return true;
    }

    /** The cloud supplies the action type. A missing or invalid target must never become a tap at (0,0). */
    static final class Action {
        final String type, text;
        final int target, x, y;

        Action(JSONObject action) {
            type = action.optString("type");
            x = "tap".equals(type) ? number(action,"x") : -1;
            y = "tap".equals(type) ? number(action,"y") : -1;
            int id = 0;
            String value = "";
            switch (type) {
                case "open_app":
                    value = string(action,"target","app","appLabel","packageName","pkg").trim();
                    if (value.isEmpty()) throw new IllegalArgumentException();
                    break;
                case "click": case "input": case "search": case "scroll_forward": case "scroll_backward":
                    for (String key : new String[]{"target","id","nodeId","node","index"}) {
                        if (!action.isNull(key)) { id = number(action,key); break; }
                    }
                    if ("click".equals(type) && id == 0) throw new IllegalArgumentException();
                    if ("input".equals(type) || "search".equals(type)) {
                        value = string(action,"text");
                        if (value.trim().isEmpty() || value.length()>300 || value.matches("(?s).*[\\p{Cc}\\p{Cf}].*"))
                            throw new IllegalArgumentException();
                    }
                    break;
                case "skill":
                    value = string(action,"name");
                    if (!"play".equals(value) && !"search_box".equals(value)) throw new IllegalArgumentException();
                    break;
                case "tap": case "back": case "wait": case "observe": break;
                default: throw new IllegalArgumentException();
            }
            target = id;
            text = value;
        }

        private static String string(JSONObject obj, String... keys) {
            for (String key : keys) if (obj.opt(key) instanceof String) return obj.optString(key);
            return "";
        }

        private static int number(JSONObject obj, String key) {
            int value = Integer.parseInt(obj.optString(key));
            if (value < 0) throw new IllegalArgumentException();
            return value;
        }
    }
}
