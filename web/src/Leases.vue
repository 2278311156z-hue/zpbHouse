<script setup lang="ts">
import {computed,onBeforeUnmount,onMounted,ref,shallowRef,watch} from 'vue'
import {ChevronLeft,ChevronRight,Plus,ReceiptText,RefreshCw,Search} from '@lucide/vue'
import {api,explain,toast} from './api'
import {type Lease,type Detail,money,periods,location,badge,renewable} from './leases'
import LeaseForm from './LeaseForm.vue'
import LeaseDetails from './LeaseDetails.vue'

interface Page {items:Lease[]; counts:Record<string,number>; page:number; today:string}
const tabs=['全部租约','待收款','已欠租','即将到期','待退租','待结算','已结束']
const q=ref(''),tab=ref(tabs[0]),size=ref(10),error=ref(''),list=ref<HTMLDivElement>()
const result=shallowRef<Page>(),form=shallowRef<{initial?:Lease;renew?:boolean}>(),selected=shallowRef<Detail>()
const page=computed(()=>result.value?.page??1),total=computed(()=>result.value?.counts[tab.value]??0)
const pages=computed(()=>Math.max(1,Math.ceil(total.value/size.value)))
let sequence=0,detailRequest=0,timer=0
async function load(n=page.value,reset=false){
  clearTimeout(timer)
  const id=++sequence
  const params=new URLSearchParams({q:q.value.trim(),tab:tab.value,page:String(n),size:String(size.value)})
  try{
    const data=await api<Page>('leases?'+params)
    if(id!==sequence)return
    result.value=data
    error.value=''
    if(reset&&list.value)list.value.scrollTop=0
  }catch(e){if(id===sequence)error.value=explain(e)}
}
watch(q,()=>{
  sequence++
  clearTimeout(timer)
  timer=window.setTimeout(()=>load(1,true),230)
})
watch([tab,size],()=>load(1,true))
onMounted(()=>load())
onBeforeUnmount(()=>{clearTimeout(timer);sequence++;detailRequest++})
async function open(id:number,mode:'view'|'edit'|'renew'='view'){
  const request=++detailRequest
  try{
    const data=await api<Detail>('leases/'+id)
    if(request!==detailRequest)return
    if(mode==='renew'&&!renewable(data.lease)){toast('租约状态已变化，请刷新后核对');void load();return}
    if(mode!=='view')form.value={initial:data.lease,renew:mode==='renew'}
    else selected.value=data
  }catch(e){if(request===detailRequest)toast(explain(e))}
}
function saved(detail:Detail){
  if(!form.value?.initial||form.value.renew)selected.value=detail
  else toast('租约已修改')
  form.value=undefined
  void load()
}
</script>

