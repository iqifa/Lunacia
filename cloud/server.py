"""Lunacia personal server. Run a single process per data directory."""
import base64, json, os, queue, secrets, re, sys, threading, time
from pathlib import Path
from http import HTTPStatus
from urllib.parse import parse_qs
from gateway import Gateway,encode
from service import Service,Store
from mind import Fault

HERE=Path(__file__).resolve().parent
STATIC={"index.html":"text/html","admin.css":"text/css","admin.js":"text/javascript"}
MAX_BODY=8*1024*1024

def credentials(config):
    tokens={k:config.get(k.upper()+"_TOKEN","") for k in ("device","admin")}
    if len(set(tokens.values()))!=2 or any(not re.fullmatch("[A-Za-z0-9._~-]{32,256}",v) for v in tokens.values()):
        raise SystemExit("请设置两个不同的设备与管理令牌，或先运行 init.py。")
    try: key=base64.b64decode(config.get("DATA_KEY",""),validate=True)
    except ValueError: key=b""
    if len(key)!=32: raise SystemExit("DATA_KEY 必须是 32 字节随机密钥的 Base64 编码。")
    return tokens,key

def event_stream(service,since,once):
    # Flush the first batch (or heartbeat) immediately, then wait off the service lock.
    timeout=0
    while True:
        batch=service.events_since(since,timeout)
        if not batch: yield b": ping\n\n"
        for event in batch:
            since=event["seq"]
            yield ("id: %d\nevent: %s\ndata: "%(since,event["type"])).encode()+encode(event)+b"\n\n"
        if once: return
        timeout=15

def chat_stream(service,payload):
    """One authenticated POST, ordered public deltas and one authoritative receipt.

    Finish an accepted chat even if its HTTP client disconnects. The nonce lets
    the next device sync reconcile the message instead of issuing another call.
    """
    frames=queue.SimpleQueue()
    def work():
        try:
            result=service.run(payload,False,emit=lambda value:frames.put({"delta":value}))
            frames.put({"done":True,"data":result})
        except Fault as error:
            frames.put({"done":True,"error":str(error),"status":error.status})
        except Exception:
            frames.put({"done":True,"error":"本轮回复失败，请先同步后重试。","status":500})
    threading.Thread(target=work,name="chat",daemon=True).start()
    yield b'{"started":true}\n'
    while True:
        try: frame=frames.get(timeout=10)
        except queue.Empty: frame={"ping":True}
        yield encode(frame)+b"\n"
        if frame.get("done"): return

def application(service,tokens):
    def app(env,start):
        headers=[("Cache-Control","no-store"),("X-Content-Type-Options","nosniff"),
                 ("X-Frame-Options","DENY"),("Referrer-Policy","no-referrer"),
                 ("Content-Security-Policy","default-src 'self'; style-src 'self' 'unsafe-inline'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'")]
        def response(code,data,mime="application/json"):
            raw=data if isinstance(data,bytes) else encode(data)
            start(str(code)+" "+HTTPStatus(code).phrase,headers+[("Content-Type",mime+"; charset=utf-8"),("Content-Length",str(len(raw)))])
            return [raw]
        try:
            path=env.get("PATH_INFO","")
            method=env["REQUEST_METHOD"]
            if method=="GET":
                if path in ("/","/admin"):
                    headers.append(("Location","/admin/"))
                    return response(302,b"")
                if path=="/health": return response(200,{"ok":True})
                leaf="index.html" if path=="/admin/" else path[len("/admin/"):]
                if path.startswith("/admin/") and leaf in STATIC:
                    return response(200,(HERE/"static"/leaf).read_bytes(),STATIC[leaf])
            if path not in ("/api","/api/events"): raise Fault("未找到资源。",404)
            expected="GET" if path=="/api/events" else "POST"
            if method!=expected: raise Fault("仅支持 "+expected+"。",405)
            auth=env.get("HTTP_AUTHORIZATION","").encode("utf8")
            role=next((k for k,v in tokens.items() if secrets.compare_digest(auth,("Bearer "+v).encode())),None)
            if role not in ("device","admin"): raise Fault("令牌无效。",401)
            if path=="/api/events":
                query=parse_qs(env.get("QUERY_STRING",""),keep_blank_values=True)
                since=query.get("since",[env.get("HTTP_LAST_EVENT_ID","0")])
                if len(since)!=1 or not re.fullmatch("[0-9]{1,20}",since[0]):
                    raise Fault("事件序号无效。")
                start("200 OK",headers+[("Content-Type","text/event-stream; charset=utf-8")])
                return event_stream(service,int(since[0]),query.get("once")==["1"])
            if env.get("CONTENT_TYPE","").split(";")[0].strip().lower()!="application/json":
                raise Fault("请使用 application/json。",415)
            try: size=int(env.get("CONTENT_LENGTH","0"))
            except ValueError: raise Fault("请求长度无效。")
            if not 1<=size<=MAX_BODY: raise Fault("内容大小不合要求。",413)
            try:
                payload=json.loads(env["wsgi.input"].read(size).decode("utf8"))
                encode(payload)
            except (ValueError,TypeError,RecursionError): raise Fault("JSON 格式错误。")
            if isinstance(payload,dict) and payload.get("op")=="chat" and payload.get("stream") is True:
                if role!="device": raise Fault("此令牌无权执行该操作。",403)
                start("200 OK",headers+[("Content-Type","application/x-ndjson; charset=utf-8"),
                                        ("X-Accel-Buffering","no")])
                return chat_stream(service,payload)
            return response(200,service.handle(payload,role))
        except Fault as fault:
            return response(fault.status,{"ok":False,"error":str(fault)})
        except Exception:
            print("处理未完成。请检查存储空间及服务配置。",file=sys.stderr)
            return response(500,{"ok":False,"error":"服务暂时不可用，请稍后再试。"})
    return app

