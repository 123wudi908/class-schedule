import type {academic} from './academic.js'
import type {Card,Course,Personal} from './bridge.js'
import {focusLine,calendar,day,free,image,today,weeks,diff,dateOf} from './schedule.js'
export {focusLine}

const get=<T extends HTMLElement=HTMLButtonElement>(id:string)=>document.getElementById(id) as T
const invoke=<T=void>(kind:string,args={})=>window.__TAURI__.core.invoke<T>(kind,args)
const panel=get<HTMLDialogElement>('panel'),body=get('content'),feedback=get('feedback')
function tag<K extends keyof HTMLElementTagNameMap>(k:K,text='',cls=''){
  const node=document.createElement(k);node.textContent=text;node.className=cls;return node
}
function action(label:string,fn:()=>unknown,cls=''){
  const b=tag('button',label,cls);b.type='button'
  b.onclick=async()=>{
    b.disabled=true;feedback.textContent=''
    try{await fn()}catch(e){feedback.textContent=String(e)}finally{b.disabled=false}
  }
  return b
}
function open(title:string){
  panel.querySelector('h2')!.textContent=title
  body.replaceChildren();feedback.textContent=''
  if(!panel.open)panel.showModal()
}
function row(title:string,detail:string){
  const r=tag('div','','record')
  r.append(tag('b',title),tag('div',detail))
  body.append(r)
}
const enabled=(key:string)=>localStorage.getItem(key)==='on'
function configure(){
  for(const [key,name,initial] of [['daily','每日自动更新',true],['background','运行期间每 6 小时同步',false],
    ['changes','课程变更通知',false],['examAlert','考前 60 分钟提醒',false],['autoUpdate','启动时检查更新',true]] as const){
    const r=tag('label',name,'pref-row'),box=tag('input')
    box.type='checkbox';box.checked=localStorage.getItem(key)===null?initial:enabled(key)
    box.onchange=()=>localStorage.setItem(key,box.checked?'on':'off')
    r.append(box);get('options').append(r)
  }
  const lead=tag('select')
  for(const n of [0,5,10,15,30])lead.add(new Option(n?'提前 '+n+' 分钟':'关闭',String(n)))
  lead.value=localStorage.lead||'0';lead.onchange=()=>localStorage.lead=lead.value
  const label=tag('label','上课提醒','pref-row');label.append(lead)
  get('options').append(label,tag('small','最小化至托盘后继续提醒，退出程序后停止。'))
}
function update(){
  const btn=get('update'),status=get('update-note')
  let candidate=''
  async function run(silent:boolean){
    if(btn.disabled)return
    btn.disabled=true
    if(!silent)status.textContent=candidate?'正在下载并校验…':'正在检查…'
    try{
      const text=await invoke<string>('windows_update',{download:candidate||null})
      localStorage.checked=new Date().toDateString()
      if(candidate||!text){
        status.textContent=text?'校验通过，双击安装包升级 · '+text:'已是最新版本'
        candidate='';btn.textContent='检查更新'
      }else{
        candidate=text;btn.textContent='下载 '+text;status.textContent='发现新版本 '+text
        if(silent)get('preferences').classList.add('available')
      }
    }catch(e){if(!silent)status.textContent=String(e)}
    finally{btn.disabled=false}
  }
  btn.onclick=()=>void run(false)
  if(localStorage.autoUpdate!=='off'&&localStorage.checked!==new Date().toDateString())void run(true)
}
export function tools(study:ReturnType<typeof academic>,show:(card:Card,date:string)=>void){
  configure();update()
  const current=()=>study.current()!
  const mixed=()=>{
    const p=study.current()
    return !!p?.meta&&!p.meta.custom&&new Set(p.all.map(c=>c.info.campus)).size>1
  }
  function menu(){
    open('课表工具')
    const p=current(),list=tag('div','','tool-grid')
    const entries:[string,string,()=>unknown][]=[
      ['今日小窗','置顶查看今天的安排',()=>mode('mini')],
      ['最小化至托盘','保持同步和提醒',()=>mode('tray')],
      ['考试安排','查询考试和倒计时',exams],
      ['课表变更','最近一次同步',()=>{open('课表变更');for(const s of p.meta.changes)body.append(tag('p',s,'record'));if(!p.meta.changes.length)row('暂无变更',p.updated)}],
      ['自定义课程','添加、修改或删除',()=>edit()],
      ['空闲时间','第 '+p.view.week+' 周',()=>{open('空闲节次 · 第 '+p.view.week+' 周');for(let d=1;d<=7;d++)row(day(d)+'  '+(p.view.dates[d-1]??''),free(p.view.courses,d))}],
      ['导出图片','本周课表 · PNG',()=>save('png',image(p))],
      ['导出日历','本学期 · ICS',()=>save('ics',calendar(p))]
    ]
    for(const [name,detail,fn] of entries){
      const b=action(name,fn);b.append(tag('small',detail));list.append(b)
    }
    body.append(list)
  }
  async function save(kind:string,content:string){
    feedback.textContent='已保存至 '+await invoke<string>('export_file',{kind,content})
  }
  async function mode(mode:string){
    await invoke('desktop_mode',{mode})
    panel.close()
    if(mode!=='tray'){
      document.body.classList.toggle('mini',mode==='mini')
      get('compact').hidden=mode!=='mini'
    }
  }
  function exams(){
    open('考试安排')
    const p=current()
    if(study.online())body.append(action('查询本学期考试',async()=>{
      feedback.textContent='正在查询…'
      await study.extra('Exams')
      if(panel.open)exams()
    },'primary'))
    else body.append(tag('p','登录后可更新考试安排'))
    if(p.meta.checked)body.append(tag('small','更新于 '+p.meta.checked))
    if(!p.meta.exams.length)row(p.meta.checked?'暂无考试':'还没有查询考试','')
    for(const e of p.meta.exams){
      const n=e.at?diff(p.view.now,e.at):null
      const hint=n===null?'':n<0?'已开始':n>=1440?'还有 '+Math.floor(n/1440)+' 天':n>=60?'还有 '+Math.floor(n/60)+' 小时':'还有 '+n+' 分钟'
      row(e.name+'  '+hint,[e.time,e.room,e.note].filter(Boolean).join('  ·  '))
    }
  }
  async function adjustment(c:Card){
    open('调课详情')
    if(!study.online()||!c.info.classId){feedback.textContent='请先登录并刷新课表';return}
    feedback.textContent='正在读取调课记录…'
    try{
      const r=await study.extra('Adjustment',{id:c.id})
      if(r.kind==='Records'&&panel.open){feedback.textContent='';for(const line of r.lines)row(c.name,line)}
    }catch(e){feedback.textContent=String(e)}
  }
  function edit(c?:Course){
    const p=current(),id=c?.id??0,week=p.view.week
    open(c?'修改自定义课程':'自定义课程')
    const form=tag('form','','edit-grid')
    const field=(name:string,value:string)=>{
      const label=tag('label',name),input=tag('input')
      input.maxLength=80;input.value=value;label.append(input);form.append(label);return input
    }
    const name=field('课程名称',c?.name||''),room=field('教室',c?.room||''),teacher=field('教师',c?.teacher||'')
    const choice=(title:string,items:[string,string][],value:string)=>{
      const label=tag('label',title),select=tag('select')
      for(const [k,v] of items)select.add(new Option(v,k))
      select.value=value;label.append(select);form.append(label);return select
    }
    const numbers=(n:number)=>Array.from({length:n},(_,i)=>i+1)
    const weekday=choice('星期',numbers(7).map(i=>[String(i),day(i)]),String(c?.dayOfWeek??1))
    const sections=numbers(12).map(i=>[String(i),'第 '+i+' 节'] as [string,string])
    const first=choice('开始',sections,String(c?.startSection??1)),last=choice('结束',sections,String(c?.endSection??2))
    const w=field('周次，如 1-5,7,9',c?.weeks.join(',')??String(week))
    const campuses=new Map(p.all.map(x=>[x.info.campus,x.info.campusName||x.info.campus||'默认']))
    if(!campuses.size)campuses.set('','默认')
    const campus=choice('校区',[...campuses],c?.info.campus??p.all[0]?.info.campus??'')
    const apply=async(item:unknown)=>{
      await study.extra('Edit',{term:p.term,id,item,week})
      panel.close()
    }
    const submit=action('保存课程',()=>{
      if(!name.value.trim()||+first.value>+last.value)throw Error('请检查课程名称和节次')
      return apply({id,name:name.value.trim(),teacher:teacher.value,room:room.value,day:+weekday.value,first:+first.value,
        last:+last.value,weeks:weeks(w.value,p.meta.mondays.length||30),campus:campus.value})
    },'primary')
    form.onsubmit=e=>{e.preventDefault();submit.click()}
    form.append(submit)
    if(c){
      const remove=action('删除课程',()=>{if(remove.textContent==='确认删除')return apply(null);remove.textContent='确认删除'})
      form.append(remove)
    }
    body.append(form)
    for(const x of p.all.filter(x=>x.info.personal))body.append(action('编辑 · '+day(x.dayOfWeek)+' '+x.name,()=>edit(x),'existing'))
  }
  const sent=new Set<string>()
  function notice(title:string,text:string){
    void invoke('notify',{title,body:text}).catch(e=>{get('study-status').textContent=String(e)})
  }
  function tick(p:Personal,line:ReturnType<typeof focusLine>){
    const now=p.view.now,date=now.slice(0,10)
    const courses=today(p)
    const tip=[line.label,line.name,line.detail].join(' · ')
    void invoke('status_tip',{text:tip}).catch(()=>{})
    get('mini-day').textContent=date+'  ·  今日课表'
    const agenda=get('agenda')
    agenda.replaceChildren(tag('div',tip,'mini-status'))
    if(!courses.length)agenda.append(tag('p','今日暂无课程'))
    for(const c of courses){
      const b=action(c.name,async()=>{
        if(p.view.currentWeek!==p.view.week)await study.browse(p.view.currentWeek)
        const card=current().view.courses.find(x=>x.id===c.id)
        if(card)show(card,date)
      })
      b.append(tag('small',c.startTime+'–'+c.endTime+'   '+c.room));agenda.append(b)
    }
    const due=(at:string,name:string,room:string,lead:number,label:string)=>{
      const minutes=diff(now,at),key=at+name+room+label
      if(minutes>0&&minutes<=lead&&!sent.has(key)){
        sent.add(key);notice(label+' · '+name,at.slice(11)+'  '+room+'  ·  还有 '+minutes+' 分钟')
      }
    }
    if(+localStorage.lead)for(const c of p.all)for(const w of c.weeks){
      const d=dateOf(p,w,c.dayOfWeek)
      if(d)due(d+'T'+c.startTime,c.name,c.room,+localStorage.lead,'即将上课')
    }
    if(enabled('examAlert'))for(const e of p.meta.exams)if(e.at)due(e.at,e.name,e.room,60,'即将考试')
    const source=p.meta.custom?'手动作息':p.all.length&&p.all.every(c=>p.meta.official[c.info.campus])?'教务作息':'含默认作息'
    get('sources').textContent=(p.meta.manual?'手动开学日':p.start?'教务校历':'未同步校历')+' · '+source
    get('official').hidden=!(p.meta.manual&&p.meta.mondays.length||p.meta.custom&&p.all.length&&p.all.every(c=>p.meta.official[c.info.campus]))
  }
  get('official').onclick=async()=>{
    try{await study.extra('DefaultTimes');get<HTMLDialogElement>('settings').close()}catch(e){get('hours-message').textContent=String(e)}
  }
  window.addEventListener('changed',e=>{if(enabled('changes'))notice('课表有变更',(e as CustomEvent<string[]>).detail.slice(0,3).join(' · '))})
  get('dismiss-panel').onclick=()=>panel.close()
  get('tools').onclick=menu
  get('expand').onclick=()=>mode('week')
  function reset(){
    panel.close();body.replaceChildren();get('agenda').replaceChildren();sent.clear()
    if(document.body.classList.contains('mini'))void mode('week')
    void invoke('status_tip',{text:'课表查询'}).catch(()=>{})
  }
  return {mixed,tick,adjustment,reset}
}
