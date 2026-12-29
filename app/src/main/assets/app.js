(function(){
'use strict';
const $ = id => document.getElementById(id);
const icons = {
 screen:'<rect x="4.5" y="2" width="15" height="20" rx="3"/><path d="M10 19h4M12 6l1.4 3.6L17 11l-3.6 1.4L12 16l-1.4-3.6L7 11l3.6-1.4Z"/>',
 cloud:'<path d="M6 19a5 5 0 0 1-.5-10A7 7 0 0 1 19 10a4.6 4.6 0 0 1-1 9zM9 13q3 4 6 0"/>',
 book:'<path d="M12 6C9 4 6 4 2 5v14c4-1 7-1 10 1 3-2 6-2 10-1V5c-4-1-7-1-10 1Zm0 0v14M6 8.5l3 .5"/>',
 shield:'<path d="m12 2 8 3v5q0 8-8 12-8-4-8-12V5zM8.5 11.5l2.5 2.6 4.8-5"/>',
 down:'<path d="m6 9 6 6 6-6"/>',
 right:'<path d="M4 12h16m-7-7 7 7-7 7"/>',
 bottom:'<path d="M12 4v16m-7-7 7 7 7-7"/>',
 next:'<path d="m9 5 7 7-7 7"/>',
 back:'<path d="m15 5-7 7 7 7"/>',
 send:'<path d="M12 20V4m-7 7 7-7 7 7"/>',
 stop:'<rect x="6.2" y="6.2" width="11.6" height="11.6" rx="2.4" fill="currentColor" stroke="none"/>',
 new:'<path d="M12 4H7a4 4 0 0 0-4 4v9a4 4 0 0 0 4 4h9a4 4 0 0 0 4-4v-5M10 14l.5-3.5L18 3a2.1 2.1 0 1 1 3 3l-7.5 7.5z"/>',
 tune:'<path d="M3 7h3m6 0h9M3 17h9m6 0h3"/><circle cx="9" cy="7" r="3"/><circle cx="15" cy="17" r="3"/>',
 check:'<path d="m4 12 5 5L20 6"/>',
 lock:'<rect x="5" y="10" width="14" height="11" rx="3"/><path d="M8 10V7a4 4 0 0 1 8 0v3m-4 5v2"/>',
 close:'<path d="m6 6 12 12M6 18 18 6"/>',
 eye:'<path d="M2 12C7 2 17 2 22 12 17 22 7 22 2 12Z"/><circle cx="12" cy="12" r="3"/>',
 hide:'<path d="M3 3l18 18M10 5q8-1 12 7l-2 3M6 6l-4 6q5 10 15 6"/>',
 copy:'<rect x="8" y="8" width="12" height="13" rx="3"/><path d="M14 5a2 2 0 0 0-2-2H6a3 3 0 0 0-3 3v7a2 2 0 0 0 2 2"/>',
 retry:'<path d="M4 10a8 8 0 1 1 1 7M4 4v6h6"/>'
};
const palette = {deepseek:['D','#476ff0'],qwen:['千','#7764f0'],kimi:['K','#26283d'],doubao:['豆','#398ee5'],glm:['智','#3857d8'],openai:['O','#15916f'],claude:['C','#ce7351'],gemini:['G','#707cec'],silicon:['S','#6345c6'],custom:['+','#677188']};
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
let port=null, services=[], active=null, pending=null, edit=null, saving=false, confirmAction=null;
let timer, tail=true, drafts=Object.create(null);
const stream=$('stream'), chat=$('chat'), prompt=$('prompt');
function toast(msg){
 clearTimeout(timer); $('toast').textContent=msg; $('toast').hidden=false;
 timer=setTimeout(()=>{$('toast').hidden=true},2600);
}
function post(cmd){
 if(port) port.postMessage(JSON.stringify(cmd));
 else toast('正在加载，请稍候');
}
function command(cmd){
 if(saving) return;
 saving=true; $('save').disabled=true; post(cmd);
}
function receive(event) {
 const msg=JSON.parse(event.data);
 switch(msg.type){
  case 'theme':document.documentElement.classList.toggle('dark',msg.value==='dark');break;
  case 'cloud':companion.receive(msg);break;
  case 'cloudOpen':companion.enter();break;
  case 'state':saving=false;$('save').disabled=false;showState(msg);break;
  case 'delta':
   if(pending){
    if(!pending.text) pending.body.textContent='';
    pending.text+=msg.value; pending.body.appendChild(document.createTextNode(msg.value));
    if(tail) bottom();
   }
   break;
  case 'done':finish('');break;
  case 'failed':case 'stopped':finish(msg.value,msg.type==='stopped');break;
  case 'back':back();break;
  case 'error':
   saving=false;$('save').disabled=false;
   if(edit) validation(msg.value);else toast(msg.value);
   break;
  case 'toast':toast(msg.value);break;
 }
}
window.addEventListener('message',event=>{
 if(port || event.data!=='qingyan' || !event.ports || !event.ports[0]) return;
 port=event.ports[0]; port.onmessage=receive;
 post({op:'cloud',action:'status'});post({op:'load'});
});
function confirmBox(title,desc,label,action){
 document.activeElement.blur();
 $('qTitle').textContent=title; $('qText').textContent=desc; $('yes').textContent=label;
 confirmAction=action; $('question').hidden=false;
}
function dismiss(){confirmAction=null;$('question').hidden=true}
$('no').onclick=dismiss;
$('yes').onclick=()=>{const fn=confirmAction;dismiss();if(fn) fn()};
$('question').onclick=e=>{if(e.target===$('question')) dismiss()};
function back(){
 if(confirmAction) dismiss();
 else if(!$('cloud').hidden)companion.back();
 else if(edit) picker();
 else if(!$('shade').hidden) hideSheet();
 else if(document.activeElement===prompt) prompt.blur();
 else post({op:'exit'});
}
document.addEventListener('keydown',e=>{if(e.key==='Escape') back()});
function canOpen(){
 if(saving)return false;
 if(pending){toast('请先停止生成');return false}
 if(!services.length){post({op:'load'});return false}
 prompt.blur(); return true;
}
function hideSheet(){
 if(saving)return;
 edit=null;$('secret').value='';$('shade').hidden=true;
 $('app').removeAttribute('aria-hidden');
}
function sheet(title,isEdit){
 $('app').setAttribute('aria-hidden','true');
 $('shade').hidden=false;$('edit').hidden=!isEdit;$('list').hidden=isEdit;
 $('previous').hidden=!isEdit;$('heading').textContent=title;$('scroll').scrollTop=0;
}
function picker(){
 if(!canOpen()) return;
 edit=null; $('secret').value=''; $('list').textContent='';
 services.slice().sort((a,b)=>Number(b.ready)-Number(a.ready)).forEach(p=>{
  const row=el('div','item'), select=el('button'), badge=el('span','tag',palette[p.id][0]);
  badge.style.backgroundColor=palette[p.id][1]; badge.setAttribute('aria-hidden','true');
  const info=el('span','info');info.appendChild(el('strong','',p.name));
  info.appendChild(el('small','',p.unavailable?'本机数据无法读取':p.model || '兼容 OpenAI 的 HTTPS 接口'));
  select.appendChild(badge);select.appendChild(info);
  select.onclick=()=>{
   if(p.unavailable){
    confirmBox('无法读取 '+p.name,'请先重启应用再试。若问题持续，可移除该服务的本机密钥和对话，然后重新设置。','移除数据',()=>command({op:'forget',id:p.id}));
    return;
   }
   if(!p.ready) return editor(p);
   if(p===active) hideSheet(); else command({op:'select',id:p.id});
  };
  row.appendChild(select);
  if(p.ready){
   if(p===active){const check=icon('check');check.className='check';select.appendChild(check)}
   const settings=el('button','icon'); settings.setAttribute('aria-label','编辑 '+p.name);
   settings.appendChild(icon('tune'));settings.onclick=()=>editor(p);row.appendChild(settings);
  }else{
   const arrow=icon('next');arrow.className='next';select.appendChild(arrow);
  }
  $('list').appendChild(row);
 });
 sheet('选择模型服务',false);
}
function showKey(on){
 $('secret').type=on?'text':'password';
 mark($('peek').firstElementChild,on?'hide':'eye');$('peek').setAttribute('aria-label',on?'隐藏密钥':'显示密钥');
}
function editor(p){
 if(!canOpen())return;
 edit=p; $('secret').value='';showKey(false);$('editError').hidden=true;
 $('secret').placeholder=p.hasKey?'已保存，留空保留原密钥':p.custom?'未启用鉴权可留空':'粘贴服务商提供的密钥';
 $('customURL').hidden=!p.custom;$('endpoint').value=p.endpoint;
 $('destination').textContent=p.custom?'更改地址时，请重新填写密钥。':'消息将直接发给 '+new URL(p.endpoint).hostname;
 $('model').value=p.model;$('resetModel').hidden=!!p.custom;
 $('modelHint').textContent=p.id==='doubao'?'也可以填写火山方舟控制台中的 ep- 接入点 ID。':p.id==='qwen'?'默认使用北京地域，请使用该地域的 API Key。':'可改为你的账号已开通的模型 ID。';
 $('forget').hidden=!p.ready;
 sheet(p.name+' 设置',true);
}
$('peek').onclick=()=>showKey($('secret').type==='password');
$('resetModel').onclick=()=>{if(edit)$('model').value=edit.defaultModel};
function validation(msg){
 $('editError').hidden=false;$('editError').textContent=msg;
 $('editError').scrollIntoView({block:'nearest'});
}
$('save').onclick=()=>{
 if(!edit || saving) return;
 const p=edit, model=$('model').value.trim(), endpoint=$('endpoint').value.trim(), key=$('secret').value.trim();
 if(p.custom && (!/^https:\/\/[^/?#]+\/[^?#\s]+$/i.test(endpoint) || /[@\\]/.test(endpoint))) return validation('请填写完整的 HTTPS 地址，例如 https://example.com/v1/chat/completions');
 if(!key && (!p.custom && !p.hasKey || p.hasKey && endpoint!==p.endpoint)) return validation('请输入此服务的 API Key。');
 if(!model)return validation('请输入模型 ID。');
 const req={op:'configure',id:p.id,model,endpoint,key};
 if(p.hasChat && (model!==p.model || endpoint!==p.endpoint || key)){
  confirmBox('开启新对话？','更改模型、地址或密钥会清空此服务原来的本机对话。','确认更改',()=>command(Object.assign(req,{reset:true})));
 } else command(req);
};
$('forget').onclick=()=>{
 if(!edit) return;
 const p=edit; confirmBox('移除 '+p.name+'？','此服务的密钥、设置和本机对话将被删除。','移除',()=>command({op:'forget',id:p.id}));
};
$('shade').onclick=e=>{if(e.target===$('shade'))hideSheet()};
$('previous').onclick=picker;$('close').onclick=hideSheet;
$('choose').onclick=picker;$('connect').onclick=picker;
$('settings').onclick=()=>active?editor(active):picker();
$('fresh').onclick=()=>{
 if(!canOpen())return;
 if(chat.children.length || prompt.value){
  confirmBox('开始新对话？','将清空 '+active.name+' 的本机对话和草稿，保留接口设置。','清空并新建',()=>command({op:'clear',id:active.id}));
 }else prompt.focus();
};
function showState(state){
 const prev=active?active.id:'';
 drafts[prev]=prompt.value;
 services=state.list; active=services.find(s=>s.id===state.active)||null;
 if(state.action==='forget') Object.keys(drafts).forEach(k=>{if(k&&!services.some(s=>s.id===k&&s.ready))delete drafts[k]});
 if(state.action==='clear') drafts[prev]='';
 if(!prev && active && drafts['']){drafts[active.id]=drafts[''];drafts['']=''}
 prompt.value=drafts[active?active.id:'']||'';
 $('app').classList.toggle('welcome',!active);
 $('serviceName').textContent=active?active.name:'轻言';
 $('modelName').hidden=!active;$('modelName').textContent=active?active.model:'';
 $('fresh').hidden=!active;
 $('introText').textContent=active?'输入一条消息，和 '+active.name+' 开始对话':'连接一个模型，开始你的第一段对话';
 $('connect').hidden=!!active;
 $('privacy').textContent=active?'消息将直接发送给 '+(active.custom?new URL(active.endpoint).hostname:active.name):'密钥和对话仅在本机加密保存';
 chat.textContent='';
 $('empty').hidden=state.chat.length>0;
 state.chat.forEach(t=>{const r=turn(t.q);r.text=t.a;complete(r,'')});
 hideSheet();size();bottom();
 if(state.action==='configure')toast('已保存 '+active.name+' 设置');
 if(state.action==='load' && services.some(s=>s.unavailable))toast('部分服务数据无法读取，请重启应用再试。');
}
function bottom(){tail=true;stream.scrollTop=stream.scrollHeight;$('jump').hidden=true}
function nearEnd(){return stream.scrollHeight-stream.scrollTop-stream.clientHeight<72}
stream.onscroll=()=>{tail=nearEnd();$('jump').hidden=tail||!chat.children.length};
$('jump').onclick=bottom;
window.addEventListener('resize',()=>{size();if(tail)bottom()});
function size(){
 prompt.style.height='auto';prompt.style.height=Math.max(40,prompt.scrollHeight)+'px';
 $('send').disabled=!pending&&!prompt.value.trim();
 $('send').setAttribute('aria-label',pending?'停止生成':'发送');
 mark($('send').firstElementChild,pending?'stop':'send');
 if(tail)bottom();
}
prompt.oninput=size;
prompt.onkeydown=e=>{
 if(e.key==='Enter' && !e.isComposing && e.keyCode!==229 && !e.shiftKey && !pending){
  e.preventDefault();submit();
 }
};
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
function turn(q){
 const container=el('article','turn'), body=el('div','body'), actions=el('div','actions');
 container.appendChild(el('div','bubble',q));
 const answer=el('div','answer'), by=el('div','by');
 by.appendChild(document.querySelector('.logo').cloneNode(true));
 by.appendChild(el('span','',active.name));answer.appendChild(by);answer.appendChild(body);answer.appendChild(actions);
 container.appendChild(answer);chat.appendChild(container);
 return {container,body,actions,q,text:''};
}
function action(r,name,label,fn){
 const btn=el('button');btn.setAttribute('aria-label',label);
 btn.appendChild(icon(name));btn.appendChild(el('span','',label));btn.onclick=fn;r.actions.appendChild(btn);
}
function complete(r,message,stopped){
 format(r.body,r.text);
 if(message)r.body.appendChild(el('div',stopped?'err stopped':'err',message));
 if(r.text)action(r,'copy','复制',()=>post({op:'copy',text:r.text}));
 if(message){
  action(r,'retry','重试',()=>{
   if(pending || saving)return;
   r.container.remove(); submit(r.q);
  });
  if(!stopped)action(r,'tune','设置',()=>{
   if(!prompt.value){prompt.value=r.q;size()}
   editor(active);
  });
 }
}
function finish(message,stopped){
 if(!pending)return;
 const r=pending; pending=null;
 complete(r,message,stopped);if(!message)active.hasChat=true;
 size();if(tail)bottom();
}
function submit(retry){
 if(saving || pending) return;
 const q=retry||prompt.value.trim();
 if(!q)return;
 if(!active){picker();return}
 $('toast').hidden=true;
 if(!retry)prompt.value='';
 $('empty').hidden=true;pending=turn(q);
 const dots=el('span','dots');dots.setAttribute('aria-label','正在回复');
 for(let i=0;i<3;i++)dots.appendChild(el('span'));
 pending.body.appendChild(dots);size();bottom();
 post({op:'ask',id:active.id,text:q});
}
$('send').onclick=()=>{if(pending)post({op:'cancel'});else submit()};
$('screenTask').onclick=$('cloudScreenTask').onclick=()=>{
 if(canOpen())post({op:'screenTask'});
};

// The local model chat, drafts, and credentials never enter the companion protocol.
const companion=(()=>{
 const root=$('cloud'),talk=$('cloudTalk'),draft=$('cloudPrompt'),setup=$('cloudSetup');
 const origin=$('cloudOrigin'),token=$('cloudToken'),tabs=Array.from($('cloudTabs').querySelectorAll('button'));
 const reminders=$('cloudNotify'),banner=$('cloudBanner'),setupError=$('cloudSetupError');
 let connected=false,host='',enabled=false,snapshot=null,page='Talk',online=false;
 let waiting='',outbox=null,follow=true,unread=false,lastSync=0,silent=false,replaceProfile=false;
 const kinds={web_search:'发起网页搜索',alarms:'打开系统闹钟',open_app:'打开应用'};
 const apps={bilibili:'哔哩哔哩',wechat:'微信',maps:'地图',browser:'浏览器',clock:'时钟'};
 const decisions={pending:'待确认',approved:'已授权',rejected:'已拒绝',revoked:'已撤销',done:'已执行',expired:'已过期'};
 const list=a=>Array.isArray(a)?a:[];
 const lookup=(dict,k)=>Object.prototype.hasOwnProperty.call(dict,k)?dict[k]:'';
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
 function notice(text,fail){
  const node=setup.hidden?banner:setupError;
  if(text&&!fail){toast(text);text=''}
  node.textContent=text||'';node.hidden=!text;
  node.classList.toggle('is-error',!!fail);
  if(!setup.hidden&&text)node.scrollIntoView({block:'nearest'});
 }
 function request(action,params,quiet){
  if(waiting){if(!quiet)toast('请等上一项操作完成');return}
  if(!port){toast('正在加载，请稍候');return}
  waiting=action;silent=!!quiet;
  if(!silent)notice('');
  update();post(Object.assign({op:'cloud',action},params));
 }
 function update(){
  const busy=!!waiting,editing=!setup.hidden,label=snapshot&&snapshot.name||'云端伙伴';
  const syncing=waiting==='sync'||waiting==='connect';
  $('cloudEntry').classList.toggle('has-news',unread||!$('cloudCount').hidden);
  $('cloudTalkTab').classList.toggle('has-news',unread);
  $('cloudBack').setAttribute('aria-label',connected&&(editing||page!=='Talk')?'返回':'返回本地聊天');
  $('cloudName').textContent=editing?(connected?'连接设置':'云端伙伴'):label;
  $('cloudState').textContent=editing?(host||'连接自己的服务器'):
   syncing&&!silent?'正在同步…':!online?'尚未同步，点击刷新重试':snapshot&&snapshot.paused?'已暂停':
   [snapshot&&snapshot.activity,snapshot&&snapshot.mood].filter(Boolean).join(' · ')||'已连接';
  $('cloudState').classList.toggle('live',online&&!editing&&!!snapshot&&!snapshot.paused);
  $('cloudRefresh').hidden=editing;$('cloudRefresh').disabled=busy;
  $('cloudRefresh').classList.toggle('spinning',syncing&&!silent);
  $('cloudSettings').hidden=editing;
  $('cloudWelcome').hidden=connected;$('cloudReminders').hidden=!connected;
  $('cloudDisconnect').hidden=!connected;
  $('cloudConnect').textContent=waiting==='connect'?'正在连接…':'保存并连接';
  if(waiting!=='notify')reminders.checked=enabled;
  reminders.disabled=busy;
  $('cloudPrivacy').textContent='消息保存在 '+host.replace(/^https:\/\//,'');
  origin.disabled=token.disabled=$('cloudDisconnect').disabled=$('cloudConnect').disabled=busy;
  $('cloudBook').textContent=waiting==='book'?'正在导入…':snapshot&&snapshot.book?'换一本':'上传书籍';
  $('cloudRemove').disabled=$('cloudBook').disabled=busy||!snapshot;
  root.querySelectorAll('.cloud-page article button,#cloudPending button').forEach(b=>{b.disabled=busy});
  draft.placeholder=snapshot&&snapshot.paused?'伙伴已暂停，可以先写草稿…':'发消息给伙伴…';
  $('cloudSend').disabled=!canSend();
 }
 function peek(show){
  token.type=show?'text':'password';mark($('cloudPeek').firstElementChild,show?'hide':'eye');
  $('cloudPeek').setAttribute('aria-label',show?'隐藏令牌':'显示令牌');
 }
 function configure(){
  document.activeElement.blur();origin.value=host;token.value='';peek(false);
  token.placeholder=connected?'已保存，同一地址可留空保留原令牌':'粘贴设备专用令牌';
  setup.hidden=false;setup.scrollTop=0;
  $('cloudTabs').hidden=$('cloudFooter').hidden=banner.hidden=setupError.hidden=true;
  tabs.forEach(b=>$('cloud'+b.dataset.tab).hidden=true);update();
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
  document.activeElement.blur();token.value='';setup.hidden=true;page=tab;
  $('cloudTabs').hidden=false;
  tabs.forEach(b=>{
   const selected=b.dataset.tab===tab;
   b.setAttribute('aria-pressed',String(selected));$('cloud'+b.dataset.tab).hidden=!selected;
  });
  $('cloudFooter').hidden=tab!=='Talk';
  if(tab==='Talk'){unread=false;resize()}
  update();
 }
 function enter(){
  if(confirmAction||edit||!$('shade').hidden)return toast('请先完成当前设置，再打开云端伙伴');
  if(!root.hidden&&!setup.hidden&&token.value)return;
  if(saving||!port)return toast('正在加载，请稍候');
  if(pending)return toast('请先停止生成');
  prompt.blur();$('app').hidden=true;root.hidden=false;
  if(!connected)return configure();
  show('Talk');
  if(!waiting)request('sync',null,!!snapshot);
 }
 function back(){
  if(!setup.hidden&&connected)return show(page);
  if(setup.hidden&&page!=='Talk')return show('Talk');
  if(document.activeElement===draft){draft.blur();return}
  document.activeElement.blur();token.value='';root.hidden=true;$('app').hidden=false;size();
 }
 function end(){follow=true;talk.scrollTop=talk.scrollHeight;$('cloudJump').hidden=true}
 function canSend(){return connected&&!waiting&&!outbox&&!!draft.value.trim()&&!(snapshot&&snapshot.paused)}
 function resize(){
  if(root.hidden||talk.hidden)return;
  draft.style.height='auto';draft.style.height=Math.max(40,draft.scrollHeight)+'px';
  $('cloudSend').disabled=!canSend();
  if(follow)end();
 }
 talk.onscroll=()=>{
  follow=talk.scrollHeight-talk.scrollTop-talk.clientHeight<72;
  $('cloudJump').hidden=follow;
 };
 function syncIfDue(){
  if(connected&&!root.hidden&&setup.hidden&&!document.hidden&&!waiting&&Date.now()-lastSync>=45000)request('sync',null,true);
 }
 document.addEventListener('visibilitychange',syncIfDue);
 setInterval(syncIfDue,5000);
 window.addEventListener('resize',resize);
 $('cloudEntry').onclick=enter;$('cloudBack').onclick=back;$('cloudSettings').onclick=configure;
 $('cloudRefresh').onclick=()=>request('sync');$('cloudPeek').onclick=()=>peek(token.type==='password');
 $('cloudConnect').onclick=connect;$('cloudJump').onclick=end;
 $('cloudDisconnect').onclick=()=>confirmBox('断开云端伙伴？','移除本机令牌和草稿，关闭提醒。服务器上的伙伴、记忆和消息会保留。','断开连接',()=>request('disconnect'));
 reminders.onchange=()=>request('notify',{enabled:reminders.checked});
 tabs.forEach(b=>b.onclick=()=>show(b.dataset.tab));
 $('cloudBook').onclick=()=>confirmBox('上传书籍到云端？',(snapshot&&snapshot.book?'上传后会替换当前的书和阅读进度。':'')+'书籍文本会上传至 '+host+'，阅读时摘录会发给云端模型。请仅分享有权上传的内容。','选择文件',()=>request('book'));
 $('cloudRemove').onclick=()=>confirmBox('移除云端书籍？','服务器上的当前书籍和阅读进度将被删除。','移除',()=>request('remove_book'));
 function send(retry){
  if(waiting||!connected||root.hidden||talk.hidden)return;
  if(snapshot&&snapshot.paused)return toast('伙伴已暂停，请先在管理台恢复运行。');
  if(!retry){
   const text=draft.value.trim();
   if(!text||outbox)return;
   const bytes=window.crypto.getRandomValues(new Uint8Array(16));
   const nonce=Array.from(bytes,b=>('0'+b.toString(16)).slice(-2)).join('');
   outbox={text,nonce};draft.value='';
  }
  if(!outbox)return;
  outbox.error='';follow=true;messages();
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
   box.appendChild(el('p','cloud-wait','等待伙伴回复…'));return;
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
 function messages(){
  const box=$('cloudMessages'),items=list(snapshot&&snapshot.messages);
  box.textContent='';
  if(!items.length&&!outbox)blank(box,'cloud',snapshot?'和伙伴打个招呼吧':'还没有同步消息',snapshot?'你们的聊天和伙伴主动发来的消息都会保存在这里。':'点击右上角的刷新按钮，同步最近的对话。');
  items.forEach(m=>{
   const own=m.role==='user',row=el('article',own?'cloud-own':'cloud-reply');
   if(own){
    row.appendChild(el('div','bubble',m.text));row.appendChild(el('small','cloud-time',time(m.at)));
   }else{
    const by=el('div','by');by.appendChild(icon('cloud'));by.appendChild(el('strong','',snapshot.name||'云端伙伴'));
    if(m.proactive)by.appendChild(el('span','cloud-mail','主动来信'));
    by.appendChild(el('small','cloud-time',time(m.at)));row.appendChild(by);
    const body=el('div','body');format(body,String(m.text||''));row.appendChild(body);
    const actions=el('div','actions');row.appendChild(actions);
    control(actions,'复制','',()=>post({op:'copy',text:m.text}),'copy');
   }
   box.appendChild(row);
  });
 }
 function timeline(){
  const book=snapshot.book||null,progress=book?Math.max(0,Math.min(100,Number(book.progress)||0)):0;
  $('cloudBookName').textContent=book?book.name:'一起读书';
  $('cloudProgress').textContent=book?'已读 '+progress+'%':'支持 TXT、MD 和 EPUB';
  $('cloudRead').value=progress;$('cloudBookInfo').hidden=!book;
  $('cloudNext').textContent=snapshot.paused?'伙伴已暂停':!snapshot.auto?'自动活动已关闭':
   snapshot.next?'下次活动时间 · '+time(snapshot.next):'自动活动已开启';
  const box=$('cloudTimeline');box.textContent='';
  list(snapshot.activities).forEach(a=>{
   const row=el('article','cloud-event');
   row.appendChild(el('small','cloud-time',time(a.at)));
   row.appendChild(el('h4','',a.title));row.appendChild(el('p','body',a.text));
   box.appendChild(row);
  });
  if(!box.childElementCount)blank(box,'book','暂时没有动态','伙伴公开的阅读与活动记录会显示在这里。');
 }
 function diary(){
  const box=$('cloudEntries');box.textContent='';
  list(snapshot.diary).forEach(d=>{
   const row=el('article','cloud-card diary-row');
   row.appendChild(el('small','cloud-time',time(d.at)));
   row.appendChild(el('h4','',d.title||'一篇日记'));
   if(d.shared)row.appendChild(el('div','body',d.text));
   else{
    const tools=el('div','cloud-row');
    tools.appendChild(icon('lock'));tools.appendChild(el('small','',d.asked?'已请求 · 暂未分享':'仅伙伴可见'));
    if(!d.asked)control(tools,'请求分享','link',()=>request('share',{id:d.id}));
    row.appendChild(tools);
   }
   box.appendChild(row);
  });
  if(!box.childElementCount)blank(box,'book','还没有日记','伙伴写下日记后，可以在这里申请阅读。');
 }
 function approvals(){
  const box=$('cloudRequests');box.textContent='';let count=0;
  list(snapshot.requests).forEach(r=>{
   const row=el('article','cloud-card'),info=el('div','cloud-row');
   const label=lookup(kinds,r.kind),target=r.kind==='open_app'?lookup(apps,r.target):r.target;
   const state=(r.status==='pending'||r.status==='approved')&&r.expires&&r.expires<=Date.now()?'expired':r.status;
   info.appendChild(el('h4','',label||'未知操作'));
   info.appendChild(el('span','request-state',lookup(decisions,state)||'状态未知'));row.appendChild(info);
   if(target&&r.kind!=='alarms')row.appendChild(el('div','cloud-target',target));
   row.appendChild(el('p','body',r.reason));
   row.appendChild(el('small','cloud-time',time(r.at)+(r.expires&&(state==='approved'||state==='pending')?' · 有效至 '+time(r.expires):'')));
   const tools=el('div','cloud-tools');
   const choose=decision=>{
    if(decision!=='reject'&&r.expires&&r.expires<=Date.now()){approvals();return toast('请求已过期')}
    request('decision',{id:r.id,decision});
   };
   if(state==='pending'){
    count++;
    control(tools,'拒绝','cloud-reject',()=>choose('reject'));
    if(label&&(r.kind==='alarms'||target))control(tools,'查看并授权','cloud-grant',()=>choose('approve'));
   }else if(state==='approved')control(tools,'撤销授权','cloud-reject',()=>choose('revoke'));
   if(tools.childElementCount)row.appendChild(tools);box.appendChild(row);
  });
  $('cloudCount').hidden=!count;$('cloudCount').textContent=count;
  if(!box.childElementCount)blank(box,'shield','没有操作请求','有新请求时，可在此查看目标、原因和有效期。');
 }
 function reset(){
  outbox=null;snapshot=null;draft.value='';page='Talk';follow=true;online=false;unread=false;
  ['cloudMessages','cloudTimeline','cloudEntries','cloudRequests','cloudPending'].forEach(id=>$(id).textContent='');
  $('cloudCount').hidden=$('cloudBookInfo').hidden=banner.hidden=true;
  $('cloudBookName').textContent='一起读书';$('cloudProgress').textContent='支持 TXT、MD 和 EPUB';$('cloudNext').textContent='';
 }
 function onMessage(m){
  const same=waiting===m.action,quiet=same&&silent;
  if(same){waiting='';silent=false}
  const changed=host!==(m.origin||'')||connected!==!!m.connected;
  if(changed||m.ok&&m.action==='connect'&&replaceProfile)reset();
  if(m.action==='connect')replaceProfile=false;
  host=m.origin||'';connected=!!m.connected;enabled=!!m.enabled;
  if(!connected&&!root.hidden&&(changed||m.action==='disconnect'))configure();
  if(m.action==='chat'&&outbox){
   if(m.ok)outbox=null;else outbox.error=m.error||'回复未确认，请重试。';
   pendingMessage();
  }
  if(m.ok&&m.data&&connected){
   lastSync=Date.now();online=true;
   if(m.action==='sync')banner.hidden=true;
   const prior=snapshot;snapshot=m.data;
   const latest=list(snapshot.messages).slice(-1)[0];
   if(latest&&latest.proactive&&(root.hidden||talk.hidden)&&(!prior||!list(prior.messages).some(a=>a.id===latest.id)))unread=true;
   if(!prior||m.action==='chat'||JSON.stringify(prior.messages)!==JSON.stringify(snapshot.messages))messages();
   timeline();diary();approvals();if(follow&&!talk.hidden)end();
  }else if(!m.ok&&m.action==='sync'){
   online=false;lastSync=Date.now();if(!snapshot)messages();
  }
  if(m.ok&&connected&&!root.hidden&&(m.action==='connect'||m.action==='status'&&changed))show('Talk');
  if(!quiet&&m.action!=='status'&&m.action!=='chat'){
   const msg=m.ok?(m.notice||m.data&&m.data.notice||''):(m.error||'操作未完成，请重试。');
   if(!root.hidden)notice(msg,!m.ok);
  }
  if(m.action==='connect'&&m.ok)token.value='';
  if(m.action==='chat'&&!m.ok&&page!=='Talk')toast('消息未确认，请返回对话查看');
  update();
 }
 return {back,receive:onMessage,enter};
})();
})();
