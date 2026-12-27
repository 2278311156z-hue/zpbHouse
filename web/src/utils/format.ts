export function dateText(ms: number, withTime = true) {
  if (!ms) return '—'
  const date = new Date(ms + 8 * 3600000).toISOString()
  return date.slice(0, 10) + (withTime ? ' ' + date.slice(11, 16) : '')
}
export const communityLabel = (name: string, district: string, shared: boolean) =>
  shared && district ? name + '-' + district : name

export function address({
  community,
  district,
  sharedName,
  building,
  unit,
  room,
}: {
  community: string
  district: string
  sharedName: boolean
  building: string
  unit: string
  room: string
}) {
  const buildingLabel = /^\d+[A-Za-z]?$/.test(building) ? building + '栋' : building
  const unitLabel = /^\d+$/.test(unit) ? unit + '单元' : unit
  return [communityLabel(community, district, sharedName), buildingLabel, unitLabel, room]
    .filter(Boolean)
    .join(' ')
}

export const formatMoney = (amount: number) =>
  Number(amount).toLocaleString('zh-CN', { maximumFractionDigits: 2 })
