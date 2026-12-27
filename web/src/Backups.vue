<script setup lang="ts">
import { ref } from 'vue'
import { DatabaseBackup, HardDrive, Upload, X } from '@lucide/vue'
import { session } from './api'
import { useBackups } from './composables/useBackups'
import { dateText } from './utils/format'
import Modal from './Modal.vue'

const labels = { auto: '自动', manual: '手动', safety: '恢复前', import: '导入' }
const zipInput = ref<HTMLInputElement>()
const mirrorLabels = {
  disabled: '',
  checking: '检测中',
  missing: '未连接',
  ready: '待备份',
  copying: '复制中',
  synced: '已同步',
  error: '同步异常',
}
const emit = defineEmits<{ close: [] }>()
const {
  state,
  selected,
  busy,
  loading,
  transfer,
  pending,
  imported,
  error,
  mirror,
  mirroredIds,
  mirrorError,
  localAdmin,
  supportsArchive,
  canTransfer,
  importZip,
  exportZip,
  canDetect,
  selectSnapshot,
  detect,
  restore,
  create,
  cancelRestore,
} = useBackups()

function size(bytes: number) {
  if (bytes < 1024 * 1024) return Math.ceil(bytes / 1024) + ' KB'
  if (bytes < 1024 ** 3) return (bytes / 1024 ** 2).toFixed(1) + ' MB'
  return (bytes / 1024 ** 3).toFixed(2) + ' GB'
}

function time(ms: number) {
  return dateText(ms) + ':' + new Date(ms).toISOString().slice(17, 19)
}
</script>

