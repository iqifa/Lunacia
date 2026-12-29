"""Offline simulation and API contract tests. No real model, search or phone requests."""
import copy, io, json, random, tempfile, threading, unittest
from datetime import datetime
from pathlib import Path
from unittest.mock import patch
import mind, service, notebook, server, gateway
from mind import DAY,HOUR,ZONE,Fault

class Fake:
    ready=search_ready=True
    model="offline-test"
    search_cost=.015
    def __init__(self):
        self.calls=[];self.next=None;self.gate=None;self.failed=False;self.queries=[]
    def quote(self,msg,cap): return .02
    def ask(self,msg,cap):
        self.calls.append(msg)
        if self.gate:
            self.gate[0].set();self.gate[1].wait(3)
        if self.failed: raise Fault("上游服务测试故障",502)
        if self.next is not None:
            n,self.next=self.next,None
            return n,.01
        if "从候选行动" in msg: return {"choice":"invalid"},.002
        if "公开检索词" in msg: return {"text":"天文观测"},.005
        return dict(title="示例",text="测试内容",user="爱好摄影",self="我在学习",question="下次怎么做？",
                    tone="positive",trait="越来越喜欢天文",newName="小朵",share="ask"),.01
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
        print("30-day simulation:",runs,"awakenings,",len(self.fake.calls),"mock model calls,",len(self.fake.queries),"mock searches")

if __name__=="__main__": unittest.main(verbosity=2)
