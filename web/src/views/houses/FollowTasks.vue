<script setup lang="ts">
import { CalendarCheck, ChevronLeft, ChevronRight, X } from '@lucide/vue'
import { address } from '../../utils/format'
import { useFollowTasks } from '../../composables/useFollowTasks'
import Modal from '../../Modal.vue'

const props = defineProps<{ revision?: string; openError: string }>()
const emit = defineEmits<{ close: []; changed: []; open: [houseId: number, taskId: number] }>()
const tabs = {
  pending: '全部待办',
  overdue: '已逾期',
  today: '今天',
  upcoming: '明天及以后',
  done: '已完成',
} as const
const { status, mine, page, error, saving, load, complete, retry } = useFollowTasks(
  () => props.revision,
  () => emit('changed'),
)

function close() {
  if (!saving.value) emit('close')
}
</script>

<template>
  <Modal title="跟进待办" class="task-dialog" wide @close="close">
    <div class="dialog-title">
      <CalendarCheck />
      <h2>跟进待办</h2>
      <button class="icon" aria-label="关闭待办" :disabled="saving" @click="close"><X /></button>
    </div>
    <div class="between tabrow">
      <div class="tabs">
        <button
          v-for="(label, state) in tabs"
          :key="state"
          :class="{ selected: status === state }"
          :disabled="saving"
          @click="status = state"
        >
          {{ label
          }}<span :class="{ red: state === 'overdue' && page?.counts.overdue }">{{
            page?.counts[state] ?? '–'
          }}</span>
        </button>
      </div>
      <select v-model="mine" aria-label="待办范围" :disabled="saving">
        <option :value="true">我负责的</option>
        <option :value="false">全部人员</option>
      </select>
    </div>
    <p v-if="error || openError" class="error" role="alert">
      {{ error || openError }}
      <button v-if="error" class="link" @click="retry">重试</button>
    </p>
    <div class="scroll" :key="page?.page">
      <table class="task-table" aria-label="跟进待办列表">
        <thead>
          <tr>
            <th>跟进日期</th>
            <th>房源信息</th>
            <th>跟进事项</th>
            <th>负责人</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody v-if="page">
          <tr v-for="item in page.items" :key="item.id">
            <td>
              <div>{{ item.nextDate }}</div>
              <small v-if="item.done" class="success">已完成</small>
              <small v-else-if="item.nextDate < page.today" class="red">已逾期</small>
              <small v-else-if="item.nextDate === page.today" class="blue">今天</small>
              <small v-else>待跟进</small>
            </td>
            <td>
              <button
                class="link"
                :title="address(item)"
                :disabled="saving"
                @click="emit('open', item.houseId, item.id)"
              >
                <strong>{{ address(item) }}</strong>
              </button>
              <small>{{ item.district }}</small>
            </td>
            <td>
              <div>{{ item.subject || '跟进' }}</div>
              <small :title="item.content">{{ item.content }}</small>
            </td>
            <td>
              <div :title="item.assigneeName">{{ item.assigneeName || '未指派' }}</div>
            </td>
            <td>
              <div class="row">
                <button class="link" :disabled="saving" @click="emit('open', item.houseId, item.id)">
                  查看跟进
                </button>
                <button v-if="!item.done" class="link" :disabled="saving" @click="complete(item.id)">
                  标记完成
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <div v-if="!page && !error" class="empty">正在加载…</div>
      <div v-if="page && !page.items.length" class="empty">
        <CalendarCheck :size="34" />
        <h3>{{ status === 'done' ? '暂无已完成的跟进' : '当前没有待办' }}</h3>
        <small>写跟进时填写下次跟进日期，即可安排回访。</small>
      </div>
    </div>
    <footer v-if="page" class="pagination between">
      <span>共 {{ page.counts[status] }} 条</span>
      <div class="row">
        <button aria-label="上一页" :disabled="page.page <= 1 || saving" @click="load(page.page - 1)">
          <ChevronLeft />
        </button>
        {{ page.page }} / {{ page.pages }}
        <button
          aria-label="下一页"
          :disabled="page.page >= page.pages || saving"
          @click="load(page.page + 1)"
        >
          <ChevronRight />
        </button>
      </div>
    </footer>
  </Modal>
</template>

<style scoped>
.task-dialog.wide {
  height: min(650px, 92vh);
}
.tabrow {
  flex: none;
  gap: 8px;
  padding-bottom: 3px;
}
.tabrow select {
  width: 130px;
}
.scroll {
  flex: 1;
  min-height: 0;
}
.task-table {
  min-width: 800px;
  table-layout: fixed;
}
th:first-child {
  width: 138px;
}
th:nth-child(4) {
  width: 120px;
}
th:last-child {
  width: 195px;
}
td {
  padding-block: 13px;
}
td small {
  display: block;
  margin-top: 5px;
}
td div:not(.row),
td small,
td strong {
  white-space: nowrap;
  text-overflow: ellipsis;
  overflow: hidden;
}
td .link {
  max-width: 100%;
}
</style>
