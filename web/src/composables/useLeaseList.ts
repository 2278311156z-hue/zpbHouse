import { computed, onBeforeUnmount, onMounted, ref, shallowRef, useTemplateRef, watch } from 'vue'
import { explain } from '../api'
import { useLeaseRefresh } from './useLeaseRefresh'
import { getLeases } from '../api/leases'
import type { LeasePage } from '../types/lease'

export function useLeaseList(hasDialog: () => boolean) {
  const tabs = ['全部租约', '待收款', '已欠租', '即将到期', '待退租', '待结算', '已结束']
  const query = ref('')
  const tab = ref(tabs[0])
  const size = ref(10)
  const error = ref('')
  const list = useTemplateRef<HTMLDivElement>('list')
  const result = shallowRef<LeasePage>()
  const page = computed(() => result.value?.page ?? 1)
  const total = computed(() => result.value?.counts[tab.value] ?? 0)
  const pages = computed(() => Math.max(1, Math.ceil(total.value / size.value)))
  let sequence = 0
  let debounce = 0
  let wantedPage = 1
  let pending = false
  let disposed = false

  const paused = () => disposed || hasDialog() || document.hidden

  async function load(pageNumber = wantedPage, reset = false, background = false) {
    clearTimeout(debounce)
    const id = ++sequence
    pending = true
    wantedPage = pageNumber
    try {
      const data = await getLeases(query.value, tab.value, pageNumber, size.value)
      if (id !== sequence || (background && paused())) return
      if (reset || page.value !== data.page) list.value?.scrollTo(0, 0)
      wantedPage = data.page
      result.value = data
      error.value = ''
    } catch (e) {
      // 自动检查失败时保留可操作的列表，下一轮再试。
      if (id === sequence && !background) error.value = explain(e)
    } finally {
      if (id === sequence) pending = false
    }
  }

  watch([query, tab, size], ([text], [previous]) => {
    // 输入防抖期间也不能让旧结果或后台刷新覆盖新筛选。
    sequence++
    clearTimeout(debounce)
    pending = true
    wantedPage = 1
    if (text && text !== previous) debounce = window.setTimeout(() => void load(1, true), 230)
    else void load(1, true)
  })

  function resetSearch() {
    query.value = ''
    tab.value = tabs[0]
  }

  useLeaseRefresh(
    hasDialog,
    () => {
      if (pending) return undefined
      if (!result.value || error.value) return ''
      return result.value.revision
    },
    () => load(wantedPage, false, true),
  )
  onMounted(() => void load())
  onBeforeUnmount(() => {
    disposed = true
    sequence++
    clearTimeout(debounce)
  })

  return { tabs, query, tab, size, error, result, page, total, pages, load, resetSearch }
}
