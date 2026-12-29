package cn.qingyan.chat;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;

/** One encrypted device credential and notification cursor, separate from local providers. */
final class CloudProfile {
    private static final String SLOT = "cloud_device_v2";
    final String origin, token;
    final boolean enabled;
    final long seen;

    CloudProfile(String origin, String token, boolean enabled, long seen) {
        this.origin = origin;
        this.token = token;
        this.enabled = enabled;
        this.seen = seen;
    }

    static synchronized CloudProfile load(Context context) throws Exception {
        String stored = new Vault(context).read(SLOT);
        if (stored.isEmpty()) return null;
        JSONObject json = new JSONObject(stored);
        return new CloudProfile(StudyRemote.normalize(json.getString("origin")), json.getString("token"),
                json.optBoolean("enabled"), json.optLong("seen"));
    }

    boolean matches(CloudProfile other) {
        return other != null && origin.equals(other.origin) && token.equals(other.token);
    }

    static synchronized void save(Context context, CloudProfile value) throws Exception {
        Vault vault = new Vault(context);
        if (value == null) { vault.remove(SLOT); return; }
        vault.write(SLOT, new JSONObject().put("origin",value.origin).put("token",value.token)
                .put("enabled",value.enabled).put("seen",value.seen).toString());
    }

    static long newest(JSONObject response) {
        JSONArray messages = response.optJSONArray("messages");
        long latest = 0;
        for (int i=0; messages != null && i<messages.length(); i++) {
            JSONObject row = messages.optJSONObject(i);
            if (row != null && row.optBoolean("proactive") && "assistant".equals(row.optString("role")))
                latest = Math.max(latest,row.optLong("at"));
        }
        JSONArray requests = response.optJSONArray("requests");
        for (int i=0; requests != null && i<requests.length(); i++) {
            JSONObject row = requests.optJSONObject(i);
            if (row != null && "pending".equals(row.optString("status"))
                    && row.optLong("expires") > System.currentTimeMillis())
                latest = Math.max(latest,row.optLong("at"));
        }
        return latest;
    }

    static synchronized void markSeen(Context ctx, CloudProfile expected, JSONObject response) throws Exception {
        long latest = newest(response);
        if (latest <= expected.seen) return;
        CloudProfile current = load(ctx);
        if (expected.matches(current) && current.seen < latest)
            save(ctx, new CloudProfile(current.origin,current.token,current.enabled,latest));
    }
}
