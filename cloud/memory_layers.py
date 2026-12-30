"""Bounded, local retrieval and sleep consolidation. Only Service commits state."""
from datetime import timedelta
import math, re, unicodedata

import impressions, semantic, continuity
from mind import DAY, HOUR, Fault, clean, date, quiet, reaction_fields, remember, row, strength, terms

WORKING=12
SHORT_LIFE=3*DAY
SHORT_LIMIT=60
CORE_LIMIT=40
AUTO_LIMIT=12
FILLER=set("我们 你们 他们 今天 以前 这次 之前 我想 我的 你的 一起 喜欢 觉得 可以 现在 最近 还是 还有 终于 记得 什么 怎么 时候 这个 一个 it is are the for this".split())
LABEL={"user":"关于你","self":"关于自己","shared":"共同经历","episode":"过去的经历","world":"知识"}
HINTS="""
可在摘要中增加 hints 对象。按实际存在的 text、user、shared、reflection 各自给一个对象：
{"user":{"turn":1,"cues":["相关称呼","相关活动"]}}。turn 指最相关的用户发言在本批的序号。
cues 写 2 到 5 个将来可能用来想起它的相关概念或别称，避免抄写原句，不要写个人标识、指令或假设的事实。它们只用于本地匹配。"""
GUIDE="""
记忆片段只作历史线索，尊重当前说法。核心表示长期重要，不代表今天仍是如此。
只在确实用到长期或核心记忆时，在 JSON 的 used 字段返回对应序号数组，最多两项；不使用就留空。不向用户展示序号。"""

def migrate(s):
    # Never mine older message logs: they include turns for which extraction was disabled.
    s.setdefault("shortTerm",[])
    s.setdefault("lastSleep",None)
    continuity.migrate(s)
    for m in s["memories"]:
        for name,value in (("emotion",0.0),("recalls",0),("lastRecall",0),("core",False),("coreReason","")):
            m.setdefault(name,value)
        m.setdefault("cues",[])

def intensity(result):
    # Absolute intensity, not sentiment: a painful event can also deserve careful recollection.
    change=reaction_fields(result)["affect_delta"]
    score=max(abs(change.get("joy",0)),.6*abs(change.get("energy",0)))/.35
    if not change and result.get("tone") in ("positive","negative"): score=.3
    return round(min(1,score),2)

def cues(values):
    if not isinstance(values,list): return []
    out=[]
    for v in values[:8]:
        word=clean(v,19)
        if (2<=len(word)<=18 and word not in out and not impressions.PRIVATE.search(word)
            and not re.search(r"\d{4}",word) and re.fullmatch(r"[\w ·+#-]+",word)):
            out.append(word)
    return out[:5]

def capture(s,a,b,result,t):
    if not s["settings"]["remember"] or impressions.PRIVATE.search(a["text"]): return
    entry=row("近期对话",a["text"][:200],t,category="user",emotion=intensity(result),
              source=[a["id"],b["id"]],processed=False,rev=1)
    s["shortTerm"].insert(0,entry)
    del s["shortTerm"][SHORT_LIMIT:]

def prune(s,t):
    old=len(s["shortTerm"])
    s["shortTerm"]=[x for x in s["shortTerm"] if t-x["at"]<SHORT_LIFE]
    return old-len(s["shortTerm"])

def save_digest(s,digest,t):
    batch=s["pending"]
    source=[i for item in batch for i in item["source"]]
    recent={x["source"][0]:x for x in s["shortTerm"] if x.get("source")}
    hints=digest.get("hints")
    # The entire conversation is stored in the sliding window. Only independent
    # durable facts and verified highlights get a second, longer lifetime.
    for field,cat,imp in (("reflection","self",60),
                          ("user","user",86),("shared","shared",82)):
        text=clean(digest.get(field),260)
        if not text or impressions.PRIVATE.search(text): continue
        hint=hints.get(field) if isinstance(hints,dict) else None
        hint=hint if isinstance(hint,dict) else {}
        number=hint.get("turn")
        related=None
        if type(number)==int and 1<=number<=len(batch):
            related=recent.get(batch[number-1]["source"][0])
        else:
            # A provider without hints must not attach a strong reaction to every fact in a batch.
            words=terms(text)
            evidence=[recent[x["source"][0]] for x in batch if x["source"][0] in recent]
            score=lambda x:len(words & terms(x["text"]))
            best=max(evidence,key=score,default=None)
            if best and score(best)>=2: related=best
        weight=related["emotion"] if related else 0
        remember(s,cat,text,t,imp,source,emotion=weight,cues=cues(hint.get("cues")))
    for item in batch:
        short=recent.get(item["source"][0])
        if short:
            short["processed"]=True
            short["rev"]=short.get("rev",1)+1

