package cn.qingyan.chat;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ScopedSessionTest {
    private static int count;
    private static final String APP="tv.danmaku.bili",ID="12345678123456781234567812345678";
    interface Work { void run() throws Exception; }
    private static void expect(boolean ok,String reason) {
        if (!ok) throw new AssertionError(reason);
        count++;
    }
    private static void reject(Work test) {
        try { test.run(); throw new AssertionError("unexpected acceptance"); }
        catch (Exception good) { count++; }
    }
    private static JSONObject read(String data,StringBuilder dest,int max) throws Exception {
        ByteArrayInputStream input=new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8)) {
            @Override public synchronized int read(byte[] b,int i,int n) { return super.read(b,i,Math.min(max,n)); }
        };
        return new StudyRemote().readChat(input,"private-token",dest::append);
    }
    static void streams() throws Exception {
        String content="{\"started\":true}\n{\"delta\":\"开\"}\n{\"ping\":true}\n{\"delta\":\"始 🌈\"}\n";
        String done="{\"done\":true,\"data\":{\"ok\":true,\"seq\":25}}\n";
        for (int size:new int[]{1,2,3,7,51,8192}) {
            StringBuilder text=new StringBuilder();
            expect(read(content+done,text,size).getInt("seq")==25,"require receipt");
            expect("开始 🌈".contentEquals(text),"UTF-8 split");
        }
        for (String bad:new String[]{content,content+done.trim(),"{\"thought\":\"hidden\"}\n"+done,
                "{\"delta\":\"private-token\"}\n"+done,"{\"done\":true,\"error\":true,\"status\":429}\n",
                "{\"done\":true,\"data\":{\"ok\":false}}\n"}) reject(()->read(bad,new StringBuilder(),3));
    }
    static void grant() throws Exception {
        List<String> apps=new ArrayList<>(Arrays.asList(APP));
        PhoneGrant grant=new PhoneGrant("explore",apps,15,true,true);
        apps.add("foreign.app");
        expect(!grant.apps.contains("foreign.app"),"immutable snapshot");
        reject(()->grant.apps.add("foreign.app"));
        for (String pkg:new String[]{"com.android.settings","com.android.systemui","cn.qingyan.chat.preview","",APP+"\n","com.*","android"})
            reject(()->new PhoneGrant("task",Arrays.asList(pkg),8,false,false));
        reject(()->new PhoneGrant("explore",apps,5,true,true));
        reject(()->new PhoneGrant("explore",Arrays.asList(APP),5,true,false));
        reject(()->new PhoneGrant("other",apps,5,false,true));
        reject(()->new PhoneGrant("task",Arrays.asList(APP,APP),5,false,true));
        reject(()->new PhoneGrant("task",apps,16,false,true));
        reject(()->new PhoneGrant("task",apps,0,false,true));
        JSONObject r=new JSONObject().put("mode","explore").put("id","request").put("kind","screen_task")
                .put("reason","看视频").put("target","哔哩哔哩").put("at",800L).put("status","pending").put("expires",9999999);
        JSONObject screen=new JSONObject().put("sessionId",ID).put("requestId","request").put("scope",grant.json())
                .put("round",0).put("maxRounds",60).put("status","running").put("maxDurationMs",900000)
                .put("startedAt",2000).put("goal","看视频").put("target","哔哩哔哩");
        JSONObject data=new JSONObject().put("sessionId",ID).put("screen",screen).put("requests",new JSONArray().put(r));
        PhoneAction action=PhoneAction.read(data,"request","pending",1000);
        r.put("status","approved").put("expires",902000);
        expect(action.verifyScreen(data,2000,2100,grant)==screen,"scope receipt");
        for (JSONObject replacement:new JSONObject[]{grant.json().put("mode","task"),grant.json().put("audio",false),
                grant.json().put("apps",new JSONArray(apps)),grant.json().put("minutes",14),grant.json().put("dedicatedModel",false)}) {
            screen.put("scope",replacement);
            reject(()->action.verifyScreen(data,2000,2100,grant));
        }
        screen.put("scope",grant.json());
        ScreenGuard guard=new ScreenGuard(ID,1000,grant,875000);
        expect(guard.limit==60 && !guard.expired(875999) && guard.expired(876000),"monotonic local expiry");
        expect(guard.beginRound(1100),"first round");
        reject(()->guard.step("image","foreign.app","test",new JSONArray(),new JSONObject(),""));
        expect(guard.step("image",APP,"test",new JSONArray(),new JSONObject(),"").getInt("round")==1,"round echoed");
        screen.put("round",1);
        data.put("decision","act").put("action",new JSONObject().put("type","wait"));
        expect(guard.accept(data,4100),"decision with same scope");
        expect(guard.beginRound(5000),"second");
        screen.put("round",2).getJSONObject("scope").put("mode","task");
        expect(!guard.accept(data,5100),"changed scope");
        reject(()->new ScreenGuard.Action(new JSONObject().put("type","search").put("target",1).put("text","go\nsend")));
        reject(()->new ScreenGuard.Action(new JSONObject().put("type","skill").put("name","send")));
    }
    static void evidence() {
        MediaEvidence before=new MediaEvidence(), after=new MediaEvidence();
        before.see("duration","03:30",false,false);
        before.see("title","暂停播放这件事",true,false);
        after.see("title","03:34",false,false);
        expect("".equals(after.proof(before,5000,false)) && !before.pause,"results are not playback");
        before.see("player_current_time","00:03 / 01:27",false,false);
        after.see("player_current_time","00:08 / 01:27",false,false);
        expect("advancing".equals(after.proof(before,5000,false)),"progress changed");
        after.see("player_current_time","01:24",false,false);
        expect(after.proof(before,5000,false).isEmpty(),"seek not progress");
        after.see("btn","暂停播放",true,false);
        expect("pause_control".equals(after.proof(null,0,false)),"pause control");
        byte[] sample=new byte[64000];
        expect(!MediaEvidence.audible(sample,sample.length),"blocked or silent");
        sample[0]=127;
        expect(!MediaEvidence.audible(sample,sample.length),"single spike");
        Arrays.fill(sample,(byte)1);
        expect(MediaEvidence.audible(sample,sample.length),"non-silent fixture");
        expect(!MediaEvidence.audible(sample,1000),"too short");
        for (String bad:new String[]{"删除","买单支付","发 送","个人密码","允许本次","Confirm","Send","转账","发布"})
            expect(MediaEvidence.sensitive(bad),bad);
        expect("play".equals(MediaEvidence.skill("播放","player_btn")),"known play");
        expect("search_box".equals(MediaEvidence.skill("搜索","search_entry")),"search role");
        expect(MediaEvidence.skill("播放","视频标题").isEmpty(),"no content in skill id");
        expect(MediaEvidence.skill("播放并发送","play").isEmpty(),"no unsafe action");
    }

    public static void main(String[] args) throws Exception {
        streams(); grant(); evidence();
        System.out.println("Scoped phone and streaming: "+count+" checks passed");
    }
}
