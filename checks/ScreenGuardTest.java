package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;

/** Offline checks for device turn ordering, technical limits and the v3 screen wire format. */
public final class ScreenGuardTest {
    private static final String SID = "session";
    private static final long START = 4_000_000_000L;
    private static int checks;

    private static void expect(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static JSONObject response(int round, String decision, String kind) throws Exception {
        JSONObject screen = new JSONObject().put("sessionId",SID).put("round",round)
                .put("status","done".equals(decision) ? "done" : "running");
        return new JSONObject().put("sessionId",SID).put("screen",screen)
                .put("decision",decision).put("caption","继续？").put("confirm_kind",kind)
                .put("action","act".equals(decision) ? new JSONObject().put("type","wait") : JSONObject.NULL);
    }

    private static JSONObject step(ScreenGuard guard) throws Exception {
        expect(guard.beginRound(START),"new turn");
        expect(!guard.beginRound(START),"one in flight");
        return guard.step("jpeg","com.example.app","应用",new JSONArray()
                .put(new JSONObject().put("type","edit").put("text","密码与支付")),
                new JSONObject().put("width",1080),"打开成功");
    }

    private static void limits() throws Exception {
        ScreenGuard guard = new ScreenGuard(SID,START);
        long end = START + 480_000L;
        expect(guard.expired(START-1) && !guard.beginRound(START-1),"clock rollback");
        expect(!guard.expired(START) && !guard.expired(end-1),"eight minutes");
        expect(guard.beginRound(end-1),"last valid millisecond");
        expect(!guard.accept(response(1,"act",""),end),"late response");
        expect(guard.expired(end) && guard.expired(Long.MAX_VALUE),"deadline");
        for (String last : new String[]{"done","act"}) {
            guard = new ScreenGuard(SID,START);
            for (int i=1; i<=30; ++i) {
                expect(guard.beginRound(START+i) && guard.round()==i,"frame " + i);
                boolean ok = guard.accept(response(i,i<30 ? "act" : last,""),START+i);
                expect(ok == (i<30 || "done".equals(last)),"round " + i);
            }
            expect(!guard.beginRound(START+100),"no round 31");
        }
    }

    private static void prompts() throws Exception {
        ScreenGuard guard = new ScreenGuard(SID,START);
        JSONObject body = step(guard);
        expect("screen_step".equals(body.getString("op")) && SID.equals(body.getString("sessionId")),"session");
        expect("image/jpeg".equals(body.getJSONObject("image").getString("mime"))
                && "jpeg".equals(body.getJSONObject("image").getString("data")),"image");
        expect("com.example.app".equals(body.getString("pkg")) && "应用".equals(body.getString("appLabel"))
                && body.getJSONObject("screen").getInt("width")==1080,"window");
        expect("密码与支付".equals(body.getJSONArray("nodes").getJSONObject(0).getString("text"))
                && "打开成功".equals(body.getString("lastActionResult")),"node and last result");
        expect(!body.has("confirmed") && !body.has("userReply"),"no unsolicited answer");
        expect(guard.accept(response(1,"ask",""),START),"ask");
        expect(!guard.beginRound(START) && !guard.answer("",true),"blocked on ask");
        expect(guard.answer("",null),"continue");
        expect("继续".equals(step(guard).getString("userReply")),"non-empty continue");
        expect(guard.accept(response(2,"ask",""),START) && guard.answer("第一条",null),"text reply");
        expect("第一条".equals(step(guard).getString("userReply")),"reply on wire");
        expect(guard.accept(response(3,"confirm","send_message"),START),"confirm message");
        expect(!guard.beginRound(START) && !guard.answer("好",null),"blocked on choice");
        expect(guard.answer("只看不发",false) && !guard.answer("",true),"decline once");
        body = step(guard);
        expect(Boolean.FALSE.equals(body.get("confirmed")) && "只看不发".equals(body.getString("userReply")),
                "refusal resumes session");
        expect(guard.accept(response(4,"act",""),START),"alternative after refusal");
        body = step(guard);
        expect(!body.has("confirmed") && !body.has("userReply"),"decline consumed");
        expect(guard.accept(response(5,"confirm","payment"),START) && guard.answer("",true),"payment");
        body = step(guard);
        expect(Boolean.TRUE.equals(body.get("confirmed")) && !body.has("userReply"),"optional comment");
        expect(guard.accept(response(6,"act","payment"),START),"confirmed act");
        expect(!step(guard).has("confirmed") && !guard.accept(response(7,"act","payment"),START),
                "single-use confirmation");
    }

    private static void invalidResponses() throws Exception {
        for (JSONObject bad : new JSONObject[]{response(2,"act",""),response(1,"act","send_message"),
                response(1,"act","").put("sessionId","other"),response(1,"confirm","other"),
                response(1,"ask","").put("caption",""),response(1,"unknown","")}) {
            ScreenGuard guard = new ScreenGuard(SID,START);
            expect(guard.beginRound(START) && !guard.accept(bad,START),"reject invalid turn");
        }
        ScreenGuard guard = new ScreenGuard(SID,START);
        expect(guard.beginRound(START) && guard.accept(response(0,"done",""),START)
                && !guard.beginRound(START),"remote stop while waiting");
        for (boolean yes : new boolean[]{true,false}) {
            guard = new ScreenGuard(SID,START);
            expect(guard.beginRound(START) && guard.accept(response(1,"confirm","payment"),START)
                    && guard.answer("",yes) && guard.beginRound(START),"payment decision");
            expect(!guard.accept(response(2,"act",yes ? "send_message" : "payment"),START),
                    "no switched or refused confirmation");
        }
    }

    private static void actions() throws Exception {
        for (String type : new String[]{"open_app","click","tap","input","scroll_forward","scroll_backward",
                "back","home","wait"}) {
            JSONObject raw = new JSONObject().put("type",type);
            if ("open_app".equals(type)) raw.put("target","微信");
            if ("tap".equals(type)) raw.put("x",520).put("y",1200);
            if ("click".equals(type)) raw.put("target","3");
            if ("input".equals(type)) raw.put("nodeId",2).put("text","天气");
            ScreenGuard.Action action = new ScreenGuard.Action(raw);
            expect(type.equals(action.type),"valid " + type);
            if ("open_app".equals(type)) expect("微信".equals(action.text),"app target");
            if ("tap".equals(type)) expect(action.x==520 && action.y==1200,"pixel coordinates");
            if ("click".equals(type)) expect(action.target==3,"node target");
            if ("input".equals(type)) expect(action.target==2 && "天气".equals(action.text),"input text");
        }
        for (String raw : new String[]{"{\"type\":\"shell\"}","{\"type\":\"click\"}","{\"type\":\"input\"}",
                "{\"type\":\"open_app\"}","{\"type\":\"tap\",\"x\":3}","{\"type\":\"tap\",\"x\":1,\"y\":-2}"}) {
            try {
                new ScreenGuard.Action(new JSONObject(raw));
                throw new AssertionError(raw);
            } catch (IllegalArgumentException expected) { checks++; }
        }
    }

    public static void main(String[] args) throws Exception {
        limits();
        prompts();
        invalidResponses();
        actions();
        System.out.println("PASS: " + checks + " offline screen guard checks");
    }
}
