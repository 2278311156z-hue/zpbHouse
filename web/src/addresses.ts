import {pinyin} from 'pinyin-pro'
import {api} from './api'

export interface District {id:number; name:string; builtin:boolean}
export interface Community extends District {districtId:number; count:number; archived:number; version:number}
export interface Directory {districts:District[]; communities:Community[]; defaultDistrictId:number}
export type Selection={id:number;name:string;district:string}
export const getDirectory=()=>api<Directory>('addresses')
export const keyOf=(value:string)=>value.normalize('NFKC').replace(/\s+/gu,'').toLowerCase()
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
