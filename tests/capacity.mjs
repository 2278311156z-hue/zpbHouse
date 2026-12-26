// Node 22.21+, 先构建本机演示包。node tests/capacity.mjs
// 对仍提供全量列表的旧包可用 node tests/capacity.mjs --baseline
// --large 单独测 5 万套、10 个会话的关键词与混合请求。
// --photos 单独测 10 人并发上传本地演示照片、查看缩略图和展示图。
// --candidate 测 .tools/capacity.jar 演示构建，不接受服务器地址、端口或数据目录参数。
import assert from 'node:assert/strict'
import {execFileSync, spawn} from 'node:child_process'
import {once} from 'node:events'
import {closeSync, mkdtempSync, openSync, readdirSync, readFileSync, rmSync, statSync} from 'node:fs'
import {createServer} from 'node:net'
import {basename, dirname, resolve} from 'node:path'
import {DatabaseSync} from 'node:sqlite'
import {setTimeout as delay} from 'node:timers/promises'

process.chdir(resolve(import.meta.dirname, '..'))
const mode = process.argv[2] ?? ''
const baseline = mode === '--baseline'
const large = mode === '--large'
const photos = mode === '--photos'
const scenarios = new Map([
  ['', {counts:[1000,10000], loads:[1,10,20]}],
  ['--candidate', {counts:[1000,10000], loads:[1,10,20]}],
  ['--baseline', {counts:[1000], loads:[1]}],
  ['--large', {counts:[50000], loads:[10]}],
  ['--photos', {counts:[10], loads:[10]}]
])
assert.ok(scenarios.has(mode) && process.argv.length <= 3, '仅支持 --baseline、--candidate、--large、--photos 或无参数')
const {counts, loads} = scenarios.get(mode)
const tools = resolve('.tools')
const jar = resolve(mode === '--candidate' ? '.tools/capacity.jar' : '.demo/demo.jar')
const phone = i => String(18000000100 + i)
const employees = Math.max(...loads)

async function randomPort() {
  while (true) {
    const listener = createServer().listen(0, '127.0.0.1')
    await once(listener, 'listening')
    const {port} = listener.address()
    await new Promise(done => listener.close(done))
    if (port !== 9280 && port !== 19280) return port
  }
}

async function withDemo(work, initial, run) {
  const port = await randomPort()
  const origin = 'http://127.0.0.1:' + port
  const log = openSync(resolve(work, 'demo.log'), 'a')
  const proc = spawn(resolve(tools, 'runtime/bin/java.exe'), [
    '-Xmx384m', '-Dhouse.stdio=true', '-Dserver.address=127.0.0.1',
    '-Dserver.port=' + port, '-Dhouse.dir=' + work, '-jar', jar
  ], {windowsHide:true, stdio:['pipe',log,log]})
  closeSync(log)
  const exited = once(proc, 'exit')
  try {
    let state
    for (let i = 0; i < 160 && proc.exitCode === null; i++) {
      try {
        const r = await fetch(origin + '/api/session', {redirect:'error', signal:AbortSignal.timeout(2000)})
        state = await r.json()
        break
      } catch { await delay(250) }
    }
    assert.ok(state?.demo && state.local && state.lan == null && state.setup === initial, '临时演示服务启动或校验失败')
    assert.equal(readFileSync(resolve(work, 'edition.txt'), 'utf8').trim(), 'demo')
    await run(origin)
  } finally {
    if (proc.exitCode === null) proc.stdin.end('STOP\n')
    await exited
  }
}

// 停服时填充原始业务表，重新启动后由服务自身补齐查询索引。
function seed(file, count) {
  const db = new DatabaseSync(file)
  try {
    db.exec('BEGIN IMMEDIATE')
    assert.equal(db.prepare('SELECT count(*) n FROM houses').get().n, 0)
    const user = db.prepare(`INSERT INTO users(name,phone,password_hash,admin,created_at)
      SELECT ?,?,password_hash,0,created_at FROM users WHERE admin=1 LIMIT 1`)
    const ids = Array.from({length:employees}, (_, i) => user.run('测试员工' + i, phone(i)).lastInsertRowid)
    const house = db.prepare('INSERT INTO houses(address_key,payload,creator_id,created_at,updated_at) VALUES(?,?,?,?,?)')
    const photo = db.prepare(`INSERT INTO house_photos(house_id,storage_key,category,position,cover,uploader_id)
      VALUES(?,?,?,?,?,?)`)
    const note = db.prepare(`INSERT INTO house_follows(house_id,author_id,created_at,method,subject,content,next_date)
      VALUES(?,?,?,'电话','房东沟通',?,'')`)
    const start = Date.now() - count * 60000
    for (let i = 0; i < count; i++) {
      const district = '测试区' + (i % 5), community = '春风苑' + (i % 100)
      const building = String(1 + Math.floor(i / 1000)), unit = '1', room = String(101 + Math.floor(i / 100) % 10)
      const payload = {
        district, community, building, unit, room, address:'测试路' + i + '号',
        orientation:'南北', decoration:'简装', elevator:'电梯', year:'2020', facilities:'冰箱、洗衣机、空调',
        keys:'门店', availableDate:'', notes:'仅作测试，提前一天联系看房', payment:'押一付三', tags:'采光好',
        status:['空置','在租','待入住','维修中'][i % 4], area:58 + i % 89, rent:1200 + (i * 19) % 3300,
        bedrooms:1 + i % 3, living:1, bathrooms:1, kitchens:1, balconies:1, floor:1, totalFloors:20,
        owners:[{name:'测试房东' + i, phone:String(18000100000 + i), wechat:'', notes:'工作日联系'}]
      }
      const actor = ids[i % employees], time = start + i * 60000
      const key = JSON.stringify([district,community,building,unit,room])
      const id = house.run(key, JSON.stringify(payload), actor, time, time + 3000).lastInsertRowid
      if (!photos) {
        for (let j = 0; j < 4; j++) photo.run(id, 'mock-' + id + '-' + j, j ? '室内图' : '户型图', j, j ? 0 : 1, actor)
      }
      for (let j = 1; j <= 3; j++) note.run(id, actor, time + 1000*j, '第' + j + '次电话确认房源资料及可入住日期。')
    }
    db.exec('COMMIT')
  } finally { db.close() }
}

