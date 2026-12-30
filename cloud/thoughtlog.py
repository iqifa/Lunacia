"""Daily private logs. Only short excerpts are part of the companion's state."""
import json, re
from datetime import date as calendar_date
from gateway import encode
from mind import clean, date, reaction_fields

def _entry(kind,result,t):
    if not isinstance(result,dict): return None
    thought=clean(result.get("thought"),6000)
    if not thought: return None
    for key in ("summary","caption","title","text","reply"):
        summary=clean(result.get(key),420)
        if summary: break
    return dict(at=t,time=date(t).isoformat(),kind=kind,thought=thought,summary=summary,
                **reaction_fields(result))

def prepare(s,kind,result,t):
    entry=_entry(kind,result,t)
    if entry:
        window=s.setdefault("workingThoughts",[])
        window.insert(0,dict(at=t,kind=kind,thought=entry["thought"][:180]))
        del window[3:]
    return entry

def _path(log_dir,t):
    return log_dir/("thoughts-"+date(t).date().isoformat()+".jsonl")

def append(log_dir,entry):
    if not entry: return
    log_dir.mkdir(mode=0o700,parents=True,exist_ok=True)
    with _path(log_dir,entry["at"]).open("a+b") as f:
        # Keep a partial last line from a previous interruption separate.
        if f.tell():
            f.seek(-1,2)
            if f.read(1)!=b"\n": f.write(b"\n")
        f.write(encode(entry)+b"\n")

def recent(log_dir,t):
    # Even 30 records of fully escaped text fit in this tail.
    limit=2*1024*1024
    try:
        with _path(log_dir,t).open("rb") as f:
            start=max(0,f.seek(0,2)-limit)
            f.seek(start)
            data=f.read(limit)
    except FileNotFoundError:
        return []
    if start: data=data.partition(b"\n")[2]
    items=[]
    for line in reversed(data.splitlines()):
        try:
            row=json.loads(line.decode("utf8"))
            if not isinstance(row,dict) or type(row.get("at"))!=int: continue
            kind=clean(row.get("kind"),40)
            if not kind: continue
            item=_entry(kind,row,row["at"])
        except (ValueError,RecursionError,OverflowError,OSError):
            continue
        if item: items.append(item)
        if len(items)==30: break
    return items

def clear(log_dir):
    if not log_dir.exists(): return
    for path in log_dir.iterdir():
        match=re.fullmatch(r"thoughts-([0-9]{4}-[0-9]{2}-[0-9]{2})\.jsonl",path.name)
        if not match or not path.is_file(): continue
        try: calendar_date.fromisoformat(match[1])
        except ValueError: continue
        path.unlink()
