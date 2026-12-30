"""Bounded summaries, private working state, and the owner's editing API.

Pure state transitions. Caller holds the service lock when applying an update.
The chat transcript and the owner's editable notes are separate records.
"""
import re

import impressions
from mind import DAY, HOUR, SETTINGS, Fault, clean, date, quiet, row, terms

GROUPS=("window","recent","work","watch")
STATES=("active","paused","done","cancelled")
KINDS=("task","goal","question","promise","book")
LIMIT=64
BATCH_MAX=60
SHORT_LIFE=3*DAY
SUMMARY_KEYS=("summaryTurns","summaryWindow","recentLimit","summaryIdle")

def migrate(s):
    for key in SUMMARY_KEYS: s["settings"].setdefault(key,SETTINGS[key])
    box=s.setdefault("continuity",{})
    for k in GROUPS: box.setdefault(k,[])
    # Recover dates for already eligible queued turns only, never index old chat logs.
    times={x["id"]:x["at"] for x in s["messages"]}
    for m in s["pending"]:
        m.setdefault("at",times.get(m["source"][0],s["updated"]))
    for x in s["shortTerm"]: x.setdefault("rev",1)

def stamp(t):
    return date(t).strftime("%Y-%m-%d %H:%M")

def when(at,t):
    age=max(0,t-at)
    ago=("刚刚" if age<60000 else str(age//60000)+" 分钟前" if age<HOUR
         else str(age//HOUR)+" 小时前" if age<DAY else str(age//DAY)+" 天前")
    return stamp(at)+" · "+ago

def batch_size(s,t):
    """A quiet-hour boundary closes the preceding conversation only once."""
    waiting=s["pending"]
    if not waiting: return 0
    p=s["settings"]
    gap=p["summaryIdle"]*HOUR
    count=min(p["summaryTurns"],len(waiting))
    for i in range(count):
        item=waiting[i]
        if (i and item.get("at",t)-waiting[i-1].get("at",t)>=gap): return i
        if item.get("closeBatch"): return i+1
    return count if count==p["summaryTurns"] or t-waiting[count-1].get("at",t)>=gap else 0

def night_boundary(s,t):
    if s["pending"] and s["settings"]["remember"] and quiet(s["settings"],t):
        s["pending"][-1]["closeBatch"]=True

def brief(text,proposed=None):
    short=clean(proposed,151)
    if short and len(short)<=150 and len(short)<len(text) and not impressions.PRIVATE.search(short):
        return short
    if len(text)<=150: return text
    # Retain both the opening context and the final decision if the provider omitted brief.
    return text[:92].rstrip()+" … "+text[-55:].lstrip()

def trim(s):
    p=s["settings"]
    box=s["continuity"]
    while len(box["window"])>p["summaryWindow"]:
        x=box["window"].pop()
        x.update(text=x.pop("brief"),rev=x["rev"]+1)
        box["recent"].insert(0,x)
    while len(box["recent"])>p["recentLimit"]:
        # Up to four explicit pins across both queues. The recent capacity is at least five.
        victim=next(x for x in reversed(box["recent"]) if not x.get("pinned"))
        box["recent"].remove(victim)

def push(s,digest,t):
    batch=s["pending"]
    text=clean(digest.get("text"),300)
    if not batch or not text or impressions.PRIVATE.search(text):
        raise Fault("摘要为空或包含不宜保存的内容，已保留本批对话。",502)
    ids=[rid for m in batch for rid in m["source"]]
    clips=[x for x in s["shortTerm"] if x["source"][0] in ids]
    h=digest.get("hints")
    hint=h.get("text") if isinstance(h,dict) else None
    turn=hint.get("turn") if isinstance(hint,dict) else None
    specific=batch[turn-1]["source"][0] if type(turn)==int and 1<=turn<=len(batch) else None
    weight=max((x["emotion"] for x in clips if not specific or specific in x["source"]),default=0)
    item=row("对话摘要",text,batch[-1].get("at",t),startAt=batch[0].get("at",t),
             turns=len(batch),brief=brief(text,digest.get("brief")),updated=t,rev=1,
             source=ids,pinned=False,origin="local" if digest.get("_local") is True else "chat",
             emotion=weight,depth=max((x.get("depth",0) for x in clips),default=0))
    s["continuity"]["window"].insert(0,item)
    trim(s)
    return item

def make_focus(group,title,text,t,origin="manual",source=()):
    item=row(title,text,t,updated=t,rev=1,origin=origin,source=list(source),pinned=False,
             priority=3,status="active",proof="")
    if group=="work":
        item.update(kind="task",progress="",next="")
    else:
        item.update(startsAt=0,dueAt=0,expiresAt=0,cooldown=24,outreach=False,lastAsked=0)
    return item

def put_focus(s,group,item):
    items=s["continuity"][group]
    if len(items)>=LIMIT:
        choices=[x for x in items if not x["pinned"] and x["status"] in ("done","cancelled")
                 and x["origin"]!="manual" and not x.get("edited")]
        if not choices: return False
        items.remove(min(choices,key=lambda x:x["updated"]))
    items.insert(0,item)
    return True

def revise(x,t,**changes):
    x.update(changes)
    x.update(updated=t,rev=x.get("rev",1)+1)

def active(x,t):
    return (x["status"]=="active" and x.get("startsAt",0)<=t and
            (not x.get("expiresAt") or t<x["expiresAt"]))

def available(x,t):
    return (active(x,t) and x.get("outreach") and 0<x.get("dueAt",0)<=t
            and (not x.get("lastAsked") or t-x["lastAsked"]>=x["cooldown"]*HOUR))

def rank(x,t,query=None):
    related=len((query or set()) & terms(x["title"]+" "+x["text"]))
    return (x["pinned"],available(x,t),x["priority"]+min(3,related),x["updated"])

def due_watch(s,t):
    p=s["settings"]
    if (not p["remember"] or not p["auto"] or p["paused"] or not p["contact"] or quiet(p,t)
            or s["usage"]["todayMessages"]>=p["dailyMessages"] or t-s["last"].get("contact",0)<5*HOUR
            or t-s["last"].get("chat",0)<.7*HOUR): return None
    items=s["continuity"]["watch"]
    return max((x for x in items if available(x,t)),key=lambda x:rank(x,t),default=None)

def focus_items(s,group,t,query=None):
    if not s["settings"]["remember"]: return []
    items=[x for x in s["continuity"][group] if active(x,t)]
    return sorted(items,key=lambda x:rank(x,t,query),reverse=True)[:3]

def context(s,t,text,plan):
    if not s["settings"]["remember"]: return {}
    q=terms(text)
    box=s["continuity"]
    out={}
    current={x["id"] for x in s["messages"][-12:]}
    corrections=[x for x in s["shortTerm"] if x.get("edited") and 0<=t-x["at"]<SHORT_LIFE
                 and (current.intersection(x["source"]) or q&terms(x["text"]))]
    if corrections:
        out["管理员更正（优先于旧聊天，不作为用户原话）"]=[
            [stamp(x["at"]),x["text"]] for x in sorted(corrections,key=lambda v:v["updated"],reverse=True)[:3]]
    def summary(x):
        date_span=when(x["at"],t)
        if x.get("startAt") and x["startAt"]//60000!=x["at"]//60000:
            date_span=stamp(x["startAt"])+" 至 "+date_span
        return [date_span,x["text"]]
    if box["window"]:
        out["最近几段对话摘要"]=[summary(x) for x in reversed(box["window"])]
    recent=[]
    for i,x in enumerate(box["recent"]):
        related=len(q&terms(x["text"]))
        if x["pinned"] or related or i==0 and re.search("上次|最近|之前|前几天|后来",text):
            recent.append(((x["pinned"],related,x["at"]),summary(x)))
    if recent: out["相关近期记忆"]=[a for _,a in sorted(recent,reverse=True)[:3]]
    work=focus_items(s,"work",t,q)
    if work:
        out["工作记忆（下一步尚未完成）"]=[
            dict(目标=x["title"],说明=x["text"][:160],进度=x["progress"][:160] or "未确认",
                 下一步=x["next"][:120],更新=when(x["updated"],t)) for x in work]
    watch=focus_items(s,"watch",t,q)
    if watch:
        out["持续关注（仅在合适时自然回应）"]=[
            [x["title"],x["text"][:175],
             "暂不追问" if x["dueAt"]>t or x["lastAsked"] and t-x["lastAsked"]<x["cooldown"]*HOUR else "不预设结果",
             stamp(x["dueAt"]) if x["dueAt"] else ""] for x in watch]
    # A verified recall can stay in conversational focus briefly. No new recall credit.
    seen={v[-1] for v in plan.get("可参考记忆",[])}
    fresh=[x for x in s["memories"] if x.get("lastRecall") and 0<=t-x["lastRecall"]<2*HOUR
           and x["text"][:260] not in seen and not x.get("privateEpisode")]
    if fresh:
        out["刚提到过的往事"]=[[stamp(x["at"]),x["text"][:130]] for x in
                              sorted(fresh,key=lambda x:x["lastRecall"],reverse=True)[:2]]
    return out

def overview(s,t):
    box=s["continuity"]
    data=dict(box)
    # The admin can inspect stalled batches even after a short-lived excerpt has expired.
    queued={m["source"][0]:m for m in s["pending"]}
    data["clips"]=[]
    for x in s["shortTerm"]:
        m=queued.pop(x["source"][0],None)
        if m or t-x["at"]<SHORT_LIFE:
            data["clips"].append(dict(x,queued=bool(m),**({"text":m["user"],"assistant":m["assistant"]} if m else {})))
    for m in reversed(list(queued.values())):
        data["clips"].append(dict(id=m["source"][0],source=m["source"],rev=m.get("rev",1),
                                  at=m["at"],title="待整理对话",text=m["user"],assistant=m["assistant"],
                                  processed=False,queued=True,queueOnly=True))
    data.update(now=t,ready=batch_size(s,t),zone=date(t).strftime("%z"),
                focus=[x["id"] for g in ("work","watch") for x in focus_items(s,g,t)])
    return data

def forget(s,rid):
    for k in GROUPS:
        items=s["continuity"][k]
        items[:]=[x for x in items if rid not in x["source"] and x.get("thoughtId")!=rid]

def _text(v,limit,required=False):
    value=clean(v,limit+1)
    if (type(v)!=str or len(value)>limit or required and not value
            or impressions.CONTROL.search(value.replace("\n","").replace("\r",""))):
        raise Fault("内容为空、过长或包含不可用字符，请检查后再保存。")
    if impressions.PRIVATE.search(value):
        raise Fault("请去掉敏感信息或明确要求不留存的内容。")
    return value

def _int(v,lo,hi):
    if type(v)!=int or not lo<=v<=hi: raise Fault("数值或时间超出可设置的范围。")
    return v

def _bool(v):
    if type(v)!=bool: raise Fault("开关值无效。")
    return v

def _clip_edit(s,c,t):
    rid=c.get("id")
    x=next((v for v in s["shortTerm"] if v["id"]==rid),None)
    source=x["source"][0] if x else rid
    m=next((v for v in s["pending"] if v["source"][0]==source),None)
    if not x and (not m or any(v["source"][0]==source for v in s["shortTerm"])):
        raise Fault("这条对话已移动，请刷新后再试。",409)
    check_rev(c,x or m)
    change=c.get("patch")
    if c["action"]=="save":
        if not isinstance(change,dict) or not change or set(change)-{"text","assistant"}:
            raise Fault("请填写短期记忆内容。")
        value=_text(change.get("text",m["user"] if m else x["text"]),540 if m else 200,True)
        reply=_text(change.get("assistant",m["assistant"]),200) if m else ""
        if not m and "assistant" in change: raise Fault("这批对话已完成整理，请刷新。",409)
        if m: revise(m,t,user=value,assistant=reply,edited=True)
        if x:
            revise(x,t,text=value[:200],edited=True,reviewed=True)
            # A revision is an owner's note, never an exact quotation.
            x.pop("depth",None)
            x.pop("weights",None)
    elif c["action"]=="delete":
        if x: s["shortTerm"].remove(x)
        if m: s["pending"].remove(m)
    else: raise Fault("对话片段由聊天自动创建。")
    if x and x.get("savedId"):
        saved=x.pop("savedId")
        s["memories"][:]=[a for a in s["memories"] if a["id"]!=saved or a["importance"]>=95 or a.get("core")]

def check_rev(c,x):
    if (not x or type(c.get("rev"))!=int or c["rev"]!=x.get("rev",1)):
        raise Fault("这条记录已变化，请刷新后重新编辑。",409)

def edit(s,c,t):
    group=c.get("group")
    action=c.get("action")
    if action not in ("create","save","delete"): raise Fault("请选择要执行的操作。")
    if group=="clips": return _clip_edit(s,c,t)
    if group not in GROUPS: raise Fault("不支持的记忆类别。")
    box=s["continuity"]
    items=box[group]
    old=next((x for x in items if x["id"]==c.get("id")),None)
    if action!="create":
        check_rev(c,old)
        if action=="delete":
            items.remove(old)
            unlink(s,old)
            return
    elif "id" in c: raise Fault("新建记录不能指定已有编号。")
    changes=c.get("patch")
    if not isinstance(changes,dict) or not changes: raise Fault("没有要修改的内容。")
    allowed={"text","pinned"}
    if group in ("window","recent"):
        if group=="window": allowed.add("brief")
        allowed.add("at")
        item=old.copy() if old else row("手动摘要","",t,turns=0,pinned=False,origin="manual",source=[],rev=0,startAt=t)
        size=300 if group=="window" else 150
        item["text"]=_text(changes.get("text",item["text"]),size,True)
        if "at" in changes:
            at=_int(changes["at"],1,t+60000)
            if at!=item["at"]:
                item.update(at=at,startAt=at)
        if group=="window":
            short=_text(changes["brief"],150) if "brief" in changes else item.get("brief","") if "text" not in changes else ""
            item["brief"]=brief(item["text"],short)
        if changes.get("pinned") is True and not item["pinned"]:
            if sum(x["pinned"] for k in ("window","recent") for x in box[k])>=4:
                raise Fault("摘要最多置顶 4 条，请先取消一条置顶。")
        if group=="recent" and not old and len(items)>=s["settings"]["recentLimit"]:
            raise Fault("近期记忆已满，请先删除一条或调高容量。")
    else:
        allowed.update(("title","priority","status"))
        item=old.copy() if old else make_focus(group,"","",t)
        item["title"]=_text(changes.get("title",item["title"]),64,True)
        item["text"]=_text(changes.get("text",item["text"]),360)
        item["priority"]=_int(changes.get("priority",item["priority"]),1,5)
        item["status"]=changes.get("status",item["status"])
        if item["status"] not in STATES: raise Fault("请选择有效状态。")
        if any(x is not old and impressions.key(x["title"])==impressions.key(item["title"]) for x in items):
            raise Fault("已有同名事项，请修改原记录。")
        if group=="work":
            allowed.update(("kind","progress","next"))
            item["kind"]=changes.get("kind",item["kind"])
            if item["kind"] not in KINDS: raise Fault("工作类型无效。")
            for k in ("progress","next"): item[k]=_text(changes.get(k,item[k]),240)
        else:
            allowed.update(("startsAt","dueAt","expiresAt","cooldown","outreach"))
            for key in ("startsAt","dueAt","expiresAt"):
                item[key]=_int(changes.get(key,item[key]),0,4102444799999)
            item["cooldown"]=_int(changes.get("cooldown",item["cooldown"]),1,720)
            item["outreach"]=_bool(changes.get("outreach",item["outreach"]))
            if item["outreach"] and not item["dueAt"]: raise Fault("允许主动询问时，请设置最早询问时间。")
            times=[item[k] for k in ("startsAt","dueAt","expiresAt") if item[k]]
            if times!=sorted(times) or item["expiresAt"] and item["expiresAt"]<=max(item["startsAt"],item["dueAt"]):
                raise Fault("请按开始、最早询问、结束的顺序设置时间。")
    if set(changes)-allowed: raise Fault("这条记录包含不允许修改的字段。")
    item["pinned"]=_bool(changes.get("pinned",item["pinned"]))
    if group=="work" and item.get("bookId") and ("progress" in changes or "next" in changes):
        item["manualProgress"]=True
    revise(item,t,edited=True)
    if old: items[items.index(old)]=item
    elif group in ("window","recent"): items.insert(0,item)
    elif not put_focus(s,group,item): raise Fault("已达到事项数量上限，请先整理旧记录。")
    if group in ("window","recent"):
        items.sort(key=lambda x:x["at"],reverse=True)
        trim(s)
    elif group=="work" and item.get("thoughtId"):
        for thought in s["thoughts"]:
            if thought["id"]==item["thoughtId"]:
                thought["suspended"]=item["status"]!="active"
                if changes.keys() & {"next","text","title"}:
                    thought["text"]=(item["next"] or item["text"] or item["title"])[:150]

def unlink(s,item):
    if item.get("thoughtId"):
        s["thoughts"][:]=[v for v in s["thoughts"] if v["id"]!=item["thoughtId"]]
    if item.get("bookId") and (s.get("book") or {}).get("id")==item["bookId"]:
        s["book"]["skipWork"]=True
