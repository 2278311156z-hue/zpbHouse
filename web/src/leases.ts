import {communityLabel,formatMoney} from './api'

// 接口读取的金额单位是分，录入时保留用户输入的元数值。
export const money=(n:number)=>'¥'+formatMoney(n/100)
export const periods:Record<number,string>={1:'月付',3:'季付',6:'半年付',12:'年付'}
export interface Lease {
  previousId:number; renewalId:number; finished:boolean
  id:number; version:number; district:string; community:string; sharedName:boolean; building:string; unit:string; room:string
  tenant:string; phone:string; start:string; end:string; rent:number; deposit:number; cycle:number
  notes:string; author:string; createdAt:number; checkedOut:string|null; closer:string|null; closingNote:string|null
  received:number; held:number; depositDue:number; refund:number; state:string; expiring:boolean
  balance:{total:number; due:number; overdue:number; nextDate:string; nextAmount:number}
}
export interface Entry {
  id:number; category:string; delta:number; paidOn:string; note:string; operator:string; createdAt:number
  voidedBy:string|null; voidedAt:number; reason:string|null
}
export interface Detail {
  lease:Lease; bills:{start:string; end:string; due:number; paid:number}[]; payments:Entry[]; today:string
}
export const location=(l:Lease)=>[communityLabel(l.community,l.district,l.sharedName), /^\d+[a-z]?$/i.test(l.building)?l.building+'栋':l.building,
  /^\d+$/.test(l.unit)?l.unit+'单元':l.unit,l.room].filter(Boolean).join(' ')
export const renewable=(l:Lease)=>!l.checkedOut&&!l.renewalId&&l.end<'9999-12-31'
export const badge=(l:Lease)=>l.state==='已续租'?'sky':l.state==='已结束'?'grey':l.state==='待入住'?'sky':l.state==='在租'&&!l.expiring?'green':'orange'
