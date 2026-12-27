import { api } from '../api'
import type { House, HouseOptions, HousePage } from '../models/house'
import type { Person } from '../types/account'

export const houses = {
  options: (deleted: boolean) => api<HouseOptions>('houses/options?deleted=' + deleted),
  people: () => api<Person[]>('people'),
  page: (query: string, page: number) => api<HousePage>('houses/page?' + query + '&page=' + page),
  revision: () => api<{ revision: string }>('houses/revision'),
  detail: (id: number) => api<House>('houses/' + id),
  restore: (id: number) => api('houses/' + id + '/restore', 'POST'),
  remove: (id: number) => api('houses/' + id, 'DELETE'),
}
