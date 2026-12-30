"""Offline simulation and API contract tests. No real model, search or phone requests."""
import copy, io, json, random, tempfile, threading, unittest
from datetime import datetime
from pathlib import Path
from unittest.mock import patch
import mind, service, notebook, server, gateway
from mind import DAY,HOUR,ZONE,Fault

class CompanionName(unittest.TestCase):
    def test_name_priority(self):
        state={"settings":{"name":""}}
        self.assertEqual(notebook.name(state),"Lunacia")
        state["emergingName"]="小朵"
        self.assertEqual(notebook.name(state),"小朵")
        state["settings"]["name"]="初晴"
        self.assertEqual(notebook.name(state),"初晴")

class MultimodalGateway(unittest.TestCase):
    def model(self,protocol):
        return gateway.Gateway(dict(MODEL_ENDPOINT="https://example.invalid/v1/test",MODEL_KEY="test",
            MODEL_ID="model",MODEL_PROTOCOL=protocol,INPUT_CNY_PER_MILLION=2,OUTPUT_CNY_PER_MILLION=4))

    def test_image_protocols_and_quote(self):
        images=[{"mime":"image/png","data":"iVBORw=="},"data:image/jpeg;base64,/9j/"]
        prompt="看图";text={"type":"text","text":prompt}
        for protocol in ("openai","anthropic"):
            api=self.model(protocol)
            plain=api.quote(prompt,1200)
            estimate=api.quote(prompt,1200,images)
            self.assertEqual(plain,api.quote(prompt,1200,[]))
            self.assertAlmostEqual(plain,((len(prompt.encode())+160)*2+4096*4)/1e6)
            self.assertAlmostEqual(estimate-plain,2*1500*2/1e6)
            if protocol=="openai":
                expected=[text,{"type":"image_url","image_url":{"url":"data:image/png;base64,iVBORw=="}},
                          {"type":"image_url","image_url":{"url":images[1]}}]
                response={"choices":[{"message":{"content":'{"text":"好"}'}}]}
            else:
                expected=[{"type":"image","source":{"type":"base64","media_type":"image/png","data":"iVBORw=="}},
                          {"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"/9j/"}},text]
                response={"content":[{"type":"text","text":'{"text":"好"}'}]}
            with patch.object(gateway,"fetch",return_value=response) as fetch:
                result,cost=api.ask(prompt,1200,images=images)
                self.assertEqual(result["text"],"好")
                self.assertEqual(cost,estimate)
                body=fetch.call_args.args[2]
                self.assertEqual(body["messages"],[{"role":"user","content":expected}])
                self.assertEqual(body["max_tokens"],4096)
                api.ask(prompt,5000)
                body=fetch.call_args.args[2]
                self.assertEqual(body["messages"][0]["content"],prompt)
                self.assertEqual(body["max_tokens"],5000)

    def test_image_validation_before_fetch(self):
        import base64
        api=self.model("openai")
        def webp(size):
            return {"mime":"image/webp","data":base64.b64encode(bytes(size)).decode()}
        limit=4*1024*1024
        self.assertGreater(api.quote("图",1200,[webp(limit)]),api.quote("图",1200))
        with patch.object(gateway,"fetch") as fetch:
            for images in ([webp(limit+1)],[webp(limit+3)],[webp(1)]*3,[None],[{}],
                           [{"mime":"image/gif","data":"YWJj"}],["data:text/plain;base64,YWJj"],
                           ["data:image/png,YWJj"],["data:image/png;base64,"],
                           [{"mime":"image/jpeg","data":"not base64!"}],["https://example.org/a.png"]):
                for method in (api.quote,api.ask):
                    with self.assertRaises(Fault): method("图",1200,images)
            fetch.assert_not_called()

class Fake:
    ready=search_ready=True
    model="offline-test"
    search_cost=.015
    def __init__(self):
        self.calls=[];self.next=None;self.gate=None;self.failed=False;self.queries=[]
        self.model_calls=[]
    def quote(self,msg,cap,images=None): return .02
    def ask(self,msg,cap,images=None):
        self.calls.append(msg)
        self.model_calls.append((msg,cap,images))
        if self.gate:
            self.gate[0].set();self.gate[1].wait(3)
        if self.failed: raise Fault("上游服务测试故障",502)
        if self.next is not None:
            n,self.next=self.next,None
            return n,.01
        return dict(title="示例",text="测试内容",user="爱好摄影",self="我在学习",question="下次怎么做？",
                    tone="positive",trait="越来越喜欢天文",newName="小朵",share="ask"),.01
    def public_query(self,interests,recent):
        # Keep the public-query input in the call trace for the original privacy assertions.
        self.calls.append(notebook.dump({"公开兴趣":interests,"已查过":recent}))
        return "天文观测"
    def search(self,q):
        self.queries.append(q)
        return [{"title":"来源","url":"https://example.org/reading","excerpt":"样例"}]

class Fixture(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.file=Path(self.temp.name)/"memory.sqlite"
        self.key=b"x"*32
        self.clock=int(datetime(2026,6,4,10,tzinfo=ZONE).timestamp()*1000)
        self.store=service.Store(self.file,self.key)
        self.fake=Fake()
        self.svc=service.Service(self.store,self.fake,lambda:self.clock,random.Random(99))
        self.tokens={"device":"A"*48,"admin":"B"*48}
        self.app=server.application(self.svc,self.tokens)
    def tearDown(self):
        self.store.close()
        self.temp.cleanup()
    def api(self,op,role="admin",**kw):
        return self.svc.handle({"op":op,**kw},role)
    def post(self,role,data):
        capture=[]
        raw=gateway.encode(data)
        env={"PATH_INFO":"/api","REQUEST_METHOD":"POST","CONTENT_TYPE":"application/json","CONTENT_LENGTH":str(len(raw)),
            "wsgi.input":io.BytesIO(raw),"HTTP_AUTHORIZATION":"Bearer "+self.tokens.get(role,"bad")}
        reply=self.app(env,lambda status,headers:capture.append(status))
        return int(capture[0][:3]), json.loads(b"".join(reply))
    def cfg(self,**kw): return self.api("settings",patch=kw)
    def run_kind(self,k):
        with patch.object(service,"options",return_value=[k]):
            return self.api("wake")
    def test_auth(self):
        for role,op,code in [("device","sync",200),("admin","admin",200),("admin","sync",403),
                             ("device","admin",403),("device","delete",403),("device","pause",403),("unknown","admin",401),
                             ("unknown","sync",401),("device","decision",409),("admin","bad",403)]:
            self.assertEqual(self.post(role,{"op":op})[0],code)
        self.assertNotIn("settings",self.api("sync","device"))
        self.assertFalse(self.fake.calls)
    def test_validate(self):
        for patch_obj in ({"unknown":0},{"monthly":60},{"minGap":600},{"dailyCalls":0},{"age":18},
                          {"auto":"true"},{"quietEnd":-1},{"web":True},{"name":"v"*501}):
            with self.assertRaises(Fault): self.api("settings",patch=patch_obj)
        self.assertEqual(self.api("drives",patch={"bond":89.7})["drives"]["bond"],89.7)
        with self.assertRaises(Fault): self.api("drives",patch={"social":450})
    def test_time(self):
        self.clock+=9*HOUR
        self.assertEqual(self.api("admin")["drives"]["knowledge"],70.5)
        mind.apply_event(self.svc.s,"read",self.clock,{"novel":True,"knowledge":100})
        self.assertEqual(self.api("admin")["drives"]["knowledge"],46.5)
        self.assertFalse(self.svc.tick())
        self.assertFalse(self.fake.calls)
        for _ in range(200):
            self.clock+=HOUR//2
            mind.apply_event(self.svc.s,"chat",self.clock,{"tone":"positive"})
        self.assertTrue(all(0<=v<=100 for v in self.api("admin")["drives"].values()))
    def test_chat_memory(self):
        for i in range(6):
            for _ in range(2): self.api("chat","device",text=f"我喜欢摄影 {i}",nonce=f"test-nonce-{i}")
        self.assertEqual(len(self.fake.calls),6)
        self.assertEqual(len(self.svc.s["messages"]),12)
        self.api("wake")
        self.assertFalse(self.svc.s["pending"])
        self.assertEqual(self.svc.s["memories"][0]["category"],"user")
        self.api("chat","device",text="我的爱好",nonce="test-recall")
        self.assertIn("爱好摄影",self.fake.calls[-1])
        self.api("delete",group="messages",id=self.svc.s["messages"][0]["id"])
        self.assertFalse(self.svc.s["memories"])
    def test_persistence(self):
        self.api("remember",text="PRIVATE_TEST_98",category="user")
        self.api("book","device",text="BOOK_PRIVATE_9211",name="海浪")
        data=self.file.read_bytes()
        for phrase in (b"PRIVATE_TEST_98",b"BOOK_PRIVATE_9211"): self.assertNotIn(phrase,data)
        other=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(other.s["memories"][0]["text"],"PRIVATE_TEST_98")
        self.assertNotIn("PRIVATE_TEST_98",str(self.api("sync","device")))
        self.api("reset",confirm="RESET")
        self.assertIsNone(self.store.read("book"))
        self.assertFalse(self.store.read("life")["memories"])
    def test_dream_and_journal(self):
        self.fake.next={"title":"虚构","text":"火星上飞翔","user":"虚构人物"}
        self.run_kind("dream")
        self.assertFalse(self.svc.s["memories"])
        self.assertNotIn("火星",str(self.api("sync","device")))
        self.run_kind("journal")
        record=self.api("sync","device")["diary"][0]
        self.assertFalse(record["text"])
        self.assertTrue(self.api("share","device",id=record["id"])["diary"][0]["text"])
        self.fake.next={"text":"秘密","title":"标题秘密","share":"private"}
        self.run_kind("journal")
        item=self.api("sync","device")["diary"][0]
        self.assertNotIn("秘密",str(self.api("share","device",id=item["id"])))
        self.assertIn("秘密",str(self.api("admin")))
    def test_control(self):
        self.cfg(phone=True)
        self.fake.next={"text":"请确认","request":{"text":"想了解","kind":"open_app","target":"wechat"}}
        self.api("chat","device",text="打开微信",nonce="test-ctrl1")
        r=self.api("sync","device")["requests"][0]
        with self.assertRaises(Fault): self.api("decision","device",id=r["id"],decision="approve",minutes=11)
        for decision,status in [("approve","approved"),("done","done")]:
            r=self.api("decision","device",id=r["id"],decision=decision,minutes=1)["requests"][0]
            self.assertEqual(r["status"],status)
        with self.assertRaises(Fault): self.api("decision","device",id=r["id"],decision="approve",minutes=1)
        with self.assertRaises(Fault):
            notebook.save_result(self.svc.s,"phone",{"text":"test","kind":"open_app","target":"unknown"},self.clock,{})
        notebook.save_result(self.svc.s,"phone",{"text":"test","kind":"alarms"},self.clock,{})
        self.clock+=3*HOUR
        self.assertEqual(self.api("sync","device")["requests"][0]["status"],"expired")
    def test_web_book_bounds(self):
        self.cfg(interests="天文物理",web=True,read=True)
        self.api("remember",text="私有记忆",category="self")
        self.api("book","device",text="私密书籍"*2000,name="test")
        self.run_kind("read")
        self.assertTrue(0<self.svc.s["book"]["progress"]<100)
        self.run_kind("web")
        self.assertEqual(self.fake.queries,["天文观测"])
        self.assertNotIn("私有记忆",self.fake.calls[-2])
        self.assertNotIn("私密书籍",self.fake.calls[-2])
        self.assertIn("example.org",self.svc.s["activities"][0]["text"])
        for _ in range(2): self.run_kind("read")
        self.assertEqual(self.svc.s["book"]["progress"],100)
        self.assertNotIn("read",mind.options(self.svc.s,self.clock,self.svc.rng,True))
    def test_limit(self):
        self.cfg(auto=True,dailyCalls=1)
        self.run_kind("create")
        with self.assertRaises(Fault): self.run_kind("create")
        self.assertEqual(len(self.fake.calls),1)
        self.api("chat","device",text="hello",nonce="not-auto0")
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)
        self.svc.s["usage"]["cost"]=339.999
        with self.assertRaises(Fault): self.api("chat","device",text="hi",nonce="not-auto1")
        self.assertEqual(len(self.fake.calls),2)
        self.api("reset",confirm="RESET")
        self.assertGreater(self.svc.s["usage"]["cost"],330)
    def test_pause_during_model(self):
        self.cfg(auto=True)
        gate=(threading.Event(),threading.Event())
        self.fake.gate=gate
        result=[]
        def target():
            try: self.run_kind("create")
            except Fault as f: result.append(f.status)
        t=threading.Thread(target=target);t.start()
        self.assertTrue(gate[0].wait(3))
        self.api("pause",paused=True)
        gate[1].set();t.join()
        self.assertEqual(result,[409])
        self.assertFalse(self.svc.s["activities"])
        self.assertFalse(self.svc.s["next"])
    def test_error_backoff(self):
        self.cfg(auto=True)
        self.fake.failed=True
        for _ in range(3):
            with self.assertRaises(Fault): self.run_kind("create")
        self.assertFalse(self.svc.s["settings"]["auto"])
    def test_manual_digest(self):
        for i in range(6):
            self.fake.next={"text":"你好","digest":{"text":"一起看星星","user":"喜欢天文"}}
            self.api("chat","device",text="看星星",nonce="starday0"+str(i))
        self.assertEqual(len(self.fake.calls),6)
        self.assertEqual(self.svc.s["memories"][0]["text"],"喜欢天文")
        self.assertFalse(self.svc.s["pending"])
        self.api("remember",text="喜欢天文",category="user")
        self.api("delete",group="messages",id=self.svc.s["messages"][0]["id"])
        self.assertEqual(self.svc.s["memories"][0]["importance"],98)
        self.assertEqual(self.api("admin")["driveLog"][0]["label"],"聊天")
    def test_storage_failure(self):
        with patch.object(self.store,"save",side_effect=OSError("test")):
            with self.assertRaises(Fault): self.cfg(contact=True)
        self.assertFalse(self.svc.s["settings"]["contact"])
        self.assertTrue(self.svc.s["settings"]["paused"])
    def test_record_limit(self):
        for i in range(120):
            notebook.message(self.svc.s,"assistant","文"*5500,self.clock)
        self.assertLess(len(gateway.encode(self.api("sync","device"))),1_000_000)
    def test_structured_gateway(self):
        with self.assertRaises(Fault): gateway.parse_result('{"text":"half')
        self.assertEqual(gateway.parse_result('{"text":"ok"}')["text"],"ok")
        self.cfg(read=True)
        self.api("book","device",name="test",text="hello")
        self.fake.next={"text":"cut off","_plain":True}
        with self.assertRaises(Fault): self.run_kind("read")
        self.assertEqual(self.svc.s["book"]["progress"],0)
    def test_configured_providers(self):
        for protocol in ("openai","anthropic"):
            api=gateway.Gateway(dict(MODEL_ENDPOINT="https://example.invalid/v1/test",MODEL_KEY="test",
                 MODEL_ID="model",MODEL_PROTOCOL=protocol,INPUT_CNY_PER_MILLION=2,OUTPUT_CNY_PER_MILLION=4))
            self.assertTrue(api.ready)
            body={"content":[{"type":"text","text":"你好"}],"usage":{"input_tokens":90,"output_tokens":20}} if protocol=="anthropic" else {
                "choices":[{"message":{"content":"你好"}}],"usage":{"prompt_tokens":90,"completion_tokens":20}}
            with patch.object(gateway,"fetch",return_value=body):
                answer,fee=api.ask("test",500)
                self.assertEqual(answer["text"],"你好")
                self.assertAlmostEqual(fee,.00026)
            trunc={"content":[{"type":"text","text":'{"text":"完整结果"}'}],"stop_reason":"max_tokens"} if protocol=="anthropic" else {
                "choices":[{"message":{"content":'{"text":"完整结果"}'},"finish_reason":"length"}]}
            with patch.object(gateway,"fetch",return_value=trunc):
                answer,_=api.ask("test",360)
                self.assertEqual(answer["text"],"完整结果")
            self.assertTrue(api.search_ready)
            self.assertEqual(api.search_cost,0.0)
            ddg_html='<a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fa">测试标题</a><a class="result__snippet">测试摘要</a>'
            with patch.object(gateway,"_get_text",return_value=ddg_html):
                found=api.search("天文")
                self.assertEqual(found[0]["url"],"https://example.org/a")
                self.assertEqual(found[0]["title"],"测试标题")
        gem=gateway.Gateway(dict(MODEL_ENDPOINT="https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            MODEL_KEY="gem-key",MODEL_ID="gemini-2.5-flash",MODEL_PROTOCOL="openai",
            INPUT_CNY_PER_MILLION=1,OUTPUT_CNY_PER_MILLION=2))
        self.assertTrue(gem.gemini_search)
        gem_resp={"candidates":[{"content":{"parts":[{"text":"最新新闻摘要"}]},
            "groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://news.example.com/1","title":"Google新闻"}}],
            "groundingSupports":[{"segment":{"text":"关键事实"},"groundingChunkIndices":[0]}]}}]}
        with patch.object(gateway,"fetch",return_value=gem_resp) as mfetch:
            res=gem.search("今日科技")
            self.assertEqual(res[0]["title"],"Google新闻")
            self.assertEqual(res[0]["url"],"https://news.example.com/1")
            self.assertEqual(res[0]["excerpt"],"关键事实")
            self.assertIn("generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",mfetch.call_args[0][0])
    def test_stable_drive_personality(self):
        for i in range(30):
            for j in range(3):
                mind.apply_event(self.svc.s,"create",self.clock,{"tone":"positive"})
            self.clock+=DAY
        self.assertEqual(self.svc.s["inclination"]["creation"],6)
        self.assertEqual(len(self.svc.s["driveLog"]),20)
    def test_month_in_fast_forward(self):
        self.cfg(auto=True,contact=True,web=True,read=True,phone=False,interests="天文",dailyCalls=18)
        self.api("book","device",name="样例",text="星空 "*9000)
        runs=0
        for _ in range(850):
            if self.svc.s["next"]>=int(datetime(2026,7,4,10,tzinfo=ZONE).timestamp()*1000):break
            self.assertGreater(self.svc.s["next"],self.clock)
            self.clock=self.svc.s["next"]
            try: self.svc.tick()
            except Fault as exc: self.assertEqual(exc.status,429)
            self.assertLessEqual(self.svc.s["usage"]["todayCalls"],18)
            self.assertLessEqual(self.svc.s["usage"]["todayMessages"],2)
            self.assertLessEqual(len(self.svc.s["thoughts"]),24)
            self.assertTrue(self.svc.s["settings"]["auto"])
            self.assertFalse(self.svc.s["requests"])
            runs+=1
        for m in self.svc.s["messages"]: self.assertFalse(mind.quiet(self.svc.s["settings"],m["at"]))
        self.assertTrue(self.svc.s["dreams"])
        self.assertTrue(self.svc.s["diary"])
        self.assertTrue(self.svc.s["traits"])
        self.assertGreater(runs,100)
        self.assertEqual(self.svc.s["book"]["progress"],100)
        print("30-day simulation:",runs,"awakenings,",len(self.fake.model_calls),"mock model calls,",len(self.fake.queries),"mock searches")

