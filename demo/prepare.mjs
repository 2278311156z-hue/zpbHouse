// 仅在开发机上构建本机演示；部署包只需 main.pub.pem，禁止包含 .demo 目录。
import {createPrivateKey, createPublicKey, generateKeyPairSync} from 'node:crypto'
import {existsSync, lstatSync, mkdirSync, readFileSync, writeFileSync} from 'node:fs'
import {join, resolve} from 'node:path'
import {fileURLToPath} from 'node:url'

const demo = resolve(import.meta.dirname, '..', '.demo')
const keys = join(demo, 'keys')
const secretFile = join(keys, 'house-demo-only.pk8.pem')
const publicFile = join(keys, 'main.pub.pem')

function directory(path, create) {
  if (create && !existsSync(path)) mkdirSync(path, {mode: 0o700})
  if (!lstatSync(path).isDirectory()) throw new Error('演示密钥必须保存在本地独立目录')
}

export function readDemoKey() {
  directory(demo, false)
  directory(keys, false)
  if (![secretFile, publicFile].every(file => lstatSync(file).isFile())) {
    throw new Error('仅能使用演示目录下的密钥文件')
  }
  const key = createPrivateKey(readFileSync(secretFile))
  if (key.asymmetricKeyType !== 'rsa' || key.asymmetricKeyDetails.modulusLength !== 3072 ||
      !createPublicKey(key).equals(createPublicKey(readFileSync(publicFile)))) {
    throw new Error('演示密钥对不匹配，请恢复原演示密钥，现有文件未更改')
  }
  return key
}

function prepare() {
  directory(demo, true)
  directory(keys, true)
  if (existsSync(secretFile) || existsSync(publicFile)) {
    readDemoKey()
    console.log('已复用本机演示公钥。')
    return
  }
  const pair = generateKeyPairSync('rsa', {
    modulusLength: 3072,
    privateKeyEncoding: {type:'pkcs8', format:'pem'},
    publicKeyEncoding: {type:'spki', format:'pem'}
  })
  writeFileSync(secretFile, pair.privateKey, {flag:'wx', mode:0o600})
  writeFileSync(publicFile, pair.publicKey, {flag:'wx', mode:0o600})
  readDemoKey()
  console.log('已在 .demo/keys 中生成独立的本机演示密钥对。')
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    prepare()
  } catch (error) {
    console.error('演示初始化失败，未覆盖已有密钥。', error.message)
    process.exitCode = 1
  }
}