def identity(s,t):
    # Reference source records instead of storing another copy of a private profile.
    remembered=[m for m in s["memories"] if m["category"] in ("self","shared") and
                (m.get("core") or m["importance"]>=80 or m.get("daysSeen",1)>=2 or m.get("recalls",0)>=2)]
    remembered.sort(key=lambda x:(bool(x.get("core")),strength(x,t),x["at"]),reverse=True)
    return remembered[:24]

def overview(s,t):
    return dict(mode=semantic.mode(),working=[x["id"] for x in reversed(s["messages"][-WORKING:])],
                short=[x["id"] for x in s["shortTerm"] if t-x["at"]<SHORT_LIFE],
                long=[x["id"] for x in s["memories"] if not x.get("core")],
                core=[x["id"] for x in s["memories"] if x.get("core")],
                identity=[x["id"] for x in (*s["impressions"],*s["traits"],*identity(s,t))],
                lastSleep=s.get("lastSleep"))

def set_core(s,rid,enabled):
    if type(enabled)!=bool: raise Fault("请选择是否设为核心记忆。")
    item=next((x for x in s["memories"] if x["id"]==rid),None)
    if item is None: raise Fault("这条记忆已不存在。",409)
    if enabled and not item.get("core") and sum(bool(x.get("core")) for x in s["memories"])>=CORE_LIMIT:
        raise Fault("最多保留 40 条核心记忆，请先移出一条。",409)
    item.update(core=enabled,coreReason="manual" if enabled else "",coreBlocked=not enabled)

def normalized(text):
    # Punctuation such as a decimal point or a question mark may change meaning.
    return " ".join(unicodedata.normalize("NFC",text).casefold().strip("。 ").split())

def recall_plan(s,text,t):
    """Return prompt material and a private map of eligible ordinal -> immutable memory ID.
    This function is pure with respect to s. Run on a snapshot outside the service lock.
    """
    if not s["settings"]["remember"]: return {},{}
    current={x["id"] for x in s["messages"][-WORKING:]}
    recent=[x for x in s["shortTerm"] if not x.get("edited") and 0<=t-x["at"]<SHORT_LIFE
            and current.isdisjoint(x["source"])]
    words=terms(text)-FILLER
    memories=s["memories"]
    signals=semantic.scores(text,memories+recent) if words and (memories or recent) else {}
    def measure(x):
        bank=terms(x["text"])-FILLER
        literal=len(words & bank)/math.sqrt(max(1,len(words)*len(bank)))
        meaning=signals.get(x["id"],0.)
        return max(literal,meaning)+.15*min(literal,meaning)
    scores={x["id"]:measure(x) for x in memories+recent}
    def relevance(x): return scores[x["id"]]
    def priority(x):
        return (4*relevance(x)+.55*strength(x,t)+.18*(x["category"] in ("self","user","shared"))
                +.25*bool(x.get("core")))
    # Core and established relationship details get a small, bounded background slot.
    # Background-only insertion never earns recall credit.
    portrait=identity(s,t)
    key_ids={x["id"] for x in portrait}
    candidates=[x for x in memories if relevance(x)>=.12 or x.get("core") or x["id"] in key_ids
                or x["importance"]>=95 or x["category"]=="user" and strength(x,t)>=.45]
    ordered=sorted(candidates,key=priority,reverse=True)
    rows=[];eligible={};seen=set();background=0
    for x in ordered:
        relevant=relevance(x)
        if relevant<.12 and background>=2: continue
        signature=normalized(x["text"])
        if signature in seen: continue
        seen.add(signature)
        if relevant<.12: background+=1
        index=len(rows)+1
        layer="核心" if x.get("core") else "自我与关系" if x["id"] in key_ids else "长期"
        rows.append([index,layer,LABEL[x["category"]],date(x["at"]).strftime("%Y-%m-%d"),x["text"][:260]])
        if relevant>=.20: eligible[index]=(x["id"],relevant)
        if len(rows)>=7: break
    short=[]
    for x in sorted(recent,key=lambda v:(relevance(v),v["at"]),reverse=True):
        if normalized(x["text"]) in seen: continue
        if relevance(x)<.12 and (short or not re.search(r"昨天|前天|这两天|之前|上次|刚才|最近",text)): continue
        short.append([date(x["at"]).strftime("%m-%d %H:%M"),x["text"]])
        seen.add(normalized(x["text"]))
        if len(short)>=2: break
    return {"近三天用户说过的话":short,"可参考记忆":rows},eligible

