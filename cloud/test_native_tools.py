"""One-shot companion decisions using an isolated store and simulated devices."""
import base64, json, unittest
from unittest.mock import patch
import mind, native_tools, notebook, test_life, test_parallel, service

IMAGE=base64.b64encode(b"\xff\xd8\xff"+b'illustrative-test-payload'+b"\xff\xd9").decode()

class NativeTools(unittest.TestCase):
    api=test_life.Fixture.api
    tearDown=test_life.Fixture.tearDown
    pending_call=test_parallel.Parallel.pending_call

    def setUp(self):
        test_life.Fixture.setUp(self)
        self.api("settings",patch={"phone":True})

    def chat(self,action=None,decision="execute",text="请打开手电筒",**extra):
        self.fake.next=dict(text="让我想想。",**extra)
        if decision is not None: self.fake.next["decision"]=decision
        if action is not None: self.fake.next["request"]=action
        return self.api("chat","device",nonce="one-shot-%04d"%len(self.fake.calls),text=text)

    def create(self,kind="flashlight",target="on",text="请打开手电筒"):
        item=self.chat(dict(kind=kind,target=target,text="只做这一件事"),text=text)["requests"][0]
        self.assertEqual((item["kind"],item["target"],item["status"],item["mode"]),(kind,target,"pending","task"))
        return item

    def approve(self,item):
        grant={k:item[k] for k in ("id","kind","target")}
        out=self.api("decision","device",decision="approve",**grant)
        self.assertEqual(out["requests"][0]["status"],"approved")
        self.assertNotIn("grant",out["requests"][0])
        self.assertNotIn(out["nativeGrant"],json.dumps(self.api("admin")))
        self.assertNotIn(out["nativeGrant"],json.dumps(self.api("sync","device")))
        return dict(**grant,success=True,grant=out["nativeGrant"],result="本机已确认结果")

    def submit(self,receipt):
        return self.api("native_result","device",**receipt)

    def test_no_intent_fallback_and_decline_wins(self):
        action=dict(kind="flashlight",target="on",text="开一下")
        for decision in ("decline","ask","later","no","",None,True):
            self.assertEqual(self.chat(action,decision)["requests"],[])
        for extra in ({"skip":True},{"_plain":True}):
            self.assertFalse(self.chat(action,**extra)["requests"])
        self.assertFalse(self.chat()["requests"])
        for change in ({"target":"on\n"},{"target":"night"},{"kind":"shell"},{"kind":[]},{"url":"dummy"}):
            self.assertFalse(self.chat({**action,**change})["requests"])
        self.assertIn("flashlight",self.fake.calls[-1])
        self.assertIn("推迟",self.fake.calls[-1])
        self.api("settings",patch={"phone":False})
        self.assertFalse(self.chat(action)["requests"])
        self.assertNotIn("flashlight",self.fake.calls[-1])

    def test_rejection_and_context_never_escalate(self):
        item=self.create("flashlight","on","我在看视频，播放音乐时帮我开灯")
        self.assertTrue(item["native"])
        self.fake.next=dict(text="那就算了。",decision="execute",request=dict(kind="screen_task",target="相机",text="改成看屏"))
        out=self.api("decision","device",id=item["id"],decision="reject")
        self.assertEqual([r["status"] for r in out["requests"]],["rejected"])
        old=self.chat(dict(kind="open_app",target="bilibili",text="打开应用"),None,"帮我播放贝斯视频")
        self.assertEqual(old["requests"][0]["kind"],"open_app")
        self.assertFalse(old["requests"][0]["playbackGoal"])

    def test_autonomous_phone_job_can_skip_or_select_specific_tool(self):
        self.api("settings",patch={"auto":True})
        with patch.object(service,"options",return_value=["phone"]):
            self.fake.next=dict(decision="later",kind="camera",target="look",text="下次吧")
            self.api("wake")
            self.assertFalse(self.svc.s["requests"])
            self.fake.next=dict(decision="execute",kind="battery",target="status",text="能看看电量吗")
            self.api("wake")
            r=self.svc.s["requests"][0]
            self.assertTrue(r["initiated"])
            self.assertEqual((r["kind"],r["status"]),("battery","pending"))
            self.assertIn("notifications",self.fake.calls[-1])

    def test_all_one_shot_targets_round_trip(self):
        for kind,options in native_tools.TOOLS.items():
            for target in options:
                with self.subTest(kind=kind,target=target):
                    item=self.create(kind,target)
                    receipt=self.approve(item)
                    if target=="look": receipt.update(image=IMAGE)
                    self.fake.next={"text":"我看到了。"}
                    out=self.submit(receipt)
                    self.assertEqual(out["requests"][0]["status"],"done")
                    self.assertEqual(out["activities"][0]["nativeKind"],kind)
                    self.assertNotIn(IMAGE,json.dumps(out))
                    with self.assertRaises(mind.Fault): self.submit(receipt)
        self.assertEqual(sum(map(len,native_tools.TOOLS.values())),16)

    def test_wrong_device_scope_replay_and_cancel(self):
        item=self.create("camera","photo")
        rid=item["id"]
        with self.assertRaises(mind.Fault): self.api("decision",id=rid,decision="approve")
        with self.assertRaises(mind.Fault): self.api("decision","device",id=rid,decision="approve",kind="camera",target="look")
        with self.assertRaises(mind.Fault): self.api("screen_start","device",requestId=rid,approve=True)
        with self.assertRaises(mind.Fault): self.api("screen_start","device",goal="扩大申请")
        receipt=self.approve(item)
        for data in ({"image":IMAGE},{"target":"look"},{"id":"123"},{"grant":""},{"success":"true"},{"kind":"flashlight"}):
            with self.assertRaises(mind.Fault): self.submit({**receipt,**data})
        with self.assertRaises(mind.Fault): self.api("native_result",**receipt)
        with self.assertRaises(mind.Fault): self.api("decision","device",id=rid,decision="done",result="假结果")
        out=self.submit({**receipt,"success":False,"result":"用户取消拍摄"})
        self.assertEqual(out["requests"][0]["status"],"failed")
        self.assertEqual(len(self.fake.calls),1)

    def test_visual_no_images_in_storage_and_no_tool_chain(self):
        receipt=self.approve(self.create("camera","look"))
        for bad in (None,"data:image/jpeg;base64,"+IMAGE,"/9j/",123,"a"*960001):
            with self.assertRaises(mind.Fault): self.submit(dict(receipt,image=bad))
        self.fake.next=dict(text="花开了。",decision="execute",request=dict(kind="flashlight",target="on",text="照亮"))
        out=self.submit(dict(receipt,image=IMAGE))
        self.assertEqual(len(out["requests"]),1)
        self.assertEqual(out["messages"][-1]["text"],"花开了。")
        self.assertEqual(self.fake.model_calls[-1][2],[dict(mime="image/jpeg",data=IMAGE)])
        self.assertNotIn(IMAGE,json.dumps(self.store.read("life")))
        self.assertNotIn(receipt["grant"],json.dumps(self.store.read("life")))

    def test_voice_transcript_is_not_duplicated(self):
        receipt=self.approve(self.create("voice","listen"))
        receipt["result"]="这句临时语音不进摘要"
        self.fake.next={"text":"好的。"}
        self.submit(receipt)
        self.assertIn(receipt["result"],self.fake.calls[-1])
        self.assertNotIn(receipt["result"],json.dumps(self.store.read("life"),ensure_ascii=False))
        self.assertIsNone(self.fake.model_calls[-1][2])

    def test_expiry_pause_and_revoke(self):
        for op in ("expiry","revoke","pause"):
            receipt=self.approve(self.create())
            if op=="expiry": self.clock+=6*60000
            if op=="revoke": self.api("decision","device",id=receipt["id"],decision="revoke")
            if op=="pause": self.api("pause",paused=True)
            with self.assertRaises(mind.Fault): self.submit(receipt)
            self.assertNotIn("grant",self.svc.s["requests"][0])

    def test_pending_visual_cannot_be_replayed_after_change(self):
        receipt=self.approve(self.create("camera","look"))
        receipt["image"]=IMAGE
        done=self.pending_call(lambda:self.submit(receipt))
        with self.assertRaises(mind.Fault): self.submit(receipt)
        self.assertNotIn(receipt["grant"],json.dumps(self.store.read("life")))
        self.api("settings",patch={"phone":True})
        self.assertIsInstance(done(),mind.Fault)
        with self.assertRaises(mind.Fault): self.submit(receipt)
        self.assertEqual(len(self.fake.calls),2)
        self.assertEqual(self.svc.s["requests"][0]["status"],"revoked")

    def test_late_reply_after_revoke_is_dropped(self):
        receipt=self.approve(self.create("camera","look"))
        self.fake.next={"text":"迟到的照片回复"}
        done=self.pending_call(lambda:self.submit(dict(receipt,image=IMAGE)))
        self.api("decision","device",id=receipt["id"],decision="revoke")
        self.assertIsInstance(done(),mind.Fault)
        self.assertNotIn("迟到的照片回复",json.dumps(self.svc.s,ensure_ascii=False))

    def test_budget_and_provider_failure_never_claim_success(self):
        for quota in (False,True):
            receipt=self.approve(self.create("camera","look"))
            if quota: self.svc.s["usage"]["cost"]=10**6
            else: self.fake.failed=True
            out=self.submit(dict(receipt,image=IMAGE))
            self.fake.failed=False
            self.assertEqual(out["requests"][0]["status"],"failed")
            self.assertTrue(out["notice"])
            with self.assertRaises(mind.Fault): self.submit(dict(receipt,image=IMAGE))

    def test_direct_results_visible_in_next_turn_and_removed_together(self):
        receipt=self.approve(self.create("battery","status"))
        result=self.submit(dict(receipt,result="电量为 82%"))
        self.chat(text="刚才多少电？")
        self.assertIn("电量为 82%",self.fake.calls[-1])
        self.api("delete",group="activities",id=result["activities"][0]["id"])
        self.assertNotIn("电量为 82%",json.dumps(self.svc.s,ensure_ascii=False))
        receipt=self.approve(self.create("location","approximate"))
        self.submit(dict(receipt,result="这是一座虚构城市"))
        self.api("delete",group="requests",id=receipt["id"])
        self.assertNotIn("这是一座虚构城市",json.dumps(self.svc.s,ensure_ascii=False))

if __name__=="__main__": unittest.main()
