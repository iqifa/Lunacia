/* Real local API, fake data and no external traffic. */
const {chromium}=require('playwright-core');
const {spawn}=require('node:child_process');
const assert=require('node:assert/strict'),path=require('node:path');

async function main() {
  const svc=spawn('python',['-B',path.join(__dirname,'admin_mock.py')],{stdio:['ignore','pipe','inherit']});
  let browser;
  try {
    const port=await new Promise((resolve,reject)=>{
      svc.stdout.once('data',data=>resolve(data.toString().trim()));
      svc.once('exit',()=>reject(new Error('loopback mock stopped')));
    });
    const origin='http://127.0.0.1:'+port;
    browser=await chromium.launch({executablePath:process.env.EDGE_BINARY||'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
      headless:true,args:['--disable-background-networking','--no-first-run']});
    const page=await browser.newPage({viewport:{width:1366,height:920},deviceScaleFactor:1,timezoneId:'Asia/Shanghai'});
    page.setDefaultTimeout(4200);
    const errors=[];
    page.on('pageerror',e=>{console.log(e);errors.push(e)});
    await page.route('**/*',route=>route.request().url().startsWith(origin+'/')?route.continue():route.abort());
    const $=s=>page.locator(s),click=s=>$(s).click();
    const wait=async(ms=90)=>page.waitForTimeout(ms);
    const fit=async()=>assert.deepEqual(await page.evaluate(()=>[document.documentElement.scrollWidth<=innerWidth+1,
      ...[...document.querySelectorAll('.desk-entry, .desk-top, .desk-panel, .desk-tab, #modal[open], .desk-form, #modal[open] #modal-body')]
      .filter(el=>el.scrollWidth>el.clientWidth+2).map(el=>[el.className,el.scrollWidth,el.clientWidth])]),[true]);
    const size=async(width,height=width<720?844:920)=>{await page.setViewportSize({width,height});await wait();await fit()};
    const shot=async name=>{
      if (!process.env.QINGYAN_SHOTS) return;
      await $('#toast').waitFor({state:'hidden',timeout:4800});
      await page.evaluate(()=>window.scrollTo(0,0));await wait(230);
      await page.screenshot({path:path.join(process.env.QINGYAN_SHOTS,name+'.png')});
    };
    const post=async(selector,expected=200)=>{
      const pending=page.waitForResponse(r=>r.url()===origin+'/api');
      await click(selector);
      const resp=await pending;
      const data=await resp.json();
      assert.equal(resp.status(),expected,data.error);await wait();
      return data;
    };
    const save='.modal-actions .primary',cancel='#close',field=k=>$('#modal-body [name='+k+']');
    const rows=$('.desk-entry');
    const open=async phrase=>{await rows.filter({hasText:phrase}).first().locator('.desk-edit').click();await fit()};
    const section=async key=>{await click('[data-desk='+key+']');await fit()};
    await page.goto(origin+'/admin/');
    await $('#token').fill('testonly');await post('#enter');
    await click('[data-view=desk]');await fit();
    assert.equal(await rows.count(),3);
    await shot('desk-window');
    for (const width of [1024,881,880,740,720,430,390,360,320]) await size(width);
    await size(390);await shot('desk-window-mobile');
    await open('雨声停下');await field('text').fill('一起录下了雨后的声音。');
    await field('brief').fill('录下雨声');await field('pinned').check();
    let result=await post(save);
    assert.equal(result.continuity.window[2].brief,'录下雨声');
    assert.equal(result.continuity.window[2].pinned,true);
    await click('[data-sub=recent]');await fit();assert.equal(await rows.count(),1);
    await open('空弦');await field('text').fill('周末练空弦和节拍。');await post(save);
    await click('[data-sub=clips]');await open('树梢');
    await field('assistant').fill('一个跟风有关的名字。');
    result=await post(save);
    assert.equal(result.continuity.clips[0].assistant,'一个跟风有关的名字。');
    await open('树梢');await field('text').fill('改成林间的风');
    result=await post(save);
    assert.equal(result.continuity.clips[0].text,'改成林间的风');
    assert(result.messages.some(x=>x.text.includes('树梢')));
    await section('work');
    await size(1366,1000);await shot('desk-work');
    await size(390);await shot('desk-work-mobile');
    await open('前奏');await shot('desk-editor-mobile');
    await field('progress').fill('只确认了一句旋律');
    await field('next').fill('再听一遍');
    await field('priority').selectOption('4');
    result=await post(save);
    assert.equal(result.continuity.work[0].progress,'只确认了一句旋律');
    await click('#desk-add');await field('title').fill('整理 <img src=x onerror=alert(1)> 草稿');
    await field('text').fill('管理员自定义任务');await field('pinned').check();
    result=await post(save);
    assert.equal(result.continuity.work.length,4);
    assert.equal(await $('.desk-entry img').count(),0);
    await $('.desk-tools input').fill('自定义');assert.equal(await rows.count(),1);
    await post('.desk-actions button:first-of-type');
    assert((await rows.first().innerText()).includes('已完成'));
    await open('管理员自定义');await click('.desk-remove');await post('.modal-actions .danger');
    assert.equal(await rows.count(),0);
    await section('watch');await size(320);await open('第一次合奏');await fit();await click(cancel);
    await size(390);await shot('desk-watch-mobile');await open('第一次合奏');
    await field('outreach').check();
    await field('cooldown').fill('48');
    await field('expiresAt').fill('2020-03-05T18:00');
    await post(save,400);assert(await $('.desk-error').isVisible());
    assert.equal(await field('cooldown').inputValue(),'48');
    await field('expiresAt').fill('');await field('dueAt').fill('2027-01-02T18:30');
    result=await post(save);
    assert.equal(result.continuity.watch[0].dueAt,Date.parse('2027-01-02T18:30+08:00'));
    assert.equal(result.continuity.watch[0].outreach,true);
    await size(1366);await open('第一次合奏');await shot('desk-watch-editor');
    await field('status').selectOption('paused');await post(save);
    await $('.desk-tools select').selectOption('paused');assert.equal(await rows.count(),1);
    await click('[data-view=schedule]');await $('[name=summaryWindow]').fill('2');
    result=await post('.actions .primary');
    assert.equal(result.continuity.window.length,2);assert.equal(result.continuity.recent.length,2);
    await click('[data-view=desk]');await section('window');assert.equal(await rows.count(),2);
    await click('[data-sub=recent]');await click('#desk-add');await field('text').fill('补一段新的近期记忆。');
    await post(save);await fit();
    assert.equal(await rows.count(),3);
    assert.equal(errors.length,0);
    await click('#logout');assert.equal(await $('.desk-entry').count(),0);
    assert.equal(await page.evaluate(()=>localStorage.length+sessionStorage.length),0);
    console.log('Memory desk: desktop/mobile, edit, corrections, reflow, status, timestamps, validation, safety and deletion passed.');
  } finally {
    if (browser) await browser.close();
    svc.kill();
  }
}
main().catch(e=>{console.error(e);process.exitCode=1});
