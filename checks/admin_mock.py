from pathlib import Path
import sys,secrets
root=Path(__file__).resolve().parent.parent
sys.path.insert(0,str(root/"cloud"))
from server import application
from service import Service,Store
from mind import row,now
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
    row("雨后的节拍","试着把雨滴落在窗台的声音写成一段节奏。",t-600000,kind='create',interest='节奏'),
    row("从节奏想到呼吸","断句可以给旋律腾出空间。",t-1600000,kind='associate',interest='呼吸'),
    row("四小节练习","从空弦开始，先慢后快。",t-2600000,kind='goal'),
    row("手机操控结果","在视频应用里搜索了贝斯翻弹。",t-4200000,kind='phone'),
    row("乐器的历史","整理了几条乐器史的线索。",t-6200000,kind='web',query='贝斯的历史'),
    row("旧记录","旧版本未标注来源。",t-7400000)
]
s['diary']=[row('窗外的风','<img src="missing">私人日记。',t-4100000,shared=False,asked=False)]
s['memories']=[row('星光 '+str(i),'晚饭后看过夜空中的金星。',t-i*1300000,category='episode',importance=83) for i in range(16)]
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
s['book']={'name':'飞鸟集','progress':31}
service.store.save(s)
class server:
    pass
with make_server('127.0.0.1',0,application(service,dict(admin='testonly',device='fakephone')),handler_class=Silent) as httpd:
    print(httpd.server_port,flush=True)
    httpd.serve_forever()
