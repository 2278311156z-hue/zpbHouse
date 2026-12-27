<script setup lang="ts">
import { ref, shallowRef, computed, onMounted, watch } from 'vue'
import {
  Info,
  Plus,
  Search,
  RefreshCw,
  MapPin,
  Star,
  Trash2,
  X,
  ChevronLeft,
  ChevronRight,
  MapPinned,
} from '@lucide/vue'
import Modal from './Modal.vue'
import { api, explain, session, toast } from './api'
import { communityLabel } from './utils/format'
import {
  communityOptions,
  getDirectory,
  keyOf,
  matchesName,
  type Community,
  type CommunityOption,
  type Directory,
  type District,
  type Selection,
} from './addresses'

const emit = defineEmits<{ browse: [Selection] }>()
const data = shallowRef<Directory>({ districts: [], communities: [], defaultDistrictId: 0 })
const admin = computed(() => session.user?.admin)
const selected = ref(0)
const q = ref('')
const source = ref('')
const used = ref(false)
const page = ref(1)
const showSources = ref(false)
const loading = ref(false)
const error = ref('')
const saving = ref(false)
const districts = computed(() => new Map(data.value.districts.map((d) => [d.id, d])))
const district = computed(() => districts.value.get(selected.value))
const counts = computed(() => {
  const totals = new Map<number, number>()
  for (const row of data.value.communities) totals.set(row.districtId, (totals.get(row.districtId) || 0) + 1)
  return totals
})
const communities = computed(() => communityOptions(data.value))
const filtered = computed(() => {
  const query = keyOf(q.value)
  return communities.value.items.filter(
    (c) =>
      (!selected.value || c.districtId === selected.value) &&
      (!used.value || c.count > 0) &&
      (!source.value || c.builtin === (source.value === 'builtin')) &&
      matchesName(c.label || c.name, query),
  )
})
const list = ref<HTMLElement>()
watch([q, selected, source, used, page], () => list.value?.scrollTo(0, 0))
const size = 12
const pages = computed(() => Math.max(1, Math.ceil(filtered.value.length / size)))
const offset = computed(() => (page.value - 1) * size)
const visible = computed(() => filtered.value.slice(offset.value, offset.value + size))
const numbers = computed(() =>
  [...new Set([1, page.value - 1, page.value, page.value + 1, pages.value])].filter(
    (n) => n > 0 && n <= pages.value,
  ),
)
watch([q, selected, source, used], () => (page.value = 1))
watch(pages, (n) => (page.value = Math.min(page.value, n)))
function reset() {
  q.value = source.value = ''
  used.value = false
  selected.value = 0
  page.value = 1
}
async function load() {
  loading.value = true
  try {
    data.value = await getDirectory()
    if (!districts.value.has(selected.value)) selected.value = 0
    error.value = ''
  } catch (e) {
    error.value = explain(e)
  } finally {
    loading.value = false
  }
}
onMounted(load)
async function setDefault() {
  const id = selected.value === data.value.defaultDistrictId ? 0 : selected.value
  saving.value = true
  try {
    const result = await api<{ defaultDistrictId: number }>('addresses/default', 'PUT', { districtId: id })
    data.value = { ...data.value, ...result }
    toast(id ? '已设为我新增房源时的默认区县' : '已取消默认区县')
  } catch (e) {
    error.value = explain(e)
  } finally {
    saving.value = false
  }
}
type Kind = '新增区县' | '新增小区' | '编辑小区' | '删除小区' | '删除区县'
const modal = ref<Kind>()
const name = ref('')
const parent = ref(0)
const editing = ref<Community>()
const message = ref('')
const removing = computed(() => modal.value?.startsWith('删除'))
const isDistrict = computed(() => modal.value?.endsWith('区县'))
const confirmed = ref(false)
watch([name, parent, modal], () => (confirmed.value = false))
const namesake = computed(() => {
  if (modal.value !== '新增小区' || !parent.value) return undefined
  const matches = communities.value.find(name.value)
  if (
    !matches.length ||
    matches.some((c) => c.districtId === parent.value) ||
    keyOf(matches[0].name) !== keyOf(name.value)
  ) {
    return undefined
  }
  const label = communityLabel(matches[0].name, districts.value.get(parent.value)!.name, true)
  if (!communities.value.find(label).length) return { other: matches[0], label }
  return undefined
})
const conflict = computed(() => {
  if (removing.value || !keyOf(name.value)) return ''
  if (isDistrict.value) {
    return data.value.districts.some((d) => keyOf(d.name) === keyOf(name.value)) ? '该区县已存在' : ''
  }
  const row = editing.value
  if (row && row.districtId === parent.value && row.name === name.value) return ''
  const matches = communities.value.find(name.value).filter((c) => c.id !== row?.id)
  if (matches.some((c) => c.districtId === parent.value)) return '该区县已有同名小区，请直接使用'
  if (namesake.value && confirmed.value) return ''
  return matches.length
    ? '该小区已属于' + matches.map((c) => c.district).join('、') + '，请勿跨区重复创建'
    : ''
})
function open(kind: Kind, row?: Community) {
  modal.value = kind
  editing.value = row
  message.value = ''
  parent.value = row?.districtId || selected.value || data.value.defaultDistrictId
  name.value = row?.name || (kind === '删除区县' ? district.value?.name || '' : '')
}
function confirmCommunityRemoval(community: CommunityOption) {
  open('删除小区', community)
  name.value = community.label || community.name
}

