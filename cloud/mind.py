"""Deterministic state transitions. No external calls and no model-selected privilege changes."""
from datetime import datetime, timedelta, timezone
import hashlib, math, os, re, secrets, time

ZONE = timezone(timedelta(hours=float(os.getenv("UTC_OFFSET", "8"))))
HOUR = 3600_000
DAY = 24 * HOUR
EXPRESSION_TTL = 15 * 60_000
EXPRESSIONS = dict(calm="平静",happy="开心",angry="生气",hurt="委屈",curious="好奇",
                   sleepy="困倦",shy="害羞",thoughtful="沉思",excited="兴奋")
EXPRESSION_HINT = (
    '有对话回复时，在正文之后另加 "expression" 字段，按你此刻自己的感受选择一个英文值。'
    + "、".join(key+"（"+label+"）" for key,label in EXPRESSIONS.items())
    + '。平常用 calm，别照搬对方情绪，不用表情施压。正文不要写字段名。\n')
LABELS = dict(curiosity="好奇",knowledge="求知",social="社交",creation="创作",achievement="成就",
              beauty="审美",reflection="自省",bond="关系",autonomy="自主",rest="休息")
INITIAL = dict(zip(LABELS, (61,55,36,42,46,30,39,37,55,26)))
# During free time each drive tends toward a baseline at a different rate.
TARGET = dict(zip(LABELS, (95,86,73,83,81,75,78,71,72,17)))
HALF = dict(zip(LABELS, (5,9,12,16,16,24,12,24,16,4)))
EFFECTS = {
    "chat":{"social":-18,"bond":-12,"curiosity":4,"reflection":4,"rest":2},
    "read":{"knowledge":-24,"curiosity":8,"beauty":-5,"reflection":7,"rest":9},
    "web":{"knowledge":-12,"curiosity":-20,"achievement":-7,"rest":9},
    "create":{"creation":-28,"beauty":-19,"achievement":-12,"autonomy":-8,"rest":10},
    "associate":{"curiosity":5,"reflection":-19,"autonomy":-14,"rest":4},
    "goal":{"achievement":-22,"curiosity":4,"autonomy":-12,"rest":7},
    "contact":{"social":-24,"bond":-14,"rest":3},
    "phone":{"autonomy":-15,"rest":3},
    "phone_reject":{},
    "screen_step":{},
    "journal":{"reflection":-28,"rest":5},
    "dream":{"reflection":-6,"rest":-19},
    "compress":{"reflection":-15,"rest":4},
    "rest":{"rest":-28},
}
SETTINGS = {**dict.fromkeys(("name","gender","age","personality","style","values","interests","goals","relationship","background"),""),
    "auto":False,"paused":False,"web":False,"read":False,"contact":False,"phone":False,
    "dream":True,"remember":True,"afterResult":True,"quietStart":23,"quietEnd":8,"minGap":30,"maxGap":120,
    "dailyCalls":25,"dailyMessages":2,"monthly":400,"baseCost":60,"messageParts":6,"laterChecks":2,
    "summaryTurns":6,"summaryWindow":3,"recentLimit":20,"summaryIdle":6}
RANGES = {"quietStart":(0,23),"quietEnd":(0,23),"minGap":(10,240),"maxGap":(10,720),
          "messageParts":(1,12),"laterChecks":(0,5),
          "dailyCalls":(1,200),"dailyMessages":(0,10),"monthly":(1,10000),"baseCost":(0,10000),
          "summaryTurns":(3,10),"summaryWindow":(1,5),"recentLimit":(5,40),"summaryIdle":(1,24)}
GROUPS = ("messages","memories","activities","dreams","thoughts","diary","traits","requests","impressions","shortTerm")
CATEGORIES = ("user","self","shared","world","episode")
NAMES = dict(read="继续阅读", web="查阅资料",create="自由创作",goal="推进愿望",associate="随机联想",journal="写日记",
             dream="梦境",rest="休息",contact="主动问候",phone="申请手机操作",compress="整理记忆",chat="聊天",
             phone_reject="回应拒绝",screen_step="查看屏幕")
class Fault(Exception):
    def __init__(self, message, status=400):
        super().__init__(message)
        self.status=status

