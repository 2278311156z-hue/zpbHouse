import { api } from '../api'
import type { User, UserDraft } from '../types/account'

export function getUsers() {
  return api<User[]>('users')
}

export function saveUser({ id, name, phone, admin, enabled, password }: UserDraft) {
  // 编辑时留空表示保留已有密码。
  const body = { name, phone, admin, enabled, password: password || undefined }
  if (id) return api('users/' + id, 'PUT', body)
  return api('users', 'POST', body)
}
