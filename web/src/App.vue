<script setup lang="ts">
import { ref, onMounted, onBeforeUnmount, computed, watch } from 'vue'
import {
  Download,
  ArrowUpCircle,
  House,
  ReceiptText,
  DatabaseBackup,
  MapPin,
  Users,
  ShieldCheck,
  ChevronDown,
  LogOut,
  KeyRound,
  Eye,
  EyeOff,
  LockKeyhole,
  Smartphone,
  UserRound,
  X,
  ArrowRight,
  RefreshCw,
} from '@lucide/vue'
import {
  session,
  api,
  loadSession,
  toast,
  explain,
  banner,
  alertText,
  desktop,
  clientDownload,
  clientManagerRequested,
} from './api'
import Connection from './Connection.vue'
import Workspace from './Workspace.vue'
import LicensePage from './views/license/LicensePage.vue'
import UserList from './views/users/UserList.vue'
import { useAuthentication } from './composables/useAuthentication'
import { passwordHint } from './validation/password'
import LegacyUpdate from './LegacyUpdate.vue'
import Leases from './Leases.vue'
import Backups from './Backups.vue'
import Addresses from './Addresses.vue'
import type { Selection } from './addresses'
const navigation = [
  { key: 'houses', label: '房源管理', icon: House },
  { key: 'leases', label: '租约与收租', icon: ReceiptText },
  { key: 'addresses', label: '地址管理', icon: MapPin },
  { key: 'users', label: '用户管理', icon: Users },
  { key: 'license', label: '软件授权', icon: ShieldCheck },
] as const
type Tab = (typeof navigation)[number]['key']
const selection = ref<Selection>()
function navigate(key: Tab, filter?: Selection) {
  selection.value = filter
  page.value = key
}
const backups = ref(false)
const ready = ref(false)
const starting = ref(false)
const page = ref<Tab>('houses')
const menu = ref(false)
const auth = useAuthentication(start)
const currentUser = computed(() => session.user)
const active = computed(() => session.status === 'ACTIVE')
const visibleTabs = computed(() =>
  navigation.filter((item) => {
    if (item.key === 'license') return currentUser.value?.admin
    if (!active.value) return false
    return item.key !== 'users' || currentUser.value?.admin
  }),
)
// 试点版本只控制本机的升级提示，公开下载和管理员面板始终展示全员版本。
const deviceBuild = ref(0)
const available = computed(() =>
  Boolean(
    desktop.qijuClientBuild && Math.max(session.clientBuild, deviceBuild.value) > desktop.qijuClientBuild,
  ),
)
function checkClient() {
  if (!desktop.chrome?.webview || !desktop.qijuClientBuild) return
  desktop.chrome.webview.postMessage('house:update-client')
}
function requestClientManager() {
  // 再次启动客户端时，避免打断正在编辑的内容或修改密码。
  if (auth.changingPassword || backups.value || document.querySelector('dialog[open]')) return
  if (ready.value && !session.local) {
    toast(
      (currentUser.value ? '请退出登录，' : '请') + '点击登录页右上角的连接状态，切换服务器并选择“使用本机”',
    )
    return
  }
  if (!ready.value || !currentUser.value) {
    clientManagerRequested.value = true
    return
  }
  if (!currentUser.value.admin) {
    toast('请使用管理员账号登录后管理客户端版本')
    return
  }
  if (!active.value) {
    toast('请先激活软件授权')
    return
  }
  menu.value = false
  clientManagerRequested.value = true
  navigate('license')
}
function onDesktopMessage(event: Event) {
  const msg = (event as MessageEvent).data
  if (!desktop.qijuFleet) return
  if (msg?.kind === 'house:manage-clients') {
    requestClientManager()
    return
  }
  if (msg?.kind !== 'house:policy' || !Number.isSafeInteger(msg.clientBuild)) return
  deviceBuild.value = msg.clientBuild
}
let generation = 0
async function start() {
  generation++
  clearTimeout(retry)
  try {
    await loadSession()
    ready.value = true
    auth.error = ''
    if (!currentUser.value && session.demo && !session.setup && !auth.phone) auth.phone = '18000000001'
    const manager = clientManagerRequested.value && session.local && session.user?.admin
    navigate(manager || !active.value ? 'license' : 'houses')
    connection.value = true
  } catch (e) {
    if (ready.value) alertText.value = explain(e)
    else auth.error = explain(e)
  }
}
async function activated() {
  await start()
  if (active.value) navigate('houses')
}
const connection = ref(true)
let check = 0
let retry = 0
let splash = 0
let checking = false
async function verify(rechecking = false) {
  if (!currentUser.value || auth.busy || checking || document.hidden) return
  const uid = currentUser.value.id
  const token = generation
  const csrf = session.csrf
  const stale = () =>
    token !== generation || auth.busy || currentUser.value?.id !== uid || session.csrf !== csrf
  clearTimeout(retry)
  checking = true
  try {
    const snapshot = await api<typeof session>('session')
    if (stale()) return
    if (!snapshot?.csrf) throw new Error('服务未就绪')
    connection.value = true
    if (
      snapshot.user?.id !== uid ||
      snapshot.user.admin !== session.user?.admin ||
      snapshot.status !== session.status
    ) {
      navigate(snapshot.status === 'ACTIVE' ? 'houses' : 'license')
      auth.setPasswordMode(false)
      backups.value = false
      menu.value = false
      alertText.value = ''
      banner.value = ''
    }
    if (JSON.stringify(session.user) === JSON.stringify(snapshot.user)) snapshot.user = session.user
    // 心跳返回相同数据时跳过更新，避免重新渲染。
    if ((Object.keys(snapshot) as (keyof typeof session)[]).some((key) => snapshot[key] !== session[key])) {
      Object.assign(session, snapshot)
    }
  } catch {
    if (stale()) return
    if (rechecking || !connection.value) connection.value = false
    else retry = window.setTimeout(() => void verify(true), 1800)
  } finally {
    checking = false
  }
}
watch(active, (val) => {
  if (!val) {
    backups.value = false
    navigate('license')
  }
})
watch(currentUser, (val) => {
  if (!val) {
    auth.setPasswordMode(false)
    backups.value = false
    menu.value = false
  }
})
const resume = () => void verify()
onMounted(() => {
  if (desktop.qijuFleet) desktop.chrome?.webview?.addEventListener('message', onDesktopMessage)
  splash = window.setTimeout(() => {
    if (!ready.value) starting.value = true
  }, 250)
  void start()
  check = window.setInterval(resume, 20000)
  document.addEventListener('visibilitychange', resume)
})
onBeforeUnmount(() => {
  generation++

  desktop.chrome?.webview?.removeEventListener('message', onDesktopMessage)
  clearInterval(check)
  clearTimeout(splash)
  clearTimeout(retry)
  document.removeEventListener('visibilitychange', resume)
})
</script>