<template>
  <Modal title="备份与恢复" class="backups" @close="!transfer && emit('close')">
    <div class="dialog-title">
      <DatabaseBackup />
      <h2>备份与恢复</h2>
      <button class="icon" aria-label="关闭" :disabled="!!transfer" @click="emit('close')"><X /></button>
    </div>
    <template v-if="selected">
      <div class="info scroll">
        <h3>恢复到 {{ time(selected.createdAt) }}？</h3>
        <p>所有账号和密码、房源、照片、租约与收款记录将回到备份时的状态。软件授权不变。</p>
        <p class="hint">
          请先通知同事保存并退出。校验通过后系统将暂停写入，重启服务时先备份当前数据，再恢复所选版本。
        </p>
        <p v-if="error" role="alert" class="error">{{ error }}</p>
      </div>
      <div class="dialog-actions">
        <button :disabled="loading" @click="selectSnapshot()">取消</button>
        <button :disabled="busy || !!state?.pending" class="danger" @click="restore">确认恢复</button>
      </div>
    </template>
    <template v-else>
      <div class="scroll">
        <div class="info">
          <div class="between actions">
            <h3>每日自动备份</h3>
            <div class="row">
              <template v-if="supportsArchive">
                <input ref="zipInput" hidden type="file" accept=".zip" @change="importZip" />
                <button :disabled="!canTransfer" @click="zipInput?.click()"><Upload />导入备份</button>
              </template>
              <button class="primary" :disabled="busy || !!state?.pending" @click="create">
                <DatabaseBackup />立即备份
              </button>
            </div>
          </div>
          <p>每次备份直接生成 ZIP。本机和异盘各保留最近 2 份，手动、导入及恢复前的备份也计入。</p>
          <p v-if="supportsArchive">
            仅导入可信的 ZIP。导入后需确认恢复并重启服务。需长期保存的备份请另存到其他目录。
          </p>
          <p v-if="state?.localPath">
            本机目录 <code>{{ state.localPath }}</code>
          </p>
          <p v-else-if="!session.demo">可在服务端点击「备份目录」查看本机备份。</p>
          <p v-if="error" class="error" role="alert">{{ error }}</p>
          <p v-if="transfer" role="status" class="hint">{{ transfer }}</p>
          <div v-else-if="state?.pending" class="hint">
            <strong>待恢复{{ pending ? ' · ' + time(pending.createdAt) : '' }}</strong>
            <p>当前只读。请在服务端点击「停止服务」，再点击「启动服务」，完成后重新登录。</p>
            <button v-if="localAdmin" :disabled="busy" @click="cancelRestore">撤销恢复</button>
          </div>
          <p v-else-if="!error && state?.busy" role="status" class="hint">
            正在{{ state.busy }}，可关闭此窗口。
          </p>
          <p v-else-if="!error && state?.error" role="alert" class="error">{{ state.error }}</p>
          <div v-else-if="!error && state?.message" role="status" class="hint">
            {{ state.message }}
            <button v-if="localAdmin && imported" :disabled="busy" @click="selectSnapshot(imported)">
              恢复这份备份
            </button>
          </div>
          <p v-if="!session.local">请在服务器本机打开客户端导入、导出或恢复备份。</p>
          <section v-if="mirror" class="mirror" aria-label="自动异盘备份">
            <div class="between">
              <h3 class="row">
                自动异盘备份
                <span class="badge" :data-status="mirror.status" role="status">{{
                  mirrorLabels[mirror.status]
                }}</span>
              </h3>
              <button v-if="localAdmin" class="link" :disabled="!canDetect" @click="detect">重新检测</button>
            </div>
            <p v-if="mirrorError" role="alert" class="red">{{ mirrorError }}</p>
            <p v-else-if="mirror.message" :class="{ red: mirror.status === 'error' }">{{ mirror.message }}</p>
            <p v-else-if="mirror.status === 'missing'">未检测到独立硬盘，仅保留本机备份。</p>
            <p v-if="mirror.path">
              异盘目录 <code>{{ mirror.path }}</code>
            </p>
            <p>上次成功 {{ mirror.lastSuccess ? time(mirror.lastSuccess) : '暂无' }}</p>
            <details>
              <summary>如何选盘和恢复？</summary>
              <p>系统自动选择独立硬盘，首次备份成功后绑定该盘。硬盘离线时继续本机备份，等待原盘重新接入。</p>
              <p>从异盘恢复时，点击「导入备份」并选择异盘上的 ZIP。旧版文件夹可先压缩成 ZIP 再导入。</p>
            </details>
          </section>
        </div>
        <table v-if="state?.items.length">
          <thead>
            <tr>
              <th>备份时间</th>
              <th>类型</th>
              <th>大小</th>
              <th v-if="mirror">异盘副本</th>
              <th v-if="localAdmin">操作</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="item in state.items" :key="item.id">
              <td>{{ time(item.createdAt) }}</td>
              <td>
                <span>{{ labels[item.kind] }}</span
                ><small v-if="item.archive === false"> · 旧版目录</small>
              </td>
              <td>{{ size(item.size) }}</td>
              <td v-if="mirror">
                <span v-if="mirroredIds.has(item.id)" class="success">已备份</span>
                <span v-else>—</span>
              </td>
              <td v-if="localAdmin" class="operations">
                <button v-if="supportsArchive" class="link" :disabled="!canTransfer" @click="exportZip(item)">
                  导出 ZIP
                </button>
                <button class="link" :disabled="busy || !!state.pending" @click="selectSnapshot(item)">
                  恢复
                </button>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-else-if="state && !busy" class="none">还没有备份，可点击「立即备份」。</p>
      </div>
      <div class="dialog-actions">
        <span class="row"><HardDrive />数据和备份独立保存，移除程序后仍保留</span>
        <button :disabled="!!transfer" @click="emit('close')">关闭</button>
      </div>
    </template>
  </Modal>
</template>

<style scoped>
.backups {
  width: min(720px, 94vw);
}
.actions {
  flex-wrap: wrap;
  gap: 10px;
}
.actions input[hidden] {
  display: none;
}
.operations {
  white-space: nowrap;
}
.operations button + button {
  margin-left: 14px;
}
.backups[open] {
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.info {
  display: grid;
  gap: 10px;
  padding: 18px 24px;
  overflow-wrap: anywhere;
}
.info code {
  color: #435773;
  font-size: 13px;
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
.mirror {
  padding: 12px 14px;
  border: 1px solid var(--border);
  border-radius: 8px;
  background: #f8faff;
  font-size: 13px;
}
.badge[data-status='synced'] {
  color: #07825f;
  background: #e5f8f1;
}
.badge[data-status='checking'],
.badge[data-status='copying'] {
  color: var(--blue);
  background: var(--light);
}
.badge[data-status='error'] {
  color: var(--red);
  background: #fff1f0;
}
summary {
  margin-top: 4px;
  color: var(--blue);
  cursor: pointer;
}
.scroll {
  min-height: 0;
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
