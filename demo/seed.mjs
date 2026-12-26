import {readFile} from 'node:fs/promises'
import {join} from 'node:path'

const base=process.argv[2]
if(base!=='http://127.0.0.1:19280')throw Error('只允许向本机演示服务写入数据')
const photos=["1600210492486-724fe5c67fb0","1600607687939-ce8a6c25118c","1522708323590-d24dbb6b0267","1600566753086-00f18fb6b3ea","1600047509807-ba8f99d2cdde","1493809842364-78817add7ffb","1502672260266-1c1ef2d93688","1505693416388-ac5ce068fe85","1616486338812-3dadae4b4ace","1586023492125-27b2c045efd7","1560448204-e02f11c3d0e2","1600585154340-be6161a56a0c","1554995207-c18c203602cb","1511818966892-d7d671e672a2","1616486029423-aaa4789e8c9a","1560448204-603b3fc33ddc"]
const rows=[
  ['曲江公馆','雁塔区','3','1202','在租',3,118,4200,'刘女士','房东确认客厅空调已保养。'],
  ['锦业时代','高新区','8','606','空置',1,51,1900,'张先生','周六上午方便看房，提前半小时联系。'],
  ['龙湖香醍','灞桥区','6','2101','待入住',2,93,2600,'王女士','已复核钥匙数量，周五交接。'],
  ['万科城','长安区','5','1804','维修中',2,87.5,2200,'赵先生','厨房水龙头渗水，已联系师傅。'],
  ['白桦林居','未央区','9','902','在租',3,125.5,3600,'吴女士','已核实登记信息。'],
  ['逸翠园','高新区','7','302','空置',2,96,3200,'郑先生','房东补发了室内照片。'],
  ['绿地世纪城','雁塔区','1','2005','在租',1,48.6,1800,'冯女士','卧室窗帘下周更换。'],
  ['湖城大境','雁塔区','6','903','待入住',4,153,5800,'钱女士','已经安排保洁，入住前复查。'],
  ['御锦城','灞桥区','8','1502','空置',2,86,2100,'马先生','约定明天下午更新照片。'],
  ['金地翔悦天下','雁塔区','2','1101','在租',2,89.8,2800,'孙女士','回访确认热水器运行正常。'],
  ['融创天朗珑府','高新区','5','1002','维修中',3,128,3900,'李女士','木地板已修复，待上门验收。'],
  ['中海曲江碧林湾','雁塔区','3','602','在租',3,115.2,3600,'何先生','补充了房东的微信联系方式。'],
  ['华润二十四城','未央区','9','1603','待入住',2,91.5,2700,'周女士','已确认周末交接钥匙。'],
  ['万科金域华府','未央区','7','1201','在租',3,108,3300,'陈先生','已和房东核实家电清单。'],
  ['青禾苑','雁塔区','2','801','空置',2,86,2400,'林女士','房东确认本周可看房，提前联系。']
]
let cookie='',csrf=''
async function call(path,body){
  const headers={Origin:base,Cookie:cookie,'X-CSRF-TOKEN':csrf}
  const form=body instanceof FormData
  if(body&&!form)headers['Content-Type']='application/json'
  const res=await fetch(base+'/api/'+path,{method:body?'POST':'GET',headers,body:form?body:JSON.stringify(body),redirect:'error'})
  for(const v of res.headers.getSetCookie())if(v.startsWith('ZPB_HOUSE='))cookie=v.split(';')[0]
  const text=await res.text()
  if(!res.ok)throw Error(path+' / '+text.slice(0,170))
  return text?JSON.parse(text):null
}
const state=await call('session')
if(!state.demo||!state.local||state.status!=='ACTIVE')throw Error('需要已激活的演示环境')
csrf=state.csrf
await call('login',{phone:'18000000001',password:'House2027'})
const me=await call('session')
csrf=me.csrf
try{
  const existing=await call('houses')
  for(const [i,[community,district,building,room,status,bedrooms,area,rent,name,content]] of rows.entries()){
    if(existing.some(h=>h.community===community))continue
    const h=await call('houses',{district,community,building,room,status,bedrooms,area,rent,
      unit:i===14?'无单元':String(i%2+1),address:'示例路'+(i+1)+'号',living:bedrooms>=3?2:1,bathrooms:bedrooms>=3?2:1,kitchens:1,balconies:1,
      floor:Math.floor(Number(room)/100),totalFloors:Math.max(Math.floor(Number(room)/100),[26,32,18,24][i%4]),elevator:'电梯',orientation:['南','东南','南北'][i%3],year:String(2013+i%10),
      decoration:i%4===1?'简装':'精装',payment:i%2?'押一付三':'押一付一',facilities:'空调、冰箱、洗衣机、热水器',tags:'整租 采光好',keys:'提前电话预约',
      owners:[{name,phone:'1300000'+String(5027+i*157).padStart(4,'0')}],notes:'南向采光，周边生活配套齐全。此房源为演示数据。'})
    const imgs=i===14?[0,7,2]:[i+1,(i+6)%15]
    for(const n of imgs){
      const form=new FormData()
      form.append('file',new Blob([await readFile(join(import.meta.dirname,'photos',photos[n]+'.jpg'))],{type:'image/jpeg'}),'room.jpg')
      form.append('category',[11,13].includes(n)?'其他':'室内图')
      await call('houses/'+h.id+'/photos',form)
    }
    const next=i%3===0||i===14
    const date=new Date(Date.now()+(i===14?0:i%4-1)*86400000+28800000)
    await call('houses/'+h.id+'/follows',{method:i%2?'微信':'电话',subject:status==='维修中'?'房屋维护':'房东沟通',content,
      nextDate:next?date.toISOString().slice(0,10):'',assigneeId:next?me.user.id:null})
  }
  console.log('示例房源数量', (await call('houses')).length)
}finally{await call('logout',{})}
