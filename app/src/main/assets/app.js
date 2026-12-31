(function(){
'use strict';
const $ = id => document.getElementById(id);
const icons = {
 camera:'<path d="M3 7h4l2-3h6l2 3h4v13H3z"/><circle cx="12" cy="13" r="4"/>',
 light:'<path d="M5 3h14v4l-4 5v9H9v-9L5 7zM5 7h14M12 14v2"/>',
 mic:'<rect x="9" y="2" width="6" height="13" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v4M9 22h6"/>',
 screen:'<rect x="4.5" y="2" width="15" height="20" rx="3"/><path d="M10 19h4M12 6l1.4 3.6L17 11l-3.6 1.4L12 16l-1.4-3.6L7 11l3.6-1.4Z"/>',
 cloud:'<path d="M6 19a5 5 0 0 1-.5-10A7 7 0 0 1 19 10a4.6 4.6 0 0 1-1 9zM9 13q3 4 6 0"/>',
 book:'<path d="M12 6C9 4 6 4 2 5v14c4-1 7-1 10 1 3-2 6-2 10-1V5c-4-1-7-1-10 1Zm0 0v14M6 8.5l3 .5"/>',
 bottom:'<path d="M12 4v16m-7-7 7 7 7-7"/>',
 back:'<path d="m15 5-7 7 7 7"/>',
 send:'<path d="M12 20V4m-7 7 7-7 7 7"/>',
 lock:'<rect x="5" y="10" width="14" height="11" rx="3"/><path d="M8 10V7a4 4 0 0 1 8 0v3m-4 5v2"/>',
 eye:'<path d="M2 12C7 2 17 2 22 12 17 22 7 22 2 12Z"/><circle cx="12" cy="12" r="3"/>',
 hide:'<path d="M3 3l18 18M10 5q8-1 12 7l-2 3M6 6l-4 6q5 10 15 6"/>',
 copy:'<rect x="8" y="8" width="12" height="13" rx="3"/><path d="M14 5a2 2 0 0 0-2-2H6a3 3 0 0 0-3 3v7a2 2 0 0 0 2 2"/>',
 retry:'<path d="M4 10a8 8 0 1 1 1 7M4 4v6h6"/>'
};
function el(tag,cl,text) {
 const n=document.createElement(tag);
 if(cl) n.className=cl;
 if(text!==undefined) n.textContent=text;
 return n;
}
function mark(node,name) {
 // Only fixed SVG paths are inserted as markup. All user and model text uses textContent.
 node.innerHTML='<svg viewBox="0 0 24 24" aria-hidden="true">'+icons[name]+'</svg>';
 return node;
}
function icon(name){return mark(el('i'),name)}
document.querySelectorAll('[data-icon]').forEach(n=>mark(n,n.dataset.icon));
const root=$('cloud'),talk=$('cloudTalk'),draft=$('cloudPrompt'),settings=$('cloudSettings');
const origin=$('cloudOrigin'),token=$('cloudToken'),tabs=Array.from($('cloudTabs').querySelectorAll('button'));
const reminders=$('cloudNotify'),banner=$('cloudBanner'),setupError=$('cloudSetupError'),reason=$('rejectReason');
let port=null,timer,confirmAction=null,connected=false,host='',enabled=false,snapshot=null,page='Talk',online=false;
let waiting='',chatPending=false,outbox=null,follow=true,unread=false,replaceProfile=false;
let supported=false,accessible=false,running=false,stopping=false;
const kinds={screen_task:'自主操控手机',web_search:'发起网页搜索',alarms:'打开系统闹钟',open_app:'打开应用'};
const apps={bilibili:'哔哩哔哩',wechat:'微信',maps:'地图',browser:'浏览器',clock:'时钟'};
const decisions={pending:'待确认',approved:'已授权',rejected:'已拒绝',revoked:'已撤销',done:'已完成',failed:'未完成',expired:'已过期'};
const nativeActions={
 'flashlight/on':['打开手电筒','使用系统闪光灯。由 Lunacia 打开的灯约两分钟后自动关闭，也可以在设置里紧急关灯。','light'],
 'flashlight/off':['关闭手电筒','关闭手机闪光灯，不拍照。','light'],
 'camera/open':['打开系统相机','仅打开相机，不会把照片交给她。','camera'],
 'camera/photo':['拍照并保存','由你按下快门并选择保存位置。照片不发往云端。','camera'],
 'camera/look':['给她看一张照片','你来按快门。预览后点发送，才会将这张照片交给云端视觉模型。','camera'],
 'voice/listen':['说一句给她听','系统语音识别可能联网。确认后仅将转写文字发给她。','mic'],
 'battery/status':['查看电量','分享一次剩余电量和充电状态。'],
 'volume/up':['调高媒体音量','仅提高一格媒体音量。'],
 'volume/down':['调低媒体音量','仅降低一格媒体音量。'],
 'media/play':['继续播放','向当前媒体应用发送一次播放按键，播放效果由该应用决定。'],
 'media/pause':['暂停播放','向当前媒体应用发送一次暂停按键。'],
 'media/previous':['上一首','向当前媒体应用发送一次上一首按键。'],
 'media/next':['下一首','向当前媒体应用发送一次下一首按键。'],
 'media/status':['查看播放状态','分享当前媒体应用、播放状态和可用的标题。需先在设置中允许通知使用权。'],
 'location/approximate':['分享所在城市','使用一次大致位置。系统查询地名可能联网，只把城市或地区名发给她。'],
 'notifications/summary':['查看通知摘要','仅分享通知栏内最近一天的部分应用名称和数量，不发正文。需先在设置中允许通知使用权。']
};
const list=a=>Array.isArray(a)?a:[];
const lookup=(dict,k)=>Object.prototype.hasOwnProperty.call(dict,k)?dict[k]:'';
const expressions={calm:'平静',happy:'开心',angry:'生气',hurt:'委屈',curious:'好奇',sleepy:'困倦',shy:'害羞',thoughtful:'沉思',excited:'兴奋'};
const legacyMoods={有些疲惫:'sleepy',若有所思:'thoughtful',愉快:'happy',兴致勃勃:'excited'};
for(const key of Object.keys(expressions))legacyMoods[expressions[key]]=key;
const headerFace=$('cloudFace'),facePreview=$('facePreview');
let faceSource=null;
function setFace(button,value){
 // Only a fixed sprite name may reach the DOM. Never use today's mood for old messages.
 const current=button===headerFace;
 const known=typeof value==='string'&&lookup(expressions,value);
 const mood=current&&snapshot&&snapshot.mood;
 const key=known?value:typeof mood==='string'&&lookup(legacyMoods,mood)||'calm';
 button.dataset.expression=key;
 button.setAttribute('aria-haspopup','dialog');
 const when=current?'当前表情':'发消息时的表情';
 const label=known||current?expressions[key]:'未记录';
 button.setAttribute('aria-label',when+' · '+label+'，点击放大');
 const paint=()=>{
  $('faceLarge').dataset.expression=key;
  $('faceWhen').textContent=when;
  $('faceLabel').textContent=label;
 };
 if(faceSource===button)paint();
 button.onclick=()=>{
  if(confirmAction)return;
  faceSource=button;paint();facePreview.hidden=false;
  root.setAttribute('inert','');$('faceClose').focus();
 };
}
$('faceClose').onclick=dismiss;
facePreview.onclick=e=>{if(e.target===facePreview)dismiss()};
const time=ms=>{
 const d=new Date(Number(ms));
 if(!ms||isNaN(d.getTime()))return '';
 const pad=v=>v<10?'0'+v:String(v);
 return (d.getMonth()+1)+'月'+d.getDate()+'日 '+pad(d.getHours())+':'+pad(d.getMinutes());
};
function control(parent,label,cl,fn,glyph){
 const b=el('button',cl);
 if(glyph)b.appendChild(icon(glyph));
 b.appendChild(el('span','',label));b.onclick=fn;parent.appendChild(b);return b;
}
function toast(msg){
 clearTimeout(timer); $('toast').textContent=msg; $('toast').hidden=false;
 timer=setTimeout(()=>{$('toast').hidden=true},2600);
}
function post(cmd){
 if(port) port.postMessage(JSON.stringify(cmd));
 else toast('正在加载，请稍候');
}
window.addEventListener('message',event=>{
 if(port||event.data!=='qingyan'||!event.ports||!event.ports[0])return;
 port=event.ports[0];
 port.onmessage=e=>{
  const m=JSON.parse(e.data);
  switch(m.type){
   case 'theme':document.documentElement.classList.toggle('dark',m.value==='dark');break;
   case 'cloud':receive(m);break;
   case 'delta':
    if(connected&&chatPending&&outbox&&outbox.nonce===m.nonce&&typeof m.text==='string'){
     outbox.partial=(outbox.partial||'')+m.text;
     if(!outbox.render){
      const current=outbox;
      current.render=requestAnimationFrame(()=>{
       current.render=0;
       if(outbox===current&&!current.error){pendingMessage();if(follow&&!talk.hidden)end()}
      });
     }
    }
    break;
   case 'cloudOpen':
    if(connected){dismiss();follow=true;show('Talk');if(!waiting)request('sync')}
    break;
   case 'back':back();break;
   case 'toast':toast(m.value);break;
  }
 };
 post({op:'cloud',action:'status'});
});

function confirmBox(title,desc,label,action,askReason=false){
 document.activeElement.blur();
 $('qTitle').textContent=title;$('qText').textContent=desc;$('yes').textContent=label;
 confirmAction=action;$('question').hidden=false;
 reason.value='';reason.hidden=!askReason;
 root.setAttribute('inert','');
 (askReason?reason:$('no')).focus();
}
function dismiss(){
 confirmAction=null;reason.value='';$('question').hidden=true;root.removeAttribute('inert');
 facePreview.hidden=true;
 if(faceSource&&faceSource.isConnected)faceSource.focus({preventScroll:true});
 faceSource=null;
}
$('no').onclick=dismiss;
$('yes').onclick=()=>{
 const fn=confirmAction,value=reason.value.trim();
 dismiss();
 if(fn)fn(value);
};
$('question').onclick=e=>{if(e.target===$('question'))dismiss()};
function back(){
 if(confirmAction||faceSource)dismiss();
 else if(connected&&page!=='Talk')show('Talk');
 else if(document.activeElement===draft)draft.blur();
 else {peek(false);post({op:'exit'})}
}
document.addEventListener('keydown',e=>{if(e.key==='Escape')back()});
document.addEventListener('visibilitychange',()=>{if(document.hidden)peek(false)});

function notice(text,fail=false){
 banner.hidden=setupError.hidden=true;
 if(!text)return;
 if(!fail)return toast(text);
 const node=settings.hidden?banner:setupError;
 node.textContent=text;node.hidden=false;
 if(!settings.hidden)node.scrollIntoView({block:'nearest'});
}
function request(action,params){
 if(action==='chat'){
  if(chatBlocked())return;
  chatPending=true;
 }else{
  if(waiting)return toast('请等上一项操作完成');
  waiting=action;
 }
 notice('');update();
 post(Object.assign({op:'cloud',action},params));
}
function update(){
 const busy=!!waiting,syncing=waiting==='sync';
 $('cloudTalkTab').classList.toggle('has-news',unread);
 $('cloudName').textContent=snapshot&&snapshot.name||'Lunacia';
 setFace(headerFace,snapshot&&snapshot.expression);
 $('cloudState').textContent=syncing?'正在同步…':waiting==='decision'?'正在处理申请…':!online?'尚未同步，点击刷新重试':
  [snapshot.paused?'已暂停':snapshot.activity,snapshot.mood].filter(Boolean).join(' · ')||'已连接';
 $('cloudState').classList.toggle('live',online&&!snapshot.paused);
 $('cloudRefresh').disabled=busy;$('cloudRefresh').classList.toggle('spinning',syncing);
 $('cloudConnect').textContent=waiting==='connect'?'正在连接…':'保存并连接';
 if(waiting!=='notify')reminders.checked=enabled;
 reminders.disabled=busy;
 $('cloudPrivacy').textContent='消息保存在 '+host.replace(/^https:\/\//,'');
 origin.disabled=token.disabled=$('cloudConnect').disabled=busy||chatPending;
 $('cloudDisconnect').disabled=busy;
 $('cloudBook').textContent=waiting==='book'?'正在导入…':snapshot&&snapshot.book?'换一本':'上传书籍';
 $('cloudRemove').disabled=$('cloudBook').disabled=busy||!snapshot;
 root.querySelectorAll('.cloud-tools button,.diary-row button,#cloudPending button').forEach(b=>{b.disabled=busy});
 draft.placeholder=snapshot&&snapshot.paused?'她已暂停，可以先写草稿…':'输入消息…';
 $('cloudSend').disabled=!canSend();

 $('screenAccess').textContent=!supported?'系统版本不支持':accessible?'已连接':'未连接';
 $('screenAccess').classList.toggle('live',accessible);
 const features=snapshot&&snapshot.features||{};
 $('nativeState').textContent=!features.nativeTools?'待升级':features.phoneEnabled&&!snapshot.paused?'逐次确认':'已停用';
 $('nativeHint').textContent=!features.nativeTools?'需要配套的 3.2 云端。':!features.phoneEnabled?'请在管理台的安全控制中开启「申请手机操作」。':
  snapshot.paused?'云端已暂停。':'她可以选择申请、拒绝、追问或推迟。你同意后，手机只执行申请中的一项，结果会回传云端。';
 root.querySelectorAll('.cloud-grant[data-native]').forEach(b=>{b.disabled=busy||running||!features.nativeTools||!features.phoneEnabled||snapshot.paused});
 $('mediaState').textContent=!features.phoneScope?'该云端暂不支持选择授权范围，请先升级云端。':
  features.audio?'画面由 Gemini 视听模型处理。只选一个应用时，可以额外允许采样媒体声音。受保护的内容可能无法读取。':
  '当前使用聊天模型分析窗口画面，需支持图片。应用声音未开启，需先配置云端视听模型。';
 $('clearSkills').disabled=busy||running;
 root.querySelectorAll('.cloud-grant[data-scoped]').forEach(b=>{b.disabled=busy||!features.phoneScope||!supported||!accessible||running});
 root.querySelectorAll('.access-link').forEach(b=>{b.hidden=accessible||!supported});
 root.querySelectorAll('.unsupported').forEach(n=>{n.hidden=supported});
 const session=snapshot&&snapshot.screen;
 const remote=session&&session.status==='running';
 $('screenBar').hidden=!connected||page!=='Talk'||!(remote||running);
 $('screenState').textContent=(remote&&session.scope?(session.scope.mode==='explore'?'自由探索':'指定任务'):'正在操控手机')
  +(remote&&session.maxRounds?' · '+session.round+'/'+session.maxRounds:'');
 $('screenStop').disabled=stopping;
}
function peek(show){
 token.type=show?'text':'password';mark($('cloudPeek').firstElementChild,show?'hide':'eye');
 $('cloudPeek').setAttribute('aria-label',show?'隐藏令牌':'显示令牌');
}
function connect(){
 const address=origin.value.trim(),secret=token.value.trim();
 let url;
 try{url=new URL(address)}catch(_){}
 if(!url||url.protocol!=='https:'||url.port==='0'||!/^https:\/\/[^\s/?#@\\%]+\/?$/i.test(address)){
  notice('请填写 HTTPS 域名，不要加路径、账号或查询参数。',true);return;
 }
 if(!secret&&(!connected||url.origin!==host)){
  notice('请填写此服务器的设备令牌。',true);return;
 }
 if(secret&&!/^[A-Za-z0-9._~-]{32,256}$/.test(secret)){
  notice('请检查设备令牌，应为 32 至 256 个有效字符。',true);return;
 }
 const submit=()=>{replaceProfile=!!secret;token.blur();peek(false);request('connect',{origin:url.origin,token:secret})};
 if(connected&&(url.origin!==host||secret)){
  confirmBox('更新连接？','新连接成功后，本机将替换原连接和草稿。服务器上的资料会保留。','更新连接',submit);
 }else submit();
}
function show(tab){
 document.activeElement.blur();
 token.value='';peek(false);origin.value=host;setupError.hidden=true;
 page=tab;
 $('loading').hidden=true;
 root.querySelector('header').hidden=$('cloudTabs').hidden=!connected;
 $('cloudWelcome').hidden=connected;
 settings.classList.toggle('welcome',!connected);
 ['cloudConnection','cloudReminders','cloudDisconnect','cloudScreen','cloudNative'].forEach(id=>$(id).hidden=!connected);
 token.placeholder=connected?'同一地址留空可沿用原令牌':'粘贴设备专用令牌';
 tabs.forEach(b=>{
  const selected=b.dataset.tab===tab;
  b.setAttribute('aria-pressed',String(selected));$('cloud'+b.dataset.tab).hidden=!selected;
 });
 $('cloudFooter').hidden=tab!=='Talk';
 if(tab==='Talk')unread=false;
 update();resize();
}
tabs.forEach(b=>b.onclick=()=>{
 if(page!==b.dataset.tab)show(b.dataset.tab);
 if(page==='Talk'){
  const pending=talk.querySelector('.approval[data-state=pending]');
  if(pending)pending.scrollIntoView({block:'nearest'});
 }
});
$('cloudRefresh').onclick=()=>request('sync');$('cloudPeek').onclick=()=>peek(token.type==='password');
$('cloudConnect').onclick=connect;$('cloudJump').onclick=end;
$('cloudDisconnect').onclick=()=>confirmBox('断开连接？','移除本机令牌和草稿，关闭提醒。服务器上的资料和消息会保留。','断开连接',()=>request('disconnect'));
reminders.onchange=()=>request('notify',{enabled:reminders.checked});
['accessibility','notifications','battery'].forEach(op=>$(op).onclick=()=>post({op}));
$('clearSkills').onclick=()=>confirmBox('清除操作技能？','删除这台手机上学到的搜索和播放控件，云端记忆保留。','清除',()=>request('clear_skills'));
$('listener').onclick=()=>post({op:'listener'});
$('emergencyOff').onclick=()=>post({op:'emergencyOff'});
// Emergency stop must remain available during a chat or a slow cloud decision.
$('screenStop').onclick=()=>{
 const session=snapshot&&snapshot.screen;
 stopping=true;update();
 post({op:'cloud',action:'screen_stop',sessionId:session&&session.status==='running'?session.sessionId:''});
};
function end(){follow=true;talk.scrollTop=talk.scrollHeight;$('cloudJump').hidden=true}
function chatBlocked(){return chatPending||['connect','disconnect','status'].includes(waiting)}
function canSend(){return connected&&!chatBlocked()&&!outbox&&!!draft.value.trim()&&!(snapshot&&snapshot.paused)}
function resize(){
 if(talk.hidden)return;
 draft.style.height='auto';draft.style.height=Math.max(40,draft.scrollHeight)+'px';
 $('cloudSend').disabled=!canSend();
 if(follow)end();
}
talk.onscroll=()=>{
 follow=talk.scrollHeight-talk.scrollTop-talk.clientHeight<72;
 $('cloudJump').hidden=follow;
};
window.addEventListener('resize',resize);
$('cloudBook').onclick=()=>confirmBox('上传书籍到云端？',(snapshot&&snapshot.book?'上传后会替换当前的书和阅读进度。':'')+'书籍文本会上传至 '+host+'，阅读时摘录会发给云端模型。请仅分享有权上传的内容。','选择文件',()=>request('book'));
$('cloudRemove').onclick=()=>confirmBox('移除云端书籍？','服务器上的当前书籍和阅读进度将被删除。','移除',()=>request('remove_book'));
function send(retry){
 if(chatBlocked()||!connected||talk.hidden)return;
 if(snapshot&&snapshot.paused)return toast('她已暂停，请先在管理台恢复运行。');
 if(!retry){
  const text=draft.value.trim();
  if(!text||outbox)return;
  const bytes=window.crypto.getRandomValues(new Uint8Array(16));
  const nonce=Array.from(bytes,b=>('0'+b.toString(16)).slice(-2)).join('');
  outbox={text,nonce};draft.value='';
 }
 if(!outbox)return;
 outbox.error='';outbox.partial='';follow=true;messages();
 request('chat',{text:outbox.text,nonce:outbox.nonce});pendingMessage();resize();
}
draft.oninput=resize;
draft.onkeydown=e=>{
 if(e.key==='Enter'&&!e.shiftKey&&!e.isComposing&&e.keyCode!==229){e.preventDefault();send(false)}
};
$('cloudSend').onclick=()=>send(false);
function pendingMessage(){
 const box=$('cloudPending');box.textContent='';box.hidden=!outbox;
 if(!outbox)return;
 box.appendChild(el('div','bubble',outbox.text));
 if(!outbox.error){
  if(outbox.partial){
   box.appendChild(el('div','body live-reply',outbox.partial));
   return;
  }
  box.appendChild(el('p','cloud-wait','等待她回复…'));return;
 }
 box.appendChild(el('p','err',outbox.error));
 const actions=el('div','actions');box.appendChild(actions);
 control(actions,'重试','',()=>send(true),'retry');
 control(actions,'放回草稿','',()=>{
  const text=outbox.text+(draft.value?'\n'+draft.value:'');
  if(text.length>draft.maxLength)return toast('超过 4000 字，请先缩短当前草稿。');
  draft.value=text;outbox=null;pendingMessage();messages();resize();draft.focus();
 },'back');
}
function blank(box,glyph,title,desc){
 const n=el('div','cloud-empty');n.appendChild(icon(glyph));
 n.appendChild(el('h3','',title));n.appendChild(el('p','',desc));box.appendChild(n);
}
function inline(node,value){
 const token=/(\*\*([^*\n]{1,500})\*\*|`([^`\n]{1,500})`)/g;
 let start=0,m;
 while((m=token.exec(value))){
  node.appendChild(document.createTextNode(value.slice(start,m.index)));
  node.appendChild(el(m[2]?'strong':'code','',m[2]||m[3]));
  start=token.lastIndex;
 }
 node.appendChild(document.createTextNode(value.slice(start)));
}
function format(node,text){
 node.textContent='';
 const parts=text.replace(/\r\n/g,'\n').split('```');
 if(text.length>64000||parts.length>200){node.textContent=text;return}
 parts.forEach((part,i)=>{
  if(i%2){node.appendChild(el('pre','',part.replace(/^[a-z0-9_+.-]*\n/i,'').replace(/\n$/,'')));return}
  const clean=part.trim();
  if(!clean)return;
  clean.split(/\n{2,}|\n(?=#{1,4} )/).forEach(line=>{
   const title=/^#{1,4} (.+)(?:\n|$)/.exec(line);
   if(title){const h=el('h3');inline(h,title[1]);node.appendChild(h);line=line.slice(title[0].length)}
   if(line){const p=el('p');inline(p,line.replace(/^[*-] /gm,'•  '));node.appendChild(p)}
  });
 });
}

// The server stores requests newest-first, independently of its 30-message window.
function stateOf(r){
 return (r.status==='pending'||r.status==='approved')&&r.expires&&r.expires<=Date.now()?'expired':r.status;
}
function approval(r){
 const row=el('section','cloud-card approval'),info=el('div','cloud-row');
 const scoped=r.kind==='screen_task';
 const native=r.native===true&&lookup(nativeActions,r.kind+'/'+r.target);
 const label=native?native[0]:scoped?(r.mode==='explore'?'自由探索申请':'指定任务申请'):lookup(kinds,r.kind),state=stateOf(r);
 const target=native?'':r.kind==='open_app'?lookup(apps,r.target)||r.target:r.target;
 row.dataset.requestId=r.id;row.dataset.state=state;
 info.appendChild(icon(native&&native[2]||'screen'));info.appendChild(el('h4','',label||'手机操控申请'));
 info.appendChild(el('span','request-state',lookup(decisions,state)||'状态未知'));row.appendChild(info);
 if(target&&r.kind!=='alarms')row.appendChild(el('div','cloud-target',target));
 row.appendChild(el('p','body',r.reason||r.text));
 if(r.rejectReason)row.appendChild(el('p','body','拒绝理由：'+r.rejectReason));
 if(r.result)row.appendChild(el('p','body','结果：'+r.result));
 row.appendChild(el('small','cloud-time',time(r.at)+(r.expires&&(state==='approved'||state==='pending')?' · 有效至 '+time(r.expires):'')));
 const tools=el('div','cloud-tools');
 function choose(decision,reason){
  if(stateOf(r)!==state){messages();update();return toast('请求已过期')}
  follow=true;
  request('decision',{id:r.id,decision,reason});
 }
 if(state==='pending'){
  if(native){
   row.appendChild(el('p','consent native-about',native[1]+' 只授权一次，操作结果会回传云端。'));
  }
  if(r.kind==='screen_task'){
   const description=r.mode==='explore'?'她可以在你选的应用里自行浏览，可以提前结束。':'她会按这次的目标操作，并检查结果。';
   row.appendChild(el('p','consent',snapshot.features&&snapshot.features.phoneScope?
    description+'授权后发送所选应用的屏幕截图和控件给云端模型。每次 1 至 15 分钟，可随时停止。':
    '当前云端尚未支持按应用授权，请先升级云端。'));
   row.appendChild(el('p','err unsupported','屏幕操控需要 Android 14 或更高版本。'));
   control(row,'开启 Lunacia 屏幕操控无障碍服务','link access-link',()=>post({op:'accessibility'}));
  }
  control(tools,'拒绝','cloud-reject',()=>confirmBox('拒绝这次申请？','可以告诉她原因，也可以直接拒绝。','确认拒绝',note=>choose('reject',note),true));
  if(label){
   control(tools,native?'允许一次':scoped?'选择范围':'同意','cloud-grant',()=>choose('approve'));
   if(native)tools.lastElementChild.dataset.native='1';
   if(scoped)tools.lastElementChild.dataset.scoped='1';
  }
 }else if(state==='approved'&&!(snapshot.screen&&snapshot.screen.requestId===r.id&&snapshot.screen.status==='running')){
  if(native)row.appendChild(el('p','consent','等待本次操作结果。若已离开操作页面，可撤销后重新申请。'));
  control(tools,'撤销授权','cloud-reject',()=>choose('revoke'));
 }
 if(tools.childElementCount)row.appendChild(tools);
 return row;
}
function messages(){
 const box=$('cloudMessages'),items=list(snapshot&&snapshot.messages),requests=list(snapshot&&snapshot.requests);
 const remaining=new Map(requests.map(r=>[r.id,r]));
 box.textContent='';
 if(!items.length&&!requests.length&&!outbox){
  blank(box,'cloud',snapshot?'和她打个招呼吧':'还没有同步消息',snapshot?'你们的聊天和她的来信都会显示在这里。':'点击右上角的刷新按钮，同步最近的对话。');
 }
 items.forEach(m=>{
  const own=m.role==='user',row=el('article',own?'cloud-own':'cloud-reply');
  row.dataset.messageId=m.id;
  if(own){
   row.appendChild(el('div','bubble',m.text));row.appendChild(el('small','cloud-time',time(m.at)));
  }else{
   const by=el('div','by'),face=el('button','portrait');
   setFace(face,m.expression);by.appendChild(face);by.appendChild(el('strong','',snapshot.name||'Lunacia'));
   if(m.proactive)by.appendChild(el('span','cloud-mail','主动来信'));
   by.appendChild(el('small','cloud-time',time(m.at)));row.appendChild(by);
   const body=el('div','body');format(body,String(m.text||''));row.appendChild(body);
   const linked=remaining.get(m.requestId)||requests.find(r=>m.id&&r.messageId===m.id&&remaining.has(r.id));
   if(linked){row.appendChild(approval(linked));remaining.delete(linked.id)}
   const actions=el('div','actions');row.appendChild(actions);
   control(actions,'复制','',()=>post({op:'copy',text:m.text}),'copy');
  }
  box.appendChild(row);
 });
 // Put open requests at the end. Keep old outcomes with the conversation
 // from that time, even if the message that prompted them has aged out.
 const rows=box.querySelectorAll('article');
 Array.from(remaining.values()).reverse().forEach(r=>{
  const open=stateOf(r)==='pending'||stateOf(r)==='approved';
  const next=open?-1:items.findIndex(m=>m.at>r.at);
  box.insertBefore(approval(r),rows[next]||null);
 });
 const count=requests.filter(r=>stateOf(r)==='pending').length;
 $('cloudCount').hidden=!count;$('cloudCount').textContent=count;
}
function timeline(){
 const book=snapshot.book||null,progress=book?Math.max(0,Math.min(100,Number(book.progress)||0)):0;
 $('cloudBookName').textContent=book?book.name:'选一本书';
 $('cloudProgress').textContent=book?'已读 '+progress+'%':'支持 TXT、MD 和 EPUB';
 $('cloudRead').value=progress;$('cloudBookInfo').hidden=!book;
 $('cloudNext').textContent=snapshot.paused?'她已暂停':!snapshot.auto?'自动活动已关闭':
  snapshot.next?'下次活动时间 · '+time(snapshot.next):'自动活动已开启';
 const box=$('cloudTimeline');box.textContent='';
 list(snapshot.activities).forEach(a=>{
  const row=el('article','cloud-event');
  row.appendChild(el('small','cloud-time',time(a.at)));
  row.appendChild(el('h4','',a.title));row.appendChild(el('p','body',a.text));
  if(a.kind==='phone'&&a.outcome){
   const state=lookup({completed:'已完成',incomplete:'未确认完成',stopped:'已停止',handoff:'已交还本人'},a.outcome);
   const proof=lookup({advancing:'播放进度推进',pause_control:'检测到暂停键',active_audio:'检测到媒体声音'},a.playbackEvidence);
   row.appendChild(el('small','cloud-time evidence',[a.mode==='explore'?'自由探索':'指定任务',state,proof,
    (a.observations||0)+' 次双帧观察',(a.audioClips||0)+' 段声音'].filter(Boolean).join(' · ')));
  }
  box.appendChild(row);
 });
 if(!box.childElementCount)blank(box,'book','暂时没有动态','她公开的阅读与活动记录会显示在这里。');
}
function diary(){
 const box=$('cloudEntries');box.textContent='';
 list(snapshot.diary).forEach(d=>{
  const row=el('article','cloud-card diary-row');
  row.appendChild(el('small','cloud-time',time(d.at)));
  row.appendChild(el('h4','',d.shared===true?d.title||'一篇日记':'私人日记'));
  if(d.shared===true)row.appendChild(el('div','body',d.text));
  else{
   const tools=el('div','cloud-row');
   tools.appendChild(icon('lock'));tools.appendChild(el('small','',d.asked?'已请求 · 暂未分享':'仅她可见'));
   if(!d.asked)control(tools,'请求分享','link',()=>request('share',{id:d.id}));
   row.appendChild(tools);
  }
  box.appendChild(row);
 });
 if(!box.childElementCount)blank(box,'book','还没有日记','她写下日记后，可以在这里申请阅读。');
}

function reset(){
 dismiss();
 outbox=null;chatPending=false;snapshot=null;draft.value='';follow=true;online=false;unread=false;stopping=false;
 ['cloudMessages','cloudTimeline','cloudEntries','cloudPending'].forEach(id=>$(id).textContent='');
 $('cloudCount').hidden=$('cloudBookInfo').hidden=banner.hidden=true;
 $('cloudBookName').textContent='选一本书';$('cloudProgress').textContent='支持 TXT、MD 和 EPUB';$('cloudNext').textContent='';
 settings.scrollTop=0;
}
function receive(m){
 // Device status and SSE refreshes are unsolicited. Neither completes a user command.
 const action=m.action;
 if(action===waiting)waiting='';
 if(action==='chat')chatPending=false;
 if(action==='screen_stop')stopping=false;
 if(action==='status'||(m.ok&&(action==='connect'||action==='disconnect'))){
  const changed=host!==(m.origin||'')||connected!==!!m.connected;
  if(changed||action==='connect'&&replaceProfile)reset();
  host=m.origin||'';connected=!!m.connected;
  if(action==='status'&&connected&&m.ok)waiting='sync'; // Native starts the first sync.
  show(connected?'Talk':'Settings');
 }
 if(action==='connect')replaceProfile=false;
 if(m.origin!==undefined&&m.origin!==host)return;
 if(m.enabled!==undefined)enabled=m.enabled;
 if(m.screenSupported!==undefined)supported=m.screenSupported;
 if(m.screenConnected!==undefined)accessible=m.screenConnected;
 if(m.screenRunning!==undefined)running=m.screenRunning;
 if(action==='chat'&&outbox){
  if(m.ok)outbox=null;else outbox.error=m.error||'回复未确认，请重试。';
  pendingMessage();
  if(!m.ok&&page!=='Talk')toast('消息未确认，请返回对话查看');
 }
 if(m.ok&&m.data&&connected){
  online=true;
  if(action==='sync'||action==='refresh')banner.hidden=true;
  const prior=snapshot;
  if(!prior||!(m.data.seq<prior.seq)){
   snapshot=m.data;
   if(outbox&&list(snapshot.messages).some(item=>item.role==='user'&&item.nonce===outbox.nonce)){
    outbox=null;pendingMessage();
   }
   const latest=list(snapshot.messages).slice(-1)[0];
   if(latest&&latest.role==='assistant'&&talk.hidden&&(!prior||!list(prior.messages).some(a=>a.id===latest.id)))unread=true;
   const changed=key=>!prior||JSON.stringify(prior[key])!==JSON.stringify(snapshot[key]);
   if(action==='chat'||changed('messages')||changed('requests')||changed('features')||changed('name'))messages();
   if(changed('book')||changed('activities')||changed('paused')||changed('auto')||changed('next'))timeline();
   if(changed('diary'))diary();
  }
 }else if(!m.ok&&(action==='sync'||action==='refresh')){
  online=false;if(!snapshot)messages();
 }
 if(!['device','refresh','chat'].includes(action)){
  if(!m.ok)notice(m.error||'操作未完成，请重试。',true);
  else if(m.notice||m.data&&m.data.notice)notice(m.notice||m.data.notice);
 }
 update();
 if(follow&&!talk.hidden)end();
}
})();
