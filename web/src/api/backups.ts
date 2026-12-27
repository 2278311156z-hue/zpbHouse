import { api } from '../api'
import { mirrorStatuses, type BackupMirror, type BackupState, type Snapshot } from '../types/backup'

function isSnapshot(item: Snapshot) {
  return (
    typeof item?.id === 'string' &&
    ['auto', 'manual', 'safety', 'import'].includes(item.kind) &&
    Number.isSafeInteger(item.createdAt) &&
    Number.isFinite(new Date(item.createdAt).getTime()) &&
    (item.archive === undefined || typeof item.archive === 'boolean') &&
    Number.isFinite(item.size)
  )
}

function isMirror(mirror: BackupMirror) {
  return (
    mirrorStatuses.includes(mirror?.status) &&
    typeof mirror.path === 'string' &&
    Number.isSafeInteger(mirror.lastSuccess) &&
    Number.isFinite(new Date(mirror.lastSuccess).getTime()) &&
    typeof mirror.message === 'string' &&
    Array.isArray(mirror.ids) &&
    mirror.ids.every((id) => typeof id === 'string')
  )
}

async function request(method: string, suffix = '', body?: Blob): Promise<BackupState> {
  const data = await api<BackupState>('backups' + suffix, method, body)
  if (
    !Array.isArray(data?.items) ||
    !data.items.every(isSnapshot) ||
    typeof data.pending !== 'string' ||
    typeof data.busy !== 'string' ||
    typeof data.message !== 'string' ||
    typeof data.error !== 'string'
  ) {
    throw new Error('未能获取备份状态，请重新打开「备份与恢复」后重试。')
  }
  // 旧版或不完整的异盘状态不能影响本机恢复。
  if (typeof data.localPath !== 'string') data.localPath = ''
  if (typeof data.importedId !== 'string') data.importedId = undefined
  if (data.mirror && !isMirror(data.mirror)) data.mirror = undefined
  return data
}

async function download(id: string) {
  const response = await fetch('/api/backups/' + encodeURIComponent(id) + '/download.zip', {
    cache: 'no-store',
    signal: AbortSignal.timeout(30 * 60_000),
  })
  if (!response.ok || !response.headers.get('content-type')?.startsWith('application/zip')) {
    const result = await response.json().catch(() => null)
    throw new Error(result?.message || '导出失败，请重新打开「备份与恢复」后重试。')
  }
  return response.blob()
}

export const backups = {
  state: () => request('GET'),
  create: () => request('POST'),
  detect: () => request('POST', '/mirror'),
  importZip: (file: File) => request('POST', '/import', file.slice(0, file.size, 'application/zip')),
  download,
  restore: (id: string) => request('POST', '/' + encodeURIComponent(id) + '/restore'),
  cancelRestore: () => request('DELETE', '/pending'),
}
