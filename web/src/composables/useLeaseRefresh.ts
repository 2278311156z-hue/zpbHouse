import { onBeforeUnmount, onMounted, watch } from 'vue'
import { houses } from '../api/houses'

/** 房源修订号同时包含服务器日期。切回、网络恢复或关闭编辑窗口后，核对当前可见视图。 */
export function useLeaseRefresh(
  covered: () => boolean,
  revision: () => string | undefined,
  refresh: (revision: string, stale: () => boolean) => Promise<void>,
) {
  let timer = 0
  let epoch = 0
  let checking = false
  let disposed = false

  async function check() {
    if (disposed || checking || covered() || document.hidden) return
    const current = revision()
    // undefined 表示查询尚在进行，或旧版服务端未提供版本号。
    if (current === undefined) return
    const ticket = epoch
    const stale = () => ticket !== epoch || disposed || covered() || document.hidden
    checking = true
    try {
      const state = await houses.revision()
      if (!stale() && current === revision() && state.revision !== current) {
        await refresh(state.revision, stale)
      }
    } catch {
      // 内网中断期间保留上次的账单和列表，重连后再核对。
    } finally {
      checking = false
      if (ticket !== epoch && !disposed && !covered()) void check()
    }
  }

  watch(covered, (paused) => {
    epoch++
    if (!paused) void check()
  })
  onMounted(() => {
    timer = window.setInterval(check, 30000)
    document.addEventListener('visibilitychange', check)
    window.addEventListener('focus', check)
    window.addEventListener('online', check)
  })
  onBeforeUnmount(() => {
    disposed = true
    clearInterval(timer)
    document.removeEventListener('visibilitychange', check)
    window.removeEventListener('focus', check)
    window.removeEventListener('online', check)
  })
}
