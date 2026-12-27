import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { explain } from '../api'
import { getRentStatistics } from '../api/leases'
import type { RentStatistics } from '../types/lease'
import { useLeaseRefresh } from './useLeaseRefresh'

export function useRentStatistics(today: string) {
  const scopes = ['全部', '按年', '按月'] as const
  const scope = ref<(typeof scopes)[number]>('按月')
  const current = ref(today)
  const year = ref(today.slice(0, 4))
  const month = ref(today.slice(5, 7))
  const report = shallowRef<RentStatistics>()
  const error = ref('')
  const loading = ref(false)
  let sequence = 0

  const period = computed(() => {
    if (scope.value === '全部') return 'all'
    if (scope.value === '按年') return year.value
    return year.value + '-' + month.value
  })

  const years = computed(() => {
    // 以服务器年份和当前选择为锚点，选择较早年份时也能继续向前查历史。
    const now = Number(current.value.slice(0, 4))
    const start = Math.max(1, Math.min(now, Number(year.value)) - 40)
    const end = Math.min(9999, Math.max(now, Number(year.value)) + 20)
    return Array.from({ length: end - start + 1 }, (_, n) => String(end - n).padStart(4, '0'))
  })
  const months = Array.from({ length: 12 }, (_, n) => String(n + 1).padStart(2, '0'))
  const isCurrent = computed(() => current.value.startsWith(period.value))

  function goToCurrent() {
    year.value = current.value.slice(0, 4)
    if (scope.value === '按月') month.value = current.value.slice(5, 7)
  }

  async function load() {
    const id = ++sequence
    const requested = period.value
    if (report.value?.period !== requested) report.value = undefined
    loading.value = true
    error.value = ''
    try {
      const data = await getRentStatistics(requested)
      if (id !== sequence || requested !== period.value) return
      current.value = data.today
      report.value = data
    } catch (e) {
      if (id === sequence) error.value = explain(e)
    } finally {
      if (id === sequence) loading.value = false
    }
  }

  watch(period, load, { immediate: true })
  useLeaseRefresh(
    () => false,
    () => {
      if (loading.value) return undefined
      return error.value ? '' : report.value?.revision
    },
    load,
  )
  onBeforeUnmount(() => {
    sequence++
  })
  return { scopes, scope, years, year, months, month, report, loading, error, isCurrent, goToCurrent, load }
}