class PhoneTests(unittest.TestCase):
    setUp=Fixture.setUp
    tearDown=Fixture.tearDown
    api=Fixture.api
    cfg=Fixture.cfg
    post=Fixture.post

    def request(self,kind="screen_task"):
        self.cfg(phone=True)
        self.fake.next=dict(thought="很想去看看",text="可以借手机吗？",
                            request=dict(kind=kind,text="看看朋友的近况",target="wechat"))
        out=self.api("chat","device",text="看看动态",nonce="phone-test-"+str(len(self.fake.calls)))
        m=out["messages"][-1];request=out["requests"][0]
        self.assertEqual(m["role"],"assistant")
        self.assertEqual(m["requestId"],request["id"])
        self.assertEqual(request["messageId"],m["id"])
        self.assertEqual(request["status"],"pending")
        return request["id"]

    def test_reject_and_retry(self):
        self.cfg(personality="嘴硬心软")
        self.api("remember",category="user",text="下午开会")
        rid=self.request()
        again=dict(kind="screen_task",target="微信",text="只看一眼动态")
        self.fake.next=dict(thought="原来在忙",text="好吧，那只看一眼行吗？",request=again,
                            drive_delta={"bond":3},affect_delta={"joy":-.12},drive_reason="想分享")
        before=self.svc.s["drives"]["bond"]
        out=self.api("decision","device",id=rid,decision="reject",reason="  马上发言  ")
        self.assertEqual(len(self.fake.calls),2)
        for phrase in ("嘴硬心软","下午开会","很想去看看","看看朋友的近况","马上发言"):
            self.assertIn(phrase,self.fake.calls[-1])
        retry,original=out["requests"]
        self.assertEqual((original["status"],original["rejectReason"]),("rejected","马上发言"))
        self.assertEqual(retry["status"],"pending")
        m=out["messages"][-1]
        self.assertEqual((m["text"],m["requestId"]),("好吧，那只看一眼行吗？",retry["id"]))
        self.assertEqual(m["id"],retry["messageId"])
        self.assertNotIn("原来在忙",str(out))
        admin=self.api("admin")
        self.assertEqual(admin["thoughtLog"][0]["kind"],"phone_reject")
        self.assertEqual(admin["driveLog"][0]["reason"],"想分享")
        self.assertEqual(admin["drives"]["bond"],before+3)
        self.assertEqual(self.svc.s["affect"]["joy"],-.12)
        self.fake.next=dict(text="好，等你忙完。",request=again)
        last=self.api("decision","device",id=retry["id"],decision="reject")
        self.assertEqual([x["status"] for x in last["requests"]],["rejected","rejected"])
        self.assertEqual(last["requests"][0]["rejectReason"],"")
        self.assertNotIn("requestId",last["messages"][-1])
        with self.assertRaises(Fault): self.api("decision","device",id=rid,decision="reject")
        self.assertEqual(len(self.fake.calls),3)

    def test_rejection_is_durable(self):
        for reason in ("failed","busy","unconfigured","budget"):
            with self.subTest(reason=reason):
                rid=self.request()
                if reason=="failed": self.fake.failed=True
                if reason=="busy": self.svc.busy="正在回复"
                if reason=="unconfigured": self.fake.ready=False
                if reason=="budget": self.svc.s["usage"]["cost"]=339.999
                count=len(self.fake.calls)
                status,out=self.post("device",dict(op="decision",id=rid,decision="reject",reason=reason))
                self.assertEqual(status,200)
                self.assertEqual(len(self.fake.calls),count+int(reason=="failed"))
                self.assertEqual(out["requests"][0]["status"],"rejected")
                saved=self.store.read("life")["requests"][0]
                self.assertEqual((saved["id"],saved["status"],saved["rejectReason"]),(rid,"rejected",reason))
                self.fake.failed=False;self.svc.busy=None;self.fake.ready=True

    def test_approval_defaults_and_scope(self):
        for kind,minutes in (("open_app",5),("screen_task",8)):
            rid=self.request(kind)
            for invalid in (0,11,False,1.5,None):
                with self.assertRaises(Fault):
                    self.api("decision","device",id=rid,decision="approve",minutes=invalid)
            approved=self.api("decision","device",id=rid,decision="approve")["requests"][0]
            self.assertEqual(approved["expires"],self.clock+minutes*60000)
            if kind=="open_app":
                with self.assertRaises(Fault): self.api("screen_start","device",requestId=rid)
                self.api("decision","device",id=rid,decision="revoke")
            else:
                out=self.api("screen_start","device",requestId=rid,goal="替换目标",target="其它应用")
                self.assertEqual(out["screen"]["goal"],approved["text"])
                self.assertEqual(out["screen"]["target"],approved["target"])

    def start(self):
        self.cfg(phone=True)
        return self.api("screen_start","device",goal="逛一逛")["sessionId"]

    def step(self,sid,result,**fields):
        self.fake.next=result
        return self.api("screen_step","device",sessionId=sid,**fields)

    def test_screen_session(self):
        rid=self.request()
        for approve in (False,1,"true"):
            with self.assertRaises(Fault): self.api("screen_start","device",requestId=rid,approve=approve)
        out=self.api("screen_start","device",requestId=rid,approve=True)
        sid=out["sessionId"]
        current=out["screen"]
        self.assertEqual(current,dict(sessionId=sid,requestId=rid,goal="看看朋友的近况",target="wechat",
            startedAt=self.clock,round=0,maxRounds=30,maxDurationMs=480000,status="running",steps=[],pendingPrompt=None))
        self.assertEqual(out["requests"][0]["status"],"approved")
        with self.assertRaises(Fault): self.api("screen_start","device")
        with self.assertRaises(Fault): self.api("screen_step","device",sessionId="wrong")
        image={"mime":"image/png","data":"iVBORw=="}
        action=dict(type="open_app",target="微信")
        with patch.object(self.fake,"quote",wraps=self.fake.quote) as quote:
            out=self.step(sid,dict(thought="先翻动态",decision="act",action=action,caption="打开微信"),
                          image=image,pkg="com.tencent.mm",appLabel="微信",nodes=[{"text":"密码与支付"}],
                          screen={"width":1080})
            self.assertEqual(quote.call_args.kwargs["images"],[image])
        msg,cap,pictures=self.fake.model_calls[-1]
        self.assertEqual((cap,pictures),(1200,[image]))
        for field in ("com.tencent.mm","微信","密码与支付","1080","send_message","payment","付款","通讯软件"):
            self.assertIn(field,msg)
        self.assertEqual((out["decision"],out["action"]),("act",action))
        self.assertNotIn("密码与支付",str(self.store.read("life")))
        self.assertNotIn(image["data"],str(self.store.read("life")))
        out=self.step(sid,dict(decision="ask",caption="想看哪一条？"),lastActionResult="打开成功")
        self.assertIn("打开成功",self.fake.calls[-1])
        self.assertEqual(out["screen"]["pendingPrompt"]["decision"],"ask")
        self.assertIsNone(out["action"])
        out=self.step(sid,dict(decision="confirm",confirm_kind="send_message",caption="给小林发问候？",
                               action={"type":"click"}),userReply="第一条")
        self.assertIn("第一条",self.fake.calls[-1])
        self.assertIn("想看哪一条",self.fake.calls[-1])
        self.assertEqual((out["decision"],out["confirm_kind"],out["action"]),("confirm","send_message",None))
        out=self.step(sid,dict(decision="act",action={"type":"back"}),confirmed=False,userReply="只看不发")
        self.assertIn('"confirmed":false',self.fake.calls[-1])
        self.assertIn("只看不发",self.fake.calls[-1])
        self.assertEqual(out["screen"]["status"],"running")
        self.assertEqual(out["action"]["type"],"back")
        self.assertIsNone(out["screen"]["pendingPrompt"])
        finish=dict(thought="知道近况了",decision="done",summary="看了朋友的动态",reply="他在旅行呢",
                    drive_delta={"curiosity":-80},affect_delta={"energy":.7},drive_reason="好奇心得到满足")
        before=self.svc.s["drives"]["curiosity"]
        out=self.step(sid,finish)
        self.assertEqual((out["decision"],out["screen"]["status"],out["requests"][0]["status"]),("done","done","done"))
        self.assertEqual((out["thought"],out["drive_reason"]),(finish["thought"],finish["drive_reason"]))
        self.assertEqual((out["drive_delta"],out["affect_delta"]),({"curiosity":-25},{"energy":.35}))
        self.assertEqual(len(out["screen"]["steps"]),5)
        self.assertEqual(out["requests"][0]["result"],finish["summary"])
        self.assertEqual(out["activities"][0]["text"],finish["summary"])
        self.assertEqual(out["messages"][-1]["text"],finish["reply"])
        self.assertNotIn("知道近况了",str(self.api("sync","device")))
        admin=self.api("admin")
        self.assertEqual(admin["thoughtLog"][0]["kind"],"screen_step")
        self.assertEqual(admin["thoughtLog"][0]["drive_reason"],finish["drive_reason"])
        self.assertEqual(admin["drives"]["curiosity"],before-25)
        self.assertEqual(self.svc.s["affect"]["energy"],.35)
        memory=admin["memories"][0]
        self.assertEqual((memory["category"],memory["text"]),("episode",finish["summary"]))
        self.assertEqual(memory["source"],[out["activities"][0]["id"]])
        self.assertEqual(len(self.fake.model_calls),6)
        self.assertAlmostEqual(admin["usage"]["cost"],.06)

    def test_confirmation_is_scoped(self):
        sid=self.start()
        charge=dict(type="tap",x=2,y=3)
        new_charge=dict(type="tap",x=8,y=9)
        payment=dict(decision="act",action=charge,confirm_kind="payment",caption="支付 12 元给书店？")
        out=self.step(sid,payment)
        self.assertEqual((out["decision"],out["confirm_kind"],out["action"]),("confirm","payment",None))
        self.assertNotIn("proposal",out["screen"]["pendingPrompt"])
        with self.assertRaises(Fault): self.api("screen_step","device",sessionId=sid)
        self.assertEqual(len(self.fake.calls),1)
        out=self.step(sid,dict(decision="act",action=charge),confirmed=False)
        self.assertEqual(out["decision"],"confirm")
        self.assertIsNone(out["action"])
        changed=dict(payment,action=new_charge,caption="改为支付 15 元？")
        out=self.step(sid,changed,confirmed=True)
        self.assertEqual(out["decision"],"confirm")
        self.assertIsNone(out["action"])
        out=self.step(sid,changed,confirmed=True)
        self.assertIn('"confirmed":true',self.fake.calls[-1])
        self.assertEqual((out["decision"],out["action"]),("act",new_charge))
        self.assertIsNone(out["screen"]["pendingPrompt"])
        out=self.step(sid,changed)
        self.assertEqual(out["decision"],"confirm")
        out=self.step(sid,dict(decision="act",action={"type":"home"}),confirmed=False)
        self.assertEqual(out["decision"],"act")
        out=self.step(sid,dict(decision="confirm",caption="搜一下？",confirm_kind="search"))
        self.assertEqual((out["decision"],out["confirm_kind"]),("ask",""))

    def test_screen_permissions_and_action_types(self):
        self.assertEqual(self.post("admin",dict(op="screen_start"))[0],403)
        with self.assertRaises(Fault): self.api("screen_start","device")
        self.cfg(phone=True,paused=True)
        with self.assertRaises(Fault): self.api("screen_start","device")
        self.cfg(paused=False)
        sid=self.start()
        self.svc.s["usage"]["cost"]=339.999
        with self.assertRaises(Fault) as err: self.api("screen_step","device",sessionId=sid)
        self.assertEqual(err.exception.status,429)
        self.assertFalse(self.fake.calls)
        self.svc.s["usage"]["cost"]=0
        for invalid in ({"decision":"shell"},{"decision":"act","action":{"type":"shell"}},
                        {"decision":"act","action":{"type":"tap","x":float("nan")}}):
            with self.assertRaises(Fault): self.step(sid,invalid)
        self.assertEqual(self.svc.s["screen"]["round"],0)
        for kind in ("open_app","click","tap","input","scroll_forward","scroll_backward","back","home","wait"):
            act={"type":kind}
            self.assertEqual(self.step(sid,dict(decision="act",action=act))["action"],act)
        self.cfg(phone=False,remember=False)
        self.assertEqual(self.svc.s["screen"]["status"],"done")
        self.assertFalse(self.svc.s["memories"])

    def test_screen_limits_and_stop(self):
        sid=self.start()
        for i in range(30):
            out=self.step(sid,dict(decision="act",action={"type":"wait"}))
            self.assertEqual(out["decision"],"act" if i<29 else "done")
        self.assertEqual(out["screen"]["round"],30)
        self.assertIsNone(out["action"])
        self.assertIn("30",out["summary"])
        self.assertEqual(self.api("screen_step","device",sessionId=sid)["decision"],"done")
        self.assertEqual(len(self.fake.calls),30)
        self.assertEqual(len(self.svc.s["activities"]),1)
        rid=self.request()
        sid=self.api("screen_start","device",requestId=rid,approve=True)["sessionId"]
        self.clock+=480000
        self.svc.tick()
        self.assertEqual(self.store.read("life")["screen"]["status"],"done")
        out=self.api("screen_step","device",sessionId=sid)
        self.assertIn("8 分钟",out["summary"])
        self.assertEqual((out["requests"][0]["status"],out["decision"]),("done","done"))
        self.assertEqual(len(self.fake.calls),31)
        self.cfg(remember=False)
        memories=copy.deepcopy(self.svc.s["memories"])
        sid=self.start()
        self.step(sid,dict(decision="ask",caption="继续吗？"))
        stopped=self.api("screen_stop","device",sessionId=sid,reason="先休息")
        self.assertEqual(stopped["decision"],"done")
        self.assertEqual(stopped["activities"][0]["text"],"先休息")
        self.assertIsNone(stopped["screen"]["pendingPrompt"])
        self.assertEqual(self.svc.s["memories"],memories)
        self.assertEqual(self.api("screen_stop","device",sessionId=sid)["activities"],stopped["activities"])

    def test_screen_abort_before_and_during_model(self):
        sid=self.start()
        def stop(*args,**kw):
            self.api("screen_stop","device",sessionId=sid)
            return .02
        with patch.object(self.fake,"quote",side_effect=stop):
            out=self.api("screen_step","device",sessionId=sid,image="data:image/png;base64,iVBORw==")
        self.assertEqual(out["decision"],"done")
        self.assertFalse(self.fake.calls)
        self.assertEqual(self.svc.s["usage"]["cost"],0)
        sid=self.start()
        self.fake.gate=(threading.Event(),threading.Event())
        self.fake.next=dict(decision="done",summary="迟到结果",reply="过期回复",thought="过期独白")
        result=[]
        thread=threading.Thread(target=lambda:result.append(self.post("device",dict(op="screen_step",sessionId=sid))))
        thread.start()
        try:
            self.assertTrue(self.fake.gate[0].wait(2))
            self.api("screen_stop","device",sessionId=sid,reason="马上停止")
        finally:
            self.fake.gate[1].set()
            thread.join(3)
        self.assertEqual(result[0][0],200)
        self.assertEqual(result[0][1]["summary"],"马上停止")
        self.assertNotIn("过期",str(self.api("admin")))
        self.assertNotIn("迟到结果",str(self.store.read("life")))
        self.assertAlmostEqual(self.svc.s["usage"]["cost"],.01)

