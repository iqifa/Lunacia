"""End-to-end memory contracts on temporary encrypted instances with synthetic conversations."""
import copy, random, unittest
from unittest.mock import patch
from datetime import datetime

import mind, notebook, memory_layers as layers, service, test_life, test_parallel

class MemoryLayers(unittest.TestCase):
    setUp=test_life.Fixture.setUp
    tearDown=test_life.Fixture.tearDown
    api=test_life.Fixture.api
    cfg=test_life.Fixture.cfg
    pending_call=test_parallel.Parallel.pending_call

    def chat(self,question,**fields):
        self.fake.next={"text":"好，我听着。",**fields}
        return self.api("chat","device",text=question,nonce="chat-layer-%03d"%len(self.fake.calls))

    def night(self,day=4,hour=23):
        self.clock=int(datetime(2026,6,day,hour,10,tzinfo=mind.ZONE).timestamp()*1000)
        self.svc.s["next"]=self.clock+mind.DAY

    def test_semantic_chat_and_spaced_recall(self):
        first=mind.remember(self.svc.s,"episode","以前一直想组一支乐队",self.clock-mind.DAY)
        unrelated=mind.remember(self.svc.s,"world","豆角适宜在春天播种",self.clock)
        self.assertFalse(mind.terms(first["text"])&mind.terms("今天终于找到鼓手了"))
        when=first["at"]
        self.chat("今天终于找到鼓手了",text="乐队终于凑齐了吗？",used=[1,2,3])
        self.assertIn("以前一直想组一支乐队",self.fake.calls[-1])
        self.assertNotIn(unrelated["text"],self.fake.calls[-1])
        self.assertEqual(first["recalls"],1)
        self.assertEqual(unrelated["recalls"],0)
        self.api("chat","device",text="今天终于找到鼓手了",nonce="chat-layer-000")
        self.chat("又找了一位鼓手",used=[1])
        self.api("admin")
        self.assertEqual((len(self.fake.calls),first["recalls"]),(2,1))
        self.clock+=7*mind.HOUR
        self.chat("鼓手到位了",used=[])
        self.assertEqual(first["recalls"],1)
        self.chat("鼓手到位了",text="组乐队的计划终于有进展。")
        self.assertEqual((first["recalls"],first["lastRecall"],first["at"]),(2,self.clock,when))
        self.assertEqual(self.store.read("life")["memories"][-1]["recalls"],2)

    def test_no_credit_for_failure_background_or_injected_reference(self):
        m=mind.remember(self.svc.s,"shared","想组一支乐队",self.clock)
        self.fake.failed=True
        with self.assertRaises(mind.Fault): self.chat("鼓手",used=[1])
        self.fake.failed=False
        self.chat("茶叶保质期",used=[1,True])
        self.chat("鼓手",used=[True,"1"])
        self.assertEqual(m["recalls"],0)
        self.fake.next={"text":"乐队可以排练了","used":[1]}
        with patch.object(self.store,"save",wraps=self.store.save) as save:
            # Discard a stale answer while a deletion takes place.
            done=self.pending_call(lambda:self.api("chat","device",text="鼓手",nonce="race-case-0"))
            self.api("delete",group="memories",id=m["id"])
            self.assertIsInstance(done(),mind.Fault)
            self.assertTrue(save.called)
        self.assertEqual(self.store.read("life")["memories"],[])

    def test_emotion_mapping_cues_and_batch_isolation(self):
        self.svc.memory_managed=True
        self.chat("第一次去看极光",affect_delta={"joy":-.35})
        self.chat("平常做饭",affect_delta={"joy":0})
        for i in range(4): self.chat("第 %d 条闲聊"%i)
        self.fake.next=dict(text="做了晚饭",user="在北边追过极光",hints={
            "user":{"turn":1,"cues":["逐光者","太阳风","12345678901","密码","x","https://site.invalid"]},
            "text":{"turn":2,"cues":"无效"}})
        self.assertTrue(self.svc.compact())
        # General summaries now live only in the editable sliding window.
        a,=self.svc.s["memories"]
        b,=self.svc.s["continuity"]["window"]
        self.assertEqual(b["text"],"做了晚饭")
        self.assertEqual((a["emotion"],b["emotion"]),(1,0))
        self.assertEqual(a["cues"],["逐光者","太阳风"])
        self.assertNotIn("cues",b)
        self.assertEqual(len(self.fake.calls),7)
        self.assertTrue(all(x["processed"] for x in self.svc.s["shortTerm"]))
        later=self.clock+150*mind.DAY
        self.assertGreater(mind.strength(a,later),mind.strength(dict(a,emotion=0),later))
        self.assertGreater(mind.strength(dict(a,recalls=4),later),mind.strength(a,later))
        self.chat("逐光者这次出发了吗",used=[1])
        self.assertEqual(a["recalls"],1)
        self.assertEqual(layers.intensity({"affect_delta":{"joy":float("nan"),"energy":True}}),0)
        self.assertEqual(layers.intensity({"affect_delta":{"joy":.35}}),1)

    def test_working_and_short_term_ages_and_privacy(self):
        self.chat("周五我打算给猫搭一个小木屋")
        first=self.svc.s["shortTerm"][0]
        self.chat("不要记录我的私人暗号")
        for i in range(5): self.chat("聊聊生活 "+str(i))
        view=self.api("admin")
        self.assertEqual(len(view["memoryLayers"]["working"]),12)
        self.assertEqual(len(view["shortTerm"]),6)
        self.assertNotIn("私人暗号",str(view["shortTerm"]))
        self.assertNotIn("私人暗号",str(self.svc.s["pending"]))
        self.assertNotIn("memoryLayers",self.api("sync","device"))
        self.assertNotIn("shortTerm",self.api("sync","device"))
        self.clock+=2*mind.DAY
        self.chat("上次的木屋做好了")
        self.assertIn(first["text"],self.fake.calls[-1])
        self.assertNotIn(first["text"].encode(),self.file.read_bytes())
        self.clock+=mind.DAY
        self.svc.tick()
        self.assertEqual(len(self.api("admin")["shortTerm"]),1)
        self.cfg(remember=False)
        self.assertFalse(self.svc.s["shortTerm"])
        self.chat("用户随口说说而已")
        self.assertFalse(self.svc.s["shortTerm"])
        self.assertEqual(layers.recall_plan(self.svc.s,"木屋",self.clock),({},{}))

    def test_night_runs_once_across_midnight_without_network_or_extra_cost(self):
        self.chat("我打算暑假去一趟北方",affect_delta={"joy":.32})
        self.cfg(auto=True,quietStart=23,quietEnd=8)
        self.night()
        calls=len(self.fake.model_calls)
        cost=self.svc.s["usage"]["cost"]
        self.svc.tick()
        before=self.api("admin")
        self.assertEqual(before["memoryLayers"]["lastSleep"]["saved"],1)
        self.assertTrue(before["memories"][0]["privateEpisode"])
        self.assertEqual(len(self.svc.s["pending"]),1)
        for kind in ("web","read","phone","dream","create","journal"):
            self.assertNotIn("一趟北方",notebook.prompt(self.svc.s,kind,self.clock,random.Random(1),{}))
        self.night(5,2)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.svc.tick()
        self.assertEqual(self.svc.s["lastSleep"],before["memoryLayers"]["lastSleep"])
        self.night(5,23)
        self.svc.tick()
        self.assertEqual(self.svc.s["lastSleep"]["saved"],0)
        self.assertEqual((len(self.fake.model_calls),self.svc.s["usage"]["cost"]),(calls,cost))
        self.assertEqual(len(self.svc.s["memories"]),1)
        self.api("delete",group="shortTerm",id=before["shortTerm"][0]["id"])
        self.assertFalse(self.svc.s["memories"] or self.svc.s["pending"])

    def test_sleep_skips_paused_disabled_and_busy_and_respects_custom_window(self):
        self.night()
        s=self.svc.s
        self.assertFalse(layers.sleep(s,self.clock))
        self.cfg(auto=True,quietStart=12,quietEnd=15)
        self.assertFalse(layers.sleep(s,self.clock))
        self.night(5,13)
        for flag,value in (("paused",True),("remember",False),("auto",False)):
            with patch.dict(s["settings"],{flag:value}):
                self.assertFalse(layers.sleep(s,self.clock))
        with patch.dict(self.svc.jobs,{"memory":"正在压缩"}):
            self.svc.tick()
            self.assertIsNone(s["lastSleep"])
        self.svc.tick()
        self.assertEqual(s["lastSleep"]["night"],"2026-06-05")

    def test_core_promotion_owner_override_and_capacity(self):
        self.cfg(auto=True)
        self.night()
        s=self.svc.s
        core=mind.remember(s,"shared","我们一起写了第一首诗",self.clock,82)
        core.update(recalls=3,lastRecall=self.clock)
        negative=mind.remember(s,"shared","我们没有一起写过诗",self.clock,82,emotion=1)
        other=mind.remember(s,"shared","我们没有一起写过诗。",self.clock,82)
        self.svc.tick()
        self.assertEqual(s["lastSleep"]["promoted"],1)
        self.assertEqual(s["lastSleep"]["merged"],1)
        self.assertEqual(core["coreReason"],"sleep")
        self.assertEqual(len(s["memories"]),2)
        self.assertFalse(other["core"] or negative["core"])
        with self.assertRaises(mind.Fault): self.api("core","device",id=core["id"],enabled=False)
        self.api("core",id=core["id"],enabled=False)
        self.night(5)
        self.svc.tick()
        self.assertFalse(core["core"])
        view=self.api("core",id=core["id"],enabled=True)
        self.assertEqual(view["memoryLayers"]["core"],[core["id"]])
        self.assertNotIn(core["id"],view["memoryLayers"]["long"])
        self.assertIn(core["id"],view["memoryLayers"]["identity"])
        for i in range(812): mind.remember(s,"world","第%d条"%i,self.clock,90)
        self.assertEqual(len(s["memories"]),800)
        self.assertIn(core,s["memories"])

    def test_migration_identity_and_reset(self):
        s=self.svc.s
        record=mind.remember(s,"self","喜欢用短句讲故事",self.clock,98)
        record.update(source=[])
        old=copy.deepcopy(s)
        del old["shortTerm"],old["lastSleep"]
        for k in ("emotion","recalls","lastRecall","core","coreReason","cues"):
            del old["memories"][0][k]
        self.store.save(old)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        admin=self.api("impression",category="care",title="低落时",text="先听听再建议")
        ids=admin["memoryLayers"]["identity"]
        self.assertIn(admin["impressions"][0]["id"],ids)
        self.assertIn(record["id"],ids)
        self.assertEqual(admin["memories"][0]["recalls"],0)
        self.assertIn("喜欢用短句",notebook.prompt(self.svc.s,"contact",self.clock,random.Random(1)))
        cleared=self.api("reset",confirm="RESET")
        for name in ("working","short","long","core","identity"): self.assertEqual(cleared["memoryLayers"][name],[])
        self.assertIsNone(cleared["memoryLayers"]["lastSleep"])

    def test_core_limit_and_distinct_evidence(self):
        self.cfg(auto=True)
        self.night()
        s=self.svc.s
        repeated="我们约定每周写一小段旋律"
        for _ in range(6):
            entry=mind.remember(s,"shared",repeated,self.clock-2*mind.DAY,82)
        self.assertEqual(entry.get("daysSeen",1),1)
        for day in (1,0):
            mind.remember(s,"shared",repeated,self.clock-day*mind.DAY,82)
        self.svc.tick()
        self.assertEqual(entry["coreReason"],"sleep")
        for i in range(39):
            m=mind.remember(s,"world",str(i),self.clock,98)
            layers.set_core(s,m["id"],True)
        extra=mind.remember(s,"world","另一个知识点",self.clock,98)
        with self.assertRaises(mind.Fault): self.api("core",id=extra["id"],enabled=True)
        self.assertFalse(extra["core"])
        self.assertEqual(len(self.api("admin")["memoryLayers"]["core"]),40)

    def test_sleep_failure_rolls_back_and_pauses(self):
        self.chat("我终于把模型做完了",affect_delta={"joy":.3})
        self.cfg(auto=True)
        self.night()
        with patch.object(self.store,"save",side_effect=OSError("no space")):
            with self.assertRaises(mind.Fault): self.svc.tick()
        self.assertIsNone(self.svc.s["lastSleep"])
        self.assertFalse(self.svc.s["memories"])
        self.assertFalse(self.svc.s["shortTerm"][0].get("reviewed"))
        self.assertTrue(self.svc.s["settings"]["paused"])

    def test_short_message_delete_after_restart_clears_linked_quote(self):
        self.chat("我打算开始系统学习木工")
        self.cfg(auto=True)
        self.night()
        self.svc.tick()
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        state=self.svc.s
        self.assertEqual(len(state["memories"]),1)
        self.api("delete",group="messages",id=state["messages"][0]["id"])
        self.assertFalse(state["shortTerm"] or state["memories"] or state["pending"])
        self.night(5)
        self.svc.tick()
        self.assertFalse(state["memories"])

if __name__=="__main__": unittest.main()
