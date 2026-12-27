import { address } from '../utils/format'
import type { House } from './house'

// 门牌和联系人没有独立版本。相关字段一起选择，避免把两份地址或不同联系人的号码拼在一起。
const groups = [
  ['房源地址', 'district', 'community', 'building', 'unit', 'room', 'address'],
  ['房东与联系人', 'owners'],
  ['房屋状态', 'status'],
  ['月租金', 'rent'],
  ['押付方式', 'payment'],
  ['可入住日期', 'availableDate'],
  ['户型', 'bedrooms', 'living', 'bathrooms', 'kitchens', 'balconies'],
  ['建筑面积', 'area'],
  ['楼层', 'floor', 'totalFloors'],
  ['朝向', 'orientation'],
  ['装修', 'decoration'],
  ['梯户', 'elevator'],
  ['建筑年代', 'year'],
  ['配套设施', 'facilities'],
  ['钥匙保管', 'keys'],
  ['房源标签', 'tags'],
  ['房源备注', 'notes'],
] as const satisfies ReadonlyArray<readonly [string, ...(keyof House)[]]>

type Field = (typeof groups)[number][1]
export type Source = 'local' | 'server'
export type Choices = Partial<Record<Field, Source>>
export interface Difference {
  field: Field
  label: string
  original: string
  local: string
  server: string
  source?: Source
}

function display(house: House, field: Field) {
  switch (field) {
    case 'district':
      return [house.district, address(house), house.address].join(' · ')
    case 'owners':
      return house.owners
        .map((owner, i) =>
          [
            i === 0 ? '房东' : '联系人 ' + (i + 1),
            owner.name,
            owner.phone,
            owner.wechat && '微信 ' + owner.wechat,
            owner.notes && '备注 ' + owner.notes,
          ]
            .filter(Boolean)
            .join(' · '),
        )
        .join('\n')
    case 'bedrooms':
      return (
        house.bedrooms +
        '室 ' +
        house.living +
        '厅 ' +
        house.bathrooms +
        '卫 ' +
        house.kitchens +
        '厨 ' +
        house.balconies +
        '阳台'
      )
    case 'floor':
      return (house.floor || '未填') + ' / ' + (house.totalFloors || '未填') + ' 层'
    case 'area':
      return house.area + ' ㎡'
    case 'rent':
      return house.rent ? house.rent + ' 元 / 月' : '待定'
    default:
      return String(house[field] || '未填写')
  }
}

export function compareHouse(original: House, local: House, server: House) {
  const differences: Difference[] = []
  for (const [label, ...keys] of groups) {
    const field = keys[0]
    const read = (value: House) => JSON.stringify(keys.map((key) => value[key]))
    const mine = read(local)
    const theirs = read(server)
    if (mine === theirs) continue
    const before = read(original)
    let source: Source | undefined
    if (mine === before) source = 'server'
    if (theirs === before) source = 'local'
    differences.push({
      field,
      label,
      source,
      original: display(original, field),
      local: display(local, field),
      server: display(server, field),
    })
  }
  return differences
}

export function mergeHouse(original: House, local: House, server: House, choices: Choices) {
  // 基于最新版本复制，保留服务端返回的照片、跟进、版本号及其他只读数据。
  const merged: House = JSON.parse(JSON.stringify(server))
  for (const diff of compareHouse(original, local, server)) {
    const source = diff.source ?? choices[diff.field]
    if (!source) throw new Error('请先选择要保留的内容')
    if (source === 'local') {
      const [, ...keys] = groups.find((group) => group[1] === diff.field)!
      for (const key of keys) Object.assign(merged, { [key]: local[key] })
      if (diff.field === 'district') merged.sharedName = local.sharedName
    }
  }
  return merged
}
