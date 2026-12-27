import { ref, useTemplateRef, shallowRef, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { explain, alertText } from '../api'
import { houses } from '../api/houses'
import type { Selection } from '../addresses'
import type { Person } from '../types/account'
import { type HousePage, type HouseOptions, statuses, defaultHouseFilters, houseQuery } from '../models/house'

interface HouseListContext {
  selection: () => Selection | undefined
  clearSelection: () => void
  hasDialog: () => boolean
  isSaving: () => boolean
}

export function useHouseList(context: HouseListContext) {
  const tabs = ['全部房源', ...statuses]
  const tab = ref(tabs[0])
  const searchText = ref('')
  const trash = ref(false)
  const size = ref(10)
  const sort = ref('updatedAt')
  const asc = ref(false)
  const criteria = ref(defaultHouseFilters())
  const filters = computed(() => Object.values(criteria.value).filter(Boolean).length)
  const searching = computed(
    () => !!context.selection() || !!searchText.value.trim() || filters.value > 0 || tab.value !== tabs[0],
  )
  const people = shallowRef<Person[]>([])
  const options = shallowRef<HouseOptions>({
    districts: [],
    communities: [],
    orientations: [],
    decorations: [],
  })
  const result = shallowRef<HousePage>()
  const rows = computed(() => result.value?.items ?? [])
  const total = computed(() => result.value?.total ?? 0)
  const counts = computed(() => {
    const all = result.value?.counts ?? {}
    return { ...all, [tabs[0]]: Object.values(all).reduce((a, b) => a + b, 0) }
  })
  const page = computed(() => result.value?.page ?? 1)
  const pages = computed(() => Math.max(1, Math.ceil(total.value / size.value)))
  const numbers = computed(() =>
    [...new Set([1, page.value - 2, page.value - 1, page.value, page.value + 1, page.value + 2, pages.value])]
      .filter((n) => n >= 1 && n <= pages.value)
      .sort((a, b) => a - b),
  )

  function reset() {
    const before = params.value
    if (context.selection()) context.clearSelection()
    criteria.value = defaultHouseFilters()
    searchText.value = ''
    tab.value = tabs[0]
    sort.value = 'updatedAt'
    asc.value = false
    if (params.value === before && wantedPage !== 1) void load(1)
  }

  function sortBy(field: string) {
    asc.value = sort.value !== field || !asc.value
    sort.value = field
  }
  const params = computed(() =>
    houseQuery(criteria.value, {
      communityId: context.selection()?.id || 0,
      q: searchText.value.trim(),
      status: tab.value === tabs[0] ? '' : tab.value,
      size: size.value,
      deleted: trash.value,
      sort: sort.value,
      asc: asc.value,
    }),
  )
  const failed = ref('')
  const list = useTemplateRef<HTMLElement>('list')
  let displayedQuery = ''
  let request = 0
  let timer = 0
  let debounce = 0
  let checking = false
  let unmounted = false
  let pending = false
  let optionsRevision = ''
  let optionsRequest = 0
  let wantedPage = 1

  async function loadOptions(revision: string) {
    if (revision === optionsRevision) return
    const id = ++optionsRequest
    try {
      const [data, staff] = await Promise.all([houses.options(trash.value), houses.people()])
      if (id !== optionsRequest || unmounted) return
      options.value = data
      people.value = staff
      optionsRevision = revision
    } catch (e) {
      if (id === optionsRequest && !unmounted) alertText.value = explain(e)
    }
  }

  async function load(n: number) {
    clearTimeout(debounce)
    const id = ++request
    const query = params.value
    pending = true
    wantedPage = n
    try {
      const data = await houses.page(query, n)
      if (unmounted || id !== request || query !== params.value) return
      failed.value = ''
      if (query !== displayedQuery || page.value !== data.page) list.value?.scrollTo(0, 0)
      displayedQuery = query
      wantedPage = data.page
      result.value = data
      void loadOptions(data.revision)
    } catch (e) {
      if (!unmounted && id === request) failed.value = explain(e)
    } finally {
      if (id === request) pending = false
    }
  }

  watch(params, (value, old) => {
    // 输入防抖期间也要立即废弃旧请求，避免旧结果覆盖新筛选。
    request++
    clearTimeout(debounce)
    pending = true
    wantedPage = 1
    const typing = new URLSearchParams(value).get('q') !== new URLSearchParams(old).get('q')
    if (typing && searchText.value) debounce = window.setTimeout(() => void load(1), 220)
    else void load(1)
  })
  function toggleTrash() {
    optionsRequest++
    optionsRevision = ''
    result.value = undefined
    trash.value = !trash.value
    failed.value = ''
    wantedPage = 1
    reset()
  }

  async function checkRevision() {
    if (checking || pending || context.hasDialog() || context.isSaving() || document.hidden) return
    const id = request
    checking = true
    try {
      const state = await houses.revision()
      if (unmounted || id !== request || context.hasDialog() || document.hidden) return
      if (state.revision !== result.value?.revision || failed.value) await load(wantedPage)
      else if (state.revision !== optionsRevision) void loadOptions(state.revision)
    } catch {
      // 连接状态由页头提示，短暂断线时保留当前列表。
    } finally {
      checking = false
    }
  }

  function retry() {
    return load(wantedPage)
  }

  onMounted(() => {
    void load(1)
    timer = window.setInterval(checkRevision, 30000)
    document.addEventListener('visibilitychange', checkRevision)
  })
  onBeforeUnmount(() => {
    unmounted = true
    clearTimeout(debounce)
    clearInterval(timer)
    document.removeEventListener('visibilitychange', checkRevision)
  })

  return {
    tabs,
    tab,
    searchText,
    trash,
    size,
    sort,
    criteria,
    filters,
    searching,
    people,
    options,
    result,
    rows,
    total,
    counts,
    page,
    pages,
    numbers,
    reset,
    sortBy,
    params,
    failed,
    load,
    toggleTrash,
    retry,
  }
}
