import { once } from 'node:events'
import { createServer } from 'node:net'

// 部分 Windows 电脑的临时端口落在 6665–6669 等浏览器拒绝访问的范围内。
// 同时避开正式服务和本机演示使用的固定端口。
const excluded = new Set([2049, 3659, 4045, 5060, 5061, 6000, 6566, 6665, 6666, 6667, 6668, 6669, 6697, 9280, 10080, 19280])

export async function randomPort() {
  for (let attempt = 0; attempt < 32; attempt++) {
    const listener = createServer().listen(0, '127.0.0.1')
    await once(listener, 'listening')
    const { port } = listener.address()
    await new Promise(resolve => listener.close(resolve))
    if (port >= 1024 && !excluded.has(port)) return port
  }
  throw new Error('没有可用于本机浏览器测试的空闲端口')
}
