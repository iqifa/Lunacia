package cn.qingyan.chat;

import org.json.JSONArray;
import org.json.JSONObject;

/** Device-view fixtures mirror cloud/service.py screen_view and cloud/screen.py start. */
public final class PhoneActionTest {
    private static final String ID = "a22140cfbbfdba39";
    private static final String SESSION = "3a6fd32f0642554b8759fdaeee1ce350";
    private static final long NOW = 1_800_000_000_000L;
    private static int checks;

    private static void check(boolean pass) {
        if (!pass) throw new AssertionError("Phone approval check " + (checks+1));
        checks++;
    }

    private static JSONObject request(String kind, String target, String status) {
        return new JSONObject().put("id",ID).put("kind",kind).put("status",status)
                .put("target",target).put("text","看看今天的天气").put("reason","看看今天的天气")
                .put("at",NOW-500).put("expires",NOW+480_000);
    }

    private static JSONObject view(JSONObject request) {
        return new JSONObject().put("ok",true).put("requests",new JSONArray().put(request));
    }

    private static JSONObject started() {
        JSONObject row = request("screen_task","","approved");
        JSONObject screen = new JSONObject().put("requestId",ID).put("sessionId",SESSION)
                .put("goal",row.getString("text")).put("target","").put("round",0)
                .put("status","running").put("maxRounds",30).put("maxDurationMs",480000);
        return view(row).put("sessionId",SESSION).put("screen",screen);
    }

    private static void denied(PhoneAction action, JSONObject data) throws Exception {
        try { action.verifyScreen(data,NOW,NOW+100); }
        catch (StudyRemote.Problem expected) { checks++; return; }
        throw new AssertionError("Invalid screen approval accepted");
    }

    public static void main(String[] args) throws Exception {
        PhoneAction task = PhoneAction.read(view(request("screen_task","","pending")),ID,"pending",NOW);
        JSONObject cmd = task.approve();
        check(cmd.length()==3 && "screen_start".equals(cmd.getString("op"))
                && ID.equals(cmd.getString("requestId")) && Boolean.TRUE.equals(cmd.get("approve")));
        check(SESSION.equals(task.verifyScreen(started(),NOW,NOW+100).getString("sessionId")));
        for (String field : new String[]{"sessionId","requestId","goal","target","status","round"}) {
            JSONObject state = started();
            state.getJSONObject("screen").put(field,"changed");
            denied(task,state);
        }
        denied(task,started().put("sessionId",""));
        denied(task,started().put("screen",JSONObject.NULL));
        for (String field : new String[]{"kind","target","status","reason","id","at","expires"}) {
            JSONObject state = started();
            state.getJSONArray("requests").getJSONObject(0).put(field,"changed");
            denied(task,state);
        }
        JSONObject expired = started();
        expired.getJSONArray("requests").getJSONObject(0).put("expires",NOW+100);
        denied(task,expired);
        JSONObject replaced = started();
        replaced.getJSONArray("requests").getJSONObject(0).put("at",NOW-1);
        denied(task,replaced);
        JSONObject extended = started();
        extended.getJSONArray("requests").getJSONObject(0).put("expires",NOW+600_000);
        denied(task,extended);
        JSONObject duplicate = started();
        duplicate.getJSONArray("requests").put(request("screen_task","","approved"));
        denied(task,duplicate);
        for (String kind : new String[]{"alarms","open_app","web_search"}) {
            JSONObject row = request(kind,"clock","pending");
            JSONObject approval = PhoneAction.read(view(row),ID,"pending",NOW).approve();
            check(approval.length()==3 && "decision".equals(approval.getString("op"))
                    && ID.equals(approval.getString("id")) && "approve".equals(approval.getString("decision")));
        }
        for (String pair:new String[]{"flashlight on","flashlight off","camera look","camera open","camera photo",
                "volume up","volume down","battery status","media play","media pause","media next","media previous",
                "media status","voice listen","location approximate","notifications summary"}) {
            String[] parts=pair.split(" ");
            JSONObject nativeRow=request(parts[0],parts[1],"pending").put("native",true);
            PhoneAction pending=PhoneAction.read(view(nativeRow),ID,"pending",NOW);
            JSONObject grant=pending.approve();
            check(grant.length()==5 && grant.getString("kind").equals(parts[0]) &&
                    grant.getString("target").equals(parts[1]) && grant.getString("op").equals("decision"));
            nativeRow.put("status","approved").put("expires",NOW+300_000L);
            pending.verify(PhoneAction.read(view(nativeRow),ID,"approved",NOW),NOW);
            nativeRow.put("target","invalid");
            try { PhoneAction.read(view(nativeRow),ID,"approved",NOW);throw new AssertionError("Invalid target"); }
            catch (StudyRemote.Problem expected) { checks++; }
        }
        JSONObject camera=request("camera","photo","pending").put("native",true);
        PhoneAction local=PhoneAction.read(view(camera),ID,"pending",NOW);
        camera.put("target","look").put("status","approved").put("expires",NOW+300_000);
        try { local.verify(PhoneAction.read(view(camera),ID,"approved",NOW),NOW);throw new AssertionError("Widened grant"); }
        catch (StudyRemote.Problem expected) { checks++; }
        System.out.println("PASS: "+checks+" cloud approval and session checks");
    }
}
