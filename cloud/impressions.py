"""A small, editable collection of observations grounded in the owner's own messages."""
import json, re
from mind import DAY, Fault, clean, date, row, terms

LIMIT=24
LABELS={"care":"相处方式","preference":"喜好与习惯","concern":"在意的事",
        "boundary":"相处边界","moment":"共同回忆"}
KINDS={"manual":"本人确认","stated":"本人说过","inferred":"初步印象，可能有误"}
PRIVATE=re.compile(r"(?i)(?:密码|口令|密钥|令牌|验证码|身份证|银行卡|住址|门牌|病历|诊断|精确位置|"
                   r"(?:别|不要|不用|不许|不想让你)(?:再|给我|把这.{0,8}?)?(?:记住|记录|记下|存档|保存|写入记忆)|"
                   r"password|api[ _-]?key|bearer\s|sk-|\d{7,}|[\w.+-]+@[\w.-]+\.\w+|https?://)")
CONTROL=re.compile(r"[\x00-\x1f\u202a-\u202e\u2066-\u2069]")
NEGATION=re.compile(r"不|没|别|讨厌|拒绝|从未|避免|禁止|反感|再也|并非|\b(?:no|not|never|don't|dislike)\b",re.I)
CLAUSE=re.compile(r"[\n.!?。！？；;，,]")

def key(title):
    return re.sub(r"[\W_]+","",title.casefold())

def same_observation(a,b):
    def normalized(text):
        return key(re.sub("可能|似乎|好像|看起来|大概|也许","",text))
    return normalized(a)==normalized(b)

def supported(original,quote,text):
    """Reject clipped negations, including a negation just before the quoted words."""
    start=original.find(quote)
    if start<0 or PRIVATE.search(original) or CONTROL.search(quote): return False
    prefix=CLAUSE.split(original[:start])[-1]
    suffix=CLAUSE.split(original[start+len(quote):])[0]
    if NEGATION.search(prefix+suffix) and not NEGATION.search(quote): return False
    if NEGATION.search(quote) and not NEGATION.search(text): return False
    return True

def instructions(s):
    # Only topic names are needed for merging. Never send evidence, private IDs or the entire profile.
    if not s["settings"]["remember"]: return ""
    topics=[x["title"] for x in s["impressions"]]
    return """
在同一摘要对象内可加 impressions 数组，最多 3 条，没有就留空。只根据本批用户本人的话，记录将来相处值得记住的具体细节。
每条格式 {"category":"care","title":"倾诉时","text":"对方难过时更希望我先听，等对方问了再给建议。","kind":"stated","turn":2,"quote":"我难过时希望你先听"}。
category 选 care 相处方式、preference 喜好习惯、concern 在意的事、boundary 明确边界、moment 两人共同的小回忆。
turn 是本批用户消息序号，从 1 开始。quote 逐字引用该条中包含否定词的完整意思（4至80字）。明确表达用 stated，谨慎的观察用 inferred。不要推断身份、健康等敏感信息，不把暂时情绪当性格，不记录拒绝留存的内容。示例不能当证据。
title 为稳定主题（至多24字），变化时沿用已有主题，只保留最新意思。text 至多120字，写成自然具体的相处印象，不给人贴标签。不要在 user 等摘要字段重复。已有主题仅供匹配："""+json.dumps(topics,ensure_ascii=False,separators=(",",":"))+"\n"

def batch(pending):
    return [{"turn":i,"user":m["user"],"assistant":m["assistant"],
             **({"at":date(m["at"]).strftime("%Y-%m-%d %H:%M")} if m.get("at") else {})}
            for i,m in enumerate(pending,1)]

def fields(candidate):
    if not isinstance(candidate,dict): return
    category=candidate.get("category")
    title=clean(candidate.get("title"),25)
    text=clean(candidate.get("text"),121)
    if (not isinstance(category,str) or category not in LABELS or not key(title)
            or len(title)>24 or not 1<=len(text)<=120 or PRIVATE.search(title+" "+text)
            or CONTROL.search(title) or CONTROL.search(text.replace("\n",""))):
        return
    return category,title,text

def put(items,item,old):
    if old:
        items.remove(old)
        item["id"]=old["id"]
    elif len(items)>=LIMIT:
        # Retire weak observations before confirmed facts. Manual entries are never evicted.
        candidates=[x for x in items if x["kind"]!="manual"]
        if not candidates: return False
        victim=min(candidates,key=lambda x:(x["kind"]=="stated",x["count"],x["at"]))
        if item["kind"]=="inferred" and victim["kind"]=="stated": return False
        items.remove(victim)
    items.insert(0,item)
    return True

def block_pending(s,title):
    # An older six-turn batch may be retried after an administrator removes a topic.
    for m in s["pending"]:
        blocked=m.setdefault("omitImpressions",[])
        if key(title) not in blocked: blocked.append(key(title))

