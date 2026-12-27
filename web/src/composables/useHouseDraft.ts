import { computed, ref, shallowRef } from 'vue'
import { ApiError } from '../api'
import { houses } from '../api/houses'
import type { House } from '../models/house'
import { type Choices, compareHouse, mergeHouse } from '../models/houseMerge'

const copyHouse = (house: House): House => JSON.parse(JSON.stringify(house))
const snapshot = (house: House) =>
  JSON.stringify({ ...house, sharedName: null, photos: null, follows: null, updatedAt: null })

export function useHouseDraft(initial: House) {
  const original = shallowRef(copyHouse(initial))
  const draft = ref(copyHouse(initial))
  const latest = shallowRef<House>()
  const dirty = computed(() => snapshot(draft.value) !== snapshot(original.value))
  const differences = computed(() =>
    latest.value ? compareHouse(original.value, draft.value, latest.value) : [],
  )

  async function persist() {
    const house = draft.value
    try {
      const saved = await houses.save(house)
      original.value = saved
      draft.value = copyHouse(saved)
      return saved
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 409 || !house.id) throw error
      // 重复地址和租约状态限制也返回 409。仅在档案确实更新时进入合并流程。
      const server = await houses.detail(house.id)
      if (server.id !== house.id || !(server.version > original.value.version)) throw error
      latest.value = server
    }
  }

  function applyChoices(choices: Choices) {
    const server = latest.value
    if (!server) return
    draft.value = mergeHouse(original.value, draft.value, server, choices)
    original.value = server
    latest.value = undefined
  }

  return { draft, dirty, latest, differences, persist, applyChoices }
}
