package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.HttpsURLConnection;

/** Offline protocol and consent checks. Launch this test in an isolated JVM. */
public final class StudyRemoteTest {
    private static final String ORIGIN = "https://test.invalid:9443";
    private static final String TOKEN = "offline.test-token_1234567890~testing";
    private static final String PRIVATE = "private-service-error";
    private static int code = 200, checks, calls;
    private static String reply = "{\"ok\":true,\"messages\":[],\"notice\":\"已连接\"}";
    private static String mime = "application/json";
    private static CountDownLatch reading;
    private static Mock last;

    private static final class Mock extends HttpsURLConnection {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final CountDownLatch disconnected = new CountDownLatch(1);
        boolean closed;
        Mock(URL url) { super(url); calls++; }
        @Override public int getResponseCode() { return code; }
        @Override public String getContentType() { return mime; }
        @Override public OutputStream getOutputStream() { return bytes; }
        @Override public InputStream getInputStream() {
            if (code != 200) throw new AssertionError("Error body must be ignored");
            if (reading != null) return new InputStream() {
                @Override public int read() {
                    reading.countDown();
                    try {
                        if (!disconnected.await(3,TimeUnit.SECONDS)) throw new AssertionError("Stream stayed open");
                    } catch (InterruptedException e) { throw new AssertionError(e); }
                    return -1;
                }
            };
            return new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8));
        }
        @Override public void disconnect() { closed = true; disconnected.countDown(); }
        @Override public void connect() { throw new AssertionError("No live calls"); }
        @Override public boolean usingProxy() { return false; }
        @Override public String getCipherSuite() { return null; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return null; }
    }
    private interface Step { void run() throws Exception; }
    private static void check(boolean pass) {
        if (!pass) throw new AssertionError("Check " + (checks+1));
        checks++;
    }
    private static void denied(Step action) throws Exception {
        try { action.run(); }
        catch (Exception e) {
            String safe = StudyRemote.friendly(e);
            check(!safe.isEmpty() && !safe.contains(TOKEN) && !safe.contains(PRIVATE) && !safe.contains(ORIGIN));
            return;
        }
        throw new AssertionError("Incorrectly accepted at check " + (checks+1));
    }
    private static JSONObject snapshot(String kind, String target, String status, long expires) {
        JSONObject item = new JSONObject().put("id","abc").put("at",10).put("kind",kind)
                .put("target",target).put("reason","普通请求").put("status",status).put("expires",expires);
        return new JSONObject().put("requests",new JSONArray().put(item));
    }
    private static PhoneAction read(JSONObject state) throws Exception {
        return PhoneAction.read(state,"abc","pending",100);
    }
    private static PhoneAction approved(String target, long expires) throws Exception {
        return PhoneAction.read(snapshot("open_app",target,"approved",expires),"abc","approved",100);
    }

    private static void events() throws Exception {
        long since = 1_800_000_000_000_000L;
        List<String> frames = new ArrayList<>();
        StudyRemote.EventListener listener = new StudyRemote.EventListener() {
            @Override public void onEvent(long id, String type, String data) {
                frames.add(id + " " + type + " " + data);
            }
            @Override public void onHeartbeat() { frames.add("ping"); }
        };
        denied(() -> new StudyRemote().streamEvents(ORIGIN,TOKEN,-1,listener));
        denied(() -> new StudyRemote().streamEvents(ORIGIN,"short",since,listener));
        denied(() -> new StudyRemote().streamEvents(ORIGIN,TOKEN,since,listener)); // Wrong MIME
        check(last.closed);
        mime = "text/event-stream; charset=utf-8";
        for (int status : new int[]{301,401,403,503}) {
            code = status;
            denied(() -> new StudyRemote().streamEvents(ORIGIN,TOKEN,since,listener));
            check(last.closed);
        }
        code = 200;
        reply = "\ufeff: ping\r\n\r\nid: " + since + "\nevent: request\ndata: old\n\n"
                + "id: bad\ndata: invalid\n\n"
                + "id: " + (since+1) + "\nevent: state\ndata: {\"seq\":" + (since+1) + ",\"type\":\"state\"}\n\n"
                + "event:message\r\nid:" + (since+2) + "\r\ndata: 你好\r\ndata: 星星🌟\r\n\r\n"
                + "id: " + (since+2) + "\ndata: duplicate\n\n"
                + "id: " + (since+3) + "\revent: request\rdata: {}\r\r"
                + ": ignored\nid: " + (since+4) + "\nevent: screen\ndata: {}\n\n: ping\n\n"
                + "id: " + (since+5) + "\ndata: incomplete\n";
        new StudyRemote().streamEvents(ORIGIN,TOKEN,since,listener);
        check(last.getURL().toString().equals(ORIGIN+"/api/events?since="+since));
        check(last.getRequestMethod().equals("GET") && !last.getInstanceFollowRedirects() && last.closed);
        check(last.getReadTimeout() > 15000 && last.getReadTimeout() < 120000);
        check(("Bearer "+TOKEN).equals(last.getRequestProperty("Authorization")));
        check("text/event-stream".equals(last.getRequestProperty("Accept")));
        check(frames.size()==6 && frames.get(0).equals("ping") && frames.get(5).equals("ping"));
        check(frames.get(1).equals((since+1)+" state {\"seq\":"+(since+1)+",\"type\":\"state\"}"));
        check(frames.get(2).equals((since+2)+" message 你好\n星星🌟"));
        check(frames.get(3).equals((since+3)+" request {}") && frames.get(4).equals((since+4)+" screen {}"));
        reply = "data: " + new String(new char[32_768]).replace('\0','x');
        denied(() -> new StudyRemote().streamEvents(ORIGIN,TOKEN,since,listener));
        check(last.closed);

        // Simulate a socket blocked in read when the activity closes or the account changes.
        reading = new CountDownLatch(1);
        StudyRemote remote = new StudyRemote();
        AtomicReference<Exception> failure = new AtomicReference<>();
        Thread stream = new Thread(() -> {
            try { remote.streamEvents(ORIGIN,TOKEN,since,listener); }
            catch (Exception e) { failure.set(e); }
        });
        stream.start();
        check(reading.await(2,TimeUnit.SECONDS));
        remote.cancel();
        stream.join(2000);
        check(!stream.isAlive() && last.closed && failure.get() instanceof java.util.concurrent.CancellationException);
        check(frames.size()==6);
        reading = null;
        mime = "application/json";
    }

    private static void decisions() throws Exception {
        JSONObject decision = new JSONObject().put("op","decision").put("id","abc")
                .put("decision","reject").put("reason","稍后再看");
        reply = "{\"ok\":true,\"messages\":[{\"role\":\"assistant\",\"text\":\"好\"}]}";
        check(StudyRemote.call(ORIGIN,TOKEN,decision).getJSONArray("messages").length()==1);
        check(last.getReadTimeout()>=100_000 && last.bytes.toString("UTF-8").equals(decision.toString()));
        JSONObject step = new JSONObject().put("op","screen_step").put("sessionId","sid")
                .put("image",new JSONObject().put("mime","image/jpeg").put("data","/9j/2Q=="))
                .put("pkg","demo").put("appLabel","测试").put("nodes",new JSONArray())
                .put("screen",new JSONObject().put("width",1080).put("height",1920))
                .put("confirmed",false).put("userReply","换个方式").put("lastActionResult","成功");
        reply = new JSONObject().put("ok",true).put("sessionId","sid")
                .put("screen",new JSONObject().put("sessionId","sid").put("round",3).put("status","running"))
                .put("decision","act").put("action",new JSONObject().put("type","back"))
                .put("caption","试试别的").put("confirm_kind","")
                .put("padding",new String(new char[1_048_576]).replace('\0','a')).toString();
        JSONObject response = StudyRemote.call(ORIGIN,TOKEN,step);
        check(last.getReadTimeout()>=100_000 && last.closed);
        check("act".equals(response.getString("decision")) && "back".equals(response.getJSONObject("action").getString("type")));
        check(response.getJSONObject("screen").getInt("round")==3 && "试试别的".equals(response.getString("caption")));
        check(last.bytes.toString("UTF-8").equals(step.toString()) && !step.toString().contains(TOKEN));
        reply = new String(new char[2_097_153]).replace('\0','a');
        denied(() -> StudyRemote.call(ORIGIN,TOKEN,step));
    }

    private static void inbox() {
        JSONArray messages = new JSONArray()
                .put(new JSONObject().put("at",90).put("role","user"))
                .put(new JSONObject().put("at",10).put("role","assistant").put("proactive",true));
        JSONObject view = snapshot("screen_task","天气","pending",100).put("messages",messages);
        check(new CloudInbox(view,100).pending==0 && new CloudInbox(view,100).shouldNotify(9));
        messages.put(new JSONObject().put("at",30).put("role","assistant").put("proactive",false));
        CloudInbox inbox = new CloudInbox(view,100);
        check(inbox.newest==30 && inbox.shouldNotify(10) && !inbox.shouldNotify(30));
        JSONObject request = view.getJSONArray("requests").getJSONObject(0).put("at",50).put("expires",200);
        inbox = new CloudInbox(view,100);
        check(inbox.pending==50 && inbox.shouldNotify(30) && !inbox.shouldNotify(50));
        check(!new CloudInbox(view.put("quiet",true),100).shouldNotify(0));
        request.put("status","done");
        check(!new CloudInbox(view.put("quiet",false),100).shouldNotify(30));
    }

    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                if (!url.toString().equals(ORIGIN+"/api") && !url.toString().startsWith(ORIGIN+"/api/events?since="))
                    throw new AssertionError("Wrong request destination");
                return last = new Mock(url);
            }
        });
        check(StudyRemote.normalize(" HTTPS://TEST.INVALID:9443/ ").equals(ORIGIN));
        check(StudyRemote.normalize("https://test.invalid:443").equals("https://test.invalid"));
        for (String bad : new String[]{null,"","http://test.invalid","/api",ORIGIN+"/api",ORIGIN+"?x=1",
                ORIGIN+"#fragment",ORIGIN+"//","https://user:pass@test.invalid","https://@test.invalid",
                "https://test.invalid:","https://test.invalid:0","https://test.invalid:99999",
                "https://test.invalid\\@other.invalid","https://test.invalid%2f.not-valid"})
            denied(() -> StudyRemote.normalize(bad));
        JSONObject chat = new JSONObject().put("op","chat").put("text","你好🌟");
        for (String token : new String[]{null,"","abc",TOKEN+"!",TOKEN+"\nHeader",new String(new char[257]).replace('\0','x')})
            denied(() -> StudyRemote.call(ORIGIN,token,chat));
        check(calls==0);
        JSONObject result = StudyRemote.call(ORIGIN,TOKEN,chat);
        check("已连接".equals(result.getString("notice")));
        check(last.getRequestMethod().equals("POST") && !last.getInstanceFollowRedirects() && last.closed);
        check(last.getReadTimeout()>=100_000 && last.getConnectTimeout()>0);
        check(("Bearer "+TOKEN).equals(last.getRequestProperty("Authorization")));
        check(last.bytes.toString("UTF-8").equals(chat.toString()) && !chat.toString().contains(TOKEN));
        for (int status : new int[]{201,301,302,307,308,400,401,403,409,413,429,500,503}) {
            code=status;
            denied(() -> StudyRemote.call(ORIGIN,TOKEN,chat));
            check(last.closed);
        }
        code=200;
        for (String invalid : new String[]{"{}",PRIVATE,"{\"ok\":false,\"error\":\""+PRIVATE+"\"}",
                "{\"ok\":true,\"echo\":\""+TOKEN+"\"}",new String(new char[1_048_577]).replace('\0','x')}) {
            reply=invalid;
            denied(() -> StudyRemote.call(ORIGIN,TOKEN,chat));
        }
        reply="{\"ok\":true}";
        JSONObject book = new JSONObject().put("op","book").put("text",new String(new char[1_200_000]).replace('\0','字'));
        check(StudyRemote.call(ORIGIN,TOKEN,book).getBoolean("ok"));
        book.put("text",new String(new char[3_000_000]).replace('\0','字'));
        denied(() -> StudyRemote.call(ORIGIN,TOKEN,book));
        StudyRemote stop = new StudyRemote();
        stop.cancel();
        denied(() -> stop.request(ORIGIN,TOKEN,chat));
        events();
        decisions();
        inbox();

        for (String app : new String[]{"wechat","bilibili","browser","clock","maps"})
            check(read(snapshot("open_app",app,"pending",200)).target.equals(app));
        check(read(snapshot("web_search","月球 2026","pending",200)).target.equals("月球 2026"));
        check(read(snapshot("alarms","clock","pending",200)).target.equals("clock"));
        for (String status : new String[]{"approved","done","rejected","expired","revoked"})
            denied(() -> read(snapshot("open_app","maps",status,200)));
        denied(() -> read(snapshot("open_app","maps","pending",99)));
        denied(() -> read(snapshot("open_app","com.tencent.mm","pending",200)));
        denied(() -> read(snapshot("send","wechat","pending",200)));
        denied(() -> read(snapshot("web_search","https://test.invalid/path","pending",200)));
        denied(() -> read(snapshot("web_search","intent:doAnything","pending",200)));
        denied(() -> read(snapshot("web_search","test\u202emalicious","pending",200)));
        PhoneAction request = read(snapshot("open_app","clock","pending",200));
        request.verify(approved("clock",300100),100);
        denied(() -> request.verify(approved("browser",300100),100));
        denied(() -> request.verify(approved("clock",480100),100));
        denied(() -> request.verify(approved("clock",330101),100));
        System.out.println("PASS: "+checks+" cloud transport and phone approval checks");
    }
}
