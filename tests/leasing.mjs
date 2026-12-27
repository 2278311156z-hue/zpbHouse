// 在随机端口和临时目录运行新建的演示服务，不能连接现有实例。
import { chromium } from '../../zpbLicense/e2e/node_modules/playwright-core/index.mjs'
import assert from 'node:assert/strict'
import {spawn,execFileSync} from 'node:child_process'
import {mkdtempSync,openSync} from 'node:fs'
import {once} from 'node:events'
import {setTimeout as delay} from 'node:timers/promises'
import {resolve} from 'node:path'
import { randomPort } from './test-port.mjs'
process.chdir(resolve(import.meta.dirname,'..'))
const work=mkdtempSync('.tools/qa-lease-')
const port = await randomPort()
const origin='http://127.0.0.1:'+port
const log=openSync(work+'/service.log','a')
const proc=spawn('.tools/runtime/bin/java.exe',['-Dhouse.stdio=true','-Dserver.port='+port,
  '-Dhouse.dir='+work,'-jar',process.argv[2]||'.demo/demo.jar'],{windowsHide:true,stdio:['pipe',log,log]})
const exited=once(proc,'exit')
let browser,p
const errors=[]
const click=name=>p.getByRole('button',{name,exact:true}).last().click()
const text=v=>p.getByText(v,{exact:true}).first().waitFor()
const fill=(name,v)=>p.getByLabel(name,{exact:true}).fill(v)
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
  await click('租约与收租')
  const csrf=(await (await p.request.get(origin+'/api/session')).json()).csrf
  const response=await p.request.post(origin+'/api/houses',{headers:{'X-CSRF-TOKEN':csrf},data:{
    district:'莲湖区',community:'东金花园',building:'2',unit:'1',room:'801',floor:8,address:'长安路1号',bedrooms:2,area:80,
    rent:3200,owners:[{name:'周先生',phone:'18000000002'}]
  }})
  assert(response.ok())
  await click('收租统计')
  const report = p.getByRole('dialog',{name:'收租统计'})
  const options = () => report.getByLabel('统计年份').locator('option').evaluateAll(rows => rows.map(row => row.value))
  await report.locator('.totals').first().waitFor()
  const emptyYears = await options()
  assert.equal(emptyYears.length,1)
  await click('关闭')
  await click('新增租约')
  await p.getByPlaceholder('输入小区或门牌，选择房源').fill('东金花园-莲湖区')
  await p.locator('.choices button').first().click()
  await fill('租客姓名','测试租客')
  await fill('租客电话','18000000008')
  await fill('押金（元）','500')
  const start=await p.getByLabel('起租日').inputValue()
  const end=await p.getByLabel('到期日（含当天）').inputValue()
  const yesterday=new Date(Date.parse(start)-86400000).toISOString().slice(0,10)
  await snapshot('form')
  await click('确认签约')
  await text('租约详情')
  await p.locator('.lease-details').getByText(/东金花园-莲湖区/).first().waitFor()
  for(const [name,count] of [['东金花园-莲湖区',1],['东金花园-新城区',0]]){
    const result=await p.request.get(origin+'/api/leases',{params:{q:name}})
    assert.equal((await result.json()).items.length,count)
  }
  await snapshot('bills')
  await click('登记收款')
  await fill('本次金额（元）','200')
  await click('确认登记')
  await text('已登记')
  await click('关闭')
  await click('收租统计')
  const statistic = async (label,amount) => {
    const block = report.locator('.totals > div').filter({hasText:label})
    await block.getByText(amount,{exact:true}).waitFor()
  }
  const online = () => p.evaluate(() => window.dispatchEvent(new Event('online')))
  assert.equal(await report.getByLabel('统计年份').inputValue(),start.slice(0,4))
  assert.equal(await report.getByLabel('统计月份').inputValue(),start.slice(5,7))
  assert.equal(await report.getByRole('button',{name:/刷新/}).count(),0)
  await statistic('应收租金','¥3,200')
  await statistic('已收租金','¥200')
  await statistic('待收租金','¥3,000')
  await statistic('净入账','¥200')
  await snapshot('rent-statistics')
  const bills = (await (await p.request.get(origin+'/api/leases/1')).json()).bills
  const billed = year => {
    const sum = bills.filter(b => b.start.startsWith(year)).reduce((total,b) => total + b.due,0)
    return '¥'+(sum/100).toLocaleString('zh-CN',{maximumFractionDigits:2})
  }
  const currentYear = start.slice(0,4)
  const years = [...new Set([currentYear, ...bills.map(b => b.start.slice(0,4))])].sort()
  assert.deepEqual(emptyYears,[currentYear])
  assert.deepEqual(await options(),years)
  const anotherYear = years.find(year => year !== currentYear)
  await click('按年')
  assert.equal(await report.getByLabel('统计月份').count(),0)
  await statistic('应收租金',billed(currentYear))
  assert.deepEqual(await options(),years)
  if (anotherYear) {
    await report.getByLabel('统计年份').selectOption(anotherYear)
    await statistic('应收租金',billed(anotherYear))
    await click('本年')
  }
  await statistic('净入账','¥200')
  await p.route('**/api/leases/rent-statistics?period=all',route=>route.abort(),{times:1})
  await click('全部')
  assert.equal(await report.getByLabel('统计年份').count(),0)
  await click('重试')
  await statistic('应收租金',billed(''))
  await statistic('已收租金','¥200')
  await click('按月')
  if (anotherYear) await report.getByLabel('统计年份').selectOption(anotherYear)
  await report.getByLabel('统计月份').selectOption('12')
  await statistic('应收租金',billed((anotherYear ?? currentYear)+'-12'))
  await click('本月')
  await statistic('应收租金','¥3,200')
  const remotePayment = async (path,body) => {
    const response=await p.request.post(origin+'/api/leases/1/payments'+path,{
      headers:{'X-CSRF-TOKEN':csrf},data:body
    })
    assert.ok(response.ok())
    return response.json()
  }
  const extra = await remotePayment('',{version:2,kind:'租金',amount:100,paidOn:start,note:'异地收款'})
  await online()
  await statistic('净入账','¥300')
  await click('关闭')
  await text('已收 ¥300')
  await click('管理')
  await p.locator('.lease-details .summary').getByText('¥300',{exact:true}).waitFor()
  await remotePayment('/'+extra.payments[0].id+'/void',{version:extra.lease.version,reason:'核对作废'})
  await online()
  await p.locator('.lease-details .summary').getByText('¥200',{exact:true}).waitFor()
  await click('关闭')
  await text('已收 ¥200')
  console.log('全部、按年、按月统计与失败重试、外部收款与作废后的统计、列表和详情自动同步验证通过')
  await click('编辑')
  const edit=p.getByRole('dialog',{name:'编辑租约'})
  await edit.waitFor()
  assert.equal(await edit.getByRole('button',{name:'重新选择'}).count(),0)
  assert.equal(await edit.getByLabel('租客姓名').inputValue(),'测试租客')
  assert.equal(await edit.getByLabel('月租（元）').inputValue(),'3200')
  assert.equal(await edit.getByLabel('押金（元）').inputValue(),'500')
  await fill('租客姓名','测试租客甲')
  await fill('租客电话','18000000009')
  await fill('月租（元）','3620.25')
  await fill('押金（元）','600.52')
  await fill('起租日',yesterday)
  assert.equal(await edit.getByLabel('到期日（含当天）').inputValue(),end)
  await edit.getByLabel('收租周期').selectOption({label:'季付'})
  await fill('租约备注','租约修订')
  await snapshot('edit')
  await click('保存修改')
  await text('测试租客甲')
  await text('已收 ¥200')
  await text('¥3,620.25')
  const original=async()=>await (await p.request.get(origin+'/api/leases/1')).json()
  const ledger=await original()
  await click('续租')
  const renew=p.getByRole('dialog',{name:'续租',exact:true})
  await renew.waitFor()
  assert.equal(await renew.getByLabel('租客姓名').inputValue(),'测试租客甲')
  assert.equal(await renew.getByLabel('租客电话').inputValue(),'18000000009')
  assert.equal(await renew.getByLabel('收租周期').inputValue(),'3')
  assert.equal(await renew.getByLabel('月租（元）').inputValue(),'3620.25')
  assert.equal(await renew.getByLabel('押金（元）').inputValue(),'0')
  const tomorrow=new Date(Date.parse(end)+86400000).toISOString().slice(0,10)
  assert.equal(await renew.getByLabel('起租日').inputValue(),tomorrow)
  assert.ok(await renew.getByLabel('到期日（含当天）').inputValue()>tomorrow)
  await snapshot('renew')
  await fill('月租（元）','3800')
  await click('确认续租')
  await renew.waitFor({state:'hidden'})
  await p.locator('.lease-details .intro').getByText(/3,800/).waitFor()
  await p.getByRole('button',{name:/收付记录/}).click()
  await text('暂无收付记录')
  await click('查看原租约')
  await p.locator('.lease-details .intro').getByText(/3,620/).waitFor()
  await p.getByRole('button',{name:/收付记录/}).click()
  await text('已登记')
  assert.deepEqual((await original()).payments,ledger.payments)
  assert.deepEqual((await original()).bills,ledger.bills)
  await click('查看续租')
  await click('取消预约')
  await click('确认取消预约')
  await p.locator('.lease-details .dialog-title .badge').getByText('已结束').waitFor()
  await click('查看原租约')
  await p.locator('.lease-details .intro').getByText(/3,620/).waitFor()
  await click('续租')
  await renew.waitFor()
  await click('确认续租')
  await renew.waitFor({state:'hidden'})
  await p.locator('.lease-details .intro').getByText(new RegExp(tomorrow)).waitFor()
  await click('取消预约')
  await click('确认取消预约')
  await p.locator('.lease-details .dialog-title .badge').getByText('已结束').waitFor()
  await click('查看原租约')
  await p.locator('.lease-details .intro').getByText(new RegExp(yesterday)).waitFor()
  await p.locator('.lease-details tbody tr').first().getByText('¥10,860.75',{exact:true}).waitFor()
  await p.locator('.lease-details tbody tr').first().getByText('¥200',{exact:true}).waitFor()
  await p.getByRole('button',{name:/收付记录/}).click()
  await text('已登记')
  await click('作废')
  await fill('作废原因','核对更正')
  await click('确认作废')
  await text('已作废')
  await click('登记收款')
  await p.locator('dialog form select').selectOption({label:'押金'})
  await click('确认登记')
  await text('已登记')
  await click('编辑租约')
  assert.equal(await edit.getByLabel('租客电话').inputValue(),'18000000009')
  assert.equal(await edit.getByLabel('起租日').inputValue(),yesterday)
  assert.equal(await edit.getByLabel('月租（元）').inputValue(),'3620.25')
  assert.equal(await edit.getByLabel('收租周期').inputValue(),'3')
  assert.equal(await edit.getByLabel('租约备注').inputValue(),'租约修订')
  await fill('押金（元）','500')
  await click('保存修改')
  await edit.getByRole('alert').waitFor()
  await fill('押金（元）','600.52')
  await fill('租客电话','18000000010')
  await fill('到期日（含当天）',start)
  await click('保存修改')
  await edit.waitFor({state:'hidden'})
  await p.locator('.lease-details .intro').getByText(/18000000010/).waitFor()
  await text('已登记')
  await text('已作废')
  await click('办理退租')
  await p.locator('dialog form .hint').getByText('待退押金').waitFor()
  await snapshot('settle')
  await click('确认退租')
  await click('登记收退')
  await p.locator('dialog form select').selectOption({label:'退押金'})
  await click('确认登记')
  await text('退押金')
  await click('登记收款')
  await click('确认登记')
  await p.locator('.dialog-title .badge').getByText('已结束').waitFor()
  await click('编辑租约')
  for(const label of ['月租（元）','押金（元）','起租日','到期日（含当天）','收租周期']){
    assert(await edit.getByLabel(label).isDisabled())
  }
  await fill('租客电话','18000000011')
  await click('保存修改')
  await p.locator('.lease-details .intro').getByText(/18000000011/).waitFor()
  await click('关闭')
  const filtered = p.waitForResponse(r => {
    const url = new URL(r.url())
    return url.pathname === '/api/leases' && url.searchParams.get('q') === '测试租客'
  })
  await p.getByPlaceholder('搜索小区、门牌、租客或电话').fill('测试租客')
  const snapshotPage = await (await filtered).json()
  assert.ok(snapshotPage.revision)
  await p.locator('tbody tr').getByText('测试租客甲').first().waitFor()
  await snapshot('list')
  for(const [width,height] of [[1300,780],[1024,640],[860,520]]){
    await p.setViewportSize({width,height})
    assert(await p.evaluate(()=>document.documentElement.scrollHeight===window.innerHeight))
  }
  // Two edits from the same snapshot must never silently overwrite one another.
  const endpoint=origin+'/api/leases/1'
  const before=await (await p.request.get(endpoint)).json()
  const {version,tenant,phone,start:from,end:to,rent,deposit,cycle}=before.lease
  const update=notes=>p.request.put(endpoint,{
    headers:{'X-CSRF-TOKEN':csrf},
    data:{version,tenant,phone,start:from,end:to,rent:rent/100,deposit:deposit/100,cycle,notes}
  })
  const results=await Promise.all([update('并发修改甲'),update('并发修改乙')])
  assert.deepEqual(results.map(r=>r.status()).sort(),[200,409])
  const saved=await (await p.request.get(endpoint)).json()
  assert.equal(saved.lease.version,version+1)
  assert.equal(saved.lease.notes,results[0].ok()?'并发修改甲':'并发修改乙')
  assert.deepEqual(saved.payments,before.payments)
  // 另一台电脑修改已结租约的联系人。编辑期间不打断草稿，关窗后自动核对版本。
  const search = p.getByRole('searchbox',{name:'查询租约'})
  const counters = { revisions: 0, lists: 0 }
  p.on('request', request => {
    const url = new URL(request.url())
    if (url.pathname === '/api/houses/revision') counters.revisions++
    if (url.pathname === '/api/leases' && request.method() === 'GET') counters.lists++
  })
  const regainFocus = () => p.evaluate(() => window.dispatchEvent(new Event('focus')))
  assert.equal(await p.getByRole('button',{name:'刷新租约'}).count(),0)
  await click('新增租约')
  await fill('租客姓名','未提交的草稿')
  const remoteEdit = async (current, name) => {
    const result = await p.request.put(endpoint, {
      headers:{'X-CSRF-TOKEN':csrf},
      data:{version:current.version,tenant:name,phone,start:from,end:to,rent:rent/100,deposit:deposit/100,cycle,notes:current.notes},
    })
    assert.ok(result.ok())
    return (await result.json()).lease
  }
  const revised = await remoteEdit(saved.lease,'测试租客复核')
  const paused = {...counters}
  await regainFocus()
  await p.evaluate(() => document.dispatchEvent(new Event('visibilitychange')))
  await delay(150)
  assert.deepEqual(counters,paused)
  assert.equal(await p.getByLabel('租客姓名',{exact:true}).inputValue(),'未提交的草稿')
  await click('取消')
  await click('放弃修改')
  await text('测试租客复核')
  await remoteEdit(revised,'测试租客已确认')
  await regainFocus()
  await text('测试租客已确认')
  assert.equal(await search.inputValue(),'测试租客')
  const stable = counters.lists
  const checked = p.waitForResponse(r => r.url() === origin+'/api/houses/revision')
  await regainFocus()
  await checked
  await delay(150)
  assert.equal(counters.lists,stable)
  console.log('租约编辑暂停轮询、关窗与切回同步、保留筛选和未变化时跳过列表查询验证通过')
  assert.deepEqual(errors,[])
  console.log('租约编辑、续租建档、原约跳转、取消续租、账单重算、流水保留、收退、作废、退租结算与固定列表验证通过',work)
}catch(e){
  if(p){await snapshot('failure');console.log((await p.locator('body').innerText()).slice(-600))}
  console.error(e,errors,work)
  process.exitCode=1
}finally{
  await browser?.close()
  proc.stdin.end('STOP\n')
  await exited
}
