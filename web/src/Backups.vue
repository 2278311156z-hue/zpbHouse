<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { DatabaseBackup, HardDrive, RefreshCw, X } from '@lucide/vue'
import { api, explain, session } from './api'
import { dateText } from './utils/format'
import Modal from './Modal.vue'

type Snapshot = { id: string; kind: 'auto' | 'manual' | 'safety'; createdAt: number; size: number }
type State = { items: Snapshot[]; pending: string; busy: string; message: string; error: string }
const labels = { auto: '自动', manual: '手动', safety: '恢复前' }
const emit = defineEmits<{ close: [] }>()
const state = ref<State>()
const selected = ref<Snapshot>()
const loading = ref(false)
const error = ref('')
const busy = computed(() => loading.value || !!state.value?.busy)
const pending = computed(() => state.value?.items.find((item) => item.id === state.value?.pending))
let timer = 0
let closed = false

function selectSnapshot(snapshot?: Snapshot) {
  selected.value = snapshot
  error.value = ''
}

function size(bytes: number) {
  if (bytes < 1024 * 1024) return Math.ceil(bytes / 1024) + ' KB'
  if (bytes < 1024 ** 3) return (bytes / 1024 ** 2).toFixed(1) + ' MB'
  return (bytes / 1024 ** 3).toFixed(2) + ' GB'
}
function time(item: Snapshot) {
  const ms = item.createdAt
  return dateText(ms) + ':' + new Date(ms).toISOString().slice(17, 19)
}
async function run(method = 'GET', suffix = '') {
  if (loading.value || closed) return
  loading.value = true
  error.value = ''
  clearTimeout(timer)
  try {
    state.value = await api<State>('backups' + suffix, method)
    selected.value = undefined
    if (!closed && state.value.busy) timer = window.setTimeout(() => run(), 800)
  } catch (e) {
    error.value = explain(e)
    if (state.value) state.value.busy = ''
  } finally {
    loading.value = false
  }
}
onMounted(() => run())
onBeforeUnmount(() => {
  closed = true
  clearTimeout(timer)
})
</script>

<template>
  <Modal title="备份与恢复" class="backups" @close="emit('close')">
    <div class="dialog-title">
      <DatabaseBackup />
      <h2>备份与恢复</h2>
      <button class="icon" aria-label="关闭" @click="emit('close')"><X /></button>
    </div>
    <template v-if="selected">
      <div class="info">
        <h3>恢复到 {{ time(selected) }}？</h3>
        <p>所有账号和密码、房源、照片、租约与收款记录将回到备份时的状态。软件授权不变。</p>
        <p class="hint">
          请先通知同事保存并退出。校验通过后系统将暂停写入，重启服务时先备份当前数据，再恢复所选版本。
        </p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
      </div>
      <div class="dialog-actions">
        <button :disabled="busy" @click="selectSnapshot()">取消</button>
        <button :disabled="busy" class="danger" @click="run('POST', '/' + selected.id + '/restore')">
          确认恢复
        </button>
      </div>
    </template>
    <template v-else>
      <div class="info">
        <div class="between">
          <div>
            <h3>每日自动备份</h3>
            <p>自动保留最近 7 份，手动和恢复前的备份长期保留。</p>
          </div>
          <button class="primary" :disabled="busy || !!state?.pending" @click="run('POST')">
            <DatabaseBackup />立即备份
          </button>
        </div>
        <p v-if="!session.demo">
          备份位置在服务器的 <code>%USERPROFILE%\.zpb\house\backups</code>，可从服务端打开「备份目录」。
        </p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
        <div v-else-if="state?.pending" class="hint">
          <strong>待恢复{{ pending ? ' · ' + time(pending) : '' }}</strong>
          <p>当前只读。请在服务端点击「停止服务」，再点击「启动服务」，完成后重新登录。</p>
          <button v-if="session.local" :disabled="busy" @click="run('DELETE', '/pending')">撤销恢复</button>
        </div>
        <p v-else-if="state?.busy" role="status" class="hint">正在{{ state.busy }}，可关闭此窗口。</p>
        <p v-else-if="state?.error" role="alert" class="error">{{ state.error }}</p>
        <p v-else-if="state?.message" role="status" class="hint">{{ state.message }}</p>
        <p v-if="!session.local">恢复操作请在服务器本机打开客户端完成。</p>
      </div>
      <div class="scroll" v-if="state?.items.length">
        <table>
          <thead>
            <tr>
              <th>备份时间</th>
              <th>类型</th>
              <th>大小</th>
              <th v-if="session.local">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in state.items" :key="item.id">
              <td>{{ time(item) }}</td>
              <td>{{ labels[item.kind] }}</td>
              <td>{{ size(item.size) }}</td>
              <td v-if="session.local">
                <button class="link" :disabled="busy || !!state.pending" @click="selectSnapshot(item)">
                  恢复
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else-if="state && !busy" class="none">还没有备份，可点击「立即备份」。</p>
      <div class="dialog-actions">
        <span class="row"><HardDrive />数据和备份独立保存，移除程序后仍保留</span>
        <button :disabled="busy" @click="run()"><RefreshCw />刷新</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
.backups {
  width: min(620px, 94vw);
}
.info code {
  overflow-wrap: anywhere;
}
.info {
  display: grid;
  gap: 12px;
  padding: 20px 24px;
}
h3 {
  margin: 0 0 4px;
}
.hint p {
  color: inherit;
}
.hint button {
  margin-top: 8px;
  height: 32px;
}
.scroll {
  max-height: 42vh;
  overscroll-behavior: contain;
}
td {
  padding-block: 12px;
  font-variant-numeric: tabular-nums;
}
th {
  position: sticky;
  top: 0;
}
.none {
  text-align: center;
  padding: 24px;
}
.dialog-actions span {
  margin-right: auto;
  color: #64748b;
  font-size: 13px;
}
</style>
