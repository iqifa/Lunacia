"""Owner-selected, single-use phone scopes. Never infer access from model text."""
import re
from mind import Fault, clean

PACKAGE=re.compile(r"[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z][A-Za-z0-9_]*)+")
DENIED={"android","com.android.systemui","com.android.settings","com.android.permissioncontroller",
        "com.google.android.permissioncontroller","com.android.packageinstaller","com.google.android.packageinstaller",
        "cn.qingyan.chat","cn.qingyan.chat.preview"}
PLAY=re.compile(r"播放|点开.{0,16}(?:听|看|视频)|放一(?:首|段|个)|听(?:听|一首|歌|音乐)|看(?:个|一段|一下)?视频|\bplay\b",re.I)
STOP=re.compile(r"^(?:(?:请|先|现在|马上|立刻|快|帮我|给我)\s*)*(?:停止|停下|结束|取消|别再|不要再)(?:当前|继续)?(?:使用|操控|操作|看|玩|控制)?(?:我的)?(?:手机|屏幕|看屏|操控|操作|播放)(?:吧|了|啦)?[。！!，, ]*$")
MODE={"task":"指定任务","explore":"自由探索"}
LISTEN=re.compile(r"试听|听一听|听听|听一下|帮我听|听.{0,8}(?:感受|评价|告诉我|分析|内容)|(?:分析|描述|评价).{0,10}(?:声音|音乐|音色|音频|演奏)|\blisten\b",re.I)
WATCH=re.compile(r"看一段|看一下这段|看.{0,6}(?:视频|画面).{0,12}(?:内容|变化|告诉我|感受)|(?:描述|分析|概括|总结).{0,8}(?:视频|画面)|\bwatch\b",re.I)
HEARD=re.compile(r"(?:我|刚才|已经|刚刚|确实|清楚地|能)(?:已经|刚才|刚刚)?(?:听到|听见|听了)|声音里|听起来|听到了|听见了|\bI (?:heard|listened)\b",re.I)

def grant(c,request,audio_ready):
    raw=c.get("scope")
    if not isinstance(raw,dict):
        raise Fault("请更新手机端，在本机选择本次允许的应用和时长。",409)
    mode=(request or {}).get("mode","task")
    if raw.get("mode")!=mode or mode not in MODE:
        raise Fault("申请类型已改变，请重新确认。",409)
    minutes=raw.get("minutes")
    if type(minutes)!=int or not 1<=minutes<=15:
        raise Fault("本次授权时长必须是 1 至 15 分钟。")
    apps=raw.get("apps")
    if not isinstance(apps,list) or not 1<=len(apps)<=3:
        raise Fault("请选择 1 至 3 个允许使用的应用。")
    allowed=[]
    for name in apps:
        if (not isinstance(name,str) or len(name)>180 or not PACKAGE.fullmatch(name)
                or name in DENIED or name in allowed):
            raise Fault("允许的应用无效或重复。")
        allowed.append(name)
    audio=raw.get("audio",False)
    if raw.get("dedicatedModel",False) is not audio_ready:
        raise Fault("视听模型配置已改变，请刷新后重新授权。",409)
    if type(audio)!=bool or audio and (len(allowed)!=1 or not audio_ready):
        raise Fault("应用内声音需要已配置的视听模型，且只允许选择一个应用。")
    return dict(mode=mode,minutes=minutes,apps=allowed,audio=audio,dedicatedModel=audio_ready)

def observe(session,c):
    scope=session.get("scope")
    if not scope or c.get("pkg") not in scope["apps"]:
        raise Fault("画面不在本次授权的应用内。",403)
    if type(c.get("round"))!=int or c["round"]!=session["round"]+1:
        raise Fault("画面已经过期，请重新发起会话。",409)
    clip=c.get("observation")
    if clip is None: return {}
    steps=session["steps"]
    if (not isinstance(clip,dict) or not steps or steps[-1]["type"]!="observe"
            or steps[-1].get("pkg")!=c["pkg"] or not clip.get("firstImage") or not c.get("image")):
        raise Fault("缺少相同应用内的连续观察。",409)
    ms=clip.get("ms")
    if type(ms)!=int or not 1000<=ms<=20000:
        raise Fault("观察片段时长无效。")
    if "audioPcm" in clip:
        if not scope["audio"]: raise Fault("本次没有授权声音。",403)
        if not isinstance(clip["audioPcm"],str) or not clip["audioPcm"]: raise Fault("声音数据无效。")
    return clip

