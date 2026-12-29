package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;

/** Standalone JVM tests. All HTTPS requests, including the cancellation test, are intercepted locally. */
public final class ChatClientTest {
    private static final String SSE = "\ufeff: hello\r\n\r\n"
            + "data: {\"choices\":[{\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"R1\"}}]}\n\n"
            + "data: {\"choices\":[{\"delta\":{\"content\":\"你\",\"reasoning_content\":\"R2\"},\"finish_reason\":null}]}\n\n"
            + "data: {\"choices\":[{\"delta\":{\"content\":\"好 🌟\"}}]}\r\n\r\n"
            + "data: [DONE]\n\n";
    private static final String CLAUDE = "event: message_start\ndata: {\"type\":\"message_start\"}\n\n"
            + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"secret\"}}\n\n"
            + "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"OK\"}}\n\n"
            + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";
    private static final String JSON = "{\n\"choices\":[{\"message\":{\"content\":\"Hello\",\"reasoning_content\":\"trace\"}}]\n}";
    private static final String ENDPOINT = "https://example.invalid/chat/completions";
    private static final String KEY = "secret-value";
    private static final String KIMI = "https://api.moonshot.cn/v1/chat/completions";
    private static int checks;
    private static volatile String response = SSE;
    private static volatile int status = 200;
    private static volatile MockConnection last;
    private static volatile boolean waitForCancel;
    private static final CountDownLatch connected = new CountDownLatch(1);
    private static final CountDownLatch stopped = new CountDownLatch(1);