def now():
    return int(time.time()*1000)

def date(t):
    return datetime.fromtimestamp(t/1000,ZONE)

def clean(x,limit=500):
    if not isinstance(x,str):
        return ""
    return x.encode("utf8","replace").decode().replace("\0","").strip()[:limit]

def row(title,text,t,**kw):
    return dict(id=secrets.token_hex(8),title=clean(title,100),text=clean(text,6000),at=t,**kw)

def initial(t):
    s={k:[] for k in GROUPS}
    s.update(settings=SETTINGS.copy(),drives=INITIAL.copy(),updated=t,usage={},activity="等待交流",next=0,
             book=None,last={},pending=[],nonces=[],affect={"joy":0.0,"energy":0.0},errors=0,
             workingThoughts=[],screen=None,lastSleep=None,
             continuity={k:[] for k in ("window","recent","work","watch")})
    rollover(s,t)
    return s

def rollover(s,t):
    today=date(t).date().isoformat()
    u=s["usage"]
    if u.get("month")!=today[:7]:
        u.update(month=today[:7],cost=0.0)
    if u.get("day")!=today:
        u.update(day=today,todayCalls=0,todayMessages=0)

def quiet(p,t):
    h=date(t).hour
    a,b=p["quietStart"],p["quietEnd"]
    return (a<=h<b) if a<=b else (h>=a or h<b)

def bound(v):
    return min(100,max(0,v))

def decay(s,t):
    """Use elapsed wall time, not the number of times the UI happened to poll."""
    if "recentExpression" in s and t>=s["recentExpression"]["until"]:
        del s["recentExpression"]
    dt=min(24*90,max(0,(t-s["updated"])/HOUR))
    if not dt: return
    for k,v in s["drives"].items():
        baseline=bound(TARGET[k]+s.get("inclination",{}).get(k,0))
        s["drives"][k]=baseline+(v-baseline)*2**(-dt/HALF[k])
    for k in s["affect"]:
        s["affect"][k]*=2**(-dt/5)
    s["updated"]=t

def valid_expression(value):
    if not isinstance(value,str) or len(value)>20: return None
    key=value.strip().lower()
    if key in EXPRESSIONS: return key
    return next((k for k,v in EXPRESSIONS.items() if v==key),None)

def appearance(s):
    """Pair the visible mood with a fixed local portrait, including legacy mood labels."""
    recent=s.get("recentExpression")
    if recent and s["updated"]<recent["until"]:
        key=recent["key"]
        return key,EXPRESSIONS[key]
    d=s["drives"]
    joy,energy=s["affect"]["joy"],s["affect"]["energy"]
    if d["rest"]>=72: return "sleepy","有些疲惫"
    if joy<=-.30 and energy>=.18: return "angry","生气"
    if joy<=-.30 and energy<=-.18: return "hurt","委屈"
    if joy<-.32: return "thoughtful","若有所思"
    if joy>=.28 and energy>=.30: return "excited","兴致勃勃"
    if joy>=.28: return "happy","愉快"
    if energy>.40: return "excited","兴致勃勃"
    if d["curiosity"]>78: return "curious","好奇"
    if d["reflection"]>69: return "thoughtful","沉思"
    return "calm","平静"

def mood(s):
    return appearance(s)[1]

def stamp_expression(s,msg,value,continuation=False):
    """Only public, delivered replies can set the temporary facial expression."""
    key=valid_expression(value)
    if key:
        s["recentExpression"]=dict(key=key,until=msg["at"]+EXPRESSION_TTL,source=msg["id"])
    elif not continuation:
        s.pop("recentExpression",None)
    msg["expression"]=appearance(s)[0]

def deltas(values,keys,limit):
    if not isinstance(values,dict): return {}
    return {k:max(-limit,min(limit,v)) for k,v in values.items() if k in keys and
            (type(v)==int or type(v)==float and math.isfinite(v))}

def reaction_fields(r):
    return dict(drive_delta=deltas(r.get("drive_delta"),LABELS,25),
                affect_delta=deltas(r.get("affect_delta"),("joy","energy"),.35),
                drive_reason=clean(r.get("drive_reason"),160))

