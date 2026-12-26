<script setup lang="ts">
import {ref, shallowRef,computed,watch,onMounted,onBeforeUnmount} from 'vue'
import {Plus,RefreshCw,Trash2,Search,SlidersHorizontal,ChevronLeft,ChevronRight,Images,ImageOff,ArchiveRestore,HousePlus,ArrowUpDown,X,MessageSquareText} from '@lucide/vue'
import {api,type House,type HousePage,type HouseOptions,type Person,session,toast,explain,dateText,formatMoney,address,cover,photoUrl,recent,statuses,blank,alertText} from './api'
import Details from './Details.vue'
import PhotoViewer from './PhotoViewer.vue'
import ExcelTools from './ExcelTools.vue'
import Modal from './Modal.vue'
import {getDirectory,type Directory,type Selection} from './addresses'
const directory=shallowRef<Directory>()
const props=defineProps<{selection?:Selection}>()
const emit=defineEmits<{'clear-selection':[]}>()

const tabs=['全部房源',...statuses]
const tab=ref(tabs[0]),q=ref(''),more=ref(false),trash=ref(false)
const size=ref(10),notice=ref(''),deleting=ref<House>(),saving=ref(false),manual=ref(false)
const sort=ref('updatedAt'),asc=ref(false)
const edit=ref<House>(),initial=ref(0)
const preview=shallowRef<House>()
function viewCover(h:House){
  if(!h.photos.length)return open(h,1)
  detail++
  preview.value=h
}
function managePhotos(){
  if(preview.value)void open(preview.value,1)
  preview.value=undefined
}
const empty=()=>({district:'',rooms:'',price:'',minArea:'',maxArea:'',owner:0,photo:'',direction:'',decor:''})
const f=ref(empty())
const filters=computed(()=>Object.values(f.value).filter(Boolean).length)
const searching=computed(()=>!!props.selection||!!q.value.trim()||filters.value>0||tab.value!==tabs[0])
const people=shallowRef<Person[]>([])
const options=shallowRef<HouseOptions>({districts:[],communities:[],orientations:[],decorations:[]})
const result=shallowRef<HousePage>()
const rows=computed(()=>result.value?.items??[])
const total=computed(()=>result.value?.total??0)
const counts=computed(()=>{
  const all=result.value?.counts??{}
  return {...all,[tabs[0]]:Object.values(all).reduce((a,b)=>a+b,0)}
})
const page=computed(()=>result.value?.page??1)
const pages=computed(()=>Math.max(1,Math.ceil(total.value/size.value)))
const numbers=computed(()=>[...new Set([1,page.value-2,page.value-1,page.value,page.value+1,page.value+2,pages.value])]
  .filter(n=>n>=1&&n<=pages.value).sort((a,b)=>a-b))
const badge=(s:string)=>({'空置':'sky','在租':'green','待入住':'orange','维修中':'grey'}[s])
function reset(){
  const before=params.value
  if(props.selection)emit('clear-selection')
  f.value=empty()
  q.value=''
  tab.value=tabs[0]
  sort.value='updatedAt'
  asc.value=false
  if(params.value===before&&wantedPage!==1)void load(1)
}
function sortBy(k:string){asc.value=sort.value===k?!asc.value:true;sort.value=k}
const params=computed(()=>{
  const values={...f.value,communityId:props.selection?.id||0,q:q.value.trim(),status:tab.value===tabs[0]?'':tab.value,
    size:size.value,deleted:trash.value,sort:sort.value,asc:asc.value}
  const query=new URLSearchParams()
  for(const [k,v] of Object.entries(values))if(v!==''&&v!==0)query.set(k,String(v))
  return query.toString()
})
const failed=ref('')
const list=ref<HTMLElement>()
let displayedQuery=''
let request=0,detail=0,timer=0,debounce=0,checking=false,unmounted=false
let pending=false,optionsRevision='',optionsRequest=0,wantedPage=1

