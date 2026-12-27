import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { explain, session } from '../api'
import { backups } from '../api/backups'
import type { BackupState, Snapshot } from '../types/backup'

const localPollMs = 800
const mirrorPollMs = 1500

export function useBackups() {
  const state = shallowRef<BackupState>()
  const selected = shallowRef<Snapshot>()
  const loading = ref(false)
  const detecting = ref(false)
  const error = ref('')
  const mirrorError = ref('')
  const busy = computed(() => loading.value || !!state.value?.busy)
  const pending = computed(() => state.value?.items.find((item) => item.id === state.value?.pending))
  const mirror = computed(() => {
    const value = state.value?.mirror
    return value && value.status !== 'disabled' ? value : undefined
  })
  const mirroredIds = computed(() => new Set(mirror.value?.ids))
  const syncing = computed(() => mirror.value?.status === 'checking' || mirror.value?.status === 'copying')
  const localAdmin = computed(() => session.local && session.user?.admin)
  const canDetect = computed(
    () =>
      localAdmin.value &&
      mirror.value &&
      !syncing.value &&
      !detecting.value &&
      !busy.value &&
      !state.value?.pending,
  )
  let timer = 0
  let sequence = 0
  let closed = false
  let needsRefresh = false

  function schedulePoll() {
    clearTimeout(timer)
    if (closed || selected.value || loading.value) return
    if (!needsRefresh && !state.value?.busy && !syncing.value) return
    const delay = state.value?.busy ? localPollMs : mirrorPollMs
    timer = window.setTimeout(() => void run(backups.state, 'poll'), delay)
  }

  function selectSnapshot(snapshot?: Snapshot) {
    selected.value = snapshot
    error.value = ''
    schedulePoll()
  }

  // 异盘请求不锁本机操作。用户开始备份或恢复时，较早的状态响应不能覆盖新结果。
  async function run(request: () => Promise<BackupState>, source: 'local' | 'mirror' | 'poll' = 'local') {
    if (loading.value || closed) return
    const id = ++sequence
    clearTimeout(timer)
    if (source === 'local') {
      loading.value = true
      error.value = ''
      mirrorError.value = ''
    } else if (source === 'mirror') {
      detecting.value = true
      mirrorError.value = ''
    }
    let failed = false
    try {
      const data = await request()
      if (id !== sequence || closed) return
      state.value = data
      needsRefresh = false
      if (source === 'local') selected.value = undefined
    } catch (e) {
      if (id !== sequence || closed) return
      failed = true
      if (source === 'mirror') mirrorError.value = explain(e)
      else error.value = explain(e)
    } finally {
      if (source === 'local') loading.value = false
      if (source === 'mirror') {
        detecting.value = false
        // 检测可能与本机操作交错，重新读取一次完整状态。
        if (id !== sequence) needsRefresh = true
      }
      if (!(failed && source === 'poll')) schedulePoll()
    }
  }

  function detect() {
    if (canDetect.value) void run(backups.detect, 'mirror')
  }

  function restore() {
    const target = selected.value
    if (target && !busy.value && !state.value?.pending) void run(() => backups.restore(target.id))
  }

  const refresh = () => run(backups.state)
  onMounted(refresh)
  onBeforeUnmount(() => {
    closed = true
    clearTimeout(timer)
  })

  return {
    state,
    selected,
    busy,
    loading,
    pending,
    error,
    mirror,
    mirroredIds,
    mirrorError,
    localAdmin,
    canDetect,
    selectSnapshot,
    refresh,
    detect,
    restore,
    create: () => run(backups.create),
    cancelRestore: () => run(backups.cancelRestore),
  }
}
