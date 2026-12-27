import { api } from '../api'
import { mirrorStatuses, type BackupMirror, type BackupState, type Snapshot } from '../types/backup'

function isSnapshot(item: Snapshot) {
  return (
    typeof item?.id === 'string' &&
    ['auto', 'manual', 'safety'].includes(item.kind) &&
    Number.isSafeInteger(item.createdAt) &&
    Number.isFinite(new Date(item.createdAt).getTime()) &&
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

async function request(method: string, suffix = ''): Promise<BackupState> {
  const data = await api<BackupState>('backups' + suffix, method)
  if (
    !Array.isArray(data?.items) ||
    !data.items.every(isSnapshot) ||
    typeof data.pending !== 'string' ||
    typeof data.busy !== 'string' ||
    typeof data.message !== 'string' ||
    typeof data.error !== 'string'
  ) {
    throw new Error('未能获取备份状态，请刷新后重试。')
  }
  // 旧版或不完整的异盘状态不能影响本机恢复。
  if (typeof data.localPath !== 'string') data.localPath = ''
  if (data.mirror && !isMirror(data.mirror)) data.mirror = undefined
  return data
}

export const backups = {
  state: () => request('GET'),
  create: () => request('POST'),
  detect: () => request('POST', '/mirror'),
  restore: (id: string) => request('POST', '/' + encodeURIComponent(id) + '/restore'),
  cancelRestore: () => request('DELETE', '/pending'),
}
