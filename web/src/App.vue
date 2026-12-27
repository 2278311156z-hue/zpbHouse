<script setup lang="ts">
import {ref,onMounted,onBeforeUnmount,computed,watch} from 'vue'
import {Download,ArrowUpCircle,House,ReceiptText,DatabaseBackup,MapPin,Users,ShieldCheck,ChevronDown,LogOut,KeyRound,Eye,EyeOff,LockKeyhole,Smartphone,UserRound,X,ArrowRight,RefreshCw} from '@lucide/vue'
import {session,api,loadSession,toast,explain,passwordHint,passwordError,banner,alertText,desktop,clientDownload,clientManagerRequested} from './api'
import Connection from './Connection.vue'
import Workspace from './Workspace.vue'
import Admin from './Admin.vue'
import LegacyUpdate from './LegacyUpdate.vue'
import Leases from './Leases.vue'
import Backups from './Backups.vue'
import Addresses from './Addresses.vue'
import type {Selection} from './addresses'
const nav=[
  {key:'houses',label:'房源管理',icon:House},
  {key:'leases',label:'租约与收租',icon:ReceiptText},
  {key:'addresses',label:'地址管理',icon:MapPin},
  {key:'users',label:'用户管理',icon:Users},
  {key:'license',label:'软件授权',icon:ShieldCheck}
] as const
type Tab=typeof nav[number]['key']
const selection=ref<Selection>()
function navigate(key:Tab,filter?:Selection){
  selection.value=filter
  page.value=key
}
const backups=ref(false)
const ready=ref(false), starting=ref(false), busy=ref(false), pwd=ref(false), page=ref<Tab>('houses'), menu=ref(false)
const phone=ref(''), password=ref(''), name=ref(''), confirm=ref(''),old=ref(''), error=ref(''), visible=ref(false)
const u=computed(()=>session.user)
const active=computed(()=>session.status==='ACTIVE')
const available=computed(()=>Boolean(desktop.qijuClientBuild&&session.clientBuild>desktop.qijuClientBuild))
function checkClient(){
  if(!desktop.chrome?.webview||!desktop.qijuClientBuild)return
  desktop.chrome.webview.postMessage('house:update-client')
}
function requestClientManager(){
  // A repeated launch must never unmount an editor, change credentials or interrupt a modal.
  if(pwd.value||backups.value||document.querySelector('dialog[open]'))return
  if(ready.value&&!session.local){
    toast((u.value?'请退出登录，':'请')+'点击登录页右上角的连接状态，切换服务器并选择“使用本机”')
    return
  }
  if(!ready.value||!u.value){
    clientManagerRequested.value=true
    return
  }
  if(!u.value.admin){toast('请使用管理员账号登录后管理客户端版本');return}
  if(!active.value){toast('请先激活软件授权');return}
  menu.value=false
  clientManagerRequested.value=true
  navigate('license')
}
function onDesktopMessage(event:Event){
  const msg=(event as MessageEvent).data
  if(!desktop.qijuFleet)return
  if(msg?.kind==='house:manage-clients'){requestClientManager();return}
  if(msg?.kind!=='house:policy'||!Number.isSafeInteger(msg.clientBuild))return
  session.clientBuild=msg.clientBuild
  session.clientForce=msg.clientForce===true
}
const isChange=computed(()=>pwd.value)
const memory=desktop.qijuRemember?desktop.chrome?.webview:undefined
const remember=ref(false)
let filled=false
function onLoginMemory(event:Event){
  const record=(event as MessageEvent).data
  if(record==='house:memory-error'){
    remember.value=false
    toast('未能保存或清除本机登录信息，请检查用户目录权限')
    return
  }
  if(!memory||record?.kind!=='house:remember'||u.value||session.setup||busy.value||phone.value||password.value)return
  if(typeof record.phone!=='string'||!/^1[0-9]{10}$/.test(record.phone)||typeof record.password!=='string')return
  phone.value=record.phone
  password.value=record.password
  remember.value=filled=true
}
function forget(){
  if(!remember.value)memory?.postMessage('house:forget')
}
function editPhone(){
  if(filled){password.value='';visible.value=filled=false;remember.value=false}
}
const heading=computed(()=>isChange.value?'修改密码':session.setup?'创建首位管理员':'欢迎回来')
let generation=0
async function start(){
  generation++
  clearTimeout(retry)
  try{
    await loadSession()
    ready.value=true
    error.value=''
    if(!u.value && session.demo && !session.setup && !phone.value)phone.value='18000000001'
    const manager=clientManagerRequested.value&&session.local&&session.user?.admin
    navigate(manager||!active.value?'license':'houses')
    connection.value=true
  }catch(e){if(ready.value)alertText.value=explain(e);else error.value=explain(e)}
}
async function submit(){
  if(busy.value)return
  error.value=session.setup||isChange.value?passwordError(password.value):''
  if(error.value)return
  if(session.setup&&password.value!==confirm.value){error.value='两次输入的密码不一致';return}
  busy.value=true
  try{
    const change=isChange.value
    const account=change?u.value?.phone:phone.value
    const submitted=password.value
    if(change)await api('password','POST',{oldPassword:old.value,newPassword:password.value})
    else await api(session.setup?'setup':'login','POST',{phone:phone.value,password:password.value,...(session.setup?{name:name.value}:{})})
    if(memory&&!session.setup&&account){
      if(remember.value)memory.postMessage({kind:'house:remember',phone:account,password:submitted})
      else if(!change)memory.postMessage('house:forget')
    }
    clearFields()
    await start()
    pwd.value=false
    if(change)toast('密码已更新')
  }catch(e){error.value=explain(e)}
  finally{busy.value=false}
}
// The release build removes the preview sign-in action and its sample credentials.
const demoLogin=import.meta.env.MODE==='demo'?()=>{
  if(!session.demo||!session.local)return
  phone.value='18000000001';password.value='House2027'
  void submit()
}:undefined
function clearFields(){old.value=password.value=confirm.value=error.value='';visible.value=filled=false}
async function logout(){
  if(busy.value)return
  busy.value=true
  try{
    await api('logout','POST',{})
    session.user=null
    alertText.value=banner.value=''
    if(!remember.value)phone.value=''
    await start()
  }
  catch(e){error.value=alertText.value=explain(e)}
  finally{busy.value=false}
}
async function activated(){await start();if(active.value)navigate('houses')}
const connection=ref(true)
let check=0,retry=0,splash=0,checking=false
async function verify(rechecking=false){
  if(!u.value||busy.value||checking||document.hidden)return
  const uid=u.value.id,token=generation,csrf=session.csrf
  const stale=()=>token!==generation||busy.value||u.value?.id!==uid||session.csrf!==csrf
  clearTimeout(retry)
  checking=true
  try{
    const r=await api<typeof session>('session')
    if(stale())return
    if(!r?.csrf)throw new Error('服务未就绪')
    connection.value=true
    if(r.user?.id!==uid||r.user.admin!==session.user?.admin||r.status!==session.status){
      navigate(r.status==='ACTIVE'?'houses':'license')
      clearFields()
      backups.value=pwd.value=menu.value=false
      alertText.value=banner.value=''
    }
    if(JSON.stringify(session.user)===JSON.stringify(r.user))r.user=session.user
    // No reactive writes for unchanged heartbeats.
    if((Object.keys(r) as (keyof typeof session)[]).some(key=>r[key]!==session[key]))Object.assign(session,r)
  }catch{
    if(stale())return
    if(rechecking||!connection.value)connection.value=false
    else retry=window.setTimeout(()=>void verify(true),1800)
  }
  finally{checking=false}
}
watch(active,val=>{if(!val){backups.value=false;navigate('license')}})
watch(u,val=>{if(!val){clearFields();backups.value=pwd.value=menu.value=false}})
const resume=()=>void verify()
onMounted(()=>{
  memory?.addEventListener('message',onLoginMemory)
  if(desktop.qijuFleet)desktop.chrome?.webview?.addEventListener('message',onDesktopMessage)
  splash=window.setTimeout(()=>{if(!ready.value)starting.value=true},250)
  void start()
  check=window.setInterval(resume,20000)
  document.addEventListener('visibilitychange',resume)
})
onBeforeUnmount(()=>{
  generation++
  memory?.removeEventListener('message',onLoginMemory)
  desktop.chrome?.webview?.removeEventListener('message',onDesktopMessage)
  clearInterval(check);clearTimeout(splash);clearTimeout(retry)
  document.removeEventListener('visibilitychange',resume)
})
</script>

