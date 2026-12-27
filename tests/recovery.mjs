// Cross-module recovery drill on a brand new demo instance, never the running service.
import assert from 'node:assert/strict'
import {spawn,execFileSync} from 'node:child_process'
import {mkdtempSync,openSync,readdirSync,readFileSync,writeFileSync} from 'node:fs'
import {once} from 'node:events'
import {setTimeout as delay} from 'node:timers/promises'
import {resolve} from 'node:path'
import { randomPort } from './test-port.mjs'
import {request} from '../../zpbLicense/e2e/node_modules/playwright-core/index.mjs'

process.chdir(resolve(import.meta.dirname,'..'))
const work=mkdtempSync('.tools/recovery-')
const log=openSync(work+'/log.txt','a')
const port = await randomPort()
const origin='http://127.0.0.1:'+port
const java=process.argv.includes('--x86')?'release/HouseServer-x86/runtime/bin/java.exe':'.tools/runtime/bin/java.exe'
let proc,exited
async function start(){
  proc=spawn(java,['-Dhouse.stdio=true','-Dserver.port='+port,
    '-Dhouse.dir='+work,'-jar','.demo/demo.jar'],{windowsHide:true,stdio:['pipe',log,log]})
  exited=once(proc,'exit')
  for(let i=0;i<100&&!proc.exitCode;i++){
    let session
    try{session=await (await fetch(origin+'/api/session')).json()}catch{await delay(200);continue}
    assert.equal(session.local,true)
    assert.equal(session.demo,true)
    assert.equal(session.lan,null)
    return session
  }
  throw new Error('启动失败，见 '+work+'/log.txt')
}
async function stop(){
  if(proc&&proc.exitCode==null)proc.stdin.end('STOP\n')
  await exited
}
const admin=await request.newContext({baseURL:origin+'/api/'})
const staff=await request.newContext({baseURL:origin+'/api/'})
async function call(client,path,data,status=200,method=data?'POST':'GET'){
  const headers={}
  if(method!=='GET')headers['X-CSRF-TOKEN']=(await (await client.get('session')).json()).csrf
  const r=await client.fetch(path,{method,headers,...(data?.multipart?data:{data})})
  if(r.status()!==status)throw new Error(path+' '+r.status()+' '+(await r.text()).slice(0,180))
  if(/image\/|application\/zip/.test(r.headers()['content-type']||''))return r.body()
  return (await r.text())?r.json():null
}
const get=(...args)=>call(admin,...args)
const login=()=>get('login',{phone:'18000000001',password:'House2027'})
async function settled(){
  for(let i=0;i<150;i++){
    const status=await get('backups')
    if(!status.busy){assert.ok(!status.error,status.error);return status}
    await delay(100)
  }
  throw new Error('备份超时')
}
try{
  const id=(await start()).instanceId
  execFileSync(process.execPath,['demo/initialize.mjs',origin])
  await login()
  await call(staff,'login',{phone:'18000000002',password:'Temp2027'})
  await call(staff,'password',{oldPassword:'Temp2027',newPassword:'Verify1234'})
  await call(staff,'backups',undefined,403)
  await call(staff,'excel/template',undefined,403)
  const house=await get('houses',{district:'雁塔区',community:'验收楼盘',building:'1',unit:'1',room:'0101',address:'示例路88号',floor:1,
    area:98.68,bedrooms:3,owners:[{name:'林女士',phone:'18000000001'}]})
  const file=readdirSync('demo/photos')[0]
  await get('houses/1/photos',{multipart:{category:'室内图',file:{
    name:file,mimeType:'image/jpeg',buffer:readFileSync('demo/photos/'+file)}}})
  const original=await get('photos/1')
  const today=(await get('leases')).today
  await get('houses/1/follows',{method:'微信',subject:'房东沟通',content:'资料已核对',nextDate:today})
  const follow=(await get('houses/tasks')).items[0]
  assert.equal(follow.nextDate,today)
  const date=n=>new Date(Date.parse(today)+n*86400000).toISOString().slice(0,10)
  const form={houseId:1,houseVersion:house.version,tenant:'演示租户',phone:'18000000006',start:date(-7),
    end:date(20),rent:2600,deposit:2600,cycle:1,notes:'整租'}
  let deal=await call(staff,'leases',form)
  assert.ok(deal.lease.expiring&&deal.lease.balance.overdue>0)
  await get('leases',form,409)
  await get('houses/1',null,409,'DELETE')
  const payment=(kind,amount)=>({version:deal.lease.version,kind,amount,paidOn:today,note:'线下收款'})
  const rent=payment('租金',123.45)
  deal=await call(staff,'leases/1/payments',rent)
  await get('leases/1/payments',rent,409)
  assert.equal(deal.lease.received,12345)
  deal=await call(staff,'leases/1/payments',payment('押金',2600))
  const reason={version:deal.lease.version,reason:'验收撤销'}
  await call(staff,'leases/1/payments/1/void',reason,403)
  assert.ok((await get('houses/1/history')).items.some(x=>x.changes.some(d=>d.to==='在租')))
  assert.equal((await get('leases')).counts['已欠租'],1)
  // Wait for the automatic snapshot before testing manual operations on the same queue.
  for(let n=0;n<100;n++){
    if((await settled()).items.some(x=>x.kind==='auto'))break
    await delay(100)
  }
  assert.ok((await settled()).items.some(x=>x.kind==='auto'))
  await get('backups',{})
  const saved=(await settled()).items.find(x=>x.kind==='manual')
  assert.ok(saved?.archive)
  const archive=await get('backups/'+saved.id+'/download.zip')
  const localZips=()=>readdirSync(work+'/backups').filter(name=>name.endsWith('.zip')).sort()
  assert.deepEqual(archive,readFileSync(work+'/backups/'+saved.id+'.zip'))
  await get('follows/'+follow.id+'/done',{})
  await get('leases/1/payments/1/void',reason)
  assert.equal((await get('leases/1')).lease.received,0)
  await get('photos/1',null,200,'DELETE')
  await get('photos/1',undefined,404)
  const prepare=async(snapshotId)=>{
    await get('backups/'+snapshotId+'/restore',{})
    assert.equal((await settled()).pending,snapshotId)
  }
  await prepare(saved.id)
  await get('houses/1/follows',{method:'微信',subject:'房东沟通',content:'等待恢复期间禁止写入'},409)
  await get('backups/pending',null,200,'DELETE')
  assert.ok(!(await settled()).pending)
  const imported=await get('backups/import',archive)
  assert.deepEqual(localZips(),[saved.id+'.zip',imported.importedId+'.zip'].sort())
  assert.notEqual(imported.importedId,saved.id)
  assert.ok(imported.items.some(item=>item.id===imported.importedId && item.kind==='import'))
  assert.equal((await get('leases/1')).lease.received,0)
  assert.equal((await get('houses/tasks')).counts.pending,0)
  await prepare(imported.importedId)
  await stop()
  // Simulate damaged photo bytes only in this disposable test directory, after a verified backup.
  for(const file of readdirSync(work+'/photos'))writeFileSync(work+'/photos/'+file,'damage')
  const recovered=await start()
  assert.equal(recovered.instanceId,id)
  assert.equal(recovered.status,'ACTIVE')
  await get('houses/1',undefined,401)
  await login()
  const current=await get('houses/1')
  assert.equal(current.follows[0].content,'资料已核对')
  assert.equal((await get('houses/tasks')).items[0].id,follow.id)
  assert.equal(current.status,'在租')
  assert.equal(current.unit,'1')
  assert.equal(current.address,'示例路88号')
  assert.equal(current.floor,1)
  assert.deepEqual(await get('photos/1'),original)
  assert.equal((await get('leases/1')).lease.received,12345)
  assert.equal((await get('leases/1')).lease.held,260000)
  const final=(await settled()).items
  assert.equal(localZips().length,2)
  assert.ok(final.some(x=>x.kind==='safety' && x.archive))
  assert.ok(final.some(x=>x.id===imported.importedId))
  assert.ok(!(await settled()).pending)
  console.log('PASS ZIP export, import, isolated restart, tasks, full database + photo recovery, permissions, no double posting, safety copy, licence & instance retained')
}finally{
  await admin.dispose()
  await staff.dispose()
  await stop()
}
