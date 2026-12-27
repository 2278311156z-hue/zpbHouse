<script setup lang="ts">
import {ref,computed,onMounted,watch} from 'vue'
import {X,UserRoundPlus,ShieldCheck,Copy,RefreshCw,Search,UserRoundCog} from '@lucide/vue'
import {api,session,type User,toast,explain,passwordHint,passwordError,dateText,loadSession} from './api'
import Modal from './Modal.vue'
import Connection from './Connection.vue'
import ClientTools from './ClientTools.vue'
const props=defineProps<{license:boolean;connected:boolean}>()
const emit=defineEmits<{activated:[]}>()
type Edit=User&{password:string}
type Info={licenseId:string;status:string;expiresAt:number;permanent:boolean;reason:string}
const labels:Record<string,string>={ACTIVE:'已激活',EXPIRED:'已过期',CLOCK_ERROR:'服务器时间异常',INVALID:'授权异常',UNLICENSED:'未激活'}
const users=ref<User[]>([]), form=ref<Edit|null>(null), info=ref<Info>()
const code=ref(''),q=ref(''),err=ref(''), formError=ref(''),busy=ref(false)
const list=ref<HTMLElement>()
watch(q,()=>list.value?.scrollTo(0,0))
const filtered=computed(()=>users.value.filter(x=>(x.name+x.phone).includes(q.value.trim())))
const self=computed(()=>form.value?.id===session.user?.id)
const field=ref<HTMLInputElement>()
async function copy(){
  field.value?.select()
  try{await navigator.clipboard.writeText(info.value!.licenseId);toast('已复制授权 ID')}
  catch{toast('已选中授权 ID，请按 Ctrl+C 复制')}
}
async function fetchData(){
  err.value=''
  try{
    if(props.license)info.value=await api<Info>('license/info')
    else users.value=await api<User[]>('users')
  }catch(e){err.value=explain(e)}
}
async function activate(){
  busy.value=true;err.value=''
  try{
    info.value=await api<Info>('license/activate','POST',{licenseCode:code.value.trim()})
    code.value='';toast('服务器授权已更新');emit('activated')
  }catch(e){err.value=explain(e)}finally{busy.value=false}
}
function edit(user?:User){
  formError.value=''
  form.value={...(user??{id:0,name:'',phone:'',admin:false,mustChange:false,enabled:true}),password:user?'':'123456'}
}
async function save(){
  const f=form.value
  if(!f||busy.value)return
  formError.value=f.id&&!f.password?'':passwordError(f.password)
  if(formError.value)return
  busy.value=true
  try{
    await api(f.id?'users/'+f.id:'users',f.id?'PUT':'POST',{name:f.name,phone:f.phone,admin:f.admin,enabled:f.enabled,password:f.password||undefined})
    toast(f.id?'用户信息已更新':'用户已添加')
    form.value=null
    await loadSession();await fetchData()
  }catch(e){formError.value=explain(e)}finally{busy.value=false}
}
onMounted(fetchData)
</script>

