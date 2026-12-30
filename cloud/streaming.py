"""Provider SSE -> public reply fragments. No model metadata leaves this parser."""
import http.client
import json
import re
from urllib.parse import urlsplit
from mind import Fault

MAX_BYTES=2_000_000
MAX_REPLY=5500
OPENING=re.compile(r'\s*(?:\x60\x60\x60(?:json)?\s*)?\{\s*"text"\s*:\s*"',re.I)

def preview(raw):
    """Only stream the first top-level string named text, never nested strings."""
    start=OPENING.match(raw)
    if not start: return ""
    # scanstring rejects incomplete escapes. Wait for the next event in that case.
    try:
        value,_=json.decoder.scanstring(raw+'"',start.end())
        value=value.lstrip()[:MAX_REPLY]
        value.encode('utf-8')  # wait out a split surrogate pair
        return value
    except (ValueError,UnicodeError):
        return ""

def read_events(response,claude,emit):
    used=0
    content=shown=""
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
        if len(shown)<MAX_REPLY:
            current=preview(content)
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

def request(url,headers,body,claude,emit,encode,fallback):
    loc=urlsplit(url)
    if loc.scheme!="https" or not loc.hostname or loc.username is not None or loc.query or loc.fragment:
        raise Fault("服务端接口需使用完整的 HTTPS 地址。",502)
    conn=http.client.HTTPSConnection(loc.hostname,loc.port,timeout=70)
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
            return fallback(url,headers,body)
        if response.status!=200:
            raise Fault("模型流式请求失败（HTTP %d）。"%response.status,502)
        if "application/json" in response.getheader("Content-Type","").lower():
            raw=response.read(MAX_BYTES+1)
            if len(raw)>MAX_BYTES: raise Fault("模型响应过大。",502)
            return json.loads(raw)
        return read_events(response,claude,emit)
    except Fault: raise
    except Exception:
        raise Fault("模型连接中断，请重试原消息。",502) from None
    finally:
        conn.close()
