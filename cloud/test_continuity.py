"""End-to-end memory desk tests. No real provider, account, network, or phone."""
import copy, random, unittest
from unittest.mock import patch
import mind, service, focus, continuity, memory_layers, notebook, test_life, test_parallel

class Desk(unittest.TestCase):
    api=test_life.Fixture.api
    post=test_life.Fixture.post
    cfg=test_life.Fixture.cfg
    run_kind=test_life.Fixture.run_kind
    tearDown=test_life.Fixture.tearDown
    pending_call=test_parallel.Parallel.pending_call

    def setUp(self):
        test_life.Fixture.setUp(self)
        self.svc.memory_managed=True
        self.n=0

    def chat(self,words,**fields):
        self.n+=1
        self.fake.next=dict({"text":"收到。"},**fields)
        return self.api("chat","device",nonce="desk-test-%04d"%self.n,text=words)

    def group(self,k):
        return self.api("admin")["continuity"][k]

    def edit(self,k,r=None,**patch):
        cmd=dict(group=k,action="create",patch=patch)
        if r: cmd.update(action="save",id=r["id"],rev=r["rev"])
        return self.api("continuity",**cmd)["continuity"][k]

    def delete(self,k,r):
        return self.api("continuity",action="delete",group=k,id=r["id"],rev=r["rev"])

    def batch(self,num):
        for i in range(6):
            self.chat("排练的第 %s 段，第 %s 个小节"%(num,i))
            self.clock+=60000
        self.fake.next=dict(text="详细记录 %d · 钢琴排练"%num,brief="旧片段 %d"%num)
        self.assertTrue(self.svc.compact())

    def test_real_four_batch_transition_timestamps_and_prompt(self):
        start=self.clock
        for i in range(1,4): self.batch(i)
        self.assertEqual((len(self.group("window")),self.group("recent")),(3,[]))
        before=self.group("window")[-1]
        self.batch(4)
        view=self.api("admin")
        self.assertEqual(view["pendingTurns"],0)
        self.assertEqual([x["text"] for x in self.group("window")],
                         ["详细记录 %d · 钢琴排练"%j for j in (4,3,2)])
        oldest,=self.group("recent")
        self.assertEqual((oldest["id"],oldest["text"],oldest["startAt"],oldest["at"]),
                         (before["id"],"旧片段 1",start,start+5*60000))
        self.assertNotIn("brief",oldest)
        self.assertNotIn("详细记录 1",str(view))
        self.assertFalse(view["memories"])
        self.assertEqual(len(self.fake.calls),28)
        self.assertEqual(view["usage"]["todayCalls"],4)
        self.assertEqual(len(view["memoryLayers"]["working"]),12)
        self.chat("之前聊过的旧片段")
        prompt=self.fake.calls[-1]
        for phrase in ("旧片段 1","详细记录 2","详细记录 3","详细记录 4","2026-06-04 10:00","19 分钟前"):
            self.assertIn(phrase,prompt)
        self.assertNotIn("详细记录 1",prompt)
        self.assertNotIn("详细记录 4".encode(),self.file.read_bytes())
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(self.group("recent")[0],oldest)

    def test_manual_edit_no_stale_copy_and_explicit_limit(self):
        item=self.edit("window",text="旧窗口记录正文。",brief="旧简版")[0]
        changed=self.edit("window",item,text="更正后的对话细节。",pinned=True)[0]
        self.assertEqual(changed["brief"],changed["text"])
        with self.assertRaises(mind.Fault) as err: self.edit("window",item,text="覆盖")
        self.assertEqual(err.exception.status,409)
        self.cfg(summaryWindow=1,recentLimit=5)
        for i in range(9):
            self.clock+=60000
            self.edit("window",text="当天的练习进度 %s"%i)
        self.assertEqual(len(self.group("recent")),5)
        self.assertIn(changed["id"],[r["id"] for r in self.group("recent")])
        self.assertNotIn("旧简版",str(self.svc.s))
        with self.assertRaises(mind.Fault): self.delete("window",changed)
        recent=self.group("recent")[0]
        self.edit("recent",recent,text="应该是星期三")
        self.chat("星期三")
        self.assertIn("应该是星期三",self.fake.calls[-1])
        self.delete("recent",self.group("recent")[0])
        self.assertNotIn("应该是星期三",str(self.api("admin")["continuity"]))

    def test_after_idle_split_exact_batch_during_chat(self):
        self.chat("第一段最近的经历")
        self.chat("这是上次的结尾")
        self.clock+=6*mind.HOUR-1
        self.assertFalse(self.svc.compact())
        self.clock+=1
        self.assertEqual(self.api("admin")["continuity"]["ready"],2)
        done=self.pending_call(self.svc.compact)
        self.chat("这次新开头")
        self.fake.next=dict(text="上次两轮对话")
        self.assertTrue(done())
        self.assertNotIn("这次新开头",self.fake.calls[-1])
        self.assertEqual(self.group("window")[0]["turns"],2)
        self.assertEqual([m["user"] for m in self.svc.s["pending"]],["这次新开头"])
        self.clock+=7*mind.HOUR
        self.chat("再开一段")
        self.assertEqual(continuity.batch_size(self.svc.s,self.clock),1)
        self.fake.next=dict(text="孤立的一轮")
        self.assertTrue(self.svc.compact())
        self.assertNotIn("再开一段",self.fake.calls[-1])

    def test_offline_sleep_pass_only_closes_once(self):
        self.cfg(auto=True,quietStart=11,quietEnd=13)
        self.chat("夜晚前的一句")
        self.clock+=mind.HOUR
        self.svc.s["next"]=self.clock+mind.DAY
        self.svc.tick()
        self.assertEqual(len(self.fake.calls),1)
        self.assertTrue(self.svc.memory_due.is_set())
        self.chat("进入夜间后的一句")
        self.fake.next=dict(text="只整理夜间前的内容")
        self.assertTrue(self.svc.compact())
        self.assertNotIn("进入夜间后的一句",self.fake.calls[-1])
        self.svc.tick()
        self.assertFalse(self.svc.compact())

    def test_failed_retry_no_broken_summary_or_unnecessary_rotation(self):
        self.cfg(summaryTurns=3)
        for i in range(3): self.chat("排练记录 %s"%i)
        self.fake.next={"text":"密码不应该出现在这里"}
        self.assertFalse(self.svc.compact())
        self.assertFalse(self.group("window"))
        self.assertEqual(len(self.svc.s["pending"]),3)
        self.assertFalse(self.svc.compact())
        self.assertEqual(len(self.fake.calls),4)
        self.clock+=11*60000
        self.fake.next={"text":"琴声"*160}
        self.assertTrue(self.svc.compact())
        x=self.group("window")[0]
        self.assertEqual(len(x["text"]),300)
        self.assertLessEqual(len(x["brief"]),150)
        self.assertEqual(self.api("admin")["memoryNotice"],"")

    def test_clip_edit_blocks_late_worker_and_edited_evidence(self):
        self.cfg(summaryTurns=3)
        self.chat("原来我想去海边")
        for i in range(2): self.chat("换个话题")
        done=self.pending_call(self.svc.compact)
        old=self.group("clips")[-1]
        interim=self.edit("clips",old,assistant="去看水鸟。")[-1]
        self.assertFalse(done())
        self.assertEqual((interim["text"],interim["assistant"]),("原来我想去海边","去看水鸟。"))
        changed=self.edit("clips",interim,text="其实我想去河边")[-1]
        self.assertNotEqual(old["rev"],changed["rev"])
        self.assertIn("原来我想去海边",str(self.svc.s["messages"]))
        self.assertNotIn("原来我想去海边",str(self.svc.s["pending"]))
        self.fake.next=dict(text="去了河边",highlights=[dict(turn=1,quote="其实我想去河边",importance=30,growth=15,impact=15)])
        self.assertTrue(self.svc.compact())
        self.assertNotIn("原来我想去海边",self.fake.calls[-1])
        self.assertNotIn("当时用户说过",str(self.svc.s["memories"]))
        with self.assertRaises(mind.Fault): self.delete("clips",changed)
        self.delete("clips",self.group("clips")[-1])
        self.assertEqual(len(self.group("clips")),2)

    def test_source_removal_cascades_but_note_is_independent(self):
        phrase="请记住，我想去看长江"
        self.chat(phrase,focus=dict(group="work",title="看长江",quote=phrase))
        rid=self.svc.s["messages"][0]["id"]
        self.clock+=7*mind.HOUR
        self.fake.next=dict(text="这次说起长江")
        self.assertTrue(self.svc.compact())
        self.edit("watch",title="独立设置")
        self.api("delete",group="messages",id=rid)
        for k in ("work","clips","window"): self.assertFalse(self.group(k))
        self.assertEqual(len(self.group("watch")),1)
        self.assertFalse(self.svc.s["memories"])

    def test_highlight_bound_to_one_real_turn_not_neighbor(self):
        words="我第一次把这首曲子完整地弹完了"
        self.chat("今天吃了面")
        self.chat(words,affect_delta={"joy":.35})
        self.chat("随便说说")
        self.clock+=6*mind.HOUR
        self.fake.next=dict(text="聊到吃面和弹琴",highlights=[
            dict(turn=1,quote="凭空捏造的事实",importance=30,growth=15,impact=15),
            dict(turn=2,quote=words,importance=30,growth=15,impact=15),
            dict(turn=True,quote="今天吃了面",importance=100)])
        self.assertTrue(self.svc.compact())
        item,=self.svc.s["memories"]
        self.assertTrue(item["privateEpisode"])
        self.assertEqual(item["source"],[x["id"] for x in self.svc.s["messages"][2:4]])
        self.assertEqual(item["depth"],85)
        self.assertEqual(self.group("window")[0]["depth"],85)
        self.clock+=4*mind.DAY
        self.svc.tick()
        self.assertFalse(self.group("clips"))
        self.assertIn(words,str(self.svc.s["memories"]))
        self.assertNotIn("凭空捏造",str(self.svc.s))

    def test_private_and_disabled_and_clear(self):
        self.chat("这句话不要记录，我明天去山顶",focus={"title":"山顶","group":"watch","quote":"我明天去山顶"})
        self.assertEqual(self.group("clips")+self.group("watch"),[])
        self.edit("work",title="私有任务",progress="管理记录")
        self.edit("watch",title="私有关注",outreach=True,dueAt=self.clock)
        self.edit("window",text="私有摘要")
        self.chat("设备只看到聊天消息")
        device=self.api("sync","device")
        self.assertNotIn("continuity",device)
        for text in ("私有任务","私有关注","私有摘要"):
            self.assertNotIn(text,str(device))
            self.assertIn(text,self.fake.calls[-1])
            for k in ("read","web","phone","dream","create","journal","compress"):
                self.assertNotIn(text,notebook.prompt(self.svc.s,k,self.clock,random.Random(5),{}))
        self.cfg(remember=False)
        self.chat("关闭后")
        self.assertNotIn("私有",self.fake.calls[-1])
        self.assertFalse(self.group("clips"))
        self.assertEqual(self.group("work")[0]["title"],"私有任务")
        self.api("reset",confirm="RESET")
        for k in continuity.GROUPS: self.assertFalse(self.group(k))

    def test_old_state_migrates_without_remining(self):
        self.chat("未整理的合奏")
        old=copy.deepcopy(self.svc.s)
        old.pop("continuity")
        for k in continuity.SUMMARY_KEYS: old["settings"].pop(k)
        old["pending"][0].pop("at")
        old["shortTerm"][0].pop("rev")
        old["messages"].append(mind.row("以前的对话","没有进入队列的旧话题",self.clock,role="user"))
        self.store.save(old)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(self.svc.s["pending"][0]["at"],self.clock)
        self.assertEqual(len(self.group("clips")),1)
        self.assertNotIn("旧话题",str(self.api("admin")["continuity"]))
        self.assertEqual(self.svc.s["settings"]["summaryWindow"],3)
        self.assertEqual(self.store.read("life")["continuity"],self.svc.s["continuity"])

    def test_owner_only_validation_and_save_rollback(self):
        cmd=dict(op="continuity",action="create",group="work",patch=dict(title="私人任务"))
        self.assertEqual(self.post("device",cmd)[0],403)
        for bad in (dict(priority=True),dict(status=[]),dict(title=""),dict(phone=True),dict(proof="伪造证据"),
                    dict(pinned=1),dict(progress="密钥"),dict(title="长"*65)):
            self.assertEqual(self.post("admin",dict(cmd,patch={**cmd["patch"],**bad}))[0],400)
        for bad in (dict(outreach=True),dict(dueAt=-50),dict(startsAt=500,expiresAt=400),dict(cooldown=0)):
            self.assertEqual(self.post("admin",dict(cmd,group="watch",patch={**cmd["patch"],**bad}))[0],400)
        self.assertFalse(self.group("work")+self.group("watch"))
        with patch.object(self.store,"save",side_effect=OSError("fixture")):
            with self.assertRaises(mind.Fault): self.edit("work",title="写入失败")
        self.assertFalse(self.group("work"))
        self.assertTrue(self.svc.s["settings"]["paused"])

    def test_user_reported_work_and_owner_override(self):
        phrase="我想下周整理书架"
        self.chat(phrase,focus=dict(group="work",title="整理书架",kind="goal",quote=phrase,
                                   progress="已经全部整理完毕",next="从第一层开始"))
        item,=self.group("work")
        self.assertEqual(item["progress"],"")
        phrase="整理书架已经做到第二层"
        self.chat(phrase,focus=dict(group="work",title="整理书架",quote=phrase,next="收拾第三层"))
        item,=self.group("work")
        self.assertEqual(item["progress"],phrase)
        self.assertEqual(item["next"],"收拾第三层")
        self.edit("work",item,progress="管理员核对到第三层",next="整理第四层",pinned=True)
        phrase="整理书架已经完成了"
        self.chat(phrase,focus=dict(group="work",title="整理书架",quote=phrase,status="done"))
        item,=self.group("work")
        self.assertIn("管理员核对到第三层",self.fake.calls[-1])
        self.assertEqual(item["status"],"active")
        self.assertEqual(item["progress"],"管理员核对到第三层")
        self.edit("work",item,status="done")
        self.chat("接下来做什么")
        self.assertNotIn("管理员核对到第三层",self.fake.calls[-1])

    def test_hallucination_and_optout_do_not_create_actions(self):
        self.chat("聊聊电影",focus=dict(group="watch",title="电影",quote="看完电影问我",outreach=True))
        self.chat("我不想去山顶看星星",focus=dict(group="watch",title="看星星",quote="去山顶看星星"))
        self.chat("我还没完成练琴",focus=dict(group="work",title="练琴",quote="我还没完成练琴",status="done"))
        self.chat("键盘",focus=dict(group=["work"],title="键盘",quote="键盘"))
        self.assertEqual(self.group("watch")+self.group("work"),[])
        phrase="明天我要去海边写生"
        self.chat(phrase,focus=dict(group="watch",title="海边写生",quote=phrase,
                                  due="2026-06-05 18:00",until="2026-06-07 10:00",outreach=True,priority=5))
        item,=self.group("watch")
        self.assertFalse(item["outreach"])
        self.assertEqual(item["priority"],3)
        self.assertEqual(item["dueAt"],self.clock+32*mind.HOUR)
        self.chat("海边写生这件事不用再问我了")
        self.assertEqual(self.group("watch")[0]["status"],"cancelled")

    def test_watch_respects_start_cooldown_no_public_exposure_and_owner_stop(self):
        self.cfg(auto=True,contact=True)
        self.edit("watch",title="合奏排练",text="合奏时和鼓手的配合",startsAt=self.clock+mind.HOUR,
                  dueAt=self.clock+2*mind.HOUR,expiresAt=self.clock+60*mind.HOUR,cooldown=24,outreach=True)
        s=self.svc.s
        self.assertFalse(continuity.focus_items(s,"watch",self.clock))
        self.clock+=mind.HOUR
        self.assertTrue(continuity.focus_items(s,"watch",self.clock))
        self.assertIsNone(continuity.due_watch(s,self.clock))
        self.clock+=mind.HOUR
        self.assertTrue(continuity.due_watch(s,self.clock))
        self.fake.next=dict(text="和鼓手合奏感觉怎么样？")
        self.run_kind("contact")
        self.assertIn("合奏时和鼓手的配合",self.fake.calls[-1])
        self.assertEqual(self.group("watch")[0]["lastAsked"],self.clock)
        self.assertTrue(s["messages"][-1]["proactive"])
        self.assertEqual(s["usage"]["todayMessages"],1)
        self.clock+=6*mind.HOUR
        self.assertIsNone(continuity.due_watch(s,self.clock))
        self.assertNotIn("合奏时和鼓手的配合",notebook.prompt(s,"contact",self.clock,random.Random(3)))
        self.clock+=18*mind.HOUR
        self.api("admin")
        self.assertTrue(continuity.due_watch(s,self.clock))
        self.cfg(contact=False)
        self.assertIsNone(continuity.due_watch(s,self.clock))
        self.cfg(contact=True,quietStart=11,quietEnd=15)
        self.assertIsNone(continuity.due_watch(s,self.clock))
        self.cfg(quietStart=23,quietEnd=8,dailyMessages=0)
        self.assertIsNone(continuity.due_watch(s,self.clock))
        self.cfg(dailyMessages=2)
        self.fake.failed=True
        with self.assertRaises(mind.Fault): self.chat("合奏排练不用再问了")
        self.assertEqual(self.store.read("life")["continuity"]["watch"][0]["status"],"cancelled")
        self.assertIsNone(continuity.due_watch(s,self.clock))

    def test_stale_contact_expired_or_manually_cancelled_during_provider_call(self):
        self.cfg(auto=True,contact=True)
        self.edit("watch",title="等演出结束",dueAt=self.clock,outreach=True,expiresAt=self.clock+3000)
        done=self.pending_call(lambda:self.run_kind("contact"))
        self.clock+=5000
        self.assertIsInstance(done(),dict)
        self.assertFalse(self.svc.s["messages"])
        self.assertEqual(self.group("watch")[0]["lastAsked"],0)
        r=self.edit("watch",self.group("watch")[0],expiresAt=0)[0]
        done=self.pending_call(lambda:self.run_kind("contact"))
        self.edit("watch",r,status="paused")
        self.assertIsInstance(done(),mind.Fault)
        self.assertFalse(self.svc.s["messages"])

    def test_skipped_question_does_not_claim_a_followup(self):
        self.cfg(auto=True,contact=True)
        self.edit("watch",title="问问旅行",dueAt=self.clock-10,outreach=True)
        self.fake.next={"skip":True}
        self.run_kind("contact")
        self.assertFalse(self.group("watch")[0]["lastAsked"])
        self.assertEqual(self.svc.s["usage"]["todayMessages"],0)

    def test_real_read_progress_and_completion_and_failed_read(self):
        self.cfg(read=True)
        self.api("book","device",name="纸飞机",text="故事"*3000)
        self.fake.failed=True
        with self.assertRaises(mind.Fault): self.run_kind("read")
        self.assertFalse(self.group("work"))
        self.fake.failed=False
        self.fake.next=dict(title="第一个片段",text="看完前半段。")
        self.run_kind("read")
        item,=self.group("work")
        self.assertEqual(item["status"],"active")
        self.assertIn("3800 / 6000",item["progress"])
        self.assertIn("3801",item["next"])
        self.fake.next=dict(title="最后一个片段",text="结尾。")
        self.run_kind("read")
        item,=self.group("work")
        self.assertIn("100%",item["progress"])
        self.assertEqual(item["status"],"done")
        self.assertFalse(continuity.focus_items(self.svc.s,"work",self.clock))

    def test_goal_lifecycle_and_real_output(self):
        self.fake.next=dict(title="一首小诗",text="雨滴落在松针上。",question="怎么写雨停之后的月亮？")
        self.run_kind("create")
        item,=self.group("work")
        self.assertEqual(item["origin"],"self")
        item=self.edit("work",item,status="paused")[0]
        self.assertIsNone(focus.next_goal(self.svc.s))
        self.edit("work",item,status="active",next="写雨停之后的月亮")
        self.fake.next=dict(title="月白",text="山头的月亮从松树间浮起。")
        self.run_kind("goal")
        item,=self.group("work")
        self.assertEqual(item["status"],"done")
        self.assertIn("月白",item["progress"])
        self.assertNotIn("雨停之后",str(self.svc.s["thoughts"]))

    def test_time_and_bounded_focus(self):
        for i in range(9):
            self.edit("work",title="计划 %d"%i,priority=2 if i else 5,pinned=i==1)
            self.edit("watch",title="事项 %d"%i)
        ctx=continuity.context(self.svc.s,self.clock,"你好",{})
        self.assertEqual([len(v) for v in ctx.values()],[3,3])
        self.assertIn("计划 0",str(ctx))
        self.assertIn("计划 1",str(ctx))
        m=mind.remember(self.svc.s,"world","一条旧提示",self.clock-mind.DAY)
        m["lastRecall"]=self.clock
        self.assertIn("一条旧提示",str(continuity.context(self.svc.s,self.clock,"你好",{})))
        self.assertNotIn("一条旧提示",str(continuity.context(self.svc.s,self.clock+2*mind.HOUR,"你好",{})))
        self.assertEqual(m["recalls"],0)

    def test_owner_correction_beats_unmodified_transcript_without_forging_quote(self):
        self.chat("之前说的日子是周五")
        self.edit("clips",self.group("clips")[0],text="改期到了周六")
        self.chat("到底几号")
        prompt=self.fake.calls[-1]
        self.assertIn("管理员更正",prompt)
        self.assertIn("改期到了周六",prompt)
        self.assertEqual(self.svc.s["messages"][0]["text"],"之前说的日子是周五")
        for i in range(6): self.chat("新话题")
        plan,_=memory_layers.recall_plan(self.svc.s,"周六的安排",self.clock)
        self.assertNotIn("改期到了周六",str(plan.get("近三天用户说过的话",[])))
        self.assertIn("改期到了周六",str(continuity.context(self.svc.s,self.clock,"周六",plan)))

    def test_depth_thresholds_use_evidence_and_protect_manual_demotion(self):
        words="请记住，我决定今年第一次参加合奏"
        for n in range(3):
            self.chat(words,affect_delta={"joy":.35})
            self.clock+=6*mind.HOUR
            self.fake.next=dict(text="谈到排练",highlights=[
                dict(turn=1,quote=words,importance=30,growth=15,impact=15)])
            self.assertTrue(self.svc.compact())
            self.clock+=18*mind.HOUR
        item,=self.svc.s["memories"]
        self.assertEqual(item["depth"],100)
        self.assertEqual(item["coreReason"],"depth")
        self.api("core",id=item["id"],enabled=False)
        self.chat(words,affect_delta={"joy":.35})
        self.clock+=6*mind.HOUR
        self.fake.next=dict(text="第四次提到合奏",highlights=[
            dict(turn=1,quote=words,importance=30,growth=15,impact=15)])
        self.assertTrue(self.svc.compact())
        self.assertFalse(item["core"])

    def test_configurable_ten_turn_batch_and_legacy_timestamps(self):
        self.cfg(summaryTurns=10)
        for i in range(10): self.chat("来自第 %d 轮"%i)
        self.fake.next=dict(text="整理十轮对话",highlights=[
            dict(turn=10,quote="来自第 9 轮",importance=30,growth=15,impact=15)])
        self.assertTrue(self.svc.compact())
        self.assertIn('"turn":10',self.fake.calls[-1])
        self.assertEqual(self.group("window")[0]["turns"],10)
        self.assertIn("来自第 9 轮",self.svc.s["memories"][0]["text"])
        self.assertFalse(self.svc.s["pending"])
        with self.assertRaises(mind.Fault): self.cfg(summaryWindow=0)
        self.assertEqual(self.svc.s["settings"]["summaryWindow"],3)

    def test_cannot_force_a_provider_call_by_inspecting_the_desk(self):
        self.chat("只留待整理的内容")
        self.clock+=4*mind.DAY
        self.svc.tick()
        r,=self.group("clips")
        self.assertTrue(r["queueOnly"])
        self.assertEqual(len(self.fake.calls),1)
        self.edit("clips",r,text="纠正久未整理的内容")
        self.assertEqual(self.svc.s["pending"][0]["user"],"纠正久未整理的内容")
        self.delete("clips",self.group("clips")[0])
        self.assertFalse(self.svc.s["pending"])
        self.assertFalse(self.svc.compact())
        self.assertEqual(len(self.fake.calls),1)
if __name__=="__main__": unittest.main()
