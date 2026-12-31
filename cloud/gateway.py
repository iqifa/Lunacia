"""Strict outbound adapters. Only the operator chooses the model origin."""
import base64, http.client, html, io, json, os, re, math, struct, wave
from urllib.parse import urlsplit, urlencode, parse_qs, quote as urlquote
from mind import Fault, clean
import streaming

MAX_IMAGE_BYTES=4*1024*1024
IMAGE_TYPES=("image/jpeg","image/png","image/webp")

def normalize_images(images):
    if images is None: return []
    if isinstance(images,(dict,str)): images=[images]
    if not isinstance(images,(list,tuple)) or len(images)>2:
        raise Fault("每次最多可附两张图片。")
    parts=[]
    for image in images:
        if isinstance(image,str) and image.startswith("data:"):
            header,_,data=image.partition(";base64,")
            mime=header[5:]
        elif isinstance(image,dict):
            mime,data=image.get("mime"),image.get("data")
        else:
            raise Fault("图片格式无效。")
        if mime not in IMAGE_TYPES: raise Fault("仅支持 JPEG、PNG 或 WebP 图片。")
        if not isinstance(data,str) or not data: raise Fault("图片数据为空或格式错误。")
        if len(data)>4*((MAX_IMAGE_BYTES+2)//3): raise Fault("单张图片不能超过 4 MB。",413)
        try:
            size=len(base64.b64decode(data,validate=True))
        except ValueError:
            raise Fault("图片的 Base64 编码无效。") from None
        if size>MAX_IMAGE_BYTES: raise Fault("单张图片不能超过 4 MB。",413)
        parts.append((mime,data))
    return parts

def audio_wav(pcm,ms=8000):
    """Validate short 16 kHz mono PCM and wrap it in memory. Discard silent clips."""
    if not isinstance(pcm,str) or len(pcm)>341336:
        raise Fault("声音片段过大或格式有误。")
    try: raw=base64.b64decode(pcm,validate=True)
    except ValueError: raise Fault("声音片段编码有误。") from None
    if len(raw)%2 or not 16000<=len(raw)<=min(8000,ms+250)*32:
        raise Fault("声音片段时长无效。")
    if sum(1 for (n,) in struct.iter_unpack("<h",raw) if abs(n)>80)<len(raw)//200:
        raise Fault("没有取得可辨别的应用声音。")
    buf=io.BytesIO()
    with wave.open(buf,"wb") as out:
        out.setparams((1,2,16000,0,"NONE","not compressed"))
        out.writeframes(raw)
    return base64.b64encode(buf.getvalue()).decode("ascii")

def encode(x):
    return json.dumps(x,ensure_ascii=False,separators=(",",":"),allow_nan=False).encode("utf8")

def fetch(url,headers,data,timeout=70,*,pool=None):
    loc=urlsplit(url)
    if loc.scheme!="https" or not loc.hostname or loc.username is not None or loc.query or loc.fragment:
        raise Fault("服务端接口需使用完整的 HTTPS 地址。",502)
    c=pool.take(loc,timeout) if pool else http.client.HTTPSConnection(loc.hostname,loc.port,timeout=timeout)
    retained=False
    try:
        c.request("POST",loc.path or "/",encode(data),dict(headers,**{"Content-Type":"application/json","Accept":"application/json"}))
        response=c.getresponse()
        if response.status!=200:
            raise Fault("上游请求失败（HTTP %d），请检查模型、密钥、额度或服务地址。"%response.status,502)
        body=response.read(2_000_001)
        if len(body)>2_000_000: raise Fault("上游响应过大。",502)
        result=json.loads(body)
        if pool: retained=pool.keep(loc,c,response)
        return result
    except Fault: raise
    except Exception:
        raise Fault("上游连接失败或超时，请稍后再试。",502) from None
    finally:
        if not retained: c.close()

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
    streaming=True
    def __init__(self,config):
        self._chat_pool=streaming.KeepAlive()
        self.endpoint=config.get("MODEL_ENDPOINT","")
        self.key=config.get("MODEL_KEY","")
        self.model=config.get("MODEL_ID","")
        self.protocol=config.get("MODEL_PROTOCOL","openai")
        self.tavily=config.get("TAVILY_KEY","")
        self.av_model=config.get("AV_MODEL_ID","")
        self.av_key=config.get("AV_MODEL_KEY","")
        self.av_cost=float(config.get("AV_CNY_PER_CALL") or 0)
        self.av_ready=bool(self.av_key and re.fullmatch(r"gemini-[a-zA-Z0-9.-]{1,110}",self.av_model)
                           and 0<self.av_cost<1000)
        self.input=float(config.get("INPUT_CNY_PER_MILLION") or 0)
        self.output=float(config.get("OUTPUT_CNY_PER_MILLION") or 0)
        self.search_cost=float(config.get("SEARCH_CNY_PER_CALL") or 0)
        self.ready=bool(self.endpoint.startswith("https://") and self.model and self.key and
                        self.protocol in ("openai","anthropic") and
                        all(math.isfinite(x) and x>0 for x in (self.input,self.output)))
        self.tavily_ready=bool(self.tavily and 0<self.search_cost<1000)
        self.gemini_search=bool(self.ready and urlsplit(self.endpoint).hostname=="generativelanguage.googleapis.com")
        self.search_ready=True
        if not self.tavily_ready: self.search_cost=0.0

    def prepare_av(self,prompt,images,pcm=None,ms=8000):
        """Prepare a single explicitly configured phone turn without making a request."""
        if not self.av_ready: raise Fault("尚未配置手机视听模型。",409)
        frames=normalize_images(images)
        parts=[{"text":prompt}]+[{"inlineData":{"mimeType":kind,"data":data}} for kind,data in frames]
        if pcm is not None:
            if len(frames)!=2: raise Fault("声音必须附带同一段的两帧画面。")
            parts.append({"inlineData":{"mimeType":"audio/wav","data":audio_wav(pcm,ms)}})
        body={"contents":[{"role":"user","parts":parts}],
              "generationConfig":{"responseMimeType":"application/json","maxOutputTokens":2048}}
        url="https://generativelanguage.googleapis.com/v1beta/models/"+self.av_model+":generateContent"
        def call():
            reply=fetch(url,{"x-goog-api-key":self.av_key},body)
            try:
                txt="".join(p.get("text","") for p in reply["candidates"][0]["content"]["parts"]
                            if not p.get("thought"))
            except (AttributeError,TypeError,IndexError,KeyError):
                raise Fault("视听模型没有返回可用结果。",502) from None
            return parse_result(txt), self.av_cost
        return call

    def _estimate(self,prompt,cap,count):
        # Deliberately conservative pre-authorisation for unknown tokenisers.
        tokens=len(prompt.encode("utf8"))+160+1500*count
        return (tokens*self.input + max(cap,4096)*self.output)/1e6

    def quote(self,prompt,cap,images=None):
        return self._estimate(prompt,cap,len(normalize_images(images)))

    def ask(self,prompt,cap,images=None,*,emit=None):
        if not self.ready: raise Fault("请先在服务端设置模型、密钥和单价。",503)
        limit=max(cap,4096)
        parts=normalize_images(images)
        claude=self.protocol=="anthropic"
        content=prompt
        if parts:
            text={"type":"text","text":prompt}
            if claude:
                content=[{"type":"image","source":{"type":"base64","media_type":mime,"data":data}}
                         for mime,data in parts]+[text]
            else:
                content=[text]+[{"type":"image_url","image_url":{"url":f"data:{mime};base64,{data}"}}
                                for mime,data in parts]
        body={"model":self.model,"messages":[{"role":"user","content":content}],"stream":False}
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
        response=(streaming.request(self.endpoint,hdr,body,claude,emit,encode,fetch,pool=self._chat_pool)
                  if emit is not None else fetch(self.endpoint,hdr,body,pool=self._chat_pool))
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
            cost=self._estimate(prompt,cap,len(parts))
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

    def public_query(self,interests,recent):
        # Rotate only operator-provided public topics. No extra model call or private context.
        topics=[clean(x,75) for x in re.split(r"[,，、；;。\n]+",interests) if len(x.strip())>=2]
        queries=[topic+angle for angle in (""," 最新进展"," 入门"," 案例") for topic in topics]
        return next((q for q in queries if q not in recent),queries[0] if queries else "")

    def search(self,q):
        if self.gemini_search:
            items=gemini_google_search(self.model,self.key,q)
            if items: return items
        if self.tavily_ready:
            result=fetch("https://api.tavily.com/search",{"Authorization":"Bearer "+self.tavily},
                {"query":q,"search_depth":"basic","max_results":4,"include_raw_content":False,
                 "include_images":False,"include_answer":False},18)
            items=[]
            for x in result.get("results",[])[:4]:
                url=clean(x.get("url"),500)
                if not re.match(r'^https://[^@\s/?#]+(?:/|$)',url): continue
                items.append({"title":clean(x.get("title"),90),"url":url,"excerpt":clean(x.get("content"),850)})
            if items: return items
        items=free_search_ddg(q) or free_search_wiki(q)
        if not items: raise Fault("联网搜索暂时未返回结果，请稍后再试。",502)
        return items

def gemini_google_search(model,key,q):
    model_id=model.split("/",1)[1] if model.startswith("models/") else model
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,120}",model_id): return []
    url=f"https://generativelanguage.googleapis.com/v1beta/models/{model_id}:generateContent"
    payload={
        "contents":[{"role":"user","parts":[{"text":"请使用 Google 搜索以下主题，并用简洁中文总结最新事实与要点："+q}]}],
        "tools":[{"google_search":{}}],
        "generationConfig":{"maxOutputTokens":1024},
    }
    try:
        data=fetch(url,{"x-goog-api-key":key},payload,30)
    except Exception:
        return []
    cand=(data.get("candidates") or [{}])[0]
    parts=cand.get("content",{}).get("parts") or []
    summary=clean("".join(p.get("text","") for p in parts if isinstance(p,dict)),850)
    meta=cand.get("groundingMetadata") or {}
    chunks=meta.get("groundingChunks") or []
    supports=meta.get("groundingSupports") or []
    snippets={}
    for sup in supports:
        seg=clean((sup.get("segment") or {}).get("text",""),300)
        if not seg: continue
        for idx in sup.get("groundingChunkIndices") or []:
            snippets.setdefault(idx,[]).append(seg)
    items=[]
    for i,ch in enumerate(chunks):
        web=ch.get("web") if isinstance(ch,dict) else None
        if not isinstance(web,dict): continue
        uri=clean(web.get("uri"),500)
        if not re.match(r'^https://[^@\s/?#]+(?:/|$)',uri): continue
        title=clean(web.get("title"),90) or "Google 搜索结果"
        excerpt=clean(" ".join(snippets.get(i,[])),850) or summary or title
        items.append({"title":title,"url":uri,"excerpt":excerpt})
        if len(items)>=4: break
    if not items and summary:
        items.append({"title":"Google 搜索 · "+clean(q,60),"url":"https://www.google.com/search?q="+urlquote(q),"excerpt":summary})
    return items

