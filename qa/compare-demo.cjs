// 在 next/ 执行。传入已编译的 Kotlin 导出器和 Rust week 示例路径。
const {execFileSync} = require('node:child_process')
const assert = require('node:assert/strict')
const [, , classpath, rust] = process.argv
assert(classpath && rust, '请传入 JVM 类路径与 Rust week 示例程序的路径')
function read(program, args) {
  return JSON.parse(execFileSync(program, args, {encoding:'utf8'}))
}
const kotlin = read('java', ['-Dfile.encoding=UTF-8', '-cp', classpath, 'com.local.coursetable.preview.ExportDemoKt'])
assert.equal(kotlin.length, 30)
let total = 0
for (let week=1; week<=30; week++) {
  const data = read(rust, [String(week)])
  const rows = data.courses.map(c => [c.name, c.teacher, c.room, c.dayOfWeek, c.startSection, c.endSection,
    c.weeks, c.ongoing, c.conflict, c.startRow, c.endRow, c.column, c.columns])
  assert.deepEqual([data.week, data.dates, rows, data.next?.name ?? null, data.next?.at ?? null], kotlin[week-1])
  total += rows.length
}
console.log('双端一致：30 周，' + total + ' 条课程显示记录')
