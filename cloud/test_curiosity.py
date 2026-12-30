"""Evidence-aware scheduling. Only the explicit public topic list may feed a web query."""
import unittest
import curiosity, mind, test_life
from mind import HOUR,DAY

class Interests(unittest.TestCase):
    setUp=test_life.Fixture.setUp
    tearDown=test_life.Fixture.tearDown
    api=test_life.Fixture.api
    cfg=test_life.Fixture.cfg
    run_kind=test_life.Fixture.run_kind

    def test_private_interest_rotation_deletion_and_decay(self):
        self.cfg(interests="天文、地质",web=True)
        self.fake.next=dict(title="夜空",text="最近看了天文和星云的故事。",interest="星云",question="星云的颜色是怎么来的？")
        self.run_kind("create")
        s=self.svc.s
        note=s["activities"][0]
        self.assertEqual(curiosity.interests(s,self.clock),["地质"])
        self.assertEqual(curiosity.search_pool(s,self.clock),"地质、天文")
        self.assertTrue("星云" in curiosity.interests(s,self.clock+7*HOUR))
        self.assertNotIn("topics",self.api("sync","device"))
        at=lambda t:next(x["score"] for x in curiosity.table(s,t) if x["name"]=="星云")
        self.assertGreater(at(self.clock),at(self.clock+3*DAY))
        self.clock+=7*HOUR
        self.run_kind("web")
        self.assertNotIn("星云",self.fake.calls[-2])
        self.assertIn("地质",self.fake.calls[-2])
        self.api("delete",group="activities",id=note["id"])
        self.assertNotIn("星云",[x["name"] for x in self.api("admin")["topics"]])

    def test_only_literal_topic_and_completed_exploration_count(self):
        s=self.svc.s
        self.cfg(interests="摄影、音乐")
        for phrase in ("虚构词","私信 13012345678","http://example.org","密码","<img>"):
            self.assertFalse(curiosity.evidence(s,"read",{"interest":phrase},"阅读","完全不同的材料"))
        for mode,outcome in (("task","completed"),("explore","incomplete"),("explore","stopped"),("explore","completed")):
            s["activities"].append(mind.row("手机","摄影",self.clock,kind="phone",mode=mode,outcome=outcome))
        def count(): return next(x["count"] for x in curiosity.table(s,self.clock) if x["name"]=="摄影")
        self.assertEqual(count(),1)
        self.cfg(remember=False)
        self.assertEqual(count(),0)

    def test_repetition_sleeps_until_new_evidence(self):
        s=self.svc.s
        for i,hours in enumerate((1,2,4,8,8)):
            self.fake.next=dict(skip=True)
            self.run_kind("create")
            self.assertEqual(curiosity.pause(s,self.clock),self.clock+hours*HOUR)
            self.assertEqual(mind.options(s,self.clock,self.svc.rng,False,writing_paused=True),["rest"])
            self.clock+=60000
        count=len(self.fake.calls)
        self.api("wake")
        self.assertEqual(len(self.fake.calls),count)
        self.api("chat","device",text="想聊聊雨后的气味",nonce="renew-001")
        self.assertFalse(curiosity.pause(s,self.clock))

    def test_no_empty_goal_or_duplicate_contact(self):
        self.cfg(auto=True,phone=True,contact=True)
        s=self.svc.s
        for _ in range(50): self.assertNotIn("goal",mind.options(s,self.clock,self.svc.rng,True))
        for text in ("今天想和你聊聊夜空。","今天想和你聊聊夜空！"):
            self.fake.next=dict(text=text)
            self.run_kind("contact")
            self.clock+=HOUR
        self.assertEqual(len(s["messages"]),1)
        self.assertEqual(s["usage"]["todayMessages"],1)
        for _ in range(2):
            self.fake.next=dict(kind="screen_task",target="星图",text="想去星图里看看火星")
            self.run_kind("phone")
            s["requests"][0]["status"]="rejected"
            self.clock+=HOUR
        self.assertEqual(len(s["requests"]),1)

    def test_question_reworded_punctuation_does_not_refill_queue(self):
        s=self.svc.s
        s["thoughts"]=[mind.row("愿望","能不能写一个真实的例子？",self.clock)]
        self.assertFalse(curiosity.allow_question(s,"能不能写一个真实的例子",""))
        self.assertFalse(curiosity.allow_question(s,"做个小实验！","做个小实验"))
        self.assertTrue(curiosity.allow_question(s,"设计一条新的旅行路线",""))

if __name__=="__main__": unittest.main()
