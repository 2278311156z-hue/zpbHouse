<script setup lang="ts">
import { ref, shallowRef, onBeforeUnmount } from 'vue'
import {
  Plus,
  Trash2,
  Search,
  SlidersHorizontal,
  ChevronLeft,
  ChevronRight,
  ArchiveRestore,
  HousePlus,
  ArrowUpDown,
  X,
  MessageSquareText,
  CalendarCheck,
} from '@lucide/vue'
import { useHouseList } from './composables/useHouseList'
import { houses } from './api/houses'
import { session, toast, explain, alertText } from './api'
import { type House, recent, createHouseDraft, statusColor, describeHouse } from './models/house'
import { dateText, formatMoney, address } from './utils/format'
import Details from './Details.vue'
import FollowTasks from './views/houses/FollowTasks.vue'
import ExcelTools from './ExcelTools.vue'
import Modal from './Modal.vue'
import { getDirectory, type Directory, type Selection } from './addresses'

const directory = shallowRef<Directory>()
const props = defineProps<{ selection?: Selection }>()
const emit = defineEmits<{ 'clear-selection': [] }>()

const more = ref(false)
const tasksOpen = ref(false)
const taskError = ref('')

function toggleTasks(open: boolean) {
  detailRequest++
  taskError.value = ''
  tasksOpen.value = open
}
const notice = ref('')
const deleting = ref<House>()
const saving = ref(false)
const edit = ref<House>()
const initial = ref(0)
const focusTask = ref<number>()
let detailRequest = 0

const {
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
} = useHouseList({
  selection: () => props.selection,
  clearSelection: () => emit('clear-selection'),
  hasDialog: () => Boolean(edit.value || deleting.value),
  isSaving: () => saving.value,
})

function recycle() {
  detailRequest++
  toggleTrash()
}

async function openHouse(
  house: House | number,
  action: 'edit' | 'follow' | 'remove' = 'edit',
  taskId?: number,
) {
  const id = ++detailRequest
  taskError.value = ''
  try {
    const [data, book] = await Promise.all([
      typeof house === 'number' ? houses.detail(house) : house,
      action === 'remove' ? undefined : getDirectory(),
    ])
    if (id !== detailRequest || trash.value) return
    if (action === 'remove') {
      notice.value = ''
      deleting.value = data
      return
    }
    directory.value = book
    if (!data.id && book) {
      const selected = book.communities.find((c) => c.id === props.selection?.id)
      data.district =
        book.districts.find((d) => d.id === (selected?.districtId || book.defaultDistrictId))?.name || ''
      data.community = selected?.name || ''
    }
    initial.value = action === 'follow' ? 2 : 0
    focusTask.value = taskId
    edit.value = data
  } catch (e) {
    if (id !== detailRequest) return
    if (tasksOpen.value) taskError.value = explain(e)
    else alertText.value = explain(e)
  }
}
async function changeArchiveState(id: number, action: 'restore' | 'remove') {
  if (saving.value) return
  notice.value = ''
  saving.value = true
  try {
    await houses[action](id)
    deleting.value = undefined
    toast(action === 'restore' ? '房源已恢复' : '已移入回收站')
    await load(page.value)
  } catch (e) {
    if (deleting.value) notice.value = explain(e)
    else alertText.value = explain(e)
  } finally {
    saving.value = false
  }
}
onBeforeUnmount(() => {
  // 忽略切换页面前发出的详情请求。
  detailRequest++
})
</script>