// 各员工拥有独立的登录会话。耗时截止至响应体读取完毕，不含校验与 JSON 解析。
async function login(origin, index) {
  const headers = {Origin:origin}
  async function request(path, body) {
    const multipart = body instanceof FormData
    const start = performance.now()
    const r = await fetch(origin + '/api/' + path, {
      method:body ? 'POST' : 'GET', redirect:'error', signal:AbortSignal.timeout(multipart ? 30000 : 15000),
      headers:body && !multipart ? {...headers, 'Content-Type':'application/json'} : headers,
      body:multipart ? body : JSON.stringify(body)
    })
    const bytes = Buffer.from(await r.arrayBuffer())
    const ms = performance.now() - start
    if (!r.ok) throw new Error('HTTP ' + r.status)
    if (path.startsWith('photos/')) {
      assert.equal(r.headers.get('Content-Type'), 'image/jpeg')
      assert.equal(bytes.readUInt16BE(), 0xffd8)
      assert.equal(bytes.readUInt16BE(bytes.length-2), 0xffd9)
      return {ms, size:bytes.length}
    }
    for (const value of r.headers.getSetCookie()) {
      if (value.startsWith('ZPB_HOUSE=')) headers.Cookie = value.split(';',1)[0]
    }
    const data = bytes.length ? JSON.parse(bytes) : null
    if (path === 'session') headers['X-CSRF-TOKEN'] = data.csrf
    return {ms, size:bytes.length, data}
  }
  await request('session')
  await request('login', {phone:phone(index), password:'House2027'})
  const {data} = await request('session')
  assert.ok(data.status === 'ACTIVE' && data.user?.phone === phone(index) && !data.user.admin)
  return request
}

function summarize(label, samples, count, concurrency) {
  const ok = samples.filter(s => !s.error).sort((a,b) => a.ms - b.ms)
  const percentile = p => ok.length ? +ok[Math.ceil(ok.length*p) - 1].ms.toFixed(1) : null
  const errors = samples.length - ok.length
  console.log(JSON.stringify({
    count, concurrency, label, requests:samples.length, errors, errorPct:+(100*errors/samples.length).toFixed(2),
    p50ms:percentile(.5), p95ms:percentile(.95),
    meanBytes:ok.length ? Math.round(ok.reduce((sum,s) => sum + s.size, 0) / ok.length) : null,
    throttled429:photos ? samples.filter(s => s.error === 'HTTP 429').length : undefined,
    failure:samples.find(s => s.error)?.error
  }))
  if (errors) process.exitCode = 1
}

async function measurePhotos(sessions) {
  const images = readdirSync('demo/photos').filter(name => /\.jpg$/i.test(name)).sort()
    .map(name => new Blob([readFileSync(resolve('demo/photos',name))], {type:'image/jpeg'}))
  assert.ok(images.length >= employees)
  async function waves(label, n, operation) {
    const samples = []
    for (let i = 0; i < n; i += employees) {
      await Promise.all(sessions.slice(0, n-i).map(async (client,j) => {
        try { samples.push(await operation(client, i+j, j)) }
        catch (e) { samples.push({error:e.code || e.message}) }
      }))
      await delay(80)
    }
    summarize(label, samples, employees, employees)
    return samples.filter(s => !s.error)
  }
  let inputBytes = 0
  const uploaded = await waves('upload', employees*5, (client,i,j) => {
    const body = new FormData()
    const image = images[i % images.length]
    inputBytes += image.size
    body.append('file', image, 'demo.jpg')
    return client('houses/' + (j+1) + '/photos', body)
  })
  const ids = []
  for (let i = 0; i < employees; i++) {
    const {data} = await sessions[i]('houses/' + (i+1))
    ids.push(...data.photos.map(p => p.id))
  }
  assert.equal(new Set(ids).size, uploaded.length)
  assert.ok(ids.length)
  const reads = {}
  for (const label of ['thumb','display']) {
    const samples = await waves(label, ids.length, (client,i) =>
      client('photos/' + ids[i] + (label === 'thumb' ? '?thumb=true' : '')))
    reads[label] = samples.reduce((sum,s) => sum + s.size, 0)
  }
  const sizes = images.map(image => image.size)
  console.log(JSON.stringify({images:images.length, minInput:Math.min(...sizes), maxInput:Math.max(...sizes), inputBytes}))
  return {images:uploaded.length, reads}
}

