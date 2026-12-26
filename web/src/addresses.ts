import {pinyin} from 'pinyin-pro'
import {api} from './api'

export interface District {id:number; name:string; builtin:boolean}
export interface Community extends District {districtId:number; count:number; archived:number; version:number}
export interface Directory {districts:District[]; communities:Community[]; defaultDistrictId:number}
export type Selection={id:number;name:string;district:string}
export const getDirectory=()=>api<Directory>('addresses')
export const keyOf=(value:string)=>value.normalize('NFKC').replace(/\s+/gu,'').toLowerCase()
const namesOrder=new Intl.Collator('zh-CN',{numeric:true})
export function communityOptions(directory:Directory){
  const districts=new Map(directory.districts.map(d=>[d.id,d.name]))
  const byName=new Map<string,Selection[]>()
  const items=directory.communities.slice().sort((a,b)=>
    b.count-a.count||namesOrder.compare(a.name,b.name)||a.districtId-b.districtId
  ).map(({id,name,districtId})=>{
    const item={id,name,district:districts.get(districtId)!}
    const key=keyOf(name),group=byName.get(key)
    if(group)group.push(item)
    else byName.set(key,[item])
    return item
  })
  return {items,byName}
}
const readings=new Map<string,string[]>()
export function matchesName(name:string,query:string){
  if(!query)return true
  const key=keyOf(name)
  if(key.includes(query))return true
  if(!/^[a-z0-9]+$/.test(query))return false
  let terms=readings.get(key)
  if(!terms){
    const parts=pinyin(key,{toneType:'none',type:'array'}).filter(s=>/[a-z0-9]/.test(s))
    terms=[parts.join(''),parts.map(s=>s[0]).join('')]
    if(readings.size>16000)readings.clear()
    readings.set(key,terms)
  }
  return terms.some(part=>part.includes(query))
}