<template>
  <div class="page-title between">
    <div class="row">
      <button class="icon" v-if="trash" @click="recycle" aria-label="返回房源管理" title="返回房源管理">
        <ChevronLeft />
      </button>
      <h1>{{ trash ? '房源回收站' : '房源管理' }}</h1>
    </div>
    <div class="row">
      <button
        v-if="!trash"
        aria-label="跟进待办"
        title="数字为我负责的已逾期和今天待办数"
        @click="toggleTasks(true)"
      >
        <CalendarCheck />跟进待办<span class="due-count" v-if="result?.dueTasks">{{ result.dueTasks }}</span>
      </button>
      <ExcelTools v-if="!trash && session.user?.admin" :query="params" @changed="load(1)" />
      <button class="primary" v-if="!trash" :disabled="!result" @click="openHouse(createHouseDraft())">
        <Plus />新增房源
      </button>
    </div>
  </div>
  <section class="card workspace">
    <div class="between tabrow" v-if="!trash">
      <div class="tabs">
        <button v-for="s in tabs" :key="s" :class="{ selected: tab === s }" @click="tab = s">
          {{ s }}<span>{{ counts[s] ?? 0 }}</span>
        </button>
      </div>
      <button v-if="session.user?.admin" class="text-btn" @click="recycle">
        <Trash2 :size="15" />回收站
      </button>
    </div>
    <div class="toolbar">
      <span class="field search"
        ><Search /><input
          type="search"
          maxlength="500"
          v-model="searchText"
          placeholder="搜索小区、门牌、编号、房东或电话"
      /></span>
      <button
        v-if="selection"
        class="tinted selected-community"
        @click="emit('clear-selection')"
        title="清除小区筛选"
      >
        <span>{{ selection.district }} · {{ selection.name }}</span
        ><X :size="14" />
      </button>
      <select v-else aria-label="区域" v-model="criteria.district">
        <option value="">全部区域</option>
        <option v-for="d in options.districts" :key="d">{{ d }}</option>
      </select>
      <select aria-label="户型" v-model="criteria.rooms">
        <option value="">全部户型</option>
        <option value="1">一室</option>
        <option value="2">两室</option>
        <option value="3">三室</option>
        <option value="4">四室及以上</option>
      </select>
      <select aria-label="月租" v-model="criteria.price">
        <option value="">月租不限</option>
        <option value="0-1500">1500 元以下</option>
        <option value="1500-2500">1500 至 2500 元</option>
        <option value="2500-4000">2500 至 4000 元</option>
        <option value="4000-0">4000 元及以上</option>
      </select>
      <button @click="more = !more" :class="{ tinted: more || filters > 0 }">
        <SlidersHorizontal />更多筛选{{ filters ? ' (' + filters + ')' : '' }}
      </button>
      <button class="text-btn" @click="reset">重置</button>
    </div>
    <div v-if="more" class="toolbar extra">
      <label class="row"
        >面积<input type="number" v-model="criteria.minArea" min="0" placeholder="最小" />至<input
          type="number"
          v-model="criteria.maxArea"
          min="0"
          placeholder="最大"
        />㎡</label
      >
      <select v-model="criteria.direction" aria-label="朝向">
        <option value="">全部朝向</option>
        <option v-for="s in options.orientations" :key="s">{{ s }}</option>
      </select>
      <select v-model="criteria.decor" aria-label="装修">
        <option value="">全部装修</option>
        <option v-for="s in options.decorations" :key="s">{{ s }}</option>
      </select>
      <select v-model="criteria.photo" aria-label="图片筛选">
        <option value="">图片不限</option>
        <option>有图</option>
        <option>无图</option>
      </select>
      <select v-model="criteria.owner" aria-label="创建人">
        <option :value="0">全部创建人</option>
        <option v-for="p in people" :value="p.id" :key="p.id">{{ p.name }}</option>
      </select>
    </div>

    <p v-if="failed" class="error" role="alert">
      {{ failed }}<span v-if="result"> 仍显示上次的查询结果。</span>{{ ' ' }}
      <button class="link" @click="retry">重试</button>
    </p>
    <div class="scroll" ref="list">
      <table class="houses">
        <thead>
          <tr>
            <th class="sequence">序号</th>
            <th>房源信息</th>
            <th>状态</th>
            <th>
              <button class="sort" :class="{ blue: sort === 'area' }" @click="sortBy('area')">
                户型 / 面积<ArrowUpDown />
              </button>
            </th>
            <th>
              <button class="sort" :class="{ blue: sort === 'rent' }" @click="sortBy('rent')">
                月租（元）<ArrowUpDown />
              </button>
            </th>
            <th>房东信息</th>
            <th>
              <button class="sort" :class="{ blue: sort === 'follow' }" @click="sortBy('follow')">
                最近跟进<ArrowUpDown />
              </button>
            </th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="(house, index) in rows"
            :key="house.id"
            :data-code="house.code"
            @click="!trash && openHouse(house.id)"
            :class="{ clickable: !trash }"
          >
            <td class="sequence">{{ (page - 1) * Number(size) + index + 1 }}</td>
            <td>
              <div class="address">
                <strong v-if="trash" :title="address(house)">{{ address(house) }}</strong>
                <button
                  v-else
                  class="link house-title"
                  :title="'编辑房源 · ' + address(house)"
                  aria-label="编辑"
                  @click.stop="openHouse(house.id)"
                >
                  <strong>{{ address(house) }}</strong>
                </button>
                <small>{{ house.district }}</small>
              </div>
            </td>
            <td>
              <span :class="['badge', statusColor(house.status)]">{{ house.status }}</span>
            </td>
            <td>
              <div>
                {{ house.bedrooms }}室{{ house.living }}厅{{ house.bathrooms }}卫 · {{ house.area }}㎡
              </div>
              <small>{{ describeHouse(house) }}</small>
            </td>
            <td>
              <span class="price">{{ house.rent ? formatMoney(house.rent) : '待定' }}</span
              ><small class="payment" :title="house.payment">{{ house.payment || '—' }}</small>
            </td>
            <td>
              <div class="contact">{{ house.owners[0]?.name }}</div>
              <small class="contact" :title="house.owners[0]?.phone">{{ house.owners[0]?.phone }}</small>
            </td>
            <td>
              <template v-if="recent(house)"
                ><div class="note" :title="recent(house).content">{{ recent(house).content }}</div>
                <small
                  >{{ recent(house).authorName }} · {{ dateText(recent(house).createdAt, false) }}</small
                ></template
              ><small v-else>暂无跟进</small>
            </td>
            <td @click.stop>
              <button
                v-if="trash"
                class="link"
                :disabled="saving"
                @click="changeArchiveState(house.id, 'restore')"
              >
                <ArchiveRestore />恢复
              </button>
              <div v-else class="ops">
                <button
                  class="link"
                  aria-label="写跟进"
                  title="写跟进"
                  @click="openHouse(house.id, 'follow')"
                >
                  <MessageSquareText :size="15" />跟进
                </button>
                <button
                  v-if="session.user?.admin || session.user?.id === house.creatorId"
                  class="icon remove"
                  aria-label="删除房源"
                  title="移入回收站"
                  @click="openHouse(house.id, 'remove')"
                >
                  <Trash2 :size="15" />
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <div v-if="!result && !failed" class="empty">正在加载…</div>
      <div v-if="result && !total && !failed" class="empty">
        <HousePlus :size="38" />
        <h3>{{ trash ? '回收站暂无匹配的房源' : searching ? '没有符合条件的房源' : '还没有房源' }}</h3>
        <button v-if="!trash && !searching" class="primary" @click="openHouse(createHouseDraft())">
          <Plus />录入第一套房
        </button>
        <button v-else-if="searching" @click="reset">清除筛选</button>
      </div>
    </div>
    <footer class="pagination between" v-if="total">
      <span
        >共 {{ total }} 套<select v-model="size" aria-label="每页显示">
          <option v-for="s in [10, 20, 50]" :value="s" :key="s">{{ s }} 条 / 页</option>
        </select></span
      >
      <div class="row">
        <button aria-label="上一页" :disabled="page <= 1" @click="load(page - 1)"><ChevronLeft /></button>
        <template v-for="(n, i) in numbers" :key="n"
          ><span v-if="i && n > numbers[i - 1] + 1">…</span
          ><button :class="{ chosen: page === n }" @click="load(n)">{{ n }}</button></template
        >
        <button aria-label="下一页" :disabled="page >= pages" @click="load(page + 1)">
          <ChevronRight />
        </button>
      </div>
    </footer>
  </section>
  <FollowTasks
    v-if="tasksOpen"
    :revision="result?.revision"
    :open-error="taskError"
    @close="toggleTasks(false)"
    @open="(houseId, taskId) => openHouse(houseId, 'follow', taskId)"
    @changed="load(page)"
  />
  <Details
    :people="people"
    v-if="edit && directory"
    :house="edit"
    :initial="initial"
    :focus-task="focusTask"
    @close="edit = undefined"
    :directory="directory"
    :next-code="result?.nextCode"
    @changed="load(edit?.id ? page : 1)"
  />
  <Modal v-if="deleting" title="删除房源" @close="deleting = undefined">
    <div class="dialog-title">
      <Trash2 />
      <h2>移入回收站</h2>
      <button class="icon" @click="deleting = undefined"><X /></button>
    </div>
    <div class="form-stack">
      <strong>{{ deleting.code }} · {{ address(deleting) }}</strong>
      <p>
        这套房源和关联的 {{ deleting.photos.length }} 张照片、{{ deleting.follows.length }}
        条跟进将从房源列表移除。管理员可在回收站恢复。
      </p>
      <span v-if="notice" class="error">{{ notice }}</span>
    </div>
    <div class="dialog-actions">
      <button @click="deleting = undefined">取消</button
      ><button class="danger" :disabled="saving" @click="changeArchiveState(deleting.id, 'remove')">
        确认删除
      </button>
    </div>
  </Modal>
</template>

<style scoped>
.due-count {
  background: #fff0ec;
  color: #bd441d;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 10px;
  font-size: 12px;
}
</style>
