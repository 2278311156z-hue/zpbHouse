// 在随机端口和临时目录运行新建的演示服务，不能连接现有实例。
import { chromium } from '../../zpbLicense/e2e/node_modules/playwright-core/index.mjs'
import assert from 'node:assert/strict'
import {spawn,execFileSync} from 'node:child_process'
import {mkdtempSync,openSync,readdirSync,readFileSync} from 'node:fs'
import {once} from 'node:events'
import {setTimeout as delay} from 'node:timers/promises'
import {resolve} from 'node:path'
import {createServer} from 'node:net'
process.chdir(resolve(import.meta.dirname,'..'))
const work=mkdtempSync('.tools/qa-gallery-')
const listener=createServer()
listener.listen(0,'127.0.0.1')
await once(listener,'listening')
const port=listener.address().port
listener.close()
const origin='http://127.0.0.1:'+port
const log=openSync(work+'/service.log','a')
const proc=spawn('.tools/runtime/bin/java.exe',['-Dhouse.stdio=true','-Dserver.port='+port,
  '-Dhouse.dir='+work,'-jar',process.argv[2]||'.demo/demo.jar'],{windowsHide:true,stdio:['pipe',log,log]})
const exited=once(proc,'exit')
let browser,p
const errors=[]
const click=name=>p.getByRole('button',{name,exact:true}).last().click()
const text=v=>p.getByText(v,{exact:true}).first().waitFor()
const snapshot=name=>p.screenshot({path:work+'/'+name+'.png'})
try{
  let state
  for(let i=0;i<80;i++){
    try{state=await (await fetch(origin+'/api/session')).json();break}
    catch{await delay(200)}
  }
  assert(state?.demo&&state.setup&&state.local)
  execFileSync(process.execPath,['demo/initialize.mjs',origin])
  browser=await chromium.launch({channel:'msedge',headless:true})
  p=await browser.newPage({viewport:{width:1300,height:780},locale:'zh-CN'})
  p.on('pageerror',e=>errors.push(String(e)))
  p.setDefaultTimeout(5000)
  await p.goto(origin)
  await p.getByPlaceholder('请输入 11 位手机号').fill('18000000001')
  await p.getByPlaceholder('请输入密码').fill('House2027')
  await click('登 录')
  await text('还没有房源')
  const csrf=(await (await p.request.get(origin+'/api/session')).json()).csrf
  const result=await p.request.post(origin+'/api/houses',{headers:{'X-CSRF-TOKEN':csrf},data:{
    district:'雁塔区',community:'图集花园',address:'示例路12号',building:'3',unit:'1',room:'602',floor:6,totalFloors:10,
    bedrooms:2,area:95,rent:2500,owners:[{name:'周先生',phone:'18000000002'}]
  }})
  assert(result.ok())
  await click('刷新')
  const thumb=p.locator('.houses .thumb')
  await thumb.click()
  await p.locator('.add-photo').waitFor()
  const files=readdirSync('demo/photos').filter(v=>v.endsWith('.jpg')).map(v=>'demo/photos/'+v)
  await p.locator('.album input[type=file]').setInputFiles(files.slice(0,2))
  await text('已上传 2 张图片')
  const tile=p.locator('.photo-view').first()
  assert.equal(await tile.locator('img').getAttribute('draggable'),'false')
  const drag=async path=>p.evaluateHandle(encoded=>{
    const data=new DataTransfer()
    if(encoded){
      const binary=Uint8Array.from(atob(encoded),c=>c.charCodeAt(0))
      data.items.add(new File([binary],'image.jpg',{type:'image/jpeg'}))
    }else data.setData('text/uri-list','https://example.invalid/not-a-file')
    return data
  },path?readFileSync(path).toString('base64'):'')
  const link=await drag()
  await tile.dispatchEvent('dragover',{dataTransfer:link})
  assert.equal(await p.locator('.dragging').count(),0)
  const dataTransfer=await drag(files[2])
  const active=p.locator('.add-photo.dragging')
  await tile.dispatchEvent('dragover',{dataTransfer})
  await active.waitFor()
  assert.equal(await p.locator('.album.dragging').count(),0)
  await tile.dispatchEvent('dragleave',{dataTransfer})
  await active.waitFor({state:'detached',timeout:500})
  await tile.dispatchEvent('dragover',{dataTransfer})
  await active.waitFor()
  await active.waitFor({state:'detached',timeout:1800})
  await click('设为封面')
  await text('封面已更新')
  await snapshot('album')
  await tile.click()
  const photo=p.locator('.viewer img')
  await photo.waitFor()
  const first=await photo.getAttribute('src')
  assert.match(first,/^\/api\/photos\/\d+$/)
  await p.keyboard.press('ArrowRight')
  await p.locator('.viewer footer').filter({hasText:'2 / 2'}).waitFor()
  const second=await photo.getAttribute('src')
  assert.notEqual(first,second)
  await click('放大图片')
  assert(await p.locator('.stage.zoomed').evaluate(el=>el.scrollWidth>el.clientWidth||el.scrollHeight>el.clientHeight))
  await p.keyboard.press('ArrowLeft')
  await p.locator('.viewer footer').filter({hasText:'1 / 2'}).waitFor()
  assert.equal(await photo.getAttribute('src'),first)
  assert.equal(await p.locator('.stage.zoomed').count(),0)
  await p.keyboard.press('Escape')
  await photo.waitFor({state:'detached'})
  await p.locator('.seg button').filter({hasText:'户型图'}).click()
  await p.locator('.add-photo').dispatchEvent('drop',{dataTransfer})
  await text('已上传 1 张图片')
  await click('关闭')
  await thumb.locator('span').filter({hasText:'3'}).waitFor()
  await thumb.click()
  await p.locator('.viewer').waitFor()
  assert.equal(await photo.getAttribute('src'),second,'list opens cover')
  await photo.evaluate(el=>el.decode())
  await snapshot('viewer')
  await click('下一张')
  await p.locator('.viewer footer').filter({hasText:'户型图'}).waitFor()
  await click('管理照片')
  await tile.waitFor()
  await p.getByTitle('删除图片').first().click()
  await click('取消')
  assert.equal(await p.locator('.photo').count(),2)
  await p.getByTitle('删除图片').first().click()
  await click('确认移除')
  await text('图片已移除')
  assert.equal(await p.locator('.photo').count(),1)
  await click('关闭')
  assert.deepEqual(errors,[])
  console.log('拖动取消、文件拖入、封面大图、键盘切换、缩放及照片管理通过',work)
}catch(e){
  if(p){await snapshot('failure');console.log((await p.locator('body').innerText()).slice(-600))}
  console.error(e,errors,work)
  process.exitCode=1
}finally{
  await browser?.close()
  proc.stdin.end('STOP\n')
  await exited
}