class ThoughtTests(unittest.TestCase):
    setUp=Fixture.setUp
    tearDown=Fixture.tearDown
    api=Fixture.api
    run_kind=Fixture.run_kind

    def test_screen_history_does_not_seed_autonomous_writing(self):
        self.api("settings",patch={"phone":True})
        sid=self.api("screen_start","device",goal="找一条视频")["sessionId"]
        self.fake.next=dict(decision="done",summary="已到达天文观测搜索页",thought="停在旧窗口")
        self.api("screen_step","device",sessionId=sid)
        self.assertNotIn("本轮没有手机截图",self.fake.calls[-1])
        s=self.svc.s
        self.assertTrue(any("天文观测" in m["text"] for m in s["memories"]))
        old=mind.row("上次的笔记","目前还在旧页面",self.clock,kind="associate")
        s["activities"].insert(0,old)
        mind.remember(s,"self","我在等旧页面更新",self.clock,source=[old["id"]])
        s["workingThoughts"].insert(0,dict(kind="create",at=self.clock,thought="重复描述旧页面"))
        self.svc.store.save(s)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock,random.Random(99))
        self.clock+=HOUR
        for kind in ("create","associate","goal","create"):
            self.fake.next=dict(title="暂时没有新想法",skip=True,thought="无变化")
            out=self.run_kind(kind)
            msg=self.fake.calls[-1]
            self.assertIn("本轮没有手机截图",msg)
            for phrase in ("天文观测","停在旧窗口","旧页面","无变化"):
                self.assertNotIn(phrase,msg)
            self.assertEqual(len(out["activities"]),2)
            self.assertEqual(out["activity"],"安静休息")
            self.assertIsNone(self.fake.model_calls[-1][2])
            self.clock+=HOUR
        self.assertEqual(len(self.fake.model_calls),5)
        self.assertEqual(out["usage"]["todayCalls"],4)
        self.api("chat","device",text="之前搜索过什么？",nonce="old-search")
        msg=self.fake.calls[-1]
        for phrase in ("历史手机操作结果","天文观测","2026-06-04 10:00","本轮没有手机截图"):
            self.assertIn(phrase,msg)
        self.assertNotIn("停在旧窗口",msg)

    def test_isolate_material_and_stale_thoughts(self):
        s=self.svc.s
        s["workingThoughts"]=[dict(kind="chat",thought="近期灵感",at=self.clock),
                              dict(kind="screen_step",thought="旧屏幕",at=self.clock),
                              dict(kind="chat",thought="过时想法",at=self.clock-DAY)]
        for kind in ("compress","read","web","create","contact","journal","phone"):
            msg=notebook.prompt(s,kind,self.clock,random.Random(2),{"内容":"独立材料"})
            self.assertNotIn("旧屏幕",msg)
            self.assertNotIn("过时想法",msg)
            if kind in ("read","web","compress"): self.assertNotIn("近期灵感",msg)
            else: self.assertIn("近期灵感",msg)

    def test_unobserved_screen_preambles_are_not_activities(self):
        for kind,text in (("create","今天下午，我这边还是安静地停在“天文观测”的搜索页上。"),
                          ("goal","过了一会儿，我这边还一直停在搜索列表页上。"),
                          ("associate","刚过整点，页面还停在“天文观测”的搜索结果列表上。"),
                          ("create","刚才搜了视频，目前还停在结果列表页。")):
            self.fake.next=dict(text=text,self="等在原地",question="下一步呢？")
            self.run_kind(kind)
        for key in ("activities","memories","thoughts"):
            self.assertFalse(self.svc.s[key])
        self.fake.next=dict(text="上次在搜索结果里看到的星图，让我想起了另一片夜空。")
        self.assertEqual(len(self.run_kind("associate")["activities"]),1)

    def test_repeated_draft_is_rest_and_preserves_goal(self):
        original="从搜索结果中挑三条不同的演奏，比较右手发力方式和录音效果。"
        self.fake.next=dict(text=original,title="初稿",question="写一段练习")
        one=self.run_kind("create")
        self.clock+=HOUR
        self.fake.next=dict(text="今天，"+original,title="换一个标题",question="又一条",thought="无新内容",self="重复的偏好")
        two=self.run_kind("goal")
        self.assertEqual(two["activity"],"安静休息")
        for key in ("activities","thoughts","memories","workingThoughts"):
            self.assertEqual(two[key],one[key])
        self.assertEqual(self.svc.s["last"]["goal"],self.clock)
        self.assertEqual(two["usage"]["todayCalls"],2)
        self.fake.next=dict(text="先跟节拍器弹四个空弦音，再把重音移到第二拍。",question="写一段练习")
        three=self.run_kind("goal")
        self.assertEqual(len(three["activities"]),2)
        self.assertFalse(three["thoughts"])

    def test_single_reaction_and_call(self):
        for i in range(6):
            impact=dict(drive_delta={"knowledge":25 if i==5 else 0},affect_delta={"joy":.35 if i==5 else 0})
            self.fake.next=dict(text="收到",thought="心情"+str(i),
                                digest=dict(text="摘要",reflection="喜欢一起写诗",**impact),**impact)
            self.api("chat","device",text="写点东西",nonce="one-call-"+str(i))
        self.assertIn("reflection",self.fake.calls[-1])
        self.assertNotIn("心情0",self.fake.calls[-1])
        self.assertIn("心情4",self.fake.calls[-1])
        self.assertIn(("self","喜欢一起写诗"),[(m["category"],m["text"]) for m in self.svc.s["memories"]])
        self.assertEqual(self.svc.s["drives"]["knowledge"],mind.INITIAL["knowledge"]+25)
        self.assertEqual(self.svc.s["affect"]["joy"],.35)
        self.assertEqual(len(self.fake.model_calls),6)
        self.api("settings",patch={"web":True,"interests":"音乐、物理"})
        with patch.object(service,"options",return_value=["web","create","goal"]):
            self.api("wake")
        self.assertEqual(len(self.fake.model_calls),7)
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)
        self.assertEqual(len(self.fake.queries),1)
        api=gateway.Gateway({})
        self.assertEqual(api.public_query("音乐、物理",["音乐"]),"物理")

    def test_upgrade_and_restart(self):
        old=self.store.read("life")
        del old["workingThoughts"],old["screen"]
        old["settings"]["phone"]=True
        old["driveLog"]=[dict(at=self.clock,label="聊天",changes={})]
        old["usage"]["cost"]=12.3
        self.store.save(old)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        admin=self.api("admin")
        self.assertEqual(admin["driveLog"][0]["reason"],"")
        self.assertEqual(admin["workingThoughts"],[])
        self.assertEqual(admin["usage"]["cost"],12.3)
        sid=self.api("screen_start","device",goal="读新闻")["sessionId"]
        self.fake.next=dict(decision="ask",caption="看哪个频道？",thought="想看科技")
        self.api("screen_step","device",sessionId=sid)
        self.svc=service.Service(self.store,self.fake,lambda:self.clock)
        self.assertEqual(self.api("admin")["workingThoughts"][0]["thought"],"想看科技")
        self.assertNotIn("想看科技",str(self.api("sync","device")))
        self.fake.next=dict(decision="done",summary="读了科技新闻")
        out=self.api("screen_step","device",sessionId=sid,userReply="科技频道")
        self.assertIn("看哪个频道",self.fake.calls[-1])
        self.assertEqual(out["screen"]["status"],"done")
        self.assertEqual(out["activities"][0]["text"],"读了科技新闻")

    def test_daily_private_log_and_reset(self):
        logs=self.file.parent/"logs"
        self.assertEqual(self.svc.log_dir,logs.resolve())
        self.clock=int(datetime(2026,6,4,23,59,59,tzinfo=ZONE).timestamp()*1000)
        first=logs/"thoughts-2026-06-04.jsonl"
        second=logs/"thoughts-2026-06-05.jsonl"
        reason="对星空的好奇"*30
        self.fake.next=dict(thought="只留在心里\n第二行",text="今晚看星星吧",summary="约好观星",
                            drive_delta={"curiosity":90},affect_delta={"joy":.9},drive_reason=reason)
        device=self.api("chat","device",text="晚上做什么",nonce="thought-0")
        self.assertEqual(device["messages"][-1]["text"],"今晚看星星吧")
        replay=self.api("chat","device",text="晚上做什么",nonce="thought-0")
        for view in (device,replay,self.api("sync","device")):
            for key in ("thoughtLog","workingThoughts","driveLog"): self.assertNotIn(key,view)
            self.assertNotIn("只留在心里",str(view))
            self.assertNotIn(reason[:160],str(view))
        rows=first.read_text(encoding="utf8").splitlines()
        self.assertEqual(len(rows),1)
        entry=json.loads(rows[0])
        self.assertEqual(entry,dict(at=self.clock,time=mind.date(self.clock).isoformat(),kind="chat",
            thought="只留在心里\n第二行",summary="约好观星",drive_delta={"curiosity":25},
            affect_delta={"joy":.35},drive_reason=reason[:160]))
        admin=self.api("admin")
        self.assertEqual(admin["thoughtLog"],[entry])
        self.assertEqual(admin["driveLog"][0]["reason"],reason[:160])
        self.clock+=1000
        self.assertEqual(self.api("admin")["thoughtLog"],[])
        self.fake.next=dict(thought="星河像一条缎带",text="星河入梦",question="再写一首诗")
        admin=self.run_kind("create")
        self.assertEqual(len(self.fake.calls),2)
        self.assertIn("只留在心里",self.fake.calls[-1])
        self.assertEqual(admin["thoughtLog"],[json.loads(second.read_text(encoding="utf8"))])
        self.assertEqual(admin["thoughtLog"][0]["kind"],"create")
        self.assertEqual([r["text"] for r in admin["thoughts"]],["再写一首诗"])
        self.fake.next=dict(thought="这次用短句",text="清风送晚星")
        self.assertEqual(self.run_kind("goal")["thoughts"],[])
        self.assertIn("再写一首诗",self.fake.calls[-1])
        other=logs/"other.jsonl"
        other.write_text("保留",encoding="utf8")
        cleared=self.api("reset",confirm="RESET")
        self.assertFalse(cleared["workingThoughts"] or cleared["thoughtLog"])
        self.assertFalse(first.exists() or second.exists())
        self.assertEqual(other.read_text(encoding="utf8"),"保留")

    def test_thought_window_and_recent_log(self):
        self.api("settings",patch={"remember":False})
        thoughts=[f"独白{i:02d}·"+"想"*200+"私密结尾" for i in range(32)]
        for i,thought in enumerate(thoughts):
            self.fake.next=dict(thought=thought,text="好的")
            self.api("chat","device",text="嗨",nonce=f"thought-{i}")
            self.clock+=100
        self.assertEqual(len(self.fake.calls),len(thoughts))
        prompt=self.fake.calls[-1]
        for thought in thoughts[-3:-1]: self.assertIn(thought[:180],prompt)
        for thought in thoughts[:-4]: self.assertNotIn(thought[:5],prompt)
        self.assertNotIn("私密结尾",prompt)
        admin=self.api("admin")
        self.assertEqual([x["thought"] for x in admin["workingThoughts"]],[x[:180] for x in reversed(thoughts[-3:])])
        self.assertEqual([x["thought"] for x in admin["thoughtLog"]],list(reversed(thoughts[-30:])))
        saved=self.store.read("life")
        self.assertEqual(saved["workingThoughts"],admin["workingThoughts"])
        self.assertNotIn("私密结尾",str(saved))
        self.assertEqual(saved["thoughts"],[])
        self.assertEqual(len((self.svc.log_dir/"thoughts-2026-06-04.jsonl").read_bytes().splitlines()),32)

    def test_model_deltas_and_limits(self):
        s=self.svc.s
        before=s["drives"].copy()
        settings=s["settings"].copy();usage=s["usage"].copy()
        reaction=dict(drive_delta={"knowledge":200,"social":-90,"bond":True,"unknown":5,
                                   "rest":float("nan"),"monthly":-50,"beauty":"2"},
                      affect_delta={"energy":-9,"joy":4,"bond":-3},drive_reason="专心学习",
                      tone="negative",novel=True,settings={"monthly":1},usage={"cost":-100})
        mind.apply_event(s,"chat",self.clock,reaction)
        self.assertEqual(s["drives"],dict(before,knowledge=before["knowledge"]+25,social=before["social"]-25))
        self.assertEqual(s["affect"],{"joy":.35,"energy":-.35})
        self.assertEqual(s["driveLog"][0]["reason"],"专心学习")
        for _ in range(3): mind.apply_event(s,"chat",self.clock,reaction)
        self.assertEqual((s["drives"]["knowledge"],s["drives"]["social"]),(100,0))
        self.assertEqual(s["affect"],{"joy":1,"energy":-1})
        self.assertEqual(s["settings"],settings)
        self.assertEqual(s["usage"],usage)

    def test_delta_fallback(self):
        for invalid in (None,[],{},{"social":True,"bond":float("inf"),"joy":"1","energy":float("nan")}):
            s=mind.initial(self.clock)
            mind.apply_event(s,"chat",self.clock,dict(drive_delta=invalid,affect_delta=invalid,
                                                      novel=True,tone="positive"))
            expected=mind.INITIAL.copy()
            for key,change in mind.EFFECTS["chat"].items(): expected[key]+=change
            expected["curiosity"]+=4
            self.assertEqual(s["drives"],expected)
            self.assertEqual(s["affect"],{"joy":.13,"energy":.12})
        s=mind.initial(self.clock)
        mind.apply_event(s,"chat",self.clock,dict(drive_delta={"bond":0},tone="negative"))
        self.assertEqual(s["drives"],mind.INITIAL)
        self.assertEqual(s["affect"]["joy"],-.1)
        mind.apply_event(s,"chat",self.clock,dict(affect_delta={"energy":.1},tone="positive"))
        self.assertEqual(s["drives"]["bond"],mind.INITIAL["bond"]+mind.EFFECTS["chat"]["bond"])
        self.assertEqual(s["affect"],{"joy":-.1,"energy":.1})