<template>
  <div class="page-title between">
    <h1>租约与收租</h1>
    <div class="row">
      <button class="icon refresh" title="刷新租约" aria-label="刷新租约" @click="load()"><RefreshCw/></button>
      <button class="primary" :disabled="!result" @click="detailRequest++;form={}"><Plus/>新增租约</button>
    </div>
  </div>
  <section class="card workspace">
    <div class="tabrow">
      <div class="tabs">
        <button v-for="s in tabs" :key="s" :class="{selected:tab===s}" @click="tab=s">{{s}}
          <span :class="{red:!!result?.counts[s]&&s==='已欠租'}">{{result?.counts[s]??0}}</span>
        </button>
      </div>
    </div>
    <div class="toolbar">
      <div class="field search"><Search/><input v-model="q" type="search" maxlength="100" aria-label="查询租约" placeholder="搜索小区、门牌、租客或电话" @keydown.enter.prevent="load(1,true)"></div>
      <button v-if="q||tab!==tabs[0]" class="text-btn" @click="q='';tab=tabs[0]">重置</button>
      <small class="caption">到期前 30 天提醒，租金逾期次日计入欠租</small>
    </div>
    <div v-if="error" class="error">{{error}} <button class="link" @click="load()">重试</button></div>
    <div class="scroll" ref="list">
      <table v-if="result?.items.length">
        <thead><tr><th>序号</th><th>房源信息</th><th>租客</th><th>租期</th><th>月租 / 周期</th><th>租金收取</th><th>押金实收</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="(l,i) in result.items" :key="l.id" @click="open(l.id)">
            <td>{{(page-1)*size+i+1}}</td>
            <td class="address"><strong :title="location(l)">{{location(l)}}</strong>
              <small>{{l.district}}&ensp;<span class="badge" :class="badge(l)">{{l.state}}</span></small></td>
            <td><span class="contact" :title="l.tenant">{{l.tenant}}</span><small>{{l.phone}}</small></td>
            <td>{{l.start}}<small :class="{red:l.expiring||l.state==='待退租'}">
              {{l.checkedOut?(l.checkedOut<l.start?'已取消':l.checkedOut+' 退租'):'至 '+l.end}}{{l.expiring?' · 即将到期':''}}
            </small></td>
            <td><strong>{{money(l.rent)}}</strong><small>{{periods[l.cycle]}}</small></td>
            <td>
              <strong v-if="l.balance.overdue" class="red">欠租 {{money(l.balance.overdue)}}</strong>
              <strong v-else-if="l.balance.due" class="blue">今日应收 {{money(l.balance.due)}}</strong>
              <span v-else-if="l.received>l.balance.total" class="red">待退 {{money(l.received-l.balance.total)}}</span>
              <span v-else-if="l.balance.nextDate">{{l.balance.nextDate}} 应收</span>
              <span v-else class="success">{{l.balance.total?'已收齐':'无应收'}}</span>
              <small>已收 {{money(l.received)}}</small>
            </td>
            <td>{{money(l.held)}}
              <small v-if="l.depositDue" class="blue">待收 {{money(l.depositDue)}}</small>
              <small v-else-if="l.finished&&l.held" class="red">待退押金</small>
            </td>
            <td class="actions">
              <button class="link" @click.stop="open(l.id,'edit')">编辑</button><i/>
              <template v-if="renewable(l)"><button class="link renew" @click.stop="open(l.id,'renew')">续租</button><i/></template>
              <button class="link" @click.stop="open(l.id)">{{l.state==='已结束'?'查看':'管理'}}</button>
            </td>
          </tr>
        </tbody>
      </table>
      <div v-else-if="!error" class="empty">
        <ReceiptText :size="43"/>
        {{!result?'正在加载…':q||tab!==tabs[0]?'没有符合条件的租约':'暂无租约，点击“新增租约”选择房源并签约'}}
      </div>
    </div>
    <footer class="pagination between">
      <span>共 {{total}} 份<select v-model="size" aria-label="每页显示"><option v-for="n in [10,20,50]" :key="n" :value="n">{{n}} 条 / 页</option></select></span>
      <div class="row">
        <button aria-label="上一页" :disabled="page===1" @click="load(page-1,true)"><ChevronLeft/></button>
        <span>{{page}} / {{pages}}</span>
        <button aria-label="下一页" :disabled="page>=pages" @click="load(page+1,true)"><ChevronRight/></button>
      </div>
    </footer>
  </section>
  <LeaseForm v-if="form&&result" :today="result.today" :initial="form.initial" :renew="form.renew" @close="form=undefined" @saved="saved"/>
  <LeaseDetails v-if="selected" :key="selected.lease.id" :initial="selected"
    @close="detailRequest++;selected=undefined" @changed="load()" @related="open($event)" @renewed="saved"/>
</template>

<style scoped>
.caption{margin-left:auto}
.actions i{margin-inline:7px}
.actions .renew{font-weight:600;color:#08765f}
.actions .renew:hover{color:#075846}
@media(max-width:1180px){td.actions,th:last-child{position:sticky;right:0;box-shadow:-1px 0 var(--border)}td.actions{background:white}tr:hover td.actions{background:#f4f8ff}}
@media(max-width:1200px){.actions i{margin-inline:4px}.actions{font-size:13px}}
tbody tr{cursor:pointer}
td:first-child{text-align:center;color:var(--muted);width:1%}
td small{margin-top:6px}
tbody tr:hover .address strong{color:var(--blue)}
.pagination .row span{min-width:52px;text-align:center}
@media(max-width:830px){.caption{display:none}}
</style>
