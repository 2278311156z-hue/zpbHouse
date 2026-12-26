// 仅为本机演示服务器初始化示例账号及授权，真实授权由独立签发端生成。
import {sign} from 'node:crypto'
import {readDemoKey} from './prepare.mjs'

const admin = {name:'林晓', phone:'18000000001', password:'House2027'}
const employees = [
  {name:'陈宁', phone:'18000000002'},
  {name:'周琪', phone:'18000000003'}
]

function demoCode(id) {
  if (typeof id !== 'string' || !/^[0-9A-F]{4}(?:-[0-9A-F]{4}){7}$/.test(id)) {
    throw new Error('演示服务器未生成有效授权 ID')
  }
  const encode = obj => Buffer.from(JSON.stringify(obj)).toString('base64url')
  const header = encode({alg:'RS256',typ:'offline-license+jws',kid:'main'})
  const payload = encode({version:1, licenseId:id, issuedAt:Date.now(), expiresAt:null})
  const data = header + '.' + payload
  return data + '.' + sign('RSA-SHA256', Buffer.from(data), readDemoKey()).toString('base64url')
}

async function initialize() {
  const address = process.argv[2] || 'http://127.0.0.1:19280'
  if (!/^http:\/\/127\.0\.0\.1:[1-9]\d{0,4}\/?$/.test(address)) {
    throw new Error('只允许使用 http://127.0.0.1:端口 的本机演示地址')
  }
  const {origin} = new URL(address)
  let cookie = '', csrf = ''
  async function call(path, body) {
    const headers = {Origin:origin}
    if (cookie) headers.Cookie = cookie
    if (body) {
      headers['Content-Type'] = 'application/json'
      headers['X-CSRF-TOKEN'] = csrf
    }
    const response = await fetch(origin + '/api/' + path, {
      method: body ? 'POST' : 'GET', headers, body:JSON.stringify(body),
      redirect:'error', signal:AbortSignal.timeout(15000)
    })
    for (const value of response.headers.getSetCookie()) {
      if (value.startsWith('ZPB_HOUSE=')) cookie = value.split(';', 1)[0]
    }
    const data = await response.json()
    if (!response.ok) throw new Error(path + ' 请求失败 (' + response.status + ') ' + (data.code || ''))
    return data
  }
  async function inspect() {
    const state = await call('session')
    if (state.demo !== true || state.local !== true || state.lan != null || !state.csrf) {
      throw new Error('目标并非本机专用演示服务器，已停止')
    }
    csrf = state.csrf
    return state
  }
  const initial = await inspect()
  // 首次配置前核验本机密钥，密钥不齐时不写入账号。
  if (initial.setup || initial.status === 'UNLICENSED') readDemoKey()
  try {
    if (initial.setup) {
      await call('setup', admin)
    } else {
      await call('login', {phone:admin.phone, password:admin.password})
    }
    const state = await inspect()
    if (!state.user?.admin || state.user.phone !== admin.phone || state.user.mustChange) {
      throw new Error('现有演示账号已变更，未覆盖任何账号')
    }
    if (state.status === 'UNLICENSED') {
      const info = await call('license/info')
      if (info.status !== 'UNLICENSED') throw new Error('演示授权状态已变化，停止操作')
      const activated = await call('license/activate', {licenseCode:demoCode(info.licenseId)})
      if (activated.status !== 'ACTIVE' || !activated.permanent) throw new Error('本机演示授权未生效')
    } else if (state.status !== 'ACTIVE') {
      throw new Error('已有演示授权异常，请检查原演示数据')
    }
    const current = await call('users')
    let added = 0
    for (const person of employees) {
      if (current.some(user => user.phone === person.phone)) continue
      await call('users', {...person, password:'Temp2027', admin:false})
      added++
    }
    console.log('本机演示授权有效，新增员工 ' + added + ' 人，已存在的账号保持不变。')
  } finally {
    await call('logout', {}).catch(() => {})
  }
}

initialize().catch(error => {
  console.error('演示初始化停止。', error.message)
  process.exitCode = 1
})