async function loadOptions(revision:string){
  if(revision===optionsRevision)return
  const id=++optionsRequest
  try{
    const [data,list]=await Promise.all([api<HouseOptions>('houses/options?deleted='+trash.value),api<Person[]>('people')])
    if(id!==optionsRequest||unmounted)return
    options.value=data
    people.value=list
    optionsRevision=revision
  }catch(e){if(id===optionsRequest&&!unmounted)alertText.value=explain(e)}
}
async function load(n:number,show=false){
  clearTimeout(debounce)
  const id=++request,query=params.value
  pending=true
  manual.value=show
  wantedPage=n
  try{
    const data=await api<HousePage>('houses/page?'+query+'&page='+n)
    if(unmounted||id!==request||query!==params.value)return
    failed.value=''
    if(query!==displayedQuery||page.value!==data.page)list.value?.scrollTo(0,0)
    displayedQuery=query
    wantedPage=data.page
    result.value=data
    void loadOptions(data.revision)
    if(show)toast('已刷新')
  }catch(e){
    if(!unmounted&&id===request)failed.value=explain(e)
  }finally{
    if(id===request){pending=false;manual.value=false}
  }
}
watch(params,(value,old)=>{
  // Invalidate in-flight responses immediately, even during the typing delay.
  request++
  clearTimeout(debounce)
  pending=true
  wantedPage=1
  const typing=new URLSearchParams(value).get('q')!==new URLSearchParams(old).get('q')
  if(typing&&q.value)debounce=window.setTimeout(()=>void load(1),220)
  else void load(1)
})
function recycle(){
  detail++
  optionsRequest++
  optionsRevision=''
  result.value=undefined
  trash.value=!trash.value
  failed.value=''
  wantedPage=1
  reset()
}
async function checkRevision(){
  if(checking||pending||edit.value||deleting.value||saving.value||document.hidden)return
  const id=request
  checking=true
  try{
    const state=await api<{revision:string}>('houses/revision')
    if(unmounted||id!==request||edit.value||deleting.value||document.hidden)return
    if(state.revision!==result.value?.revision||failed.value)await load(wantedPage)
    else if(state.revision!==optionsRevision)void loadOptions(state.revision)
  }catch{
    // Session health is displayed in the header. Retain the current page on transient failures.
  }finally{checking=false}
}
async function open(h:House,idx=0){
  const id=++detail
  try{
    const [data,book]=await Promise.all([
      h.id?api<House>('houses/'+h.id):h,
      idx===-1?undefined:getDirectory()
    ])
    if(unmounted||id!==detail||trash.value)return
    if(idx===-1){notice.value='';deleting.value=data;return}
    directory.value=book
    if(!h.id&&book){
      const selected=book.communities.find(c=>c.id===props.selection?.id)
      data.district=book.districts.find(d=>d.id===(selected?.districtId||book.defaultDistrictId))?.name||''
      data.community=selected?.name||''
    }
    initial.value=idx
    edit.value=data
  }catch(e){if(!unmounted&&id===detail)alertText.value=explain(e)}
}
async function mutate(path:string,method:string,msg:string){
  if(saving.value)return
  notice.value='';saving.value=true
  try{
    await api(path,method)
    deleting.value=undefined
    toast(msg)
    await load(page.value)
  }catch(e){if(deleting.value)notice.value=explain(e);else alertText.value=explain(e)}
  finally{saving.value=false}
}
onMounted(()=>{
  void load(1)
  timer=window.setInterval(checkRevision,30000)
  document.addEventListener('visibilitychange',checkRevision)
})
onBeforeUnmount(()=>{
  unmounted=true
  clearTimeout(debounce)
  clearInterval(timer)
  document.removeEventListener('visibilitychange',checkRevision)
})
</script>

