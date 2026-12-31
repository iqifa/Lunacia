"""Offline regression checks. No remote service or credential required."""
import io, json, threading, unittest
from unittest.mock import patch
import gateway, mind, streaming, test_life

def sse(*frames):
    return io.BytesIO(b"".join(b"data: "+gateway.encode(f)+b"\n\n" for f in frames))

class ProviderStreams(unittest.TestCase):
    def test_split_text_and_no_metadata(self):
        public='你好！\n"引号" 🪐\\'
        content=json.dumps(dict(text=public,thought="never-visible",request={"text":"private"}))
        out=[]
        frames=[dict(choices=[dict(delta={"content":c,"reasoning_content":"internal"})]) for c in content]
        frames.append(dict(choices=[dict(delta={},finish_reason='stop')]))
        frames.append(dict(choices=[],usage=dict(prompt_tokens=35,completion_tokens=24)))
        response=streaming.read_events(sse(*frames),False,out.append)
        self.assertEqual("".join(out),public)
        self.assertGreater(len(out),3)
        self.assertEqual(response["usage"]["completion_tokens"],24)
        for raw in ('{"request":{"text":"private"}}','{"thought":"secret","text":"final"}','plain text'):
            self.assertEqual(streaming.preview(raw),"")
    def test_claude_deltas_and_truncation(self):
        out=[]
        def delta(value):
            return dict(type="content_block_delta",delta=dict(type="text_delta",text=value))
        frames=[dict(type="message_start",message=dict(usage=dict(input_tokens=2))),
                dict(type="content_block_delta",delta=dict(type="thinking_delta",thinking="private")),
                delta('{"text":"abc'),delta('def"}'),dict(type="message_delta",
                    delta=dict(stop_reason="end_turn"),usage=dict(output_tokens=6))]
        with self.assertRaises(mind.Fault):
            streaming.read_events(sse(*frames),True,lambda _:None)
        r=streaming.read_events(sse(*frames,dict(type="message_stop")),True,out.append)
        self.assertEqual(out,["abc","def"])
        self.assertEqual(r["usage"],{"input_tokens":2,"output_tokens":6})
        with self.assertRaises(mind.Fault):
            streaming.read_events(sse(dict(choices=[dict(delta={},finish_reason="length")])),False,out.append)
    def test_stream_gateway_and_fallback(self):
        g=gateway.Gateway(dict(MODEL_ID="demo",MODEL_ENDPOINT="https://chat.invalid/api",MODEL_KEY="fake",
                               INPUT_CNY_PER_MILLION=1,OUTPUT_CNY_PER_MILLION=2))
        for status in (200,422):
            with patch("streaming.http.client.HTTPSConnection") as factory,patch("gateway.fetch") as fallback:
                reply=factory.return_value.getresponse.return_value
                reply.status=status
                reply.getheader.return_value="text/event-stream"
                reply.readline.side_effect=sse(dict(choices=[dict(delta={"content":'{"text":"yes"}'},
                    finish_reason='stop')])).readline
                fallback.return_value=dict(choices=[{"message":{"content":"yes"}}])
                chunks=[]
                self.assertEqual(g.ask("hello",120,emit=chunks.append)[0]["text"],"yes")
                self.assertEqual(fallback.call_count,int(status==422))
                self.assertEqual(chunks,["yes"] if status==200 else [])
                if status==200: factory.return_value.close.assert_called_once()

