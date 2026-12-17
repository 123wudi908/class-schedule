// 离线 UI 回归。合成占位图不包含任何扫码内容。
const {chromium} = require('playwright')
const fs = require('node:fs')
const path = require('node:path')
const {pathToFileURL} = require('node:url')
const {execFileSync} = require('node:child_process')
const assert = require('node:assert/strict')
const root = path.resolve(__dirname,'..')
const week = JSON.parse(execFileSync(path.join(root,'desktop/src-tauri/target/debug/examples/week.exe'),['7']))
async function run(){
  const browser = await chromium.launch({channel:'msedge',args:['--allow-file-access-from-files','--disable-background-networking']})
  try {
    const page = await browser.newPage({viewport:{width:1120,height:800},offline:true})
    const errors = []
    page.on('pageerror',e=>errors.push(e.name))
    page.setDefaultTimeout(4000)
    await page.addInitScript(w=>{
      window.calls=[]
      window.phase='Waiting'
      window.__TAURI__={core:{invoke:async(cmd,args)=>{
        if(cmd==='academic' && args.action.kind==='Restore')return {kind:'View',saved:[{year:2026,term:3}],term:{year:2026,term:3},updated:'test',view:w,count:1,start:w.dates[0]}
        if(cmd!=='login_action')throw Error('未知命令')
        const a=args.action
        if(a==='Restore')return {phase:'Idle',generation:1}
        window.calls.push(a)
        if(a==='Logout'||a==='Cancel')return {phase:'Idle'}
        if(a==='Read')return {phase:window.phase,generation:1}
        const canvas=document.createElement('canvas')
        canvas.width=canvas.height=224
        const ctx=canvas.getContext('2d')
        ctx.fillStyle='#dfe7e4'
        for(let i=0;i<24;i++)for(let j=0;j<24;j++)if((i*31+j*17+i*j)%7<3)ctx.fillRect(16+i*8,16+j*8,8,8)
        ctx.fillStyle='#fff';ctx.fillRect(0,90,224,44)
        ctx.fillStyle='#0f6b5c';ctx.font='bold 15px Microsoft YaHei';ctx.textAlign='center'
        ctx.fillText('模拟图片 · 不可扫码',112,118)
        return {phase:'Waiting',image:canvas.toDataURL()}
      }}}
    },week)
    await page.goto(pathToFileURL(path.join(root,'desktop/dist/index.html')).href)
    await page.waitForSelector('.live')
    assert.equal(await page.evaluate(()=>calls.length),0)
    await page.click('#login')
    await page.waitForFunction(()=>document.querySelector('#qr-box img')?.naturalWidth>0)
    const dir=path.join(root,'dist/M2.1')
    fs.mkdirSync(dir,{recursive:true})
    await page.screenshot({path:path.join(dir,'login-mock.png')})
    await page.keyboard.press('ArrowRight')
    assert.equal(await page.inputValue('#week'),'7')
    await page.click('#refresh-code')
    await page.keyboard.press('Escape')
    await page.waitForTimeout(550)
    assert.equal(await page.evaluate(()=>calls.at(-1)),'Cancel')
    assert.equal(await page.locator('#qr-box img').count(),0)
    await page.click('#login')
    for(const [phase,msg] of [['NetworkError','网络'],['Expired','过期'],['Cancelled','取消'],['Scanned','已扫码'],['Authenticating','正在认证']]){
      await page.evaluate(v=>window.phase=v,phase)
      await page.waitForFunction(v=>document.querySelector('#auth').innerText.includes(v),msg)
      if(!['Scanned','Authenticating'].includes(phase))await page.click('#refresh-code')
    }
    await page.evaluate(()=>window.phase='Success')
    await page.waitForSelector('#auth',{state:'hidden'})
    assert.equal(await page.innerText('#identity'),'已登录')
    assert(await page.isHidden('#demo'))
    await page.setViewportSize({width:760,height:560})
    assert(await page.evaluate(()=>document.querySelector('header').scrollWidth<=innerWidth))
    await page.click('#login')
    await page.waitForFunction(()=>document.querySelector('#login').textContent==='微信登录')
    for(let i=0;i<30;i++){await page.click('#login');await page.click('#auth-close')}
    await page.waitForTimeout(500)
    assert.equal(await page.evaluate(()=>calls.at(-1)),'Cancel')
    assert.deepEqual(errors,[])
    console.log('通过：空闲、模拟图片、换码、快捷键隔离、取消、异常重试、确认、退出、窄屏与连续开关 30 次')
  } finally {await browser.close()}
}
run().catch(e=>{console.error(e);process.exitCode=1})
