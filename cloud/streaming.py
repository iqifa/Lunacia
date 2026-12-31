"""Provider SSE -> public reply fragments. No model metadata leaves this parser."""
import http.client
import json
import re
import select
import threading
import time
from urllib.parse import urlsplit
from mind import Fault

MAX_BYTES=2_000_000
MAX_REPLY=5500
OPENING=re.compile(r'\s*(?:\x60\x60\x60(?:json)?\s*)?\{\s*"text"\s*:\s*"',re.I)
ROOT=re.compile(r'\s*(?:\x60\x60\x60(?:json)?\s*)?\{\s*',re.I)
FIELD=re.compile(r'\s*"text"\s*:\s*"')
SPACE=re.compile(r'\s*')

class KeepAlive:
    """One idle HTTPS socket per Gateway. A checked-out socket has a single owner."""
    def __init__(self):
        self.lock=threading.Lock()
        self.idle=None

    @staticmethod
    def _origin(loc):
        return (loc.scheme,loc.hostname,443 if loc.port is None else loc.port)

    def take(self,loc,timeout=70):
        origin=self._origin(loc)
        with self.lock:
            entry,self.idle=self.idle,None
        if entry:
            cached,until,conn=entry
            sock=conn.sock
            try:
                # A readable idle socket can mean TLS shutdown or unexpected data.
                # Discard it before writing. A POST already sent is never retried.
                if (origin==cached and time.monotonic()<until and sock is not None
                        and not sock.pending() and not select.select([sock],[],[],0)[0]):
                    sock.settimeout(timeout)
                    conn.timeout=timeout
                    return conn
            except (ValueError,OSError):
                pass
            conn.close()
        return http.client.HTTPSConnection(loc.hostname,loc.port,timeout=timeout)

    def keep(self,loc,conn,response):
        # Only after a complete successful reply. SSE often ends a line before
        # HTTP chunk termination. Give that boundary a short, bounded read.
        if response.will_close is not False or conn.sock is None:
            return False
        try:
            if not response.isclosed():
                conn.sock.settimeout(.05)
                tail=response.read(1025)
                if len(tail)>1024 or tail.strip() or not response.isclosed():
                    return False
            if response.length not in (None,0):
                return False
            ttl=25
            hint=re.search(r'\btimeout\s*=\s*(\d{1,6})\b',response.getheader("Keep-Alive",""),re.I)
            if hint: ttl=min(ttl,int(hint[1])-1)
            if ttl<=0: return False
        except (ValueError,OSError,http.client.HTTPException):
            return False
        entry=(self._origin(loc),time.monotonic()+ttl,conn)
        with self.lock:
            previous,self.idle=self.idle,entry
        if previous: previous[2].close()
        return True

def _later_text(raw,offset):
    """Skip *complete* preceding JSON values. Never search inside a private field."""
    decoder=json.JSONDecoder()
    try:
        while offset<len(raw):
            field=FIELD.match(raw,offset)
            if field: return field.end(),offset
            if raw[offset]!='"': break
            key,end=json.decoder.scanstring(raw,offset+1)
            if key=="text": break
            end=SPACE.match(raw,end).end()
            if raw[end:end+1]!=":": break
            _,end=decoder.raw_decode(raw,SPACE.match(raw,end+1).end())
            end=SPACE.match(raw,end).end()
            if raw[end:end+1]!=",": break
            # The next key may still be incomplete at this point.
            offset=SPACE.match(raw,end+1).end()
    except (ValueError,RecursionError):
        pass
    return None,offset

def _decoded(raw,start):
    # scanstring rejects incomplete escapes. Wait for the next event in that case.
    try:
        value,end=json.decoder.scanstring(raw+'"',start)
        value=value.lstrip()[:MAX_REPLY]
        value.encode('utf-8')  # wait out a split surrogate pair
        return value,end<=len(raw) or len(value)>=MAX_REPLY
    except (ValueError,UnicodeError):
        return "",False

def preview(raw):
    """Fast path for a leading public text field."""
    start=OPENING.match(raw)
    return _decoded(raw,start.end())[0] if start else ""

