"""Offline device fixtures. Never read a deployment config, recording or account."""
import base64, io, json, threading, unittest, wave
from unittest.mock import patch
import gateway, notebook, test_life
from mind import Fault

APP="tv.danmaku.bili"
IMAGE={"mime":"image/jpeg","data":"ZmFrZS1mcmFtZQ=="}
NEXT={"mime":"image/jpeg","data":"bmV4dC1mcmFtZQ=="}
SCOPE=dict(mode="task",apps=[APP],minutes=5,audio=False)
PCM=base64.b64encode(b"\x83\x06"*16000).decode()
ACT=lambda kind,**kw:dict(decision="act",action=dict(type=kind,**kw))
DONE=dict(decision="done",summary="已经在播放",reply="听到了")

class ScopedPhone(unittest.TestCase):
    setUp=test_life.Fixture.setUp
    tearDown=test_life.Fixture.tearDown
    def api(self,op,**data):
        return self.svc.handle(dict(op=op,**data),"device")
    def enable(self):
        self.svc.handle(dict(op="settings",patch={"phone":True}),"admin")
    def start(self,goal="播放视频",scope=SCOPE):
        self.enable()
        self.sid=self.api("screen_start",scope=scope,goal=goal)["sessionId"]
    def step(self,decision,**kw):
        self.fake.next=decision
        fields=dict(sessionId=self.sid,pkg=APP,round=self.svc.s["screen"]["round"]+1,image=NEXT)
        fields.update(kw)
        return self.api("screen_step",**fields)

    def test_grant_rejects_unscoped_or_wider(self):
        self.enable()
        self.fake.next=dict(text="我可以借用吗",request=dict(kind="screen_task",target="bilibili",text="搜索贝斯"))
        self.api("chat",text="帮我播放贝斯视频",nonce="play-scope-1")
        r=self.svc.s["requests"][0]
        self.assertTrue(r["playbackGoal"])
        self.assertEqual((r["kind"],r["mode"]),("screen_task","task"))
        for change in (dict(apps=[]),dict(apps=[APP,APP]),dict(apps=["com.android.settings"]),dict(apps=["cn.qingyan.chat"]),
                       dict(apps=["a.a","b.b","c.c","d.d"]),dict(minutes=16),dict(minutes=True),dict(mode="explore"),
                       dict(audio=True),dict(dedicatedModel=True),None):
            with self.assertRaises(Fault):
                self.api("screen_start",requestId=r["id"],approve=True,scope=dict(SCOPE,**change) if change else None)
            self.assertEqual(r["status"],"pending")
        out=self.api("screen_start",requestId=r["id"],approve=True,scope=SCOPE)
        self.assertEqual(out["screen"]["maxDurationMs"],300000)
        self.assertTrue(out["screen"]["playbackGoal"])
        self.assertEqual(out["screen"]["scope"],dict(SCOPE,dedicatedModel=False))
        self.assertTrue(self.api("screen_lease",sessionId=out["sessionId"])["active"])

    def test_no_upload_from_foreign_app_or_replayed_frame(self):
        self.start()
        for args in ({"round":0},{"round":False},{"pkg":"com.other.app"},
                     {"observation":dict(firstImage=IMAGE,ms=2000)}):
            with self.assertRaises(Fault): self.step(DONE,**args)
        self.assertFalse(self.fake.model_calls)
        self.step(ACT("observe"))
        with self.assertRaises(Fault): self.step(DONE,round=1)
        for change in (dict(ms=20001),dict(ms=False),dict(audioPcm=PCM),dict(firstImage=None)):
            with self.assertRaises(Fault): self.step(DONE,observation=dict(dict(firstImage=IMAGE,ms=1000),**change))
        self.assertEqual(len(self.fake.model_calls),1)
        for act in (ACT("home"),ACT("open_app",target="com.android.settings"),ACT("open_app",target="哔哩哔哩")):
            with self.assertRaises(Fault): self.step(act)
        self.assertEqual(self.svc.s["screen"]["round"],1)

    def test_search_page_cannot_become_playback(self):
        self.start()
        for n,kind in enumerate(("wait","observe")):
            out=self.step(DONE,nodes=["搜索结果","贝斯教学"],playback="active_audio")
            self.assertEqual(out["action"]["type"],kind)
            self.assertEqual(out["reply"],"")
        out=self.step(DONE,observation=dict(firstImage=IMAGE,ms=5000))
        self.assertEqual(out["screen"]["outcome"],"incomplete")
        self.assertFalse(self.svc.s["memories"])
        self.assertNotIn("听到了",str(self.store.read("life")))
        self.assertEqual(self.fake.model_calls[-1][2],[IMAGE,NEXT])

    def test_verified_playback_and_action_recheck(self):
        self.start()
        self.step(ACT("search",text="贝斯",target=1))
        self.step(ACT("click",target=2),actionVerified=True)
        self.step(ACT("observe"),actionVerified=True)
        out=self.step(dict(decision="done",summary="进度已前进"),playback="advancing",
                      observation=dict(firstImage=IMAGE,ms=4900))
        self.assertEqual(out["screen"]["outcome"],"completed")
        self.assertEqual(out["screen"]["playbackApp"],APP)
        self.assertNotIn(NEXT["data"],str(self.store.read("life")))
        self.start("搜索")
        self.step(ACT("click",target=1))
        out=self.step(dict(decision="done",summary="已搜索"),actionVerified=False)
        self.assertEqual(out["decision"],"act")
        out=self.step(ACT("click",target=1),actionVerified=False,stalled=True)
        self.assertEqual(out["decision"],"ask")
        out=self.step(dict(decision="done",incomplete=True,summary="没有找到"),userReply="先停")
        self.assertEqual(out["screen"]["outcome"],"incomplete")

    def test_audio_claim_and_visual_summary_require_observations(self):
        self.start("听听这段贝斯的音色")
        result=self.step(DONE,playback="pause_control")
        self.assertEqual(result["screen"]["outcome"],"incomplete")
        self.assertNotIn("听到了",str(self.svc.s))
        self.assertEqual(result["activities"][0]["audioClips"],0)
        self.start("请描述这段视频里画面的变化")
        result=self.step(dict(decision="done",summary="视频正在播放"),playback="pause_control")
        self.assertEqual(result["action"]["type"],"observe")
        result=self.step(dict(decision="done",summary="画面从白天变为夜晚"),playback="advancing",
                         observation=dict(firstImage=IMAGE,ms=5200))
        self.assertEqual(result["activities"][0]["observations"],1)
        self.assertEqual(result["activities"][0]["playbackEvidence"],"advancing")
        self.assertEqual(result["screen"]["outcome"],"completed")

    def test_free_explore_constrained_then_expired(self):
        self.enable()
        r=notebook.phone_request(self.svc.s,dict(kind="screen_task",target="bilibili",text="想逛逛"),self.clock)
        self.assertEqual((r["mode"],r["kind"]),("explore","screen_task"))
        with self.assertRaises(Fault): self.api("screen_start",scope=SCOPE,requestId=r["id"],approve=True)
        out=self.api("screen_start",requestId=r["id"],approve=True,
                     scope=dict(SCOPE,mode="explore",minutes=15,apps=[APP,"org.example.player"]))
        self.sid=out["sessionId"]
        self.assertEqual(out["screen"]["maxRounds"],60)
        self.step(ACT("open_app",target="org.example.player"))
        self.assertIn("自由探索",self.fake.calls[-1])
        self.clock+=900001
        status=self.api("screen_lease",sessionId=self.sid)
        self.assertFalse(status["active"])
        self.assertEqual(status["remainingMs"],0)
        self.assertEqual(self.step(DONE)["decision"],"done")
        self.assertFalse(self.svc.s["memories"])

    def test_chat_preempts_screen(self):
        self.start()
        result=[]
        entered,release=threading.Event(),threading.Event()
        def ask(msg,*args,**kwargs):
            if "连续观察" in msg or "观察间隔毫秒" in msg:
                entered.set()
                release.wait(4)
                return ACT("click",target=7),.02
            return dict(text="已停下"),.02
        with patch.object(self.fake,"ask",side_effect=ask):
            thread=threading.Thread(target=lambda:result.append(self.step(DONE)))
            thread.start()
            try:
                self.assertTrue(entered.wait(2))
                self.api("chat",text="停止操控手机",nonce="stop-now-123")
                self.assertFalse(self.api("screen_lease",sessionId=self.sid)["active"])
            finally:
                release.set()
                thread.join(3)
        self.assertEqual(result[0]["decision"],"done")
        self.assertIsNone(result[0]["action"])

    def test_audio_adapter_explicit_budget_and_no_retention(self):
        self.enable()
        gw=gateway.Gateway(dict(AV_MODEL_ID="gemini-offline",AV_MODEL_KEY="fixture",AV_CNY_PER_CALL=.05))
        gw.ready=True
        self.svc.api=gw
        scope=dict(SCOPE,audio=True,dedicatedModel=True)
        for bad in (SCOPE,dict(scope,apps=[APP,"org.other.app"])):
            with self.assertRaises(Fault): self.api("screen_start",scope=bad)
        self.sid=self.api("screen_start",scope=scope,goal="听音乐")["sessionId"]
        def answer(decision):
            return {"candidates":[{"content":{"parts":[{"thought":True,"text":"discard"},{"text":json.dumps(decision)}]}}]}
        with patch.object(gateway,"fetch",side_effect=[answer(ACT("observe")),answer(DONE)]) as mock:
            self.step(DONE)
            clip=dict(firstImage=IMAGE,ms=1250)
            for raw in (None,"@@",base64.b64encode(bytes(32000)).decode(),PCM*8):
                with self.assertRaises(Fault):
                    self.step(DONE,playback="active_audio",observation=dict(clip,audioPcm=raw))
            out=self.step(DONE,playback="active_audio",observation=dict(clip,audioPcm=PCM))
            self.assertEqual(mock.call_count,2)
            self.assertEqual(out["activities"][0]["audioClips"],1)
            self.assertEqual(out["screen"]["outcome"],"completed")
            url,headers,payload=mock.call_args.args
            self.assertIn("gemini-offline:generateContent",url)
            self.assertNotIn("fixture",url)
            parts=payload["contents"][0]["parts"]
            self.assertEqual([part["inlineData"]["mimeType"] for part in parts[1:]],["image/jpeg","image/jpeg","audio/wav"])
            with wave.open(io.BytesIO(base64.b64decode(parts[3]["inlineData"]["data"]))) as wav:
                self.assertEqual((wav.getframerate(),wav.getnchannels(),wav.getnframes()),(16000,1,16000))
            self.assertAlmostEqual(self.svc.s["usage"]["cost"],.10)
            saved=str(self.store.read("life"))
            for sample in (PCM[:64],IMAGE["data"],NEXT["data"],"discard"): self.assertNotIn(sample,saved)

if __name__=="__main__": unittest.main()
