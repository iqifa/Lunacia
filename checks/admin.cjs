const {chromium}=require('playwright-core');
const {spawn}=require('node:child_process');
const path=require('node:path'),assert=require('node:assert/strict');
async function main(){
  const svc=spawn('python',['-B',path.join(__dirname,'admin_mock.py')],{stdio:['ignore','pipe','inherit']});
  let b;
  try{
    const port=await new Promise((resolve,reject)=>{svc.stdout.once('data',s=>resolve(s.toString().trim()));svc.once('exit',()=>reject(Error('server died')))});
    const url='http://127.0.0.1:'+port+'/admin/';
    b=await chromium.launch({executablePath:'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',headless:true,args:['--disable-background-networking','--no-first-run']});
    const p=await b.newPage({viewport:{width:1366,height:900},deviceScaleFactor:1});
    const errors=[];const payloads=[];
    p.setDefaultTimeout(3700);
    p.on('pageerror',e=>{console.error(e);errors.push(e)});
    p.on('request',q=>{if(q.method()==='POST')payloads.push(q.postDataJSON())});
    const $=s=>p.locator(s),click=s=>$(s).click(),wait=ms=>p.waitForTimeout(ms||110);
    const viewport=async width=>{await p.setViewportSize({width,height:width<700?835:900});await wait()};
    const shot=async name=>{if(process.env.QINGYAN_SHOTS){await wait(230);await p.screenshot({path:path.join(process.env.QINGYAN_SHOTS,'admin-'+name+'.png')})}};
    const post=async(s,op)=>{const resp=p.waitForResponse(r=>r.url().endsWith('/api'));await click(s); const rq=await resp;await wait();assert.equal(payloads.at(-1).op,op);return rq};
    const fit=async()=>assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),'overflow '+await p.evaluate(()=>[innerWidth,document.documentElement.scrollWidth]));
    await p.route('**/*',route=>route.request().url().startsWith('http://127.0.0.1:'+port+'/')?route.continue():route.abort());
    await p.goto(url); await shot('login');await viewport(390);await shot('login-mobile');await viewport(1366);
    await $('#token').fill('fakephone');assert.equal((await post('#enter','admin')).status(),403);assert(await $('#auth-error').isVisible());
    await $('#token').fill('testonly');assert.equal((await post('#enter','admin')).status(),200);
    assert.equal(await $('#token').inputValue(),'');assert.equal(await p.evaluate(()=>localStorage.length+sessionStorage.length),0);
    assert.equal(await $('.topic-item').count(),4);
    assert((await $('.topic-list').innerText()).includes('自主形成'));
    assert((await $('.summary').innerText()).includes('待整理'));
    assert((await $('.summary').innerText()).includes('继续阅读 · 自由创作'));
    await $('.topic-list').scrollIntoViewIfNeeded();await shot('topics');await p.evaluate(()=>window.scrollTo(0,0));
    await shot('home');await viewport(390);await shot('home-mobile');await viewport(320);await fit();
    assert.equal(await p.title(),'Lunacia · 管理台');
    assert((await $('.brand:visible').first().textContent()).includes('Lunacia'));
    for(const w of [1366,1080,900,881,880,390,320]){
      await viewport(w);await fit();
      const logo=await $('aside .brand svg').boundingBox();
      assert(logo.width>=29 && logo.width===logo.height,JSON.stringify(logo));
      assert(await $('aside .brand').evaluate(e=>e.scrollWidth<=e.clientWidth+1));
    }
    const tags=async()=>$('.record .badge').allTextContents();
    const labels=['自由创作','随机联想','推进愿望','手机操作结果'];
    assert.deepEqual(await tags(),labels);
    await click('[data-view=records]');await fit();
    assert.deepEqual(await tags(),[...labels,'查阅资料','未分类']);
    await shot('records-mobile');
    await viewport(1200);await fit();await shot('records');
    for(const [i,phrase] of [[1,'本轮没有读取手机屏幕'],[3,'当前手机画面可能已经改变'],[4,'贝斯的历史']]){
      await $('.record').nth(i).click();assert((await $('#modal-body').innerText()).includes(phrase));await click('#close');
    }
    await $('input[type=search]').fill('手机操作结果');assert.deepEqual(await tags(),['手机操作结果']);
    console.log('Verified activity types, details and filters on desktop and mobile.');
    await click('[data-view=profile]');await fit();
    await click('[data-view=safety]');await fit();await shot('safety');
    assert.equal(errors.length,0);
    console.log('Passed admin login, dashboard, brand, narrow screens, profile and safety pages.');
  } finally {if (b) await b.close();svc.kill();}
}
main().catch(e=>{console.error(e);process.exitCode=1});
