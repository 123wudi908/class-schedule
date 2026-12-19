// Synthetic IPC only, without any personal files or network requests.
const {chromium}=require('playwright')
const {pathToFileURL}=require('node:url')
const path=require('node:path')
const assert=require('node:assert/strict')
async function run(){
  const browser=await chromium.launch({channel:'msedge',args:['--allow-file-access-from-files','--disable-background-networking']})
  try{
    const page=await browser.newPage({offline:true,viewport:{width:1120,height:800}})
    page.setDefaultTimeout(4000)
    const errors=[]
    page.on('pageerror',e=>errors.push(e.message))
    await page.addInitScript(()=>{
      const term={year:2026,term:3}
      const c={name:'示例课程',id:1,teacher:'教师',room:'101',info:{campus:'3',campusName:'校区',personal:false,classId:'demo',adjusted:true},
        dayOfWeek:1,startSection:1,endSection:2,weeks:[1,3],startTime:'08:10',endTime:'09:50',startRow:0,endRow:0,column:0,columns:1}
      const times=Array.from({length:12},(_,i)=>[i+1,i+1,String(8+i).padStart(2,'0')+':10',String(8+i).padStart(2,'0')+':50'])
      const grid=times.filter((_,i)=>i%2===0).map(([a,b,t],i)=>[a,b+1,t,times[i*2+1][3]])
      const meta={official:{3:times},custom:null,mondays:['2026-08-31','2026-09-07','2026-09-14'],note:'',exams:[{name:'模拟考试',time:'2026-09-01 10:00',at:'2026-09-01T10:00'}],changes:['新 · 示例课程']}
      window.files={}
      window.__TAURI__={core:{invoke:async(cmd,a)=>{
        if(cmd==='login_action')return {phase:'Pending',generation:1}
        if(cmd==='export_file'){window.files[a.kind]=a.content;return '已导出'}
        if(cmd==='windows_update')return ''
        if(cmd!=='academic')return
        const x=a.action
        if(x.kind==='Resume')return {kind:'Checked'}
        if(x.kind==='Adjustment')return {kind:'Records',lines:['原 101 现 203']}
        return {kind:'View',saved:[term],term,start:'2026-08-31',updated:'2026-08-31 08:59',count:1,all:[c],meta,defaults:grid,
          view:{sectionTimes:grid,week:x.week||1,currentWeek:1,now:'2026-08-31T09:00',dates:['2026-08-31','2026-09-01','2026-09-02','2026-09-03','2026-09-04','2026-09-05','2026-09-06'],courses:[c],warnings:[]}}
      }}}
    })
    await page.goto(pathToFileURL(path.join(__dirname,'../desktop/dist/index.html')).href)
    const click=t=>page.getByText(t,{exact:true}).first().click()
    const open=t=>page.locator('#content button').filter({hasText:t}).first().click()
    await page.waitForSelector('.course')
    assert.equal(await page.locator('#week option').count(),3)
    assert.equal(await page.locator('output strong').textContent(),'课间休息')
    await page.click('.course');await click('查看调课详情');await page.getByText('原 101 现 203').waitFor()
    await page.click('#dismiss-panel');await page.click('#preferences')
    assert.equal(await page.locator('#hours input').count(),24)
    await page.click('#close-settings')
    for(const title of ['考试安排','空闲时间','课表变更','自定义课程']){
      await page.click('#tools');await open(title)
      if(title==='考试安排')await page.getByText('模拟考试',{exact:false}).waitFor()
      if(title==='自定义课程'){
        await page.locator('#content input').first().fill('自习')
        await click('保存课程');await page.waitForSelector('#panel',{state:'hidden'})
      }else await page.click('#dismiss-panel')
    }
    await page.click('#tools')
    await open('导出图片');await open('导出日历')
    const files=await page.evaluate(()=>window.files)
    assert.ok(files.png.startsWith('iVBOR'))
    assert.equal(files.ics.split('BEGIN:VEVENT').length,3)
    await open('今日小窗');await page.waitForSelector('#agenda button');await page.click('#expand')
    await page.setViewportSize({width:760,height:560})
    assert.ok(await page.evaluate(()=>document.body.scrollWidth<=innerWidth))
    assert.deepEqual(errors,[])
    console.log('Windows tools UI passed')
  }finally{await browser.close()}
}
run().catch(e=>{console.error(e);process.exitCode=1})
