package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;

/** Vision planner for phone screen tasks. Resilient JSON extraction across OpenAI and Anthropic APIs. */
final class ScreenPlanner {
    private static final String RULES =
            "你是轻言，用户的个人手机智能助手。根据截图、当前应用和控件列表，帮助用户完成 task 中的目标。"
            + "只输出单个 JSON 对象，不要输出多余解释。"
            + "完成目标时返回 {\"action\":\"done\",\"text\":\"简短中文结果\"}；"
            + "实在无法继续时返回 {\"action\":\"manual\",\"text\":\"简短中文原因\"}。text 不超过 300 字。";
    private static final String ACTIONS =
            "可执行动作："
            + "1) 点击列表中的控件：{\"action\":\"click\",\"target\":编号}；"
            + "2) 按归一化坐标(0-999)点击屏幕任意位置（列表里找不到按钮时直接用）：{\"action\":\"tap\",\"x\":500,\"y\":300}；"
            + "3) 在输入框输入文字：{\"action\":\"input\",\"target\":编号,\"text\":\"要输入的文字\"}（target可省略表示当前焦点框）；"
            + "4) 向下/向上滚动：{\"action\":\"scroll_forward\",\"target\":编号} 或 {\"action\":\"scroll_backward\"}（target可省略表示整屏滑动）；"
            + "5) 返回上一页：{\"action\":\"back\"}；回到桌面：{\"action\":\"home\"}；"
            + "6) 直接打开任意应用：{\"action\":\"open_app\",\"app\":\"应用名或包名\"}（如「哔哩哔哩」「微信」「天气」「高德地图」「浏览器」）；"
            + "7) 页面加载中等待：{\"action\":\"wait\"}。"
            + "控件每行格式为「编号 类型 [左,上,右,下] 名称」，坐标按 0 到 999 归一化。只有看见明确结果后才返回 done。";

    static final class Step {
        final String action, text;
        final int target, x, y;
        private Step(String action, int target, int x, int y, String text) {
            this.action = action;
            this.target = target;
            this.x = x;
            this.y = y;
            this.text = text;
        }
    }

    private final ChatClient client = new ChatClient();
    private final String protocol, url, key, model;

    ScreenPlanner(String protocol, String url, String key, String model) {
        this.protocol = protocol;
        this.url = url;
        this.key = key;
        this.model = model;
    }

    void cancel() { client.cancel(); }

    Step next(String task, String history, String controls, String jpegBase64, boolean allowActions) throws Problem {
        if (!ChatClient.validEndpoint(url) || URI.create(url).getRawQuery() != null)
            throw new Problem("请检查视觉模型的 HTTPS 接口地址。");
        if (task == null || task.trim().isEmpty() || task.length() > 1000
                || history == null || history.length() > 8192 || controls == null || controls.length() > 24000
                || jpegBase64 == null || jpegBase64.isEmpty() || jpegBase64.length() > 3 * 1024 * 1024)
            throw new Problem("任务或画面不完整或过长，已停止。");
        boolean claude = "anthropic".equals(protocol);
        try {
            String instruction = RULES + (allowActions ? ACTIONS : "本次仅看图回答，只能返回 done 或 manual。");
            JSONObject data = new JSONObject().put("task",task);
            if (allowActions) data.put("controls",controls).put("history",history);
            JSONObject image = claude
                    ? new JSONObject().put("type","image").put("source",new JSONObject()
                            .put("type","base64").put("media_type","image/jpeg").put("data",jpegBase64))
                    : new JSONObject().put("type","image_url").put("image_url",new JSONObject()
                            .put("url","data:image/jpeg;base64," + jpegBase64));
            JSONArray content = new JSONArray().put(image).put(new JSONObject().put("type","text").put("text",data.toString()));
            JSONArray messages = new JSONArray();
            JSONObject body = new JSONObject().put("model",model).put("messages",messages);
            if (claude) body.put("system",instruction).put("max_tokens",1024);
            else messages.put(new JSONObject().put("role","system").put("content",instruction));
            messages.put(new JSONObject().put("role","user").put("content",content));
            return client.single(protocol,url,key,body,
                    in -> parse(response(in,claude),controls,allowActions));
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Problem invalid) {
            throw invalid;
        } catch (Exception failure) {
            throw new Problem(ChatClient.friendly(failure));
        }
    }

    static class Problem extends Exception {
        private Problem(String message) { super(message); }
    }

    private static final class Invalid extends Problem {
        Invalid() { super("模型未返回可识别的操作步骤，已停止。"); }
    }

