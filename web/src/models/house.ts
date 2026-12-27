export interface Photo {
  id: number
  category: string
  cover: boolean
  uploaderId: number
}
export interface Follow {
  id: number
  authorId: number
  authorName: string
  createdAt: number
  method: string
  subject: string
  content: string
  nextDate: string
  assigneeId: number | null
  assigneeName: string
  done: boolean
}

export type FollowDraft = Pick<Follow, 'method' | 'subject' | 'content' | 'nextDate' | 'assigneeId'>
export type TaskState = 'pending' | 'overdue' | 'today' | 'upcoming' | 'done'
export type FollowTask = Pick<Follow, 'id' | 'nextDate' | 'assigneeName' | 'subject' | 'content' | 'done'> &
  Pick<House, 'district' | 'community' | 'sharedName' | 'building' | 'unit' | 'room'> & { houseId: number }
export interface TaskPage {
  items: FollowTask[]
  counts: Record<TaskState, number>
  today: string
  page: number
  pages: number
}
export const newOwner = () => ({ name: '', phone: '', wechat: '', notes: '' })
export const statuses = ['空置', '在租', '待入住', '维修中']
export const createHouseDraft = () => ({
  id: 0,
  version: 0,
  code: '',
  creatorId: 0,
  creatorName: '',
  createdAt: 0,
  updatedAt: 0,
  district: '',
  community: '',
  sharedName: false,
  building: '',
  unit: '',
  room: '',
  address: '',
  orientation: '',
  decoration: '',
  elevator: '',
  year: '',
  facilities: '',
  keys: '',
  availableDate: '',
  notes: '',
  status: '空置',
  payment: '',
  tags: '',
  area: 0,
  rent: 0,
  bedrooms: 2,
  living: 1,
  bathrooms: 1,
  kitchens: 1,
  balconies: 1,
  floor: 0,
  totalFloors: 0,
  owners: [newOwner()],
  photos: [] as Photo[],
  follows: [] as Follow[],
})
export type House = ReturnType<typeof createHouseDraft>
export interface HousePage {
  items: House[]
  total: number
  counts: Record<string, number>
  page: number
  revision: string
  nextCode: string
  dueTasks: number
}
export interface HouseOptions {
  districts: string[]
  communities: string[]
  orientations: string[]
  decorations: string[]
}
export const cover = (house: House) => house.photos.find((photo) => photo.cover) ?? house.photos[0]
export const photoUrl = (photo: Photo, small = false) =>
  '/api/photos/' + photo.id + (small ? '?thumb=true' : '')
export const recent = (house: House) => house.follows[0]

export const defaultHouseFilters = () => ({
  district: '',
  rooms: '',
  price: '',
  minArea: '',
  maxArea: '',
  owner: 0,
  photo: '',
  direction: '',
  decor: '',
})

export const statusColor = (status: string) =>
  ({ 空置: 'sky', 在租: 'green', 待入住: 'orange', 维修中: 'grey' })[status]

export function describeHouse({ floor, totalFloors, orientation, decoration }: House) {
  const levels = totalFloors ? floor + '/' + totalFloors : String(floor)
  const floorLabel = floor ? levels + '层' : ''
  return [floorLabel, orientation, decoration].filter(Boolean).join(' · ') || '—'
}

export function houseQuery(
  filters: ReturnType<typeof defaultHouseFilters>,
  options: {
    communityId: number
    q: string
    status: string
    size: number
    deleted: boolean
    sort: string
    asc: boolean
  },
) {
  const query = new URLSearchParams()
  for (const [key, value] of Object.entries({ ...filters, ...options })) {
    if (value !== '' && value !== 0) query.set(key, String(value))
  }
  return query.toString()
}
