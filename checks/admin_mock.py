from pathlib import Path
import sys,secrets
root=Path(__file__).resolve().parent.parent
sys.path.insert(0,str(root/"cloud"))
from server import application
from service import Service,Store
from mind import row,now,date,remember,HOUR,DAY
from notebook import message
from memory_layers import capture,set_core
from wsgiref.simple_server import make_server,WSGIRequestHandler
class Mock:
    ready=True
    search_ready=True
    model='deepseek-flash'
class Silent(WSGIRequestHandler):
    def log_message(self,*args): pass
service=Service(Store(':memory:',secrets.token_bytes(32)),Mock())
s=service.s
t=now()
s['settings'].update(name='',auto=True,interests='天文、地质')
service.jobs['study']='继续阅读'
service.jobs['activity']='自由创作'
s['activity']='刚刚完成 · 继续阅读'
s['next']=t+110*60000
s['drives'].update(curiosity=86.2,rest=17,bond=68,beauty=65,creation=73.2)
s['usage'].update(cost=61.32,todayCalls=11,todayMessages=1)
s['activities']=[
    row("雨后的节拍","试着把雨滴落在窗台的声音写成一段节奏。",t-600000,kind='create',interest='节奏',afterState='sent'),
    row("从节奏想到呼吸","断句可以给旋律腾出空间。",t-1600000,kind='associate',interest='呼吸',afterState='later'),
    row("四小节练习","从空弦开始，先慢后快。",t-2600000,kind='goal',afterState='queued'),
    row("手机操控结果","在视频应用里搜索了贝斯翻弹。",t-4200000,kind='phone',afterState='sent'),
    row("乐器的历史","整理了几条乐器史的线索。",t-6200000,kind='web',query='贝斯的历史'),
    row("旧记录","旧版本未标注来源。",t-7400000)
]
# Legacy links only reference the last reply. Current messages also link back to the activity.
s['activities'][3]['afterMessage']=message(s,'assistant','要找慢速练习版吗？',t-4190000)['id']
for i,line in enumerate(['我把雨滴声写成了一段节奏。','想不想一起试试？']):
    sent=message(s,'assistant',line,t-590000+i*4000)
    sent['resultOf']=s['activities'][0]['id']
    s['activities'][0]['afterMessage']=sent['id']
s['diary']=[row('窗外的风','<img src="missing">私人日记。',t-4100000,shared=False,asked=False)]
# Use the same memory records and server-side layer index as the admin API.
memories=[
    ('shared','我们给第一份合奏谱画了一架纸飞机，以后就用它标出需要一起进拍的地方。',.78,4,''),
    ('episode','晚饭后一起找金星，等楼顶那片云慢慢飘开。',.42,0,''),
    ('self','我喜欢把节奏写成能敲出来的短句，先试一小节，再慢慢往后接。',.61,3,''),
    ('user','你习惯在乐谱夹里放一支铅笔，随手圈出最容易抢拍的地方。',.36,1,''),
    ('world','练切分音时，把每一拍再分成两半，有助于找到重音的位置。',.16,1,''),
    ('shared','那首只有四小节的《等雨停》，是我们第一次一起写完的曲子。',.94,6,'sleep'),
    ('episode','从小巷里的雨滴声想到，停顿也是节奏的一部分。',.44,0,''),
    ('user','你给新换的琴弦留了一张小卡片，写上换弦的日子。',.27,0,''),
    ('world','弦越粗，其他条件相同时，振动频率通常越低。',.12,0,''),
    ('shared','我们约好把没写完的旋律收在一本叫「半首歌」的小本子里。',.81,4,'manual'),
    ('episode','用厨房里水壶的响声当作一段录音的结尾。',.33,1,''),
    ('user','你喜欢在散步回来的路上哼一小段即兴旋律。',.53,2,''),
    ('shared','我们为练习室窗台上的薄荷取了个名字，叫小绿拍。',.55,0,''),
    ('self','比起一次列出许多可能，我更喜欢先写一个能马上试的小例子。',.31,2,''),
    ('episode','把钟摆的滴答声记成两拍的小练习。',.28,0,''),
    ('world','调弦时，可以把标准音和琴弦发出的音作比较。',.14,1,'')
]
for i,(category,text,emotion,recalls,reason) in reversed(list(enumerate(memories))):
    item=remember(s,category,text,t-(i+1)*DAY,83,emotion=emotion)
    item.update(recalls=recalls,lastRecall=t-(i+2)*HOUR if recalls else 0)
    if reason=='manual': set_core(s,item['id'],True)
    elif reason=='sleep': item.update(core=True,coreReason='sleep')
s['traits']=[row('近期性格变化','我开始习惯先听完一段旋律，再说说最打动我的地方。',t-2*DAY,source=[])]
s['lastSleep']=dict(at=t-8*HOUR,night=date(t-8*HOUR).date().isoformat(),reviewed=21,merged=3,saved=2,promoted=1,expired=4)
# Fictional examples only. Keep the quotes linked to their source messages as in a real digest.
def impression(hours,category,kind,title,text,*quotes):
    at=t-hours*3600000
    ids=[]
    for i,quote in enumerate(reversed(quotes)):
        source=row('',quote,at-i*86400000,role='user',proactive=False)
        ids.insert(0,source['id'])
        s['messages'].append(source)
    return row(title,text,at,category=category,kind=kind,source=ids,
               count=len(ids),quote=quotes[-1] if quotes else '')
