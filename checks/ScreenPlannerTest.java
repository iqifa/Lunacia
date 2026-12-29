package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;
import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.concurrent.CancellationException;

/** Offline JVM tests for ScreenPlanner JSON extraction and full action protocol. */
public final class ScreenPlannerTest {
    private static final String URL_TEST = "https://example.invalid/vision";
    private static final String KEY = "offline-key", JPEG = "/9j/TEST", TASK = "打开B站搜明日方舟";
    private static final String CONTROLS = "3 click [200,30,650,90] 搜索\n4 edit [100,100,800,180] 搜索框\n60 scroll [0,90,999,980] 列表";
    private static String wire;
    private static int status = 200, count;
    private static Fake last;

    private static class Fake extends HttpsURLConnection {
        final ByteArrayOutputStream sent = new ByteArrayOutputStream();
        Fake(URL url) { super(url); }
        @Override public int getResponseCode() { return status; }
        @Override public OutputStream getOutputStream() { return sent; }
        @Override public InputStream getInputStream() {
            return new ByteArrayInputStream(wire.getBytes(StandardCharsets.UTF_8));
        }
        @Override public void disconnect() { }
        @Override public void connect() { throw new AssertionError("No network"); }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return null; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
        JSONObject payload() throws Exception { return new JSONObject(sent.toString("UTF-8")); }
    }

    private static void expect(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        count++;
    }

    private static String completion(String text) throws Exception {
        JSONObject message = new JSONObject().put("role","assistant").put("content",text);
        JSONObject choice = new JSONObject().put("finish_reason","stop").put("message",message);
        return new JSONObject().put("choices",new JSONArray().put(choice)).toString();
    }

    private static void reject(String response, String controls, boolean actions) throws Exception {
        wire = response;
        try {
            new ScreenPlanner("openai",URL_TEST,KEY,"vision").next(TASK,"",controls,JPEG,actions);
            throw new AssertionError("Unexpectedly accepted step");
        } catch (ScreenPlanner.Problem expected) {
            expect(expected.getMessage() != null && !expected.getMessage().contains(KEY),"safe error");
        }
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) { return last = new Fake(url); }
        });
        ScreenPlanner planner = new ScreenPlanner("openai",URL_TEST,KEY,"vision");

        // Click + fenced markdown JSON tolerance
        wire = completion("好的，点击搜索：\n```json\n{\"action\":\"click\",\"target\":\"3\"}\n```");
        ScreenPlanner.Step step = planner.next(TASK,"",CONTROLS,JPEG,true);
        expect("click".equals(step.action) && step.target == 3,"fenced click with string target");

        // Coordinate tap
        wire = completion("{\"action\":\"tap\",\"x\":512,\"y\":840}");
        step = planner.next(TASK,"",CONTROLS,JPEG,true);
        expect("tap".equals(step.action) && step.x == 512 && step.y == 840,"tap coordinates");

        // Input text
        wire = completion("{\"action\":\"input\",\"target\":4,\"text\":\"明日方舟\"}");
        step = planner.next(TASK,"",CONTROLS,JPEG,true);
        expect("input".equals(step.action) && step.target == 4 && "明日方舟".equals(step.text),"input text");

        // Scroll without target (full-screen swipe fallback)
        wire = completion("{\"action\":\"scroll_forward\"}");
        step = planner.next(TASK,"",CONTROLS,JPEG,true);
        expect("scroll_forward".equals(step.action) && step.target == 0,"scroll fallback");

        // Back, Home, Open App, Wait
        wire = completion("{\"action\":\"back\"}");
        expect("back".equals(planner.next(TASK,"",CONTROLS,JPEG,true).action),"back");
        wire = completion("{\"action\":\"home\"}");
        expect("home".equals(planner.next(TASK,"",CONTROLS,JPEG,true).action),"home");
        wire = completion("{\"action\":\"open_app\",\"app\":\"哔哩哔哩\"}");
        step = planner.next(TASK,"",CONTROLS,JPEG,true);
        expect("open_app".equals(step.action) && "哔哩哔哩".equals(step.text),"open_app");
        wire = completion("{\"action\":\"wait\"}");
        expect("wait".equals(planner.next(TASK,"",CONTROLS,JPEG,true).action),"wait");

        // Read-only mode plain text fallback
        wire = completion("这页显示明天北京晴，18度。");
        step = planner.next(TASK,"",CONTROLS,JPEG,false);
        expect("done".equals(step.action) && step.text.contains("北京晴"),"plain text read-only");

        // Anthropic format
        ScreenPlanner claude = new ScreenPlanner("anthropic",URL_TEST,KEY,"vision");
        JSONObject part = new JSONObject().put("type","text").put("text","{\"action\":\"done\",\"text\":\"已找到结果\"}");
        wire = new JSONObject().put("stop_reason","end_turn").put("content",new JSONArray().put(part)).toString();
        step = claude.next(TASK,"","",JPEG,false);
        expect("done".equals(step.action) && "已找到结果".equals(step.text),"claude done");

        // Invalid actions rejected
        reject(completion("{\"action\":\"click\",\"target\":99}"),CONTROLS,true);
        reject(completion("{\"action\":\"tap\",\"x\":1000,\"y\":100}"),CONTROLS,true);
        reject(completion("{\"action\":\"input\",\"text\":\"\"}"),CONTROLS,true);
        reject(completion("{\"action\":\"open_app\",\"app\":\"\"}"),CONTROLS,true);
        reject(completion("{\"action\":\"click\",\"target\":3}"),CONTROLS,false);

        // Cancelled check
        Fake previous = last;
        planner.cancel();
        try {
            planner.next(TASK,"",CONTROLS,JPEG,true);
            throw new AssertionError("Cancelled call should not send");
        } catch (CancellationException expected) { expect(previous == last,"cancelled"); }

        System.out.println("PASS: " + count + " offline screen planner checks");
    }
}
