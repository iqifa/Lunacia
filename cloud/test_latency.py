"""Offline checks. With a configured local BGE encoder, run --benchmark for cold vs warm."""
import http.client
import io
import json
import os
import sys
import threading
import unittest
from unittest.mock import patch

import gateway
import semantic
import streaming
from mind import Fault


def event(piece):
    return b"data: "+gateway.encode({"choices":[{"index":0,"delta":{"content":piece,
                       "reasoning_content":"private chain"}}]})+b"\n\n"


def response(body, headers="", *, chunked=False, mime="text/event-stream"):
    if chunked:
        headers+="Transfer-Encoding: chunked\r\n"
        body=b"%x\r\n"%len(body)+body+b"\r\n0\r\n\r\n"
    else:
        headers+=f"Content-Length: {len(body)}\r\n"
    return f"HTTP/1.1 200 OK\r\nContent-Type: {mime}\r\n{headers}\r\n".encode()+body


class StreamLatency(unittest.TestCase):
    def test_early_public_text_after_nested_tool_and_metadata(self):
        private=json.dumps({"request":{"text":"secret","x":[{"text":"private"}]},
                            "thought":'escape! }, "text": "never"'})
        prefix=private[:-1]+', \n   "text"  :  "第一'
        suffix=r'句\n\ud83c\udf19","other":"tail"}'
        data=io.BytesIO(event(prefix)+event(suffix)+b"data: [DONE]\n\n")
        deltas=[]
        streaming.read_events(data,False,lambda s:deltas.append((s,data.tell())))
        self.assertEqual(deltas[0],("第一",len(event(prefix))-1))
        self.assertEqual("".join(t for t,_ in deltas),"第一句\n🌙")

    def test_partial_key_and_json_escapes_on_both_protocols(self):
        raw=json.dumps(dict(ok=True,note=["秘密"],request={"text":"不可见"},
                            text='她说 "好" 🌙',ignored="不可见"))
        openai=b"".join(event(c) for c in raw)+b"data: [DONE]\n\n"
        claude=b"".join(b"data: "+gateway.encode({"type":"content_block_delta",
                             "delta":{"type":"text_delta","text":c}})+b"\n\n" for c in raw)
        claude+=b'data: {"type":"message_stop"}\n\n'
        for is_claude,wire in ((False,openai),(True,claude)):
            seen=[]
            streaming.read_events(io.BytesIO(wire),is_claude,seen.append)
            self.assertEqual("".join(seen),'她说 "好" 🌙')
            self.assertGreater(len(seen),1)

    def test_no_private_nested_or_malformed_previews(self):
        for raw in ('{"request":{"text":"private"}}','["x", {"text":"private"}]',
                    '{"thought": "secret" "text":"private"}','<think>{"text":"private"}',
                    '{"text":{"text":"private"}}','{"request":[{"text":"private"}'):
            seen=[]
            wire=b"".join(event(c) for c in raw)+b"data: [DONE]\n\n"
            streaming.read_events(io.BytesIO(wire),False,seen.append)
            self.assertFalse(seen)


class Connection:
    """Fake TLS peer using real HTTP/1.1 response framing, with no sockets."""
    def __init__(self,host,port,timeout,queue):
        self.host,self.port,self.timeout=host,port,timeout
        self.sock=self
        self.calls=[]
        self.queue=queue
        self.closed=False

    def request(self,*args):
        if self.closed: raise AssertionError("used a closed connection")
        self.calls.append(args)
    def pending(self): return 0
    def settimeout(self,n): self.timeout=n
    def close(self): self.closed=True
    def makefile(self,*_): return io.BufferedReader(io.BytesIO(self.queue.pop(0)))
    def getresponse(self):
        r=http.client.HTTPResponse(self)
        r.begin()
        return r