def config_for(folder):
    path=folder/"private.json"
    data=json.loads(path.read_text(encoding="utf-8-sig")) if path.exists() else {}
    for k in ("DEVICE_TOKEN","ADMIN_TOKEN","DATA_KEY","MODEL_ENDPOINT","MODEL_ID","MODEL_KEY","MODEL_PROTOCOL",
              "INPUT_CNY_PER_MILLION","OUTPUT_CNY_PER_MILLION","TAVILY_KEY","SEARCH_CNY_PER_CALL",
              "AV_MODEL_ID","AV_MODEL_KEY","AV_CNY_PER_CALL"):
        if k in os.environ: data[k]=os.environ[k]
    return data

def main():
    from waitress import serve
    root=Path(os.environ.get("QINGYAN_DIR",HERE/"data"))
    root.mkdir(parents=True,exist_ok=True,mode=0o700)
    cfg=config_for(root)
    tokens,key=credentials(cfg)
    # Fail fast if another scheduler is already using this directory.
    handle=(root/"single.lock").open("a+b")
    try:
        if os.name=="nt":
            import msvcrt
            handle.seek(0);msvcrt.locking(handle.fileno(),msvcrt.LK_NBLCK,1)
        else:
            import fcntl
            fcntl.flock(handle,fcntl.LOCK_EX|fcntl.LOCK_NB)
    except OSError: raise SystemExit("此数据目录已有一个 Lunacia 服务。")
    store=Store(root/"life.db",key)
    engine=Service(store,Gateway(cfg))
    engine.memory_managed=True
    if engine.s["settings"]["remember"] and not engine.s["settings"]["paused"]:
        import semantic
        semantic.prewarm(engine.s["memories"])
    threading.Thread(target=engine.memory_worker,name="digest",daemon=True).start()
    threading.Thread(target=engine.result_worker,name="result-chat",daemon=True).start()
    def worker():
        while True:
            try: engine.tick()
            except Exception: print("本次自动活动未完成，详情请查看管理台。",file=sys.stderr)
            time.sleep(25)
    threading.Thread(target=worker,name="schedule",daemon=True).start()
    host=os.getenv("QINGYAN_BIND","127.0.0.1");port=int(os.getenv("QINGYAN_PORT","8787"))
    print(f"Lunacia 3.2.4  http://{host}:{port}/admin/   model configured = {engine.api.ready}",flush=True)
    serve(application(engine,tokens),host=host,port=port,threads=12,connection_limit=40,
          channel_timeout=140,max_request_body_size=MAX_BODY,max_request_header_size=16384,
          inbuf_overflow=MAX_BODY+1,expose_tracebacks=False,clear_untrusted_proxy_headers=True)

if __name__=="__main__":
    main()
