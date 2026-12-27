import { api } from '../api'

export function createAdmin(phone: string, password: string, name: string) {
  return api('setup', 'POST', { phone, password, name })
}

export function signIn(phone: string, password: string) {
  return api('login', 'POST', { phone, password })
}

export function changePassword(oldPassword: string, newPassword: string) {
  return api('password', 'POST', { oldPassword, newPassword })
}

export function signOut() {
  return api('logout', 'POST', {})
}
