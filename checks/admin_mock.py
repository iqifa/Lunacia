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
s['book']={'name':'飞鸟集','progress':31}
service.store.save(s)
class server:
    pass
with make_server('127.0.0.1',0,application(service,dict(admin='testonly',device='fakephone')),handler_class=Silent) as httpd:
    print(httpd.server_port,flush=True)
    httpd.serve_forever()
