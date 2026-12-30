"""One-time personal instance setup. Uses only Python's standard library."""
import argparse, os, base64, secrets, json, math, re, getpass
from pathlib import Path
from urllib.parse import urlsplit
HERE=Path(__file__).resolve().parent

def atomic(path,content):
    tmp=path.with_name(path.name+"."+secrets.token_hex(4))
    with os.fdopen(os.open(tmp,os.O_WRONLY|os.O_EXCL|os.O_CREAT,0o600),"w",encoding="utf8") as f:
        f.write(content)
        f.flush()
        os.fsync(f.fileno())
    os.replace(tmp,path)

def ask_price(label):
    while True:
        try:
            price=float(input(label).strip())
            if 0<price<1_000_000: return price
        except ValueError: pass
        print("请输入大于零的人民币单价。")

def prompt_key(label):
    while True:
        value=getpass.getpass(label).strip()
        if re.fullmatch(r"[!-~]{1,4096}",value): return value
        print("请粘贴有效密钥。")

def run():
    p=argparse.ArgumentParser()
    p.add_argument("--empty",action="store_true",help="只初始化，不配置付费服务")
    p.add_argument("--rotate-device",action="store_true",help="轮换设备令牌")
    p.add_argument("--rotate-admin",action="store_true",help="轮换管理令牌")
    p.add_argument("--configure-av",action="store_true",help="单独设置或移除可选的 Gemini 手机视听接口")
    opt=p.parse_args()
    root=Path(os.environ.get("QINGYAN_DIR",HERE/"data"))
    root.mkdir(exist_ok=True,parents=True,mode=0o700)
    path=root/"private.json"
    if path.is_file():
        cfg=json.loads(path.read_text(encoding="utf-8-sig"))
    else:
        if (root/"life.db").exists():
            raise SystemExit("已有数据库但缺少原密钥，请先恢复 private.json。")
        cfg={"ADMIN_TOKEN":secrets.token_urlsafe(36),"DEVICE_TOKEN":secrets.token_urlsafe(36),
             "DATA_KEY":base64.b64encode(secrets.token_bytes(32)).decode(),
             "MODEL_ENDPOINT":"","MODEL_ID":"","MODEL_KEY":"","MODEL_PROTOCOL":"openai","TAVILY_KEY":"",
             "INPUT_CNY_PER_MILLION":0,"OUTPUT_CNY_PER_MILLION":0,"SEARCH_CNY_PER_CALL":0}
    if opt.rotate_device: cfg["DEVICE_TOKEN"]=secrets.token_urlsafe(36)
    if opt.rotate_admin: cfg["ADMIN_TOKEN"]=secrets.token_urlsafe(36)
    if opt.configure_av:
        print("配置后，手机操作步骤的画面和目标将交给此模型。应用内声音仍须在手机上单独同意。")
        model=input("支持图像、音频和 JSON 的 Gemini 模型 ID，输入 off 移除，回车不改  ").strip()
        if model=="off":
            cfg.update(AV_MODEL_ID="",AV_MODEL_KEY="",AV_CNY_PER_CALL=0)
        elif model:
            if not re.fullmatch(r"gemini-[a-zA-Z0-9.-]{1,110}",model): raise SystemExit("模型 ID 格式不正确。")
            key=prompt_key("Gemini API Key（不回显）  ")
            price=ask_price("一次看屏请求的保守预算价，人民币，包含两帧、声音和输出  ")
            if price>=1000: raise SystemExit("预算价过高。")
            cfg.update(AV_MODEL_ID=model,AV_MODEL_KEY=key,AV_CNY_PER_CALL=price)
    elif not (opt.empty or opt.rotate_device or opt.rotate_admin):
        print("Lunacia · 单人云端伙伴。初始为手动模式。管理台可以随时停用自动任务。")
        domain=input("HTTPS 域名，不含协议（仅本机测试直接回车）  ").strip().lower()
        if domain:
            if len(domain)>253 or not re.fullmatch(r"(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,63}",domain):
                raise SystemExit("域名格式不正确。")
        if input("现在设置云端模型？输入 y 设置，回车保留现状  ").strip().lower()=="y":
            choices=json.loads((HERE/"providers.json").read_text(encoding="utf8"))
            for i,c in enumerate(choices,1): print(i,c["name"],c["endpoint"])
            idx=input("选择服务编号  ").strip()
            if not idx.isdigit() or not 1<=int(idx)<=len(choices): raise SystemExit("编号无效。")
            c=choices[int(idx)-1]
            url=c["endpoint"] or input("可信的完整 HTTPS Chat Completions 接口  ").strip()
            parsed=urlsplit(url)
            if parsed.scheme!="https" or not parsed.hostname or parsed.username is not None or parsed.query or parsed.fragment or not parsed.path:
                raise SystemExit("请使用完整 HTTPS 地址。")
            model=input("模型 ID（回车采用 "+(c["model"] or "自填必需")+"）  ").strip() or c["model"]
            if not model: raise SystemExit("需要模型 ID。")
            key=prompt_key("服务商 API Key（不回显）  ")
            print("请按控制台实际费率填写。若有分档，采用较高单价。")
            cfg.update(MODEL_ENDPOINT=url,MODEL_ID=model,MODEL_KEY=key,MODEL_PROTOCOL=c.get("protocol","openai"),
                INPUT_CNY_PER_MILLION=ask_price("输入每百万 Token 人民币  "),
                OUTPUT_CNY_PER_MILLION=ask_price("输出每百万 Token 人民币  "))
        search=input("设置 Tavily 搜索？y 设置，n 删除，回车保留  ").strip().lower()
        if search=="y":
            cfg["TAVILY_KEY"]=prompt_key("Tavily Key（不回显）  ")
            cfg["SEARCH_CNY_PER_CALL"]=ask_price("每次基础搜索折合人民币  ")
        elif search=="n":
            cfg.update(TAVILY_KEY="",SEARCH_CNY_PER_CALL=0)
        if domain:
            ids=f"QY_UID={os.getuid()}\nQY_GID={os.getgid()}\n" if hasattr(os,"getuid") else ""
            atomic(HERE/".env","QINGYAN_HOST="+domain+"\n"+ids)
    atomic(path,json.dumps(cfg,ensure_ascii=False,indent=2)+"\n")
    print("已保存至",path)
    print("设备令牌 DEVICE_TOKEN 只填入手机，管理令牌 ADMIN_TOKEN 只用于 /admin/。请在私密环境中查看文件。")
    print("不要发送此文件。修改配置后请重启服务。")

if __name__=="__main__": run()
