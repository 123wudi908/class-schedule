// 可选的离线浏览器回归。实际 Rust 输出经内存适配器送到前端，无网络服务。
const {chromium} = require('playwright')
const {execFileSync} = require('node:child_process')
const {pathToFileURL} = require('node:url')
const path = require('node:path')
const fs = require('node:fs')
const assert = require('node:assert/strict')
const root = path.resolve(__dirname,'..')
const exe = path.join(root,'desktop/src-tauri/target/debug/examples/week.exe')
const frames = [6,7,8,17].map(w => JSON.parse(execFileSync(exe,[String(w)],{encoding:'utf8'})))
const captures = path.join(__dirname,'screenshots')
fs.mkdirSync(captures,{recursive:true})
async function run() {
  const browser = await chromium.launch({channel:process.env.BROWSER_CHANNEL || 'msedge',
    args:['--allow-file-access-from-files','--disable-background-networking']})
  try {
    const page = await browser.newPage({viewport:{width:1120,height:800},offline:true})
    const errors = []
    page.on('pageerror',e => errors.push(e.message))
    await page.addInitScript(data => {
      window.__TAURI__ = {core:{invoke:async (command,args) => {
        if (command === 'course_detail') return data.flatMap(x=>x.courses).find(x=>x.id===args.id)
        if (command === 'read_week' || command === 'reset_demo') return data.find(x=>x.week===(args?.week??7))
        throw Error(command)
      }}}
    },frames)
    await page.goto(pathToFileURL(path.join(root,'desktop/dist/index.html')).href)
    page.setDefaultTimeout(4000)
    await page.waitForSelector('.live')
    assert.equal(await page.locator('.course').count(),frames[1].courses.length)
    assert.equal(await page.locator('.live b').innerText(),'数据结构')
    assert.equal(await page.locator('#up').innerText(),'设计基础')
    assert.equal(await page.locator('.conflict').count(),2)
    await page.screenshot({path:path.join(captures,'week.png')})
    await page.locator('.conflict').first().click()
    await page.waitForSelector('dialog[open]')
    assert.equal(await page.locator('#name').innerText(),'创新实践')
    await page.screenshot({path:path.join(captures,'detail.png')})
    await page.keyboard.press('Escape')
    await page.locator('.conflict').last().click()
    assert.equal(await page.locator('#name').innerText(),'摄影基础')
    await page.keyboard.press('Escape')
    for (const [button,week] of [['prev',6],['today',7],['next',8]]) {
      await page.click('#'+button)
      assert.equal(await page.inputValue('#week'),String(week))
    }
    await page.selectOption('#week','17')
    assert(await page.isVisible('#empty'))
    await page.click('#reset')
    await page.click('[value=reset]')
    assert.equal(await page.inputValue('#week'),'7')
    await page.setViewportSize({width:760,height:560})
    await page.locator('.course').last().scrollIntoViewIfNeeded()
    assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth))
    assert.deepEqual(errors,[])
    console.log('通过：周视图、进行中、下一节、冲突详情、切周、空周、重置交互、小窗口')
  } finally { await browser.close() }
}
run().catch(error=>{ console.error(error); process.exitCode=1 })