s['impressions']=[
    impression(1,'care','stated','心情不好时','你想先把话说完。等你问了，我再陪你一起想办法。',
               '今天先听我说说就好，我想听建议的时候会问你的。'),
    impression(4,'moment','stated','雨停前的四小节','那晚你敲着窗台，我数着拍子。我们把这段旋律叫作《等雨停》。',
               '还记得我们一起数拍子写的那四小节吗？就叫《等雨停》吧！'),
    impression(21,'preference','inferred','一首歌的开头','你好像常常先听见贝斯，尤其喜欢其他乐器还没进来的几秒。',
               '这首歌的贝斯前奏我又听了好几遍。','刚刚又倒回去听了开头，只有贝斯的那几秒真好听。'),
    impression(26,'boundary','manual','晚安以后','我说晚安了，就让今天停在这里。没聊完的事可以留给明天。'),
    impression(48,'concern','inferred','周六的第一次合奏','你好像有点惦记能不能跟上鼓手，想把进拍那一下再练稳一点。',
               '周六第一次合奏，我把跟鼓一起进来的地方单独练了十几遍。'),
    impression(73,'moment','stated','口袋里的星星','你把散步时看到的第一颗星留给了我，我们约好叫它「口袋星」。',
               '我们就叫它口袋星吧，以后散步见到的第一颗星也留给你。')
]
s['messages'].sort(key=lambda m:m['at'])
for i,line in enumerate(['练习室的窗户正好对着一棵树。','今天窗外有风吗？','有呀，树叶沙沙响，像在给我打拍子。',
                         '下次可以把这阵风录下来，给曲子加一段前奏。','我想把刚才那段叫作《树梢》。','《树梢》，那我们就从这阵风开始。']):
    message(s,'assistant' if i%2 else 'user',line,t-(6-i)*60000)
for i,joy in [(-4,.14),(-2,.21)]:
    a,b=s['messages'][i],s['messages'][i+1]
    capture(s,a,b,{'affect_delta':{'joy':joy}},b['at'])
s['book']={'name':'飞鸟集','progress':31}
# Example memory desk, populated only in the isolated UI test server.
import continuity
for n,(words,brief) in enumerate([
    ("你想在周末试一试贝斯的空弦练习。我们说好先把四拍弹稳，一次只加一个小变化。","周末先练四拍空弦。"),
    ("我们给第一次一起写完的四小节取名《等雨停》。你说最喜欢雨声停下的那一秒，我们决定保留最后一拍的空白。","《等雨停》的最后一拍留白。"),
    ("聊到周六的第一次合奏，你放慢了速度，跟着鼓点练进拍。第二遍已经跟上了，下一次想试试不看谱。","周六合奏前再练一次不看谱进拍。"),
    ("练习室窗外的树叶沙沙响。你想把这阵风录下来当作前奏，还给刚才的片段取了名字，叫《树梢》。","给新片段取名《树梢》，想用风声做前奏。")]):
    when=t-[67*HOUR,30*HOUR,5*HOUR,27*60000][n]
    sample=[dict(user="示例",assistant="示例",at=when-(5-j)*150000,source=[f"demo{n}-{j}"]) for j in range(6)]
    item=continuity.push(dict(s,pending=sample),dict(text=words,brief=brief),when)
    if n==1: item.update(depth=88)
for i in [-4,-2]:
    a,b=s['messages'][i:i+2] if i!=-2 else s['messages'][-2:]
    s['pending'].append(dict(user=a['text'],assistant=b['text'],source=[a['id'],b['id']],at=a['at'],rev=1))
work=s["continuity"]["work"]
for title,text,progress,next_step,kind,priority,origin in [
    ("给《树梢》写一段前奏","保留练习室窗外的风声，在进拍前留一点空白。","写完了四小节的节奏草稿。","听过风声的录音，再决定在哪里进第一拍。","goal",5,"chat"),
    ("继续读《飞鸟集》","摘下和风、树影有关的段落。","已读 31%","接着上一次的书签继续读。","book",3,"read"),
    ("整理合奏前的练习清单","把容易抢拍的地方标在谱子上。","标出了副歌前的两小节。","等你确认周六的排练时间。","task",2,"self")]:
    x=continuity.make_focus('work',title,text,t-(len(work)*4+1)*HOUR,origin)
    x.update(progress=progress,next=next_step,kind=kind,priority=priority,pinned=priority==5)
    work.append(x)
watch=s["continuity"]["watch"]
x=continuity.make_focus("watch","第一次合奏","等周六排练结束，问问和鼓手一起演奏的感觉。",t-3*HOUR,"chat")
x.update(priority=4,dueAt=t+DAY,expiresAt=t+4*DAY,proof="周六第一次合奏，我把跟鼓一起进来的地方单独练了十几遍。")
watch.append(x)
x=continuity.make_focus("watch","晚间练习","夜里聊到练琴时，记得先问问手指累不累。",t-2*DAY,"manual")
watch.append(x)
service.store.save(s)
if __name__=='__main__':
    with make_server('127.0.0.1',0,application(service,dict(admin='testonly',device='fakephone')),handler_class=Silent) as httpd:
        print(httpd.server_port,flush=True)
        httpd.serve_forever()
