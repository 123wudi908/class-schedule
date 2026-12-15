import {readWeek, detail, reset, type Week, type Card} from './bridge.js'

const get = <T extends HTMLElement = HTMLElement>(selector: string) => document.querySelector<T>(selector)!
const grid = get('#grid')
const picker = get<HTMLSelectElement>('#week')
const modal = get<HTMLDialogElement>('#detail')
const confirmReset = get<HTMLDialogElement>('#confirm')
const days = ['一','二','三','四','五','六','日']
let selected = 0
let request = 0

function el<K extends keyof HTMLElementTagNameMap>(tag: K, text = '', cls = '') {
  const node = document.createElement(tag)
  node.textContent = text
  node.className = cls
  return node
}

function report(message: string) {
  get('#error span').textContent = message
  get('#error').hidden = !message
}

function tint(name: string) {
  let hue = 0
  for (const c of name) hue = (hue * 31 + c.charCodeAt(0)) % 6
  return 'tone' + hue
}

async function show(card: Card, date: string) {
  const token = ++request
  try {
    const c = await detail(card.id)
    if (request !== token) return
    get('#name').textContent = c.name
    get('#status').textContent = [date, '周' + days[c.dayOfWeek-1], card.ongoing ? '进行中' : '', card.conflict ? '时段冲突' : ''].filter(Boolean).join(' · ')
    const list = get('#detail dl')
    list.replaceChildren()
    for (const [key,value] of [
      ['节次', '第 ' + c.startSection + '–' + c.endSection + ' 节　' + c.startTime + '–' + c.endTime],
      ['教室', c.room], ['教师', c.teacher], ['周次', c.weeks.join('、') + ' 周']
    ]) list.append(el('dt',key), el('dd', value || '待定'))
    modal.showModal()
  } catch (error) { if (request === token) report(String(error)) }
}

function render(w: Week) {
  selected = w.week
  picker.value = String(selected)
  get<HTMLButtonElement>('#prev').disabled = selected === 1
  get<HTMLButtonElement>('#next').disabled = selected === 30
  get('#range').textContent = w.dates[0] ? w.dates[0].replaceAll('-','.') + ' — ' + w.dates[6]?.replaceAll('-','.') : '开学日期未设置'
  get('#clock').textContent = '演示时间　' + w.now.replace('T',' ') + (w.currentWeek ? ' · 第 ' + w.currentWeek + ' 周' : ' · 未开学')
  get('#up').textContent = w.next?.name ?? '暂无后续课程'
  get('#when').textContent = w.next ? w.next.at.slice(5).replace('T',' ') + '　' + w.next.room : ''
  get('#empty').hidden = !!w.courses.length
  report(w.warnings.join(' · '))
  const fragment = document.createDocumentFragment()
  fragment.append(el('span','节次','corner'))
  const cells: HTMLElement[][] = []
  days.forEach((day,i) => {
    const date = w.dates[i]
    const head = el('div','周' + day, 'day' + (date === w.now.slice(0,10) ? ' active' : ''))
    head.append(el('span',date?.slice(5).replace('-','/') ?? ''))
    fragment.append(head)
  })
  w.sectionTimes.forEach(([a,b,start,end], row) => {
    const slot = el('div','','slot')
    slot.append(el('b',a + '–' + b), el('time',start), el('time',end))
    fragment.append(slot)
    cells[row] = days.map(() => {
      const cell = el('div','','cell')
      fragment.append(cell)
      return cell
    })
  })
  for (const c of w.courses) {
    const day = c.dayOfWeek-1
    const button = el('button','', 'course ' + tint(c.name) + (c.ongoing ? ' live' : '') + (c.conflict ? ' conflict' : ''))
    const cell = cells[c.startRow][day]
    const stack = c.stack
    if (stack) {
      button.classList.add('stack')
      button.style.top = 'calc(' + 100*c.column/c.columns + '% + 2px)'
      button.style.height = 'calc(' + 100/c.columns + '% - 4px)'
    } else {
      button.style.left = 'calc(' + 100*c.column/c.columns + '% + 3px)'
      button.style.width = 'calc(' + 100/c.columns + '% - 6px)'
      button.style.height = 'calc(' + 100*(c.endRow-c.startRow+1) + '% - 6px)'
    }
    button.append(el('b',c.name), el('span',c.room || '教室待定'))
    if (!stack) button.append(el('span',c.teacher || '教师待定'))
    if (c.ongoing || c.conflict) {
      button.append(c.conflict ? el('i', c.ongoing ? '进行中 · 冲突' : '冲突') : el('em','进行中'))
    }
    button.title = [c.name,c.teacher,c.room,c.startTime+'–'+c.endTime].join(' · ')
    button.onclick = () => show(c, w.dates[day] ?? '')
    cell.append(button)
  }
  grid.style.setProperty('--rows',String(w.sectionTimes.length))
  grid.replaceChildren(fragment)
}

async function load(week: number | null, restart = false) {
  const token = ++request
  try {
    const w = await (restart ? reset() : readWeek(week))
    if (token === request) render(w)
  } catch (error) {
    if (token === request) {
      picker.value = String(selected)
      if (!selected) grid.replaceChildren()
      report('课表读取失败 · ' + String(error))
    }
  }
}
for (let n=1; n<=30; n++) picker.add(new Option('第 ' + n + ' 周',String(n)))
picker.onchange = () => load(Number(picker.value))
get('#prev').onclick = () => load(selected-1)
get('#next').onclick = () => load(selected+1)
get('#today').onclick = () => load(null)
get('#retry').onclick = () => load(selected || null)
get('#reset').onclick = () => { confirmReset.returnValue = ''; confirmReset.showModal() }
confirmReset.onclose = () => { if (confirmReset.returnValue === 'reset') load(null,true) }
document.onkeydown = (event) => {
  if (modal.open || confirmReset.open || event.target === picker || event.altKey || event.ctrlKey) return
  if (event.key === 'ArrowLeft') get('#prev').click()
  if (event.key === 'ArrowRight') get('#next').click()
  if (event.key === 'Home') get('#today').click()
}
load(null)
