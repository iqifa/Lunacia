"""One owner, one companion. Every decision is re-checked by the owner policy."""
import json, re, time, sqlite3, secrets, threading, copy, random
from pathlib import Path
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from mind import *
from notebook import profile, chat_prompt, chat_result, name, prompt, save_result, dump
from gateway import encode

class Store:
    def __init__(self,path,key):
        self.db=sqlite3.connect(str(path),check_same_thread=False)
        self.cipher=AESGCM(key)
        self.lock=threading.Lock()
        with self.db:
            self.db.execute("CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY,v BLOB NOT NULL)")
    def read(self,key):
        with self.lock:
            item=self.db.execute("SELECT v FROM kv WHERE k=?",(key,)).fetchone()
        if item is None: return None
        v=item[0]
        return json.loads(self.cipher.decrypt(v[:12],v[12:],key.encode()))
    def save(self,state,book=False):
        with self.lock,self.db:
            for k,v in (("life",state),("book",book)):
                if v is False: continue
                if v is None:
                    self.db.execute("DELETE FROM kv WHERE k=?",(k,))
                    continue
                iv=secrets.token_bytes(12)
                content=iv+self.cipher.encrypt(iv,encode(v),k.encode())
                self.db.execute("INSERT OR REPLACE INTO kv VALUES(?,?)",(k,content))
    def close(self):
        self.db.close()

DEVICE={"sync","chat","share","decision","book","remove_book"}
ADMIN={"admin","settings","drives","wake","pause","delete","remember","reset","remove_book"}

