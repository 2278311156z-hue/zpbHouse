<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Monitor, RefreshCw, X } from '@lucide/vue'
import { api, explain, session } from './api'
import { dateText } from './utils/format'
import Modal from './Modal.vue'

type Device = {
  id: string
  name: string
  ip: string
  build: number
  lastSeen: number
  online: boolean
  legacy: boolean
  state: 'idle' | 'countdown' | 'downloading' | 'installing' | 'restarting' | 'failed' | 'updated' | 'closed'
}
type Snapshot = { build: number; force: boolean; devices: Device[] }
const props = defineProps<{ publishing: boolean }>()
const emit = defineEmits<{ close: [] }>()
const devices = ref<Device[]>([])
const ready = ref(false)
const error = ref('')
const saving = ref(false)
const change = ref<{ build: number; force: boolean }>()
const changeError = ref('')
const active = ref('全部电脑')
const filters = computed(() => [
  { name: '全部电脑', items: devices.value },
  { name: '在线', items: devices.value.filter((item) => item.online) },
  { name: '待更新', items: devices.value.filter((item) => item.build < session.clientBuild) },
  {
    name: '更新失败',
    items: devices.value.filter((item) => item.state === 'failed' && item.build < session.clientBuild),
  },
])
const rows = computed(() => filters.value.find((filter) => filter.name === active.value)!.items)
const states = {
  countdown: '更新倒计时',
  downloading: '正在下载',
  installing: '正在安装',
  restarting: '正在重启',
  failed: '更新失败',
}
function status(item: Device) {
  if (!session.clientBuild) return '尚未发布'
  if (item.build > session.clientBuild) return '高于发布版本'
  if (item.build === session.clientBuild) return item.state === 'updated' ? '更新成功' : '已是最新'
  if (item.state === 'failed') return states.failed
  if (item.legacy) return '需手动更新'
  if (!item.online) return session.clientForce ? '上线后更新' : '待更新'
  if (item.state === 'idle' || item.state === 'updated' || item.state === 'closed') {
    return session.clientForce ? '等待强制更新' : '待更新'
  }
  return states[item.state]
}
function lastSeen(time: number) {
  return time ? dateText(time) + ':' + new Date(time).toISOString().slice(17, 19) : '—'
}

// Pause while an administrator reviews a change. Ignore replies started before a publish or mode switch.
let timer = 0
let generation = 0
let closed = false
function pause() {
  generation++
  clearTimeout(timer)
}
async function refresh() {
  pause()
  if (closed || props.publishing || change.value) return
  const request = generation
  try {
    const data = await api<Snapshot>('client-release/devices')
    if (request !== generation) return
    session.clientBuild = data.build
    session.clientForce = data.force
    devices.value = data.devices.sort(
      (a, b) =>
        Number(b.online) - Number(a.online) ||
        a.name.localeCompare(b.name, 'zh-CN') ||
        a.ip.localeCompare(b.ip),
    )
    ready.value = true
    error.value = ''
  } catch (e) {
    if (request === generation) error.value = explain(e)
  } finally {
    if (request === generation) timer = window.setTimeout(refresh, 5000)
  }
}
function review() {
  pause()
  changeError.value = ''
  change.value = { build: session.clientBuild, force: !session.clientForce }
}
function cancel() {
  if (saving.value) return
  change.value = undefined
  void refresh()
}
async function confirm() {
  if (!change.value || saving.value || !session.local) return
  saving.value = true
  try {
    await api('client-release/mode', 'POST', change.value)
    session.clientForce = change.value.force
    change.value = undefined
    void refresh()
  } catch (e) {
    changeError.value = explain(e)
  } finally {
    saving.value = false
  }
}
onMounted(refresh)
watch(() => props.publishing, refresh)
onBeforeUnmount(() => {
  closed = true
  pause()
})
</script>

