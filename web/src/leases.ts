import type { Lease } from './types/lease'
import { formatMoney } from './utils/format'

// 接口读取的金额单位是分，录入时保留用户输入的元数值。
export const money = (cents: number) => '¥' + formatMoney(cents / 100)
export const periods: Record<number, string> = { 1: '月付', 3: '季付', 6: '半年付', 12: '年付' }

export const renewable = (lease: Lease) => !lease.checkedOut && !lease.renewalId && lease.end < '9999-12-31'

export function badge(lease: Lease) {
  if (lease.state === '已续租' || lease.state === '待入住') return 'sky'
  if (lease.state === '已结束') return 'grey'
  if (lease.state === '在租' && !lease.expiring) return 'green'
  return 'orange'
}

export function yearEnd(day: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) return ''
  const date = new Date(day + 'T00:00:00Z')
  const month = date.getUTCMonth()
  date.setUTCFullYear(date.getUTCFullYear() + 1)
  // 闰年 2 月 29 日加一年应锚定次年 2 月末，与后端账期边界一致。
  if (date.getUTCMonth() !== month) date.setUTCDate(0)
  date.setUTCDate(date.getUTCDate() - 1)
  return date.getUTCFullYear() > 9999 ? '9999-12-31' : date.toISOString().slice(0, 10)
}
export function paymentOptions(lease: Lease) {
  const remaining = lease.balance.total - lease.received
  return [
    { name: '租金', max: remaining, default: lease.balance.due || lease.balance.nextAmount },
    { name: '押金', max: lease.depositDue, default: lease.depositDue },
    { name: '退租金', max: -remaining, default: -remaining },
    { name: '退押金', max: lease.finished ? lease.held : 0, default: lease.held },
  ].filter((option) => option.max > 0)
}

export function endLabel(lease: Lease) {
  if (!lease.checkedOut) return '至 ' + lease.end
  if (lease.checkedOut < lease.start) return '已取消'
  return lease.checkedOut + ' 退租'
}
