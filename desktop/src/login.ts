import {auth, type Action, type Phase} from './bridge.js'

const dialog = document.querySelector<HTMLDialogElement>('#auth')!
const button = document.querySelector<HTMLButtonElement>('#login')!
const identity = document.querySelector<HTMLElement>('#identity')!
const refresh = document.querySelector<HTMLButtonElement>('#refresh-code')!
const box = document.querySelector<HTMLElement>('#qr-box')!
const note = document.querySelector<HTMLElement>('#qr-note')!
const status = document.querySelector<HTMLElement>('#auth-state')!
const labels: Record<Phase, [string, string]> = {
  Pending: ['', '登录状态待确认'],
  StorageError:['登录状态不可用','无法读写本机登录状态，请检查 Windows 用户和目录权限'],
  Idle: ['', '未登录'],
  Loading: ['正在获取二维码…', '正在连接学校统一身份认证'],
  Waiting: ['', '请用微信扫码，并在手机上确认登录'],
  Scanned: ['已扫码', '请在手机上确认登录'],
  Authenticating: ['正在认证…', '正在确认学校登录状态'],
  Success: ['', '登录成功'],
  Expired: ['二维码已过期', '请刷新二维码后重新扫码'],
  Cancelled: ['已取消扫码', '可刷新二维码后重新登录'],
  NetworkError: ['网络连接失败', '连接中断或超时，请检查网络后重试'],
  ServerError: ['服务暂不可用', '学校或微信服务响应异常，请稍后重试'],
  Failed: ['认证未完成', '请核对学校认证要求后重试']
}
let flow = 0
let timer: number | undefined
let loggedIn = false
// 只串行化本地状态命令。网络请求在 Rust 的可取消任务内执行。
let queue = Promise.resolve()
function send(action: Action) {
  const next = queue.then(() => auth(action))
  queue = next.then(() => {}, () => {})
  return next
}

function account(active: boolean, generation = 0) {
  loggedIn = active
  identity.textContent = active ? '已登录' : '未登录'
  button.textContent = active ? '退出登录' : '微信登录'
  window.dispatchEvent(new CustomEvent('session',{detail:active ? generation : null}))
}
export function expired() {
  loggedIn=false
  button.textContent="微信登录"
  window.dispatchEvent(new Event("expired"))
  identity.textContent = '登录已过期'
  button.textContent='重新扫码'
}

button.disabled=true
export async function restoreSession(){
  try{
    const state=await send('Restore')
    if(state.phase==='Pending' || state.phase==='Success'){
      loggedIn=true
      identity.textContent='登录状态待确认'
      button.textContent='退出登录'
      return state.generation
    }
    if(state.phase==='Expired')expired()
    else identity.textContent=state.phase==='StorageError'?'登录状态读取失败':'未登录'
  }catch{identity.textContent='登录状态读取失败'}
  finally{button.disabled=false}
  return 0
}
export function verified(){
  if(loggedIn)identity.textContent='已登录'
}

function clearImage() {
  const img = box.querySelector('img')
  if (img) {
    img.onerror = null
    img.onload = null
    img.removeAttribute('src')
    img.remove()
  }
  note.hidden = false
}

function paint(phase: Phase) {
  const [hint, message] = labels[phase]
  if (phase !== 'Waiting') clearImage()
  note.textContent = hint
  status.textContent = message
  const error = ['NetworkError','ServerError','Failed'].includes(phase)
  status.dataset.error = String(error)
  refresh.disabled = phase === 'Loading' || phase === 'Authenticating'
  refresh.textContent = error ? '重试' : '刷新二维码'
}

function stop() {
  ++flow
  clearTimeout(timer)
  clearImage()
}
function cancel() {
  stop()
  void send('Cancel').catch(() => { identity.textContent = '取消失败，请重启' })
}

async function read(action: Action, id: number) {
  try {
    const {phase, image, generation} = await send(action)
    if (id !== flow || !dialog.open) return
    if (phase === 'Success') {
      stop()
      account(true,generation)
      dialog.close()
      return
    }
    paint(phase)
    if (phase === 'Waiting' && image) {
      const img = new Image()
      img.alt = '微信登录二维码'
      img.draggable = false
      img.oncontextmenu = e => e.preventDefault()
      img.onload = () => { if (id === flow && img.isConnected) note.hidden = true }
      img.onerror = () => {
        if (id !== flow || !img.isConnected) return
        cancel()
        paint('ServerError')
      }
      note.textContent = '正在加载图片…'
      box.append(img)
      img.src = image
    }
    if (['Loading','Waiting','Scanned','Authenticating'].includes(phase)) {
      timer = window.setTimeout(() => read('Read', id), 400)
    }
  } catch {
    if (id === flow && dialog.open) {
      cancel()
      paint('Failed')
    }
  }
}

function start(action: 'Start'|'Refresh') {
  stop()
  paint('Loading')
  if (!dialog.open) dialog.showModal()
  void read(action, flow)
}
refresh.onclick = () => start('Refresh')
function closeLogin() {
  cancel()
  dialog.close()
}
document.querySelector<HTMLButtonElement>('#auth-close')!.onclick = closeLogin
dialog.oncancel = e => { e.preventDefault(); closeLogin() }
const hide=document.querySelector<HTMLButtonElement>('#hide')!
button.onclick=()=> loggedIn ? logout() : start('Start')
hide.onclick=logout
async function logout() {
  if (dialog.open || button.disabled) return
  ++flow
  button.disabled = true
  try {
    await send('Logout')
    account(false)
  } catch { identity.textContent = '退出失败' }
  finally { button.disabled = false }
}
window.addEventListener('focus', async () => {
  if (!loggedIn || button.disabled) return
  const id = flow
  try {
    const s = await send('Read')
    if (id === flow && loggedIn && s.phase === 'Idle') expired()
  } catch { /* 不将通信异常误判为登录过期 */ }
})
window.addEventListener('pagehide', () => { if (dialog.open) cancel() })
