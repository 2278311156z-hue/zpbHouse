<script setup lang="ts">
import { computed, ref } from 'vue'
import { ChevronDown, Server, X } from '@lucide/vue'
import { session } from './api'
import Modal from './Modal.vue'

const props = defineProps<{ connected: boolean; failed?: boolean }>()
const bridge = (window as Window & { chrome?: { webview?: { postMessage(data: string): void } } }).chrome
  ?.webview
const address = computed(() => (session.lan ? session.lan + ':' + (location.port || '80') : ''))
const state = computed(() =>
  !props.connected ? '连接中断' : session.demo ? '本机演示' : address.value ? '内网已连接' : '仅本机连接',
)
const choosing = ref(false)
const target = ref('')
const error = ref('')
function choose() {
  if (session.user) return
  if (bridge) {
    bridge.postMessage('house:change-server')
    return
  }
  if (!window.confirm('确定要切换服务器吗？')) return
  target.value = ''
  error.value = ''
  choosing.value = true
}
function connect() {
  if (session.user) return
  const m = /^(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?$/.exec(target.value.trim())
  if (m) {
    const ip = m[1].split('.').map(Number)
    const port = Number(m[2] || 9280)
    const local =
      ip[0] === 10 || (ip[0] === 192 && ip[1] === 168) || (ip[0] === 172 && ip[1] >= 16 && ip[1] <= 31)
    if (local && ip.every((v) => v <= 255) && ip.join('.') === m[1] && port > 0 && port <= 65535) {
      location.assign('http://' + m[1] + ':' + port + '/')
      return
    }
  }
  error.value = '请输入有效的内网 IPv4 地址和端口。'
}
</script>

<template>
  <span v-if="session.user" class="network" :class="{ offline: !connected }" role="status">
    {{ state }}<span v-if="address && !session.demo">{{ address }}</span>
  </span>
  <button
    v-else
    type="button"
    class="network"
    :class="{ offline: !connected }"
    title="切换服务器"
    @click="choose"
  >
    <template v-if="failed">切换服务器</template>
    <template v-else
      >{{ state }}<span v-if="address && !session.demo">{{ address }}</span></template
    >
    <ChevronDown :size="14" />
  </button>
  <Modal v-if="choosing && !session.user" title="切换服务器" @close="choosing = false">
    <form @submit.prevent="connect">
      <div class="dialog-title">
        <Server />
        <h2>切换服务器</h2>
        <button type="button" class="icon" aria-label="关闭" @click="choosing = false"><X /></button>
      </div>
      <div class="form-stack">
        <label
          >服务器内网地址<input
            v-model.trim="target"
            required
            placeholder="如 192.168.1.20:9280"
            autocomplete="off"
        /></label>
        <p>请填写服务器控制台显示的地址。省略端口时默认使用 9280。</p>
        <span v-if="error" class="error" role="alert">{{ error }}</span>
      </div>
      <div class="dialog-actions">
        <button type="button" @click="choosing = false">取消</button
        ><button class="primary">连接服务器</button>
      </div>
    </form>
  </Modal>
</template>
