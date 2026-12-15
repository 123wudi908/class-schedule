const test = require('node:test')
const assert = require('node:assert/strict')
const odd = require('../shared/cases/odd-friday.json')
const table = require('../shared/cases/timetable.json')
const terms = require('../shared/cases/terms.json')
const responses = require('../shared/cases/responses.json')

// 仅核对合成样例中出现的字段形式。
function project(row) {
  const sections = row.oldjc
    ? Array.from({length: 12}, (_, i) => i + 1).filter(n => row.oldjc & (1 << (n - 1)))
    : (row.jcs || row.jcor).split('-').map(Number)
  const weeks = row.zcd.split(',').flatMap(part => {
    const [, a, b = a, parity] = /^(\d+)(?:-(\d+))?周(?:\(([单双])\))?$/.exec(part)
    return Array.from({length: b - a + 1}, (_, i) => Number(a) + i)
      .filter(w => !parity || w % 2 === Number(parity === '单'))
  })
  return {
    name: row.kcmc, teacher: row.xm, room: row.cdmc, day_of_week: Number(row.xqj),
    start_section: sections[0], end_section: sections.at(-1), weeks
  }
}

test('all fields, section precedence and week expansion', () => {
  for (const fixture of [odd, table]) {
    assert.deepEqual(fixture.raw.kbList.map(project), fixture.expected)
  }
})

function weekAt(start, date) {
  // Count calendar days without applying the machine's time zone.
  assert.equal(new Date(start).getUTCDay(), 1)
  const days = (Date.parse(date) - Date.parse(start)) / 86400000
  return days < 0 ? null : Math.floor(days / 7) + 1
}

test('visible courses and overlapping sections across New Year and Monday', () => {
  for (const {date, week, visible, conflicts} of table.checks) {
    assert.equal(weekAt(table.start, date), week)
    const day = new Date(date).getUTCDay() || 7
    const courses = table.expected.filter(c => c.day_of_week === day && c.weeks.includes(week))
    assert.deepEqual(courses.map(c => c.name), visible, date)
    const pairs = courses.flatMap((a, i) => courses.slice(i + 1)
      .filter(b => a.start_section <= b.end_section && b.start_section <= a.end_section)
      .map(b => [a.name, b.name]))
    assert.deepEqual(pairs, conflicts, date)
  }
})

test('next course starts strictly later, including during a break', () => {
  const starts = table.expected.flatMap(c => c.weeks.map(w => {
    const offset = (w - 1) * 7 + c.day_of_week - 1
    const date = new Date(Date.parse(table.start) + offset * 86400000).toISOString().slice(0, 10)
    const block = table.sectionTimes.find(([a,b]) => a <= c.start_section && c.start_section <= b)
    return {name: c.name, at: date + 'T' + block[2]}
  })).sort((a,b) => a.at.localeCompare(b.at))
  for (const {now, expected} of table.nextChecks) {
    assert.deepEqual(starts.find(c => c.at > now) ?? null, expected, now)
  }
})

test('manual semester selection, confirmation and independent week origins', () => {
  for (const {date, manual, marked, saved, suggested, expected} of terms.checks) {
    const selected = manual || (marked && saved && marked !== saved ? null : marked || saved)
    assert.ok(terms.starts[suggested])
    assert.deepEqual({
      selected, confirm: !selected,
      week: selected ? weekAt(terms.starts[selected], date) : null
    }, expected, date)
  }
})

test('preview, empty result, malformed payloads and refresh failures', () => {
  for (const {event, raw, cached, expected} of responses) {
    let result = event
    if (!event) {
      if (!Array.isArray(raw?.kbList) || raw.kbList.some(row =>
        !row?.kcmc?.trim() || !/^[1-7]$/.test(row.xqj) ||
        !(row.oldjc || row.jcs || row.jcor) || !(row.zcd || row.oldzc)
      )) result = 'invalid'
      else if (raw.kbList.length) result = 'preview'
      else result = cached ? 'confirmEmpty' : 'empty'
    }
    assert.deepEqual({result, keepCache: cached, relogin: event === 'sessionExpired'}, expected)
  }
})