class Parallel(unittest.TestCase):
    setUp=test_life.Fixture.setUp
    tearDown=test_life.Fixture.tearDown
    api=test_life.Fixture.api
    cfg=test_life.Fixture.cfg
    run_kind=test_life.Fixture.run_kind

    def pending_call(self,call):
        entered=threading.Event()
        release=threading.Event()
        old=self.fake.ask
        def ask(*args,**kwargs):
            if threading.current_thread() is th:
                entered.set()
                if not release.wait(6): raise AssertionError("lock held across model request")
            return old(*args,**kwargs)
        state=[]
        def start():
            try: state.append(call())
            except Exception as e: state.append(e)
        self.fake.ask=ask
        self.addCleanup(setattr,self.fake,"ask",old)
        th=threading.Thread(target=start)
        th.start()
        self.addCleanup(th.join,6)
        self.addCleanup(release.set)
        self.assertTrue(entered.wait(3),state)
        def done():
            release.set();th.join(4)
            self.assertFalse(th.is_alive())
            return state[0]
        return done

    def test_three_lanes_overlap(self):
        self.api("book","device",name="故事集",text="星光"*3500)
        study=self.pending_call(lambda:self.run_kind("read"))
        life=self.pending_call(lambda:self.run_kind("create"))
        self.assertEqual(set(self.api("admin")["jobs"]),{"study","activity"})
        result=self.api("chat","device",text="忙吗",nonce="overlap-01")
        self.assertIn("继续阅读",self.fake.calls[-1])
        self.assertEqual(result["messages"][0]["nonce"],"overlap-01")
        self.assertIsInstance(life(),dict)
        self.assertIsInstance(study(),dict)
        s=self.api("admin")
        self.assertFalse(s["busy"])
        self.assertEqual({x["kind"] for x in s["activities"]},{"create","read"})
        self.assertEqual(len(s["messages"]),2)
        self.assertAlmostEqual(s["usage"]["cost"],.03)

    def test_busy_choice_selects_available_activity(self):
        self.api("book","device",name="故事集",text="星光"*3500)
        study=self.pending_call(lambda:self.run_kind("read"))
        with patch("service.options",return_value=["read","create"]):
            out=self.api("wake")
            self.assertEqual(out["activities"][0]["kind"],"create")
        self.assertIsInstance(study(),dict)
        s=self.api("admin")
        self.assertEqual(len(s["activities"]),2)
        self.assertAlmostEqual(s["usage"]["cost"],.02)

    def test_chat_wins_over_stale_contact(self):
        self.cfg(auto=True,contact=True)
        done=self.pending_call(lambda:self.run_kind("contact"))
        self.api("chat","device",text="先别给我发消息",nonce="overlap-02")
        self.assertIsInstance(done(),dict)
        self.assertFalse(any(m["proactive"] for m in self.svc.s["messages"]))

    def test_memory_cas_and_idempotent_chat(self):
        self.svc.memory_managed=True
        for i in range(6):
            self.api("chat","device",text="整理 "+str(i),nonce="memory-0"+str(i))
        self.assertTrue(self.svc.memory_due.is_set())
        compress=self.pending_call(self.svc.compact)
        self.assertFalse(self.svc.compact())
        for _ in range(2): self.api("chat","device",text="追加",nonce="memory-06")
        self.assertTrue(compress())
        self.assertEqual(len(self.svc.s["messages"]),14)
        self.assertEqual([x["user"] for x in self.svc.s["pending"]],["追加"])
        self.assertEqual(len(self.fake.calls),8)
        self.assertEqual(self.svc.s["usage"]["todayCalls"],1)
        for i in range(7,12):
            self.api("chat","device",text="追加",nonce="memory-0"+str(i))
        compact=self.pending_call(self.svc.compact)
        self.cfg(remember=False)
        self.assertFalse(compact())
        self.assertFalse(self.svc.s["pending"])

    def test_reserved_cost_protects_budget(self):
        self.svc.s["usage"]["cost"]=339.97
        done=self.pending_call(lambda:self.run_kind("associate"))
        with self.assertRaises(mind.Fault) as exc:
            self.api("chat","device",text="超额",nonce="budget-01")
        self.assertEqual(exc.exception.status,429)
        self.assertIsInstance(done(),dict)
        self.assertAlmostEqual(self.svc.s["usage"]["cost"],339.98)
        self.assertFalse(self.api("admin")["jobs"])

    def post_stream(self,role="device",nonce="stream-001"):
        data=gateway.encode({"op":"chat","text":"嗨","nonce":nonce,"stream":True})
        env={"REQUEST_METHOD":"POST","PATH_INFO":"/api","wsgi.input":io.BytesIO(data),
             "CONTENT_TYPE":"application/json","CONTENT_LENGTH":str(len(data)),
             "HTTP_AUTHORIZATION":"Bearer "+self.tokens[role]}
        headers=[]
        frames=self.app(env,lambda status,h:headers.append((status,dict(h))))
        return headers[0],frames

    def test_public_wire_before_commit(self):
        wait=threading.Event()
        def ask(msg,cap,emit):
            self.assertIn('{"text":"给用户的回复"',msg)
            emit("半句")
            self.assertTrue(wait.wait(3))
            emit("话")
            return dict(text="半句话",thought="private",expression="shy",
                        more=[dict(text="接着说完它",seconds=3,expression="happy")]),.01
        self.fake.streaming=True
        self.assertTrue(self.post_stream('admin')[0][0].startswith("403"))
        with patch.object(self.fake,"ask",side_effect=ask) as upstream:
            (_,headers),stream=self.post_stream()
            self.assertIn("ndjson",headers["Content-Type"])
            self.assertTrue(json.loads(next(stream))["started"])
            self.assertEqual(json.loads(next(stream)),{"delta":"半句"})
            self.assertFalse(self.svc.s["messages"])
            with self.assertRaises(mind.Fault):
                self.api("chat","device",text="重试",nonce="stream-001")
            wait.set()
            self.assertEqual(json.loads(next(stream)),{"delta":"话"})
            final=json.loads(next(stream))
            self.assertNotIn("private",str(final))
            self.assertNotIn("接着说完它",str(final))
            self.assertEqual(final["data"]["expression"],"shy")
            self.assertEqual(final["data"]["messages"][1]["expression"],"shy")
            self.assertNotIn("happy",str(final))
            self.assertEqual(final["data"]["messages"][0]["nonce"],"stream-001")
            self.assertEqual(final["data"]["messages"][1]["text"],"半句话")
            self.assertTrue(json.loads(list(self.post_stream()[1])[-1])["done"])
            self.assertEqual(upstream.call_count,1)
            self.clock+=3000
            self.assertTrue(self.svc.follow_result())
            self.assertEqual(self.svc.s["messages"][-1]["text"],"接着说完它")
            self.assertEqual(self.svc.s["messages"][-1]["expression"],"happy")
            self.assertEqual(len(self.svc.s["pending"]),1)
            self.assertFalse(self.svc.follow_result())
            self.assertEqual(upstream.call_count,1)

    def test_failure_and_pause_during_stream(self):
        self.fake.streaming=True
        def ask(msg,cap,emit):
            emit("片段")
            self.api("pause",paused=True)
            emit("不该发出")
        with patch.object(self.fake,"ask",side_effect=ask):
            frames=[json.loads(x) for x in self.post_stream()[1]]
            self.assertEqual(frames[1],{"delta":"片段"})
            self.assertEqual(frames[-1]["status"],409)
            self.assertFalse(self.svc.s["messages"])
            self.assertFalse(self.api("admin")["jobs"])

if __name__=="__main__": unittest.main(verbosity=2)
