import {reactive, ref} from 'vue'

export type User = {id:number; name:string; phone:string; admin:boolean; mustChange:boolean; enabled:boolean}
export type Person = Pick<User, 'id' | 'name'>
export type Session = {clientBuild:number; clientForce:boolean; lan:string|null; user:User|null; setup:boolean; demo:boolean; local:boolean; status:string; csrf:string}
export interface Photo {id:number;category:string;cover:boolean;uploaderId:number}
export interface Follow {
  id:number; authorId:number; authorName:string; createdAt:number; method:string; subject:string; content:string;
}
export const newOwner = () => ({name:'',phone:'',wechat:'',notes:''})
export const statuses = ['空置','在租','待入住','维修中']
export const blank = () => ({
  id:0, version:0, code:'', creatorId:0, creatorName:'', createdAt:0, updatedAt:0,
  district:'', community:'', sharedName:false, building:'', unit:'', room:'', address:'', orientation:'', decoration:'',
  elevator:'', year:'', facilities:'', keys:'', availableDate:'', notes:'', status:'空置', payment:'', tags:'',
  area:0, rent:0, bedrooms:2, living:1, bathrooms:1, kitchens:1, balconies:1,
  floor:0, totalFloors:0, owners:[newOwner()], photos:[] as Photo[], follows:[] as Follow[]
})
export type House = ReturnType<typeof blank>
export const session = reactive<Session>({clientBuild:0,clientForce:false,lan:null,user:null,setup:false,demo:false,local:false,status:'',csrf:''})
export const desktop=window as Window & {qijuClientBuild?:number;qijuRemember?:boolean;qijuFleet?:boolean;qijuManageClients?:boolean;chrome?:{webview?:EventTarget & {postMessage(data:unknown):void}}}
export const clientDownload='/client/download.zip'
export const clientManagerRequested=ref(Boolean(desktop.qijuManageClients))
export interface HousePage {
  items:House[]; total:number; counts:Record<string,number>; page:number; revision:string; nextCode:string
}
export interface HouseOptions {
  districts:string[]; communities:string[]; orientations:string[]; decorations:string[]
}
export const banner = ref('')
export const alertText = ref('')
let timer = 0
export function toast(text:string){
  banner.value=text
  clearTimeout(timer)
  timer=window.setTimeout(()=>banner.value='',2700)
}
export function explain(e:unknown){return e instanceof Error ? e.message : '操作失败，请重试'}
const passwordMinimum=6
export const passwordHint=`至少 ${passwordMinimum} 个字符`
// 字符串迭代按 Unicode 码点计数，原生 minlength 会按 UTF-16 代码单元计数。
export function passwordError(value:string){return [...value].length<passwordMinimum?'密码'+passwordHint:''}
export async function api<T=void>(path:string,method='GET',body?:unknown):Promise<T>{
  const csrf=session.csrf
  const headers:Record<string,string>={}
  if(method!=='GET') headers['X-CSRF-TOKEN']=session.csrf
  const form=body instanceof FormData
  if(body && !form) headers['Content-Type']='application/json'
  const url='/api/'+path
  let response:Response
  try {
    response=await fetch(url,{method,headers,body:form?body:JSON.stringify(body),cache:'no-store',signal:AbortSignal.timeout(30000)})
  } catch {
    throw new Error('无法连接房管服务器，请检查内网连接后刷新核对保存结果。')
  }
  const text=await response.text()
  let data
  try {data=text ? JSON.parse(text) : null}
  catch {throw new Error('服务器没有返回有效结果，请确认连接地址。')}
  if(!response.ok){
    if(response.status===401 && session.user && csrf===session.csrf){
      session.user=null
      void loadSession().catch(()=>{})
    }
    if(csrf===session.csrf && data?.code==='LICENSE_REQUIRED') session.status=data.status||'INVALID'
    throw new Error(data?.message || '操作失败，请刷新后重试')
  }
  return data as T
}
export async function loadSession(){
  const data=await api<Session>('session')
  if(!data?.csrf) throw new Error('服务未就绪，请重试。')
  Object.assign(session,data)
}
export function dateText(ms:number,withTime=true){
  if(!ms) return '—'
  const date=new Date(ms+8*3600000).toISOString()
  return date.slice(0,10)+(withTime?' '+date.slice(11,16):'')
}
export const communityLabel=(name:string,district:string,shared:boolean)=>shared&&district?name+'-'+district:name
export const address=(h:House)=>[communityLabel(h.community,h.district,h.sharedName), h.building&&(/^\d+[A-Za-z]?$/.test(h.building)?h.building+'栋':h.building),h.unit&&(/^\d+$/.test(h.unit)?h.unit+'单元':h.unit),h.room].filter(Boolean).join(' ')
export const formatMoney=(n:number)=>Number(n).toLocaleString('zh-CN',{maximumFractionDigits:2})
export const cover=(h:House)=>h.photos.find(p=>p.cover)??h.photos[0]
export const photoUrl=(p:Photo,small=false)=>'/api/photos/'+p.id+(small?'?thumb=true':'')
export const recent=(h:House)=>h.follows[0]
