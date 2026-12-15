export interface Course {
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
export const readWeek = (week: number | null) => window.__TAURI__.core.invoke<Week>('read_week', {week})
export const detail = (id: number) => window.__TAURI__.core.invoke<Course>('course_detail', {id})
export const reset = () => window.__TAURI__.core.invoke<Week>('reset_demo')
export type Phase = 'Idle'|'Loading'|'Waiting'|'Scanned'|'Authenticating'|'Success'|'Expired'|'Cancelled'|'NetworkError'|'ServerError'|'Failed'
export type Action = 'Start'|'Read'|'Refresh'|'Cancel'|'Logout'
export const auth = (action: Action) =>
  window.__TAURI__.core.invoke<{phase: Phase, image: string | null, generation:number}>('login_action', {action})

export type Term = {year:number, term:number}
export type Options = {years:number[], terms:number[], marked:Term|null, suggested:Term|null}
export type Personal = {kind:'View', term:Term, start:string|null, updated:string, count:number, view:Week}
type Reply = Personal | {kind:'Ready',confirm:boolean} | {kind:'Terms',options:Options} | {kind:'Cancelled'}
export const study = (generation:number,action:Record<string,unknown>) =>
  window.__TAURI__.core.invoke<Reply>('academic',{generation,action})