class Service:
    def __init__(self,store,api,clock=now,rng=None):
        self.store=store;self.api=api;self.clock=clock;self.rng=rng or random.SystemRandom()
        self.lock=threading.RLock()
        self.busy=None;self.version=0
        self.s=store.read("life") or initial(clock())
        self.touch()
        if self.s["settings"]["auto"] and not self.s["next"]: schedule(self.s,clock(),self.rng)
        store.save(self.s)

    def persist(self,book=False):
        try:
            self.store.save(self.s,book)
        except Exception:
            self.version+=1
            try:
                self.s=self.store.read("life") or initial(self.clock())
            finally:
                self.s["settings"]["paused"]=True
                self.s["next"]=0
                revoke(self.s)
            raise Fault("写入失败，服务已在内存中急停。请检查存储，修复后重新确认设置。",503) from None

    def touch(self):
        t=self.clock()
        rollover(self.s,t);decay(self.s,t);alive_requests(self.s,t)
        return t

    def view(self,admin,notice=""):
        s=self.s;p=s["settings"]
        b=s["book"]
        out=dict(ok=True,name=name(s),activity=(self.busy or s["activity"]) if not p["paused"] else "已暂停",
                 paused=p["paused"],auto=p["auto"],next=s["next"],mood=mood(s),notice=notice,
                 quiet=quiet(p,self.clock()) or p["paused"],
                 book={"name":b["name"],"progress":b["progress"]} if b else None,
                 messages=s["messages"][-30:],requests=s["requests"],activities=s["activities"][:18],
                 diary=[dict(id=r["id"],at=r["at"],shared=r["shared"],asked=r["asked"],
                    title=r["title"] if r["shared"] else "私人日记",text=r["text"] if r["shared"] else "")
                    for r in s["diary"][:16]])
        if not admin:
            while len(out["messages"])>2 and len(encode(out))>910000:
                out["messages"]=out["messages"][2:]
        if admin:
            out.update({k:s[k] for k in GROUPS})
            out.update(settings=p,drives={k:round(v,1) for k,v in s["drives"].items()},
                       usage={**s["usage"],"model":self.api.model},modelReady=self.api.ready,
                       searchReady=self.api.search_ready,busy=bool(self.busy),effects=EFFECTS,
                       inclination=s.get("inclination",{}),driveLog=s.get("driveLog",[]),
                       targets=TARGET,half=HALF,eventNames=NAMES)
        return copy.deepcopy(out)

    def configure(self,cmd,t):
        p=self.s["settings"].copy()
        op=cmd["op"]
        q={"paused":cmd.get("paused")} if op=="pause" else cmd.get("patch")
        if not isinstance(q,dict) or not q: raise Fault("请输入要保存的设置。")
        if op=="drives":
            if not all(k in LABELS and type(x) in (int,float) and 0<=x<=100 for k,x in q.items()):
                raise Fault("动机值仅支持 0 到 100。")
            self.s["drives"].update(q)
            self.version+=1
            return
        for k,x in q.items():
            if k not in SETTINGS or type(x)!=type(SETTINGS[k]): raise Fault("设置字段或类型错误。")
            if k in RANGES:
                low,high=RANGES[k]
                if not low<=x<=high: raise Fault("设置数值超出可用范围。")
            if type(x)==str:
                if len(x)>500: raise Fault("每项人物设定最多 500 字。")
                x=clean(x)
            p[k]=x
        if p["minGap"]>p["maxGap"] or p["baseCost"]>=p["monthly"]:
            raise Fault("请检查间隔上下限和月度预算。")
        if p["auto"] and not p["paused"] and not self.api.ready and ("auto" in q or "paused" in q):
            raise Fault("请先在服务器配置模型、密钥和单价。")
        if p["web"] and (not self.api.search_ready or not p["interests"]) and not p["paused"] and op!="pause":
            raise Fault("请先在「性格设置」中填写公开兴趣，再开启联网搜索。")
        if not p["remember"]: self.s["pending"]=[]
        if not p["phone"] or p["paused"] or ("auto" in q and not p["auto"]): revoke(self.s)
        self.s["settings"]=p
        if p["paused"]: self.s["activity"]="暂停中"
        elif "paused" in q: self.s["activity"]="等待交流"
        self.s["errors"]=0;self.version+=1
        schedule(self.s,t,self.rng)

    def decision(self,c,t):
        target=next((x for x in self.s["requests"] if x["id"]==c.get("id")),None)
        if not target: raise Fault("找不到这项申请。",409)
        op=c.get("decision");prev=target["status"]
        if op=="approve" and prev=="pending":
            minutes=c.get("minutes")
            if not self.s["settings"]["phone"] or self.s["settings"]["paused"]: raise Fault("已停用手机操作。",409)
            if type(minutes)!=int or not 1<=minutes<=10: raise Fault("授权时长为 1 到 10 分钟。")
            target.update(status="approved",expires=t+minutes*60000)
        elif op in ("reject","revoke") and prev in ("pending","approved"):
            target["status"]="rejected" if op=="reject" else "revoked"
        elif op=="done" and prev in ("approved","expired"):
            target["status"]="done"
            result=clean(c.get("result"),800)
            if result:
                target["result"]=result
                self.s["activities"].insert(0,row("手机操控结果",result,t,kind="phone"))
                del self.s["activities"][60:]
        else: raise Fault("申请过期、已撤销或已使用。",409)

    def handle(self,c,role):
        if not isinstance(c,dict) or not isinstance(c.get("op"),str): raise Fault("请输入有效命令。")
        op=c["op"];admin=role=="admin"
        if role not in ("admin","device") or op not in (ADMIN if admin else DEVICE): raise Fault("此令牌无权执行该操作。",403)
        if op in ("chat","wake"): return self.run(c,admin)
        with self.lock:
            t=self.touch();s=self.s;book=False;notice=""
            if op in ("sync","admin"): return self.view(admin)
            if op in ("settings","pause","drives"):
                self.configure(c,t);notice="已生效"
            elif op=="decision": self.decision(c,t)
            elif op=="share":
                r=next((x for x in s["diary"] if x["id"]==c.get("id")),None)
                if not r: raise Fault("没有找到这篇日记。",409)
                r["asked"]=True
                r["shared"]=r["shared"] or r["askable"]
                notice="已分享这篇日记。" if r["shared"] else "这篇日记暂时想留给自己。"
            elif op=="remember":
                cat=c.get("category")
                text=clean(c.get("text"),421)
                if cat not in CATEGORIES or not 1<=len(text)<=420: raise Fault("手动记忆支持 1 至 420 字。")
                remember(s,cat,text,t,98);notice="已记住"
            elif op=="delete":
                group=c.get("group")
                if group not in GROUPS: raise Fault("未知记录。")
                rid=c.get("id");targets={x["id"] for x in s[group] if x["id"]==rid}
                if not targets: raise Fault("记录不存在。",409)
                s[group]=[x for x in s[group] if x["id"]!=rid]
                if group=="messages":
                    s["pending"]=[x for x in s["pending"] if rid not in x["source"]]
                for group2 in ("memories","traits","thoughts"):
                    s[group2]=[x for x in s[group2] if rid not in x.get("source",[])]
                self.version+=1
            elif op=="reset":
                if c.get("confirm")!="RESET": raise Fault("请明确确认清空。")
                u=s["usage"];self.s=initial(t);self.s["usage"]=u;book=None
                self.version+=1;notice="个人数据已清空，用量记录保留到本计费周期结束。"
            elif op=="book":
                text=c.get("text")
                if not isinstance(text,str) or not text.strip() or len(text)>1_200_000:
                    raise Fault("书籍为空或超过 120 万字。")
                book=clean(text,1_200_000)
                if not book: raise Fault("未提取到文字。")
                s["book"]={"name":clean(c.get("name"),100) or "未命名","length":len(book),"pos":0,"progress":0}
                self.version+=1
                notice="已导入，按管理台的阅读开关安排阅读。"
            elif op=="remove_book":
                s["book"]=None;book=None;self.version+=1;notice="已移除原书，既有笔记保留。"
            self.persist(book)
            return self.view(admin,notice)

    def guard(self,version):
        if version!=self.version or self.s["settings"]["paused"]:
            raise Fault("任务已停止或设置已更改。",409)

    def charge(self,version,amount,work,autonomous,search=False):
        with self.lock:
            self.guard(version);self.touch()
            p=self.s["settings"];u=self.s["usage"]
            if autonomous and not search and u["todayCalls"]>=p["dailyCalls"]:
                raise Fault("今天的自主调用次数已用完。",429)
            if u["cost"]+amount+p["baseCost"]>p["monthly"]:
                raise Fault("本月剩余预算不足，已阻止请求。",429)
            if autonomous and not search: u["todayCalls"]+=1
            month=u["month"]
            u["cost"]=round(u["cost"]+amount,8)
            self.persist()
        # A failed request may still incur fees. Leave the reservation intact on network failure.
        data,actual=work()
        with self.lock:
            if month==self.s["usage"]["month"]:
                self.s["usage"]["cost"]=round(max(0,self.s["usage"]["cost"]+actual-amount),8)
                self.persist()
            self.guard(version)
        return data

    def run(self,c,admin,scheduled=False):
        chat=c["op"]=="chat"
        with self.lock:
            t=self.touch();s=self.s;p=s["settings"]
            if chat:
                text=clean(c.get("text"),4001);nonce=clean(c.get("nonce"),65)
                if not text or len(text)>4000 or not re.fullmatch("[a-zA-Z0-9_-]{8,64}",nonce):
                    raise Fault("每条消息限 1 到 4000 字，需带唯一标识。")
                if nonce in s["nonces"]: return self.view(False)
            if scheduled and (not p["auto"] or not s["next"] or s["next"]>t): return
            if self.busy: raise Fault("伙伴正在处理上一件事，请稍后再试。",409)
            if p["paused"]: raise Fault("管理员已暂停运行。",409)
            if not self.api.ready: raise Fault("请先在服务器设置模型、密钥和单价。",503)
            version=self.version
            if chat: choices=["chat"]
            else:
                choices=options(s,t,self.rng,self.api.search_ready)
                if not p["auto"]: choices=[k for k in choices if k not in ("phone","contact")] or ["rest"]
                schedule(s,t,self.rng)
            self.persist()
            snap=copy.deepcopy(s)
            self.busy="正在回复" if chat else "正在整理想法"
        def ask(msg,cap=900):
            return self.charge(version,self.api.quote(msg,cap),lambda:self.api.ask(msg,cap),not chat)
        detail={};kind=choices[0]
        try:
            if chat:
                result=ask(chat_prompt(snap,text,t),1600)
            else:
                left=p["dailyCalls"]-snap["usage"]["todayCalls"]
                if len(choices)>1 and left>=3:
                    pick=ask("从候选行动中选择一项。优先考虑当前动机和未完成目标，也可以休息。只能输出 JSON {\"choice\":\"候选里的英文代号\"}。"+
                        dump({"自己":profile(snap,t),"选项":{k:NAMES[k] for k in choices},
                              "近期":[x["title"] for x in snap["activities"][:3]],
                              "愿望":[x["text"] for x in snap["thoughts"][:3]]}),360)
                    if pick.get("choice") in choices: kind=pick["choice"]
                with self.lock:
                    self.guard(version);self.busy=NAMES[kind]
                if kind=="rest": result={}
                elif kind=="web":
                    if left<2: raise Fault("今日剩余自主额度不足以完成搜索。",429)
                    q=clean(ask(prompt(snap,"query",t,self.rng),350).get("text"),90)
                    if len(q)<2 or not re.fullmatch(r"[\w\s·，。？、()（）+#-]+",q):
                        raise Fault("检索词无效，本轮跳过。")
                    price=self.api.search_cost
                    sources=self.charge(version,price,lambda:(self.api.search(q),price),True,True)
                    detail={"query":q,"sources":sources}
                    result=ask(prompt(snap,kind,t,self.rng,detail))
                elif kind=="read":
                    with self.lock:
                        self.guard(version);book=self.store.read("book")
                    if not book: raise Fault("当前没有可读的书。")
                    at=snap["book"]["pos"];end=min(len(book),at+3800)
                    if end<len(book):
                        split=max(book.rfind(x,at+2400,end) for x in ("\n","。","！","？",". "))
                        if split>=0: end=split+1
                    detail={"end":end}
                    result=ask(prompt(snap,kind,t,self.rng,{"书名":snap["book"]["name"],"本段":book[at:end]}))
                else: result=ask(prompt(snap,kind,t,self.rng))
            with self.lock:
                self.guard(version);finish=self.touch()
                if kind in ("contact","phone") and quiet(p,finish): kind="rest"
                if chat:
                    chat_result(s,text,result,finish,nonce)
                elif kind=="rest":
                    apply_event(s,"rest",finish);s["activity"]="安静休息"
                else: save_result(s,kind,result,finish,detail)
                if not chat:
                    s["errors"]=0;schedule(s,finish,self.rng)
                self.persist()
                response=self.view(admin)
                response["activity"]=s["activity"]
                if admin: response["busy"]=False
                return response
        except Exception as err:
            with self.lock:
                if self.version==version and not chat:
                    s["activity"]=str(err) if isinstance(err,Fault) else "本轮未完成，请检查服务配置。"
                    s["errors"]+=1
                    if s["errors"]>=3 or isinstance(err,Fault) and err.status==429:
                        if isinstance(err,Fault) and err.status==429 and str(err).startswith(("今日","今天")):
                            s["next"]=int((date(self.clock())+timedelta(days=1)).replace(hour=0,minute=5,second=0,microsecond=0).timestamp()*1000) if p["auto"] else 0
                        else:
                            p["auto"]=False;s["next"]=0;revoke(s)
                            s["activity"]+=" 自动运行已关闭。"
                    self.persist()
            raise
        finally:
            with self.lock: self.busy=None

    def tick(self):
        with self.lock:
            if self.busy or not self.s["next"] or self.s["next"]>self.clock() or not self.api.ready:
                return
        return self.run({"op":"wake"},True,True)
