(() => {
  'use strict';
  const $ = selector => document.querySelector(selector);
  const page = $('#page'), dialog = $('#modal'), body = $('#modal-body');
  const icons = {
    home: 'M3 3h7v7H3zM14 3h7v7h-7zM3 14h7v7H3zM14 14h7v7h-7z',
    sliders: 'M3 6h3m6 0h9M3 18h9m6 0h3M3 12h12m6 0h0M6 6a3 3 0 1 0 6 0a3 3 0 1 0-6 0M12 18a3 3 0 1 0 6 0a3 3 0 1 0-6 0M15 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0',
    records: 'M5 4q0-1 2-1h13v18H7a2 2 0 0 1-2-2zM5 18h15M9 8h7M9 12h5',
    clock: 'M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M12 7v5l3.5 2',
    guard: 'M12 2 4 5v6q0 7 8 11 8-4 8-11V5zM8.5 12l2.5 2.5 4.5-5',
    person: 'M8 8a4 4 0 1 0 8 0a4 4 0 1 0-8 0M4 21v-2q0-4 5-4h6q5 0 5 4v2',
    exit: 'M11 4H4v16h7M9 12h12m-5-5 5 5-5 5',
    refresh: 'M20 9a8.5 8.5 0 0 0-15-3L3 9m0-6v6h6m-5 6a8.5 8.5 0 0 0 15 3l2-3m0 6v-6h-6',
    play: 'M7 4v16l13-8z',
    right: 'm9 5 7 7-7 7',
    eye: 'M2 12q10-15 20 0-10 15-20 0M9 12a3 3 0 1 0 6 0a3 3 0 1 0-6 0',
    hidden: 'M2 12q3-5 6-6m4-1q6 1 10 7l-4 5M2 12q6 9 13 6M3 3l18 18',
    close: 'M6 6l12 12M6 18 18 6',
    mood: 'M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0M9 9h.1m5.9 0h.1M8.5 14q3.5 4 7 0',
    heart: 'M12 20 4.6 13C-2 6.7 6.8-.4 12 6.7 17.2-.4 26 6.7 19.4 13Z',
    star: 'm12 3 2.9 5.7 6.4 1-4.6 4.5 1.1 6.4-5.8-3-5.8 3 1.1-6.4-4.6-4.5 6.4-1Z',
    chat: 'M20.5 11.5a8.5 8.5 0 0 1-12.6 7.4L3 20.5l1.5-4.9A8.5 8.5 0 1 1 20.5 11.5ZM8 11.5h.1M12 11.5h.1M16 11.5h.1',
    layers: 'm12 3 10 5-10 5L2 8Zm-10 9 10 5 10-5M2 16l10 5 10-5',
    moon: 'M21 13A9 9 0 1 1 11 3a7 7 0 0 0 10 10ZM17 2v6m-3-3h6',
    plus: 'M4 12h16M12 4v16',
    pulse: 'M2 12h5l3-8 4 16 3-8h5',
    lock: 'M5 10h14v11H5zM8 10V7a4 4 0 0 1 8 0v3m-4 4v3'
  };
  const names = {curiosity:'好奇', knowledge:'求知', social:'社交', creation:'创作', achievement:'成就',
    beauty:'审美', reflection:'自省', bond:'关系', autonomy:'自主', rest:'休息'};
  const groups = {activities:'行动记录', memories:'长期记忆', thoughts:'未完成的愿望', thoughtLog:'今日思考日志',
    diary:'私人日记', dreams:'梦境', traits:'人格演变', messages:'对话消息', requests:'手机申请'};
  const categories = {user:'用户', self:'自我', world:'世界', shared:'共同经历', episode:'事件'};
  const impressionTypes = {care:['相处方式','chat'],preference:['喜好与习惯','mood'],concern:['在意的事','heart'],
    boundary:['相处边界','guard'],moment:['共同回忆','star']};
  const impressionKinds = {inferred:['初步印象','warn'],stated:['亲口说过','violet'],manual:['你已确认','good']};
  const layerTypes = {
    working:['即时','chat','最近 12 条消息，最新的在前。删除这里的消息也会删除聊天原文。'],
    short:['短期','clock','最近几天的片段，保留 3 天。'],
    long:['长期','records','长期保留的经历和知识。打开一条记忆，可以将它设为核心。'],
    core:['核心','star','最多保护 40 条，其中自动选出的最多 12 条。移出后回到长期记忆。'],
    identity:['自我与关系','heart','汇集性格变化、对你的印象与相处经历，同一条也可能出现在其他层。']
  };
  const states = {pending:'待审批', approved:'已批准', denied:'已拒绝', rejected:'已拒绝', expired:'已过期',
    done:'已完成', executed:'已执行', revoked:'已撤销', failed:'失败', consumed:'已使用'};
  const tabs = {home:['运行总览','总览','home'], profile:['性格与动机','设定','sliders'],
    desk:['记忆工作台','记忆','layers'],records:['记忆与记录','记录','records'], schedule:['自动调度','调度','clock'], safety:['安全控制','安全','guard']};
  const deskView={group:'window',query:'',index:0,status:'all'};
  function pickDesk(group) {Object.assign(deskView,{group,query:'',index:0,status:'all'})}
  let state = null, token = '', controller = null, active = 'home', dirty = false, section = 'drives',
      group = 'activities', filter = '', index = 0, recordView = 'list', toastTimer;
  const layerView={id:'long',query:'',index:0};
  function selectLayer(id) {
    layerView.id=id;
    layerView.query='';
    layerView.index=0;
  }
  const el = (tag, cls, text) => {
    const element = document.createElement(tag);
    if (cls) element.className = cls;
    if (text != null) element.textContent = text;
    return element;
  };
  const add = (parent, tag, cls, text) => {
    const child = el(tag, cls, text);
    parent.append(child);
    return child;
  };
  function svgNode(name, attrs) {
    const node = document.createElementNS('http://www.w3.org/2000/svg',name);
    Object.entries(attrs).forEach(([key,value]) => node.setAttribute(key,value));
    return node;
  }
  function icon(type) {
    const node = svgNode('svg',{viewBox:'0 0 24 24',class:'icon','aria-hidden':true});
    node.append(svgNode('path',{d:icons[type]}));
    return node;
  }
  function button(parent, cls, text, action, glyph) {
    const b = add(parent,'button',cls,text);
    b.type = 'button';
    if (glyph) b.prepend(icon(glyph));
    b.onclick = action;
    return b;
  }
  function card(parent, name, link, action) {
    const node = add(parent,'section','card');
    const header = add(node,'div','card-title');
    add(header,'h2','',name);
    if (link) button(header,'plain',link,action).append(icon('right'));
    return node;
  }
  const badge = (parent,text,cls='') => add(parent,'span','badge '+cls,text);
  const currency = n => Number(n).toLocaleString('zh-CN',{style:'currency',currency:'CNY',maximumFractionDigits:2});
  const pad = n => String(n).padStart(2,'0');
  function at(ms,full=false) {
    if (!ms) return '—';
    const d = new Date(ms);
    return (full ? d.getFullYear() + '/' : '') + pad(d.getMonth()+1)+'/'+pad(d.getDate())+' '+pad(d.getHours())+':'+pad(d.getMinutes());
  }
  function toast(text) {
    const node=$('#toast');
    node.textContent = text;
    node.hidden = !text;
    clearTimeout(toastTimer);
    toastTimer=setTimeout(()=>{node.hidden=true},3800);
  }
  function close() {
    dialog.close();
    dialog.classList.remove('desk-dialog');
    body.replaceChildren();
    $('#modal-title').textContent='';
    $('.modal-actions').replaceChildren();
  }
  function openModal(title, label, fn, danger=false) {
    if (dialog.open) close();
    $('#modal-title').textContent = title;
    const actions=$('.modal-actions');
    button(actions,'btn',fn?'取消':'关闭',close);
    const confirm=fn && button(actions,'btn '+(danger?'danger':'primary'),label,fn);
    dialog.showModal();
    return confirm;
  }
  function ask(title,text,label,fn,danger=false) {
    openModal(title,label,()=>{close();fn()},danger);
    add(body,'p','',text);
  }
  function leaving(fn) {
    if (controller) return;
    if (dirty) ask('放弃未保存的修改？','继续操作会丢弃本页的修改。','放弃修改',()=>{dirty=false;fn()},true);
    else fn();
  }
  function logout(message='') {
    pickDesk('window');
    if (controller) controller.abort();
    controller=null;
    state=null;
    token='';
    dirty=false;
    group='activities'; section='drives'; filter=''; index=0; active='home'; recordView='list'; selectLayer('long');
    close();
    toast('');
    page.replaceChildren();
    $('#subtitle').textContent='';
    $('#warning').textContent='';
    $('#token').value='';
    peek(false);
    $('#app').hidden=true;
    $('#login').hidden=false;
    $('#auth-error').hidden=!message;
    $('#auth-error').textContent=message;
    $('#enter').disabled=false;
    $('#enter').textContent='进入管理台';
    $('#app').classList.remove('waiting');
    page.inert=false;
  }
  async function post(command,success,onError=toast,after=null) {
    if (controller) return;
    const login=!state, current=new AbortController();
    controller=current;
    const timer=setTimeout(()=>current.abort(),command.op==='wake'?190000:30000);
    if (login) {
      $('#enter').disabled=true;
      $('#enter').textContent='正在验证…';
      $('#auth-error').hidden=true;
    } else {
      $('#app').classList.add('waiting');
      page.inert=true;
      if (command.op==='wake') toast('已请求运行，请稍候…');
    }
    try {
      const response=await fetch('/api',{method:'POST',credentials:'omit',cache:'no-store',redirect:'error',
        headers:{'Content-Type':'application/json',Authorization:'Bearer '+token},
        body:JSON.stringify(command),signal:current.signal});
      const data=await response.json();
      if (controller!==current) return;
      if (!response.ok || !data.ok) {
        const msg=String(data.error||'操作未完成，请重试。').slice(0,240);
        if (login || response.status===401) logout(msg);
        else onError(msg);
        return;
      }
      if (!data.settings || !data.drives || !data.usage) throw new Error();
      if (command.op==='pause' && command.paused && dirty && active!=='safety') {
        state.settings.paused=true;
        $('#halt').disabled=true;
        $('#warning').textContent='已全局暂停。可在安全控制中恢复。';
        $('#warning').hidden=false;
        toast('已暂停运行，未保存的修改仍保留在本页。');
        return;
      }
      state=data;
      if (after) after();
      dirty=false;
      $('#login').hidden=true;
      $('#app').hidden=false;
      if (command.op==='reset') {active='home'; group='activities'; filter=''; index=0; recordView='list'; selectLayer('long')}
      render();
      if (login || command.op==='reset') window.scrollTo(0,0);
      if (data.notice||success) toast(data.notice||success);
    } catch (_) {
      if (controller!==current) return;
      const msg=current.signal.aborted?'请求超时，请刷新核对结果。':'无法连接管理服务，请检查服务器和网络。';
      if (login) logout(msg); else onError(msg);
    } finally {
      clearTimeout(timer);
      if (current===controller) {
        controller=null;
        $('#app').classList.remove('waiting');
        page.inert=false;
        $('#enter').disabled=false;
        $('#enter').textContent='进入管理台';
      }
    }
  }
  function go(view, sub) {
    if (active===view && !sub) return;
    leaving(()=>{
      active=view;
      if (view==='desk' && sub) pickDesk(sub);
      if (view==='records' && sub) {
        if (['list','layers','impressions'].includes(sub)) recordView=sub;
        else {recordView='list';group=sub;filter='';index=0}
      }
      if (view==='profile' && sub) section=sub;
      render();
      window.scrollTo(0,0);
      $('#title').focus({preventScroll:true});
    });
  }
  function render() {
    const p=state.settings;
    $('#title').textContent=tabs[active][0];
    $('#subtitle').textContent=({
      home:'更新于 '+at(Date.now()),profile:'自由设定，随时调整',records:'查看不会改变已读状态',
      desk:'整理近期对话，跟进她手上的事',schedule:'按服务器时区运行',safety:'权限、暂停与数据管理'
    })[active];
    document.querySelectorAll('nav button').forEach(b=>{
      if (b.dataset.view===active) b.setAttribute('aria-current','page');
      else b.removeAttribute('aria-current');
    });
    $('#wake').hidden=active!=='home';
    $('#wake').disabled=p.paused || !state.modelReady || !!(state.jobs?.study && state.jobs?.activity);
    $('#halt').disabled=p.paused;
    const message=p.paused?'已全局暂停。可在安全控制中恢复。':!state.modelReady?'云端模型尚未配置，暂时无法运行。':'';
    $('#warning').hidden=!message;
    $('#warning').textContent=message;
    page.replaceChildren();
    ({home,profile,records,desk,schedule,safety})[active]();
  }
  function radar(parent) {
    const data=Object.entries(names);
    const svg=svgNode('svg',{viewBox:'0 0 370 300',class:'radar',role:'img',
      'aria-label':data.map(([k,name])=>name+' '+Math.round(state.drives[k])).join('，')});
    const point=(i,r)=>{
      const theta=i*2*Math.PI/data.length;
      return [185+Math.sin(theta)*r,150-Math.cos(theta)*r];
    };
    const polygon=r=>data.map(([k],i)=>point(i,r || Number(state.drives[k])*1.04).join(',')).join(' ');
    for (let i=5;i>0;i--) svg.append(svgNode('polygon',{class:'ring',points:polygon(i*20.8)}));
    data.forEach(([k,name],i)=>{
      const [x,y]=point(i,104);
      svg.append(svgNode('line',{class:'ray',x1:185,y1:150,x2:x,y2:y}));
      const [lx,ly]=point(i,136);
      const text=svgNode('text',{x:lx,y:ly+4,'text-anchor':'middle'});
      text.textContent=name+' ';
      const val=svgNode('tspan',{});
      val.textContent=Math.round(state.drives[k]);
      text.append(val); svg.append(text);
    });
    svg.append(svgNode('polygon',{class:'shape',points:polygon()}));
    data.forEach(([k],i)=>{
      const [cx,cy]=point(i,state.drives[k]*1.04);
      svg.append(svgNode('circle',{cx,cy,r:3.8}));
    });
    parent.append(svg);
  }
  function meter(parent,label,value,max,cls,desc) {
    const area=add(parent,'div','meter '+(value>=max && max?'warn':cls));
    const top=add(area,'div','row');
    add(top,'span','',label);
    add(top,'b','',desc||value+' / '+max);
    const bar=add(area,'progress');
    bar.max=Math.max(1,max); bar.value=value;
    bar.setAttribute('aria-label',label);
  }
  function home() {
    const p=state.settings,u=state.usage;
    const head=add(page,'div','card summary');
    const main=add(head,'div'), strip=add(main,'div','strap');
    add(strip,'strong','',state.name||'Lunacia');
    const status=p.paused?'已暂停':!state.modelReady?'待配置':p.auto?'自动运行':'手动运行';
    badge(strip,state.busy && !p.paused?'正在处理':status,p.paused?'warn':state.busy || p.auto && state.modelReady?'good':'violet');
    add(main,'h2','',state.activity||'等待交流');
    add(main,'p','',u.model||'未连接模型');
    const lanes=Object.values(state.jobs||{});
    if(lanes.length>1) add(main,'p','',lanes.join(' · '));
    function metric(glyph,label,value,note) {
      const block=add(head,'div');
      add(block,'small','',label).prepend(icon(glyph));
      add(block,'h2','',value);
      add(block,'p','',note);
    }
    metric('mood','当前心情',state.mood||'—',(state.memories||[]).length+' 条长期记忆 · '+(state.pendingTurns||0)+' 轮待整理');
    metric('clock','下次运行',state.next?at(state.next):'未安排',p.minGap+'–'+p.maxGap+' 分钟间隔');
    const grid=add(page,'div','grid home-grid');
    radar(card(grid,'动机分布','调整动机',()=>go('profile','drives')));
    const budget=card(grid,'用量与预算','调整预算',()=>go('schedule'));
    budget.classList.add('budget');
    const bill=add(budget,'div','bill');
    const total=Number(u.cost)+Number(p.baseCost);
    const cost=add(bill,'div','row');
    add(cost,'b','',currency(total)); add(cost,'span','muted',' / '+currency(p.monthly));
    meter(bill,'本月估算',total,p.monthly,'',Math.round(total/p.monthly*100)+'%');
    meter(bill,'今日自主调用',u.todayCalls,p.dailyCalls,'teal');
    meter(bill,'今日主动消息',u.todayMessages,p.dailyMessages,'gold');
    add(budget,'small','','含 API 估算 '+currency(u.cost)+' 和固定开销 '+currency(p.baseCost)+'，实际费用以服务商账单为准。');
    const focus=card(page,'兴趣与经历','编辑公开兴趣',()=>go('profile','settings'));
    add(focus,'p','muted','近 14 天内有新经历的主题会逐渐积累分数。刚接触过的主题先放一放。只有你填写的公开兴趣可以用于云端网页搜索。');
    if (state.memoryNotice) add(focus,'p','notice',state.memoryNotice);
    if (state.writingUntil) add(focus,'p','notice','相似创作暂缓至 '+at(state.writingUntil)+'。有了新素材可以提前继续。');
    const topics=add(focus,'div','topic-list');
    if(!state.topics?.length) add(focus,'p','muted','还没有兴趣记录。阅读和创作可以逐渐形成新的兴趣。');
    for (const topic of (state.topics||[]).slice(0,6)) {
      const item=add(topics,'div','topic-item');
      const meta=add(item,'div','strap');
      badge(meta,topic.public?'公开':'自主形成',topic.public?'good':'violet');
      add(meta,'strong','',topic.name);
      const from=topic.source==='phone'?'手机探索':state.eventNames[topic.source];
      add(item,'small','muted',[topic.score+' 分',topic.count+' 次经历',from||'起始兴趣',
          topic.cooling?'稍后再聊':''].filter(Boolean).join(' · '));
    }
    if (Array.isArray(state.impressions)) {
      const link=button(page,'card impression-link','',()=>go('records','impressions'));
      link.id='impressions-link';
      add(link,'span','impression-heart').append(icon('heart'));
      const info=add(link,'span');
      add(info,'strong','','对你的印象');
      const tentative=state.impressions.filter(r=>r.kind==='inferred').length;
      add(info,'small','',!p.remember?'长期记忆已关闭，仍可查看和修改。':
        tentative?'有 '+tentative+' 条初步印象，看看我有没有理解错。':'从你喜欢的相处方式，到我们一起经历的小事。');
      add(link,'span','strap',state.impressions.length+' 条').append(icon('right'));
    }
    if (state.screen?.status==='running' && state.screen.scope) {
      const running=state.screen, scope=running.scope;
      const device=card(page,scope.mode==='explore'?'手机 · 自由探索':'手机 · 指定任务');
      add(device,'p','muted',running.goal);
      add(device,'p','',scope.apps.join('、')+' · '+running.round+'/'+running.maxRounds+' 轮 · 至 '+
          at(running.startedAt+running.maxDurationMs)+(scope.audio?' · 允许媒体声音':' · 仅画面'));
    }
    const thoughts=card(page,'近期思路','今日思考日志',()=>go('records','thoughtLog'));
    add(thoughts,'p','muted','最多保留最近 3 条简短思路供后续对话和行动参考。仅管理员可见。');
    if (!state.workingThoughts?.length) empty(thoughts,'暂无近期思路');
    for (const item of state.workingThoughts||[]) {
      const entry=add(thoughts,'div','sim-log');
      const meta=add(entry,'div','strap');
      badge(meta,state.eventNames[item.kind]||item.kind,'violet');
      add(meta,'small','',at(item.at));
      add(entry,'p','',item.thought);
    }
    const recent=card(page,'最近行动','全部记录',()=>go('records','activities'));
    const list=state.activities||[];
    if (!list.length) empty(recent,'暂无行动记录');
    for (const record of list.slice(0,4)) row(recent,'activities',record);
  }
  function editor(op='settings') {
    const form=add(page,'form','stack'), old=state[op];
    form.autocomplete='off';
    const saveBar=el('div','actions');
    const label=add(saveBar,'small','','未修改');
    const cancel=button(saveBar,'btn','撤销',()=>{dirty=false;render()});
    const save=button(saveBar,'btn primary','保存修改');
    save.type='submit';
    cancel.disabled=save.disabled=true;
    function patch() {
      const next={};
      for (const field of form.elements) {
        if (!field.name || field.disabled) continue;
        const type=field.type;
        const value=type==='checkbox'?field.checked:type==='number'||type==='range'?Number(field.value):field.value;
        const original=old[field.name];
        if (value!==original) next[field.name]=value;
      }
      return next;
    }
    form.oninput=()=>{
      const count=Object.keys(patch()).length;
      dirty=count>0;
      cancel.disabled=save.disabled=!dirty;
      label.textContent=dirty?count+' 项未保存':'未修改';
    };
    form.onsubmit=e=>{
      e.preventDefault();
      if (!dirty) return;
      const delta=patch(), combined={...old,...delta};
      if (op==='settings') {
        if (combined.minGap>combined.maxGap) return toast('最长间隔不能小于最短间隔。');
        if (combined.monthly<=combined.baseCost) return toast('固定开销应低于每月预算。');
      }
      post({op,patch:delta},'修改已保存');
    };
    return {form,finish:()=>form.append(saveBar)};
  }
  function field(parent,key,caption,kind='text',min,max,help) {
    const label=add(parent,'label',kind==='textarea'?'full':'',caption);
    const input=add(label,kind==='textarea'?'textarea':'input');
    input.name=key; input.value=state.settings[key];
    if (kind!=='textarea') input.type=kind;
    if (kind==='number') {
      input.min=min;input.max=max; input.required=true; input.step=1;
    } else {
      input.maxLength=500; input.placeholder='可留空';
    }
    if (help) add(label,'small','',help);
    return input;
  }
  function toggle(parent,key,title,desc) {
    const label=add(parent,'label','switch'), text=add(label,'span','',title);
    add(text,'small','',desc);
    const box=add(label,'input');
    box.type='checkbox';box.setAttribute('role','switch');box.name=key;box.checked=state.settings[key];
    return box;
  }
  function forecast(parent) {
    if(!state.targets||!state.effects||!state.half)return;
    const section=card(parent,'动机推演');
    add(section,'p','muted','这里用默认值推演静置和活动的影响。实际运行时，模型可以为每项动机指定增减幅度，单次最多 25 点。');
    const inputs=add(section,'div','sim-controls');
    const eventBox=add(inputs,'label','','活动');
    const event=add(eventBox,'select');
    for(const k of Object.keys(state.effects)) {
      const opt=add(event,'option','',state.eventNames[k]);
      opt.value=k;
    }
    event.value='read';
    const hoursBox=add(inputs,'label'),cap=add(hoursBox,'span'),hours=add(hoursBox,'input');
    hours.type='range';hours.min=0;hours.max=24;hours.step=1;hours.value=9;
    const list=add(section,'div','sim-list');
    function refresh(){
      cap.textContent='静置 '+hours.value+' 小时';
      list.replaceChildren();
      for(const [k,change] of Object.entries(state.effects[event.value])){
        const base=Math.max(0,Math.min(100,state.targets[k]+(state.inclination[k]||0)));
        const before=base+(state.drives[k]-base)*2**(-hours.value/state.half[k]);
        const after=Math.max(0,Math.min(100,before+change));
        const line=add(list,'div','row');
        add(line,'b','',names[k]);
        add(line,'span','muted',state.drives[k].toFixed(1)+' → '+before.toFixed(1));
        add(line,'b','sim-num',(change>0?'+':'')+change+' → '+after.toFixed(1));
      }
    }
    hours.oninput=event.onchange=refresh;refresh();
    add(section,'small','','从左到右为当前值、静置后的值、活动增减和结果。推演只在本地计算，所有动机限制在 0 至 100。');
    if(state.driveLog && state.driveLog.length){
      const hist=card(parent,'最近的实际变化');
      for(const record of state.driveLog.slice(0,6)){
        const line=add(hist,'div','sim-log');
        add(line,'b','',record.label+' · '+at(record.at));
        add(line,'div','muted',Object.entries(record.changes).map(([k,v])=>names[k]+' '+v[0]+' → '+v[1]).join('　')||'动机值未变化');
        if (record.reason) add(line,'p','','变化原因 · '+record.reason);
      }
    }
  }
  function profile() {
    const bar=add(page,'div','tabs');
    for (const [key,title] of [['drives','动机调节'],['settings','性格设置']]) {
      const b=button(bar,'',title,()=>{if (key!==section) go('profile',key)});
      if (key===section) b.setAttribute('aria-current','page');
    }
    const {form,finish}=editor(section);
    if (section==='drives') {
      const sliders=card(form,'当前动机');
      add(sliders,'p','muted','将数值调到 0 至 100 之间。数值越高，相关行动越有可能被选中。动机会随时间和行动继续变化。');
      const fields=add(sliders,'div','sliders');
      for (const [key,name] of Object.entries(names)) {
        const box=add(fields,'label');
        const head=add(box,'span','row',name);
        const val=add(head,'output','',state.drives[key]);
        const slider=add(box,'input');
        slider.type='range';slider.name=key;slider.min=0;slider.max=100;slider.step=0.1;slider.value=state.drives[key];
        slider.setAttribute('aria-label',name);
        slider.oninput=()=>{val.value=slider.value};
      }
    } else {
      const profile=card(form,'基本资料');
      add(profile,'p','muted','所有项目都可以留空，每项最多 500 字。');
      const fields=add(profile,'div','fields');
      field(fields,'name','名字'); field(fields,'gender','性别'); field(fields,'age','年龄'); field(fields,'relationship','与你的关系');
      const more=add(card(form,'性格与偏好'),'div','fields');
      for (const [key,title] of Object.entries({personality:'性格',style:'说话风格',values:'价值观',goals:'愿望与目标',background:'背景经历'}))
        field(more,key,title,'textarea');
      field(more,'interests','公开兴趣','textarea',null,null,'启用联网搜索后，这里的兴趣会用于生成检索词，请勿填写隐私信息。');
    }
    finish();
    if (section==='drives') forecast(page);
  }
  function schedule() {
    const {form,finish}=editor();
    const grid=add(form,'div','grid');
    const plan=card(grid,'运行节奏');
    toggle(plan,'auto','自动运行','根据当前动机在设定的间隔内安排下一次行动。');
    const gap=add(plan,'div','fields');
    field(gap,'minGap','最短间隔（分钟）','number',10,240,'10 至 240 分钟');
    field(gap,'maxGap','最长间隔（分钟）','number',10,720,'10 至 720 分钟');
    const night=card(grid,'免打扰时段');
    add(night,'p','muted','采用 24 小时制。起止相同表示不设免打扰时段。');
    const hours=add(night,'div','fields');
    field(hours,'quietStart','开始时间（时）','number',0,23);
    field(hours,'quietEnd','结束时间（时）','number',0,23);
    toggle(night,'dream','生成梦境','夜间可以基于已有记录生成梦境，可能产生模型费用。');
    if (state.continuity) {
      const memory=card(form,'短期记忆','查看摘要',()=>go('desk','window'));
      const controls=add(memory,'div','fields');
      field(controls,'summaryTurns','每份摘要的对话轮数','number',3,10,'3 至 10 轮，每轮包含一问一答。');
      field(controls,'summaryIdle','空闲多久后整理（小时）','number',1,24,'1 至 24 小时，未满一批也会整理。');
      field(controls,'summaryWindow','窗口内的详细摘要数','number',1,5,'1 至 5 份，超出后压缩最早的一份。');
      field(controls,'recentLimit','近期记忆容量','number',5,40,'5 至 40 条，优先保留已置顶的内容。');
      add(memory,'p','notice','调低容量会立即压缩或移出超出上限的旧条目。摘要整理使用自主调用额度。');
    }
    const budget=card(form,'预算与限额');
    const fields=add(budget,'div','fields');
    field(fields,'monthly','每月预算（元）','number',1,10000,'总预算包含固定开销。');
    field(fields,'baseCost','固定开销（元）','number',0,10000,'预留服务器等每月固定成本。');
    field(fields,'dailyCalls','每日自主调用上限','number',1,200,'1 至 200 次');
    field(fields,'dailyMessages','每日主动消息上限','number',0,10,'0 至 10 条，设为 0 即停发。她主动联系时逐条计数。回复你的消息和操作请求不占此额度。');
    if ('messageParts' in state.settings)
      field(fields,'messageParts','每组消息条数上限','number',1,12,'1 至 12 条，含第一条。她决定分几条发，每条间隔 2 至 20 秒。');
    if ('laterChecks' in state.settings)
      field(fields,'laterChecks','稍后再想的次数上限','number',0,5,'每次对话或结果可再想 0 至 5 次，设为 0 即关闭。她可以在 30 分钟内选择隔几分钟再想，每次消耗一次自主调用额度。');
    add(budget,'p','notice','系统按估算费用执行预算限制。服务商实际扣费可能不同，建议同时在服务商处设置消费限额。');
    finish();
  }
  function safety() {
    const paused=state.settings.paused;
    const top=add(page,'section','card controls');
    add(top,'h2','',paused?'当前已暂停':'全局暂停');
    add(top,'p','',paused?'恢复后仍按原有的权限、调度和预算运行。':'暂停后停止发起新的模型调用。已发往服务商的请求仍可能计费。');
    button(top,'btn '+(paused?'primary':'danger'),paused?'恢复运行':'暂停运行',()=>{
      const send=()=>post({op:'pause',paused:!paused},paused?'已恢复运行':'已暂停运行');
      if (paused) leaving(()=>ask('恢复运行？','自动调度已开启时，恢复后可能继续调用模型并产生费用。','恢复运行',send));
      else send();
    });
    const {form,finish}=editor();
    const auth=card(form,'行动权限');
    toggle(auth,'remember','整理长期记忆',state.memoryLayers?
      '关闭会清空 72 小时片段和待整理队列。摘要、工作记忆、持续关注和既有长期记录仍可管理，关闭期间不参与记忆检索或关注问候。':
      '允许从对话、自主活动和看屏经历中提取长期记忆。关闭后不再使用对你的印象，仍可查看和修改。');
    toggle(auth,'read','阅读书籍','允许阅读已导入云端的书籍，相关片段会发送给模型。');
    toggle(auth,'web','联网搜索',state.searchReady?'根据公开兴趣联网搜索（Gemini 默认走原生 Google 搜索，切换其他模型自动切换免费搜索或 Tavily）。':'尚未配置搜索服务。').disabled=!state.searchReady && !state.settings.web;
    toggle(auth,'contact','主动发消息','允许主动联系手机端，仍受每日条数和免打扰时段限制。');
    if ('afterResult' in state.settings) toggle(auth,'afterResult','拿到结果后接着聊','拿到操作结果或完成活动后，她可以分几条聊、稍后再想，或保持安静。每次判断都消耗自主调用额度。她自己发起的活动还需开启自动运行和主动发消息。免打扰时不补发。关闭此项不影响普通聊天。');
    toggle(auth,'phone','申请手机操作','她可自行决定申请、拒绝或推迟。手电筒、相机等原生操作逐次确认。分享照片或语音转写需再次确认，内容会发给模型。屏幕操控单独选择应用和时限，请避开敏感页面。');
    add(auth,'p','muted',state.features?.audio?'已配置 Gemini 视听模型。应用内声音须在手机端单独授权。':'默认使用聊天模型分析画面，需支持图片。尚未配置应用声音。');
    finish();
    const grid=add(page,'div','grid');
    const book=add(grid,'section','card controls');
    add(book,'h2','','已导入的书');
    if (state.book) {
      add(book,'p','',state.book.name+' · 已读 '+Math.round(state.book.progress)+'%');
      button(book,'btn danger','移除书籍',()=>leaving(()=>ask('移除当前书籍？','书籍和阅读进度将从云端移除。','确认移除',()=>post({op:'remove_book'},'书籍已移除'),true)));
    } else add(book,'p','','暂无书籍，可从手机端导入。');
    const wipe=add(grid,'section','card controls warn-card');
    add(wipe,'h2','','清除全部个人数据');
    add(wipe,'p','','删除全部云端记录（含每日思考日志）、书籍和个人设置。此操作无法撤销。');
    button(wipe,'btn danger','清除全部数据',()=>leaving(()=>{
      const confirm=openModal('确认清除全部数据？','永久清除',()=>{
        if (input.value!=='RESET') return;
        close();post({op:'reset',confirm:'RESET'},'个人数据已清除');
      },true);
      confirm.disabled=true;
      add(body,'p','','所有云端个人记录、思考日志、书籍和设置都会被清除，无法恢复。本期用量将保留至计费周期结束。');
      const input=add(add(body,'label','','输入 RESET 以确认'),'input');
      input.autocomplete='off'; input.oninput=()=>{confirm.disabled=input.value!=='RESET'};
    }));
  }
  function recordTitle(type,r) {
    if (type==='messages') return r.role==='user'?'用户消息':r.proactive?'主动消息':'模型回复';
    if (type==='thoughtLog') return r.summary||'思考记录';
    return r.title||r.target||groups[type];
  }
  function tag(type,r) {
    if (type==='activities') return r.kind==='phone'?'手机操作结果':state.eventNames[r.kind]||'未分类';
    if (type==='thoughtLog') return state.eventNames[r.kind]||r.kind;
    if (type==='diary') return r.shared?'已分享':'私人';
    if (type==='memories'||type==='shortTerm') return categories[r.category]||'记忆';
    if (type==='impressions') return '对你的印象';
    if (type==='requests') return states[r.status]||'手机申请';
    if (type==='messages') return r.role==='user'?'用户':r.proactive?'主动':'回复';
    return groups[type];
  }
  function row(parent,type,r) {
    const article=button(parent,'record','',()=>details(type,r));
    badge(article,tag(type,r),'violet');
    const info=add(article,'span','info');
    add(info,'strong','',recordTitle(type,r));
    add(info,'p','',(r.thought||r.text||r.reason||'').slice(0,260));
    add(article,'time','',at(r.at));
    article.append(icon('right'));
  }
  function details(type,r) {
    if (type==='thoughtLog') {
      openModal('思考记录');
      const meta=add(body,'div','strap');
      badge(meta,tag(type,r),'violet');
      add(meta,'small','',r.time ? r.time.replace('T',' ').slice(0,19)+'（服务器时间）' : at(r.at,true));
      if (r.summary) add(body,'p','muted','摘要 · '+r.summary);
      add(body,'p','detail',r.thought);
      const labels={...names,joy:'愉悦',energy:'精力'};
      for (const [label,delta] of [['动机',r.drive_delta],['情绪',r.affect_delta]]) {
        const changes=Object.entries(delta||{}).map(([k,v])=>labels[k]+' '+(v>0?'+':'')+v);
        if (changes.length) add(body,'p','',label+' · '+changes.join('　'));
      }
      if (r.drive_reason) add(body,'p','','变化原因 · '+r.drive_reason);
      return;
    }
    const title=recordTitle(type,r);
    const remove=openModal(title,'删除记录',()=>{
      const notice=type==='requests'?'删除后，尚未执行的申请会失效。':
        type==='messages'?'将永久删除这条聊天原文，并移除直接关联的记录。此操作无法撤销。':
        type==='shortTerm'?'这条短期记忆、对应的待整理片段和睡眠整理时直接转存的原话将删除。聊天原文会保留。':
        type==='memories'&&r.privateEpisode?'单独保留的原话、关联的短期记忆和待整理片段将删除。聊天原文会保留。':
        '所选记录和直接关联的记忆、愿望及人格变化将永久删除，此操作无法撤销。';
      ask('删除这条记录？',notice,'确认删除',()=>post({op:'delete',group:type,id:r.id},'记录已删除'),true);
    },true);
    const meta=add(body,'div','strap');
    badge(meta,tag(type,r),'violet');
    add(meta,'small','',at(r.at,true));
    if (type==='activities') {
      if (['associate','create','goal'].includes(r.kind))
        add(body,'p','muted','这是云端生成的文字。本轮没有读取手机屏幕或操作手机。');
      if (r.kind==='phone') add(body,'p','muted','这是当时的操作记录，当前手机画面可能已经改变。');
      if (r.interest) add(body,'p','muted','关联兴趣 · '+r.interest);
      if (r.outcome) add(body,'p','muted','执行情况 · '+({completed:'已完成',incomplete:'未确认完成',handoff:'交还本人',stopped:'已停止'}[r.outcome]||'已结束'));
      if (r.kind==='phone'&&r.outcome) {
        const signal={advancing:'进度推进',pause_control:'检测到暂停键',active_audio:'检测到媒体声音'}[r.playbackEvidence];
        add(body,'p','muted',[signal||'无播放状态证据',(r.observations||0)+' 次双帧观察',(r.audioClips||0)+' 段有效声音'].join(' · '));
      }
      if (r.kind==='web'&&r.query) add(body,'p','muted','本次搜索词 · '+r.query);
      if (r.afterState) {
        const label={pending:'等待处理',thinking:'正在考虑',queued:'还有消息待发',later:'稍后再想',sent:'已发出',silent:'这次没有补充',limited:'已到额度上限',failed:'本次未完成',cancelled:'已跳过'};
        add(body,'p','muted','拿到结果后接话 · '+(label[r.afterState]||'已结束'));
        for (const m of state.messages||[]) {
          if (m.resultOf===r.id || m.id===r.afterMessage) add(body,'p','detail',m.text);
        }
      }
    }
    if (type==='memories' && !state.memoryLayers) add(meta,'small','','重要度 '+r.importance);
    if (type==='shortTerm') {
      meta.classList.add('memory-meta');
      add(meta,'small','','情感强度 '+emotion(r));
      const clip=state.continuity?.clips.find(x=>x.id===r.id);
      if (clip) button($('.modal-actions'),'btn primary','编辑片段',()=>deskEditor('clips',clip));
    }
    if (type==='requests') {
      if (r.kind) add(body,'p','','类型 · '+(r.native?'手机原生工具':({screen_task:'屏幕操控',open_app:'打开应用',web_search:'搜索',alarms:'闹钟界面'}[r.kind]||r.kind)));
      if (r.mode) add(body,'p','','来源 · '+(r.initiated||r.mode==='explore'?'自主申请':'对话任务'));
      if (r.target) add(body,'p','','目标 · '+(r.native?r.title:r.target));
      if (r.reason && r.text!==r.reason) add(body,'p','','理由 · '+r.reason);
      if (r.rejectReason) add(body,'p','','拒绝理由 · '+r.rejectReason);
      if (r.result) add(body,'p','detail','执行结果：\n'+r.result);
      add(body,'p','notice','审批仅可在手机上完成。删除会收回本次授权，手机下一次核对时停止。');
    }
    if (r.text) add(body,'p','detail',r.text);
    if (type==='memories' && state.memoryLayers) {
      meta.classList.add('memory-meta');
      if (r.core) badge(meta,coreSource(r),'warn');
      const stats=add(body,'dl','memory-stats');
      for (const [label,value] of [['重要度',r.importance??'—'],['情感强度',emotion(r)],['有效回忆',(r.recalls||0)+' 次']]) {
        const field=add(stats,'div');
        add(field,'dt','',label); add(field,'dd','',value);
      }
      const recent=add(stats,'div','last-recall');
      add(recent,'dt','','最近回忆');add(recent,'dd','',r.lastRecall?at(r.lastRecall,true):'尚未回忆');
      if (r.core) add(body,'p','muted impression-hint','移出核心后，这条记忆仍会保留在长期记忆里。');
      const actions=$('.modal-actions');
      actions.replaceChildren(remove);
      remove.classList.add('memory-delete');
      button(actions,r.core?'btn':'btn primary',r.core?'移出核心':'设为核心',()=>{
        close();
        post({op:'core',id:r.id,enabled:!r.core},r.core?'已移回长期记忆':'已设为核心记忆');
      },'star').id='memory-core';
    }
  }
  function emotion(r) {
    return Number.isFinite(r.emotion)?Math.round(r.emotion*100)+'%':'—';
  }
  function coreSource(r) {
    return r.coreReason==='manual'?'手动设为核心':r.coreReason==='sleep'?'睡眠整理选为核心':r.coreReason==='depth'?'深刻事件':'核心记忆';
  }
  function empty(parent,text) {
    const box=add(parent,'div','empty');
    box.append(icon('records'),el('span','',text));
  }
  function memory() {
    const confirm=openModal('添加长期记忆','保存记忆',()=>{
      if (!text.value.trim()) return;
      const cmd={op:'remember',category:category.value,text:text.value.trim()};
      close();
      if (recordView==='layers') selectLayer('long');
      else {group='memories';filter='';index=0}
      post(cmd,'记忆已添加');
    });
    confirm.disabled=true;
    const category=add(add(body,'label','','分类'),'select');
    Object.entries(categories).forEach(([id,name])=>category.add(new Option(name,id)));
    const text=add(add(body,'label','','记忆内容'),'textarea');
    text.maxLength=420; text.rows=5; text.placeholder='写下希望保留的内容，最多 420 字。';
    text.oninput=()=>{confirm.disabled=!text.value.trim()};
  }
  function impressionMeta(parent,r) {
    const meta=add(parent,'span','impression-meta');
    const [type,glyph]=impressionTypes[r.category]||['其他','heart'];
    add(meta,'span','strap',type).prepend(icon(glyph));
    badge(meta,...(impressionKinds[r.kind]||impressionKinds.inferred));
  }
  function saveImpression(r) {
    const cmd={op:'impression',category:r.category,title:r.title.trim(),text:r.text.trim()};
    if (r.id) cmd.id=r.id;
    close();
    post(cmd,'已保存为你确认的印象',message=>editImpression({...cmd,kind:r.kind},message));
  }
  function editImpression(r={},error='') {
    const confirm=openModal(r.id?'修改印象':'添加印象','确认并保存',()=>{
      saveImpression({id:r.id,kind:r.kind,category:category.value,title:title.value,text:text.value.replace(/[\r\n\t]+/g,' ')});
    });
    if (error) add(body,'p','notice',error).setAttribute('role','alert');
    if (!r.id && state.impressions.length>=24) add(body,'p','notice','已达 24 条上限。添加后会替换一条未确认的印象。');
    const category=add(add(body,'label','','分类'),'select');
    category.name='category';
    for (const [id,[label]] of Object.entries(impressionTypes)) category.add(new Option(label,id));
    category.value=r.category||'care';
    function entry(name,label,limit,example) {
      const box=add(body,'label');
      const count=add(add(box,'span','row',label),'small');
      const field=add(box,name==='text'?'textarea':'input');
      field.name=name; field.value=r[name]||''; field.placeholder=example;
      field.autocomplete='off'; field.required=true;
      if (name==='text') field.rows=3;
      field.oninput=()=>{
        const length=Array.from(field.value.trim()).length;
        count.textContent=length+' / '+limit+' 字';
        count.classList.toggle('over-limit',length>limit);
        field.setCustomValidity(length>limit?'请缩短到 '+limit+' 字以内。':length?'':'请填写'+label+'。');
        confirm.disabled=!title.validity.valid||!text.validity.valid;
      };
      return field;
    }
    const title=entry('title','标题',24,'例如，心情不好时');
    const text=entry('text','内容',120,'例如，我希望你先听我说完，再问我要不要一起想办法。');
    title.oninput(); text.oninput();
    add(body,'p','muted impression-hint',r.id && r.kind!=='manual'?
      '保存后由你管理这条印象，原话摘录和依据次数会清除。':'保存后标为「你已确认」，由你管理。');
    if (!error) title.focus({preventScroll:true});
  }
  function impressionDetails(r) {
    openModal(r.title);
    impressionMeta(body,r);
    add(body,'p','detail',r.text);
    const source=add(body,'div','impression-source');
    const manual=r.kind==='manual';
    add(source,'small','',[
      (manual?'确认时间 ':'原话时间 ')+at(r.at,true)+'（本地时间）',
      !manual && r.count>0 ? '聊天依据 '+r.count+' 次' : ''
    ].filter(Boolean).join(' · '));
    if (!manual && r.quote) {
      add(source,'strong','','你的原话');
      add(source,'blockquote','','“'+r.quote+'”');
    }
    add(body,'p','muted impression-hint',manual?'这条印象由你确认和管理。':
      (r.kind==='stated'?'上面的内容由模型根据你的明确表达整理。':'这只是从聊天中推测的印象，可能理解错了。')+
      '确认后由你管理，原话摘录和依据次数会清除。');
    const actions=$('.modal-actions');
    actions.replaceChildren();
    button(actions,'plain impression-delete','删除',()=>ask('删除这条印象？','「'+r.title+'」将从印象中永久删除，无法撤销。',
      '确认删除',()=>post({op:'delete',group:'impressions',id:r.id},'印象已删除'),true));
    button(actions,manual?'btn primary':'btn','修改',()=>editImpression(r));
    if (!manual) button(actions,'btn primary','确认无误',()=>saveImpression(r));
  }
  function impressions() {
    const items=state.impressions;
    const head=add(page,'div','card impression-head');
    const lead=add(head,'div');
    add(lead,'h2','','和你相处的点滴');
    add(lead,'p','muted','「亲口说过」是对你原话的整理。「初步印象」是从聊天里猜的，可能会理解错。');
    const create=button(head,'btn primary','添加印象',()=>editImpression(),'plus');
    create.id='impression-add';
    if (items.length>=24 && items.every(r=>r.kind==='manual')) {
      create.disabled=true;
      add(head,'div','notice','你已确认了 24 条印象。要添加新印象，请先删除一条。');
    }
    if (!state.settings.remember) {
      const note=add(head,'div','notice','长期记忆已关闭。聊天时不会使用这些印象，你仍可查看和修改。');
      button(note,'plain','安全控制',()=>go('safety')).append(icon('right'));
    }
    if (!items.length) {
      empty(page,'还没有印象。可以先告诉我，你累的时候，希望我怎么陪你？');
      return;
    }
    const pick=add(page,'div','impression-filters'), list=add(page,'div','impression-list');
    function show(type) {
      for (const b of pick.children) b.setAttribute('aria-pressed',String(b.dataset.type===type));
      list.replaceChildren();
      for (const r of items) {
        if (type && r.category!==type) continue;
        const item=button(list,'card impression-card','',()=>impressionDetails(r));
        impressionMeta(item,r);
        add(item,'strong','',r.title);
        add(item,'span','impression-text',r.text);
        if (r.kind!=='manual' && r.quote) add(item,'span','impression-quote','“'+r.quote+'”');
        const foot=add(item,'span','row impression-foot');
        add(foot,'time','',at(r.at));
        add(foot,'span','strap',r.kind!=='manual' && r.count>0?'聊天依据 '+r.count+' 次':'查看详情').append(icon('right'));
      }
    }
    button(pick,'','全部 '+items.length,()=>show('')).dataset.type='';
    for (const [id,[label]] of Object.entries(impressionTypes)) {
      if (items.some(r=>r.category===id)) button(pick,'',label,()=>show(id)).dataset.type=id;
    }
    show('');
  }
  function sleepSummary(layers) {
    const sleep=layers.lastSleep,p=state.settings;
    const card=add(page,'section','card sleep-summary');
    const head=add(card,'div','row');
    const title=add(head,'h2','strap','最近睡眠整理');
    title.prepend(icon('moon'));
    if (sleep) add(title,'time','',at(sleep.at,true));
    badge(head,layers.mode==='onnx'?'检索 · 本地向量增强':'检索 · 本地概念关联','violet');
    if (sleep) {
      const stats=add(card,'dl','sleep-stats');
      for (const [key,label] of [['reviewed','已检查'],['merged','合并重复'],['saved','转入长期'],['promoted','升为核心'],['expired','清理过期']]) {
        if (sleep[key]==null) continue;
        const pair=add(stats,'div');
        add(pair,'dt','',label);add(pair,'dd','',sleep[key]);
      }
    } else add(card,'p','muted','暂时没有整理记录。');
    const off=p.paused?'已暂停运行':!p.remember?'长期记忆已关闭':!p.auto?'自动运行已关闭':
      p.quietStart===p.quietEnd?'未设置免打扰时段':'';
    const note=add(card,'div','sleep-note');
    if (off) {
      add(note,'span','',off+'，暂不整理。');
      const safety=p.paused||!p.remember;
      button(note,'plain',safety?'安全控制':'自动调度',()=>go(safety?'safety':'schedule')).append(icon('right'));
    }
    add(note,'small','','每晚在免打扰时段整理一次，不额外调用模型。');
  }
  function layerItem(parent,{type,r}) {
    const item=button(parent,'layer-item','',()=>type==='impressions'?impressionDetails(r):details(type,r));
    item.dataset.source=type;
    const head=add(item,'span','strap');
    badge(head,tag(type,r),'violet');
    if (type==='impressions') badge(head,...(impressionKinds[r.kind]||impressionKinds.inferred));
    if (type==='memories' && r.core) badge(head,coreSource(r),'warn');
    if (type==='memories' && !r.core && r.recalls) add(head,'small','','有效回忆 '+r.recalls+' 次');
    add(head,'time','',at(r.at));
    const text=add(item,'span','layer-text');
    if (r.title && r.title!==tag(type,r) && type!=='messages') add(text,'strong','',r.title+' · ');
    text.append(document.createTextNode(r.text||''));
    item.append(icon('right'));
  }
  function pagination(parent,position,pages,choose) {
    if (pages<=1) return;
    const paging=add(parent,'div','pagination');
    const change=n=>()=>{choose(position+n);window.scrollTo(0,0)};
    button(paging,'btn','上一页',change(-1)).disabled=position===0;
    add(paging,'span','muted',(position+1)+' / '+pages);
    button(paging,'btn','下一页',change(1)).disabled=position===pages-1;
  }
  function memoryLayers() {
    const layers=state.memoryLayers;
    const byId=new Map(), collections={};
    for (const type of ['messages','shortTerm','memories','impressions','traits']) {
      for (const r of state[type]||[]) byId.set(r.id,{type,r});
    }
    sleepSummary(layers);
    const bar=add(page,'div','layer-switch');
    const panel=add(page,'section','card layer-panel');
    for (const [id,[label,glyph]] of Object.entries(layerTypes)) {
      const rows=collections[id]=(layers[id]||[]).map(key=>byId.get(key)).filter(Boolean);
      const b=button(bar,'','',()=>{
        if (layerView.id!==id) {selectLayer(id);display()}
      });
      b.dataset.layer=id;
      const name=add(b,'span','strap',label);
      if (id!=='identity') add(name,'span','','记忆');
      name.prepend(icon(glyph));
      add(b,'strong','',rows.length);
    }
    function display() {
      const {id}=layerView;
      for (const b of bar.children) b.setAttribute('aria-pressed',String(id===b.dataset.layer));
      panel.replaceChildren();
      const [label,,help]=layerTypes[id];
      const head=add(panel,'div','layer-heading');
      const intro=add(head,'div');
      add(intro,'h2','',label+(id==='identity'?'':'记忆'));
      add(intro,'p','muted',help);
      if (id==='long') button(head,'plain','添加记忆',memory,'plus').id='layer-add';
      if (id==='working' || id==='short') button(head,'plain',id==='working'?'工作记忆':'查看摘要',()=>go('desk',id==='working'?'work':'window'),'right');
      const search=add(head,'input');
      search.type='search';search.autocomplete='off';search.placeholder='搜索这一层';
      search.setAttribute('aria-label',search.placeholder);
      search.value=layerView.query;search.hidden=!collections[id].length;
      const results=add(panel,'div','layer-results');
      function list() {
        const query=layerView.query.trim().toLocaleLowerCase();
        const rows=collections[id].filter(({type,r})=>!query||
          [recordTitle(type,r),tag(type,r),r.text,r.core&&coreSource(r),type==='impressions'&&impressionKinds[r.kind]?.[0]]
            .some(v=>v&&v.toLocaleLowerCase().includes(query)));
        const size=12,pages=Math.ceil(rows.length/size);
        const position=layerView.index=Math.max(0,Math.min(layerView.index,pages-1));
        results.replaceChildren();
        if (!rows.length) empty(results,query?'没有匹配的记录':'这一层还没有记忆');
        for (const item of rows.slice(position*size,(position+1)*size)) layerItem(results,item);
        pagination(results,position,pages,next=>{layerView.index=next;list()});
      }
      search.oninput=()=>{layerView.query=search.value;layerView.index=0;list()};
      list();
    }
    display();
  }
  const deskNames={window:'摘要窗口',recent:'近期记忆',clips:'对话片段',work:'工作记忆',watch:'持续关注'};
  const deskStatus={active:'进行中',paused:'已暂停',done:'已完成',cancelled:'已取消'};
  const workKinds={task:'待办',goal:'目标',question:'未决问题',promise:'承诺',book:'阅读'};
  function deskDate(ms) {
    if (!ms) return '';
    const d=new Date(ms);
    return [d.getFullYear(),pad(d.getMonth()+1),pad(d.getDate())].join('-')+'T'+pad(d.getHours())+':'+pad(d.getMinutes());
  }
  function deskAge(ms) {
    const gap=Math.max(0,state.continuity.now-ms);
    if (gap<60000) return '刚刚';
    if (gap<3600000) return Math.floor(gap/60000)+' 分钟前';
    if (gap<86400000) return Math.floor(gap/3600000)+' 小时前';
    return Math.floor(gap/86400000)+' 天前';
  }
  function deskState(x) {
    if (x.status!=='active') return x.status;
    if (x.expiresAt && x.expiresAt<=state.continuity.now) return 'expired';
    if (x.startsAt>state.continuity.now) return 'later';
    return 'active';
  }
  function deskSend(group,x,patch,err=toast,done=null) {
    const cmd={op:'continuity',group,action:x.id?'save':'create',patch};
    if (x.id) Object.assign(cmd,{id:x.id,rev:x.rev});
    return post(cmd,'已保存',err,done);
  }
  function deskDelete(group,x) {
    const msg=group==='clips'?'删除这个片段及对应的待整理内容。聊天原文仍会保留。':
      x.thoughtId?'此条工作记忆和关联的未完成愿望将一起移除。':
      group==='watch'?'此项将从持续关注里移除，也不再触发主动询问。':
      group==='work'?'这项工作及进度将从工作记忆里移除。':
      '只移除这份摘要。聊天原文、独立保留的重要事件和其他记忆不受影响。';
    ask('删除这条'+deskNames[group]+'？',msg,'确认删除',()=>
      post({op:'continuity',action:'delete',group,id:x.id,rev:x.rev},'已删除'),true);
  }
  function deskEditor(group,x={}) {
    const isWork=group==='work',isWatch=group==='watch',isTask=isWork||isWatch,isClip=group==='clips';
    const form=el('form','desk-form'),error=el('p','desk-error'),controls={};
    form.autocomplete='off';
    error.hidden=true;error.setAttribute('role','alert');
    function feedback(msg) {
      error.textContent=msg;error.hidden=false;
      body.scrollTop=0;
    }
    function submit() {
      if (controller||!form.reportValidity()) return;
      const patch={};
      for (const [key,f] of Object.entries(controls)) {
        let value=f.type==='checkbox'?f.checked:f.type==='number'||key==='priority'?Number(f.value):f.value.trim();
        if (f.type==='datetime-local') {
          if (x.id && f.value===deskDate(x[key])) continue;
          value=f.value?new Date(f.value).getTime():0;
          if (value && deskDate(value)!==f.value) return feedback('请检查日期和时间。');
        }
        if (x.id && value===x[key]) continue;
        patch[key]=value;
      }
      if (!Object.keys(patch).length) return close();
      if (group==='window' && 'text' in patch && !('brief' in patch) && x.brief)
        patch.brief='';
      confirm.disabled=true;
      deskSend(group,x,patch,msg=>{confirm.disabled=false;feedback(msg)},close);
    }
    const confirm=openModal((x.id?'编辑':'添加')+deskNames[group],'保存',submit);
    dialog.classList.add('desk-dialog');
    if (x.id) {
      const del=button($('.modal-actions'),'btn danger desk-remove','删除',()=>deskDelete(group,x));
      $('.modal-actions').prepend(del);
    }
    body.append(error,form);
    form.onsubmit=e=>{e.preventDefault();submit()};
    function field(key,label,type,options,defaultValue='',full=true) {
      const wrap=add(form,'label','desk-field'+(full?' desk-wide':''));
      const f=el(['select','textarea'].includes(type)?type:'input');
      if (f.tagName==='INPUT') f.type=type;
      f.name=key;controls[key]=f;
      if (type==='checkbox') {
        f.checked=x[key]??defaultValue;
        wrap.classList.add('desk-check');wrap.append(f,document.createTextNode(label));
      } else {
        add(wrap,'span','',label);wrap.append(f);
        if (type==='select') {
          for (const [k,v] of Object.entries(options)) f.add(new Option(v,k));
        } else if (type==='number') {
          f.min=options[0];f.max=options[1];f.step=1;f.required=true;
        } else if (type==='datetime-local') {
          f.min='1970-01-02T00:00';f.max='2099-12-31T23:59';
        } else {
          f.maxLength=options;
          if (type==='textarea') f.rows=3;
        }
        f.value=type==='datetime-local'?deskDate(x[key]??defaultValue):x[key]??defaultValue;
      }
      return f;
    }
    function note(message,cls='') {return add(form,'p','desk-wide desk-help '+cls,message)}
    if (x.id) {
      const origin={chat:'由对话整理',manual:'后台添加',read:'阅读记录',self:'自主愿望',local:'本地摘录'};
      note((origin[x.origin]||'对话片段')+' · '+at(x.at,true)+(x.edited?' · 已由你修改':''));
    }
    if (isTask) {
      field('title','主题','text',64).required=true;
      field('status','状态','select',deskStatus,'active',false);
      field('priority','优先级','select',{1:'1 · 低',2:'2 · 较低',3:'3 · 一般',4:'4 · 较高',5:'5 · 最高'},3,false);
      if (isWork) field('kind','事项类型','select',workKinds,'task');
      field('text',isWork?'目标与背景':'她需要留意什么','textarea',360).placeholder=isWork?'想做的事，以及为什么想做':'关注的原因、合适的回应方式';
      if (isWork) {
        field('progress','当前进度','textarea',240).placeholder='填入已确认的进展';
        field('next','下一步','textarea',240).placeholder='留空表示暂时没有安排';
        if (x.bookId) note('手动修改进度或下一步后，这两项将由你维护。暂停这条记录不会关闭阅读权限。');
        if (x.thoughtId) note('与她的未完成愿望关联。暂停或结束后，不再自动推进这个愿望。');
      } else {
        field('startsAt','开始关注','datetime-local',null,0,false);
        field('expiresAt','结束关注','datetime-local',null,0,false);
        note('时间按当前设备的本地时区显示。留空表示立即开始或长期关注。');
        field('outreach','允许就此事主动问我','checkbox',null,false);
        field('dueAt','最早询问时间','datetime-local',null,0,false);
        field('cooldown','再次询问间隔（小时）','number',[1,720],24,false);
        const limit=()=>{controls.dueAt.required=controls.outreach.checked};
        controls.outreach.onchange=limit;limit();
        const enabled=state.settings.auto&&state.settings.contact&&state.settings.remember&&!state.paused&&state.settings.dailyMessages>0;
        note((enabled?'自动运行与主动消息已开启。':'当前缺少主动联系条件。')+'到时她可以选择是否开口，仍受免打扰和发送上限限制。'+
          (x.lastAsked?'上次询问于 '+at(x.lastAsked,true)+'。':''));
      }
      if (x.proof) note((x.origin==='chat'?'记录依据　':'关联记录　')+x.proof,'desk-proof');
    } else if (isClip) {
      field('text',x.queued?'待整理的用户内容':'片段内容','textarea',x.queued?540:200).required=true;
      if (x.queued) field('assistant','待整理的回复','textarea',200);
      note(x.queued?'修改会同步到待整理队列。聊天原文保持不变。':'编辑只作用于这条 72 小时片段。修改已整理的内容，请同时查看对应摘要。');
      if (x.weights) {
        const w=x.weights;
        note('记忆深度 '+x.depth+' / 100　模型 '+w.model+' · 情感 '+w.emotion+' · 个人关联 '+w.personal+
          ' · 成长 '+w.growth+' · 影响 '+w.impact+' · 重复 '+w.repeat+(x.explicit?'。明确要求记住的内容至少为 81 分。':'。'));
      }
    } else {
      const date=field('at','对话时间（本地）','datetime-local',null,state.continuity.now);
      date.required=true; date.max=deskDate(Date.now()+60000);
      const text=field('text',group==='window'?'详细摘要（最多 300 字）':'近期记忆（最多 150 字）','textarea',group==='window'?300:150);
      text.required=true;text.rows=5;
      if (group==='window') {
        const short=field('brief','移出窗口后的简版（最多 150 字）','textarea',150);
        short.placeholder='留空时根据详细摘要自动缩短';
        note('修改正文后会重新缩短。想保留特定细节，可以一起修改简版。');
      }
    }
    if (!isClip) field('pinned',isTask?'优先放入对话背景':'置顶，移入近期记忆后优先保留','checkbox',null,false);
    body.scrollTop=0;
  }
  function desk() {
    const data=state.continuity,p=state.settings;
    if (!data) return empty(page,'服务器暂不支持记忆工作台。');
    const group=deskView.group;
    const short=!['work','watch'].includes(group);
    const top=add(page,'div','desk-top');
    const counts=g=>data[g].filter(x=>deskState(x)==='active').length;
    function jump(key) {pickDesk(key);render()}
    for (const [key,glyph,title,sub] of [
      ['window','clock','短期记忆',data.window.length+' / '+p.summaryWindow+' 份摘要'],
      ['work','records','工作记忆',counts('work')+' 项进行中'],
      ['watch','heart','持续关注',counts('watch')+' 项关注中']]) {
      const b=button(top,'desk-tab','',()=>jump(key));
      b.dataset.desk=key;b.setAttribute('aria-pressed',String((short?'window':group)===key));
      add(b,'span','desk-glyph').append(icon(glyph));
      const caption=add(b,'span');
      add(caption,'strong','',title);add(caption,'small','',sub);
    }
    if (!p.remember) add(page,'p','notice','记忆整理已关闭。仍可在这里查看和修改，聊天时不调用这些记忆。');
    const panel=add(page,'section','card desk-panel');
    if (short) {
      const bar=add(panel,'div','desk-sub');
      for (const key of ['window','recent','clips']) {
        const b=button(bar,'',deskNames[key],()=>jump(key));
        b.dataset.sub=key;b.setAttribute('aria-pressed',String(key===group));
        add(b,'span','',data[key].length);
      }
    }
    const head=add(panel,'div','desk-head');
    const caption=add(head,'div');
    if (short) {
      const lead=add(caption,'h2','');
      lead.append(icon(group==='clips'?'chat':'layers'));
      lead.append(document.createTextNode(group==='window'?'最近的对话':group==='recent'?'压缩后的对话':'最近 72 小时与待整理内容'));
    } else add(caption,'h2','',group==='work'?'目标与进度':'需要留意的事');
    const desc={
      window:'每 '+p.summaryTurns+' 轮整理一份。第 '+(p.summaryWindow+1)+' 份写入时，最早的一份会缩短并移入近期记忆。',
      recent:'最多保留 '+p.recentLimit+' 份，聊天时按话题取用。置顶可以优先保留。',
      clips:'点开修改片段或待整理的对话。原始聊天记录单独保留。',
      work:'优先参考置顶和高优先级的事项。暂停、结束的事项会退出当前对话背景。',
      watch:'开始后会在聊天中留意。只有允许主动询问的事项，才会安排单独的问候。'};
    add(caption,'p','muted',desc[group]);
    if (group!=='clips') button(head,'btn primary',short?'添加记忆':group==='work'?'添加工作':'添加关注',()=>deskEditor(group),'plus').id='desk-add';
    if (short && state.memoryNotice) add(panel,'p','notice',state.memoryNotice);
    const tools=add(panel,'div','desk-tools');
    if (short) {
      const stat=button(tools,'desk-pending','',()=>jump('clips'));
      stat.append(icon('clock'),document.createTextNode((state.pendingTurns||0)+' 轮待整理'));
      if (data.ready) badge(stat,data.ready+' 轮可整理','good');
      button(tools,'plain','整理设置',()=>go('schedule'),'sliders');
    } else {
      const select=add(tools,'select');
      select.setAttribute('aria-label','筛选事项状态');
      const filters={all:'全部状态',...deskStatus};
      if (group==='watch') Object.assign(filters,{later:'未开始',expired:'已到期'});
      for (const [k,v] of Object.entries(filters)) select.add(new Option(v,k));
      select.value=deskView.status;
      select.onchange=()=>{deskView.status=select.value;deskView.index=0;list()};
    }
    const search=add(tools,'input');
    search.type='search';search.placeholder='搜索'+deskNames[group];search.autocomplete='off';search.value=deskView.query;
    search.setAttribute('aria-label',search.placeholder);
    search.oninput=()=>{deskView.query=search.value;deskView.index=0;list()};
    const results=add(panel,'div','desk-list');
    function list() {
      results.replaceChildren();
      const query=deskView.query.trim().toLocaleLowerCase();
      const rows=data[group].filter(x=>(deskView.status==='all'||deskState(x)===deskView.status)&&
        (!query||[x.title,x.text,x.brief,x.progress,x.next,x.assistant,x.proof].some(v=>String(v||'').toLocaleLowerCase().includes(query))));
      if (!short) rows.sort((a,b)=>Number(deskState(b)==='active')-Number(deskState(a)==='active')||
        Number(b.pinned)-Number(a.pinned)||b.priority-a.priority||b.updated-a.updated);
      else if (group==='recent') rows.sort((a,b)=>Number(b.pinned)-Number(a.pinned));
      const pages=Math.ceil(rows.length/8);
      const pos=deskView.index=Math.max(0,Math.min(deskView.index,pages-1));
      if (!rows.length) empty(results,query||deskView.status!=='all'?'没有匹配的记录':{
        window:'还没有摘要。聊满一批，或空闲 '+p.summaryIdle+' 小时后会整理。',recent:'摘要移出窗口后会出现在这里。',
        clips:'近期没有可整理的片段。',work:'还没有正在跟进的事。可以添加一个目标，或从聊天和阅读中积累。',
        watch:'暂时没有关注事项。可以添加想让她留意的事。'}[group]);
      for (const x of rows.slice(pos*8,(pos+1)*8)) {
        const entry=add(results,'article','desk-entry'+(short?' desk-short':''));
        const meta=add(entry,'div','desk-meta');
        const edit=()=>deskEditor(group,x);
        if (short) {
          const time=add(meta,'time','',at(x.startAt||x.at));
          if (x.startAt && Math.floor(x.startAt/60000)!==Math.floor(x.at/60000))
            time.textContent+=' – '+(deskDate(x.startAt).slice(0,10)===deskDate(x.at).slice(0,10)?deskDate(x.at).slice(-5):at(x.at));
          time.title=at(x.at,true);
          if (x.turns) badge(meta,x.turns+' 轮','violet');
          if (x.queued) badge(meta,'待整理','warn');
          if (x.depth>=61) badge(meta,'深度 '+x.depth,'warn');
          if (x.origin==='local') badge(meta,'本地摘录');
          if (x.edited) badge(meta,'已修改');
          if (x.pinned) badge(meta,'已置顶','violet');
        } else {
          const status=deskState(x);
          badge(meta,({...deskStatus,expired:'已到期',later:'未开始'})[status],status==='active'?'good':'');
          if (group==='work') badge(meta,workKinds[x.kind],'violet');
          else badge(meta,x.outreach?'允许主动问候':'仅聊天时留意',x.outreach?'warn':'violet');
          if (x.pinned) badge(meta,'已置顶','violet');
          add(meta,'small','','优先级 '+x.priority);
        }
        add(meta,'small','desk-time',deskAge(short?x.at:x.updated||x.at));
        const show=button(entry,'desk-read','',edit);
        if (!short) add(show,'strong','',x.title);
        if (x.text && x.text!==x.title) add(show,'span','',x.text);
        if (group==='work') {
          if (x.progress) add(show,'span','desk-progress','进度　'+x.progress);
          if (x.next) add(show,'span','desk-next','下一步　'+x.next);
        }
        if (group==='watch') {
          const times=[];
          for (const [k,label] of [['startsAt','开始'],['dueAt','最早询问'],['expiresAt','结束'],['lastAsked','上次询问']])
            if (x[k]) times.push(label+' '+at(x[k]));
          if (times.length) add(show,'span','desk-next',times.join('　'));
        }
        const actions=add(entry,'div','desk-actions');
        if (!short && data.focus.includes(x.id)) add(actions,'span','desk-focus','当前关注');
        if (!short) {
          const done=x.status==='done';
          if (!['expired','cancelled'].includes(deskState(x))) button(actions,'plain',done?'重新开启':'标记完成',
            ()=>deskSend(group,x,{status:done?'active':'done'}));
        }
        button(actions,'plain desk-edit','编辑',edit).setAttribute('aria-label','编辑'+(short?at(x.at):x.title));
      }
      pagination(results,pos,pages,next=>{deskView.index=next;list()});
    }
    list();
  }
  function records() {
    if (Array.isArray(state.impressions)||state.memoryLayers) {
      const tabs=add(page,'div','tabs impression-tabs');
      const views=[['list','记录列表']];
      if (state.memoryLayers) views.push(['layers','五层记忆','layers']);
      if (Array.isArray(state.impressions)) views.push(['impressions','对你的印象','heart']);
      if (!views.some(([id])=>id===recordView)) recordView='list';
      for (const [id,label,glyph] of views) {
        const tab=button(tabs,'',label,()=>{if (recordView!==id) go('records',id)},glyph);
        tab.id=id+'-tab';
        if (recordView===id) tab.setAttribute('aria-current','page');
      }
      if (recordView==='impressions') return impressions();
      if (recordView==='layers') return memoryLayers();
    }
    const wrap=add(page,'section','card');
    const controls=add(wrap,'div','filters');
    const select=add(controls,'select');
    select.setAttribute('aria-label','记录类型');
    for (const [id,name] of Object.entries(groups)) select.add(new Option(name+' · '+(state[id]||[]).length,id));
    select.value=group;
    const search=add(controls,'input');
    search.type='search';search.autocomplete='off';search.placeholder='搜索当前记录';search.value=filter;search.setAttribute('aria-label','搜索记录');
    button(controls,'btn','添加记忆',memory,'plus');
    const results=add(wrap,'div');
    const size=12;
    function list() {
      const query=filter.trim().toLocaleLowerCase();
      const found=(state[group]||[]).filter(r=>!query||[recordTitle(group,r),r.text,r.target,r.reason,r.rejectReason,r.thought,r.drive_reason,tag(group,r)]
        .some(value=>String(value||'').toLocaleLowerCase().includes(query)));
      if (group==='messages') found.reverse();
      const pages=Math.ceil(found.length/size);
      index=Math.max(0,Math.min(index,pages-1));
      results.replaceChildren();
      if (group==='thoughtLog') add(results,'small','caption','按服务器日期 '+state.usage.day+' 展示最近 30 条思考日志。点击记录可查看详情。');
      if (!found.length) empty(results,query?'没有匹配的记录':'还没有'+groups[group]);
      else for (const r of found.slice(index*size,(index+1)*size)) row(results,group,r);
      pagination(results,index,pages,next=>{index=next;list()});
    }
    select.onchange=()=>{group=select.value;filter=search.value='';index=0;list()};
    search.oninput=()=>{filter=search.value;index=0;list()};
    list();
  }
  function peek(show) {
    $('#token').type=show?'text':'password';
    $('#peek').setAttribute('aria-label',show?'隐藏令牌':'显示令牌');
    $('#peek').replaceChildren(icon(show?'hidden':'eye'));
  }
  function nav() {
    const short=matchMedia('(max-width:880px)').matches;
    $('nav').replaceChildren();
    for (const [id,[label,brief,glyph]] of Object.entries(tabs)) {
      const b=button($('nav'),'',short?brief:label,()=>go(id),glyph);
      b.dataset.view=id;
      b.setAttribute('aria-label',label);
      if (active===id) b.setAttribute('aria-current','page');
    }
  }
  nav();
  matchMedia('(max-width:880px)').addEventListener('change',nav);
  $('#peek').onclick=()=>peek($('#token').type==='password');
  peek(false);
  $('#local').prepend(icon('lock'));
  $('#refresh').append(icon('refresh'));
  $('#wake').prepend(icon('play'));
  $('#close').append(icon('close'));
  $('.account').prepend(icon('person'));
  $('#logout').prepend(icon('exit'));
  $('#logout').onclick=()=>logout();
  $('#close').onclick=close;
  dialog.oncancel=e=>{e.preventDefault();close()};
  $('#refresh').onclick=()=>leaving(()=>post({op:'admin'},'已更新'));
  $('#halt').onclick=()=>{
    if (!state || state.settings.paused) return;
    if (controller) controller.abort();
    controller=null;
    toast('正在请求全局暂停…');
    post({op:'pause',paused:true},'已暂停运行');
  };
  $('#wake').onclick=()=>{
    if (!controller) ask('手动运行一次？','立即尝试一次自主行动，可能调用模型并产生费用。','运行一次',()=>post({op:'wake'},'运行请求已处理'));
  };
  $('#auth').onsubmit=e=>{
    e.preventDefault();
    if (controller) return;
    token=$('#token').value.trim();$('#token').value='';peek(false);
    if (!token || /[^\x21-\x7e]/.test(token)) return logout('请填写有效的管理令牌。');
    post({op:'admin'});
  };
  window.addEventListener('pagehide',()=>logout());
  setInterval(()=>{
    if (state && active==='home' && !dirty && !controller && !dialog.open && !document.hidden && !getSelection().toString()) post({op:'admin'});
  },30000);
})();
