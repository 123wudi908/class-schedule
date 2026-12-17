// 只用内存模拟 IPC，不读真实会话或个人课表。
const {chromium}=require('playwright')
const {execFileSync}=require('node:child_process')
const path=require('node:path')
const {pathToFileURL}=require('node:url')
const assert=require('node:assert/strict')
const root=path.resolve(__dirname,'..')
async function run(){
  const browser=await chromium.launch({channel:'msedge',args:['--allow-file-access-from-files']})
  try{
    const page=await browser.newPage({offline:true,viewport:{width:980,height:760}})
    page.setDefaultTimeout(3500)
    const errors=[]
    page.on('pageerror',e=>errors.push(e.message))
    await page.addInitScript(w=>{
      const first={year:2026,term:3}, other={year:2026,term:12}
      window.fetches=0
      window.__TAURI__={core:{invoke:async(cmd,a)=>{
        if(cmd==='login_action' && a.action==='Restore')return {phase:sessionStorage.saved?'Pending':'Idle',generation:1}
        if(cmd==='login_action')return {phase:a.action==='Logout'?'Idle':'Success',generation:1}
        if(cmd!=='academic')throw Error(cmd)
        const action=a.action
        if(action.kind==='Restore' && !sessionStorage.saved || action.kind==='Clear')return {kind:'Empty'}
        if(action.kind==='Resume')throw '网络连接失败'
        if(action.kind==='Apply')sessionStorage.saved='1'
        if(action.kind==='Terms')return {kind:'Terms',options:{years:[2026],terms:[3,12],marked:fetches?other:first,suggested:other}}
        if(action.kind==='Fetch'){
          if(++fetches===2)throw '网络连接失败'
          return {kind:'Ready',confirm:fetches>2}
        }
        if(action.kind==='Cancel')return {kind:'Cancelled'}
        return {kind:'View',saved:[first],updated:'12-15 11:00',term:first,start:null,count:1,view:{...w,dates:Array(7).fill(null),week:action.week??1,currentWeek:null,next:null,courses:[{...w.courses[0],name:'合成课程',ongoing:false}]}}
      }}}
    },JSON.parse(execFileSync(path.join(root,'desktop/src-tauri/target/debug/examples/week.exe'),['7'])))
    await page.goto(pathToFileURL(path.join(root,'desktop/dist/index.html')).href)
    await page.click('#login')
    await page.click('#query')
    assert.equal(await page.inputValue('#term'),'3')
    assert.equal(await page.evaluate(()=>fetches),0)
    await page.click('#submit-term')
    await page.waitForSelector('#demo.personal')
    assert.equal(await page.innerText('#up'),'请设置开学日期')
    await page.click('#next')
    assert.equal(await page.inputValue('#week'),'2')
    await page.click('.course')
    assert.equal(await page.innerText('#name'),'合成课程')
    await page.keyboard.press('Escape')
    await page.click('#refresh')
    await page.waitForSelector('#study-status.failure')
    assert.equal(await page.innerText('.course b'),'合成课程')
    await page.click('#query')
    assert.equal(await page.inputValue('#term'),'')
    await page.selectOption('#year','2026')
    await page.selectOption('#term','12')
    await page.click('#submit-term')
    await page.click('#keep')
    assert.equal(await page.innerText('.course b'),'合成课程')
    await page.reload()
    await page.waitForSelector('.course')
    await page.waitForSelector('#study-status.failure')
    assert.equal(await page.innerText('#identity'),'登录状态待确认')
    assert.equal(await page.evaluate(()=>fetches),0)
    await page.click('#refresh')
    assert.equal(await page.innerText('#identity'),'已登录')
    assert.equal(await page.innerText('#study-status'),'更新成功')
    await page.click('#reset')
    await page.keyboard.press('Escape')
    assert.equal(await page.innerText('.course b'),'合成课程')
    await page.click('#login')
    await page.waitForSelector('#empty')
    assert(await page.isHidden('#demo'))
    assert(!await page.evaluate(()=>document.body.textContent.includes('合成课程')))
    assert.deepEqual(errors,[])
    console.log('学期确认、冲突、离线恢复、切周、详情、刷新失败保护、空表保留与注销隔离通过')
  }finally{await browser.close()}
}
run().catch(e=>{console.error(e);process.exitCode=1})
