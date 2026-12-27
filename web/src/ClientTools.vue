<script setup lang="ts">
import { computed, watch, ref } from 'vue'
import { Copy, MonitorDown, Upload, Download, X, Monitor } from '@lucide/vue'
import { session, api, toast, clientDownload, desktop, explain, clientManagerRequested } from './api'
import Modal from './Modal.vue'
import ClientDevices from './ClientDevices.vue'
const file = ref<HTMLInputElement>()
const address = ref<HTMLInputElement>()
const selected = ref<File>()
const error = ref('')
const busy = ref(false)
const managing = ref(false)
const force = ref(false)
const active = computed(() => session.status === 'ACTIVE' && session.user?.admin)
const canPublish = computed(() => active.value && session.local)
const link = computed(() =>
  session.lan
    ? location.protocol + '//' + session.lan + (location.port ? ':' + location.port : '') + '/client'
    : '',
)
watch(
  clientManagerRequested,
  (requested) => {
    if (requested && canPublish.value) {
      clientManagerRequested.value = false
      desktop.qijuManageClients = false
      managing.value = true
    }
  },
  { immediate: true },
)
async function copy() {
  try {
    await navigator.clipboard.writeText(link.value)
    toast('已复制下载链接，可发给同一内网的员工')
  } catch {
    address.value?.select()
    toast('已选中下载链接，请按 Ctrl+C 复制')
  }
}
function choose() {
  const item = file.value?.files?.[0]
  if (file.value) file.value.value = ''
  if (!item) return
  force.value = false
  error.value = ''
  selected.value = item
}
const invalid = computed(
  () =>
    selected.value &&
    (!/\.zip$/i.test(selected.value.name) || !selected.value.size || selected.value.size > 12 * 1024 * 1024),
)
function close() {
  if (!busy.value) selected.value = undefined
}
async function publish() {
  if (!selected.value || busy.value || invalid.value || !canPublish.value) return
  busy.value = true
  error.value = ''
  try {
    const data = new FormData()
    data.append('file', selected.value)
    data.append('force', String(force.value))
    session.clientBuild = await api<number>('client-release', 'POST', data)
    session.clientForce = force.value
    selected.value = undefined
    if (!managing.value) {
      toast(force.value ? '已发布强制更新，请提醒员工保存工作' : '新版客户端已发布，员工可从头像菜单更新')
    }
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = false
  }
}
</script>
<template>
  <section class="distribution">
    <div class="row">
      <MonitorDown />
      <h3>员工客户端</h3>
      <small>{{ session.clientBuild ? 'Windows 64 位 · ' + session.clientBuild : '尚未发布' }}</small>
      <span v-if="session.clientBuild" class="badge" :class="session.clientForce ? 'orange' : 'sky'">{{
        session.clientForce ? '强制更新' : '普通更新'
      }}</span>
    </div>
    <p>同一内网的员工可打开链接下载，解压后双击「栖居管理系统.exe」。</p>
    <div class="row controls">
      <input
        ref="address"
        readonly
        aria-label="客户端下载地址"
        :value="session.clientBuild ? link || '未检测到内网地址' : '请先发布客户端'"
        @click="address?.select()"
      />
      <button @click="copy" :disabled="!link || !session.clientBuild"><Copy />复制下载链接</button>
      <a v-if="session.clientBuild" class="get-client" :href="clientDownload" download><Download />下载</a>
      <button v-if="active" @click="managing = true"><Monitor />客户端版本管理</button>
      <template v-if="canPublish && !managing">
        <input hidden type="file" ref="file" accept=".zip" aria-label="选择客户端包" @change="choose" />
        <button class="publish" title="选择新版客户端升级包（ZIP）" @click="file?.click()">
          <Upload />发布新版
        </button>
      </template>
    </div>
  </section>
  <ClientDevices v-if="managing && active" :publishing="!!selected" @close="managing = false">
    <template v-if="canPublish">
      <input hidden type="file" ref="file" accept=".zip" aria-label="选择客户端包" @change="choose" />
      <button class="primary" @click="file?.click()"><Upload />发布新版</button>
    </template>
  </ClientDevices>
  <Modal v-if="selected && canPublish" title="发布客户端" class="publish-dialog" @close="close">
    <div class="dialog-title">
      <Upload />
      <h2>发布客户端</h2>
      <button class="icon" aria-label="关闭" :disabled="busy" @click="close"><X /></button>
    </div>
    <div class="form-stack">
      <strong>{{ selected.name }}</strong>
      <p v-if="invalid" role="alert" class="error">请重新选择有效的客户端升级包（ZIP），最大 12 MB。</p>
      <template v-else>
        <small
          >请选择签名升级包或新版服务端 app 目录里的 HouseClient.zip。员工下载的安装包不能用于发布。</small
        >
        <fieldset :disabled="busy">
          <legend>更新方式</legend>
          <label><input type="radio" v-model="force" :value="false" aria-label="普通更新" />普通更新</label>
          <label><input type="radio" v-model="force" :value="true" aria-label="强制更新" />强制更新</label>
        </fieldset>
        <p v-if="force" class="warning">
          请先通知员工保存工作。所有低于新版的客户端（包括本机）检测到更新后，将在 60
          秒倒计时结束时自动更新并重启，未保存的内容可能丢失。离线电脑下次连接时更新，旧版客户端首次需手动确认。
        </p>
        <p v-else>员工可在方便时点头像 → 更新客户端，确认后才会重启。</p>
      </template>
      <p v-if="error" role="alert" class="error">{{ error }}</p>
    </div>
    <div class="dialog-actions">
      <button :disabled="busy" @click="close">取消</button
      ><button :class="force ? 'danger' : 'primary'" :disabled="busy || invalid" @click="publish">
        {{ busy ? '正在校验…' : '确认发布' }}
      </button>
    </div>
  </Modal>
</template>
<style scoped>
.distribution {
  padding: 20px 30px;
  border-bottom: 1px solid var(--border);
}
.distribution svg {
  color: var(--blue);
}
.distribution p {
  font-size: 13px;
  margin: 6px 0 12px;
}
.distribution > .row {
  flex-wrap: wrap;
}
.controls input[readonly] {
  flex: 1 0 min(240px, 100%);
  font:
    14px Consolas,
    monospace;
  color: #345174;
  background: #f7faff;
}
.publish {
  color: var(--blue);
  background: #f3f7ff;
  border-color: #c9dcff;
}
strong {
  overflow-wrap: anywhere;
}
.publish-dialog {
  width: min(510px, 94vw);
}
.publish-dialog small {
  margin-top: -9px;
}
fieldset {
  border: 0;
  margin: 0;
  padding: 0;
  display: flex;
  gap: 10px;
}
legend {
  font-weight: 600;
  padding: 0 0 9px;
}
fieldset label {
  flex: 1;
  flex-direction: row;
  align-items: center;
  gap: 9px;
  border: 1px solid var(--edge);
  border-radius: 8px;
  padding: 11px 14px;
  cursor: pointer;
  font-size: 14px;
}
fieldset input {
  margin: 0;
  padding: 0;
  width: 16px;
  height: 16px;
  accent-color: var(--blue);
}
fieldset label:has(:checked) {
  background: var(--light);
  border-color: #90b7ff;
  color: var(--blue);
}
.warning {
  background: #fff6e8;
  color: #945208;
  padding: 11px 14px;
  border-radius: 8px;
  font-size: 13px;
}
@media (max-width: 650px) {
  .distribution {
    padding: 16px;
  }
  .row {
    flex-wrap: wrap;
  }
  .controls button,
  .controls .get-client {
    padding: 0 8px;
  }
}
</style>
