import { onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { explain } from '../api'
import { houses } from '../api/houses'
import type { TaskPage, TaskState } from '../models/house'

export function useFollowTasks(revision: () => string | undefined, changed: () => void) {
  const status = ref<TaskState>('pending')
  const mine = ref(true)
  const page = shallowRef<TaskPage>()
  const error = ref('')
  const saving = ref(false)
  let generation = 0
  let closed = false
  let target = 1

  async function load(number: number) {
    const request = ++generation
    target = number
    try {
      const result = await houses.tasks(status.value, mine.value, number)
      if (request !== generation) return
      target = result.page
      page.value = result
      error.value = ''
    } catch (e) {
      if (request === generation) error.value = explain(e)
    }
  }

  async function complete(id: number) {
    if (saving.value) return
    saving.value = true
    try {
      await houses.finishTask(id)
      if (closed) return
      changed()
      await load(target)
    } catch (e) {
      error.value = explain(e)
    } finally {
      saving.value = false
    }
  }

  watch(
    [status, mine],
    () => {
      page.value = undefined
      error.value = ''
      void load(1)
    },
    { immediate: true },
  )
  // 与房源列表共享版本检查，新增、交接、完成或跨日后刷新当前页。
  watch(revision, () => void load(target))
  onBeforeUnmount(() => {
    closed = true
    generation++
  })

  return { status, mine, page, error, saving, load, complete, retry: () => load(target) }
}
