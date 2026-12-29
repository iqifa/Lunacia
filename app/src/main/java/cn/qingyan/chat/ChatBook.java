package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;

/** All access is serialized on the state thread. The UI never receives a stored API key. */
final class ChatBook {
    private final Map<String,JSONObject> catalog = new LinkedHashMap<>();
    private final Map<String,JSONObject> accounts = new LinkedHashMap<>();
    private final HashSet<String> unavailable = new HashSet<>();
    private final Vault vault;
    private String active;
    private static final int KEEP_TURNS = 30;
    private static final int SEND_TURNS = 12;

    static final class InputError extends Exception {
        InputError(String msg) { super(msg); }
    }

    ChatBook(Vault vault, JSONArray catalogData) throws Exception {
        this.vault = vault;
        for (int i = 0; i < catalogData.length(); i++) {
            JSONObject item = catalogData.getJSONObject(i);
            String id = item.getString("id");
            catalog.put(id, item);
            try {
                String raw = vault.read("profile_" + id);
                if (!raw.isEmpty()) accounts.put(id, new JSONObject(raw));
            } catch (Exception unreadable) {
                // Never overwrite an unreadable profile automatically.
                unavailable.add(id);
            }
        }
        try { active = vault.read("active"); }
        catch (Exception unreadable) { active = ""; }
        if (!accounts.containsKey(active)) active = accounts.isEmpty() ? "" : accounts.keySet().iterator().next();
    }

    JSONObject snapshot() throws Exception {
        JSONArray list = new JSONArray();
        JSONArray chat = new JSONArray();
        for (String id : catalog.keySet()) {
            JSONObject item = new JSONObject(catalog.get(id).toString());
            JSONObject account = accounts.get(id);
            item.put("defaultModel", item.getString("model"));
            item.put("ready", account != null);
            item.put("unavailable",unavailable.contains(id));
            if (account != null) {
                item.put("hasKey", !account.getString("key").isEmpty());
                item.put("model", account.getString("model"));
                item.put("endpoint", account.getString("endpoint"));
                item.put("hasChat", account.getJSONArray("turns").length() > 0);
                if (active.equals(id)) {
                    JSONArray turns = account.getJSONArray("turns");
                    for (int i=0; i < turns.length(); i++) {
                        JSONObject t = turns.getJSONObject(i);
                        chat.put(new JSONObject().put("q", t.getString("q")).put("a", t.getString("a")));
                    }
                }
            }
            list.put(item);
        }
        return new JSONObject().put("type","state").put("list",list).put("active",active).put("chat",chat);
    }

    private void store(String id, JSONObject account) throws Exception {
        vault.write("profile_" + id, account.toString());
        accounts.put(id, account);
    }

    void select(String id) throws Exception {
        if (!accounts.containsKey(id)) throw new InputError("请先配置该服务。");
        vault.write("active", id);
        active = id;
    }

    void configure(JSONObject input) throws Exception {
        String id = input.getString("id");
        JSONObject service = catalog.get(id);
        if (service == null) throw new InputError("未知的模型服务。");
        if (unavailable.contains(id)) throw new InputError("无法读取该服务的加密数据。");
        boolean custom = service.optBoolean("custom");
        String url = custom ? input.optString("endpoint").trim() : service.getString("endpoint");
        if (url.length() > 1024 || !ChatClient.validEndpoint(url) || URI.create(url).getRawQuery() != null) {
            throw new InputError("请填写完整的 HTTPS 接口地址，不能包含账号或查询参数。");
        }
        String model = input.optString("model").trim();
        if (model.isEmpty() || model.length() > 180 || model.matches("(?s).*\\p{Cntrl}.*"))
            throw new InputError("请填写有效的模型 ID。");
        JSONObject old = accounts.get(id);
        boolean sameUrl = old != null && old.getString("endpoint").equals(url);
        String key = input.optString("key").trim();
        if (key.isEmpty() && sameUrl && !input.optBoolean("dropKey")) key = old.getString("key");
        boolean retain = sameUrl && model.equals(old.getString("model")) &&
                key.equals(old.getString("key")) && !input.optBoolean("reset");
        if (key.isEmpty() && !custom) throw new InputError("请输入该服务的 API Key。");
        if (key.length() > 4096 || !key.matches("[!-~]*"))
            throw new InputError("密钥中不能包含空格、换行或中文字符。");
        if (!sameUrl && old != null && !old.getString("key").isEmpty() && key.isEmpty() && !input.optBoolean("dropKey"))
            throw new InputError("接口地址已更改，请重新填写密钥。");
        if (old != null && !retain && old.getJSONArray("turns").length() > 0 && !input.optBoolean("reset"))
            throw new InputError("更改模型、密钥或接口前请确认清空原对话。");
        JSONObject fresh = new JSONObject().put("model",model).put("key",key).put("endpoint",url)
                .put("turns",retain ? old.getJSONArray("turns") : new JSONArray());
        store(id, fresh);
        select(id);
    }

