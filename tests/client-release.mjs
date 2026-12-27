// Optional arguments: earlier signed HouseClient.zip, then a newer signed upgrade package.
import assert from 'node:assert/strict'
import {createHash} from 'node:crypto'
import {execFileSync,spawn} from 'node:child_process'
import {once} from 'node:events'
import {closeSync,existsSync,mkdtempSync,openSync,readFileSync,readdirSync} from 'node:fs'
import { randomPort } from './test-port.mjs'
import {resolve} from 'node:path'
import {setTimeout as delay} from 'node:timers/promises'
import {request,chromium} from '../../zpbLicense/e2e/node_modules/playwright-core/index.mjs'

const old=process.argv[2]&&resolve(process.argv[2])
const file=process.argv[3]?resolve(process.argv[3]):resolve(import.meta.dirname,'../desktop/dist/HouseClient.zip')
process.chdir(resolve(import.meta.dirname,'..'))
const work=mkdtempSync('.tools/qa-client-')
const signed=readFileSync(file)
let installer
// Read the version from the package itself. Only the disposable negative fixtures are rewritten.
const build=Number(execFileSync('python',['-X','utf8','-c',`
from zipfile import ZipFile, ZIP_DEFLATED
import sys
def version(z):
    return int(z.read('manifest.txt').splitlines()[1])
with ZipFile(sys.argv[1]) as src:
    assert 'manifest.sig' in src.namelist()
    print(version(src))
    if len(sys.argv)>3:
        with ZipFile(sys.argv[3]) as old:
            assert version(old)<version(src), 'Expected an earlier signed release'
    for kind in ('unsigned','changed'):
        with ZipFile(sys.argv[2]+'/'+kind+'.zip','w',ZIP_DEFLATED) as out:
            for name in src.namelist():
                if name=='manifest.sig' and kind=='unsigned':
                    continue
                data=src.read(name)
                if name=='HouseClient.exe' and kind=='changed':
                    data+=b'changed program'
                out.writestr(name,data)
`,file,work,...(old?[old]:[])],{encoding:'utf8',windowsHide:true}))
assert.match(String(build),/^\d{14}$/)

const log=openSync(work+'/service.log','a')
const port = await randomPort()
const origin='http://127.0.0.1:'+port
let proc,exited
async function start(){
  proc=spawn('.tools/runtime/bin/java.exe',['-Dhouse.stdio=true','-Dserver.port='+port,
    '-Dhouse.dir='+work,'-Dhouse.client.bundle='+work+'/missing.zip','-jar','.demo/demo.jar'],
    {windowsHide:true,stdio:['pipe',log,log]})
  exited=once(proc,'exit')
  for(let i=0;i<100&&proc.exitCode===null;i++){
    let info
    try{info=await (await fetch(origin+'/api/session',{signal:AbortSignal.timeout(1500)})).json()}
    catch{await delay(200);continue}
    assert.ok(info.demo&&info.local&&info.lan===null)
    return info
  }
  throw new Error('临时服务启动失败，见 '+work+'/service.log')
}
async function stop(){
  if(proc&&proc.exitCode===null)proc.stdin.end('STOP\n')
  await exited
}
const admin=await request.newContext({baseURL:origin+'/api/'})
const staff=await request.newContext({baseURL:origin+'/api/'})
const anonymous=await request.newContext({baseURL:origin+'/api/'})
async function session(client){
  return (await client.get('session')).json()
}
async function post(client,path,body,status=200,csrf=true){
  const headers={Origin:origin,...body.headers}
  if(csrf)headers['X-CSRF-TOKEN']=(await session(client)).csrf
  const res=await client.post(path,{...body,headers})
  assert.equal(res.status(),status,path+' '+(await res.text()).slice(0,180))
  return res.json()
}
const publish=(client,buffer,status,csrf,force)=>post(client,'client-release',{
  multipart:{file:{name:'HouseClient.zip',mimeType:'application/zip',buffer},...(force===undefined?{}:{force:String(force)})}
},status,csrf)
const policy=(client,force,status=200,version=build,csrf=true)=>
  post(client,'client-release/mode',{data:{build:version,force}},status,csrf)
