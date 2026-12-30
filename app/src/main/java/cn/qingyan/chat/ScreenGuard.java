package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One device turn per cloud decision. A prompt suspends capture until answered. */
final class ScreenGuard {
    static final int MAX_ROUNDS = 30;
    static final long DURATION_MS = 480_000L;
    private enum Phase { READY, WAITING, ASK, CONFIRM, DONE }

    final String sessionId;
    private final long start;
    private Phase phase = Phase.READY;
    private int rounds;
    private String kind = "", userReply = "";
    private Boolean confirmed;

    ScreenGuard(String sessionId, long start) {
        this.sessionId = sessionId;
        this.start = start;
    }

    boolean expired(long now) { return now < start || now - start >= DURATION_MS; }
    int round() { return rounds; }

    boolean beginRound(long now) {
        if (phase != Phase.READY || expired(now) || rounds >= MAX_ROUNDS) return false;
        phase = Phase.WAITING;
        rounds++;
        return true;
    }

    JSONObject step(String jpeg, String pkg, String appLabel, JSONArray nodes,
                    JSONObject screen, String lastResult) throws JSONException {
        if (phase != Phase.WAITING) throw new IllegalStateException();
        JSONObject body = new JSONObject().put("op","screen_step").put("sessionId",sessionId)
                .put("image",new JSONObject().put("mime","image/jpeg").put("data",jpeg))
                .put("pkg",pkg).put("appLabel",appLabel).put("nodes",nodes).put("screen",screen)
                .put("lastActionResult",lastResult);
        if (!userReply.isEmpty()) body.put("userReply",userReply);
        if (confirmed != null) body.put("confirmed",confirmed);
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
        if (!"running".equals(screen.optString("status")) || rounds >= MAX_ROUNDS
                || rounds != screen.optInt("round")) return false;
        switch (decision) {
            case "act":
                if (response.optJSONObject("action") == null || (!nextKind.isEmpty()
                        && !(Boolean.TRUE.equals(confirmed) && kind.equals(nextKind)))) return false;
                phase = Phase.READY;
                break;
            case "ask":
            case "confirm":
                if (response.optString("caption").trim().isEmpty()) return false;
                if ("confirm".equals(decision)) {
                    if (!"send_message".equals(nextKind) && !"payment".equals(nextKind)) return false;
                    phase = Phase.CONFIRM;
                } else phase = Phase.ASK;
                break;
            default: return false;
        }
        kind = nextKind;
        userReply = "";
        confirmed = null;
        return true;
    }

    boolean answer(String text, Boolean choice) {
        if (phase != (choice == null ? Phase.ASK : Phase.CONFIRM)) return false;
        userReply = text.trim();
        // The server requires a non-empty reply for an ask, including the continue button.
        if (choice == null && userReply.isEmpty()) userReply = "继续";
        confirmed = choice;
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
                case "click": case "input": case "scroll_forward": case "scroll_backward":
                    for (String key : new String[]{"target","id","nodeId","node","index"}) {
                        if (!action.isNull(key)) { id = number(action,key); break; }
                    }
                    if ("click".equals(type) && id == 0) throw new IllegalArgumentException();
                    if ("input".equals(type)) {
                        value = string(action,"text");
                        if (value.isEmpty()) throw new IllegalArgumentException();
                    }
                    break;
                case "tap": case "back": case "home": case "wait": break;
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
