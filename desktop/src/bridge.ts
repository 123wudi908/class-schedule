export interface Course {
  info: {campus:string,campusName:string,adjusted:boolean,classId:string,personal:boolean}
  id: number
  name: string
  teacher: string
  room: string
  dayOfWeek: number
  startSection: number
  endSection: number
  weeks: number[]
  startTime: string
  endTime: string
}
export interface Card extends Course {
  startRow: number
  endRow: number
  column: number
  columns: number
  conflict: boolean
  stack: boolean
  ongoing: boolean
}
export interface Week {
  week: number
  currentWeek: number | null
  now: string
  dates: (string | null)[]
  sectionTimes: [number, number, string, string][]
  courses: Card[]
  next: {id: number, name: string, at: string, room: string} | null
  warnings: string[]
}
declare global {
  interface Window {
    __TAURI__: {core: {invoke<T>(command: string, args?: Record<string, unknown>): Promise<T>}}
  }
}
export type Phase = 'Pending'|'StorageError'|'Idle'|'Loading'|'Waiting'|'Scanned'|'Authenticating'|'Success'|'Expired'|'Cancelled'|'NetworkError'|'ServerError'|'Failed'
export type Action = 'Restore'|'Start'|'Read'|'Refresh'|'Cancel'|'Logout'
export const auth = (action: Action) =>
  window.__TAURI__.core.invoke<{phase: Phase, image: string | null, generation:number}>('login_action', {action})

export type Term = {year:number, term:number}
export type Options = {years:number[], terms:number[], marked:Term|null, suggested:Term|null}
export type Exam = {name:string,time:string,at:string|null,room:string,note:string}
export type Personal = {all:Course[],meta:{custom:Week['sectionTimes']|null,official:Record<string,Week['sectionTimes']>,manual:boolean,mondays:string[],exams:Exam[],checked:string,changes:string[],note:string},kind:'View', saved:Term[], term:Term, start:string|null, updated:string, count:number, view:Week, defaults: Week['sectionTimes']}
type Reply = {kind:"Records", lines:string[]} | Personal | {kind:"Checked"} | {kind:"Empty"} | {kind:'Ready',confirm:boolean} | {kind:'Terms',options:Options} | {kind:'Cancelled'}
export const study = (generation:number,action:Record<string,unknown>) =>
  window.__TAURI__.core.invoke<Reply>('academic',{generation,action})