def apply_event(s,kind,t,reaction=None):
    decay(s,t)
    before=s["drives"].copy()
    r=reaction if isinstance(reaction,dict) else {}
    fields=reaction_fields(r)
    drives,affect=fields["drive_delta"],fields["affect_delta"]
    for k,v in (drives or EFFECTS[kind]).items():
        s["drives"][k]=bound(s["drives"][k]+v)
    novel=r.get("novel") is True and kind!="dream"
    if not drives and novel:
        s["drives"]["curiosity"]=bound(s["drives"]["curiosity"]+4)
    if not affect and kind!="dream":
        sentiment=r.get("tone")
        affect={"energy":.12 if novel else 0,
                "joy":.13 if sentiment=="positive" else -.1 if sentiment=="negative" else 0}
    for k,v in affect.items():
        s["affect"][k]=max(-1,min(1,s["affect"][k]+v))
    focus={"read":"knowledge","web":"curiosity","create":"creation","goal":"achievement","associate":"reflection"}.get(kind)
    if focus and r.get("tone") in ("positive","negative") and t-s["last"].get("learn_"+focus,0)>=DAY:
        traits=s.setdefault("inclination",{})
        traits[focus]=max(-6,min(6,traits.get(focus,0)+(.5 if r["tone"]=="positive" else -.5)))
        s["last"]["learn_"+focus]=t
    s["last"][kind]=t
    log=s.setdefault("driveLog",[])
    changes={k:[round(v,1),round(s["drives"][k],1)] for k,v in before.items() if abs(v-s["drives"][k])>=.05}
    log.insert(0,dict(at=t,label=NAMES[kind],changes=changes,reason=fields["drive_reason"]))
    del log[20:]

def schedule(s,t,rng):
    p=s["settings"]
    if p["paused"] or not p["auto"]:
        s["next"]=0
        return
    d=s["drives"]
    energy=(max(v for k,v in d.items() if k!="rest")-d["rest"]*.7)/100
    lo,hi=p["minGap"],p["maxGap"]
    gap=rng.triangular(lo,hi,lo+(hi-lo)*max(.1,min(.92,1-energy)))
    if quiet(p,t): gap=max(gap,100)
    s["next"]=int(t+gap*60000)

def alive_requests(s,t):
    expired=[]
    for r in s["requests"]:
        if r["status"] in ("pending","approved") and r["expires"]<=t:
            r["status"]="expired"
            r.pop("grant",None)
            expired.append(r)
    return expired

def revoke(s):
    for r in s["requests"]:
        if r["status"] in ("pending","approved"):
            r["status"]="revoked"
            r.pop("grant",None)

def options(s,t,rng,can_search,*,memory_managed=False,writing_paused=False):
    """Return ranked permitted choices, or a single mandatory housekeeping action."""
    p=s["settings"]; d=s["drives"]; last=s["last"]
    age=lambda k:(t-last.get(k,0))/HOUR
    newday=lambda k:date(last.get(k,0)).date()!=date(t).date()
    asleep=quiet(p,t)
    from continuity import batch_size, due_watch
    if not memory_managed and p["remember"] and batch_size(s,t):
        return ["compress"]
    if asleep:
        if p["dream"] and age("dream")>=19 and (s["memories"] or s["activities"] or s["thoughts"]):
            return ["dream"]
        if newday("journal") and age("journal")>18 and (s["messages"] or s["activities"]):
            return ["journal"]
        return ["rest"]
    if d["rest"]>=80: return ["rest"]
    if date(t).hour>=20 and newday("journal") and age("journal")>=18:
        return ["journal"]
    if p["dream"] and 3<=date(t).hour<7 and age("dream")>=19 and s["memories"]:
        return ["dream"]
    weight={"create":.68*d["creation"]+.32*d["beauty"],
            "goal":.7*d["achievement"]+.3*d["autonomy"]+(8 if s["thoughts"] else 0),
            "associate":.55*d["reflection"]+.45*d["curiosity"],
            "rest":d["rest"]}
    b=s["book"]
    if p["read"] and b and b["progress"]<100:
        weight["read"]=d["knowledge"]+12
    if can_search and p["web"] and p["interests"].strip() and age("web")>=3:
        weight["web"]=d["curiosity"]+2
    if p["contact"] and s["usage"]["todayMessages"]<p["dailyMessages"] and age("contact")>=5 and age("chat")>=.7:
        weight["contact"]=.68*d["social"]+.32*d["bond"]+10
        if due_watch(s,t): weight["contact"]+=32
    if p["phone"] and age("phone")>=8 and not any(r["status"] in ("pending","approved") for r in s["requests"]):
        weight["phone"]=.7*d["autonomy"]+.3*d["achievement"]
    if not any(not x.get("suspended") for x in s["thoughts"]): weight.pop("goal",None)
    if writing_paused:
        for kind in ("create","associate","goal"): weight.pop(kind,None)
    # A sequence of drafts is a poor source for another draft. Prefer a fresh input or a break.
    recent=s["activities"][:2]
    if len(recent)==2 and all(x.get("kind") in ("create","associate","goal") and t-x["at"]<4*HOUR for x in recent):
        for k in ("create","associate","goal"):
            if k in weight: weight[k]-=35
        for k in ("read","web","rest"):
            if k in weight: weight[k]+=16
    scores={k:v+rng.uniform(-9,9)-max(0,22-age(k)*5) for k,v in weight.items()}
    ordered=sorted(scores,key=scores.get,reverse=True)
    return ordered[:4]

