package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

/** One request per instance. Call run on a worker; cancel may be called on the UI thread. */
public final class ChatClient {
    public interface Listener {
        void onText(String delta);
    }

    private volatile boolean cancelled;
    private volatile HttpsURLConnection connection;
    private StringBuilder reasoning;

    /** Kimi K3 requires this field on the next turn. Keep it separate from visible output. */
    public String getReasoning() {
        return reasoning == null ? "" : reasoning.toString();
    }

    public static boolean needsReasoning(String protocol, String endpoint, String model) {
        return "openai".equals(protocol) && validEndpoint(endpoint)
                && "api.moonshot.cn".equalsIgnoreCase(URI.create(endpoint).getHost())
                && model != null && ("kimi-k3".equals(model) || model.startsWith("kimi-k3.")
                || model.startsWith("kimi-k3-"));
    }

    public void cancel() {
        cancelled = true;
        HttpsURLConnection active = connection;
        if (active != null) {
            // Some TLS implementations wait for an outstanding read in disconnect().
            new Thread(() -> disconnect(active), "chat-disconnect").start();
        }
    }

    private static void disconnect(HttpsURLConnection c) {
        try { c.disconnect(); } catch (RuntimeException ignored) { }
    }

    private void checkCancelled() {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    public static boolean validEndpoint(String endpoint) {
        if (endpoint == null) return false;
        try {
            URI uri = URI.create(endpoint);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawFragment() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private boolean validate(String protocol, String endpoint, String key, String model) throws Problem {
        checkCancelled();
        if (!validEndpoint(endpoint)) throw new Problem("请填写有效的 HTTPS 接口地址。");
        boolean claude = "anthropic".equals(protocol);
        if (!claude && !"openai".equals(protocol)) throw new Problem("请选择支持的接口类型。");
        if (key == null || !key.matches("[!-~]*")) throw new Problem("请检查密钥中是否有空格或换行。");
        if (model == null || model.trim().isEmpty()) throw new Problem("请填写模型名称。");
        return claude;
    }

    public void run(String protocol, String endpoint, String key, String model,
                    JSONArray messages, Listener listener) throws Exception {
        boolean claude = validate(protocol, endpoint, key, model);
        if (messages == null || messages.length() == 0) throw new Problem("请输入消息。");
        reasoning = needsReasoning(protocol, endpoint, model) ? new StringBuilder() : null;
        JSONArray history = new JSONArray();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject original = messages.getJSONObject(i);
            String role = original.getString("role");
            JSONObject message = new JSONObject().put("role", role).put("content", original.getString("content"));
            if (reasoning != null && "assistant".equals(role) && original.opt("reasoning_content") instanceof String) {
                message.put("reasoning_content", original.getString("reasoning_content"));
            }
            history.put(message);
        }
        JSONObject body = new JSONObject().put("model", model).put("messages", history).put("stream", true);
        URI uri = URI.create(endpoint);
        if (claude) {
            body.put("max_tokens", 4096);
        } else if (("api.deepseek.com".equalsIgnoreCase(uri.getHost())
                      && ("deepseek-flash".equals(model) || "deepseek-v4-flash".equals(model)))
                || ("api.moonshot.cn".equalsIgnoreCase(uri.getHost()) && "kimi-k2.6".equals(model))) {
            body.put("thinking", new JSONObject().put("type", "disabled"));
        } else if ("api.moonshot.cn".equalsIgnoreCase(uri.getHost()) && "kimi-k3.2-flash".equals(model)) {
            body.put("reasoning_effort", "low");
        }
        post(uri, key, claude, body, input -> { read(input, claude, listener); return null; });
    }

    interface Response<T> { T read(InputStream input) throws Exception; }

    // A frame has a separate response contract. Never route it through chat history or SSE.
    <T> T single(String protocol, String endpoint, String key, JSONObject body, Response<T> reader) throws Exception {
        boolean claude = validate(protocol, endpoint, key, body.getString("model"));
        return post(URI.create(endpoint), key, claude, body.put("stream", false), reader);
    }

    private <T> T post(URI uri, String key, boolean claude, JSONObject body, Response<T> reader) throws Exception {
        boolean stream = body.getBoolean("stream");
        byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection c = (HttpsURLConnection) uri.toURL().openConnection();
        connection = c;
        try {
            checkCancelled();
            c.setConnectTimeout(20000);
            c.setReadTimeout(stream ? 120000 : 45000);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(payload.length);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("Accept", stream ? "text/event-stream, application/json" : "application/json");
            if (claude) c.setRequestProperty("anthropic-version", "2023-06-01");
            if (!key.isEmpty()) {
                if (claude) c.setRequestProperty("x-api-key", key);
                else c.setRequestProperty("Authorization", "Bearer " + key);
            }
            checkCancelled();
            try (OutputStream out = c.getOutputStream()) {
                checkCancelled();
                out.write(payload);
            }
            int status = c.getResponseCode();
            checkCancelled();
            if (status < 200 || status >= 300) throw httpError(status);
            T result;
            try (InputStream input = c.getInputStream()) { result = reader.read(input); }
            checkCancelled();
            return result;
        } catch (Exception e) {
            checkCancelled();
            throw e;
        } finally {
            connection = null;
            disconnect(c);
        }
    }

    // Sniff the first line because some compatible servers send JSON even with stream=true.
    void read(InputStream input, boolean claude, Listener listener) throws Exception {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(new BoundedInput(input), StandardCharsets.UTF_8));
        Reply reply = new Reply(claude, listener);
        StringBuilder data = new StringBuilder();
        boolean json = false;
        boolean first = true;
        String line;
        while ((line = reader.readLine()) != null) {
            checkCancelled();
            if (first) {
                if (line.startsWith("\uFEFF")) line = line.substring(1);
                if (line.trim().isEmpty()) continue;
                first = false;
                json = line.trim().startsWith("{");
            }
            if (json) {
                data.append(line).append('\n');
            } else if (line.isEmpty()) {
                if (data.length() > 0 && reply.accept(data.toString(), true)) break;
                data.setLength(0);
            } else if (line.startsWith("data:")) {
                String value = line.substring(5).trim();
                // Also tolerate gateways omitting the blank line between complete objects.
                if (data.length() > 0 && data.charAt(data.length() - 1) == '}'
                        && (value.startsWith("{") || "[DONE]".equals(value))) {
                    if (reply.accept(data.toString(), true)) break;
                    data.setLength(0);
                }
                if (data.length() > 0) data.append('\n');
                data.append(value);
            } else if (line.startsWith("event:") && "error".equals(line.substring(6).trim())) {
                throw streamError();
            }
        }
        checkCancelled();
        if (!reply.done && data.length() > 0) reply.accept(data.toString(), !json);
        if (!reply.done && reply.size > 0) throw new Problem("连接提前中断，回复可能不完整。");
        if (reply.size == 0) throw new Problem("模型未返回文字，请检查模型名称和接口类型。");
    }

    private final class Reply {
        final boolean claude;
        final Listener listener;
        int size;
        boolean done;

        Reply(boolean claude, Listener listener) {
            this.claude = claude;
            this.listener = listener;
        }

        boolean accept(String data, boolean stream) throws Exception {
            if ("[DONE]".equals(data)) return done = true;
            JSONObject obj = new JSONObject(data);
            String type = obj.optString("type");
            if (!obj.isNull("error") || "error".equals(type)) throw streamError();
            if (claude) {
                JSONObject delta = obj.optJSONObject("delta");
                if ("content_block_delta".equals(type) && delta != null
                        && "text_delta".equals(delta.optString("type"))) emit(delta.opt("text"));
                if ("content_block_start".equals(type)) block(obj.optJSONObject("content_block"));
                if ("message_stop".equals(type)) done = true;
                if (!stream || "message".equals(type)) {
                    blocks(obj.optJSONArray("content"));
                    done = true;
                }
            } else {
                JSONArray choices = obj.optJSONArray("choices");
                JSONObject choice = choices == null ? null : choices.optJSONObject(0);
                if (choice != null) {
                    JSONObject message = choice.optJSONObject("delta");
                    if (message == null) message = choice.optJSONObject("message");
                    if (message != null) {
                        if (reasoning != null && message.opt("reasoning_content") instanceof String) {
                            reasoning.append(message.getString("reasoning_content"));
                            if (reasoning.length() > 512 * 1024) throw new Problem("推理内容过长，请缩短问题后重试。");
                        }
                        Object content = message.opt("content");
                        if (content instanceof JSONArray) blocks((JSONArray) content);
                        else emit(content);
                        emit(message.opt("refusal"));
                    }
                    if (!stream || choice.optJSONObject("message") != null || (!choice.isNull("finish_reason")
                            && !choice.optString("finish_reason").isEmpty())) done = true;
                }
            }
            return done;
        }

        void blocks(JSONArray array) throws Exception {
            if (array == null) return;
            for (int i = 0; i < array.length(); i++) block(array.optJSONObject(i));
        }

        void block(JSONObject part) throws Exception {
            if (part != null && "text".equals(part.optString("type"))) emit(part.opt("text"));
        }

        void emit(Object value) throws Exception {
            if (!(value instanceof String) || ((String) value).isEmpty()) return;
            checkCancelled();
            String text = (String) value;
            size += text.length();
            if (size > 512 * 1024) throw new Problem("回复过长，请让模型分段回答。");
            listener.onText(text);
        }
    }

    // Also cap non-text traffic, including ignored reasoning, tool calls and malformed lines.
    private static final class BoundedInput extends FilterInputStream {
        int remaining = 16 * 1024 * 1024;
        BoundedInput(InputStream input) { super(input); }

        @Override public int read() throws IOException {
            if (remaining == 0) throw new Problem("响应过大，请让模型分段回答。");
            int value = super.read();
            if (value >= 0) remaining--;
            return value;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (remaining == 0) throw new Problem("响应过大，请让模型分段回答。");
            int count = super.read(b, off, Math.min(remaining, len));
            if (count > 0) remaining -= count;
            return count;
        }
    }

    private static final class Problem extends IOException {
        Problem(String safeMessage) { super(safeMessage); }
    }

    private static Problem streamError() {
        return new Problem("服务商返回错误，请检查密钥、模型权限及可用额度。");
    }

    private static Problem httpError(int code) {
        String hint;
        if (code >= 300 && code < 400) hint = "接口发生跳转，请填写最终的 HTTPS 地址。";
        else if (code == 400 || code == 422) hint = "请检查模型名称、接口类型，或新建对话缩短上下文。";
        else if (code == 401 || code == 403) hint = "请检查 API 密钥和模型访问权限。";
        else if (code == 402) hint = "账户额度不足，请检查服务商余额。";
        else if (code == 404 || code == 405) hint = "未找到接口或模型，请检查地址和模型名称。";
        else if (code == 408 || code == 504) hint = "服务商响应超时，请重试。";
        else if (code == 413) hint = "对话过长，请缩短消息或新建对话。";
        else if (code == 429) hint = "请求过于频繁或额度已用完，请稍后再试。";
        else if (code >= 500) hint = "服务商暂时不可用，请稍后重试。";
        else hint = "请求失败，请检查接口设置。";
        return new Problem(hint + "（HTTP " + code + "）");
    }

    // Never forward raw exception or server messages: both may contain credentials or prompts.
    public static String friendly(Exception e) {
        if (e instanceof Problem) return e.getMessage();
        if (e instanceof CancellationException || e instanceof InterruptedException) return "已停止生成。";
        if (e instanceof SocketTimeoutException) return "请求超时，请稍后重试。";
        if (e instanceof UnknownHostException) return "无法解析域名，请检查网络和接口地址。";
        if (e instanceof SSLException) return "安全连接失败，请检查证书和设备时间。";
        if (e instanceof JSONException) return "无法解析回复，请检查接口类型和模型名称。";
        if (e instanceof IOException) return "网络连接失败或中断，请检查网络后重试。";
        return "请求失败，请检查接口配置后重试。";
    }
}
