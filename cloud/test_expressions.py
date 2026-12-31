"""Portrait selection and timing using a local fake provider and encrypted test store."""
import json, unittest
import mind, service, test_life, test_native_tools, test_result_chat


class Expressions(unittest.TestCase):
    setUp=test_native_tools.NativeTools.setUp
    tearDown=test_life.Fixture.tearDown
    api=test_life.Fixture.api
    cfg=test_life.Fixture.cfg
    run_kind=test_life.Fixture.run_kind
    chat=test_native_tools.NativeTools.chat
    create=test_native_tools.NativeTools.create
    approve=test_native_tools.NativeTools.approve
    submit=test_native_tools.NativeTools.submit
    battery=test_result_chat.ResultChat.battery

    def check(self,state,key):
        self.assertEqual(state["expression"],key)
        self.assertEqual(state["messages"][-1]["expression"],key)
        self.assertNotIn("recentExpression",state)

    def test_all_expressions_round_trip_without_extra_calls(self):
        self.cfg(remember=False)
        for key,label in mind.EXPRESSIONS.items():
            self.clock+=1000
            before=len(self.fake.calls)
            out=self.chat(text="说说你自己吧",expression=key)
            self.check(out,key)
            self.assertEqual(out["mood"],label)
            self.assertNotIn("expression",out["messages"][-2])
            self.assertEqual(len(self.fake.calls),before+1)
            self.assertIn('"expression"',self.fake.calls[-1])
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        for state in (self.api("sync","device"),self.api("admin")):
            self.assertEqual([x["expression"] for x in state["messages"] if x["role"]=="assistant"],
                             list(mind.EXPRESSIONS))
            self.check(state,"excited")
        self.assertEqual(self.svc.s["usage"]["todayCalls"],0)

    def test_bad_metadata_does_not_inject_values_or_use_user_keywords(self):
        for bad in (None,[],{"uri":"fake-payload"},"fake-payload",False,"happy"+" "*100):
            self.check(self.chat(text="我很开心，你是不是生气了？",expression=bad,
                                 drive_delta={"curiosity":0}),"calm")
        self.assertNotIn("fake-payload",json.dumps(self.store.read("life")))
        self.check(self.chat(expression="委屈"),"hurt")

    def test_missing_selection_uses_new_affect_and_snapshot_is_immutable(self):
        for joy,energy,key in [(.35,0,"happy"),(-.35,.28,"angry"),(-.35,-.25,"hurt"),
                               (.35,.33,"excited"),(-.35,0,"thoughtful")]:
            self.svc.s["affect"].update(joy=0,energy=0)
            self.check(self.chat(text="说说看",affect_delta=dict(joy=joy,energy=energy)),key)
        self.api("drives",patch=dict(rest=90))
        out=self.api("sync","device")
        self.assertEqual(out["expression"],"sleepy")
        self.assertEqual(out["messages"][-1]["expression"],"thoughtful")

    def test_time_changes_idle_header_only_and_sends_invalidation_once(self):
        out=self.chat(text="记得之前那件事吗",expression="shy")
        self.clock+=mind.EXPRESSION_TTL-1
        self.svc.tick()
        self.check(self.api("sync","device"),"shy")
        self.clock+=1
        self.svc.tick()
        self.svc.tick()
        out2=self.api("sync","device")
        self.assertEqual(out2["expression"],"calm")
        self.assertEqual(out2["messages"],out["messages"])
        self.assertEqual([e["type"] for e in self.svc.events_since(out["seq"])],["state"])
        self.assertEqual(len(self.fake.calls),1)

    def test_replacing_deleting_and_replaying(self):
        first=self.chat(expression="angry")
        second=self.chat(expression="happy")
        same=self.api("chat","device",nonce=first["messages"][0]["nonce"],text="重试")
        self.check(same,"happy")
        self.assertEqual(first["messages"],same["messages"][:2])
        out=self.api("delete",group="messages",id=second["messages"][-1]["id"])
        self.assertEqual(out["expression"],"calm")
        self.assertEqual(out["messages"][1]["expression"],"angry")

    def test_each_bubble_changes_expression_only_on_delivery(self):
        first=self.chat(text="那只猫呢",expression="angry",more=[
            dict(text="它不是走丢了吧？",seconds=4,expression="hurt"),
            dict(text="好想抱抱它。",seconds=3),
            dict(text="我知道啦。",seconds=6,expression="happy")])
        self.check(first,"angry")
        self.assertNotIn("hurt",json.dumps(first))
        self.assertFalse(self.svc.follow_result())
        for seconds in (4,3):
            self.clock+=1000*seconds
            self.assertTrue(self.svc.follow_result())
            self.check(self.api("sync","device"),"hurt")
        self.chat(text="回到刚才的话题",expression="curious")
        self.clock+=6000
        self.assertFalse(self.svc.follow_result())
        out=self.api("sync","device")
        self.assertEqual([m["expression"] for m in out["messages"] if m["role"]=="assistant"],
                         ["angry","hurt","hurt","curious"])

    def test_observation_followup_and_delayed_decision(self):
        self.battery()
        self.fake.next=dict(send=True,text="先接上充电宝吧。",expression="thoughtful",
                            more=[dict(text="还要用导航吗？",seconds=2,expression="curious")],revisitMinutes=1)
        self.assertTrue(self.svc.follow_result())
        self.assertIn('"expression"',self.fake.calls[-1])
        self.check(self.api("sync","device"),"thoughtful")
        self.clock+=2000
        self.assertTrue(self.svc.follow_result())
        self.check(self.api("sync","device"),"curious")
        self.clock+=60000
        self.fake.next=dict(send=True,text="路上慢慢骑，到了再聊。",expression="happy")
        self.assertTrue(self.svc.follow_result())
        self.check(self.api("sync","device"),"happy")
        self.assertEqual(self.svc.s["usage"]["todayCalls"],2)

    def test_silent_or_rejected_followup_cannot_change_face(self):
        for answer in (dict(send=False,expression="angry"),
                       dict(send=True,text="我来打开",expression="angry",request={"kind":"camera"})):
            self.battery()
            before=self.api("sync","device")
            self.fake.next=answer
            self.assertFalse(self.svc.follow_result())
            after=self.api("sync","device")
            self.assertEqual(after["messages"],before["messages"])
            self.assertEqual(after["expression"],before["expression"])

    def test_contact_rejection_and_native_reply(self):
        self.cfg(auto=True,contact=True)
        self.fake.next=dict(text="今天的晚霞像橘子一样！",expression="excited")
        self.run_kind("contact")
        self.check(self.api("sync","device"),"excited")
        item=self.create()
        self.fake.next=dict(text="好吧，下次再试。",expression="calm")
        self.check(self.api("decision","device",id=item["id"],decision="reject"),"calm")
        receipt=self.approve(self.create("camera","look","我种的花开了"))
        self.fake.next=dict(text="开花啦。",expression="happy")
        self.check(self.submit(dict(receipt,image=test_native_tools.IMAGE)),"happy")
        self.assertIn('"expression"',self.fake.calls[-1])

    def test_screen_reply_and_old_messages(self):
        self.chat(expression="shy")
        old=self.svc.s
        old.pop("recentExpression")
        old["messages"][-1].pop("expression")
        self.store.save(old)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        item=self.create("screen_task","天气","看一下天气")
        session=self.api("screen_start","device",requestId=item["id"],approve=True)
        self.fake.next=dict(decision="done",summary="傍晚有雨",reply="傍晚要带伞哦。",expression="thoughtful")
        out=self.api("screen_step","device",sessionId=session["sessionId"],
                     image="data:image/jpeg;base64,"+test_native_tools.IMAGE)
        self.check(out,"thoughtful")
        self.assertNotIn("expression",out["messages"][1])


if __name__=="__main__": unittest.main()
