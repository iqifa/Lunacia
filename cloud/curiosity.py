"""Bounded personal interests reconstructed from activity evidence, never from chat for search."""
import re
from mind import DAY, HOUR, clean, terms

CREATIVE=("create","associate","goal")
WEIGHTS={"read":8,"web":6,"create":4,"associate":3,"goal":5,"phone":5}
TOPIC=re.compile(r"[\u3400-\u9fffA-Za-z][\u3400-\u9fff A-Za-z0-9+#·-]{1,19}")
IGNORE={"喜欢","个人信息","用户","手机","操控","搜索结果","视频","网页","搜索","我自己","私人","暂无","无"}
def public(s):
    text=s["settings"]["interests"]
    return list(dict.fromkeys(clean(x,75) for x in re.split(r"[,，、；;。\n]+",text) if len(x.strip())>=2))[:24]

def evidence(s,kind,res,title,text):
    """Keep only a short literal in the new note. A learned topic never grants search access."""
    if not s["settings"]["remember"] or kind not in WEIGHTS or kind=="phone": return ""
    topic=clean(res.get("interest"),100)
    if TOPIC.fullmatch(topic) and topic not in IGNORE and topic in title+" "+text and not re.search(r"\d{4}",topic):
        return topic
    return ""

def table(s,t):
    # Recomputing from the bounded activity list makes deleting evidence immediately effective.
    known=public(s)
    scores={name:dict(name=name,public=True,score=10,count=0,last=0,source="") for name in known}
    if s["settings"]["remember"]:
        for note in s["activities"][:60]:
            kind=note.get("kind")
            if kind not in WEIGHTS: continue
            if kind=="phone" and (note.get("outcome")!="completed" or note.get("mode")!="explore"): continue
            elapsed=max(0,t-note["at"])
            if elapsed>14*DAY: continue
            raw=note["title"]+" "+note["text"][:450]
            chosen=note.get("interest","")
            names=[x for x in known if x in raw]
            if chosen and chosen not in names and TOPIC.fullmatch(chosen): names.append(chosen)
            for topic in names[:3]:
                item=scores.setdefault(topic,dict(name=topic,public=False,score=2,count=0,last=0,source=""))
                item["score"]+=WEIGHTS[kind]*.5**(elapsed/(3*DAY))
                item["count"]+=1
                if note["at"]>item["last"]:
                    item.update(last=note["at"],source=kind)
    for item in scores.values():
        age=t-item["last"]
        item["score"]=round(min(50,item["score"]),1)
        item["cooling"]=bool(item["last"] and age<3*HOUR)
        item["priority"]=round(item["score"]-max(0,48*(1-age/(6*HOUR))),1)
    return sorted(scores.values(),key=lambda x:x["priority"],reverse=True)

def interests(s,t):
    return [a["name"] for a in table(s,t) if not a["cooling"]][:3]

def search_pool(s,t):
    # Send only the operator's explicit list, never the inferred labels, notes or phone content.
    allowed=public(s)
    return "、".join(x["name"] for x in table(s,t) if x["name"] in allowed)

def pause(s,t):
    info=s.get("writingPause") or {}
    until=info.get("until",0)
    if until<=t: return 0
    at=info.get("at",0)
    if s["last"].get("chat",0)>at: return 0
    if any(x["at"]>at and (x.get("kind") in ("read","web") or
               x.get("kind")=="phone" and x.get("outcome")=="completed") for x in s["activities"][:8]): return 0
    return until

def cool(s,t,kind):
    old=s.get("writingPause",{})
    repeats=min(4,1+old.get("repeats",0)) if 0<=t-old.get("at",0)<=12*HOUR else 1
    s["writingPause"]={"at":t,"until":t+HOUR*2**(repeats-1),"repeats":repeats,"kind":kind}

def similar(a,b):
    a,b=clean(a,600).lower(),clean(b,600).lower()
    strip=lambda x:re.sub(r"[\W_]+","",x)
    if not a or not b: return False
    if strip(a)==strip(b): return True
    x,y=terms(a),terms(b)
    return min(len(x),len(y))>=5 and len(x&y)>=.75*len(x|y)

def allow_question(s,question,completed):
    if not question or similar(question,completed): return False
    return not any(similar(q["text"],question) for q in s["thoughts"])

def repeated_contact(s,kind,res,t):
    text=clean(res.get("text"),260)
    if not text: return False
    if kind=="contact":
        return any(m.get("proactive") and m["at"]>=t-DAY and similar(m["text"],text) for m in s["messages"][-30:])
    if kind=="phone":
        return any(r["at"]>=t-DAY and similar(r["text"],text) for r in s["requests"])
    return False
