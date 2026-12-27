<script setup lang="ts">
import { ref, computed, onMounted, watch } from 'vue'
import { X, UserRoundPlus, RefreshCw, Search, UserRoundCog } from '@lucide/vue'
import { session, toast, explain, loadSession } from '../../api'
import { getUsers, saveUser } from '../../api/users'
import type { User, UserDraft } from '../../types/account'
import { passwordHint, passwordError, temporaryPassword } from '../../validation/password'
import Modal from '../../Modal.vue'

const users = ref<User[]>([])
const form = ref<UserDraft | null>(null)
const query = ref('')
const listError = ref('')
const formError = ref('')
const busy = ref(false)
const list = ref<HTMLElement>()
const filteredUsers = computed(() =>
  users.value.filter((user) => (user.name + user.phone).includes(query.value.trim())),
)
const editingSelf = computed(() => form.value?.id === session.user?.id)

watch(query, () => list.value?.scrollTo(0, 0))
onMounted(loadUsers)

async function loadUsers() {
  listError.value = ''
  try {
    users.value = await getUsers()
  } catch (error) {
    listError.value = explain(error)
  }
}

function editUser(user?: User) {
  formError.value = ''
  form.value = user
    ? { ...user, password: '' }
    : {
        id: 0,
        name: '',
        phone: '',
        admin: false,
        mustChange: false,
        enabled: true,
        password: temporaryPassword,
      }
}

async function save() {
  const draft = form.value
  if (!draft || busy.value) return
  formError.value = draft.id && !draft.password ? '' : passwordError(draft.password)
  if (formError.value) return

  busy.value = true
  try {
    await saveUser(draft)
    toast(draft.id ? '用户信息已更新' : '用户已添加')
    form.value = null
    await loadSession()
    await loadUsers()
  } catch (error) {
    formError.value = explain(error)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="page-title between">
    <h1>用户管理</h1>
    <div class="row">
      <button @click="loadUsers"><RefreshCw />刷新</button>
      <button class="primary" @click="editUser()"><UserRoundPlus />添加用户</button>
    </div>
  </div>
  <p v-if="listError" role="alert" class="error">{{ listError }}</p>
  <section class="card user-list">
    <div class="toolbar">
      <span class="field search"
        ><Search /><input v-model="query" placeholder="搜索姓名或手机号" type="search"
      /></span>
    </div>
    <div class="scroll" ref="list">
      <table aria-label="用户列表">
        <thead>
          <tr>
            <th class="sequence">序号</th>
            <th>姓名</th>
            <th>手机账号</th>
            <th>角色</th>
            <th>账号状态</th>
            <th>密码状态</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(user, index) in filteredUsers" :key="user.id">
            <td class="sequence">{{ index + 1 }}</td>
            <td>
              <div class="row">
                <b class="avatar">{{ user.name[0] }}</b
                ><strong>{{ user.name }}</strong
                ><small v-if="user.id === session.user?.id">我</small>
              </div>
            </td>
            <td>{{ user.phone }}</td>
            <td>{{ user.admin ? '管理员' : '员工' }}</td>
            <td>
              <span class="badge" :class="{ green: user.enabled }">{{
                user.enabled ? '正常' : '已停用'
              }}</span>
            </td>
            <td>已设置</td>
            <td><button class="link" @click="editUser(user)">编辑</button></td>
          </tr>
        </tbody>
      </table>
      <div v-if="!filteredUsers.length" class="empty">没有匹配的用户</div>
    </div>
  </section>
  <Modal v-if="form" title="用户信息" @close="form = null">
    <div class="dialog-title">
      <UserRoundCog />
      <h2>{{ form.id ? '编辑用户' : '添加用户' }}</h2>
      <button class="icon" @click="form = null" aria-label="关闭"><X /></button>
    </div>
    <form @submit.prevent="save">
      <div class="form-stack">
        <label
          >姓名<input v-model.trim="form.name" required maxlength="40" placeholder="输入真实姓名"
        /></label>
        <label
          >手机号<input
            type="tel"
            v-model.trim="form.phone"
            pattern="1[0-9]{10}"
            maxlength="11"
            required
            placeholder="11 位手机号，作为登录账号"
        /></label>
        <label
          >角色<select v-model="form.admin" :disabled="editingSelf">
            <option :value="false">员工</option>
            <option :value="true">管理员</option>
          </select></label
        >
        <label v-if="!editingSelf"
          >{{ form.id ? '重置密码（可选）' : '临时密码（默认 ' + temporaryPassword + '，可修改）'
          }}<input
            type="password"
            v-model="form.password"
            autocomplete="new-password"
            :required="!form.id"
            :placeholder="form.id ? '新密码' + passwordHint + '，留空则不更改' : passwordHint"
        /></label>
        <label v-if="form.id && !editingSelf"
          >状态<select v-model="form.enabled">
            <option :value="true">正常</option>
            <option :value="false">停用</option>
          </select></label
        >
        <div v-if="formError" class="error" role="alert">{{ formError }}</div>
      </div>
      <div class="dialog-actions">
        <button type="button" @click="form = null">取消</button
        ><button class="primary" :disabled="busy">保存</button>
      </div>
    </form>
  </Modal>
</template>
