"""Strict outbound adapters. Only the operator chooses the model origin."""
import http.client, json, os, re, math
from urllib.parse import urlsplit
from mind import Fault, clean

def encode(x):
    return json.dumps(x,ensure_ascii=False,separators=(",",":"),allow_nan=False).encode("utf8")

def fetch(url,headers,data,timeout=70):
    loc=urlsplit(url)
    if loc.scheme!="https" or not loc.hostname or loc.username is not None or loc.query or loc.fragment:
        raise Fault("服务端接口需使用完整的 HTTPS 地址。",502)
    c=http.client.HTTPSConnection(loc.hostname,loc.port,timeout=timeout)
    try:
        c.request("POST",loc.path or "/",encode(data),dict(headers,**{"Content-Type":"application/json","Accept":"application/json"}))
        response=c.getresponse()
        if response.status!=200:
            raise Fault("上游请求失败（HTTP %d），请检查模型、密钥、额度或服务地址。"%response.status,502)
        body=response.read(2_000_001)
        if len(body)>2_000_000: raise Fault("上游响应过大。",502)
        return json.loads(body)
    except Fault: raise
    except Exception:
        raise Fault("上游连接失败或超时，请稍后再试。",502) from None
    finally:
        c.close()

def parse_result(txt):
    txt=txt.strip()
    if not txt:
        raise Fault("模型返回空内容。",502)
    try:
        begin=txt.index("{")
        data,_=json.JSONDecoder().raw_decode(txt[begin:])
        if isinstance(data,dict): return data
    except (ValueError,TypeError):
        if "{" in txt or txt.startswith(("```json","[")):
            raise Fault("模型输出格式不完整，已保留原进度。",502) from None
    return {"text":txt,"_plain":True}

class Gateway:
    def __init__(self,config):
        self.endpoint=config.get("MODEL_ENDPOINT","")
        self.key=config.get("MODEL_KEY","")
        self.model=config.get("MODEL_ID","")
        self.protocol=config.get("MODEL_PROTOCOL","openai")
        self.tavily=config.get("TAVILY_KEY","")
        self.input=float(config.get("INPUT_CNY_PER_MILLION") or 0)
        self.output=float(config.get("OUTPUT_CNY_PER_MILLION") or 0)
        self.search_cost=float(config.get("SEARCH_CNY_PER_CALL") or 0)
        self.ready=bool(self.endpoint.startswith("https://") and self.model and self.key and
                        self.protocol in ("openai","anthropic") and
                        all(math.isfinite(x) and x>0 for x in (self.input,self.output)))
        self.search_ready=bool(self.tavily and 0<self.search_cost<1000)

    def quote(self,prompt,cap):
        # Deliberately conservative pre-authorisation for unknown tokenisers.
        return ((len(prompt.encode("utf8"))+160)*self.input + cap*self.output)/1e6

    def ask(self,prompt,cap):
        if not self.ready: raise Fault("请先在服务端设置模型、密钥和单价。",503)
        limit=max(cap,4096)
        body={"model":self.model,"messages":[{"role":"user","content":prompt}],"stream":False}
        claude=self.protocol=="anthropic"
        if claude:
            hdr={"x-api-key":self.key,"anthropic-version":"2023-06-01"}
            body["max_tokens"]=limit
        else:
            hdr={"Authorization":"Bearer "+self.key}
            host=urlsplit(self.endpoint).hostname
            body["max_completion_tokens" if host=="api.openai.com" else "max_tokens"]=limit
            if host=="api.deepseek.com" and self.model in ("deepseek-flash","deepseek-v4-flash"):
                body["thinking"]={"type":"disabled"}
            elif host=="api.moonshot.cn" and self.model=="kimi-k2.6":
                body["thinking"]={"type":"disabled"}
            elif host=="api.moonshot.cn" and self.model.startswith("kimi-k3"):
                body["reasoning_effort"]="low"
        response=fetch(self.endpoint,hdr,body)
        try:
            if claude:
                truncated=response.get("stop_reason")=="max_tokens"
                txt="".join(x.get("text","") for x in response["content"] if x.get("type")=="text")
            else:
                truncated=response["choices"][0].get("finish_reason")=="length"
                txt=response["choices"][0]["message"]["content"]
            if not isinstance(txt,str) or not txt.strip():
                if truncated: raise Fault("模型思考过长导致输出被截断，请关闭深度思考或换用非推理模型。",502)
                raise ValueError()
            usage=response.get("usage") or {}
            used_in=usage.get("input_tokens" if claude else "prompt_tokens")
            used_out=usage.get("output_tokens" if claude else "completion_tokens")
            cost=self.quote(prompt,cap)
            if all(type(x)==int and 0<=x<10**8 for x in (used_in,used_out)) and used_in+used_out>0:
                cost=(used_in*self.input+used_out*self.output)/1e6
            try:
                return parse_result(txt),cost
            except Fault:
                if truncated: raise Fault("模型输出被截断，请重试或换用非深度推理模型。",502) from None
                raise
        except Fault:
            raise
        except (IndexError,KeyError,TypeError,AttributeError,ValueError):
            raise Fault("没有收到有效文字。请确认模型支持文字输出或关闭超长推理。",502) from None

    def search(self,q):
        if not self.search_ready: raise Fault("未配置检索服务或调用单价。")
        result=fetch("https://api.tavily.com/search",{"Authorization":"Bearer "+self.tavily},
            {"query":q,"search_depth":"basic","max_results":4,"include_raw_content":False,
             "include_images":False,"include_answer":False},18)
        items=[]
        for x in result.get("results",[])[:4]:
            url=clean(x.get("url"),500)
            if not re.match(r'^https://[^@\s/?#]+(?:/|$)',url): continue
            items.append({"title":clean(x.get("title"),90),"url":url,"excerpt":clean(x.get("content"),850)})
        if not items: raise Fault("没有找到可用的 HTTPS 来源。",502)
        return items