    void forget(String id) throws Exception {
        if (!accounts.containsKey(id) && !unavailable.contains(id)) return;
        vault.remove("profile_" + id);
        unavailable.remove(id);
        accounts.remove(id);
        if (active.equals(id)) {
            active = accounts.isEmpty() ? "" : accounts.keySet().iterator().next();
            vault.write("active",active);
        }
    }

    private JSONObject getAccount(String id) throws InputError {
        if (!id.equals(active) || !accounts.containsKey(id)) throw new InputError("请先选择服务。");
        return accounts.get(id);
    }

    void clear(String id) throws Exception {
        JSONObject copy = new JSONObject(getAccount(id).toString());
        store(id,copy.put("turns",new JSONArray()));
    }

    static final class Request {
        final String id, protocol, url, key, model, question;
        final JSONArray messages;
        Request(String id, String protocol, JSONObject config, String question, JSONArray messages) throws Exception {
            this.id = id;
            this.protocol = protocol;
            this.url = config.getString("endpoint");
            this.key = config.getString("key");
            this.model = config.getString("model");
            this.question = question;
            this.messages = messages;
        }
    }

    private static int size(JSONObject t) {
        return t.optString("q").length() + t.optString("a").length() + t.optString("context").length();
    }

    private static int start(JSONArray turns, int maxTurns, int maxChars) throws Exception {
        int index = turns.length();
        while (index > 0 && turns.length()-index < maxTurns) {
            maxChars -= size(turns.getJSONObject(index-1));
            if (maxChars < 0 && index < turns.length()) break;
            index--;
        }
        return index;
    }

    Request request(String id, String question) throws Exception {
        JSONObject config = getAccount(id);
        if (question.trim().isEmpty() || question.length() > 16000)
            throw new InputError("每条消息请填写 1 到 16000 个字符。");
        JSONArray turns = config.getJSONArray("turns");
        JSONArray messages = new JSONArray();
        String protocol = catalog.get(id).optString("protocol","openai");
        for (int i = start(turns,SEND_TURNS,48000); i < turns.length(); i++) {
            JSONObject turn = turns.getJSONObject(i);
            messages.put(new JSONObject().put("role","user").put("content",turn.getString("q")));
            JSONObject answer = new JSONObject().put("role","assistant").put("content",turn.getString("a"));
            if (turn.has("context") && ChatClient.needsReasoning(protocol,config.getString("endpoint"),config.getString("model"))) {
                answer.put("reasoning_content",turn.getString("context"));
            }
            messages.put(answer);
        }
        messages.put(new JSONObject().put("role","user").put("content",question));
        return new Request(id,protocol,config,question,messages);
    }

    void commit(Request request, String answer, String context) throws Exception {
        JSONObject current = getAccount(request.id);
        if (!current.getString("endpoint").equals(request.url) || !current.getString("model").equals(request.model)
                || !current.getString("key").equals(request.key))
            throw new InputError("服务已变更，本次对话未保存。");
        JSONObject t = new JSONObject().put("q",request.question).put("a",answer);
        if (ChatClient.needsReasoning(request.protocol,request.url,request.model)) t.put("context",context);
        JSONObject copy = new JSONObject(current.toString());
        JSONArray turns = copy.getJSONArray("turns").put(t);
        JSONArray keep = new JSONArray();
        for (int i = start(turns,KEEP_TURNS,240000); i < turns.length(); i++) keep.put(turns.get(i));
        store(request.id,copy.put("turns",keep));
    }
}