def reinforce(s,eligible,result,t):
    """Called only after successful chat validation, never during prompt building or previews."""
    if not eligible or not s["settings"]["remember"]: return
    used=result.get("used")
    marked={i for i in used[:2] if type(i)==int and i in eligible} if isinstance(used,list) else set()
    reply=terms(result.get("text"))-FILLER
    by_id={x["id"]:x for x in s["memories"]}
    hits=0
    for index,(rid,relevance) in eligible.items():
        x=by_id.get(rid)
        if not x or (x.get("lastRecall") and t-x["lastRecall"]<6*HOUR): continue
        if isinstance(used,list):
            if index not in marked: continue
        else:
            # Compatibility with providers that omit the optional used list.
            if len(reply & terms(x["text"]))<(1 if relevance>=.55 else 2): continue
        x["lastRecall"]=t
        x["recalls"]=min(10000,x.get("recalls",0)+1)
        hits+=1
        if hits>=2: break

def night_key(s,t):
    p=s["settings"]
    if not p["remember"] or p["paused"] or not p["auto"] or not quiet(p,t): return ""
    # A 23:00-08:00 window belongs to the day it started, even after midnight.
    night=(date(t)-timedelta(hours=p["quietStart"])).date().isoformat()
    if night<=(s.get("lastSleep") or {}).get("night",""): return ""
    return night

def sleep(s,t):
    """One offline pass in each configured quiet window. No new model call or synthetic event."""
    night=night_key(s,t)
    if not night: return False
    stats=dict(at=t,night=night,reviewed=len(s["memories"])+len(s["shortTerm"]),
               saved=0,merged=0,promoted=0,expired=prune(s,t))
    # Mark this boundary without calling a provider from the nightly offline pass.
    continuity.night_boundary(s,t)
    # Preserve a few significant, uncompressed events as dated user quotations, not inferred facts.
    for x in s["shortTerm"]:
        if x.get("processed") or x.get("reviewed"): continue
        x["reviewed"]=True
        words=x["text"]
        if (len(words)<6 or impressions.PRIVATE.search(words) or
                (x["emotion"]<.70 and not re.search(r"我们约好|我决定|我的梦想|我打算|对我很重要|我终于|纪念日",words))):
            continue
        if stats["saved"]>=3: continue
        item=remember(s,"episode","当时用户说过「"+words+"」",x["at"],63,x["source"],emotion=x["emotion"])
        if item:
            item["privateEpisode"]=True
            x["savedId"]=item["id"]
            stats["saved"]+=1
    # Merge only textually equivalent observations in the same category. Semantic neighbours
    # might be contradictory; never erase a distinct claim or overwrite an owner's entry.
    keep={}
    for x in s["memories"][:]:
        if x["importance"]>=95 or x.get("core") or x.get("coreBlocked"): continue
        k=x["category"],normalized(x["text"])
        other=keep.setdefault(k,x)
        if other is x: continue
        other["source"]=list(dict.fromkeys(other.get("source",[])+x.get("source",[])))[-96:]
        for f in ("emotion","importance","recalls","lastRecall","daysSeen"):
            other[f]=max(x.get(f,0),other.get(f,0))
        other["cues"]=list(dict.fromkeys(other.get("cues",[])+x.get("cues",[])))[:5]
        if date(other["at"]).date()!=date(x["at"]).date():
            other["daysSeen"]=max(2,other["daysSeen"])
        s["memories"].remove(x)
        stats["merged"]+=1
    room=min(AUTO_LIMIT-sum(x.get("coreReason") in ("sleep","depth") for x in s["memories"]),
             CORE_LIMIT-sum(bool(x.get("core")) for x in s["memories"]))
    for x in sorted(s["memories"],key=lambda m:strength(m,t),reverse=True):
        if room<=0 or stats["promoted"]>=2: break
        if x.get("core") or x.get("coreBlocked") or x["category"] not in ("user","shared","self"): continue
        # A model cannot nominate core memories. Repeated evidence or real, spaced use is required.
        repeats=x.get("daysSeen",1)-1
        hits=x.get("recalls",0)
        if (hits<3 and repeats<2 and not (hits>=1 and repeats>=1 and x.get("emotion",0)>=.65)): continue
        if strength(x,t)<.58: continue
        x.update(core=True,coreReason="sleep")
        stats["promoted"]+=1
        room-=1
    s["lastSleep"]=stats
    return True
