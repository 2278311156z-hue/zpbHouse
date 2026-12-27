import { api } from '../api'
import type { House, HouseOptions, HousePage, FollowDraft, TaskPage, TaskState } from '../models/house'
import type { Person } from '../types/account'

export const houses = {
  options: (deleted: boolean) => api<HouseOptions>('houses/options?deleted=' + deleted),
  people: () => api<Person[]>('people'),
  page: (query: string, page: number) => api<HousePage>('houses/page?' + query + '&page=' + page),
  revision: () => api<{ revision: string }>('houses/revision'),
  detail: (id: number) => api<House>('houses/' + id),
  save: (draft: House) =>
    draft.id ? api<House>('houses/' + draft.id, 'PUT', draft) : api<House>('houses', 'POST', draft),
  addFollow: (id: number, follow: FollowDraft) => api('houses/' + id + '/follows', 'POST', follow),
  tasks: (status: TaskState, mine: boolean, page: number) =>
    api<TaskPage>('houses/tasks?' + new URLSearchParams({ status, mine: String(mine), page: String(page) })),
  finishTask: (id: number) => api('follows/' + id + '/done', 'POST'),
  restore: (id: number) => api('houses/' + id + '/restore', 'POST'),
  remove: (id: number) => api('houses/' + id, 'DELETE'),
}