const heartbeat=(device,status=200,csrf=true)=>
  post(anonymous,'client-release/heartbeat',{data:device},status,csrf)
const pc={id:'a'.repeat(32),name:'TEST-PC',build:build-1,state:'idle'}
const updated={id:'b'.repeat(32),name:'OFFICE-PC',build,state:'updated'}
const closed={id:'c'.repeat(32),name:'RENT-PC',build:build-1,state:'closed'}
async function inventory(client=admin,status=200){
  const res=await client.get('client-release/devices')
  assert.equal(res.status(),status)
  return res.json()
}
async function assertPolicy(expectedBuild,force){
  const current=await session(anonymous)
  assert.equal(current.clientBuild,expectedBuild)
  assert.equal(current.clientForce,force)
  const panel=await inventory()
  assert.equal(panel.build,expectedBuild)
  assert.equal(panel.force,force)
  return panel.devices
}
async function checkReport(device,force,expectedState=device.state){
  const start=Date.now()
  assert.deepEqual(await heartbeat(device),{build,force})
  const rows=(await inventory()).devices.filter(row=>row.id===device.id)
  assert.equal(rows.length,1,'one record per device')
  const [row]=rows
  assert.equal(row.ip,'127.0.0.1')
  assert.equal(row.name,device.name)
  assert.equal(row.online,device.state!=='closed')
  assert.equal(row.legacy,false)
  assert.equal(row.state,expectedState)
  assert.equal(row.build,device.build)
  assert.ok(row.lastSeen>=start-1000&&row.lastSeen<=Date.now()+1000)
  return row
}

function verifyInstaller(data) {
  execFileSync('python',['-X','utf8','-c',`
from zipfile import ZipFile
from io import BytesIO
import sys
with ZipFile(sys.argv[1]) as src, ZipFile(BytesIO(sys.stdin.buffer.read())) as out:
    names=set(src.namelist())-{'manifest.sig','manifest.txt'}
    assert len(out.infolist())==len(names)==6
    for name in names:
        renamed='栖居房屋管理系统.exe' if name=='HouseClient.exe' else name
        assert out.read(renamed)==src.read(name), name
    assert out.getinfo('栖居房屋管理系统.exe').flag_bits & 0x800, 'UTF-8 filename required'
`,file],{input:data,windowsHide:true})
}