def terms(text):
    text=clean(text,1800).lower()
    items=re.findall(r'[a-z0-9_]{2,}|[\u3400-\u9fff]{2,}',text)
    return {w[i:i+2] for w in items if ord(w[0])>255 for i in range(len(w)-1)} | {w for w in items if ord(w[0])<256}

def remember(s,category,text,t,importance=65,source=None,*,emotion=0.0,cues=()):
    text=clean(text,420)
    if not text or category not in CATEGORIES: return
    match=next((m for m in s["memories"] if m["text"]==text and m["category"]==category),None)
    if match:
        if importance>=95: match.update(source=[],importance=importance,at=t)
        elif match["importance"]<95:
            match["emotion"]=max(match.get("emotion",0),emotion)
            match["cues"]=list(dict.fromkeys([*cues,*match.get("cues",[])]))[:5]
            match["source"]=list(dict.fromkeys([*match.get("source",[]),*(source or [])]))[-96:]
            if date(t).date()>date(match.get("lastSeen",match["at"])).date():
                match["daysSeen"]=min(99,match.get("daysSeen",1)+1)
            match["lastSeen"]=max(t,match.get("lastSeen",match["at"]))
        return match
    m=row({"user":"关于你","self":"关于自己","shared":"共同经历","world":"知识","episode":"经历"}[category],
          text,t,category=category,importance=importance,source=source or [],
          emotion=emotion,cues=list(cues)[:5],recalls=0,lastRecall=0,core=False,coreReason="")
    s["memories"].insert(0,m)
    if len(s["memories"])>800:
        ordinary=[x for x in s["memories"] if not x.get("core")]
        pool=[x for x in ordinary if x["importance"]<95]
        victim=min(pool,key=lambda x:strength(x,t)) if pool else ordinary[-1]
        s["memories"].remove(victim)
        if victim is m: return None
    return m

def strength(m,t):
    # Keep the original date. Spaced recall resets decay without rewriting the event.
    days=max(0,t-max(m["at"],m.get("lastRecall",0),m.get("lastSeen",0)))/DAY
    base=m["importance"]/100
    emotion=m.get("emotion",0)
    repeats=min(8,m.get("recalls",0))
    half=(4+240*base**3)*(1+.85*emotion+.20*repeats)
    score=min(1,base+.12*emotion+.025*repeats)*2**(-days/half)
    return max(.90,score) if m.get("core") else score

def recall(s,text,t,limit=7):
    q=terms(text)
    def rank(m):
        k=terms(m["text"])
        relevance=len(q&k)/math.sqrt(max(1,len(q)*len(k)))
        personal=.18 if m["category"] in ("self","user","shared") else 0
        return 5*relevance+.6*strength(m,t)+personal
    ordered=sorted((m for m in s["memories"] if not m.get("privateEpisode")),key=rank,reverse=True)
    return [m["category"]+" · "+m["text"] for m in ordered[:limit]]
