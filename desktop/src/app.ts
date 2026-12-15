import {readWeek, detail, reset, type Week, type Card} from './bridge.js'
import {academic} from './academic.js'

const get = <T extends HTMLElement = HTMLElement>(selector: string) => document.querySelector<T>(selector)!
const grid = get('#grid')
const picker = get<HTMLSelectElement>('#week')
const modal = get<HTMLDialogElement>('#detail')
const confirmReset = get<HTMLDialogElement>('#confirm')
const days = ['一','二','三','四','五','六','日']
let selected = 0
let request = 0
let personal = false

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
    const c = personal ? card : await detail(card.id)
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
  const undated=personal && !w.dates[0]
  get('#clock').textContent = (personal?'':'演示时间　') + w.now.replace('T',' ') + (undated?'':w.currentWeek ? ' · 第 ' + w.currentWeek + ' 周' : ' · 未开学')
  get<HTMLButtonElement>('#today').disabled = undated || !!(w.currentWeek && w.currentWeek>30)
  get('#up').textContent = undated?'请设置开学日期':w.next?.name ?? '暂无后续课程'
  get('#when').textContent = w.next ? w.next.at.slice(5).replace('T',' ') + '　' + w.next.room : ''
  get('#empty').hidden = !!w.courses.length
  report(w.warnings.join(' · '))
  updateGrid(w)
}

let cells: HTMLElement[][] = []
let slots = ''
let visible: Week | undefined
const buttons = new Map<number, {key: string, node: HTMLButtonElement}>()

grid.onclick = event => {
  const button = event.target instanceof Element ? event.target.closest<HTMLButtonElement>('.course') : null
  if (!button || !visible) return
  const c = visible.courses.find(card => card.id === Number(button.dataset.id))
  if (c) show(c, visible.dates[c.dayOfWeek-1] ?? '')
}

function buildGrid(w: Week) {
  const fragment = document.createDocumentFragment()
  fragment.append(el('span','节次','corner'))
  cells = []
  days.forEach((day) => {
    const head = el('div','周' + day, 'day')
    head.append(el('span'))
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
  grid.style.setProperty('--rows',String(w.sectionTimes.length))
  grid.replaceChildren(fragment)
  buttons.clear()
}

function updateGrid(w: Week) {
  visible = w
  const signature = JSON.stringify(w.sectionTimes)
  if (slots !== signature) {
    buildGrid(w)
    slots = signature
  }
  grid.querySelectorAll('.day').forEach((head,i) => {
    const date = w.dates[i]
    head.classList.toggle('active',date === w.now.slice(0,10))
    head.lastElementChild!.textContent = date?.slice(5).replace('-','/') ?? ''
  })
  const ids = new Set(w.courses.map(c => c.id))
  for (const [id, entry] of buttons) {
    if (!ids.has(id)) {
      entry.node.remove()
      buttons.delete(id)
    }
  }
  for (const c of w.courses) {
    const day = c.dayOfWeek-1
    const key = JSON.stringify(c)
    const old = buttons.get(c.id)
    if (old?.key === key) continue
    old?.node.remove()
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
    button.dataset.id = String(c.id)
    buttons.set(c.id, {key, node: button})
    cell.append(button)
  }
  // 保持同格冲突课的键盘和读屏顺序。
  for (const c of w.courses) {
    if (c.columns > 1) {
      const button = buttons.get(c.id)!.node
      button.parentElement!.append(button)
    }
  }
}

const study = academic(p=>{
  ++request
  personal=!!p
  get('#demo').textContent=p?'真实课表':'演示课表'
  get('#demo').classList.toggle('personal',personal)
  get('#reset').hidden=personal
  if(p){
    get('#empty').textContent=p.count?'本周暂无课程':'该学期暂无课程'
    render(p.view)
  }else{
    modal.close()
    confirmReset.close()
    for(const id of ['#name','#status','#detail dl','#up','#when','#clock','#range'])get(id).textContent=''
    grid.replaceChildren()
    cells=[]
    buttons.clear()
    slots=''
    selected=0
    visible=undefined
    get('#empty').textContent='本周暂无课程'
    get('#empty').hidden=true
    report('')
    void load(null)
  }
},()=>selected)

async function load(week: number | null, restart = false) {
  if(personal)return study.browse(week)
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
  if (document.querySelector('dialog[open]') || event.target === picker || event.altKey || event.ctrlKey) return
  if (event.key === 'ArrowLeft') get('#prev').click()
  if (event.key === 'ArrowRight') get('#next').click()
  if (event.key === 'Home') get('#today').click()
}
load(null)
