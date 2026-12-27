import { api } from '../api'
import type { House } from '../models/house'
import type { Lease, LeaseFields, LeasePage, Detail, RentStatistics, Settlement } from '../types/lease'

export function getLeases(query: string, tab: string, page: number, size: number) {
  const params = new URLSearchParams({ q: query.trim(), tab, page: String(page), size: String(size) })
  return api<LeasePage>('leases?' + params)
}

export async function getRentStatistics(period: string) {
  const report = await api<RentStatistics>('leases/rent-statistics?period=' + encodeURIComponent(period))
  if (!report?.revision || report.period !== period || !/^\d{4}-\d{2}-\d{2}$/.test(report.today)) {
    throw new Error('请重新选择统计范围')
  }
  if (
    !Array.isArray(report.years) ||
    !report.years.includes(report.today.slice(0, 4)) ||
    !report.years.every(
      (year, i) =>
        typeof year === 'string' &&
        /^[0-9]{4}$/.test(year) &&
        year !== '0000' &&
        (i === 0 || year > report.years[i - 1]),
    )
  ) {
    throw new Error('统计年份异常，请重试')
  }
  const values = [
    report.billCount,
    report.unpaidCount,
    report.billed,
    report.paid,
    report.overdue,
    report.collected,
    report.refunded,
  ]
  if (
    !values.every((value) => Number.isSafeInteger(value) && value >= 0) ||
    report.unpaidCount > report.billCount ||
    report.paid + report.overdue > report.billed
  ) {
    throw new Error('收租统计结果异常，请重试')
  }
  return report
}

export function getLease(id: number) {
  return api<Detail>('leases/' + id)
}

export function saveLease(fields: LeaseFields, house?: House, lease?: Lease, renew?: boolean) {
  if (!lease) {
    if (!house) throw new Error('请先搜索并选择房源')
    return api<Detail>('leases', 'POST', { houseId: house.id, houseVersion: house.version, ...fields })
  }
  const path = 'leases/' + lease.id
  const body = { version: lease.version, ...fields }
  if (renew) return api<Detail>(path + '/renew', 'POST', body)
  return api<Detail>(path, 'PUT', body)
}

export function getSettlement(id: number, date: string) {
  return api<Settlement>('leases/' + id + '/settlement?date=' + encodeURIComponent(date))
}

export function recordPayment(
  { id, version }: Lease,
  kind: string,
  amount: number | string,
  paidOn: string,
  note: string,
) {
  return api<Detail>('leases/' + id + '/payments', 'POST', { version, kind, amount, paidOn, note })
}

export function endLease({ id, version }: Lease, date: string, note: string) {
  return api<Detail>('leases/' + id + '/end', 'POST', { version, date, note })
}

export function voidPayment({ id, version }: Lease, entryId: number, reason: string) {
  return api<Detail>('leases/' + id + '/payments/' + entryId + '/void', 'POST', { version, reason })
}
