// 从旧版离线测试提取模拟时钟与 DOM，不触发 boot、客户端或请求。
const fs = require('node:fs')
const path = require('node:path')
const vm = require('node:vm')
const assert = require('node:assert/strict')
const root = path.resolve(__dirname, '../..')
const read = file => fs.readFileSync(path.join(root, file), 'utf8')
const script = read('recon/redesign/verify-frontend-regressions.js')
const harness = script.slice(script.indexOf('function harness('), script.indexOf('function course('))
const h = vm.runInNewContext(harness + '\nharness()', {vm, source:read('static/app.js')})
const mobile = require(path.join(root, 'android-work/course-table-android/static/schedule-ui.js'))
const courses = Array.from({length:42}, (_, i) => ({
  name:'模拟' + i, day_of_week:i%7+1, weeks:[6],
  start_section:1+2*Math.floor(i/7), end_section:2+2*Math.floor(i/7)
}))
h.setCourses(courses)
const times = Array.from({length:6}, (_, i) => [2*i+1, 2*i+2])
function measure(label, layout) {
  for (let i=0;i<100;i++) assert.equal(layout().length,42)
  const samples = []
  for (let i=0;i<5;i++) {
    const start = performance.now()
    let count = 0
    for (let j=0;j<1000;j++) count += layout().length
    samples.push(Number((performance.now()-start).toFixed(3)))
    assert.equal(count,42000)
  }
  console.log(label, '每千次毫秒', samples, '中位数', [...samples].sort((a,b)=>a-b)[2])
}
measure('桌面 layoutWeek', h.run('layoutWeek'))
measure('安卓 layoutCourses', () => mobile.layoutCourses(courses,6,times))
