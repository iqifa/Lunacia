"""End-to-end optional result messages on an isolated encrypted store."""
import json, random, threading, unittest
from unittest.mock import patch
import mind, notebook, result_chat, service, test_life, test_native_tools, test_parallel

class ResultChat(unittest.TestCase):
    setUp=test_native_tools.NativeTools.setUp
    tearDown=test_life.Fixture.tearDown
    cfg=test_life.Fixture.cfg
    api=test_life.Fixture.api
    run_kind=test_life.Fixture.run_kind
    pending_call=test_parallel.Parallel.pending_call
    create=test_native_tools.NativeTools.create
    approve=test_native_tools.NativeTools.approve
    chat=test_native_tools.NativeTools.chat
    submit=test_native_tools.NativeTools.submit

    def battery(self,info="电量剩余 9%，没有充电。",**extra):
        receipt=self.approve(self.create("battery","status","我一会儿要去骑车，能看一下电量吗"))
        self.submit(dict(receipt,result=info,**extra))
        return receipt

    def say(self,line="你待会儿要骑车，记得带上充电宝。"):
        self.fake.next=dict(send=True,text=line)
        return self.svc.follow_result()

    def test_battery_context_delivery_and_single_charge(self):
        self.api("impression",category="care",title="出门前",text="给我一个简短提醒就好")
        receipt=self.battery()
        self.assertTrue(self.svc.result_due.is_set())
        self.assertEqual(len(self.fake.calls),1)
        previous=self.svc.seq
        self.assertTrue(self.say())
        self.assertIn("电量剩余 9%",self.fake.calls[-1])
        self.assertIn("一会儿要去骑车",self.fake.calls[-1])
        self.assertIn("简短提醒",self.fake.calls[-1])
        out=self.api("sync","device")
        self.assertEqual(out["activities"][0]["afterState"],"sent")
        msg=out["messages"][-1]
        self.assertGreater(msg["at"],out["requests"][0]["at"])
        self.assertEqual(msg["resultOf"],out["activities"][0]["id"])
        self.assertFalse(msg["proactive"])
        self.assertEqual(msg["role"],"assistant")
        self.assertTrue(any(e.get("id")==msg["id"] for e in self.svc.events_since(previous)))
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)
        self.assertEqual(self.svc.s["usage"]["todayMessages"],0)
        with self.assertRaises(mind.Fault): self.submit(receipt)
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(len(self.fake.calls),2)
        self.assertEqual(self.store.read("life")["messages"][-1],msg)

    def test_send_requires_explicit_decision_and_cannot_chain(self):
        for answer in (dict(send=False,text="不该发"),{"text":"随便"},dict(send=1,text="误发"),
                       dict(send=True,text="让我想想。"),dict(send=True,text="密码是示例"),
                       dict(send=True,text="a"*181),dict(send=True,text="再开灯",request={"kind":"flashlight"})):
            self.battery()
            self.fake.next=answer
            self.assertFalse(self.svc.follow_result())
            self.assertEqual(self.svc.s["activities"][0]["afterState"],"silent")
            self.assertTrue(all(r["status"]=="done" for r in self.svc.s["requests"]))
        self.assertFalse(any(m.get("resultOf") for m in self.svc.s["messages"]))

    def test_background_worker_sees_only_a_committed_receipt(self):
        svc=self.svc
        receipt=self.approve(self.create("battery","status"))
        self.fake.next={"send":True,"text":"等会要是还要用导航，先充一会儿吧。"}
        ran=threading.Event()
        class ExitWorker(Exception): pass
        def run():
            try: svc.result_worker()
            except ExitWorker: pass
        def once():
            if ran.is_set(): raise ExitWorker()
            if not wait(3): raise ExitWorker()
            ran.set()
        wait=svc.result_due.wait
        with patch.object(svc.result_due,"wait",side_effect=once):
            worker=threading.Thread(target=run,daemon=True)
            worker.start()
            first=self.submit(dict(receipt,result="剩余电量 7%，没有充电。"))
            worker.join(5)
        self.assertFalse(worker.is_alive())
        self.assertEqual(first["activities"][0]["afterState"],"pending")
        new=self.api("sync","device")
        self.assertGreater(new["seq"],first["seq"])
        self.assertEqual(new["activities"][0]["afterState"],"sent")
        self.assertEqual(new["messages"][-1]["text"],"等会要是还要用导航，先充一会儿吧。")
        self.assertEqual(len(self.fake.calls),2)

    def test_only_latest_fresh_outcome_survives(self):
        self.cfg(auto=True,contact=True)
        self.fake.next=dict(text="我读到一段讲雨声的细节。",followup=True)
        self.run_kind("associate")
        previous=self.svc.s["activities"][0]
        self.fake.next=dict(text="我画了一片梧桐叶。",followup=True)
        self.run_kind("create")
        self.assertEqual(previous["afterState"],"cancelled")
        self.assertTrue(self.say("那片梧桐叶，你觉得拿来当书签怎么样？"))
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["usage"]["todayMessages"],1)

    def test_activity_ending_after_new_chat_is_saved_without_interrupting(self):
        self.cfg(auto=True,contact=True)
        done=self.pending_call(lambda:self.run_kind("create"))
        self.chat(text="先聊点别的")
        self.fake.next=dict(title="画一片海",text="海面画好啦",followup=True)
        self.assertIsInstance(done(),dict)
        self.assertEqual(self.svc.s["activities"][0]["title"],"画一片海")
        self.assertFalse(self.svc.follow_result())

    def test_no_repeat_after_actual_message_or_while_on_cooldown(self):
        self.cfg(auto=True,contact=True)
        self.fake.next=dict(text="关于栽花的资料。",followup=True)
        self.run_kind("associate")
        self.assertTrue(self.say("你那盆花最近发芽了吗？"))
        self.clock+=60000
        self.fake.next=dict(text="种子发芽啦。",followup=True)
        self.run_kind("create")
        self.assertFalse(self.svc.follow_result())
        self.clock+=mind.HOUR
        self.fake.next=dict(text="写完了一个短篇。",followup=True)
        self.run_kind("goal")
        self.assertFalse(self.say("你那盆花最近发芽了吗！"))
        self.assertEqual(self.svc.s["usage"]["todayMessages"],1)

    def test_auto_summary_daily_quota_and_no_screen_upgrade(self):
        self.cfg(auto=True,contact=True,dailyMessages=1)
        self.fake.next=dict(kind="media",target="status",text="想知道刚才那首歌",decision="execute")
        self.run_kind("phone")
        receipt=self.approve(self.svc.s["requests"][0])
        self.submit(dict(receipt,result="正在播放《白云》"))
        self.assertTrue(self.say("《白云》这个名字让我想起我们聊过的山顶。"))
        self.assertTrue(self.svc.s["messages"][-1]["proactive"])
        self.assertEqual(self.svc.s["usage"]["todayMessages"],1)
        self.assertEqual(self.svc.s["last"]["contact"],self.clock)
        self.clock+=mind.HOUR
        self.fake.next=dict(title="绘画",text="画了一只小猫",followup=True)
        self.run_kind("create")
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["usage"]["todayMessages"],1)

    def test_skip_expiry_disable_restart_and_deletion(self):
        for event in ("pause","switch","delete","new_chat","expiry","restart"):
            self.cfg(phone=True,afterResult=True,paused=False)
            self.battery()
            if event=="pause": self.api("pause",paused=True)
            if event=="switch": self.cfg(afterResult=False)
            if event=="delete": self.api("delete",group="activities",id=self.svc.s["activities"][0]["id"])
            if event=="new_chat": self.chat(text="换个话题吧")
            if event=="expiry": self.clock+=result_chat.FRESH
            if event=="restart": self.svc=service.Service(self.store,self.fake,lambda:self.clock)
            calls=len(self.fake.calls)
            self.assertFalse(self.svc.follow_result(),event)
            self.assertEqual(len(self.fake.calls),calls)
        self.assertFalse(any(m.get("resultOf") for m in self.svc.s["messages"]))

    def test_chat_and_deletion_win_over_late_message(self):
        for event in ("chat","delete","settings"):
            self.battery()
            done=self.pending_call(self.svc.follow_result)
            self.assertFalse(self.svc.follow_result())
            if event=="chat": self.chat(text="先聊别的")
            if event=="delete": self.api("delete",group="requests",id=self.svc.s["requests"][0]["id"])
            if event=="settings": self.cfg(afterResult=False)
            self.fake.next=dict(send=True,text="不应再发送")
            self.assertFalse(done())
            self.assertNotIn("不应再发送",json.dumps(self.svc.s,ensure_ascii=False))

    def test_no_speech_when_silent_or_failed(self):
        self.battery(success=False)
        self.assertFalse(self.svc.follow_result())
        self.battery(info="我的银行卡密码")
        self.assertFalse(self.svc.follow_result())
        self.cfg(quietStart=9,quietEnd=11)
        self.battery()
        self.assertFalse(self.svc.follow_result())
        self.cfg(quietStart=23,quietEnd=8)
        self.assertFalse(self.svc.follow_result())
        self.battery()
        self.fake.failed=True
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"failed")
        self.assertEqual(self.svc.s["requests"][0]["status"],"done")
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["errors"],0)

    def test_photos_only_if_nominated_and_no_image_in_second_prompt(self):
        for nominate in (False,True):
            rec=self.approve(self.create("camera","look","看看我养的花吧"))
            self.fake.next=dict(text="花开了。",followup=nominate)
            self.submit(dict(rec,image=test_native_tools.IMAGE))
            if not nominate:
                self.assertFalse(self.svc.follow_result())
            else:
                self.assertTrue(self.say("要把今天记成第一次开花的日子吗？"))
                self.assertIn("花开了",self.fake.calls[-1])
                self.assertNotIn(test_native_tools.IMAGE,self.fake.calls[-1])
                self.assertIsNone(self.fake.model_calls[-1][2])

    def test_screen_observation_only(self):
        for mode in ("none","failed","answered","stop","weather"):
            item=self.create("screen_task","天气","我晚些时候要出门，能查下天气吗？")
            session=self.api("screen_start","device",requestId=item["id"],approve=True)
            if mode=="stop":
                self.api("screen_stop","device",sessionId=session["sessionId"])
            else:
                self.fake.next=dict(decision="done",summary="预报傍晚有雨",incomplete=mode=="failed",
                                    reply="傍晚记得带伞。" if mode=="answered" else "")
                kw={} if mode=="none" else {"image":"data:image/jpeg;base64,"+test_native_tools.IMAGE}
                self.api("screen_step","device",sessionId=session["sessionId"],**kw)
            self.assertEqual(self.say("你傍晚出门的话，拿把伞吧。"),mode=="weather",mode)
        self.assertIn("预报傍晚有雨",self.fake.calls[-1])
        self.assertNotIn(test_native_tools.IMAGE,self.fake.calls[-1])

    def test_read_search_creation_and_other_discoveries(self):
        self.cfg(auto=True,contact=True,read=True,web=True,interests="天文",dailyMessages=10)
        self.api("book","device",name="测试书",text="测试章节"*500)
        results={"web":("星图上有一颗双星","上次你指给我的那颗星，原来旁边还有个伴。"),
                 "read":("窗台的小麻雀飞走了","这章里那只麻雀，让我想起你阳台上的小家伙了。"),
                 "goal":("和弦进行已经写完","第二个和弦我留了半拍空白，你想试试吗？"),
                 "associate":("从屋檐滴水想到切分节奏","刚才那阵雨让我想给鼓点添个小变化。"),
                 "create":("画了一只橘猫","你说的那种橘色，我试着用在小猫耳朵上了。")}
        for kind in result_chat.ACTIVITIES:
            subject,line=results[kind]
            self.fake.next=dict(title=subject,text=subject,followup=True)
            self.run_kind(kind)
            self.assertTrue(self.say(line),kind)
            self.assertTrue(self.svc.s["messages"][-1]["proactive"])
            self.assertNotIn("example.org/",self.fake.calls[-1])
            self.clock+=mind.HOUR
        self.assertEqual(self.svc.s["usage"]["todayMessages"],5)

    def test_auto_contact_consent_and_explicit_nomination(self):
        for enabled,nominate in ((False,True),(True,False)):
            self.cfg(auto=True,contact=enabled)
            self.fake.next=dict(title="月亮",text="月亮藏在云后",followup=nominate)
            self.run_kind("create")
            self.assertFalse(self.svc.follow_result())
        self.cfg(afterResult=False)
        self.battery()
        self.assertFalse(self.svc.follow_result())

    def test_no_budget_or_doubled_recall(self):
        self.battery()
        self.svc.s["usage"]["todayCalls"]=25
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"limited")
        self.svc.s["usage"]["todayCalls"]=0
        self.battery()
        self.svc.s["usage"]["cost"]=339.999
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"limited")

    def test_previously_disabled_memory_and_migration(self):
        old=self.svc.s
        for key in ("afterResult","laterChecks","messageParts"): old["settings"].pop(key)
        self.store.save(old)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock,random.Random(1))
        self.assertTrue(self.svc.s["settings"]["afterResult"])
        self.assertEqual(self.svc.s["settings"]["messageParts"],6)
        self.assertEqual(self.svc.s["settings"]["laterChecks"],2)
        self.api("impression",category="care",title="对话偏好",text="特别的测试依据")
        self.cfg(remember=False)
        self.battery()
        self.assertTrue(self.say())
        self.assertNotIn("特别的测试依据",self.fake.calls[-1])

    def test_result_parts_have_real_deadlines_events_and_no_draft_leak(self):
        self.battery()
        self.clock+=100  # First response arrives after the receipt notification watermark.
        self.fake.next=dict(send=True,text="带上充电宝吧。",more=[
            dict(text="线也别落在桌上啦。",seconds=3),dict(text="路上慢慢骑。",seconds=7)])
        self.assertTrue(self.svc.follow_result())
        initial=self.api("sync","device")
        self.assertEqual(initial["activities"][0]["afterState"],"queued")
        self.assertEqual(initial["messages"][-1]["text"],"带上充电宝吧。")
        for public in (initial,self.api("admin"),self.svc.events_since(0)):
            self.assertNotIn("线也别",json.dumps(public,ensure_ascii=False))
        self.clock+=2999
        self.assertFalse(self.svc.follow_result())
        self.clock+=1
        self.assertTrue(self.svc.follow_result())
        self.assertFalse(self.svc.follow_result())
        self.clock+=7000
        self.assertTrue(self.svc.follow_result())
        out=self.api("sync","device")
        last=out["messages"][-3:]
        self.assertEqual([m["at"]-last[0]["at"] for m in last],[0,3000,10000])
        self.assertEqual([m["text"] for m in last],["带上充电宝吧。","线也别落在桌上啦。","路上慢慢骑。"])
        self.assertEqual({m["resultOf"] for m in last},{out["activities"][0]["id"]})
        self.assertEqual([e.get("id") for e in self.svc.events_since(initial["seq"]) if e["type"]=="message"],
                         [m["id"] for m in last[1:]])
        self.assertEqual(out["activities"][0]["afterState"],"sent")
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)
        self.assertNotIn("continuation",self.store.read("life"))

    def test_actual_revisit_uses_new_context_and_can_send_more_or_stop(self):
        self.battery()
        self.fake.next=dict(send=True,text="带上电源吧。",more=[dict(text="还有线。",seconds=4)],revisitMinutes=3)
        self.assertTrue(self.svc.follow_result())
        self.clock+=4000
        self.assertTrue(self.svc.follow_result())
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"later")
        self.clock+=179999
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(len(self.fake.calls),2)
        self.svc.s["affect"]["joy"]=.9
        self.clock+=1
        self.fake.next=dict(send=True,text="对了，先把导航路线记下来吧。",revisitMinutes=2)
        self.assertTrue(self.svc.follow_result())
        for text in ("距离当时已过 3 分钟","还有线。","愉快","电量剩余 9%"):
            self.assertIn(text,self.fake.calls[-1])
        self.clock+=120000
        self.fake.next=dict(send=False,revisitMinutes=1)
        self.assertFalse(self.svc.follow_result())
        self.assertNotIn("revisitMinutes",self.fake.calls[-1])
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"sent")
        self.assertEqual(self.svc.s["usage"]["todayCalls"],3)
        self.assertNotIn("continuation",self.svc.s)
        self.assertEqual(self.svc.s["usage"]["todayMessages"],0)

    def test_initial_silence_can_request_a_later_decision_without_predrafting(self):
        self.battery()
        self.fake.next=dict(send=False,revisitMinutes=4)
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"later")
        self.clock+=4*60000
        self.assertTrue(self.say("如果还没出发，可以先充点电。"))
        self.assertEqual(self.svc.s["usage"]["todayCalls"],2)

    def test_chat_pacing_reuses_turn_and_revisits_without_an_activity(self):
        self.cfg(afterResult=False)
        self.chat(text="晚上想看星星",more=[dict(text="阳台上是不是也能看？",seconds=6)],revisitMinutes=1)
        self.assertIn('"more"',self.fake.calls[-1])
        self.clock+=6000
        self.assertTrue(self.svc.follow_result())
        self.assertEqual(len(self.fake.calls),1)
        self.assertEqual(len(self.svc.s["pending"]),1)
        self.assertIn("阳台上",self.svc.s["pending"][0]["assistant"])
        self.assertIn(self.svc.s["messages"][-1]["id"],self.svc.s["pending"][0]["source"])
        self.assertEqual(len(self.svc.s["driveLog"]),1)
        self.clock+=60000
        self.assertTrue(self.say("想起你那副小望远镜了，今晚带着它吗？"))
        self.assertIn("晚上想看星星",self.fake.calls[-1])
        self.assertIn("阳台上是不是",self.fake.calls[-1])
        self.assertNotIn("resultOf",self.svc.s["messages"][-1])
        self.assertFalse(self.svc.s["activities"])
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)

    def test_ordinary_chat_cannot_extend_tools_stop_or_private_text(self):
        parts=[dict(text="我再说一句。",seconds=2)]
        for text in ("停！","我的密码不要记"):
            self.chat(text=text,more=parts,revisitMinutes=1)
            self.assertNotIn("continuation",self.svc.s)
        out=self.chat(dict(kind="battery",target="status",text="让我查看电量"),more=parts,revisitMinutes=1)
        self.assertNotIn("continuation",self.svc.s)
        self.assertEqual(out["requests"][0]["messageId"],out["messages"][-1]["id"])

    def test_user_reply_cancels_queued_and_reconsidering_messages(self):
        self.battery()
        self.fake.next=dict(send=True,text="带上电源。",more=[dict(text="备用线。",seconds=2)])
        self.svc.follow_result()
        self.clock+=1000
        self.chat(text="想看看星星",revisitMinutes=2)
        self.clock+=120000
        done=self.pending_call(self.svc.follow_result)
        self.chat(text="先说别的吧")
        self.fake.next=dict(send=True,text="过时的星图")
        self.assertFalse(done())
        for text in ("备用线","过时的星图"):
            self.assertNotIn(text,json.dumps(self.svc.s,ensure_ascii=False))
        self.assertNotIn("continuation",self.svc.s)

    def test_wake_and_greeting_quota_is_per_bubble_cooldown_is_per_conversation(self):
        self.cfg(auto=True,contact=True,dailyMessages=3)
        self.fake.next=dict(text="早上好。",more=[dict(text="睡得好吗？",seconds=3)],revisitMinutes=2)
        self.run_kind("contact")
        self.clock+=3000
        self.assertTrue(self.svc.follow_result())
        self.assertEqual(len(self.svc.s["driveLog"]),1)
        self.assertEqual(self.svc.s["usage"]["todayMessages"],2)
        self.clock+=120000
        self.fake.next=dict(send=True,text="想起来你今天要去试镜，祝你顺利。",more=[dict(text="加油哦。")],revisitMinutes=1)
        self.assertTrue(self.svc.follow_result())
        self.assertEqual(self.svc.s["usage"]["todayMessages"],3)
        self.assertTrue(all(m["proactive"] for m in self.svc.s["messages"]))
        self.assertNotIn("continuation",self.svc.s)

    def test_autonomous_activity_can_send_two_in_default_daily_allowance(self):
        self.cfg(auto=True,contact=True)
        self.fake.next=dict(title="月亮",text="画好一幅月亮",followup=True)
        self.run_kind("create")
        self.fake.next=dict(send=True,text="画完啦。",more=[dict(text="我把月亮涂成了蓝色。",seconds=3),
                                                     dict(text="再想想。",seconds=2)],revisitMinutes=2)
        self.assertTrue(self.svc.follow_result())
        self.clock+=3000
        self.assertTrue(self.svc.follow_result())
        self.assertEqual(self.svc.s["usage"]["todayMessages"],2)
        self.assertEqual(self.svc.s["last"]["contact"],self.clock)
        self.assertNotIn("continuation",self.svc.s)

    def test_safety_settings_deletion_restart_and_quiet_interrupt_a_burst(self):
        for event in ("delete","quit","switch","restart","quiet"):
            if event=="quiet":
                self.clock=int(mind.date(self.clock).replace(minute=59,second=56).timestamp()*1000)
            self.cfg(afterResult=True,paused=False,quietStart=11,quietEnd=8)
            self.battery()
            self.fake.next=dict(send=True,text="想法 "+event,more=[dict(text="还没发出去。",seconds=6)])
            self.assertTrue(self.svc.follow_result(),event)
            if event=="delete": self.api("delete",group="messages",id=self.svc.s["messages"][-1]["id"])
            if event=="quit": self.api("pause",paused=True)
            if event=="switch": self.cfg(afterResult=False)
            if event=="restart": self.svc=service.Service(self.store,self.fake,lambda:self.clock)
            self.clock+=6000
            self.assertFalse(self.svc.follow_result(),event)
            self.assertNotIn("还没发出去",json.dumps(self.svc.s,ensure_ascii=False))

    def test_owner_bounds_revisit_cost_and_duplicate_filter(self):
        for patch_ in (dict(messageParts=0),dict(messageParts=13),dict(laterChecks=6),dict(laterChecks=True)):
            with self.assertRaises(mind.Fault): self.cfg(**patch_)
        self.cfg(messageParts=2,laterChecks=0)
        self.chat(text="聊聊",more=[dict(text="我很喜欢那个颜色。",seconds=2),dict(text="还有一件事。")],revisitMinutes=1)
        self.clock+=2000
        self.assertTrue(self.svc.follow_result())
        self.assertNotIn("continuation",self.svc.s)
        self.cfg(messageParts=1,laterChecks=1,dailyCalls=1)
        self.battery()
        self.fake.next=dict(send=True,text="记得带上线。",more=[dict(text="额外一条。")],revisitMinutes=1)
        self.assertTrue(self.svc.follow_result())
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"later")
        self.clock+=60000
        calls=len(self.fake.calls)
        self.assertFalse(self.svc.follow_result())
        self.assertEqual(len(self.fake.calls),calls)
        self.assertEqual(self.svc.s["activities"][0]["afterState"],"limited")

    def test_invalid_delays_private_repetition_and_tool_fields_are_never_sent(self):
        for extra in (dict(text="密码是..."),dict(text="让我想想！"),dict(text="控制",request={}),
                      dict(text="快",seconds=True),dict(text="快",seconds=-1),dict(text="慢",seconds=21),
                      dict(text="太长"*100),dict(text="换\n行"),None):
            self.chat(text="看看",more=[extra],revisitMinutes=31)
            self.assertNotIn("continuation",self.svc.s)
        self.chat(text="听说过那条小溪吗",revisitMinutes=29)
        self.clock+=29*60000
        self.fake.next=dict(send=True,text="那条小溪让人想起小时候的夏天。",revisitMinutes=2)
        self.assertTrue(self.svc.follow_result())
        self.assertNotIn("continuation",self.svc.s)

    def test_worker_timed_wait_delivers_once_without_more_model_calls(self):
        self.chat(text="聊聊",more=[dict(text="我想去海边。",seconds=5)])
        waits=[]
        class Done(BaseException): pass
        def wait(timeout=None):
            waits.append(timeout)
            if timeout is None or len(waits)>2: raise Done()
            self.clock+=int(timeout*1000)
        with patch.object(self.svc.result_due,"wait",side_effect=wait):
            with self.assertRaises(Done): self.svc.result_worker()
        self.assertEqual(waits,[5,None])
        self.assertEqual(self.svc.s["messages"][-1]["text"],"我想去海边。")
        self.assertEqual(len(self.fake.calls),1)

if __name__=="__main__": unittest.main()