<template>
  <template v-if="!ready">
    <div v-if="starting || auth.error" class="splash">
      <img src="/assets/mark.svg" width="44" />
      <h2>{{ auth.error || '正在连接房管服务器…' }}</h2>
      <button v-if="auth.error" @click="start"><RefreshCw /> 重新连接</button
      ><Connection v-if="auth.error" :connected="false" failed />
    </div>
  </template>
  <div v-else-if="!currentUser || auth.changingPassword" class="login">
    <div v-if="!currentUser" class="login-connection row">
      <a
        v-if="session.clientBuild && !desktop.qijuClientBuild"
        class="get-client"
        :href="clientDownload"
        download
        ><Download />下载客户端</a
      >
      <button v-else-if="available" class="get-client" @click="checkClient">
        <ArrowUpCircle />更新客户端
      </button>
      <Connection :connected="connection" />
    </div>
    <div class="login-panel">
      <section class="art">
        <div class="brand"><img src="/assets/mark.svg" />栖居<span>房屋管理系统</span></div>
        <h1>房源与跟进，<br />一处掌握。</h1>
        <div class="art-sub">局域网协作 · 本地数据存储</div>
        <img class="buildings" src="/assets/buildings.svg" alt="" />
      </section>
      <form class="signin" @submit.prevent="auth.submit">
        <h1>{{ auth.labels.title }}</h1>
        <p>{{ auth.labels.description }}</p>
        <div v-if="session.setup && !session.local" class="hint">请先在服务器本机创建管理员。</div>
        <template v-else>
          <label v-if="session.setup"
            >姓名<span class="field"
              ><UserRound /><input
                v-model.trim="auth.name"
                placeholder="管理员姓名"
                maxlength="40"
                required /></span
          ></label>
          <label v-if="!auth.changingPassword"
            >手机号<span class="field"
              ><Smartphone /><input
                type="tel"
                :readonly="auth.busy"
                @input="auth.editPhone"
                autocomplete="username"
                pattern="1[0-9]{10}"
                maxlength="11"
                v-model.trim="auth.phone"
                placeholder="请输入 11 位手机号"
                required /></span
          ></label>
          <label v-else
            >原密码<span class="field"
              ><KeyRound /><input
                type="password"
                v-model="auth.oldPassword"
                placeholder="当前或临时密码"
                autocomplete="current-password"
                :readonly="auth.busy"
                required /></span
          ></label>
          <label
            >{{ auth.changingPassword ? '新密码' : '密码'
            }}<span class="field"
              ><LockKeyhole />
              <input
                v-model="auth.password"
                :readonly="auth.busy"
                :type="auth.visible ? 'text' : 'password'"
                :autocomplete="auth.changingPassword || session.setup ? 'new-password' : 'current-password'"
                :placeholder="auth.changingPassword || session.setup ? passwordHint : '请输入密码'"
                required
              />
              <button
                type="button"
                class="icon"
                aria-label="显示或隐藏密码"
                @click="auth.visible = !auth.visible"
              >
                <EyeOff v-if="auth.visible" /><Eye v-else />
              </button> </span
          ></label>
          <label
            v-if="auth.canRemember && !session.setup && !auth.changingPassword"
            class="remember"
            title="仅在自己使用的 Windows 账号上勾选，取消勾选会清除已保存的登录信息"
          >
            <input
              type="checkbox"
              v-model="auth.remember"
              :disabled="auth.busy"
              @change="auth.forget"
            />记住用户名和密码
          </label>
          <label v-if="session.setup"
            >确认密码<span class="field"
              ><LockKeyhole /><input
                v-model="auth.confirmation"
                type="password"
                placeholder="请再次输入密码"
                autocomplete="new-password"
                required /></span
          ></label>
          <div v-if="auth.error" class="error" role="alert">{{ auth.error }}</div>
          <button class="primary login-btn" :disabled="auth.busy">
            {{ auth.busy ? '请稍候…' : auth.labels.submit }}<ArrowRight />
          </button>
          <button
            type="button"
            class="link"
            v-if="auth.changingPassword"
            @click="auth.setPasswordMode(false)"
          >
            返回
          </button>

          <button
            type="button"
            v-else-if="auth.demoLogin && session.demo && !session.setup"
            class="demo-entry"
            :disabled="auth.busy"
            @click="auth.demoLogin()"
          >
            使用本机演示账号进入
          </button>
        </template>
      </form>
    </div>
  </div>
  <div v-else class="shell" @click="menu = false">
    <header class="top">
      <div class="top-inner">
        <div class="brand"><img src="/assets/mark.svg" />栖居<span>房屋管理系统</span></div>
        <nav aria-label="主菜单">
          <template v-for="item in visibleTabs" :key="item.label">
            <button :class="{ current: page === item.key }" @click="navigate(item.key)">
              <component :is="item.icon" />{{ item.label }}
            </button>
          </template>
        </nav>
        <div class="who">
          <span v-if="!connection && page !== 'license'" class="network offline" role="status">连接中断</span>
          <button class="account" :class="{ 'can-update': available }" @click.stop="menu = !menu">
            <b class="avatar">{{ currentUser.name.slice(0, 1) }}</b
            ><span>{{ currentUser.name }}</span
            ><ChevronDown :size="15" />
          </button>
          <div v-if="menu" class="popover profile">
            <strong>{{ currentUser.name }} · {{ currentUser.admin ? '管理员' : '员工' }}</strong
            ><small>{{ currentUser.phone }}</small>
            <button @click="auth.setPasswordMode(true)"><KeyRound />修改密码</button>
            <button v-if="currentUser.admin && active" @click="backups = true">
              <DatabaseBackup />备份与恢复
            </button>
            <button v-if="desktop.qijuClientBuild && (session.clientBuild || available)" @click="checkClient">
              <ArrowUpCircle />{{ available ? '更新客户端' : '检查客户端更新'
              }}<b v-if="available" class="update-tag">新版</b>
            </button>
            <a v-else-if="session.clientBuild" class="get-client" :href="clientDownload" download
              ><Download />下载客户端</a
            >
            <button @click="auth.logout"><LogOut />退出登录</button>
            <small v-if="desktop.qijuClientBuild" class="client-version"
              >客户端版本 {{ desktop.qijuClientBuild }}</small
            >
          </div>
        </div>
      </div>
    </header>
    <div v-if="alertText" role="alert" class="error between">
      {{ alertText }}<button class="icon" @click="alertText = ''"><X /></button>
    </div>
    <main>
      <Workspace
        v-if="page === 'houses' && active"
        :key="currentUser.id"
        :selection="selection"
        @clear-selection="selection = undefined"
      />
      <Leases v-else-if="page === 'leases' && active" :key="currentUser.id" />
      <Addresses
        v-else-if="page === 'addresses' && active"
        :key="currentUser.id"
        @browse="navigate('houses', $event)"
      />
      <UserList v-else-if="currentUser.admin && page === 'users'" />
      <LicensePage v-else-if="currentUser.admin" :connected="connection" @activated="activated" />
      <div v-else class="splash">
        <ShieldCheck :size="40" />
        <h2>服务器授权暂不可用</h2>
        <p>请联系管理员处理，恢复后可重新进入。</p>
        <button @click="activated">重新检查</button>
      </div>
    </main>
    <Backups v-if="backups && currentUser.admin && active" @close="backups = false" />
  </div>
  <LegacyUpdate
    v-if="ready && desktop.qijuClientBuild && !desktop.qijuFleet && !session.demo"
    @update="checkClient"
  />
  <div v-if="banner" role="status" class="toast">{{ banner }}</div>
</template>