def read_events(response,claude,emit):
    used=0
    content=shown=""
    start=cursor=None
    ended=False
    usage={}
    finish=None
    complete=False
    while True:
        line=response.readline(131073)
        if not line: break
        used+=len(line)
        if len(line)>131072 or used>MAX_BYTES:
            raise Fault("模型流式响应过大。",502)
        if not line.startswith(b"data:"): continue
        raw=line[5:].strip()
        if not raw: continue
        if raw==b"[DONE]" and not claude:
            complete=True
            break
        data=json.loads(raw)
        if not isinstance(data,dict) or data.get("error") or data.get("type")=="error":
            raise Fault("模型未完成本轮生成。",502)
        piece=""
        if claude:
            kind=data.get("type")
            if kind=="message_start":
                usage.update(data["message"].get("usage") or {})
            elif kind=="content_block_start":
                block=data["content_block"]
                if block.get("type")=="text": piece=block.get("text","")
            elif kind=="content_block_delta":
                delta=data["delta"]
                if delta.get("type")=="text_delta": piece=delta.get("text","")
            elif kind=="message_delta":
                finish=data["delta"].get("stop_reason") or finish
                usage.update(data.get("usage") or {})
            elif kind=="message_stop":
                complete=True
                break
        else:
            usage.update(data.get("usage") or {})
            for choice in data.get("choices") or []:
                if choice.get("index",0)!=0: continue
                piece=(choice.get("delta") or {}).get("content") or ""
                finish=choice.get("finish_reason") or finish
        if not piece: continue
        if not isinstance(piece,str) or len(content)+len(piece)>65536:
            raise Fault("模型文字超过限制。",502)
        content+=piece
        if start is None and '"' in piece:
            if cursor is None:
                opening=ROOT.match(content)
                if opening: cursor=opening.end()
            if cursor is not None:
                start,cursor=_later_text(content,SPACE.match(content,cursor).end())
        if start is not None and not ended:
            current,ended=_decoded(content,start)
            if len(current)>len(shown) and current.startswith(shown):
                emit(current[len(shown):])
                shown=current
    if not complete and (claude or not finish):
        raise Fault("回复中断，请重试原消息。",502)
    if finish in ("length","max_tokens","content_filter","refusal","error"):
        raise Fault("回复被截断或未完成，请重试。",502)
    if claude:
        return {"usage":usage,"stop_reason":finish,"content":[{"type":"text","text":content}]}
    return {"usage":usage,"choices":[{"finish_reason":finish,"message":{"content":content}}]}

def request(url,headers,body,claude,emit,encode,fallback,*,pool=None):
    loc=urlsplit(url)
    if loc.scheme!="https" or not loc.hostname or loc.username is not None or loc.query or loc.fragment:
        raise Fault("服务端接口需使用完整的 HTTPS 地址。",502)
    conn=pool.take(loc) if pool else http.client.HTTPSConnection(loc.hostname,loc.port,timeout=70)
    retained=False
    try:
        payload=dict(body,stream=True)
        if not claude and loc.hostname in ("api.openai.com","api.deepseek.com"):
            payload["stream_options"]={"include_usage":True}
        conn.request("POST",loc.path or "/",encode(payload),
                     dict(headers,**{"Content-Type":"application/json","Accept":"text/event-stream"}))
        response=conn.getresponse()
        if response.status in (400,415,422):
            # Only retry a rejected streaming format. Never replay a partial generation.
            conn.close()
            conn=None
            return fallback(url,headers,body)
        if response.status!=200:
            raise Fault("模型流式请求失败（HTTP %d）。"%response.status,502)
        if "application/json" in response.getheader("Content-Type","").lower():
            raw=response.read(MAX_BYTES+1)
            if len(raw)>MAX_BYTES: raise Fault("模型响应过大。",502)
            result=json.loads(raw)
        else:
            result=read_events(response,claude,emit)
        if pool: retained=pool.keep(loc,conn,response)
        return result
    except Fault: raise
    except Exception:
        raise Fault("模型连接中断，请重试原消息。",502) from None
    finally:
        if conn is not None and not retained: conn.close()