function checkPhotos(db, work, result) {
  const files = readdirSync(resolve(work, 'photos'))
  const sizes = {thumb:0, display:0}
  assert.equal(db.prepare('SELECT count(*) n FROM house_photos').get().n, result.images)
  assert.equal(files.length, 2 * result.images)
  for (const name of files) {
    sizes[name.endsWith('-thumb.jpg') ? 'thumb' : 'display'] += statSync(resolve(work, 'photos',name)).size
  }
  console.log(JSON.stringify({uploaded:result.images, storedBytes:sizes, totalBytes:sizes.thumb + sizes.display}))
  assert.deepEqual(sizes, result.reads)
}

async function measure(origin, count) {
  const sessions = []
  for (let i = 0; i < employees; i++) sessions.push(await login(origin, i))
  if (photos) return measurePhotos(sessions)
  let writes = 0
  const page = 'houses/page?size=10&page='
  const pageNumber = i => i * 137 % (count / 10) + 1
  const reads = {
    page:i => page + pageNumber(i),
    filter:i => page + '1&district=测试区' + (i % 5) + '&status=在租&price=2500-4000&sort=rent',
    search:i => page + '1&q=春风苑' + (i % 10)
  }
  async function one(client, type, i) {
    if (type === 'follow') {
      const result = await client('houses/' + (1 + i % count) + '/follows', {
        method:'电话', subject:'房东沟通', content:'并发核实看房时间 ' + i
      })
      writes++
      return result
    }
    const result = await client(type === 'full' ? 'houses' : reads[type](i))
    const {data} = result
    if (type === 'full') assert.equal(data.length, count)
    else {
      assert.equal(data.items.length, Math.min(10, data.total))
      assert.ok(data.total > 0 && data.items.every(item => item.code))
      if (type === 'page') {
        assert.equal(data.total, count)
        assert.equal(data.page, pageNumber(i))
      }
      if (type === 'filter') assert.ok(data.items.every(row => row.status === '在租' &&
        row.district === '测试区' + (i % 5) && row.rent >= 2500 && row.rent < 4000))
      if (type === 'search') assert.ok(data.items.every(row => row.community.includes('春风苑' + (i % 10))))
    }
    return result
  }
  for (const type of baseline ? ['full'] : Object.keys(reads)) await one(sessions[0], type, 0)
  for (const concurrency of loads) {
    const labels = concurrency === 1 ? [baseline ? 'full' : 'page']
      : large ? ['search','mixed'] : ['page','filter','search','mixed','follow']
    for (const label of labels) {
      const samples = []
      const rounds = label === 'mixed' ? 10 : 5
      for (let round = 0; round < rounds; round++) {
        await Promise.all(sessions.slice(0,concurrency).map(async (client, j) => {
          const i = round*concurrency + j
          const type = label === 'mixed' ? ['page','filter','page','search','follow'][(round+j)%5] : label
          try {
            const {ms,size} = await one(client, type, i)
            samples.push({ms,size,type})
          } catch (e) {
            samples.push({type,error:e.code || e.message})
          }
        }))
        await delay(80)
      }
      summarize(label, samples, count, concurrency)
      if (label === 'mixed') {
        for (const write of [false,true]) summarize(write ? 'mixed.write' : 'mixed.read',
          samples.filter(s => (s.type === 'follow') === write), count, concurrency)
      }
    }
  }
  return writes
}

for (const count of counts) {
  const work = mkdtempSync(resolve(tools, 'capacity-'))
  const file = resolve(work, 'house.db')
  try {
    await withDemo(work, true, origin => execFileSync(process.execPath, ['demo/initialize.mjs',origin], {windowsHide:true}))
    seed(file, count)
    let result
    await withDemo(work, false, async origin => { result = await measure(origin, count) })
    const db = new DatabaseSync(file, {readOnly:true})
    try {
      if (photos) {
        checkPhotos(db, work, result)
        continue
      }
      assert.equal(db.prepare('SELECT count(*) n FROM house_follows').get().n, count*3 + result)
      assert.equal(db.prepare('SELECT count(*) n FROM house_photos').get().n, count*4)
      console.log(JSON.stringify({count, committedWrites:result, dbBytes:statSync(file).size}))
    } finally { db.close() }
  } finally {
    assert.ok(dirname(work) === tools && /^capacity-[a-zA-Z0-9]{6}$/.test(basename(work)))
    rmSync(work, {recursive:true, maxRetries:3})
  }
}