function addFromSearch() {
  open('新增小区')
  name.value = q.value
}

function close() {
  if (!saving.value) modal.value = undefined
}
function browse(c: Community) {
  emit('browse', { id: c.id, name: c.name, district: districts.value.get(c.districtId)!.name })
}
async function save() {
  if (saving.value || conflict.value) return
  if (!keyOf(name.value)) {
    message.value = '请填写名称'
    return
  }
  if (!isDistrict.value && !parent.value) {
    message.value = '请选择所属区县'
    return
  }
  saving.value = true
  const current = editing.value
  let savedId = 0
  try {
    if (removing.value) {
      await api(
        'addresses/' +
          (current
            ? 'communities/' + current.id + '?version=' + current.version
            : 'districts/' + parent.value),
        'DELETE',
      )
      if (!current) selected.value = 0
      toast(current ? '小区已删除' : '区县已删除')
    } else if (isDistrict.value) {
      const row = await api<District>('addresses/districts', 'POST', { name: name.value })
      reset()
      selected.value = row.id
      toast('区县已添加')
    } else {
      const other = confirmed.value ? namesake.value?.other : undefined
      const path = current ? '/' + current.id : other ? '/' + other.id + '/namesake' : ''
      const row = await api<Community>('addresses/communities' + path, current ? 'PUT' : 'POST', {
        name: name.value,
        districtId: parent.value,
        version: current?.version ?? other?.version,
      })
      reset()
      selected.value = row.districtId
      savedId = row.id
      toast(current ? '小区已更新' : '小区已添加')
    }
    modal.value = undefined
    await load()
    const index = filtered.value.findIndex((row) => row.id === savedId)
    if (index >= 0) page.value = 1 + Math.floor(index / size)
  } catch (e) {
    message.value = explain(e)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="page-title between">
    <div class="row">
      <h1>地址管理</h1>
      <button class="icon" title="数据来源" aria-label="数据来源" @click="showSources = true">
        <Info />
      </button>
    </div>
    <div class="row">
      <button class="icon refresh" title="刷新" aria-label="刷新" :disabled="loading || saving" @click="load">
        <RefreshCw />
      </button>
      <button :disabled="loading || saving" @click="open('新增区县')"><Plus />新增区县</button>
      <button class="primary" :disabled="loading || saving" @click="open('新增小区')">
        <Plus />新增小区
      </button>
    </div>
  </div>
  <p v-if="error" role="alert" class="error">{{ error }}</p>
  <div class="directory card">
    <aside>
      <div class="caption row">
        <MapPin />西安市<span>{{ data.districts.length }} 个区县</span>
      </div>
      <div class="areas">
        <button :class="{ active: !selected }" @click="selected = 0">
          全部区县<small>{{ data.communities.length }}</small>
        </button>
        <button
          v-for="d in data.districts"
          :key="d.id"
          :class="{ active: selected === d.id }"
          @click="selected = d.id"
        >
          <span :title="d.name">{{ d.name }}</span>
          <Star v-if="data.defaultDistrictId === d.id" class="star" :size="14" aria-label="我的默认区县" />
          <small>{{ counts.get(d.id) || 0 }}</small>
        </button>
      </div>
    </aside>
    <section class="directory-main">
      <header class="caption row">
        <h2 :title="district?.name">{{ district?.name || '全部小区' }}</h2>
        <span>{{ filtered.length }} 个小区</span>
        <div v-if="district" class="row actions">
          <button class="link" :disabled="saving || loading" @click="setDefault">
            <Star :size="15" :class="{ star: district.id === data.defaultDistrictId }" />{{
              district.id === data.defaultDistrictId ? '取消默认' : '设为默认区县'
            }}
          </button>
          <button
            v-if="admin && !district.builtin && !counts.get(district.id)"
            class="link red"
            @click="open('删除区县')"
          >
            删除区县
          </button>
        </div>
      </header>
      <div class="toolbar">
        <span class="field search"
          ><Search /><input
            type="search"
            v-model="q"
            maxlength="160"
            placeholder="搜索小区名称、拼音或首字母"
        /></span>
        <select aria-label="小区来源" v-model="source">
          <option value="">全部来源</option>
          <option value="builtin">系统预置</option>
          <option value="local">本地添加</option>
        </select>
        <label><input type="checkbox" v-model="used" />只看有房源的小区</label>
        <button class="text-btn" @click="reset">重置</button>
      </div>
      <div class="scroll" ref="list">
        <table aria-label="小区列表">
          <thead>
            <tr>
              <th>序号</th>
              <th>小区名称</th>
              <th>所属区县</th>
              <th>房源数</th>
              <th>来源</th>
              <th v-if="admin">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(c, i) in visible" :key="c.id">
              <td>{{ offset + i + 1 }}</td>
              <td>
                <strong :title="c.label || c.name">{{ c.label || c.name }}</strong>
              </td>
              <td>
                <span :title="districts.get(c.districtId)?.name">{{
                  districts.get(c.districtId)?.name
                }}</span>
              </td>
              <td>
                <button v-if="c.count" class="link" title="查看该小区房源" @click="browse(c)">
                  {{ c.count }} 套<ChevronRight :size="14" /></button
                ><span v-else class="muted">0 套</span>
              </td>
              <td>
                <span :class="{ muted: c.builtin }">{{ c.builtin ? '系统预置' : '本地添加' }}</span>
              </td>
              <td v-if="admin">
                <div class="row">
                  <button class="link" @click="open('编辑小区', c)">编辑</button>
                  <button
                    class="icon remove"
                    :disabled="!!(c.count || c.archived)"
                    :title="c.count || c.archived ? '有房源或回收站记录，不能删除' : '删除小区'"
                    aria-label="删除小区"
                    @click="confirmCommunityRemoval(c)"
                  >
                    <Trash2 :size="15" />
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <div v-if="!visible.length" class="empty">
          <MapPinned :size="36" />
          <h3>{{ loading ? '正在加载…' : '没有匹配的小区' }}</h3>
          <button v-if="!loading" @click="addFromSearch"><Plus />添加小区</button>
        </div>
      </div>
      <footer v-if="visible.length" class="pagination between">
        <span>共 {{ filtered.length }} 个小区</span>
        <div class="row">
          <button aria-label="上一页" :disabled="page === 1" @click="page--"><ChevronLeft /></button>
          <template v-for="(n, i) in numbers" :key="n"
            ><span v-if="i && n > numbers[i - 1] + 1">…</span
            ><button :class="{ chosen: n === page }" @click="page = n">{{ n }}</button></template
          >
          <button aria-label="下一页" :disabled="page === pages" @click="page++"><ChevronRight /></button>
        </div>
      </footer>
    </section>
  </div>
  <small class="directory-tip">没找到小区？在房源中手填，保存后自动收录。</small>
  <Modal v-if="showSources" title="数据来源" @close="showSources = false">
    <div class="dialog-title">
      <Info />
      <h2>数据来源</h2>
      <button class="icon" aria-label="关闭" @click="showSources = false"><X /></button>
    </div>
    <div class="form-stack">
      <p>西安市预置地址来自 © OpenStreetMap 贡献者和西安市政府等公开资料。预置名录采用 ODbL 1.0 许可。</p>
      <p>https://www.openstreetmap.org/copyright</p>
      <p>完整来源和许可说明见服务端的 address-data 目录。</p>
    </div>
  </Modal>
  <Modal v-if="modal" :title="modal" @close="close">
    <form @submit.prevent="save">
      <div class="dialog-title">
        <MapPin />
        <h2>{{ modal }}</h2>
        <button type="button" class="icon" aria-label="关闭" @click="close"><X /></button>
      </div>
      <div class="form-stack">
        <p v-if="removing">确定删除{{ isDistrict ? '区县' : '小区' }}“{{ name }}”吗？</p>
        <template v-else>
          <label v-if="!isDistrict"
            >所属区县<select v-model="parent" required @change="message = ''">
              <option :value="0" disabled>请选择所属区县</option>
              <option v-for="d in data.districts" :key="d.id" :value="d.id">{{ d.name }}</option>
            </select></label
          >
          <label
            >{{ isDistrict ? '区县名称' : '小区名称'
            }}<input
              autofocus
              required
              v-model.trim="name"
              :aria-invalid="!!conflict"
              :maxlength="isDistrict ? 100 : 160"
              :placeholder="isDistrict ? '输入区县名称' : '输入小区名称'"
              @input="message = ''"
          /></label>
          <p v-if="editing && (editing.count || editing.archived)" class="hint">
            更改会同步到 {{ editing.count }} 套房源<span v-if="editing.archived"
              >和回收站的 {{ editing.archived }} 套房源</span
            >，请确认区县和名称。
          </p>
        </template>
        <span v-if="conflict || message" class="error" role="alert">{{ conflict || message }}</span>
        <label v-if="namesake" class="row namesake">
          <input type="checkbox" v-model="confirmed" />
          <span>这是另一个同名小区，显示为“{{ namesake.label }}”</span>
        </label>
      </div>
      <div class="dialog-actions">
        <button type="button" @click="close" :disabled="saving">取消</button
        ><button :class="removing ? 'danger' : 'primary'" :disabled="saving || !!conflict">
          {{ removing ? '确认删除' : '保存' }}
        </button>
      </div>
    </form>
  </Modal>
</template>

<style scoped>
.form-stack label.namesake {
  display: flex;
  flex-direction: row;
  align-items: center;
  gap: 8px;
  overflow-wrap: anywhere;
}
.namesake input {
  flex: none;
}
.directory {
  display: grid;
  grid-template-rows: minmax(0, 1fr);
  grid-template-columns: clamp(190px, 17vw, 266px) minmax(0, 1fr);
}
aside {
  display: flex;
  flex-direction: column;
  min-height: 0;
  border-right: 1px solid var(--border);
  background: #fbfcff;
  min-width: 0;
}
.caption {
  flex: none;
  height: 57px;
  padding: 0 22px;
  border-bottom: 1px solid var(--border);
  font-weight: 600;
  font-size: 16px;
}
.caption > svg {
  color: var(--blue);
}
.caption span,
.muted {
  font-weight: 400;
  font-size: 13px;
  color: var(--muted);
}
.caption h2 {
  font-size: 16px;
}
.caption h2,
.areas span,
td strong,
td span {
  white-space: nowrap;
  text-overflow: ellipsis;
  overflow: hidden;
}
.caption span,
.caption .actions {
  flex: none;
}
.actions {
  margin-left: auto;
  font-size: 13px;
}
.star {
  color: #de9616;
  fill: #ffcf54;
}
.areas {
  padding: 10px;
  min-height: 0;
  overscroll-behavior: contain;
  overflow: auto;
  scrollbar-width: thin;
}
.areas button {
  display: flex;
  width: 100%;
  height: 41px;
  justify-content: flex-start;
  border: none;
  background: none;
  margin-bottom: 2px;
  padding: 0 14px;
}
.areas button.active,
.areas button:hover {
  color: var(--blue);
  background: #eaf2ff;
}
.areas button.active {
  font-weight: 600;
}
.areas small {
  margin-left: auto;
  font-weight: 400;
}
.areas .active small {
  color: inherit;
}
.directory-main {
  min-width: 0;
}
.toolbar label {
  margin: 0 6px;
}
.toolbar .search {
  width: clamp(215px, 26vw, 390px);
}
td {
  padding-block: 10px;
}
td strong,
td span {
  display: block;
  max-width: clamp(170px, 32vw, 630px);
}
td span {
  max-width: 11em;
}
th:first-child,
td:first-child {
  text-align: center;
  width: 70px;
  color: #63748c;
}
th:nth-child(2) {
  width: 37%;
}
td .link {
  gap: 2px;
}
.pagination {
  gap: 12px;
}
.directory-tip {
  margin: 12px 4px 0;
}
.form-stack p {
  overflow-wrap: anywhere;
}
input[aria-invalid='true'] {
  border-color: var(--red);
}
@media (max-width: 900px) {
  .directory {
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto minmax(0, 1fr);
  }
  aside {
    border: 0;
    border-bottom: 1px solid var(--border);
  }
  aside .caption {
    display: none;
  }
  .areas {
    display: flex;
    gap: 5px;
  }
  .areas button {
    width: auto;
  }
  .areas small {
    margin-left: 4px;
  }
  .caption {
    padding: 0 14px;
  }
  .toolbar label {
    margin: 0;
  }
}
@media (max-width: 510px) {
  .caption {
    flex-wrap: wrap;
    height: auto;
    padding: 12px;
  }
  .caption .actions {
    width: 100%;
  }
  .page-title .row button {
    padding-inline: 6px;
    min-width: 0;
    font-size: 13px;
  }
  .page-title .row:last-child button svg {
    display: none;
  }
  .page-title .row .refresh {
    display: none;
  }
  .toolbar .search {
    width: 100%;
  }
}
@media (max-height: 600px) {
  .caption {
    height: 38px;
  }
  .areas {
    padding: 5px;
  }
  .directory-tip {
    margin-top: 3px;
    font-size: 11px;
  }
}
</style>
