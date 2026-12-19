import type {Course,Personal} from './bridge.js'

export const day=(i:number)=>'周'+'一二三四五六日'[i-1]
export const addDays=(iso:string,n:number)=>new Date(Date.parse(iso)+86400000*n).toISOString().slice(0,10)
export const dateOf=(p:Personal,w:number,d:number)=>p.start?
  addDays((!p.meta.manual&&p.meta.mondays[w-1])||addDays(p.start,7*(w-1)),d-1):null
export const diff=(from:string,to:string)=>Math.round((Date.parse(to+'Z')-Date.parse(from+'Z'))/60000)
export function today(p:Personal){
  const d=p.view.now.slice(0,10)
  return p.all.filter(c=>c.weeks.some(w=>dateOf(p,w,c.dayOfWeek)===d)).sort((a,b)=>a.startTime.localeCompare(b.startTime))
}
export function focusLine(p:Personal){
  const now=p.view.now.slice(11,16),date=p.view.now.slice(0,10)
  const items=today(p).flatMap(c=>(p.meta.custom??p.meta.official[c.info.campus]??p.defaults)
    .filter(([a,b])=>a<=c.endSection&&b>=c.startSection).map(t=>({c,start:t[2],end:t[3]})))
    .sort((a,b)=>a.start.localeCompare(b.start))
  const focus=items.find(i=>i.end>now)
  if(focus){
    const live=focus.start<=now
    const minutes=diff(p.view.now,date+'T'+(live?focus.end:focus.start))
    return {label:live?'进行中':focus.c.startTime<=now?'课间休息':'下一节',name:focus.c.name,
      detail:[focus.c.room,minutes+' 分钟后'+(live?'下课':'上课')].filter(Boolean).join(' · ')}
  }
  const next=p.view.next
  return {label:next?'下一节':'课表',name:next?.name??(!p.start?'请设置开学日期':items.length?'今日课程已结束':'暂无后续课程'),
    detail:next?next.at.slice(5).replace('T',' ')+'  '+next.room:''}
}
export function free(courses:Course[],d:number){
  const blocks:number[][]=[]
  for(let i=1;i<=12;i++){
    if(courses.some(c=>c.dayOfWeek===d&&c.startSection<=i&&c.endSection>=i))continue
    const last=blocks.at(-1)
    if(last&&last[1]===i-1)last[1]=i
    else blocks.push([i,i])
  }
  return blocks.map(([a,b])=>a===b?a:a+'–'+b).join('、')||'无空闲'
}
export function weeks(text:string,max:number){
  const set=new Set<number>()
  for(const item of text.split(/[,，、]/)){
    const m=/^(\d+)(?:-(\d+))?$/.exec(item.trim())
    if(!m||+m[1]<1||+(m[2]??m[1])<+m[1]||+(m[2]??m[1])>max)throw Error('周次应在 1–'+max+' 之间，如 1-5,7,9')
    for(let i=+m[1];i<=+(m[2]??m[1]);i++)set.add(i)
  }
  return [...set].sort((a,b)=>a-b)
}
export function calendar(p:Personal){
  if(!p.start)throw Error('请先设置开学日期')
  const lines=['BEGIN:VCALENDAR','VERSION:2.0','PRODID:-//CourseTable//Windows//ZH','CALSCALE:GREGORIAN']
  const esc=(s:string)=>s.replaceAll('\\','\\\\').replace(/\r?\n|\r/g,'\\n').replace(/[,;]/g,'\\$&')
  const stamp=(d:Date)=>d.toISOString().replace(/[-:]/g,'').slice(0,15)+'Z'
  for(const c of p.all)for(const w of c.weeks){
    const date=dateOf(p,w,c.dayOfWeek)!
    const time=(s:string)=>stamp(new Date(date+'T'+s+':00+08:00'))
    lines.push('BEGIN:VEVENT','UID:'+date+'-'+c.id+'-'+c.startSection+'@course-table.local','DTSTAMP:'+stamp(new Date()),
      'DTSTART:'+time(c.startTime),'DTEND:'+time(c.endTime),'SUMMARY:'+esc(c.name),'LOCATION:'+esc(c.room),
      'DESCRIPTION:'+esc(c.teacher),'END:VEVENT')
  }
  lines.push('END:VCALENDAR','')
  const encoder=new TextEncoder()
  return lines.map(line=>{
    let bytes=0,out=''
    for(const char of line){
      const n=encoder.encode(char).length
      if(bytes+n>75){out+='\r\n ';bytes=1}
      bytes+=n;out+=char
    }
    return out
  }).join('\r\n')
}
export function image(p:Personal){
  const canvas=document.createElement('canvas')
  const rows=Array.from({length:12},(_,i)=>Array.from({length:7},(_,d)=>p.view.courses.filter(c=>c.dayOfWeek===d+1&&c.startSection===i+1)))
  const heights=rows.map(r=>Math.max(...r.map(x=>x.length))*164)
  canvas.width=1820;canvas.height=Math.max(440,240+heights.reduce((a,b)=>a+b,0))
  if(canvas.height>7200)throw Error('本周课程过多')
  const g=canvas.getContext('2d')!
  g.fillStyle='#f7f9fe';g.fillRect(0,0,canvas.width,canvas.height)
  function label(s:string,x:number,y:number,size=26,width=205){
    g.fillStyle='#1e314b';g.font='500 '+size+'px Microsoft YaHei';g.fillText(s,x,y,width)
  }
  label('第 '+p.view.week+' 周',40,80,48,360)
  label(p.view.dates.filter(Boolean).slice(0,1).join('')+'   '+(p.view.dates[6]??''),1260,80,30,480)
  for(let d=1;d<=7;d++)label(day(d)+' '+(p.view.dates[d-1]?.slice(5)??''),155+235*(d-1),158,30)
  let y=198
  rows.forEach((r,i)=>{
    if(!heights[i])return
    label('第'+(i+1)+'节',28,y+48,27,104)
    r.forEach((list,d)=>list.forEach((c,j)=>{
      const x=145+235*d,t=y+j*164
      g.fillStyle=['#dfeaff','#d9f4ec','#fbe9d9','#ebe5ff'][c.id%4]
      g.beginPath();g.roundRect(x,t,225,152,17);g.fill()
      label(c.name,x+10,t+43,30);label(c.startTime+'–'+c.endTime,x+10,t+85);label(c.room,x+10,t+126)
    }))
    y+=heights[i]
  })
  return canvas.toDataURL('image/png').split(',')[1]
}