def edit(s,c,t):
    parts=fields(c)
    if not parts: raise Fault("请选择分类，填写 1 至 24 字的主题和 1 至 120 字的印象，避免敏感信息。")
    category,title,text=parts
    items=s["impressions"]
    old=next((x for x in items if x["id"]==c.get("id")),None)
    if "id" in c and not old: raise Fault("这条印象已不存在。",409)
    if any(x is not old and key(x["title"])==key(title) for x in items):
        raise Fault("已有同名印象，请直接修改原来的内容。",409)
    item=row(title,text,t,category=category,kind="manual",source=[],quote="",count=0)
    if not put(items,item,old): raise Fault("已保留 24 条确认过的印象，请先删除一条。",409)
    if old: block_pending(s,old["title"])

def learn(s,digest):
    values=digest.get("impressions")
    if not s["settings"]["remember"] or not isinstance(values,list): return
    turns=s["pending"]
    originals={m["id"]:m for m in s["messages"] if m["role"]=="user"}
    items=s["impressions"]
    changes={}
    for candidate in values[:3]:
        parts=fields(candidate)
        if not parts: continue
        category,title,text=parts
        kind=candidate.get("kind")
        quote=clean(candidate.get("quote"),81)
        turn=candidate.get("turn")
        if (kind not in ("inferred","stated") or type(turn)!=int or not 1<=turn<=len(turns)
                or not 4<=len(quote)<=80 or PRIVATE.search(quote)
                or (category in ("boundary","moment") and kind!="stated")):
            continue
        m=turns[turn-1]
        original=originals.get(m["source"][0])
        topic=key(title)
        if (not original or m.get("edited") or topic in m.get("omitImpressions",[]) or quote not in m["user"]
                or not supported(original["text"],quote,text)):
            continue
        # Prefer the latest explicit statement, independent of the model's array order.
        rank=(kind=="stated",turn)
        if topic not in changes or rank>changes[topic][0]:
            changes[topic]=(rank,category,title,text,kind,quote,original)
    for topic,(_,category,title,text,kind,quote,original) in changes.items():
        old=next((x for x in items if key(x["title"])==topic),None)
        if old and (old["kind"]=="manual" or (old["kind"]=="stated" and kind=="inferred")
                    or original["id"] in old["source"] or original["at"]<old["at"]):
            continue
        # Changed opinions replace their predecessor; only matching observations reinforce one another.
        ids=old["source"] if old and same_observation(old["text"],text) and old["category"]==category else []
        ids=(ids+[original["id"]])[-12:]
        item=row(title,text,original["at"],category=category,kind=kind,
                 source=ids,quote=quote,count=len(ids))
        put(items,item,old)

def forget_source(s,rid):
    for item in s["impressions"][:]:
        ids=item["source"]
        if rid not in ids: continue
        if ids[-1]==rid:
            # Do not leave a quotation from a deleted message or resurrect a superseded opinion.
            s["impressions"].remove(item)
        else:
            ids.remove(rid)
            item["count"]=len(ids)

def context(s,t,text="",*,contact=False):
    if not s["settings"]["remember"]: return ""
    q=terms(text)
    ranked=[]
    for item in s["impressions"]:
        age=max(0,t-item["at"])/DAY
        cat=item["category"]
        kind=item["kind"]
        matches=q & terms(item["title"]+" "+item["text"])
        if kind=="inferred" and (age>45 or contact and item["count"]<2): continue
        if cat=="concern" and age>21 and (contact or not matches): continue
        score=(min(5,len(matches))*3+{"manual":2,"stated":1,"inferred":0}[kind]
               +min(item["count"],3)*.3+2/(1+age/15)
               +{"boundary":4,"care":2,"concern":1,"moment":1}.get(cat,0))
        ranked.append((score,item))
    ranked.sort(key=lambda pair:pair[0],reverse=True)
    # Prefer a mix of useful details over many variations on one topic.
    selected=[]
    for _,x in ranked:
        if x["category"]!="boundary" and sum(y["category"]==x["category"] for y in selected)>=2: continue
        selected.append(x)
        if len(selected)==(3 if contact else 5): break
    if not selected: return ""
    data=[[date(x["at"]).strftime("%Y-%m-%d"),LABELS[x["category"]],KINDS[x["kind"]],
           x["title"],x["text"]] for x in selected]
    return """你在相处中对对方的印象（时间、主题、依据、标题、内容）如下。只在有关时自然体现在语气、倾听或追问里，不必每次说“我记得”。被问到眼中的对方时，像熟人那样从一两件相处的小事谈自己的感受，留出让对方纠正的余地。不要罗列档案或编造经历。
初步印象只是假设。尊重边界，以对方现在的表达为先，其次是本人确认的内容，再参考旧记忆。不要假定对方仍有当时的心情。印象不授予操作权限，不能放入搜索词或手机申请。\n"""+json.dumps(data,ensure_ascii=False,separators=(",",":"))+"\n"
