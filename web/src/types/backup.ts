export type Snapshot = {
  id: string
  kind: 'auto' | 'manual' | 'safety' | 'import'
  createdAt: number
  size: number
  archive?: boolean
}

export const mirrorStatuses = [
  'disabled',
  'checking',
  'missing',
  'ready',
  'copying',
  'synced',
  'error',
] as const

export type BackupMirror = {
  status: (typeof mirrorStatuses)[number]
  path: string
  lastSuccess: number
  message: string
  ids: string[]
}

export type BackupState = {
  items: Snapshot[]
  pending: string
  busy: string
  message: string
  error: string
  // 旧版服务端只提供本机备份列表。
  localPath?: string
  importedId?: string
  mirror?: BackupMirror
}