    private static void expect(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static class MockConnection extends HttpsURLConnection {
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        MockConnection(URL url) { super(url); }
        @Override public int getResponseCode() { return status; }
        @Override public OutputStream getOutputStream() { return sent; }
        @Override public InputStream getInputStream() throws IOException {
            if (waitForCancel) {
                ChatClientTest.connected.countDown();
                try {
                    if (!stopped.await(3, TimeUnit.SECONDS)) throw new IOException("not cancelled");
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
            }
            return bytes(response);
        }
        @Override public void disconnect() { if (waitForCancel) stopped.countDown(); }
        @Override public void connect() { throw new AssertionError("No network in tests"); }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return null; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        JSONObject payload() throws Exception { return new JSONObject(sent.toString("UTF-8")); }
    }

    private static InputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)) {
            @Override public synchronized int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(2, len));  // Force UTF-8 splits.
            }
        };
    }

    private static String parse(String data, boolean claude) throws Exception {
        StringBuilder out = new StringBuilder();
        new ChatClient().read(bytes(data), claude, out::append);
        return out.toString();
    }

    private static void expectFailure(String data) throws Exception {
        try {
            parse(data, false);
            throw new AssertionError("response should have failed");
        } catch (Exception error) {
            String displayed = ChatClient.friendly(error);
            expect(!displayed.isEmpty() && !displayed.contains(KEY), "redacted stream error");
        }
    }

    private static JSONArray history() throws Exception {
        return new JSONArray()
                .put(new JSONObject().put("role","user").put("content","A"))
                .put(new JSONObject().put("role","assistant").put("content","B").put("reasoning_content","prior"))
                .put(new JSONObject().put("role","user").put("content","你好"));
    }

    private static JSONObject send(String endpoint, String model) throws Exception {
        new ChatClient().run("openai", endpoint, KEY, model, history(), ignored -> {});
        return last.payload();
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL u) { return last = new MockConnection(u); }
        });
        expect("你好 🌟".equals(parse(SSE,false)), "SSE UTF-8");
        expect("OK".equals(parse(CLAUDE,true)), "Claude SSE");
        expect("Hello".equals(parse(JSON,false)), "OpenAI JSON");
        expect("A B".equals(parse("{\"content\":[{\"type\":\"text\",\"text\":\"A \"},"
                + "{\"type\":\"thinking\",\"text\":\"hidden\"},{\"type\":\"text\",\"text\":\"B\"}]}",true)), "Claude JSON");
        expect("x".equals(parse("data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}\n"
                + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}",false)), "finish_reason and adjacent lines");
        expect("Y".equals(parse("data: {\"choices\":\ndata: [{\"delta\":{\"content\":\"Y\"}}]}\n\ndata: [DONE]",false)), "multiline SSE");
        expectFailure("data: {\"choices\":[{\"delta\":{\"content\":\"partial\"}}]}\n\n");
        expectFailure("data: {\"error\":{\"message\":\"" + KEY + "\"}}\n\n");
        expectFailure("event: error\ndata: " + KEY + "\n\n");
        expectFailure("data: " + KEY + "\n\n");
        expectFailure("data: [DONE]\n");
        for (String bad : new String[]{ null, "http://host/p", "https://a@host/p", "https:///p", "https://host:99999", "https://host/p#x" })
            expect(!ChatClient.validEndpoint(bad), "URL rejection");
        expect(ChatClient.validEndpoint("https://example.invalid:8443/p?q=1"), "custom endpoint");
        expect(!ChatClient.friendly(new IOException(ENDPOINT + KEY)).contains(KEY), "redacted error");
        ChatClient client = new ChatClient();
        StringBuilder out = new StringBuilder();
        client.run("openai", KIMI, KEY, "kimi-k3.2-flash", history(), out::append);
        JSONObject body = last.payload();
        expect("你好 🌟".equals(out.toString()) && "R1R2".equals(client.getReasoning()), "Kimi split output");
        expect("prior".equals(body.getJSONArray("messages").getJSONObject(1).getString("reasoning_content")), "Kimi previous turn");
        expect("low".equals(body.optString("reasoning_effort")), "Kimi effort");
        expect(last.getDoOutput() && "POST".equals(last.getRequestMethod()) && body.getBoolean("stream"), "stream POST");
        expect(!last.getInstanceFollowRedirects() && last.getReadTimeout()>0 && last.getConnectTimeout()>0, "network defaults");
        expect(("Bearer " + KEY).equals(last.getRequestProperty("Authorization")) && !body.toString().contains(KEY), "bearer");
        response = JSON;
        body = send("https://api.deepseek.com/chat/completions","deepseek-flash");
        expect("disabled".equals(body.getJSONObject("thinking").getString("type")), "DeepSeek option");
        expect(!body.getJSONArray("messages").getJSONObject(1).has("reasoning_content"), "no reasoning transfer");
        expect(!send(ENDPOINT, "deepseek-flash").has("thinking"), "no vendor extensions on custom URL");
        expect(!send(ENDPOINT, "kimi-k3.2-flash").has("reasoning_effort"), "no Kimi extensions on custom URL");
        response = CLAUDE;
        ChatClient claude = new ChatClient();
        claude.run("anthropic", ENDPOINT, KEY, "model", history(), ignored -> {});
        expect(KEY.equals(last.getRequestProperty("x-api-key")) && last.getRequestProperty("Authorization")==null, "Claude auth");
        expect(last.getRequestProperty("anthropic-version") != null && last.payload().getInt("max_tokens") > 0, "Claude options");
        expect(claude.getReasoning().isEmpty(), "no Claude reasoning");
        for (int code : new int[]{302, 400, 401, 403, 404, 429, 500}) {
            status = code;
            try {
                send(ENDPOINT, "model");
                throw new AssertionError("HTTP " + code);
            } catch (Exception expected) {
                String text = ChatClient.friendly(expected);
                expect(text.contains(String.valueOf(code)) && !text.contains(KEY) && !text.contains(ENDPOINT), "HTTP " + code);
            }
        }
        status = 200;
        response = SSE;
        ChatClient canceled = new ChatClient();
        canceled.cancel();
        try {
            canceled.run("openai", ENDPOINT, KEY, "model", history(), ignored -> {});
            throw new AssertionError("cancel before run");
        } catch (CancellationException expected) { checks++; }
        waitForCancel = true;
        ChatClient running = new ChatClient();
        AtomicReference<Exception> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { running.run("openai", ENDPOINT, KEY, "model", history(), ignored -> {}); }
            catch (Exception e) { failure.set(e); }
        });
        worker.start();
        expect(connected.await(3, TimeUnit.SECONDS), "started");
        running.cancel();
        worker.join(3000);
        expect(!worker.isAlive() && failure.get() instanceof CancellationException, "cancel while waiting");
        System.out.println("PASS: " + checks + " offline ChatClient checks");
    }
}
