import { reactive, ref } from 'vue'

import type { Session } from './types/account'
export const session = reactive<Session>({
  clientBuild: 0,
  clientForce: false,
  lan: null,
  user: null,
  setup: false,
  demo: false,
  local: false,
  status: '',
  csrf: '',
})
export const desktop = window as Window & {
  qijuClientBuild?: number
  qijuRemember?: boolean
  qijuFleet?: boolean
  qijuManageClients?: boolean
  chrome?: { webview?: EventTarget & { postMessage(data: unknown): void } }
}
export const clientDownload = '/client/download.zip'
export const clientManagerRequested = ref(Boolean(desktop.qijuManageClients))
export const banner = ref('')
export const alertText = ref('')
let timer = 0
export function toast(text: string) {
  banner.value = text
  clearTimeout(timer)
  timer = window.setTimeout(() => (banner.value = ''), 2700)
}
export function explain(e: unknown) {
  return e instanceof Error ? e.message : '操作失败，请重试'
}
export class ApiError extends Error {
  readonly status: number

  constructor(status: number, message: string) {
    super(message)
    this.status = status
  }
}
export async function api<T = void>(path: string, method = 'GET', body?: unknown): Promise<T> {
  const csrf = session.csrf
  const headers: Record<string, string> = {}
  if (method !== 'GET') headers['X-CSRF-TOKEN'] = session.csrf
  const binary = body instanceof Blob
  const raw = binary || body instanceof FormData
  if (body && !raw) headers['Content-Type'] = 'application/json'
  const url = '/api/' + path
  let response: Response
  try {
    response = await fetch(url, {
      method,
      headers,
      body: raw ? body : JSON.stringify(body),
      cache: 'no-store',
      signal: AbortSignal.timeout(binary ? 30 * 60_000 : 30_000),
    })
  } catch {
    throw new Error('无法连接房管服务器，请检查内网连接，重连后核对保存结果。')
  }
  const text = await response.text()
  let data
  try {
    data = text ? JSON.parse(text) : null
  } catch {
    throw new Error('服务器没有返回有效结果，请确认连接地址。')
  }
  if (!response.ok) {
    if (response.status === 401 && session.user && csrf === session.csrf) {
      session.user = null
      void loadSession().catch(() => {})
    }
    if (csrf === session.csrf && data?.code === 'LICENSE_REQUIRED') session.status = data.status || 'INVALID'
    throw new ApiError(response.status, data?.message || '操作失败，请稍后重试')
  }
  return data as T
}
export async function loadSession() {
  const data = await api<Session>('session')
  if (!data?.csrf) throw new Error('服务未就绪，请重试。')
  Object.assign(session, data)
}
