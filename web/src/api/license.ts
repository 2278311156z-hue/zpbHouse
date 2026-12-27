import { api } from '../api'
import type { LicenseInfo } from '../types/account'

export function getLicense() {
  return api<LicenseInfo>('license/info')
}

export function activateLicense(code: string) {
  return api<LicenseInfo>('license/activate', 'POST', { licenseCode: code.trim() })
}
