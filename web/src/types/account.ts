export type User = {
  id: number
  name: string
  phone: string
  admin: boolean
  mustChange: boolean
  enabled: boolean
}
export type Person = Pick<User, 'id' | 'name'>
export type Session = {
  clientBuild: number
  clientForce: boolean
  lan: string | null
  user: User | null
  setup: boolean
  demo: boolean
  local: boolean
  status: string
  csrf: string
}

export type UserDraft = User & { password: string }
export interface LicenseInfo {
  licenseId: string
  status: string
  expiresAt: number
  permanent: boolean
  reason: string
}
