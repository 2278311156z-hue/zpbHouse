import { onBeforeUnmount, onMounted, ref, watch, type Ref } from 'vue'
import { explain } from '../api'

/** 初次进入、保存后和回到窗口时读取当前页。后台同步不覆盖编辑期间的内容。 */
export function usePageData<T>(
  read: () => Promise<T>,
  apply: (value: T) => void,
  error: Ref<string>,
  editing: () => boolean,
) {
  const loading = ref(true)
  let version = 0
  let inFlight = false
  let timer = 0

  async function load() {
    const ticket = ++version
    inFlight = true
    try {
      const value = await read()
      if (ticket !== version) return
      apply(value)
      error.value = ''
    } catch (e) {
      if (ticket === version) error.value = explain(e)
    } finally {
      if (ticket === version) {
        inFlight = false
        loading.value = false
      }
    }
  }

  function resume() {
    if (!inFlight && !document.hidden && !editing()) void load()
  }

  watch(
    editing,
    (paused) => {
      if (paused) {
        version++
        inFlight = false
      } else if (loading.value) resume()
    },
    { flush: 'sync' },
  )
  onMounted(() => {
    void load()
    timer = window.setInterval(resume, 60000)
    window.addEventListener('focus', resume)
    window.addEventListener('online', resume)
    document.addEventListener('visibilitychange', resume)
  })
  onBeforeUnmount(() => {
    version++
    clearInterval(timer)
    window.removeEventListener('focus', resume)
    window.removeEventListener('online', resume)
    document.removeEventListener('visibilitychange', resume)
  })
  return { loading, load }
}
