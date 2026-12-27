import { pinyin } from 'pinyin-pro'
import { api } from './api'
import { communityLabel } from './utils/format'

export interface District {
  id: number
  name: string
  builtin: boolean
}
export interface Community extends District {
  districtId: number
  count: number
  archived: number
  version: number
}
export interface Directory {
  districts: District[]
  communities: Community[]
  defaultDistrictId: number
}
export type Selection = { id: number; name: string; district: string }
export type CommunityOption = Community & Selection & { label?: string }
export const getDirectory = () => api<Directory>('addresses')
export const keyOf = (value: string) => value.normalize('NFKC').replace(/\s+/gu, '').toLowerCase()
const namesOrder = new Intl.Collator('zh-CN', { numeric: true })
export function communityOptions(directory: Directory) {
  const districts = new Map(directory.districts.map((d) => [d.id, d.name]))
  const byName = new Map<string, CommunityOption[]>()
  const byLabel = new Map<string, CommunityOption>()
  const items: CommunityOption[] = directory.communities
    .slice()
    .sort((a, b) => b.count - a.count || namesOrder.compare(a.name, b.name) || a.districtId - b.districtId)
    .map((row) => {
      const item = { ...row, district: districts.get(row.districtId)! }
      const key = keyOf(row.name)
      const group = byName.get(key)
      if (group) group.push(item)
      else byName.set(key, [item])
      return item
    })
  // 在筛选区县前判断重名，保证全市搜索、区内搜索和回显的名称一致。
  for (const group of byName.values()) {
    for (const item of group) {
      const qualified = communityLabel(item.name, item.district, true)
      if (group.length > 1) item.label = qualified
      byLabel.set(keyOf(qualified), item)
    }
  }
  function find(name: string) {
    const key = keyOf(name)
    const alias = byLabel.get(key)
    return byName.get(key) ?? (alias ? [alias] : [])
  }
  return { items, find }
}
const readings = new Map<string, string[]>()
export function matchesName(name: string, query: string) {
  if (!query) return true
  const key = keyOf(name)
  if (key.includes(query)) return true
  if (!/^[a-z0-9]+$/.test(query)) return false
  let terms = readings.get(key)
  if (!terms) {
    const parts = pinyin(key, { toneType: 'none', type: 'array' }).filter((s) => /[a-z0-9]/.test(s))
    terms = [parts.join(''), parts.map((s) => s[0]).join('')]
    if (readings.size > 16000) readings.clear()
    readings.set(key, terms)
  }
  return terms.some((part) => part.includes(query))
}