async function publicDownloads(available){
  // No browser context, authentication or cookies.
  const page=await fetch(origin+'/client',{redirect:'error'})
  const archive=await fetch(origin+'/client/HouseClient.zip',{redirect:'error'})
  const download=await fetch(origin+'/client/download.zip',{redirect:'error'})
  assert.equal(page.status,available?200:404,'GET /client')
  assert.equal(archive.status,available?200:404,'GET /client/HouseClient.zip')
  assert.equal(download.status,available?200:404,'GET /client/download.zip')
  if(!available)return
  assert.match(page.headers.get('content-type'),/^text\/html/)
  const html=await page.text()
  assert.ok(html.includes('/client/download.zip')&&html.includes(String(build)))
  assert.ok(html.includes('栖居房屋管理系统.exe')&&!html.includes('HouseClient'))
  assert.match(download.headers.get('content-type'),/^application\/zip/)
  const attachment=download.headers.get('content-disposition')
  assert.match(attachment,/^attachment;.*filename\*=UTF-8''/i)
  assert.equal(decodeURIComponent(attachment.split("''").at(-1)),'栖居房屋管理系统.zip')
  const bytes=Buffer.from(await download.arrayBuffer())
  verifyInstaller(bytes)
  if(installer)assert.ok(bytes.equals(installer),'restart or rejected upload changed the download')
  installer=bytes
  const checksum=createHash('sha256').update(bytes).digest('hex').toUpperCase()
  assert.ok(html.toUpperCase().includes(checksum))
  assert.match(archive.headers.get('content-type'),/^application\/zip/)
  assert.match(archive.headers.get('content-disposition'),/attachment;.*HouseClient\.zip/)
  assert.ok(signed.equals(Buffer.from(await archive.arrayBuffer())))
}
async function exercisePilot(){
  const marker={'X-Qiju-Pilot':'1'}
  const candidates=['d','e','f'].map(letter=>({
    id:letter.repeat(32),name:'PILOT-'+letter,build:10000000000000,state:'idle',
  }))
  const clients=await Promise.all(candidates.map(()=>request.newContext({baseURL:origin+'/api/'})))
  const report=index=>post(clients[index],'client-release/heartbeat',{data:candidates[index],headers:marker})
  const zip=async(client,headers=marker,url='/client/HouseClient.zip')=>(await client.get(url,{headers})).body()
  const pilot=(client,buffer,targets,status=200)=>post(client,'client-release/pilot',{
    multipart:{file:{name:'HouseClient.zip',mimeType:'application/zip',buffer},targets,force:'true'}
  },status)
  const change=(action,data,status=200)=>post(admin,'client-release/pilot/'+action,{data},status)
  const initial=readFileSync(old)
  const first=candidates[0].id
  try{
    for(const index of clients.keys())await report(index)
    await pilot(staff,initial,first,403)
    await pilot(admin,initial,'',400)
    await pilot(admin,initial,pc.id,400)
    await pilot(admin,initial,'9'.repeat(32),400)
    await pilot(admin,readFileSync(work+'/changed.zip'),first,400)
    const previous=await pilot(admin,initial,first)
    await assertPolicy(0,false)
    await publicDownloads(false)
    assert.deepEqual(await report(0),{build:previous,force:true})
    assert.deepEqual(await report(1),{build:0,force:false})
    const firstPlan=(await inventory()).pilot
    await change('promote',{revision:firstPlan.revision},400)
    const global={build:previous,force:false}
    assert.deepEqual(await change('promote',{revision:firstPlan.revision,force:false}),global)
    const originalDownload=await zip(anonymous,{},'/client/download.zip')
    assert.equal(await pilot(admin,signed,[first,candidates[1].id].join(',')),build)
    await publish(admin,signed,409,true,true)
    const plan=(await inventory()).pilot
    assert.deepEqual(plan.targets,[first,candidates[1].id])
    await change('cancel',{revision:firstPlan.revision},409)
    await change('promote',{revision:firstPlan.revision,force:true},409)
    async function verifyIsolation(){
      await assertPolicy(previous,false)
      assert.deepEqual((await inventory()).pilot,plan)
      // 旧客户端即便报告的是试点设备 ID，也只取全员版本。
      assert.deepEqual(await heartbeat(candidates[0]),global)
      for(const index of [0,1]){
        assert.deepEqual(await report(index),{build,force:true})
        assert.ok((await zip(clients[index])).equals(signed))
        assert.ok((await zip(clients[index],{})).equals(initial))
        assert.ok((await zip(clients[index],marker,'/client/download.zip')).equals(originalDownload))
      }
      assert.deepEqual(await report(2),global)
      assert.ok((await zip(clients[2])).equals(initial))
      assert.ok((await zip(admin)).equals(initial))
      assert.ok((await zip(anonymous)).equals(initial))
    }
    await verifyIsolation()
    await stop()
    await start()
    await post(admin,'login',{data:{phone:'18000000001',password:'House2027'}})
    await verifyIsolation()
    assert.deepEqual(await change('cancel',{revision:plan.revision}),global)
    assert.ok((await zip(clients[0])).equals(initial))
    assert.deepEqual(await report(0),global)
    console.log('PASS pilot promotion, explicit mode, cancellation, restart, legacy and same-IP device isolation')
  }finally{
    await Promise.all(clients.map(client=>client.dispose()))
  }
}
async function exerciseClientUi(){
  const browser=await chromium.launch({channel:'msedge',headless:true})
  try{
    const page=await browser.newPage({viewport:{width:1320,height:860},locale:'zh-CN'})
    page.setDefaultTimeout(6000)
    await page.goto(origin)
    await page.getByRole('link',{name:'下载客户端'}).waitFor()
    const previous=(await session(admin)).clientBuild
    await page.addInitScript(current=>{
      window.qijuClientBuild=current
      window.qijuFleet=true
      window.chrome.webview=Object.assign(new EventTarget(),{postMessage:data=>{window.lastMessage=data}})
    },previous)
    await page.reload()
    const requestManager=()=>page.evaluate(()=>{
      window.chrome.webview.dispatchEvent(new MessageEvent('message',{data:{kind:'house:manage-clients'}}))
    })
    const panel=page.getByRole('dialog',{name:'客户端版本管理'})
    const closePanel=async()=>{
      await panel.waitFor()
      await panel.getByRole('button',{name:'关闭',exact:true}).click()
      await panel.waitFor({state:'hidden'})
    }
    await page.getByText('使用本机演示账号进入').waitFor()
    await requestManager()
    await page.getByText('使用本机演示账号进入').click()
    await closePanel()
    // Reopen on the active license tab without resetting the authorization draft.
    const code=page.getByPlaceholder('在这里粘贴授权码')
    await code.fill('unsaved-license')
    await requestManager()
    await panel.waitFor()
    await requestManager()
    assert.equal(await panel.count(),1)
    await closePanel()
    assert.equal(await code.inputValue(),'unsaved-license')
    await code.clear()
    // Repeated launches should bring the current form forward rather than discard it.
    await page.getByRole('button',{name:'用户管理'}).click()
    await page.getByRole('button',{name:'添加用户'}).click()
    const form=page.getByRole('dialog',{name:'用户信息'})
    const draft=form.getByPlaceholder('输入真实姓名')
    await draft.fill('保留草稿')
    await requestManager()
    assert.equal(await draft.inputValue(),'保留草稿')
    assert.equal(await panel.count(),0)
    await form.getByRole('button',{name:'取消'}).click()
    await form.waitFor({state:'hidden'})
    await requestManager()
    await closePanel()
    console.log('PASS manager activation at login, in place, on another tab and with an unsaved dialog')
    await page.locator('.account').click()
    await page.getByText('检查客户端更新').waitFor()
    await page.locator('.account').click()
    await page.getByLabel('选择客户端包').setInputFiles(file)
    const publication=page.getByRole('dialog',{name:'发布客户端'})
    await publication.getByRole('radio',{name:'指定电脑试点'}).check()
    const sendPilot=publication.getByRole('button',{name:'确认试点发布'})
    assert.ok(await sendPilot.isDisabled())
    await publication.getByRole('checkbox',{name:/PILOT-d/}).check()
    await publication.getByRole('radio',{name:'强制更新',exact:true}).check()
    await sendPilot.click()
    await panel.getByRole('button',{name:'转为全员发布'}).click()
    const promotion=page.getByRole('dialog',{name:'转为全员发布'})
    assert.equal(await promotion.getByRole('checkbox').isChecked(),false)
    await promotion.getByRole('button',{name:'取消'}).click()
    await panel.getByRole('button',{name:'取消试点'}).click()
    await page.getByRole('button',{name:'确认取消试点'}).click()
    await panel.getByRole('button',{name:'发布新版'}).waitFor()
    await closePanel()
    await assertPolicy(previous,false)
    await page.getByLabel('选择客户端包').setInputFiles(file)
    assert.ok(await publication.getByRole('radio',{name:'普通更新',exact:true}).isChecked())
    await publication.getByRole('radio',{name:'强制更新',exact:true}).check()
    await publication.getByText(/60\s*秒/).first().waitFor()
    await page.screenshot({path:work+'/force.png'})
    const done=page.waitForResponse(r=>r.url()===origin+'/api/client-release')
    await publication.getByRole('button',{name:'确认发布'}).click()
    assert.equal((await done).status(),200)
    await assertPolicy(build,true)
    await checkReport({...pc,state:'countdown'},true)
    await checkReport(updated,true)
    await checkReport(closed,true)
    await page.locator('.account.can-update').waitFor()
    await page.screenshot({path:work+'/publish.png'})
    await page.getByRole('button',{name:'客户端版本管理'}).click()
    const table=panel.getByRole('table',{name:'客户端版本列表'})
    for(const device of [pc,updated,closed]){
      const row=table.getByRole('row').filter({hasText:device.name})
      await row.waitFor()
      const content=await row.innerText()
      assert.ok(content.includes(String(device.build)))
      assert.ok(content.includes(device===closed?'离线':'在线'))
    }
    await page.screenshot({path:work+'/fleet.png'})
    // Publishing is also available from the dashboard; every new file defaults back to normal.
    await panel.getByLabel('选择客户端包').setInputFiles(file)
    assert.ok(await publication.getByRole('radio',{name:'普通更新',exact:true}).isChecked())
    await publication.getByRole('button',{name:'取消'}).click()
    await publication.waitFor({state:'hidden'})
    await panel.waitFor()
    await assertPolicy(build,true)
    // A new report must replace, not append to, the visible row while this dialog is open.
    await checkReport({...pc,state:'failed'},true)
    await table.getByRole('row').filter({hasText:pc.name}).getByText(/失败/).first().waitFor({timeout:11000})
    await panel.getByRole('button',{name:'切换为普通更新'}).click()
    const switched=page.waitForResponse(r=>r.url()===origin+'/api/client-release/mode')
    await page.getByRole('dialog',{name:'更改更新方式'}).getByRole('button',{name:'确认切换'}).click()
    assert.equal((await switched).status(),200)
    await assertPolicy(build,false)
    await panel.getByRole('button',{name:'切换为强制更新'}).waitFor()
    await page.keyboard.press('Escape')
    await panel.waitFor({state:'hidden'})
    await page.locator('.account').click()
    await page.getByRole('button',{name:/更新客户端/}).click()
    assert.equal(await page.evaluate(()=>window.lastMessage),'house:update-client')
    await page.goto(origin+'/client')
    await page.getByRole('heading',{name:'下载员工客户端'}).waitFor()
    await page.screenshot({path:work+'/download.png'})
    const download=page.waitForEvent('download')
    await page.getByRole('link',{name:'下载栖居房屋管理系统'}).click()
    const artifact=await download
    assert.equal(artifact.suggestedFilename(),'栖居房屋管理系统.zip')
    verifyInstaller(readFileSync(await artifact.path()))
    console.log('PASS forced publication, live device panel, switching to normal, manual update and download')
  }finally{await browser.close()}
}
try{
  const fresh=await start()
  assert.ok(fresh.setup)
  assert.equal(fresh.clientBuild,0)
  assert.equal(fresh.clientForce,false)
  await publicDownloads(false)
  execFileSync(process.execPath,['demo/initialize.mjs',origin],{windowsHide:true})
  await inventory(anonymous,401)
  await policy(anonymous,true,401)
  assert.equal((await heartbeat(pc,403,false)).code,'CSRF_INVALID')
  for(const change of [{id:'short'},{state:'unknown'},{build:123}]){
    await heartbeat({...pc,...change},400)
  }
  const legacy={...pc,id:'',name:'',legacy:true}
  assert.deepEqual(await heartbeat(legacy),{build:0,force:false})
  await publish(admin,signed,401)
  await post(staff,'login',{data:{phone:'18000000002',password:'Temp2027'}})
  assert.equal((await session(staff)).user.mustChange,false)
  await publish(staff,signed,403)
  await inventory(staff,403)
  await policy(staff,true,403)
  await post(admin,'login',{data:{phone:'18000000001',password:'House2027'}})
  assert.equal((await inventory()).devices.filter(row=>row.legacy).length,1)
  assert.deepEqual(await heartbeat(pc),{build:0,force:false})
  await heartbeat(legacy)
  assert.deepEqual((await inventory()).devices.map(row=>row.id),[pc.id],'native report supersedes the same-IP legacy client')
  assert.equal((await publish(admin,signed,403,false)).code,'CSRF_INVALID')
  await publish(admin,Buffer.alloc(0),400)
  await publish(admin,Buffer.from('not a zip'),400)
  await publish(admin,readFileSync(work+'/unsigned.zip'),400)
  await publish(admin,readFileSync(work+'/changed.zip'),400)
  assert.equal((await session(admin)).clientBuild,0)
  assert.ok(!existsSync(work+'/client-release/HouseClient.zip'))
  await publicDownloads(false)
  if(old){
    await exercisePilot()
    await exerciseClientUi()
  }else{
    // A single-package CI run can still test a forced upload and the reversible mode setting.
    assert.equal(await publish(admin,signed,200,true,true),build)
    await assertPolicy(build,true)
    assert.deepEqual(await policy(admin,false),{build,force:false})
    await checkReport(closed,false)
  }
  await assertPolicy(build,false)
  await checkReport(pc,false)
  assert.equal((await policy(admin,true,403,build,false)).code,'CSRF_INVALID')
  await policy(admin,true,409,build-1)
  await assertPolicy(build,false)
  assert.deepEqual(await policy(admin,true),{build,force:true})
  await assertPolicy(build,true)
  assert.equal((await session(staff)).clientBuild,build)
  assert.equal((await session(staff)).clientForce,true)
  await publicDownloads(true)
  await publish(admin,signed,409,true,false)
  if(old)await publish(admin,readFileSync(old),409)
  await publish(admin,installer,400)
  await publish(admin,readFileSync(work+'/changed.zip'),400)
  await publicDownloads(true)
  await assertPolicy(build,true)
  assert.deepEqual(readdirSync(work+'/client-release'),['HouseClient.force.zip'])
  assert.ok(signed.equals(readFileSync(work+'/client-release/HouseClient.force.zip')))
  for(const state of ['countdown','downloading','failed','downloading','installing','restarting']){
    await checkReport({...pc,state},true)
  }
  const upgraded=await checkReport({...pc,state:'updated',build},true)
  await heartbeat({...pc,state:'closed'})
  assert.deepEqual((await inventory()).devices.find(row=>row.id===pc.id),upgraded,'ignore stale shutdown from the old build')
  await stop()
  const restored=await start()
  assert.equal(restored.instanceId,fresh.instanceId)
  assert.equal(restored.clientBuild,build)
  assert.equal(restored.clientForce,true)
  await publicDownloads(true)
  await post(admin,'login',{data:{phone:'18000000001',password:'House2027'}})
  const history=await assertPolicy(build,true)
  const offline=history.find(row=>row.id===pc.id)
  assert.ok(offline&&!offline.online,'restart must not falsely report the device as online')
  assert.equal(offline.build,upgraded.build)
  assert.equal(offline.lastSeen,upgraded.lastSeen)
  assert.equal(history.find(row=>row.id===closed.id)?.online,false)
  await checkReport({...pc,build},true,'idle') // same build reconnecting after a server restart
  if(old&&process.argv.includes('--native')){
    execFileSync('powershell.exe',['-NoProfile','-ExecutionPolicy','Bypass','-File','desktop/tests/Test-Fleet.ps1'],{
      env:{...process.env,QIJU_DISPOSABLE_QA_PORT:String(port),QIJU_QA_BUILD:String(build)},windowsHide:true,stdio:'inherit',timeout:110000
    })
    const device=(await inventory()).devices.find(d=>d.id!==pc.id&&d.name===process.env.COMPUTERNAME)
    assert.ok(device?.online&&device.build===build&&device.state==='updated','expected native restart report')
  }
  await checkReport({...pc,build,state:'closed'},true)
  console.log('PASS forced/normal policies, lifecycle, retry, offline, signed release, public download, permissions, CSRF, invalid/unsigned packages, duplicate'+
    (old?' and older version':' version')+', persistence after restart',work)
}finally{
  await anonymous.dispose()
  await admin.dispose()
  await staff.dispose()
  await stop()
  closeSync(log)
}
