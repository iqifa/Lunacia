// Run with playwright-core and Edge (or set QINGYAN_BROWSER to a Chromium executable).
const {chromium}=require('playwright-core'),fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const root=path.resolve(__dirname,'../app/src/main/assets');
const file=name=>fs.readFileSync(path.join(root,name),'utf-8');
const html=file('index.html').replace('/* APP_CSS */',()=>file('app.css')).replace('/* APP_JS */',()=>file('app.js'));
const origin='https://chat.example.com',token='qa_token_not_a_real_device_secret_13579';
const at=Date.now(),expires=at+6e5;
const cloud={
 ok:true,seq:12345,name:'小朵',activity:'在读《飞鸟集》',mood:'好奇',auto:true,paused:false,next:at+12e5,
 messages:[
  {id:'u',role:'user',text:'今天有什么有趣的发现吗？',at:at-3600000},
  {id:'a',role:'assistant',text:'我读到几行关于飞鸟的诗，想起了你上次说的那场雨。',at:at-3500000},
  {id:'p',role:'assistant',proactive:true,text:'你说过想拍一组雨后的街景，试过从水洼里拍天空吗？',at}
 ],
 activities:[{id:'1',title:'读了几首小诗',text:'短短几行就能让人看到一整个夏天。',at}],
 book:{name:'飞鸟集',progress:37},
 diary:[
  {id:'d1',at,title:'私人标题',shared:false,asked:false,text:'不可展示的私人正文'},
  {id:'d2',at:at-86400000,title:'阳光落在窗台上',shared:true,text:'今天读到了几行小诗，觉得光落在树叶上的样子，也可以是一首诗。'}
 ],
 requests:[],screen:null,features:{phoneScope:true,audio:false,streamChat:true}
};
async function run(browser){
 const page=await browser.newPage({viewport:{width:393,height:825},isMobile:true,hasTouch:true,deviceScaleFactor:1});
 const errors=[];
 page.setDefaultTimeout(5000);
 page.on('pageerror',e=>{console.error(e);errors.push(e.message)});
 page.on('console',e=>{if(e.type()==='error')errors.push(e.text())});
 const $=s=>page.locator(s);
 const click=s=>$(s).click();
 const shot=async name=>{
  if(process.env.QINGYAN_SHOTS)await page.screenshot({path:path.join(process.env.QINGYAN_SHOTS,name+'.png'),animations:'disabled'});
 };
 const show=msg=>page.evaluate(msg=>window.sendNative(msg),msg);
 const response=(action,data,extra={})=>show({type:'cloud',action,connected:true,origin,enabled:false,
  screenSupported:true,screenConnected:true,screenRunning:false,ok:true,data,...extra});
 const cmd=async()=>{
  await page.waitForFunction(()=>window.log.length>0);
  return page.evaluate(()=>window.log.shift());
 };
 const check=async action=>{
  const c=await cmd();assert.equal(c.op,'cloud');assert.equal(c.action,action);return c;
 };
 const noOverflow=async()=>{
  const overflow=await page.evaluate(()=>Array.from(document.querySelectorAll('#cloud,main,header,footer,nav,article,section,.cloud-row,#screenBar'))
   .filter(n=>n.offsetWidth&&n.scrollWidth>n.clientWidth+1).map(n=>n.id||n.className));
  assert.deepEqual(overflow,[]);
 };
 const url='https://appassets.androidplatform.net/';
 await page.route('**/*',r=>r.request().url()===url?r.fulfill({status:200,contentType:'text/html; charset=utf-8',body:html}):r.abort());
 await page.goto(url);
 await page.evaluate(()=>{
  const ch=new MessageChannel();
  window.log=[];
  ch.port1.onmessage=e=>window.log.push(JSON.parse(e.data));
  window.sendNative=obj=>new Promise(resolve=>{
   ch.port1.postMessage(JSON.stringify(obj));
   requestAnimationFrame(()=>requestAnimationFrame(()=>resolve()));
  });
  window.postMessage('qingyan','*',[ch.port2]);
 });
 assert.deepEqual(await cmd(),{op:'cloud',action:'status'});
 assert(!fs.existsSync(path.join(root,'providers.json')));
 assert.equal(await $('#app,#choose,#model,#secret,#cloudEntry,#screenTask,#cloudAccessTab').count(),0);
 await response('status',null,{connected:false,origin:''});
 assert(await $('#cloudSetup').isVisible());assert(await $('#cloudTabs').isHidden());
 assert.equal(await page.title(),'Lunacia');
 assert.equal(await $('#cloudSetup h1').innerText(),'连接 Lunacia');
 await shot('setup');await noOverflow();
 await $('#cloudToken').fill(token);await click('#cloudPeek');assert.equal(await $('#cloudToken').getAttribute('type'),'text');
 for(const address of ['http://insecure.invalid/','https://me@host.invalid','https://host.invalid/api','https://host.invalid?x=1']){
  await $('#cloudOrigin').fill(address);await click('#cloudConnect');assert(await $('#cloudSetupError').isVisible());
 }
 await $('#cloudOrigin').fill(origin+'/');await click('#cloudConnect');
 assert.deepEqual(await cmd(),{op:'cloud',action:'connect',origin,token});
 await response('connect',null,{ok:false,connected:false,origin:'',error:'验证失败'});
 assert.equal(await $('#cloudSetupError').innerText(),'验证失败');await click('#cloudConnect');await check('connect');
 await response('connect',cloud);
 assert.equal(await $('#cloudToken').inputValue(),'');assert.equal(await $('#cloudName').innerText(),cloud.name);
 assert.equal(await $('#cloudState').innerText(),cloud.activity+' · '+cloud.mood);
 assert(await $('#cloudTalk').isVisible());assert.equal(await $('.cloud-mail').innerText(),'主动来信');
 assert.deepEqual(await $('#cloudTabs button').allInnerTexts(),['对话','动态','日记','设置']);
 await response('refresh',{...cloud,name:''});
 assert.equal(await $('#cloudName').innerText(),'Lunacia');
 await response('refresh',cloud);
 assert.equal(await $('#cloudName').innerText(),cloud.name);
 await shot('talk');await noOverflow();
 await $('.actions button').last().click();assert.deepEqual(await cmd(),{op:'copy',text:cloud.messages[2].text});
 await $('#cloudPrompt').fill('可以详细说说吗？');await click('#cloudSend');const first=await check('chat');
 assert.match(first.nonce,/^[a-z0-9-]{8,64}$/);assert.equal(first.text,'可以详细说说吗？');
 assert(!JSON.stringify(first).includes(token));
 await show({type:'delta',nonce:'wrong',text:'不应出现'});
 await show({type:'delta',nonce:first.nonce,text:'看这里 👋 <img src=x>'});
 await page.waitForFunction(()=>document.querySelector('.live-reply'));
 assert.equal(await $('.live-reply').textContent(),'看这里 👋 <img src=x>');
 assert.equal(await $('.live-reply img').count(),0);
 await response('refresh',cloud);
 assert.equal(await $('.live-reply').textContent(),'看这里 👋 <img src=x>');
 await response('chat',null,{ok:false,error:'模拟断网'});
 await click('#cloudPending button:first-child');assert.deepEqual(await check('chat'),first);
 cloud.messages.push({id:'u2',role:'user',text:first.text,at},{id:'a2',role:'assistant',text:'<img onerror="throw 1">**倒影**，我可以找些参考图吗？',at,requestId:'s1'});
 const task={id:'s1',kind:'screen_task',mode:'task',target:'相册',reason:'找出上次一起拍的照片。',at,expires,status:'pending',messageId:'a2'};
 cloud.requests=[task];
 await response('chat',cloud,{screenConnected:false});
 assert.equal(await $('#cloud img').count(),0);assert.equal(await $('#cloudPending').innerText(),'');
 const inline='[data-message-id="a2"] > [data-request-id="s1"]';
 assert.equal(await $('.approval').count(),1);
 assert((await $(inline).innerText()).includes(task.reason));
 assert((await $(inline).innerText()).includes('屏幕截图'));
 assert((await $(inline).innerText()).includes('指定任务申请'));
 assert(await $('.cloud-grant').isDisabled());
 await click('.access-link');assert.deepEqual(await cmd(),{op:'accessibility'});
 await response('device');assert(await $('.access-link').isHidden());
 await response('refresh',{...cloud,features:null});assert(await $('.cloud-grant').isDisabled());
 const demo={...cloud,messages:cloud.messages.map(m=>m.id==='a2'?{...m,text:'可以让我找一段贝斯演奏视频吗？'}:m),
  requests:[{...task,mode:'explore',target:'哔哩哔哩',reason:'我想找一段贝斯翻弹，听听拨弦和指弹有什么区别。'}]};
 await response('refresh',demo);
 assert((await $('.approval').innerText()).includes('自由探索申请'));await shot('explore');
 await response('refresh',cloud);assert.equal(await $('.cloud-grant').innerText(),'选择范围');
 await shot('approval');await noOverflow();
 await click('.cloud-grant');assert(await $('#question').isHidden());
 assert.deepEqual(await cmd(),{op:'cloud',action:'decision',id:'s1',decision:'approve'});
 task.status='approved';
 cloud.screen={status:'running',sessionId:'session',requestId:task.id,round:3,maxRounds:30};
 await response('decision',cloud);
 assert.equal(await $(inline+' .request-state').innerText(),'已授权');
 assert((await $('#screenBar').innerText()).includes('3/30'));
 await shot('running');
 // The emergency control is independent of in-flight commands and silent updates.
 await click('#cloudRefresh');await check('sync');await response('refresh',cloud);
 await $('#cloudPrompt').fill('先继续聊天');await click('#cloudSend');const overlap=await check('chat');
 await show({type:'delta',nonce:overlap.nonce,text:'当然可以，手机任务还在进行中。'});
 await page.waitForFunction(()=>document.querySelector('.live-reply'));
 await response('chat',cloud);
 assert(await $('#cloudRefresh').isDisabled());await click('#screenStop');
 assert.deepEqual(await cmd(),{op:'cloud',action:'screen_stop',sessionId:'session'});
 cloud.screen.status=task.status='done';task.result='看到了那天下午的倒影。';
 await response('screen_stop',cloud);assert(await $('#screenBar').isHidden());
 await response('sync',cloud);assert((await $(inline).innerText()).includes(task.result));
 await response('device',null,{screenRunning:true});assert(await $('#screenBar').isVisible());
 await click('#screenStop');assert.equal((await check('screen_stop')).sessionId,'');
 await response('screen_stop');assert(await $('#screenBar').isHidden());

 const orphan={id:'s2',kind:'web_search',target:'雨后街景摄影',text:'帮你找找拍摄倒影的技巧。',at,expires,status:'pending',messageId:'outside'};
 const auto={id:'s3',kind:'open_app',target:'maps',reason:'一起确定散步路线。',at,expires,status:'pending'};
 cloud.requests.unshift(auto,orphan,{id:'s4',kind:'alarms',at,expires:at-1234,status:'pending'});
 await response('refresh',cloud);
 assert.equal(await $('#cloudMessages > .approval[data-state=pending]').count(),2);
 assert.equal(await $('#cloudCount').innerText(),'2');assert.equal(await $('.cloud-grant').count(),2);
 assert.equal(await $('[data-request-id=s4] .request-state').innerText(),'已过期');
 await click('[data-request-id=s2] .cloud-reject');assert(await $('#rejectReason').isVisible());
 await $('#rejectReason').fill('现在网络不好');await response('refresh',cloud);
 await shot('reject');await click('#yes');
 assert.deepEqual(await cmd(),{op:'cloud',action:'decision',id:'s2',decision:'reject',reason:'现在网络不好'});
 orphan.status='rejected';orphan.rejectReason='现在网络不好';
 cloud.messages.push({id:'a3',role:'assistant',text:'那就等网络好点吧。看看相册呢？',at,requestId:'retry'});
 cloud.requests.unshift({...task,id:'retry',messageId:'a3',result:'',status:'pending'});
 await response('decision',cloud);
 assert((await $('[data-request-id=s2]').innerText()).includes(orphan.rejectReason));
 assert(await $('[data-message-id=a3] .approval').isVisible());
 await click('[data-request-id=retry] .cloud-reject');assert.equal(await $('#rejectReason').inputValue(),'');
 await click('#yes');assert.deepEqual(await cmd(),{op:'cloud',action:'decision',id:'retry',decision:'reject',reason:''});
 cloud.requests[0].status='rejected';await response('decision',cloud);
 await click('[data-request-id=s3] .cloud-grant');assert.deepEqual(await cmd(),{op:'cloud',action:'decision',id:'s3',decision:'approve'});
 auto.status='approved';await response('decision',cloud);await click('[data-request-id=s3] .cloud-reject');
 assert.equal((await check('decision')).decision,'revoke');
 auto.status='revoked';await response('decision',cloud);
 assert.equal(await $('[data-request-id=s3] .request-state').innerText(),'已撤销');
 assert.equal(await $('.cloud-tools button').count(),0);

 cloud.activities.unshift({id:'clip',at,kind:'phone',mode:'task',outcome:'completed',audioClips:1,observations:1,
  title:'手机操控结果',text:'进度从 00:03 走到 00:08，看到了舞台上的演奏。',playbackEvidence:'advancing'});
 await response('refresh',cloud);
 await click('#cloudActivityTab');await shot('activity');assert.equal(await $('#cloudRead').getAttribute('value'),'37');
 assert((await $('#cloudTimeline .evidence').innerText()).includes('1 段声音'));
 assert((await $('#cloudTimeline').innerText()).includes(cloud.activities[0].text));
 await click('#cloudBook');assert(await $('#question').isVisible());await click('#no');await click('#cloudBook');await click('#yes');await check('book');
 await response('book',cloud,{ok:false,error:'已取消'});await click('#cloudRemove');await click('#yes');await check('remove_book');
 cloud.book=null;await response('remove_book',cloud);
 assert(await $('#cloudBookInfo').isHidden());await click('#cloudDiaryTab');await shot('diary');
 assert(!(await $('#cloudDiary').textContent()).includes('不可展示的私人正文'));
 assert(!(await $('#cloudDiary').textContent()).includes('私人标题'));
 await click('#cloudEntries button');assert.equal((await check('share')).id,'d1');cloud.diary[0].asked=true;await response('share',cloud);
 assert.equal(await $('#cloudEntries button').count(),0);assert(!(await $('#cloudDiary').textContent()).includes('不可展示的私人正文'));
 cloud.diary[0].shared=true;cloud.diary[0].text='分享内容';await response('refresh',cloud);
 assert((await $('#cloudDiary').textContent()).includes('分享内容'));

 await click('#cloudSettingsTab');await response('device',null,{screenConnected:false});
 assert.equal(await $('#screenAccess').innerText(),'未连接');
 for(const op of ['accessibility','notifications','battery']){await click('#'+op);assert.deepEqual(await cmd(),{op})}
 await response('device');assert.equal(await $('#screenAccess').innerText(),'已连接');
 await click('#clearSkills');await click('#yes');await check('clear_skills');await response('clear_skills');
 assert((await $('#mediaState').innerText()).includes('应用声音未开启'));
 await shot('settings');await noOverflow();
 await click('#cloudNotify');assert.equal((await check('notify')).enabled,true);
 await response('notify',null,{enabled:true});assert(await $('#cloudNotify').isChecked());
 await $('#cloudOrigin').fill('https://other.invalid');await click('#cloudConnect');assert(await $('#cloudSetupError').isVisible());
 await show({type:'cloudOpen'});assert(await $('#cloudTalk').isVisible());await check('sync');await response('sync',cloud);
 await show({type:'theme',value:'dark'});await page.setViewportSize({width:320,height:380});
 cloud.name='云'.repeat(100);cloud.activity='正在阅读'.repeat(50);cloud.messages[4].text='Z'.repeat(280);
 cloud.requests[0].target='t'.repeat(150);cloud.requests[0].status='pending';
 cloud.book={name:'b'.repeat(100),progress:37};
 await response('refresh',cloud,{screenRunning:true});
 for(const tab of ['Talk','Activity','Settings','Diary']){await click('#cloud'+tab+'Tab');await noOverflow()}
 await show({type:'back'});assert(await $('#cloudTalk').isVisible());await shot('compact');
 await click('.cloud-reject');await noOverflow();await show({type:'back'});assert(await $('#question').isHidden());
 await click('#cloudSettingsTab');await click('#cloudDisconnect');await click('#yes');await check('disconnect');
 await response('disconnect',null,{origin:'',connected:false});assert.equal(await $('#cloudMessages').textContent(),'');
 await noOverflow();assert(await $('#cloudSetup').isVisible());
 await response('status');assert(await $('#cloudTalk').isVisible());
 await response('sync',{...cloud,messages:[],requests:[],paused:true});
 assert(await $('#cloudTalk .cloud-empty').isVisible());
 await $('#cloudPrompt').fill('专用草稿');assert(await $('#cloudSend').isDisabled());
 await response('sync',cloud);assert(await $('#cloudSend').isEnabled());
 await click('#cloudSettingsTab');await click('#cloudConnect');assert.equal((await check('connect')).token,'');
 await response('connect',cloud);assert.equal(await $('#cloudPrompt').inputValue(),'专用草稿');
 await click('#cloudSettingsTab');await click('#cloudDisconnect');await click('#yes');await check('disconnect');
 await response('disconnect',null,{origin:'',connected:false});assert.equal(await $('#cloudPrompt').inputValue(),'');
 await show({type:'back'});assert.deepEqual(await cmd(),{op:'exit'});
 assert.deepEqual(errors,[]);
 console.log('Cloud-only setup/chat, retry nonce, inline and independent requests, screen stop, optional reasons, books, diary privacy, settings, dark compact layout and disconnect passed.');
}
(async()=>{
 const edge='C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe';
 const executablePath=process.env.QINGYAN_BROWSER||(fs.existsSync(edge)?edge:undefined);
 const browser=await chromium.launch({executablePath,headless:true,args:['--disable-background-networking','--no-first-run']});
 try{await run(browser)}finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