<template>
  <template v-if="!ready">
    <div v-if="starting||error" class="splash"><img src="/assets/mark.svg" width="44"><h2>{{error||'正在连接房管服务器…'}}</h2><button v-if="error" @click="start"><RefreshCw/> 重新连接</button><Connection v-if="error" :connected="false" failed/></div>
  </template>
  <div v-else-if="!u||isChange" class="login">
    <div v-if="!u" class="login-connection row">
      <a v-if="session.clientBuild&&!desktop.qijuClientBuild" class="get-client" :href="clientDownload" download><Download/>下载客户端</a>
      <button v-else-if="available" class="get-client" @click="checkClient"><ArrowUpCircle/>更新客户端</button>
      <Connection :connected="connection"/></div>
    <div class="login-panel">
      <section class="art">
        <div class="brand"><img src="/assets/mark.svg">栖居<span>房屋管理</span></div>
        <h1>房源与跟进，<br>一处掌握。</h1>
        <div class="art-sub">局域网协作 · 本地数据存储</div>
        <img class="buildings" src="/assets/buildings.svg" alt="">
      </section>
      <form class="signin" @submit.prevent="submit">
        <h1>{{heading}}</h1>
        <p>{{isChange?'请验证原密码后设置新密码':session.setup?'此账号用于管理用户和服务器授权':'请使用手机号和密码登录栖居'}}</p>
        <div v-if="session.setup&&!session.local" class="hint">请先在服务器本机创建管理员。</div>
        <template v-else>
          <label v-if="session.setup">姓名<span class="field"><UserRound/><input v-model.trim="name" placeholder="管理员姓名" maxlength="40" required></span></label>
          <label v-if="!isChange">手机号<span class="field"><Smartphone/><input type="tel" :readonly="busy" @input="editPhone" autocomplete="username" pattern="1[0-9]{10}" maxlength="11" v-model.trim="phone" placeholder="请输入 11 位手机号" required></span></label>
          <label v-else>原密码<span class="field"><KeyRound/><input type="password" v-model="old" placeholder="当前或临时密码" autocomplete="current-password" :readonly="busy" required></span></label>
          <label>{{isChange?'新密码':'密码'}}<span class="field"><LockKeyhole/>
            <input v-model="password" :readonly="busy" :type="visible?'text':'password'" :autocomplete="isChange||session.setup?'new-password':'current-password'" :placeholder="isChange||session.setup?passwordHint:'请输入密码'" required>
            <button type="button" class="icon" aria-label="显示或隐藏密码" @click="visible=!visible"><EyeOff v-if="visible"/><Eye v-else/></button>
          </span></label>
          <label v-if="memory&&!session.setup&&!isChange" class="remember" title="仅在自己使用的 Windows 账号上勾选，取消勾选会清除已保存的登录信息">
            <input type="checkbox" v-model="remember" :disabled="busy" @change="forget">记住用户名和密码
          </label>
          <label v-if="session.setup">确认密码<span class="field"><LockKeyhole/><input v-model="confirm" type="password" placeholder="请再次输入密码" autocomplete="new-password" required></span></label>
          <div v-if="error" class="error" role="alert">{{error}}</div>
          <button class="primary login-btn" :disabled="busy">{{busy?'请稍候…':isChange?'保存新密码':session.setup?'创建并登录':'登 录'}}<ArrowRight/></button>
          <button type="button" class="link" v-if="pwd" @click="clearFields();pwd=false">返回</button>

          <button type="button" v-else-if="demoLogin && session.demo&&!session.setup" class="demo-entry" :disabled="busy" @click="demoLogin()">使用本机演示账号进入</button>
        </template>
      </form>
    </div>
  </div>
  <div v-else class="shell" @click="menu=false">
    <header class="top">
      <div class="top-inner">
        <div class="brand"><img src="/assets/mark.svg">栖居<span>房屋管理</span></div>
        <nav aria-label="主菜单">
          <template v-for="item in nav" :key="item.label">
            <button v-if="item.key==='license'?u.admin:active&&(item.key!=='users'||u.admin)" :class="{current:page===item.key}" @click="navigate(item.key)"><component :is="item.icon"/>{{item.label}}</button>
          </template>
        </nav>
        <div class="who">
          <span v-if="!connection&&page!=='license'" class="network offline" role="status">连接中断</span>
          <button class="account" :class="{'can-update':available}" @click.stop="menu=!menu"><b class="avatar">{{u.name.slice(0,1)}}</b><span>{{u.name}}</span><ChevronDown :size="15"/></button>
          <div v-if="menu" class="popover profile">
            <strong>{{u.name}} · {{u.admin?'管理员':'员工'}}</strong><small>{{u.phone}}</small>
            <button @click="clearFields();pwd=true"><KeyRound/>修改密码</button>
            <button v-if="u.admin&&active" @click="backups=true"><DatabaseBackup/>备份与恢复</button>
            <button v-if="desktop.qijuClientBuild&&session.clientBuild" @click="checkClient">
              <ArrowUpCircle/>{{available?'更新客户端':'检查客户端更新'}}<b v-if="available" class="update-tag">新版</b>
            </button>
            <a v-else-if="session.clientBuild" class="get-client" :href="clientDownload" download><Download/>下载客户端</a>
            <button @click="logout"><LogOut/>退出登录</button>
            <small v-if="desktop.qijuClientBuild" class="client-version">客户端版本 {{desktop.qijuClientBuild}}</small>
          </div>
        </div>
      </div>
    </header>
    <div v-if="alertText" role="alert" class="error between">{{alertText}}<button class="icon" @click="alertText=''"><X/></button></div>
    <main>
      <Workspace v-if="page==='houses'&&active" :key="u.id" :selection="selection" @clear-selection="selection=undefined"/>
      <Leases v-else-if="page==='leases'&&active" :key="u.id"/>
      <Addresses v-else-if="page==='addresses'&&active" :key="u.id" @browse="navigate('houses',$event)"/>
      <Admin v-else-if="u.admin" :key="page" :license="page==='license'" :connected="connection" @activated="activated"/>
      <div v-else class="splash"><ShieldCheck :size="40"/><h2>服务器授权暂不可用</h2><p>请联系管理员处理，恢复后可重新进入。</p><button @click="activated">重新检查</button></div>
    </main>
    <Backups v-if="backups&&u.admin&&active" @close="backups=false"/>
  </div>
  <LegacyUpdate v-if="ready&&desktop.qijuClientBuild&&!desktop.qijuFleet&&!session.demo" @update="checkClient"/>
  <div v-if="banner" role="status" class="toast">{{banner}}</div>
</template>