    private static String response(InputStream in, boolean claude) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] block = new byte[4096];
        int count;
        while ((count = in.read(block)) != -1) {
            if (bytes.size() + count > 256 * 1024) throw new Invalid();
            bytes.write(block,0,count);
        }
        String raw = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        JSONTokener reader = new JSONTokener(raw);
        JSONObject reply = new JSONObject(reader);
        if (!reply.isNull("error")) throw new Invalid();
        if (claude) {
            JSONArray parts = reply.getJSONArray("content");
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null && "text".equals(part.optString("type")) && part.opt("text") instanceof String) {
                    out.append(part.getString("text"));
                }
            }
            if (out.length() == 0) throw new Invalid();
            return out.toString();
        }
        JSONArray choices = reply.getJSONArray("choices");
        if (choices.length() == 0) throw new Invalid();
        JSONObject choice = choices.getJSONObject(0);
        JSONObject message = choice.getJSONObject("message");
        Object content = message.opt("content");
        if (content instanceof String) return (String) content;
        if (content instanceof JSONArray) {
            JSONArray arr = (JSONArray) content;
            StringBuilder out = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject part = arr.optJSONObject(i);
                if (part != null && part.opt("text") instanceof String) out.append(part.getString("text"));
            }
            if (out.length() > 0) return out.toString();
        }
        throw new Invalid();
    }

    private static String extractJsonObject(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        int start = s.indexOf('{');
        if (start < 0) return null;
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (c == '\\' && inString) { escaped = true; continue; }
            if (c == '"') { inString = !inString; continue; }
            if (!inString) {
                if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) return s.substring(start,i + 1);
                }
            }
        }
        return null;
    }

    private static int readInt(JSONObject obj, String key, int fallback) throws Invalid {
        if (!obj.has(key) || obj.isNull(key)) return fallback;
        Object v = obj.opt(key);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); }
            catch (NumberFormatException e) { throw new Invalid(); }
        }
        throw new Invalid();
    }

    private static Step parse(String raw, String controls, boolean allowActions) throws Exception {
        if (raw == null || raw.trim().isEmpty()) throw new Invalid();
        String json = extractJsonObject(raw);
        if (json == null) {
            // If model answered directly in plain text in read-only mode, treat it as done!
            if (!allowActions) {
                String plain = raw.trim();
                if (plain.length() > 300) plain = plain.substring(0,300);
                return new Step("done",0,0,0,plain);
            }
            throw new Invalid();
        }
        JSONObject obj = new JSONObject(json);
        String action = obj.optString("action","").trim().toLowerCase();
        if ("done".equals(action) || "manual".equals(action)) {
            String text = obj.optString("text","").trim();
            if (text.isEmpty()) text = "done".equals(action) ? "已完成。" : "需要你手动继续。";
            if (text.length() > 300) text = text.substring(0,300);
            return new Step(action,0,0,0,text);
        }
        if (!allowActions) throw new Invalid();
        if ("wait".equals(action) || "back".equals(action) || "home".equals(action))
            return new Step(action,0,0,0,"");
        if ("open_app".equals(action)) {
            String app = obj.optString("app",obj.optString("target","")).trim();
            if (app.isEmpty() || app.length() > 120) throw new Invalid();
            return new Step("open_app",0,0,0,app);
        }
        if ("tap".equals(action)) {
            int x = readInt(obj,"x",-1);
            int y = readInt(obj,"y",-1);
            if (x < 0 || x > 999 || y < 0 || y > 999) throw new Invalid();
            return new Step("tap",0,x,y,"");
        }
        if ("input".equals(action)) {
            int id = readInt(obj,"target",0);
            String text = obj.optString("text","");
            if (id < 0 || id > 80 || text.isEmpty() || text.length() > 500) throw new Invalid();
            return new Step("input",id,0,0,text);
        }
        if ("scroll_forward".equals(action) || "scroll_backward".equals(action)) {
            int id = readInt(obj,"target",0);
            if (id < 0 || id > 80) throw new Invalid();
            return new Step(action,id,0,0,"");
        }
        if ("click".equals(action)) {
            int id = readInt(obj,"target",-1);
            if (id < 1 || id > 80) throw new Invalid();
            boolean found = false;
            for (String row : controls.split("\n")) {
                if (row.startsWith(id + " ")) { found = true; break; }
            }
            if (!found) throw new Invalid();
            return new Step("click",id,0,0,"");
        }
        throw new Invalid();
    }
}