def _get_text(host,path,timeout=15):
    c=http.client.HTTPSConnection(host,timeout=timeout)
    try:
        c.request("GET",path,headers={
            "User-Agent":"Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
            "Accept":"text/html,application/json;q=0.9,*/*;q=0.8",
            "Accept-Language":"zh-CN,zh;q=0.9,en;q=0.8",
        })
        r=c.getresponse()
        if r.status!=200: return ""
        return r.read(1_000_000).decode("utf8","replace")
    except Exception:
        return ""
    finally:
        c.close()

def _strip_tags(s):
    return clean(html.unescape(re.sub(r"<[^>]+>"," ",s)),850)

def free_search_ddg(q):
    body=_get_text("html.duckduckgo.com","/html/?"+urlencode({"q":q,"kl":"cn-zh"}))
    if not body: return []
    links=re.findall(r'<a[^>]*class="result__a"[^>]*href="([^"]+)"[^>]*>(.*?)</a>',body,re.S)
    snippets=re.findall(r'class="result__snippet"[^>]*>(.*?)</(?:a|div|span)>',body,re.S)
    items=[]
    for i,(href,raw_title) in enumerate(links):
        href=html.unescape(href)
        if "uddg=" in href:
            qs=parse_qs(urlsplit(href).query)
            href=(qs.get("uddg") or [""])[0]
        if href.startswith("//"): href="https:"+href
        url=clean(href,500)
        if not re.match(r'^https://[^@\s/?#]+(?:/|$)',url): continue
        title=_strip_tags(raw_title)[:90]
        excerpt=_strip_tags(snippets[i]) if i<len(snippets) else ""
        if title: items.append({"title":title,"url":url,"excerpt":excerpt or title})
        if len(items)>=4: break
    return items

def free_search_wiki(q):
    for host in ("zh.wikipedia.org","en.wikipedia.org"):
        body=_get_text(host,"/w/api.php?"+urlencode({"action":"query","list":"search","format":"json","utf8":1,"srlimit":4,"srsearch":q}))
        if not body: continue
        try: data=json.loads(body)
        except Exception: continue
        rows=data.get("query",{}).get("search") or []
        items=[]
        for r in rows[:4]:
            title=clean(r.get("title"),90)
            if not title: continue
            url="https://"+host+"/wiki/"+urlquote(title.replace(" ","_"))
            excerpt=_strip_tags(r.get("snippet",""))
            items.append({"title":title,"url":url,"excerpt":excerpt or title})
        if items: return items
    return []
