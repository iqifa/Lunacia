"""Grounded highlights and working items. No tool invocation or permission changes."""
from datetime import datetime
import re, secrets

import impressions
from mind import DAY, HOUR, ZONE, clean, date, remember, terms
from continuity import KINDS, make_focus, put_focus, revise

GUIDE="""
若当前用户明确提到一件要继续做的事或需要跟进的事，可在本次回复附加一条
focus={"group":"work","title":"稳定简短的主题","quote":"用户本轮的完整原话片段","kind":"goal","next":"建议下一步","status":"active"}。
group 选 work（task 任务、goal 目标、promise 承诺、question 未决问题）或 watch（持续关注）。
仅引用用户本人本轮的原话，保留否定词。用户未确认的成果不可写为进度。后续进展沿用原主题，明确暂停、完成、取消才用 paused、done、cancelled。
watch 可用 due、until 表示用户明确的当地日期时间（YYYY-MM-DD HH:MM），不确定就留空，不要擅自约定提醒。无关闲聊省略整项。"""
HINTS="""
如有特别值得记住的具体事件，另用 highlights 数组（最多三条）给出 turn、quote（该轮用户逐字原话，4 至 160 字，含否定词）、
importance（重要程度 0 到 30）、growth（对她成长的意义 0 到 15）、impact（未来影响 0 到 15）。不要把情绪、推断、设想当事实。
"""

IMPORTANT=re.compile(r"对我(?:来说)?(?:非常|很|特别|真的|挺|太)?重要|这(?:件事|句话)?很重要|请你?记住|一定要记住|务必记住|千万别忘|请记得|永远记得")
GROWTH=re.compile(r"学会|第一次|我终于|我决定|从今以后|改变|梦想|成为|长大|突破|我们约")
IMPACT=re.compile(r"约好|约定|承诺|决定|未来|每周|每天|以后|明天|下周|搬家|毕业|面试|纪念日|生日|第[一二三]次")
STOP=re.compile(r"(?:不用|别|不要|无需|不必|停止|取消)(?:再|继续|一直|向我|给我)?(?:提醒|跟进|关注|问|提起|惦记|催)|(?:这件事|这个事|这事)(?:儿)?(?:算了|结束了|过去了)")
FINISH=re.compile(r"做完了|已经完成|完成了|办好了|结束了|搞定了|弄好了|读完了|解决了|面完了|实现了|已结束|已办完")
PAUSE=re.compile(r"先停|暂停|暂缓|晚点|以后再|先放|搁置|先不|改天")
CANCEL=re.compile(r"取消|作废|不做了|放弃|算了|不用了|终止")
PROGRESS=re.compile(r"进度|已经|做了|做到|做完|读到|完成|写到|读了|刚刚|目前|通过了|结果|推进|剩下|还差|[0-9]+%")
PROSPECT=re.compile(r"准备|打算|计划|如果|假如|希望|想要|以后|将要|可能|预计|还没|不确定|没有|[?？]")
DECLINE=re.compile(r"不重要|没那么重要|不用记|不要记|不想记|别记|记不住|忘掉|不必记")

def value(v,maximum):
    return max(0,min(maximum,v)) if type(v)==int else 0

def quote_for(m,c):
    if not isinstance(c,dict) or m.get("edited"): return ""
    quote=clean(c.get("quote"),161)
    if (not 4<=len(quote)<=160 or impressions.PRIVATE.search(quote)
            or not impressions.supported(m["user"],quote,quote)): return ""
    return quote

def weigh(s,clip,words,candidate=None):
    if clip.get("edited") or not words or impressions.PRIVATE.search(words): return
    c=candidate or {}
    explicit=bool(IMPORTANT.search(words) and not DECLINE.search(words))
    if DECLINE.search(words): return
    prior={date(x["at"]).date() for x in s["shortTerm"]
           if x["at"]<clip["at"] and impressions.key(x["text"])==impressions.key(clip["text"])}
    prior.discard(date(clip["at"]).date())
    weights=dict(model=value(c.get("importance"),30),emotion=round(15*clip["emotion"]),
        personal=15 if explicit else 10 if "我" in words else 4,
        growth=max(value(c.get("growth"),15),12 if GROWTH.search(words) else 0),
        impact=max(value(c.get("impact"),15),13 if IMPACT.search(words) else 0),
        repeat=min(10,5*len(prior)))
    depth=max(81 if explicit else 0,sum(weights.values()))
    if depth<=clip.get("depth",0): return
    clip.update(depth=depth,weights=weights,explicit=explicit)
    if depth<61 or len(words)<4: return
    # Keep verified evidence separate from all compressed versions of this episode.
    item=next((x for x in s["memories"] if x["id"]==clip.get("savedId")),None)
    if not item:
        item=remember(s,"episode","当时用户说过「"+words+"」",clip["at"],min(depth,94),
                      clip["source"],emotion=clip["emotion"])
    if not item or item["importance"]>=95: return
    item.update(privateEpisode=True,importance=max(item["importance"],min(depth,94)),
                depth=max(item.get("depth",0),depth))
    if (depth>=96 and not item["core"] and not item.get("coreBlocked")
            and sum(m.get("core",False) for m in s["memories"])<40
            and sum(m.get("coreReason") in ("sleep","depth") for m in s["memories"])<12):
        item.update(core=True,coreReason="depth")
    clip.update(savedId=item["id"],reviewed=True)

def highlights(s,digest):
    items=digest.get("highlights")
    if not isinstance(items,list): return
    clips={x["source"][0]:x for x in s["shortTerm"]}
    for c in items[:3]:
        n=c.get("turn") if isinstance(c,dict) else None
        if type(n)!=int or not 1<=n<=len(s["pending"]): continue
        m=s["pending"][n-1]
        quote=quote_for(m,c)
        clip=clips.get(m["source"][0])
        if quote and clip: weigh(s,clip,quote,c)