<template>
  <div class="page-title between">
    <div class="row"><button class="icon" v-if="trash" @click="recycle" aria-label="返回房源管理" title="返回房源管理"><ChevronLeft/></button><h1>{{trash?'房源回收站':'房源管理'}}</h1></div>
    <div class="row">
      <button class="icon refresh" title="刷新" aria-label="刷新" @click="load(wantedPage,true)" :disabled="manual"><RefreshCw :class="{spin:manual}"/></button>
      <ExcelTools v-if="!trash&&session.user?.admin" :query="params" @changed="load(1)"/>
      <button class="primary" v-if="!trash" :disabled="!result" @click="open(blank())"><Plus/>新增房源</button>
    </div>
  </div>
  <section class="card workspace">
    <div class="between tabrow" v-if="!trash">
      <div class="tabs">
        <button v-for="s in tabs" :key="s" :class="{selected:tab===s}" @click="tab=s">{{s}}<span>{{counts[s]??0}}</span></button>
      </div>
      <button v-if="session.user?.admin" class="text-btn" @click="recycle"><Trash2 :size="15"/>回收站</button>
    </div>
    <div class="toolbar">
      <span class="field search"><Search/><input type="search" maxlength="500" v-model="q" placeholder="搜索小区、门牌、编号、房东或电话"></span>
      <button v-if="selection" class="tinted selected-community" @click="emit('clear-selection')" title="清除小区筛选"><span>{{selection.district}} · {{selection.name}}</span><X :size="14"/></button>
      <select v-else aria-label="区域" v-model="f.district"><option value="">全部区域</option><option v-for="d in options.districts" :key="d">{{d}}</option></select>
      <select aria-label="户型" v-model="f.rooms"><option value="">全部户型</option><option value="1">一室</option><option value="2">两室</option><option value="3">三室</option><option value="4">四室及以上</option></select>
      <select aria-label="月租" v-model="f.price"><option value="">月租不限</option><option value="0-1500">1500 元以下</option><option value="1500-2500">1500 至 2500 元</option><option value="2500-4000">2500 至 4000 元</option><option value="4000-0">4000 元及以上</option></select>
      <button @click="more=!more" :class="{tinted:more||filters>0}"><SlidersHorizontal/>更多筛选{{filters?' ('+filters+')':''}}</button>
      <button class="text-btn" @click="reset">重置</button>
    </div>
    <div v-if="more" class="toolbar extra">
      <label class="row">面积<input type="number" v-model="f.minArea" min="0" placeholder="最小">至<input type="number" v-model="f.maxArea" min="0" placeholder="最大">㎡</label>
      <select v-model="f.direction" aria-label="朝向"><option value="">全部朝向</option><option v-for="s in options.orientations" :key="s">{{s}}</option></select>
      <select v-model="f.decor" aria-label="装修"><option value="">全部装修</option><option v-for="s in options.decorations" :key="s">{{s}}</option></select>
      <select v-model="f.photo" aria-label="图片筛选"><option value="">图片不限</option><option>有图</option><option>无图</option></select>
      <select v-model="f.owner" aria-label="创建人"><option :value="0">全部创建人</option><option v-for="p in people" :value="p.id" :key="p.id">{{p.name}}</option></select>
    </div>

    <p v-if="failed" class="error" role="alert">{{failed}}<span v-if="result"> 仍显示上次的查询结果。</span></p>
    <div class="scroll" ref="list">
      <table class="houses"><thead><tr>
        <th class="sequence">序号</th><th>房源信息</th><th>状态</th>
        <th><button class="sort" :class="{blue:sort==='area'}" @click="sortBy('area')">户型 / 面积<ArrowUpDown/></button></th>
        <th><button class="sort" :class="{blue:sort==='rent'}" @click="sortBy('rent')">月租（元）<ArrowUpDown/></button></th>
        <th>房东信息</th><th><button class="sort" :class="{blue:sort==='follow'}" @click="sortBy('follow')">最近跟进<ArrowUpDown/></button></th>
        <th>操作</th>
      </tr></thead>
      <tbody><tr v-for="(h,index) in rows" :key="h.id" :data-code="h.code" @click="!trash&&open(h)" :class="{clickable:!trash}">
        <td class="sequence">{{(page-1)*Number(size)+index+1}}</td>
        <td><div class="listing">
          <button v-if="!trash" class="thumb" @click.stop="viewCover(h)" :aria-label="'查看照片 '+h.code" :title="h.photos.length?'预览照片':'添加图片'">
            <img v-if="cover(h)" :src="photoUrl(cover(h),true)" alt="" loading="lazy" draggable="false"><ImageOff v-else/>
            <span v-if="h.photos.length"><Images :size="12"/>{{h.photos.length}}</span>
          </button>
          <div class="address">
            <strong v-if="trash" :title="address(h)">{{address(h)}}</strong>
            <button v-else class="link house-title" :title="'编辑房源 · '+address(h)" aria-label="编辑" @click.stop="open(h)"><strong>{{address(h)}}</strong></button>
            <small>{{h.district}}</small>
          </div>
        </div></td>
        <td><span :class="['badge',badge(h.status)]">{{h.status}}</span></td>
        <td><div>{{h.bedrooms}}室{{h.living}}厅{{h.bathrooms}}卫 · {{h.area}}㎡</div><small>{{[h.floor?h.floor+(h.totalFloors?'/'+h.totalFloors:'')+'层':'',h.orientation,h.decoration].filter(Boolean).join(' · ')||'—'}}</small></td>
        <td><span class="price">{{h.rent?formatMoney(h.rent):'待定'}}</span><small class="payment" :title="h.payment">{{h.payment||'—'}}</small></td>
        <td><div class="contact">{{h.owners[0]?.name}}</div><small class="contact" :title="h.owners[0]?.phone">{{h.owners[0]?.phone}}</small></td>
        <td><template v-if="recent(h)"><div class="note" :title="recent(h).content">{{recent(h).content}}</div><small>{{recent(h).authorName}} · {{dateText(recent(h).createdAt,false)}}</small></template><small v-else>暂无跟进</small></td>
        <td @click.stop>
          <button v-if="trash" class="link" :disabled="saving" @click="mutate('houses/'+h.id+'/restore','POST','房源已恢复')"><ArchiveRestore/>恢复</button>
          <div v-else class="ops">
            <button class="link" aria-label="写跟进" title="写跟进" @click="open(h,2)"><MessageSquareText :size="15"/>跟进</button>
            <button v-if="session.user?.admin||session.user?.id===h.creatorId" class="icon remove" aria-label="删除房源" title="移入回收站" @click="open(h,-1)"><Trash2 :size="15"/></button>
          </div>
        </td>
      </tr></tbody></table>
    <div v-if="!result&&!failed" class="empty">正在加载…</div>
    <div v-if="result&&!total&&!failed" class="empty">
      <HousePlus :size="38"/>
      <h3>{{trash?'回收站暂无匹配的房源':searching?'没有符合条件的房源':'还没有房源'}}</h3>
      <button v-if="!trash&&!searching" class="primary" @click="open(blank())"><Plus/>录入第一套房</button>
      <button v-else-if="searching" @click="reset">清除筛选</button>
    </div>
    </div>
    <footer class="pagination between" v-if="total"><span>共 {{total}} 套<select v-model="size" aria-label="每页显示"><option v-for="s in [10,20,50]" :value="s" :key="s">{{s}} 条 / 页</option></select></span>
      <div class="row"><button aria-label="上一页" :disabled="page<=1" @click="load(page-1)"><ChevronLeft/></button>
        <template v-for="(n,i) in numbers" :key="n"><span v-if="i&&n>numbers[i-1]+1">…</span><button :class="{chosen:page===n}" @click="load(n)">{{n}}</button></template>
        <button aria-label="下一页" :disabled="page>=pages" @click="load(page+1)"><ChevronRight/></button>
      </div>
    </footer>
  </section>
  <PhotoViewer v-if="preview" :photos="preview.photos" :name="address(preview)" manage
    :start="Math.max(0,preview.photos.findIndex(p=>p.cover))" @close="preview=undefined" @manage="managePhotos"/>
  <Details v-if="edit&&directory" :house="edit" :initial="initial" @close="edit=undefined" :directory="directory" :next-code="result?.nextCode" @changed="load(edit?.id?page:1)"/>
  <Modal v-if="deleting" title="删除房源" @close="deleting=undefined">
    <div class="dialog-title"><Trash2/><h2>移入回收站</h2><button class="icon" @click="deleting=undefined"><X/></button></div>
    <div class="form-stack"><strong>{{deleting.code}} · {{address(deleting)}}</strong><p>这套房源和关联的 {{deleting.photos.length}} 张照片、{{deleting.follows.length}} 条跟进将从房源列表移除。管理员可在回收站恢复。</p><span v-if="notice" class="error">{{notice}}</span></div>
    <div class="dialog-actions"><button @click="deleting=undefined">取消</button><button class="danger" :disabled="saving" @click="mutate('houses/'+deleting.id,'DELETE','已移入回收站')">确认删除</button></div>
  </Modal>
</template>
