export type Device = {
  id: string
  name: string
  ip: string
  build: number
  lastSeen: number
  online: boolean
  legacy: boolean
  pilotCapable?: boolean
  state: 'idle' | 'countdown' | 'downloading' | 'installing' | 'restarting' | 'failed' | 'updated' | 'closed'
}

export type Policy = { build: number; force: boolean }
export type PilotAction = 'promote' | 'cancel'
export type ReleaseChange = Policy & ({ action: PilotAction; revision: string } | { action?: never })
export type Pilot = Policy & { revision: string; targets: string[] }
export type Snapshot = Policy & { devices: Device[]; pilot?: Pilot | null }