<template>
  <Modal title="客户端版本管理" class="devices" @close="emit('close')">
    <div class="dialog-title">
      <Monitor />
      <h2>客户端版本管理</h2>
      <button class="icon" aria-label="关闭" @click="emit('close')"><X /></button>
    </div>
    <div class="release between">
      <div class="row">
        <span>最新版本</span><strong>{{ session.clientBuild || '尚未发布' }}</strong>
        <template v-if="session.clientBuild">
          <span class="badge" :class="session.clientForce ? 'orange' : 'sky'">{{
            session.clientForce ? '强制更新' : '普通更新'
          }}</span>
          <button v-if="session.local" class="link" :disabled="!ready || !!error" @click="review">
            切换为{{ session.clientForce ? '普通更新' : '强制更新' }}
          </button>
        </template>
      </div>
      <slot />
    </div>
    <div class="between device-filters">
      <div class="row">
        <button
          v-for="filter in filters"
          :key="filter.name"
          :aria-pressed="active === filter.name"
          @click="active = filter.name"
        >
          {{ filter.name }}<span>{{ filter.items.length }}</span>
        </button>
      </div>
      <button class="link" @click="refresh"><RefreshCw />刷新</button>
    </div>
    <p v-if="error" class="error" role="alert">
      {{ error }}<template v-if="ready"> · 当前显示上次结果</template>
    </p>
    <div class="scroll">
      <table aria-label="客户端版本列表">
        <thead>
          <tr>
            <th>序号</th>
            <th>电脑名称</th>
            <th>内网 IP</th>
            <th>当前版本</th>
            <th>连接状态</th>
            <th>更新状态</th>
            <th>最近联系时间</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(item, index) in rows" :key="item.id || item.ip">
            <td>{{ index + 1 }}</td>
            <td>
              <strong :title="item.name">{{ item.name || (item.legacy ? '旧版客户端' : '未知电脑') }}</strong>
            </td>
            <td :title="item.ip">
              {{ item.ip === '127.0.0.1' || item.ip === '::1' ? session.lan || '服务器本机' : item.ip }}
            </td>
            <td class="build">{{ item.build || '—' }}</td>
            <td>
              <span class="badge" :class="{ green: item.online }">{{ item.online ? '在线' : '离线' }}</span>
            </td>
            <td
              :class="
                item.build >= session.clientBuild
                  ? 'success'
                  : item.state === 'failed'
                    ? 'red'
                    : item.legacy
                      ? 'legacy'
                      : 'blue'
              "
            >
              {{ status(item) }}
            </td>
            <td>{{ lastSeen(item.lastSeen) }}</td>
          </tr>
        </tbody>
      </table>
      <div v-if="!rows.length && !error" class="empty">
        <Monitor :size="36" />
        <template v-if="!ready">正在获取客户端信息…</template>
        <template v-else-if="!devices.length"
          >暂无客户端连接记录，电脑打开客户端并连接后会自动显示。</template
        >
        <template v-else>暂无{{ active }}的客户端</template>
      </div>
    </div>
    <footer>
      <small>每 5 秒刷新 · 超过 45 秒未联系视为离线。旧版客户端首次更新需手动确认。</small>
      <small v-if="!session.local">请在服务器本机发布或更改更新方式。</small>
    </footer>
  </Modal>
  <Modal v-if="change" title="更改更新方式" @close="cancel">
    <div class="dialog-title">
      <Monitor />
      <h2>更改更新方式</h2>
      <button class="icon" aria-label="关闭" :disabled="saving" @click="cancel"><X /></button>
    </div>
    <div class="form-stack">
      <strong>将版本 {{ change.build }} 切换为{{ change.force ? '强制更新' : '普通更新' }}？</strong>
      <p v-if="change.force">
        请先通知员工保存工作。低于此版本的客户端（包括本机）检测到更新后，倒计时 60
        秒将自动更新并重启，未保存的内容可能丢失。离线电脑下次连接时更新，旧版客户端首次需手动确认。
      </p>
      <p v-else>员工可自行选择更新时机。已开始安装的更新不会回退，已更新的电脑不受影响。</p>
      <p v-if="changeError" class="error" role="alert">{{ changeError }}</p>
    </div>
    <div class="dialog-actions">
      <button :disabled="saving" @click="cancel">取消</button>
      <button :disabled="saving" :class="change.force ? 'danger' : 'primary'" @click="confirm">
        确认切换
      </button>
    </div>
  </Modal>
</template>

<style scoped>
.devices[open] {
  width: min(1080px, 96vw);
  height: min(690px, 90vh);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.release {
  padding: 17px 24px;
  background: linear-gradient(100deg, #f3f8ff, #fcfdff);
  border-bottom: 1px solid var(--border);
  flex-wrap: wrap;
}
.release .row {
  flex-wrap: wrap;
  color: #526584;
}
.release strong {
  font:
    600 17px Consolas,
    monospace;
}
.release .link {
  font-size: 13px;
  margin-left: 6px;
}
.device-filters {
  padding: 12px 24px;
  flex-wrap: wrap;
}
.device-filters .row {
  gap: 5px;
  flex-wrap: wrap;
}
.device-filters .row button {
  border: 0;
  font-size: 13px;
  color: #536581;
  padding: 0 12px;
  height: 34px;
}
.device-filters button span {
  font-size: 12px;
  background: #eff3fa;
  padding: 1px 7px;
  border-radius: 10px;
}
.device-filters .row [aria-pressed='true'] {
  color: var(--blue);
  background: var(--light);
  font-weight: 600;
}
.device-filters [aria-pressed='true'] span {
  background: white;
}
td {
  padding-block: 14px;
  font-size: 13px;
}
td:first-child,
td:last-child {
  color: var(--muted);
}
td strong {
  display: block;
  max-width: 190px;
  overflow: hidden;
  text-overflow: ellipsis;
}
.build {
  font:
    14px Consolas,
    monospace;
}
.legacy {
  color: #ac5e0a;
}
footer {
  display: flex;
  justify-content: space-between;
  gap: 6px;
  flex-wrap: wrap;
  padding: 14px 24px;
  background: #fbfcff;
  border-top: 1px solid var(--border);
}
.devices > .error {
  margin: 0 24px 10px;
}
@media (max-height: 560px), (max-width: 780px) {
  .devices[open] {
    height: 95vh;
  }
  .devices > .dialog-title,
  .release,
  .device-filters,
  footer {
    padding: 8px 14px;
  }
  .device-filters .row button {
    padding-inline: 6px;
  }
}
</style>
