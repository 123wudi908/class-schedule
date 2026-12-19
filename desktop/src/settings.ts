import type {academic} from './academic.js'
import type {Week} from './bridge.js'

const get = <T extends HTMLElement = HTMLButtonElement>(id:string) => document.getElementById(id) as T
const theme = get<HTMLSelectElement>('theme')
const teachers = get<HTMLInputElement>('show-teachers')
const system = matchMedia('(prefers-color-scheme: dark)')
const dialog = get<HTMLDialogElement>('settings')
const message = get<HTMLElement>('hours-message')
const save = get('save-hours')
const defaults = get('default-hours')
const hours = get<HTMLElement>('hours')
const form = get<HTMLFormElement>('hours-form')

function applyAppearance() {
  const dark = theme.value === 'dark' || (theme.value === 'auto' && system.matches)
  document.documentElement.dataset.theme = dark ? 'dark' : 'light'
  document.documentElement.classList.toggle('hide-teachers', !teachers.checked)
}
function remember() {
  applyAppearance()
  try {
    localStorage.setItem('appearance', JSON.stringify({theme:theme.value,teachers:teachers.checked}))
    get('theme-error').hidden=true
  } catch { get('theme-error').hidden=false }
}
try {
  const saved = JSON.parse(localStorage.getItem('appearance') || '{}')
  if (['auto','light','dark'].includes(saved.theme)) theme.value = saved.theme
  teachers.checked = saved.teachers !== false
} catch { /* 无可用偏好时沿用系统主题 */ }
theme.onchange = teachers.onchange = remember
system.addEventListener('change',applyAppearance)
applyAppearance()

type Slots = Week['sectionTimes']
function fill(slots:Slots) {
  hours.replaceChildren()
  for(const [a,b,start,end] of slots){
    const row = document.createElement('div')
    row.className='hours-row'
    const label=document.createElement('span')
    label.textContent=a+'–'+b
    row.append(label)
    for (const [name,value] of [['上课',start],['下课',end]]) {
      const input=document.createElement('input')
      input.type='time'
      input.value=value
      input.required=true
      input.setAttribute('aria-label',label.textContent+' 节'+name)
      row.append(input)
    }
    hours.append(row)
  }
}
function note(text:string,error=false){
  message.textContent=text
  message.classList.toggle('failure',error)
}
export function settings(study:ReturnType<typeof academic>){
  let saving=false
  const opener=get('preferences')
  get('close-settings').onclick=()=>dialog.close()
  dialog.oncancel=e=>{if(saving)e.preventDefault()}
  opener.onclick=()=>{
    const p=study.current()
    get('no-hours').hidden=!!p
    get('term-settings').hidden=!p
    note('')
    save.disabled=true
    if(p){
      const {term}=p
      get('hours-term').textContent=term.year+'–'+(term.year+1)+' 学年 · 第 '+(term.term===3?1:2)+' 学期'
      const official=p.meta?.official[p.all?.[0]?.info.campus]
      let times=p.meta?.custom??official??p.view.sectionTimes
      fill(times)
      defaults.onclick=()=>{
        times=official??p.defaults
        fill(times)
        note('已填入默认时间，保存后生效')
        save.disabled=false
      }
      form.oninput=()=>{note('');save.disabled=false}
      form.onsubmit=async e=>{
        e.preventDefault()
        if(saving || save.disabled)return
        const inputs=Array.from(hours.querySelectorAll('input'))
        const slots:Slots=times.map(([a,b],i)=>[a,b,inputs[2*i].value,inputs[2*i+1].value])
        for(const [i,[a,b,start,end]] of slots.entries()){
          const overlap=i>0 && start<slots[i-1][3]
          if(start>=end || overlap){
            note('第 '+a+'–'+b+' 节'+(overlap?'与上一时段重叠':'下课时间需晚于上课时间'),true)
            inputs[i*2+(overlap?0:1)].focus()
            return
          }
        }
        saving=true
        const locked=[...inputs,defaults,get('close-settings'),save]
        locked.forEach(control=>control.disabled=true)
        try {
          await study.saveHours(term,slots)
          note('已保存，本学期课表已更新')
        } catch(error) {
          note(error instanceof Error?error.message:typeof error==='string'?error:'保存失败，请重试',true)
        } finally {
          saving=false
          locked.forEach(control=>control.disabled=false)
          save.disabled=!message.classList.contains('failure')
        }
      }
    }
    dialog.showModal()
  }
  dialog.onclose=()=>{
    hours.replaceChildren()
    form.onsubmit=defaults.onclick=null
    get('hours-term').textContent=''
  }
  return dialog
}
