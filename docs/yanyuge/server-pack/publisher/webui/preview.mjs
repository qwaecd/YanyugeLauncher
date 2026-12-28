// 可选的本机预览服务。只公开演示需要的静态文件，不提供项目目录或业务接口。
import { createServer } from 'node:http'
import { readFile } from 'node:fs/promises'

const brand = 'HMCL/src/main/resources/yanyuge/'
const assets = ['lake.webp', 'yanyuge-horizontal.svg', 'yanyuge-mark.svg', 'curious-fox.svg']
const files = new Map([
  ['/', 'index.html'], ['/index.html', 'index.html'], ['/style.css', 'style.css'], ['/app.js', 'app.js'],
  ...assets.map(name => ['/' + brand + name, '../../../../../' + brand + name]),
])
const mime = {
  html: 'text/html; charset=utf-8', css: 'text/css; charset=utf-8', js: 'text/javascript; charset=utf-8',
  webp: 'image/webp', svg: 'image/svg+xml',
}

const server = createServer(async (req, res) => {
  const path = files.get(req.url)
  if (req.headers.host !== '127.0.0.1:' + server.address().port || req.method !== 'GET' || !path) {
    res.writeHead(404).end()
    return
  }
  try {
    const data = await readFile(new URL(path, import.meta.url))
    res.writeHead(200, {
      'Content-Type': mime[path.split('.').pop()],
      'Cache-Control': 'no-store',
      'Content-Security-Policy': "default-src 'self'; connect-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
    }).end(data)
  } catch {
    res.writeHead(404).end()
  }
})
server.listen(0, '127.0.0.1', () => {
  console.log('整合包发布演示  http://127.0.0.1:' + server.address().port + '/  按 Ctrl+C 退出')
})
