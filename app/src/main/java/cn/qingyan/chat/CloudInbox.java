package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;

/** The notification cursor is a device-view timestamp, independent of the SSE sequence. */
final class CloudInbox {
    final long newest, pending;
    final boolean quiet;

    CloudInbox(JSONObject response, long now) {
        quiet = response.optBoolean("quiet");
        long latest = 0;
        JSONArray requests = response.optJSONArray("requests");
        for (int i = 0; requests != null && i < requests.length(); i++) {
            JSONObject row = requests.optJSONObject(i);
            if (row != null && "pending".equals(row.optString("status")) && row.optLong("expires") > now)
                latest = Math.max(latest,row.optLong("at"));
        }
        pending = latest;
        JSONArray messages = response.optJSONArray("messages");
        for (int i = 0; messages != null && i < messages.length(); i++) {
            JSONObject row = messages.optJSONObject(i);
            if (row != null && "assistant".equals(row.optString("role")))
                latest = Math.max(latest,row.optLong("at"));
        }
        newest = latest;
    }

    boolean shouldNotify(long seen) { return !quiet && newest > seen; }
}
