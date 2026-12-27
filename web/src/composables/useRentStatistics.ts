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
  const years = shallowRef([year.value])
  const report = shallowRef<RentStatistics>()
  const error = ref('')
  const loading = ref(false)
  let sequence = 0

  const period = computed(() => {
    if (scope.value === '全部') return 'all'
    if (scope.value === '按年') return year.value
    return year.value + '-' + month.value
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
      years.value = data.years
      // 其他电脑可能刚好取消了该年唯一一份预约，避免下拉框停在空选项。
      if (!data.years.includes(year.value)) {
        year.value = data.today.slice(0, 4)
        if (scope.value !== '全部') return
      }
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
