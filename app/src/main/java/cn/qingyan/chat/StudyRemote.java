package cn.qingyan.chat;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

/** One cancellable HTTPS request or event stream. */
final class StudyRemote {
    private static final int MIB = 1024 * 1024;
    private static final int MAX_FRAME = 16 * 1024;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection connection;

    static String normalize(String input) throws Exception {
        try {
            String text = input == null ? "" : input.trim();
            if (text.length() > 300) throw new IllegalArgumentException();
            URI uri = URI.create(text);
            String path = uri.getRawPath();
            String host = uri.getHost();
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || host.isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawAuthority().endsWith(":")
                    || uri.getRawQuery() != null || uri.getRawFragment() != null
                    || !("".equals(path) || "/".equals(path)) || port == 0 || port > 65535
                    || host.contains("%")) throw new IllegalArgumentException();
            return "https://" + host.toLowerCase(Locale.ROOT) +
                    (port < 0 || port == 443 ? "" : ":" + port);
        } catch (IllegalArgumentException e) {
            throw new Problem("请填写 HTTPS 服务域名，可含端口，不含路径、账号、参数或片段。");
        }
    }

    static JSONObject call(String origin, String token, JSONObject cmd) throws Exception {
        return new StudyRemote().request(origin, token, cmd);
    }

    void cancel() {
        cancelled = true;
        HttpsURLConnection c = connection;
        if (c != null) new Thread(() -> close(c), "cloud-disconnect").start();
    }

    boolean cancelled() { return cancelled; }

    private void check() {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private static void close(HttpsURLConnection c) {
        try { c.disconnect(); } catch (RuntimeException ignored) { }
    }

    private void finish() {
        HttpsURLConnection current = connection;
        connection = null;
        if (current != null) close(current);
    }

    private HttpsURLConnection open(String origin, String token, String path) throws Exception {
        check();
        if (token == null || !token.matches("[A-Za-z0-9._~-]{32,256}"))
            throw new Problem("设备令牌应为 32 至 256 个有效字符。");
        HttpsURLConnection c = (HttpsURLConnection) new URL(normalize(origin) + path).openConnection();
        connection = c;
        check();
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(15000);
        c.setReadTimeout(45000);
        c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }

    JSONObject request(String origin, String token, JSONObject command) throws Exception {
        return request(origin,token,command,null);
    }

    interface Chunks { void append(String text) throws Exception; }

    JSONObject request(String origin, String token, JSONObject command, Chunks chunks) throws Exception {
        try {
            check();
            byte[] body = command.toString().getBytes(StandardCharsets.UTF_8);
            if (body.length > 8 * MIB) throw new Problem("上传内容超过 8 MB，请拆分文件。");
            HttpsURLConnection c = open(origin,token,"/api");
            String op = command.optString("op");
            if ("screen_lease".equals(op)) { c.setReadTimeout(4000); c.setConnectTimeout(4000); }
            if ("chat".equals(op) || "decision".equals(op) || "screen_step".equals(op) || "native_result".equals(op))
                c.setReadTimeout(120000);
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            c.setRequestMethod("POST");
            c.setRequestProperty("Accept",chunks==null?"application/json":"application/x-ndjson, application/json");
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = c.getOutputStream()) {
                check();
                out.write(body);
            }
            int status = c.getResponseCode();
            check();
            if (status != 200) throw httpError(status);
            try (InputStream in = c.getInputStream()) {
                String mime = c.getContentType();
                if (chunks!=null && mime!=null && "application/x-ndjson".equalsIgnoreCase(mime.split(";",2)[0].trim()))
                    return readChat(in,token,chunks);
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                // A screen step includes the device view plus the complete model decision.
                int limit = "screen_step".equals(op) ? 2 * MIB : MIB;
                int count;
                while ((count = in.read(block)) != -1) {
                    check();
                    if (buffer.size() + count > limit) throw new Problem("云端响应过大，请检查服务配置。");
                    buffer.write(block, 0, count);
                }
                check();
                JSONObject result = new JSONObject(buffer.toString("UTF-8"));
                if (!Boolean.TRUE.equals(result.opt("ok")) || result.toString().contains(token))
                    throw new Problem("云端返回结果异常，请检查服务版本。");
                return result;
            }
        } catch (Exception e) {
            check();
            throw new Problem(friendly(e));
        } finally { finish(); }
    }

    // Decode a complete UTF-8 line only. One final receipt is required before marking a chat as sent.
    JSONObject readChat(InputStream in, String token, Chunks chunks) throws Exception {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        byte[] block = new byte[8192];
        int count, total=0, chars=0;
        while ((count=in.read(block))!=-1) {
            check();
            total+=count;
            if (total>2*MIB) throw new Problem("云端回复超过限制。");
            int begin=0;
            for (int i=0;i<count;i++) {
                if (block[i]!='\n') continue;
                line.write(block,begin,i-begin);
                begin=i+1;
                if (line.size()==0) continue;
                JSONObject frame=new JSONObject(line.toString("UTF-8"));
                line.reset();
                if (frame.toString().contains(token)) throw new Problem("云端回复异常。");
                if (Boolean.TRUE.equals(frame.opt("done"))) {
                    if (frame.has("error")) throw httpError(frame.optInt("status",500));
                    JSONObject receipt=frame.optJSONObject("data");
                    if (receipt==null || !Boolean.TRUE.equals(receipt.opt("ok")))
                        throw new Problem("未收到完整消息回执。");
                    return receipt;
                }
                if (frame.opt("delta") instanceof String) {
                    String text=frame.getString("delta");
                    chars+=text.length();
                    if (chars>11000) throw new Problem("云端回复超过限制。");
                    check();
                    chunks.append(text);
                } else if (!frame.optBoolean("started") && !frame.optBoolean("ping")) {
                    throw new Problem("流式消息格式异常。");
                }
            }
            line.write(block,begin,count-begin);
        }
        throw new Problem("回复中断，请刷新或重试原消息。");
    }

    interface EventListener {
        void onEvent(long id, String event, String data);
        default void onHeartbeat() { }
    }

    void streamEvents(String origin, String token, long sinceSeq, EventListener listener) throws Exception {
        if (sinceSeq < 0) throw new Problem("事件序号无效。");
        try {
            HttpsURLConnection c = open(origin,token,"/api/events?since=" + sinceSeq);
            c.setRequestMethod("GET");
            c.setRequestProperty("Accept","text/event-stream");
            int status = c.getResponseCode();
            check();
            if (status != 200) throw httpError(status);
            String type = c.getContentType();
            if (type == null || !"text/event-stream".equalsIgnoreCase(type.split(";",2)[0].trim()))
                throw new Problem("云端未返回事件流，请检查服务版本。");
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                readEvents(reader,sinceSeq,listener);
            }
        } catch (Exception e) {
            check();
            throw new Problem(friendly(e));
        } finally { finish(); }
    }

    // Only complete, numbered frames advance the replay cursor. Bound even an unterminated line.
    private void readEvents(BufferedReader reader, long since, EventListener listener) throws Exception {
        StringBuilder line = new StringBuilder(), data = new StringBuilder();
        String event = "";
        long id = 0;
        boolean first = true, cr = false;
        while (true) {
            check();
            int ch = reader.read();
            if (ch == -1) { check(); return; }
            if (first) {
                first = false;
                if (ch == 0xfeff) continue;
            }
            if (cr && ch == '\n') { cr = false; continue; }
            cr = ch == '\r';
            if (!cr && ch != '\n') {
                if (line.length() + data.length() >= MAX_FRAME) throw new Problem("云端事件过大。");
                line.append((char) ch);
                continue;
            }
            check();
            if (line.length() == 0) {
                if (id > since && data.length() > 0) {
                    listener.onEvent(id,event.isEmpty() ? "message" : event,data.substring(1));
                    since = id;
                }
                id = 0;
                event = "";
                data.setLength(0);
                continue;
            }
            String field = line.toString();
            line.setLength(0);
            if (field.startsWith(":")) {
                if ("ping".equals(field.substring(1).trim())) listener.onHeartbeat();
                continue;
            }
            int colon = field.indexOf(':');
            String value = colon < 0 ? "" : field.substring(colon + 1);
            if (value.startsWith(" ")) value = value.substring(1);
            switch (colon < 0 ? field : field.substring(0,colon)) {
                case "id":
                    try { id = Long.parseLong(value); }
                    catch (NumberFormatException invalid) { id = 0; }
                    break;
                case "event": event = value; break;
                case "data": data.append('\n').append(value); break;
                default: break;
            }
        }
    }

    static final class Problem extends Exception {
        Problem(String safeMessage) { super(safeMessage); }
    }

    private static Problem httpError(int code) {
        if (code >= 300 && code < 400) return new Problem("云端发生跳转，请直接填写最终的 HTTPS 服务域名。");
        switch (code) {
            case 400: return new Problem("请求无效，请检查输入或刷新后重试。");
            case 401: case 403: return new Problem("设备令牌错误或已失效，请重新连接。");
            case 404: return new Problem("未找到云端接口，请检查服务地址或刷新页面。");
            case 409: return new Problem("请求状态已变化或操作正在进行，请稍后刷新。");
            case 413: return new Problem("上传内容过大，请拆分后再试。");
            case 429: return new Problem("请求过于频繁或额度不足，请稍后再试。");
            case 502: return new Problem("云端未能获取有效回复，请检查管理台中的模型配置。");
            case 503: return new Problem("云端暂时不可用，请检查服务状态、模型密钥及计费设置。");
            default: return new Problem("云端暂时不可用（HTTP " + code + "），请稍后再试。");
        }
    }

    static String friendly(Exception e) {
        if (e instanceof Problem) return e.getMessage();
        if (e instanceof CancellationException || e instanceof InterruptedException) return "已取消云端请求。";
        if (e instanceof SocketTimeoutException) return "云端请求超时，请先刷新查看结果。";
        if (e instanceof SSLException) return "无法安全连接云端，请检查证书和设备时间。";
        if (e instanceof JSONException) return "云端响应格式不正确，请检查服务版本。";
        return "连接失败，请检查网络、服务地址和本机存储。";
    }
}
