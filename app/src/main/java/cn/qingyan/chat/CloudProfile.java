package cn.qingyan.chat;

import android.content.Context;
import org.json.JSONObject;

/** Keep the existing encrypted credential and notification cursor across upgrades. */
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
        return new CloudInbox(response,System.currentTimeMillis()).newest;
    }

    static synchronized CloudProfile markSeen(Context ctx, CloudProfile expected, JSONObject response) throws Exception {
        long latest = newest(response);
        if (latest <= expected.seen) return expected;
        CloudProfile current = load(ctx);
        if (!expected.matches(current)) return expected;
        if (current.seen >= latest) return current;
        CloudProfile updated = new CloudProfile(current.origin,current.token,current.enabled,latest);
        save(ctx,updated);
        return updated;
    }
}
