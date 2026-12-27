import { computed, onMounted, onBeforeUnmount, ref, reactive } from 'vue'
import { session, desktop, toast, explain, banner, alertText } from '../api'
import { createAdmin, signIn, signOut, changePassword } from '../api/account'
import { passwordError } from '../validation/password'

const labels = {
  login: { title: '欢迎回来', description: '请使用手机号和密码登录栖居', submit: '登 录' },
  setup: { title: '创建首位管理员', description: '此账号用于管理用户和服务器授权', submit: '创建并登录' },
  password: { title: '修改密码', description: '请验证原密码后设置新密码', submit: '保存新密码' },
}

export function useAuthentication(reloadSession: () => Promise<void>) {
  const phone = ref('')
  const name = ref('')
  const password = ref('')
  const oldPassword = ref('')
  const confirmation = ref('')
  const error = ref('')
  const busy = ref(false)
  const visible = ref(false)
  const changingPassword = ref(false)
  const mode = computed(() => {
    if (changingPassword.value) return 'password'
    if (session.setup) return 'setup'
    return 'login'
  })
  const copy = computed(() => labels[mode.value])

  // 客户端可能在会话初始化前发回凭据，不能覆盖用户已输入的内容。
  const memory = desktop.qijuRemember ? desktop.chrome?.webview : undefined
  const remember = ref(false)
  let autofilled = false
  function onLoginMemory(event: Event) {
    const record = (event as MessageEvent).data
    if (record === 'house:memory-error') {
      remember.value = false
      toast('未能保存或清除本机登录信息，请检查用户目录权限')
      return
    }
    if (
      !memory ||
      record?.kind !== 'house:remember' ||
      session.user ||
      session.setup ||
      busy.value ||
      phone.value ||
      password.value
    ) {
      return
    }
    if (
      typeof record.phone !== 'string' ||
      !/^1[0-9]{10}$/.test(record.phone) ||
      typeof record.password !== 'string'
    ) {
      return
    }
    phone.value = record.phone
    password.value = record.password
    remember.value = true
    autofilled = true
  }
  function forget() {
    if (!remember.value) memory?.postMessage('house:forget')
  }
  function editPhone() {
    if (autofilled) {
      password.value = ''
      visible.value = false
      autofilled = false
      remember.value = false
    }
  }

  onMounted(() => memory?.addEventListener('message', onLoginMemory))
  onBeforeUnmount(() => memory?.removeEventListener('message', onLoginMemory))

  function clearFields() {
    oldPassword.value = ''
    password.value = ''
    confirmation.value = ''
    error.value = ''
    visible.value = false
    autofilled = false
  }

  function setPasswordMode(enabled: boolean) {
    clearFields()
    changingPassword.value = enabled
  }

  function validate() {
    if (mode.value === 'login') return ''
    const message = passwordError(password.value)
    if (message) return message
    if (mode.value === 'setup' && password.value !== confirmation.value) return '两次输入的密码不一致'
    return ''
  }

  async function submit() {
    if (busy.value) return
    error.value = validate()
    if (error.value) return
    busy.value = true
    const action = mode.value
    const account = action === 'password' ? session.user?.phone : phone.value
    const submitted = password.value
    try {
      switch (action) {
        case 'password':
          await changePassword(oldPassword.value, submitted)
          break
        case 'setup':
          await createAdmin(phone.value, submitted, name.value)
          break
        case 'login':
          await signIn(phone.value, submitted)
          break
      }
      if (memory && action !== 'setup' && account) {
        if (remember.value) {
          memory.postMessage({ kind: 'house:remember', phone: account, password: submitted })
        } else if (action === 'login') memory.postMessage('house:forget')
      }
      clearFields()
      await reloadSession()
      changingPassword.value = false
      if (action === 'password') toast('密码已更新')
    } catch (cause) {
      error.value = explain(cause)
    } finally {
      busy.value = false
    }
  }

  // 正式构建会移除演示入口和示例凭据。
  const demoLogin =
    import.meta.env.MODE === 'demo'
      ? () => {
          if (!session.demo || !session.local) return
          phone.value = '18000000001'
          password.value = 'House2027'
          void submit()
        }
      : undefined

  async function logout() {
    if (busy.value) return
    busy.value = true
    try {
      await signOut()
      session.user = null
      alertText.value = ''
      banner.value = ''
      if (!remember.value) phone.value = ''
      await reloadSession()
    } catch (cause) {
      error.value = explain(cause)
      alertText.value = error.value
    } finally {
      busy.value = false
    }
  }

  return reactive({
    phone,
    name,
    password,
    oldPassword,
    confirmation,
    error,
    busy,
    visible,
    changingPassword,
    labels: copy,
    canRemember: Boolean(memory),
    remember,
    editPhone,
    forget,
    submit,
    logout,
    demoLogin,
    setPasswordMode,
  })
}