def parse_time(v,now):
    if not isinstance(v,str) or len(v)!=16: return 0
    try:
        at=int(datetime.strptime(v,"%Y-%m-%d %H:%M").replace(tzinfo=ZONE).timestamp()*1000)
    except (ValueError,OverflowError,OSError):
        return 0
    return at if now-60000<=at<=now+366*DAY else 0

def stop_requested(s,text,t):
    if not STOP.search(text): return False
    items=[x for x in s["continuity"]["watch"] if x["status"] in ("active","paused")]
    if not items: return False
    matched=[x for x in items if x["title"] in text or terms(x["title"])&terms(text)]
    if re.search(r"全部|所有|都(?:不用|别|不要)",text): matched=items
    if not matched and len(items)==1 and re.search("这件事|这个|这事|不用再问|别再问|不用提醒了|停止关注",text):
        matched=items
    if not matched:
        asked=[x for x in items if x.get("lastAsked") and 0<=t-x["lastAsked"]<DAY]
        if asked and re.search("这事|这个|这件事|不用再问|别再问",text):
            matched=[max(asked,key=lambda x:x["lastAsked"])]
    for x in matched: revise(x,t,status="cancelled",outreach=False)
    return bool(matched)

def observe(s,m,result,clip,t):
    raw=m["user"]
    weigh(s,clip,clip["text"])
    c=result.get("focus")
    quote=quote_for(m,c)
    if not quote or STOP.search(raw): return
    group=c.get("group")
    title=clean(c.get("title"),65)
    if (group not in ("work","watch") or not impressions.key(title) or len(title)>64
            or impressions.PRIVATE.search(title) or impressions.CONTROL.search(title)
            or not terms(title)&terms(quote) and title not in quote): return
    items=s["continuity"][group]
    old=next((x for x in items if impressions.key(x["title"])==impressions.key(title)),None)
    if old and (old.get("edited") or old["origin"]!="chat" or old["status"] in ("cancelled","done")): return
    status=c.get("status","active")
    if status not in ("active","paused","done","cancelled"): return
    if status!="active":
        test={"paused":PAUSE,"done":FINISH,"cancelled":CANCEL}[status]
        if not old or not test.search(quote) or status=="done" and PROSPECT.search(quote): return
    if old and old["status"]=="paused" and status=="active" and not re.search("继续|恢复|重启",quote): return
    item=old or make_focus(group,title,quote,t,"chat",m["source"])
    if not old and not put_focus(s,group,item): return
    progress=bool(PROGRESS.search(quote) or FINISH.search(quote)) and not PROSPECT.search(quote)
    revise(item,t,status=status,proof=quote,source=list(dict.fromkeys(item["source"]+m["source"]))[-40:])
    if group=="work":
        if c.get("kind") in KINDS[:-1]: item["kind"]=c["kind"]
        suggestion=clean(c.get("next"),150)
        if suggestion and not impressions.PRIVATE.search(suggestion) and not impressions.CONTROL.search(suggestion):
            item["next"]=suggestion
        if progress: item["progress"]=quote
        if status=="done": item["next"]=""
    else:
        # Model-proposed reminders are always passive. Only the owner may enable outreach.
        due=parse_time(c.get("due"),t)
        end=parse_time(c.get("until"),t)
        if due and (not item["expiresAt"] or due<item["expiresAt"]): item["dueAt"]=due
        if end>max(item["dueAt"],t): item["expiresAt"]=end
        if old: item["text"]=quote

def track_book(s,note,t):
    book=s["book"]
    if not book or book.get("skipWork") or impressions.PRIVATE.search(book["name"]): return
    key=book.setdefault("id",secrets.token_hex(8))
    item=next((x for x in s["continuity"]["work"] if x.get("bookId")==key),None)
    if item and (item["status"]!="active" or item.get("manualProgress")): return
    if not item:
        item=make_focus("work","阅读《"+book["name"][:54]+"》","按阅读开关分段阅读并保存笔记。",t,"read")
        item.update(kind="book",bookId=key)
        if not put_focus(s,"work",item): return
    done=book["pos"]>=book["length"]
    revise(item,t,progress="已读 %d%% · %d / %d 字"%(book["progress"],book["pos"],book["length"]),
           next="" if done else "从第 %d 字继续阅读。"%(book["pos"]+1),status="done" if done else "active",
           proof=note["title"],source=[note["id"]])

def detach_book(s,t):
    if not s.get("book"): return
    for x in s["continuity"]["work"]:
        if x.get("bookId") and x["bookId"]==s["book"].get("id") and x["status"]=="active":
            revise(x,t,status="paused",next="原书已移除，已保留最后进度。")

def next_goal(s):
    return next((x for x in reversed(s["thoughts"]) if not x.get("suspended")),None)

def track_goal(s,thought,t):
    if not s["settings"]["remember"] or impressions.PRIVATE.search(thought["text"]): return
    item=make_focus("work",thought["text"][:52],thought["text"],t,"self",thought["source"])
    item.update(kind="question",priority=2,thoughtId=thought["id"],next="下次推进愿望时尝试回答。")
    put_focus(s,"work",item)

def complete_goal(s,thought,note,t):
    if not s["settings"]["remember"]: return
    for x in s["continuity"]["work"]:
        if x.get("thoughtId")==thought["id"] and x["status"]=="active":
            revise(x,t,status="done",progress="已形成文字成果 · "+note["title"],next="",
                   proof=note["title"],source=x["source"]+[note["id"]])
            break
