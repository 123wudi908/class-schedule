const test = require('node:test')
const assert = require('node:assert/strict')
const x = require('../shared/cases/odd-friday.json')
test('oldjc and jcs agree even when jcor is broader', () => {
  const row = x.raw.kbList[0]
  const c = x.expected[0]
  const secs = Array.from({length: 12}, (_, i) => i + 1)
    .filter(n => Number(row.oldjc) & (1 << (n - 1)))
  assert.deepEqual(secs, [3, 4])
  assert.equal(row.jcs, '3-4')
  assert.equal(row.jcor, '1-4')
  assert.deepEqual([c.start_section, c.end_section], secs)
  assert.equal(c.day_of_week, Number(row.xqj))
  assert.deepEqual(c.weeks, [1, 3, 5])
})
test('fixed dates and expected visibility agree', () => {
  const c = x.expected[0]
  for (const {date, week, visible} of x.checks) {
    const days = (Date.parse(date) - Date.parse(x.start)) / 86400000
    assert.equal(Math.floor(days / 7) + 1, week)
    assert.equal(days % 7 + 1 === c.day_of_week && c.weeks.includes(week), visible)
  }
})
