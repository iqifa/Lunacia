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
import javax.net.ssl.HttpsURLConnection;

/** Offline protocol and consent checks. Launch this test in an isolated JVM. */
public final class StudyRemoteTest {
    private static final String ORIGIN = "https://test.invalid:9443";
    private static final String TOKEN = "offline.test-token_1234567890~testing";
    private static final String PRIVATE = "private-service-error";
    private static int code = 200, checks, calls;
    private static String reply = "{\"ok\":true,\"messages\":[],\"notice\":\"已连接\"}";
    private static Mock last;

    private static final class Mock extends HttpsURLConnection {
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean closed;
        Mock(URL url) { super(url); calls++; }
        @Override public int getResponseCode() { return code; }
        @Override public OutputStream getOutputStream() { return bytes; }
        @Override public InputStream getInputStream() {
            if (code != 200) throw new AssertionError("Error body must be ignored");
            return new ByteArrayInputStream(reply.getBytes(StandardCharsets.UTF_8));
        }
        @Override public void disconnect() { closed = true; }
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
    public static void main(String[] args) throws Exception {
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            @Override protected URLConnection openConnection(URL url) {
                if (!url.toString().equals(ORIGIN+"/api")) throw new AssertionError("Wrong request destination");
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

        for (String app : new String[]{"wechat","bilibili","browser","clock","maps"})
            check(read(snapshot("open_app",app,"pending",200)).target.equals(app));
        check(read(snapshot("web_search","月球 2026","pending",200)).description.contains("月球"));
        check(read(snapshot("alarms","clock","pending",200)).description.contains("闹钟"));
        for (String status : new String[]{"approved","done","rejected","expired","revoked"})
            denied(() -> read(snapshot("open_app","maps",status,200)));
        denied(() -> read(snapshot("open_app","maps","pending",99)));
        denied(() -> read(snapshot("open_app","com.tencent.mm","pending",200)));
        denied(() -> read(snapshot("send","wechat","pending",200)));
        denied(() -> read(snapshot("web_search","https://test.invalid/path","pending",200)));
        denied(() -> read(snapshot("web_search","intent:doAnything","pending",200)));
        denied(() -> read(snapshot("web_search","test\u202emalicious","pending",200)));
        PhoneAction request = read(snapshot("open_app","clock","pending",200));
        request.verify(approved("clock",60100),100,1);
        denied(() -> request.verify(approved("browser",60100),100,1));
        denied(() -> request.verify(approved("clock",300100),100,1));
        denied(() -> request.verify(approved("clock",60100),100,11));
        System.out.println("PASS: "+checks+" cloud transport and phone approval checks");
    }
}
