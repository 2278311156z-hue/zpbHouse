<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { ShieldCheck, Copy, RefreshCw } from '@lucide/vue'
import { session, toast, explain } from '../../api'
import { dateText } from '../../utils/format'
import { activateLicense, getLicense } from '../../api/license'
import type { LicenseInfo } from '../../types/account'
import Connection from '../../Connection.vue'
import ClientTools from '../../ClientTools.vue'

defineProps<{ connected: boolean }>()
const emit = defineEmits<{ activated: [] }>()
const labels: Record<string, string> = {
  ACTIVE: '已激活',
  EXPIRED: '已过期',
  CLOCK_ERROR: '服务器时间异常',
  INVALID: '授权异常',
  UNLICENSED: '未激活',
}
const info = ref<LicenseInfo>()
const code = ref('')
const errorMessage = ref('')
const busy = ref(false)
const idField = ref<HTMLInputElement>()
const actionLabel = computed(() => (info.value?.status === 'ACTIVE' ? '更新授权' : '激活软件'))
const licenseDescription = computed(() => {
  const license = info.value
  if (!license) return ''
  if (license.permanent) return '永久有效'
  if (license.expiresAt) return '有效至 ' + dateText(license.expiresAt - 1, false)
  return license.reason || '请联系服务商获取授权码'
})

onMounted(loadLicense)

async function copyLicenseId() {
  if (!info.value?.licenseId) return
  idField.value?.select()
  try {
    await navigator.clipboard.writeText(info.value.licenseId)
    toast('已复制授权 ID')
  } catch {
    toast('已选中授权 ID，请按 Ctrl+C 复制')
  }
}

async function loadLicense() {
  errorMessage.value = ''
  try {
    info.value = await getLicense()
  } catch (error) {
    errorMessage.value = explain(error)
  }
}

async function activate() {
  busy.value = true
  errorMessage.value = ''
  try {
    info.value = await activateLicense(code.value)
    code.value = ''
    toast('服务器授权已更新')
    emit('activated')
  } catch (error) {
    errorMessage.value = explain(error)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="page-title between">
    <h1>软件授权</h1>
    <div class="row">
      <Connection v-if="!info && errorMessage" :connected="connected" />
      <button @click="loadLicense"><RefreshCw />刷新</button>
    </div>
  </div>
  <p v-if="errorMessage" role="alert" class="error">{{ errorMessage }}</p>
  <section class="card license" v-if="info">
    <div class="lic-head row">
      <div class="square"><ShieldCheck :size="28" /></div>
      <div>
        <h2>
          房管服务器<span class="badge" :class="{ green: info.status === 'ACTIVE' }">{{
            labels[info.status]
          }}</span>
        </h2>
        <p>{{ licenseDescription }}</p>
      </div>
      <Connection :connected="connected" />
    </div>
    <ClientTools v-if="!session.demo || session.clientBuild" />
    <div class="lic-body">
      <section>
        <h3>服务器授权 ID</h3>
        <p>
          将此 ID 发给服务商。{{
            session.demo ? '' : '同一台服务器重装软件后 ID 不变。'
          }}所有客户端共用一份授权。
        </p>
        <input
          ref="idField"
          class="code"
          :value="info.licenseId || '暂无法读取 ID'"
          readonly
          @click="idField?.select()"
        />
        <button @click="copyLicenseId" :disabled="!info.licenseId"><Copy />复制授权 ID</button>
      </section>
      <section>
        <h3>{{ actionLabel }}</h3>
        <p>粘贴服务商提供的完整授权码，服务器将在本地验证。</p>
        <textarea
          v-model="code"
          rows="5"
          placeholder="在这里粘贴授权码"
          maxlength="4096"
          spellcheck="false"
        />
        <button class="primary" @click="activate" :disabled="busy || !code.trim() || !info.licenseId">
          {{ actionLabel }}
        </button>
      </section>
    </div>
    <p v-if="session.demo" class="hint">本机演示使用独立测试公钥，正式授权码请在正式服务器上使用。</p>
  </section>
</template>