def check_action(session,action):
    kind=action["type"]
    if kind=="home":
        raise Fault("不能离开批准的应用。",403)
    if kind=="open_app" and action.get("target") not in session["scope"]["apps"]:
        raise Fault("不能打开本次范围外的应用。",403)
    if kind=="observe" and session.get("samples",0)>=12:
        raise Fault("本次已达到连续观察上限。",409)

def evidence(session,c):
    # A locally recognised player state or advancing progress can establish playback.
    # A search result, a requested tap or a model assertion cannot.
    seen=c.get("playback")
    if seen not in ("advancing","pause_control","active_audio"): return ""
    if seen=="advancing" and not c.get("observation"): return ""
    if seen=="active_audio" and not (c.get("observation") or {}).get("audioPcm"): return ""
    return seen

def result_check(session,c,step):
    """A requested playback must be verified on a subsequent device frame."""
    task=session["scope"]["mode"]=="task"
    play=task and session.get("playbackGoal",False)
    clip=c.get("observation") or {}
    seen=evidence(session,c)
    if clip:
        session["observations"]=session.get("observations",0)+1
        if clip.get("audioPcm"): session["audioClips"]=session.get("audioClips",0)+1
    if seen:
        session.update(playbackAt=session["round"]+1,playbackApp=c["pkg"],playbackEvidence=seen)
    if c.get("actionVerified") is False: session["unverified"]=True
    elif c.get("actionVerified") is True: session.pop("unverified",None)
    if step["decision"]!="done" or step.get("handoff"): return
    reported=step.get("reply","")+" "+step.get("summary","")
    needs_audio=(task and session.get("listenGoal")) or HEARD.search(reported)
    needs_frames=task and session.get("watchGoal")
    missing_voice=needs_audio and not clip.get("audioPcm")
    missing_video=needs_frames and not clip
    can_observe=session.get("samples",0)<12
    if missing_voice and (not play or seen or step.get("incomplete")) and (clip or not session["scope"]["audio"]):
        note="已检测到播放，但没有可用的媒体声音。" if seen else "没有可用的媒体声音，无法判断音频内容。"
        step.update(decision="done",action=None,caption="",incomplete=True,summary=note,reply="",
                    thought="",drive_delta={},affect_delta={},drive_reason="")
        return
    if step.get("incomplete"): return
    if (missing_voice or missing_video) and (seen or not play) and can_observe and not session.get("forcedSample"):
        session["forcedSample"]=True
        step.update(decision="act",action={"type":"observe"},caption="正在核对实际播放片段。",
                    summary="",reply="",thought="",drive_delta={},affect_delta={},drive_reason="")
        return
    if play and not seen: pass
    elif missing_voice or missing_video:
        step.update(incomplete=True,action=None,caption="",summary="未能取得本次需要的观察片段。",reply="",
                    thought="",drive_delta={},affect_delta={},drive_reason="")
        return
    elif not task or seen or not session.get("unverified"): return
    # Give the agent a bounded chance to select a result or check the player.
    attempts=session.get("checks",0)
    session["checks"]=attempts+1
    step.update(reply="",summary="",thought="",confirm_kind="",drive_delta={},affect_delta={},drive_reason="")
    if attempts<2:
        kind="observe" if play and attempts==1 and session.get("samples",0)<12 else "wait"
        why="尚未确认播放，请检查播放器或选择一个搜索结果。" if play else "上次操作未生效，请重新核对页面和目标。"
        step.update(decision="act",action={"type":kind},caption=why)
    else:
        step.update(decision="done",action=None,caption="",incomplete=True,
                    summary="未能在授权应用中确认播放，已停止。" if play else "未能确认上次操作生效，已停止。")

def asks_to_stop(text):
    return bool(STOP.fullmatch(clean(text,4000)) or text.strip() in ("停","停！","停!","停下","先停一下"))
