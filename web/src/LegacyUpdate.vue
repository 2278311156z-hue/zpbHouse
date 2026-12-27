<script setup lang="ts">
// The first generation of signed clients has a version and a native confirmation prompt,
// but cannot install unattended. This path only runs while one of those clients is open.
import { onMounted, onBeforeUnmount, computed, watch, ref } from 'vue'
import { api, session, desktop, clientDownload } from './api'
const emit = defineEmits<{ update: [] }>()
const required = computed(() =>
  session.clientForce && session.clientBuild > (desktop.qijuClientBuild || 0) ? session.clientBuild : 0,
)
const remaining = ref(60)
const dialog = ref<HTMLDialogElement>()
let timer = 0
let ticks = 0
let disposed = false
let deadline = 0
async function pulse() {
  const csrf = session.csrf
  try {
    const policy = await api<{ build: number; force: boolean }>('client-release/heartbeat', 'POST', {
      id: '',
      name: '',
      build: desktop.qijuClientBuild,
      state: 'idle',
      legacy: true,
    })
    if (!disposed && csrf === session.csrf) {
      session.clientBuild = policy.build
      session.clientForce = policy.force
    }
  } catch {
    /* Older services may lack this endpoint. Login and session checks handle disconnection. */
  } finally {
    if (!disposed) timer = window.setTimeout(pulse, 12000)
  }
}
function tick() {
  remaining.value = Math.max(0, Math.ceil((deadline - Date.now()) / 1000))
  if (remaining.value === 0) {
    clearInterval(ticks)
    if (!dialog.value?.open) dialog.value?.showModal()
  }
}
function schedule() {
  clearInterval(ticks)
  dialog.value?.close()
  if (!required.value) return
  deadline = Date.now() + (session.user ? 60000 : 0)
  if (session.user) ticks = window.setInterval(tick, 500)
  tick()
}
watch(required, schedule)
onMounted(() => {
  void pulse()
  schedule()
})
onBeforeUnmount(() => {
  disposed = true
  clearTimeout(timer)
  clearInterval(ticks)
  dialog.value?.close()
})
</script>
<template>
  <div class="old-release" v-if="required && remaining" role="alert">
    系统要求更新，请在 {{ remaining }} 秒内保存工作。
    <button class="link" @click="emit('update')">立即更新</button>
  </div>
  <dialog ref="dialog" @cancel.prevent aria-label="请更新客户端">
    <div class="dialog-title"><h2>请更新客户端</h2></div>
    <div class="form-stack">
      <p>管理员已要求更新到 {{ required }}。当前版本首次升级需要确认，更新后请重新登录。</p>
    </div>
    <div class="dialog-actions">
      <a class="get-client" :href="clientDownload" download>下载客户端</a>
      <button class="primary" @click="emit('update')">立即更新</button>
    </div>
  </dialog>
</template>
<style scoped>
.old-release {
  position: fixed;
  bottom: 18px;
  left: 50%;
  transform: translateX(-50%);
  padding: 8px 18px;
  background: #fff5da;
  border: 1px solid #e9c679;
  color: #843e10;
  border-radius: 10px;
  z-index: 150;
}
dialog {
  width: min(440px, 95vw);
}
</style>
