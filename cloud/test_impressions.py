"""Offline contracts for evidence, owner corrections, isolation and memory workers."""
import random, unittest
import impressions, mind, notebook, service, test_life, test_parallel

class Impressions(unittest.TestCase):
    setUp=test_life.Fixture.setUp
    tearDown=test_life.Fixture.tearDown
    api=test_life.Fixture.api
    cfg=test_life.Fixture.cfg
    run_kind=test_life.Fixture.run_kind
    pending_call=test_parallel.Parallel.pending_call

    def entry(self,**kw):
        result=dict(title="累的时候",category="care",kind="stated",turn=2,
                    text="累的时候先听我说完，再问我要不要建议。",quote="让我先说完再给建议")
        return {**result,**kw}

    def six(self,second="我累的时候希望你让我先说完再给建议"):
        self.svc.memory_managed=True
        start=len(self.fake.calls)
        for i in range(6):
            words=second if i==1 else "聊聊今天 "+str(i)
            self.fake.next=dict(text="助手的话不能当作用户原话")
            self.api("chat","device",text=words,nonce=f"chat-batch-{start}-{i}")
        return self.svc.s["pending"][1]["source"][0]

    def compact(self,*entries):
        self.fake.next=dict(text="聊了怎样相处。",impressions=list(entries))
        self.assertTrue(self.svc.compact())
        return self.api("admin")["impressions"]

    def test_evidence_survives_restart_without_extra_call(self):
        mid=self.six()
        first=self.compact(self.entry())[0]
        self.assertIn('"turn":2',self.fake.calls[-1])
        self.assertNotIn(mid,self.fake.calls[-1])
        self.assertEqual((first["source"],first["count"],first["quote"]),([mid],1,self.entry()["quote"]))
        self.assertEqual(len(self.fake.model_calls),7)
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(self.api("admin")["impressions"],[first])
        self.api("chat","device",text="今天有点累",nonce="private-later")
        self.assertIn(first["text"],self.fake.calls[-1])
        self.assertNotIn("impressions",self.api("sync","device"))
        self.assertNotIn(first["text"].encode(),self.file.read_bytes())
        self.api("delete",group="messages",id=mid)
        self.assertEqual(self.api("admin")["impressions"],[])

    def test_user_messages_only_and_malformed_data(self):
        self.six()
        rows=self.compact(self.entry(quote="助手的话不能当作用户原话"),
                          self.entry(turn=True),self.entry(turn=8))
        self.assertFalse(rows)
        self.six()
        self.assertFalse(self.compact(self.entry(category=[]),self.entry(kind="manual"),self.entry(turn=4)))
        self.six("验证码是123456，让我先说完再给建议")
        self.assertEqual(len(self.svc.s["pending"]),5)
        self.api("chat","device",text="这次换个话题",nonce="safe-turn")
        self.assertFalse(self.compact(self.entry()))
        self.assertEqual(self.svc.s["pending"],[])
        self.assertEqual(len(self.svc.s["continuity"]["window"]),3)
        self.assertFalse(self.svc.s["memories"])

    def test_negation_and_omitted_turns(self):
        self.six("我不喜欢吃香菜")
        note=self.entry(category="preference",title="香菜",text="喜欢吃香菜",quote="喜欢吃香菜")
        self.assertFalse(self.compact(note,{**note,"quote":"我不喜欢吃香菜"}))
        self.six("我不喜欢吃香菜")
        kept=self.compact({**note,"text":"不喜欢吃香菜","quote":"我不喜欢吃香菜"})
        self.assertEqual(kept[0]["text"],"不喜欢吃香菜")
        self.api("chat","device",text="这句话不要记录，我喜欢樱花拿铁。",nonce="omit-turn")
        self.assertFalse(self.svc.s["pending"])
        for i in range(19):
            self.api("chat","device",text="一起聊聊天",nonce="pending-"+str(i))
        self.assertNotIn("樱花拿铁",str(self.svc.s["memories"]))

    def test_gently_worded_corroboration(self):
        self.six("吃面时我都加点辣椒")
        first=self.entry(title="吃面",category="preference",kind="inferred",
                         quote="吃面时我都加点辣椒",text="吃面时可能喜欢加辣椒")
        self.compact(first)
        self.six("这碗面我想多加一点辣椒")
        note=self.compact({**first,"quote":"我想多加一点辣椒","text":"吃面时似乎喜欢加辣椒"})[0]
        self.assertEqual(note["count"],2)
        self.assertIn("初步印象",impressions.context(self.svc.s,self.clock,contact=True))

    def test_revision_reinforcement_and_correction(self):
        first=self.six()
        one=self.compact(self.entry())[0]
        self.clock+=mind.HOUR
        second=self.six()
        two=self.compact(self.entry())[0]
        self.assertEqual(two["count"],2)
        self.api("delete",group="messages",id=first)
        self.assertEqual(self.svc.s["impressions"][0]["source"],[second])
        self.clock+=mind.HOUR
        self.six("我改主意了，累的时候希望你直接给我两个选择")
        changed=self.entry(quote="希望你直接给我两个选择",text="累时直接给两个选择。")
        recent=self.compact(changed)[0]
        self.assertEqual(recent["id"],one["id"])
        self.assertEqual(recent["count"],1)
        self.assertNotIn(one["text"],impressions.context(self.svc.s,self.clock))
        self.six()
        self.assertEqual(self.compact(self.entry(kind="inferred")),[recent])
        self.api("impression",id=one["id"],title=one["title"],category="care",text="先问问我今天想怎么聊。")
        self.six()
        saved=self.compact(self.entry())[0]
        self.assertEqual((saved["kind"],saved["count"],saved["quote"]),("manual",0,""))
        self.assertEqual(saved["text"],"先问问我今天想怎么聊。")

    def test_deletion_during_background_compaction_and_retry(self):
        fixed=self.api("impression",title="累的时候",text="先听一会儿",category="care")["impressions"][0]
        self.six()
        self.fake.next=dict(text="记录这次交流。",impressions=[self.entry()])
        finish=self.pending_call(self.svc.compact)
        self.api("delete",group="impressions",id=fixed["id"])
        self.assertFalse(finish())
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(self.compact(self.entry()),[])
        self.six()
        self.assertEqual(len(self.compact(self.entry())),1)

    def test_disabled_isolation_and_reset(self):
        marker="雨天会想起那把绿伞"
        self.api("impression",title="一起散步",category="moment",text=marker)
        s=self.svc.s
        for kind in ("phone","read","web","journal","dream","create","goal","associate","compress"):
            self.assertNotIn(marker,notebook.prompt(s,kind,self.clock,random.Random(12),{"text":"书中资料"}))
        self.assertIn(marker,notebook.prompt(s,"contact",self.clock,random.Random(12)))
        self.assertNotIn(marker,service.curiosity.search_pool(s,self.clock))
        self.cfg(remember=False)
        self.assertNotIn(marker,notebook.chat_prompt(s,"对我有什么印象",self.clock))
        self.assertNotIn(marker,notebook.prompt(s,"contact",self.clock,random.Random(12)))
        self.assertEqual(len(self.api("admin")["impressions"]),1)
        self.assertEqual(self.api("reset",confirm="RESET")["impressions"],[])

    def test_owner_only_limit_and_upgrade(self):
        old=self.store.read("life")
        del old["impressions"]
        self.store.save(old)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(self.api("admin")["impressions"],[])
        args=dict(text="只在重要的时候提起",title="下雨天",category="preference")
        with self.assertRaises(mind.Fault) as err: self.api("impression","device",**args)
        self.assertEqual(err.exception.status,403)
        for bad in (dict(title=""),dict(title="a"*25),dict(text="字"*121),dict(category="invalid"),dict(id="missing")):
            with self.assertRaises(mind.Fault): self.api("impression",**{**args,**bad})
        for i in range(impressions.LIMIT):
            self.api("impression",**{**args,"title":str(i)})
        with self.assertRaises(mind.Fault): self.api("impression",**args)
        self.six()
        self.assertEqual(len(self.compact(self.entry())),impressions.LIMIT)
        self.assertTrue(all(x["kind"]=="manual" for x in self.svc.s["impressions"]))

    def test_inferred_is_tentative_and_time_limited(self):
        self.six()
        item=self.compact(self.entry(kind="inferred"))[0]
        s=self.svc.s
        self.assertIn("初步印象",impressions.context(s,self.clock))
        self.assertNotIn(item["text"],impressions.context(s,self.clock,contact=True))
        self.assertNotIn(item["text"],impressions.context(s,self.clock+46*mind.DAY))
        self.assertEqual(len(self.api("admin")["impressions"]),1)

    def test_inline_summary_uses_same_evidence_rules(self):
        for i in range(6):
            self.fake.next=dict(text="好",digest=dict(text="一次共同经历",impressions=[self.entry(turn=6)]))
            self.api("chat","device",text="请让我先说完再给建议",nonce="inline00"+str(i))
        self.assertEqual(len(self.fake.calls),6)
        self.assertEqual(len(self.svc.s["impressions"]),1)
        self.assertEqual(self.svc.s["impressions"][0]["source"],[self.svc.s["messages"][-2]["id"]])
        self.assertIn("impressions",self.fake.calls[-1])

if __name__=="__main__": unittest.main()