class EventTests(unittest.TestCase):
    setUp=Fixture.setUp
    tearDown=Fixture.tearDown
    api=Fixture.api

    def events(self,role="device",query="once=1",last=None,code=200,method="GET"):
        capture=[]
        env={"PATH_INFO":"/api/events","REQUEST_METHOD":method,"QUERY_STRING":query}
        if role: env["HTTP_AUTHORIZATION"]="Bearer "+self.tokens.get(role,"bad")
        if last is not None: env["HTTP_LAST_EVENT_ID"]=str(last)
        output=self.app(env,lambda status,headers:capture.append((int(status[:3]),dict(headers))))
        status,headers=capture[0]
        self.assertEqual(status,code)
        if status==200:
            self.assertEqual(headers["Content-Type"],"text/event-stream; charset=utf-8")
            self.assertNotIn("Content-Length",headers)
        else:
            self.assertFalse(json.loads(b"".join(output))["ok"])
        return output

    def decode_events(self,output):
        raw=b"".join(output).decode("utf8")
        self.assertTrue(raw.endswith("\n\n"))
        result=[]
        for frame in raw.split("\n\n")[:-1]:
            if frame==": ping": continue
            fields=dict(line.split(": ",1) for line in frame.splitlines())
            data=json.loads(fields["data"])
            self.assertEqual(str(data["seq"]),fields["id"])
            self.assertEqual(data["type"],fields["event"])
            result.append(data)
        return result

    def test_event_auth_and_proxy(self):
        self.events(None,"once=1&token="+self.tokens["device"],code=401)
        self.events("invalid",code=401)
        self.events(method="POST",code=405)
        for since in ("-1","abc","1&since=2"):
            self.events(query="once=1&since="+since,code=400)
        self.events(last="bad",code=400)
        proxy=Path(server.__file__).with_name("Caddyfile").read_text(encoding="utf8")
        self.assertRegex(proxy,r"reverse_proxy\s+companion:8787\s*\{\s*flush_interval\s+-1\s*\}")

    def test_event_replay(self):
        self.api("settings",patch={"phone":True})
        self.fake.next={"text":"请确认","thought":"私有心流","request":{"kind":"screen_task","text":"看天气"}}
        answer=self.api("chat","device",text="天气如何",nonce="event-test")
        self.api("screen_start","device",requestId=answer["requests"][0]["id"],approve=True)
        events=self.decode_events(self.events())
        self.assertTrue({"message","request","state","screen"}<={x["type"] for x in events})
        self.assertNotIn("私有心流",str(events))
        ids=[x["seq"] for x in events]
        self.assertEqual(ids,sorted(set(ids)))
        query="once=1&since="+str(ids[0])
        self.assertEqual(self.decode_events(self.events("admin",query,last=ids[-1])),events[1:])
        self.assertEqual(self.decode_events(self.events(last=ids[0])),events[1:])
        with patch.object(self.svc,"events_since",wraps=self.svc.events_since) as read:
            self.assertEqual(self.decode_events(self.events(last=ids[-1])),[])
            read.assert_called_once_with(ids[-1],0)

    def test_event_live_stream(self):
        # A quiet stream flushes a heartbeat, then wakes as soon as a POST commits.
        stream=self.events(query="")
        self.addCleanup(stream.close)
        self.assertEqual(next(stream),b": ping\n\n")
        ready=threading.Event()
        read=self.svc.events_since
        def waiting(since,timeout):
            ready.set()
            return read(since,min(timeout,3))
        frames=[]
        with patch.object(self.svc,"events_since",side_effect=waiting):
            reader=threading.Thread(target=lambda:frames.append(next(stream)))
            reader.start()
            self.assertTrue(ready.wait(2))
            self.api("settings",patch={"name":"小朵"})
            reader.join(2)
            self.assertFalse(reader.is_alive())
        self.assertEqual(self.decode_events(frames)[0]["type"],"state")
        with patch.object(self.svc,"events_since",return_value=[]) as read:
            self.assertEqual(next(stream),b": ping\n\n")
            self.assertGreater(read.call_args[0][1],0)

    def test_event_ring(self):
        for i in range(105):
            self.api("drives",patch={"bond":i%101})
        events=self.decode_events(self.events())
        self.assertEqual(len(events),100)
        ids=[x["seq"] for x in events]
        self.assertEqual(ids,sorted(set(ids)))

if __name__=="__main__": unittest.main(verbosity=2)
