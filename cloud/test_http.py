"""Transport tests over a temporary 127.0.0.1 socket, using the production WSGI server and a blocked fake model."""
import http.client, json, threading, unittest
from waitress import create_server, wasyncore
import test_life

class LocalHTTP(unittest.TestCase):
    setUp=test_life.Fixture.setUp
    tearDown=test_life.Fixture.tearDown

    def test_first_delta_arrives_before_model_finishes(self):
        release=threading.Event()
        stopped=threading.Event()
        sent=[]
        def ask(msg,cap,*,emit):
            sent.append(msg)
            emit("提前到达🌙")
            if not release.wait(6): raise AssertionError("first text buffered")
            emit("，已完成")
            return dict(text="提前到达🌙，已完成",thought="不得展示"),.01
        self.fake.ask=ask
        self.fake.streaming=True
        pool={}
        srv=create_server(self.app,host="127.0.0.1",port=0,threads=3,map=pool)
        def serve():
            while not stopped.is_set(): wasyncore.loop(timeout=.05,map=pool,count=1)
        worker=threading.Thread(target=serve,daemon=True)
        worker.start()
        clients=[]
        def request(op,**fields):
            conn=http.client.HTTPConnection('127.0.0.1',int(srv.effective_port),timeout=3)
            clients.append(conn)
            conn.request("POST","/api",json.dumps(dict(op=op,**fields)),
                        {"Content-Type":"application/json","Connection":"close",
                         "Authorization":"Bearer "+self.tokens["device"]})
            return conn.getresponse()
        chat=dict(text="测试流式",nonce="local-wire-123",stream=True)
        try:
            wire=request("chat",**chat)
            self.assertEqual(wire.status,200)
            self.assertIn("application/x-ndjson",wire.getheader("Content-Type"))
            self.assertTrue(json.loads(wire.readline())["started"])
            self.assertEqual(json.loads(wire.readline()),dict(delta="提前到达🌙"))
            # No partial commit. An unrelated request must still reach the server during the blocked call.
            snapshot=json.loads(request("sync").read())
            self.assertEqual(snapshot["messages"],[])
            self.assertEqual(snapshot["jobs"]["chat"],"正在回复")
            release.set()
            tail=[json.loads(line) for line in wire.read().splitlines()]
            self.assertEqual(tail[0],dict(delta="，已完成"))
            self.assertTrue(tail[-1]["done"])
            self.assertEqual(len(tail[-1]["data"]["messages"]),2)
            self.assertNotIn("不得展示",str(tail))
            retry=request("chat",**chat)
            frames=[json.loads(line) for line in retry.read().splitlines()]
            self.assertEqual(frames[-1]["data"]["messages"],tail[-1]["data"]["messages"])
            self.assertEqual(len(sent),1)
        finally:
            release.set()
            for c in clients: c.close()
            stopped.set()
            worker.join(2)
            srv.task_dispatcher.shutdown()
            srv.close()
            wasyncore.close_all(pool,ignore_all=True)

if __name__=="__main__": unittest.main()