class KeepAliveLatency(unittest.TestCase):
    def setUp(self):
        self.peers=[]
        self.wire=[]
        self.ok=event('{"text":"ok"}')+b"data: [DONE]\n\n"
        self.g=gateway.Gateway(dict(MODEL_ENDPOINT="https://example.invalid/chat",MODEL_ID="fake",
                              MODEL_KEY="fake",INPUT_CNY_PER_MILLION=1,OUTPUT_CNY_PER_MILLION=1))
        def send(host,port,timeout):
            c=Connection(host,port,timeout,self.wire)
            self.peers.append(c)
            return c
        for p in (patch("streaming.http.client.HTTPSConnection",side_effect=send),
                  patch("streaming.select.select",return_value=([],[],[]))):
            p.start()
            self.addCleanup(p.stop)

    def request(self,stream=True):
        return self.g.ask("ping",120,emit=lambda x:None) if stream else self.g.ask("ping",120)

    def test_three_requests_one_handshake_even_after_done_line(self):
        raw=gateway.encode(dict(choices=[dict(message=dict(content='{"text":"ok"}'))]))
        self.wire.extend([response(self.ok,chunked=True),response(raw,mime="application/json"),
                          response(self.ok)])
        for i in range(3):
            self.assertEqual(self.request(i!=1)[0]["text"],"ok")
        self.assertEqual(len(self.peers),1)
        self.assertEqual(len(self.peers[0].calls),3)

    def test_reject_cross_origin_expired_and_readable_sockets(self):
        self.wire.extend([response(self.ok)]*5)
        with patch("streaming.time.monotonic",return_value=100):
            self.request()
            self.g.endpoint="https://example.invalid:9443/chat"
            self.request()
            self.g.endpoint="https://other.invalid:9443/chat"
            self.request()
        with patch("streaming.time.monotonic",return_value=150):
            self.request()
            with patch("streaming.select.select",return_value=([1],[],[])):
                self.request()
        self.assertEqual(len(self.peers),5)
        self.assertTrue(all(peer.closed for peer in self.peers[:-1]))

    def test_never_reuse_closed_trailing_or_interrupted_response(self):
        self.wire.extend([response(self.ok,"Connection: close\r\n"),response(self.ok+b"extra"),
                          response(self.ok,"Keep-Alive: timeout=1\r\n"),
                          response(event('{"text":"unfinished'))])
        for _ in range(3): self.request()
        with self.assertRaises(Fault): self.request()
        self.assertEqual(len(self.peers),4)
        self.assertTrue(all(peer.closed for peer in self.peers))

    def test_dropped_reused_connection_does_not_replay_post(self):
        self.wire.append(response(self.ok))
        self.request()
        with patch.object(self.peers[0],"getresponse",side_effect=OSError):
            with self.assertRaises(Fault): self.request()
        self.assertEqual(len(self.peers),1)
        self.assertEqual(len(self.peers[0].calls),2)
        self.assertTrue(self.peers[0].closed)

    def test_overlapping_checkouts_do_not_share_a_socket(self):
        self.wire.extend([response(self.ok)]*2)
        self.request()
        pool=self.g._chat_pool
        borrowed=pool.take(streaming.urlsplit(self.g.endpoint))
        self.request()
        self.assertEqual(len(self.peers),2)
        self.assertIsNot(borrowed,pool.idle[2])


class PrewarmLatency(unittest.TestCase):
    def setUp(self):
        semantic.clear_cache()
        self.addCleanup(semantic.clear_cache)
        env=patch.dict(os.environ,LUNACIA_EMBED_MODEL="fixture-model")
        env.start()
        self.addCleanup(env.stop)
        self.rows=[dict(id=i,text=f"回忆 {i}") for i in range(20)]

    def test_disabled_preload_is_a_noop(self):
        with patch.dict(os.environ,LUNACIA_EMBED_MODEL=""),patch.object(semantic,"_Encoder") as ctor:
            self.assertIsNone(semantic.prewarm(self.rows))
            ctor.assert_not_called()

    def test_prewarm_deduplicates_and_keeps_raw_query_out_of_cache(self):
        class Vec:
            def dot(self,other): return .5
        with patch.object(semantic,"_Encoder") as ctor:
            batches=[]
            def encode(texts):
                batches.append(texts)
                return [Vec() for _ in texts]
            ctor.return_value.encode.side_effect=encode
            worker=semantic.prewarm(self.rows+self.rows)
            worker.join(2)
            self.assertFalse(worker.is_alive())
            self.assertEqual(sum(map(len,batches)),len(self.rows))
            semantic.scores("开始对话",self.rows)
            self.assertEqual(batches[-1],["开始对话"])
            self.assertNotIn("开始对话",semantic._engine.cache)

    def test_chat_during_warmup_never_waits_on_or_requeues_busy_items(self):
        barrier,release=threading.Event(),threading.Event()
        def pending(texts):
            barrier.set()
            release.wait(3)
            return [None]*len(texts)
        rows=[dict(id=1,text="之前想组乐队")]
        with patch.object(semantic,"_Encoder") as ctor:
            ctor.return_value.encode.side_effect=pending
            worker=semantic.prewarm(rows)
            try:
                self.assertTrue(barrier.wait(2))
                engine=semantic._engine
                self.assertGreater(semantic.scores("鼓手",rows)[1],.4)
                self.assertEqual(ctor.return_value.encode.call_count,1)
                semantic.clear_cache()
            finally:
                release.set()
                worker.join(2)
            self.assertIsNone(semantic._engine)
            self.assertFalse(engine.cache or engine.active or engine.queue)


def benchmark(warm):
    """Measure one actual first-query retrieval. No network, profile or API key."""
    from time import perf_counter
    lines=["我一直想组一支乐队","猫咪听到罐头开盖就过来了","他在练习把中文小说译成法文",
           "我买了一双新跑鞋","我一直盼望能从办公室搬到自家书房工作","前天的草莓蛋糕太甜了","我打算学怎么拍银河和星轨"]
    rows=[{"id":i,"text":line} for i,line in enumerate(lines)]
    begin=perf_counter()
    if warm:
        worker=semantic.prewarm(rows)
        if worker is None: raise SystemExit("请先配置 LUNACIA_EMBED_MODEL")
        worker.join()
    start=perf_counter()
    scores=semantic.scores("上次买的鞋子合脚吗",rows)
    end=perf_counter()
    if semantic.mode()!="onnx" or max(scores,key=scores.get)!=3:
        raise SystemExit("请检查本地模型和向量排序")
    print("warm" if warm else "cold","prepare %.1f ms, query %.1f ms"%((start-begin)*1000,(end-start)*1000))


if __name__=="__main__":
    if sys.argv[1:]==["--benchmark"]:
        import subprocess
        for mode in ("--cold","--warm"):
            subprocess.run([sys.executable,"-B",__file__,mode],check=True)
    elif sys.argv[1:] in (["--cold"],["--warm"]):
        benchmark(sys.argv[1]=="--warm")
    else:
        unittest.main()