<template>
  <div class="page-title between"><h1>{{license?'软件授权':'用户管理'}}</h1>
    <div class="row"><Connection v-if="license&&!info&&err" :connected="connected"/><button @click="fetchData"><RefreshCw/>刷新</button>
      <button v-if="!license" class="primary" @click="edit()"><UserRoundPlus/>添加用户</button></div>
  </div>
  <p v-if="err" role="alert" class="error">{{err}}</p>
  <section class="card license" v-if="license&&info">
    <div class="lic-head row"><div class="square"><ShieldCheck :size="28"/></div>
      <div><h2>房管服务器<span class="badge" :class="{green:info.status==='ACTIVE'}">{{labels[info.status]}}</span></h2><p>{{info.permanent?'永久有效':info.expiresAt?'有效至 '+dateText(info.expiresAt-1,false):info.reason||'请联系服务商获取授权码'}}</p></div>
      <Connection :connected="connected"/>
    </div>
    <ClientTools v-if="!session.demo||session.clientBuild"/>
    <div class="lic-body">
      <section>
        <h3>服务器授权 ID</h3>
        <p>将此 ID 发给服务商。{{session.demo?'':'同一台服务器重装软件后 ID 不变。'}}所有客户端共用一份授权。</p>
        <input ref="field" class="code" :value="info.licenseId||'暂无法读取 ID'" readonly @click="field?.select()">
        <button @click="copy" :disabled="!info.licenseId"><Copy/>复制授权 ID</button>
      </section>
      <section>
        <h3>{{info.status==='ACTIVE'?'更新授权':'激活软件'}}</h3>
        <p>粘贴服务商提供的完整授权码，服务器将在本地验证。</p>
        <textarea v-model="code" rows="5" placeholder="在这里粘贴授权码" maxlength="4096" spellcheck="false"/>
        <button class="primary" @click="activate" :disabled="busy||!code.trim()||!info.licenseId">{{info.status==='ACTIVE'?'更新授权':'激活软件'}}</button>
      </section>
    </div>
    <p v-if="session.demo" class="hint">本机演示使用独立测试公钥，正式授权码请在正式服务器上使用。</p>
  </section>
  <section class="card user-list" v-else-if="!license">
    <div class="toolbar"><span class="field search"><Search/><input v-model="q" placeholder="搜索姓名或手机号" type="search"></span></div>
    <div class="scroll" ref="list"><table aria-label="用户列表"><thead><tr><th class="sequence">序号</th><th>姓名</th><th>手机账号</th><th>角色</th><th>账号状态</th><th>密码状态</th><th>操作</th></tr></thead>
      <tbody><tr v-for="(user,index) in filtered" :key="user.id">
        <td class="sequence">{{index+1}}</td>
        <td><div class="row"><b class="avatar">{{user.name[0]}}</b><strong>{{user.name}}</strong><small v-if="user.id===session.user?.id">我</small></div></td><td>{{user.phone}}</td>
        <td>{{user.admin?'管理员':'员工'}}</td><td><span class="badge" :class="{green:user.enabled}">{{user.enabled?'正常':'已停用'}}</span></td><td>已设置</td>
        <td><button class="link" @click="edit(user)">编辑</button></td>
      </tr></tbody>
    </table>
      <div v-if="!filtered.length" class="empty">没有匹配的用户</div>
    </div>
  </section>
  <Modal v-if="form" title="用户信息" @close="form=null">
    <div class="dialog-title"><UserRoundCog/><h2>{{form.id?'编辑用户':'添加用户'}}</h2><button class="icon" @click="form=null" aria-label="关闭"><X/></button></div>
    <form @submit.prevent="save">
      <div class="form-stack">
        <label>姓名<input v-model.trim="form.name" required maxlength="40" placeholder="输入真实姓名"></label>
        <label>手机号<input type="tel" v-model.trim="form.phone" pattern="1[0-9]{10}" maxlength="11" required placeholder="11 位手机号，作为登录账号"></label>
        <label>角色<select v-model="form.admin" :disabled="self"><option :value="false">员工</option><option :value="true">管理员</option></select></label>
        <label v-if="!self">{{form.id?'重置密码（可选）':'临时密码（默认 123456，可修改）'}}<input type="password" v-model="form.password" autocomplete="new-password" :required="!form.id" :placeholder="form.id?'新密码'+passwordHint+'，留空则不更改':passwordHint"></label>
        <label v-if="form.id&&!self">状态<select v-model="form.enabled"><option :value="true">正常</option><option :value="false">停用</option></select></label>
        <div v-if="formError" class="error" role="alert">{{formError}}</div>
      </div>
      <div class="dialog-actions"><button type="button" @click="form=null">取消</button><button class="primary" :disabled="busy">保存</button></div>
    </form>
  </Modal>
</template>
