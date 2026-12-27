export interface Lease {
  previousId: number
  renewalId: number
  finished: boolean
  id: number
  version: number
  district: string
  community: string
  sharedName: boolean
  building: string
  unit: string
  room: string
  tenant: string
  phone: string
  start: string
  end: string
  rent: number
  deposit: number
  cycle: number
  notes: string
  author: string
  createdAt: number
  checkedOut: string | null
  closer: string | null
  closingNote: string | null
  received: number
  held: number
  depositDue: number
  refund: number
  state: string
  expiring: boolean
  balance: { total: number; due: number; overdue: number; nextDate: string; nextAmount: number }
}
export interface Entry {
  id: number
  category: string
  delta: number
  paidOn: string
  note: string
  operator: string
  createdAt: number
  voidedBy: string | null
  voidedAt: number
  reason: string | null
}
export interface Detail {
  lease: Lease
  bills: { start: string; end: string; due: number; paid: number }[]
  payments: Entry[]
  today: string
}

export interface RentStatistics {
  period: string
  today: string
  years: string[]
  billCount: number
  unpaidCount: number
  billed: number
  paid: number
  overdue: number
  collected: number
  refunded: number
  revision: string
}

export interface LeasePage {
  revision?: string
  items: Lease[]
  counts: Record<string, number>
  page: number
  today: string
}
export interface Settlement {
  version: number
  total: number
  rentalDifference: number
  held: number
}
export interface LeaseFields {
  tenant: string
  phone: string
  start: string
  end: string
  rent: number | string
  deposit: number | string
  cycle: number
  notes: string
}
