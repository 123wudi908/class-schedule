import {study, type Term, type Options, type Personal, type Week} from './bridge.js'
import {expired,restoreSession,verified} from './login.js'

const get = <T extends HTMLElement = HTMLButtonElement>(id:string) => document.getElementById(id) as T
const bar = get('study'), message = get('study-status')
const query = get('query'), refresh = get('refresh'), date = get('start-date')
const dialog = get<HTMLDialogElement>('semester'), empty = get<HTMLDialogElement>('empty-confirm')
const year = get<HTMLSelectElement>('year'), term = get<HTMLSelectElement>('term')
const monday = get<HTMLInputElement>('monday')
const label = (t:Term) => t.year+'–'+(t.year+1)+' 学年 · 第 '+(t.term===3?1:2)+' 学期'
const same = (a:Term|null,b:Term|null) => !!a && a.year===b?.year && a.term===b.term
const chosen = ():Term => ({year:Number(year.value),term:Number(term.value)})

export function academic(show:(p:Personal|null)=>void, selected:()=>number) {
  const saved=get<HTMLSelectElement>('saved')
  let generation = 0, serial = 0, navigation = 0
  let current:Personal|null = null
  let busy = false, dateOnly = false
  let clock:number|undefined
  let keepWeek:number|null = null
  query.hidden=true
  const call = (kind:string,args={}) => study(generation,{kind,...args})

  function pending(text = '', cancellable = false) {
    busy = !!text
    message.textContent = text
    message.classList.remove('failure')
    query.disabled = refresh.disabled = date.disabled = saved.disabled = get('reset').disabled = busy
    if(text)bar.hidden=false
    get('cancel-query').hidden = !cancellable
  }
  function fail(error:unknown) {
    pending()
    if (error === '登录失效，请重新扫码' || error === '会话已切换' || error === '请先微信登录') {
      expired()
      return
    }
    message.classList.add('failure')
    message.textContent = '更新失败 · ' + (typeof error==='string' ? error : '请稍后重试')
  }
  function publish(p:Personal) {
    current=p
    bar.hidden=false
    query.hidden=!generation
    query.textContent='查询其他学期'
    date.hidden=false
    refresh.hidden=!generation
    get('hide').hidden=!!generation
    saved.hidden=p.saved.length<2
    saved.replaceChildren(...p.saved.map((t,i)=>new Option(label(t),String(i),false,same(t,p.term))))
    get('demo').textContent=generation?'已缓存':'离线课表'
    date.textContent=p.start ? '开学 '+p.start : '设置开学日期'
    get('term-info').textContent=(saved.hidden?label(p.term)+' · ':'')+p.count+' 条课程 · '+p.updated+' 更新'
    show(p)
    clearTimeout(clock)
    clock=window.setTimeout(tick,60000-Date.now()%60000+50)
  }
  function tick(){
    if(!current)return
    clearTimeout(clock)
    if(!busy) void browse(selected() === current.view.currentWeek ? null : selected())
    else clock=window.setTimeout(tick,60000)
  }
  async function browse(week:number|null) {
    const id=serial, turn=++navigation
    try {
      const r=await call('View',{week})
      if(id===serial && turn===navigation && r.kind==='View') publish(r)
    }catch(e){if(id===serial && turn===navigation && !busy) {
      fail(e)
      clearTimeout(clock)
      clock=window.setTimeout(tick,60000)
    }}
  }
  async function saveHours(term:Term,slots:Week['sectionTimes']){
    if(busy)throw new Error('课表更新中，请稍后保存')
    if(!current || !same(term,current.term))throw new Error('请重新打开设置')
    const id=++serial
    pending('正在保存作息…')
    try {
      const reply=await call('Slots',{term,slots,week:selected()})
      if(id!==serial || reply.kind!=='View')throw new Error('课表已切换，请重新打开设置')
      ++navigation
      publish(reply)
    } finally {
      if(id===serial) pending()
    }
  }
  function populate(o:Options) {
    const old=current?.term??null
    const conflict=old && o.marked && !same(old,o.marked)
    const initial=conflict ? null : old??o.marked
    year.replaceChildren(new Option('选择学年',''),...o.years.map(y=>new Option(y+'–'+(y+1),String(y))))
    term.replaceChildren(new Option('选择学期',''),...o.terms.map(t=>new Option(t===3?'第一学期':'第二学期',String(t))))
    year.value=initial?String(initial.year):''
    term.value=initial?String(initial.term):''
    const notes=[o.marked?'学校标记为 '+label(o.marked):'学校未标记当前学期，请手动选择']
    if(conflict)notes.push('与当前课表不同，请核对后选择')
    if(o.suggested && !same(o.suggested,o.marked))notes.push('日期建议为 '+label(o.suggested)+'，仅供参考')
    get('suggestion').textContent=notes.join('。')
    edit(false)
  }
  function edit(only:boolean){
    dateOnly=only
    get('term-title').textContent=only?'设置开学日期':'查询本人课表'
    get('choices').hidden=only
    year.disabled=term.disabled=only
    get('submit-term').textContent=only?'应用日期':'确认查询'
    monday.value=(only || same(current?.term??null,chosen())) ? current?.start??'' : ''
    monday.setCustomValidity('')
    dialog.showModal()
  }
  function validate(){
    monday.setCustomValidity(monday.value && monday.valueAsDate?.getUTCDay()!==1?'请选择第一周的周一':'')
  }
  monday.oninput=validate
  year.onchange=term.onchange=()=>{
    monday.value=same(current?.term??null,chosen())?current?.start??'':''
    validate()
  }
  async function run(kind:string,args={}){
    if(busy)return
    const id=++serial
    pending(kind==='Resume'?(current?'正在确认登录及检查更新…':'正在确认登录…'):kind==='Terms'?'正在读取学校学期…':kind==='Fetch'?'正在更新课表…':'正在读取本地课表…',kind==='Terms'||kind==='Fetch'||kind==='Resume')
    try{
      const r=await call(kind,args)
      if(id!==serial)return
      pending()
      if(r.kind==='Checked'||r.kind==='Terms'||r.kind==='Ready')verified()
      if(r.kind==='Ready' && (kind==='Resume'||'silent' in args) && r.confirm){
        await cancel()
        if(generation)message.textContent='返回空课表，已保留缓存。可手动刷新确认'
        return
      }
      if(r.kind==='Empty')reset()
      if(r.kind==='Terms'){
        if(!current && r.options.marked && kind==='Terms' && 'automatic' in args) {
          keepWeek=null
          await run('Fetch',{term:r.options.marked,start:null})
        } else populate(r.options)
      }
      if(r.kind==='Ready'){
        if(r.confirm){
          if(!current)await browse(null)
          if(id===serial)empty.showModal()
        }
        else await apply(false)
      }
      if(r.kind==='View'){
        ++navigation
        publish(r)
        if(kind==='Apply'){
          message.textContent='更新成功'
          if(r.meta?.changes.length)window.dispatchEvent(new CustomEvent('changed',{detail:r.meta.changes}))
        }
      }
    }catch(e){
      if(id!==serial)return
      if(kind==='Apply' && !current)await browse(null)
      if(id===serial){
        if(current)saved.value=String(current.saved.findIndex(t=>same(t,current?.term??null)))
        fail(e)
      }
    }
  }
  function apply(confirm:boolean){return run('Apply',{confirm,week:keepWeek})}
  async function cancel(){
    const id=++serial
    pending('正在取消…')
    try{await call('Cancel');if(id===serial)pending()}
    catch(e){if(id===serial)fail(e)}
  }
  saved.onchange=()=>{
    const term=current?.saved[Number(saved.value)]
    if(term)void run('Select',{term})
  }
  query.onclick=()=>run('Terms')
  refresh.onclick=()=>{
    if(!current)return
    keepWeek=selected()
    void run('Fetch',{term:current.term,start:null})
  }
  date.onclick=()=>edit(true)
  get('dismiss').onclick=()=>dialog.close()
  get<HTMLFormElement>('term-form').onsubmit=e=>{
    e.preventDefault()
    validate()
    if(!monday.reportValidity())return
    dialog.close()
    keepWeek=null
    const start=monday.value||null
    if(dateOnly)void run('Date',{start})
    else void run('Fetch',{term:chosen(),start:current?.start===start && same(current.term,chosen()) ? null : start})
  }
  get('cancel-query').onclick=cancel
  get('keep').onclick=()=>{empty.close();void cancel()}
  empty.oncancel=()=>void cancel()
  get('replace').onclick=()=>{empty.close();void apply(true)}
  function reset(){
    ++serial
    current=null
    saved.replaceChildren()
    saved.hidden=get('hide').hidden=true
    query.hidden=!generation
    clearTimeout(clock)
    pending()
    dialog.close()
    empty.close()
    year.replaceChildren()
    term.replaceChildren()
    monday.value=''
    get('term-info').textContent=get('suggestion').textContent=''
    query.textContent='查询本人课表'
    refresh.hidden=date.hidden=true
    date.textContent='设置开学日期'
    bar.hidden=!generation
    show(null)
  }
  window.addEventListener('session',e=>{
    generation=(e as CustomEvent<number|null>).detail??0
    reset()
    if(generation)void run("Terms",{automatic:true})
  })
  window.addEventListener('expired',()=>{
    generation=0
    ++serial
    pending()
    dialog.close()
    empty.close()
    if(current)publish(current)
    else reset()
  })
  document.addEventListener('visibilitychange',()=>{if(!document.hidden && current && !busy)tick()})
  async function restore(){
    await run('Restore')
    generation=await restoreSession()
    if(!generation)return
    if(current)publish(current)
    else reset()
    keepWeek=current?selected():null
    if(localStorage.daily!=='off')await run('Resume')
    else verified()
  }
  async function extra(kind:string,args:Record<string,unknown>={}){
    if(busy||!current)throw Error('请等待课表加载完成')
    const id=++serial,w=selected()
    pending('正在处理…')
    try {
      const r=await call(kind,args)
      if(id!==serial)throw Error('当前账号已切换')
      if(r.kind==='View'){++navigation;publish(r);if(w!==r.view.week)await browse(w)}
      return r
    }catch(e){if(id===serial)fail(e);throw e}
    finally{if(id===serial&&busy)pending()}
  }
  let attempted=0
  setInterval(()=>{
    if(!generation||!current||busy||document.querySelector('dialog[open]'))return
    const elapsed=Date.parse(current.view.now+'+08:00')-Date.parse(current.updated.replace(' ','T')+'+08:00')
    const daily=localStorage.daily!=='off'&&current.view.now.slice(0,10)!==current.updated.slice(0,10)
    if((daily||localStorage.background==='on'&&elapsed>=21600000)&&Date.now()-attempted>300000){
      attempted=Date.now();keepWeek=selected()
      void run('Fetch',{term:current.term,start:null,silent:true})
    }
  },60000)
  return {extra,online:()=>!!generation,browse,restore,clear:()=>run('Clear'),current:()=>current,saveHours}
}
