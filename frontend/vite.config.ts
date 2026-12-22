import { existsSync, readFileSync } from 'node:fs'
import http from 'node:http'
import type { IncomingMessage } from 'node:http'
import { fileURLToPath, URL } from 'node:url'

import vue from '@vitejs/plugin-vue'
import { defineConfig, type Plugin, type ProxyOptions } from 'vite'

// 不复用 keep-alive 连接，避免后端关闭空闲连接后代理拿到失效 socket 返回 502
const proxyAgent = new http.Agent({ keepAlive: false })

const certFile = fileURLToPath(new URL('./certs/cert.pem', import.meta.url))
const keyFile = fileURLToPath(new URL('./certs/key.pem', import.meta.url))
const httpsConfig =
  existsSync(certFile) && existsSync(keyFile)
    ? { cert: readFileSync(certFile), key: readFileSync(keyFile) }
    : undefined

const proxy: Record<string, ProxyOptions> = {
  '/api': {
    target: 'http://127.0.0.1:8080',
    changeOrigin: true,
    agent: proxyAgent,
    configure: (proxyServer) => {
      // 浏览器通过局域网 IP / 域名访问 Vite 时，同源代理不需要后端 CORS；
      // 移除 Origin，避免局域网来源不在默认 CORS 白名单时被后端直接拒绝为 403。
      proxyServer.on('proxyReq', (proxyReq: http.ClientRequest) => {
        proxyReq.removeHeader('origin')
      })
      proxyServer.on('error', (error: Error) => {
        console.error(`[vite-proxy] ${error.message}`)
      })
    },
  },
  '/ws': {
    target: 'ws://127.0.0.1:8080',
    ws: true,
    changeOrigin: true,
    configure: (proxyServer) => {
      // 与 /api 同理：同源代理升级 WebSocket，移除 Origin 避免开发环境 CORS 校验。
      proxyServer.on('proxyReq', (proxyReq: http.ClientRequest) => {
        proxyReq.removeHeader('origin')
      })
      proxyServer.on('proxyReqWs', (proxyReq: http.ClientRequest, _req: IncomingMessage) => {
        proxyReq.removeHeader('origin')
      })
      proxyServer.on('error', (error: Error) => {
        console.error(`[vite-ws-proxy] ${error.message}`)
      })
    },
  },
}

// 延长 Node 自身空闲连接超时，避免代理/浏览器复用已被服务端关闭的连接
const devKeepAlivePlugin: Plugin = {
  name: 'smartledger-dev-keepalive',
  configureServer(server) {
    const httpServer = server.httpServer
    if (!httpServer || !('keepAliveTimeout' in httpServer)) return
    const nodeServer = httpServer as http.Server
    nodeServer.keepAliveTimeout = 600_000
    nodeServer.headersTimeout = 601_000
    nodeServer.requestTimeout = 0
  },
  configurePreviewServer(server) {
    const httpServer = server.httpServer
    if (!httpServer || !('keepAliveTimeout' in httpServer)) return
    const nodeServer = httpServer as http.Server
    nodeServer.keepAliveTimeout = 600_000
    nodeServer.headersTimeout = 601_000
    nodeServer.requestTimeout = 0
  },
}

// 开发态剥离 inline sourcemap，避免 element-plus 等预构建依赖动辄数 MB 的 sourcemap 拖慢移动端首屏
const stripDevSourcemapPlugin: Plugin = {
  name: 'strip-dev-sourcemap',
  apply: 'serve',
  enforce: 'post',
  transform(code) {
    return {
      code,
      map: { version: 3, sources: [], sourcesContent: [], names: [], mappings: '' },
    }
  },
}

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue(), stripDevSourcemapPlugin, devKeepAlivePlugin],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  // 开发态关闭 sourcemap，避免预构建依赖响应内联数 MB sourcemap 拖慢移动端首屏解析
  dev: {
    sourcemap: { js: false, css: false },
  },
  environments: {
    client: {
      dev: {
        sourcemap: { js: false, css: false },
      },
    },
  },
  server: {
    host: '0.0.0.0',
    port: 5175,
    https: httpsConfig,
    warmup: {
      clientFiles: [
        './src/main.ts',
        './src/App.vue',
        './src/views/LoginView.vue',
        './src/views/DashboardView.vue',
        './src/views/AssistantView.vue',
      ],
    },
    proxy,
  },
  preview: {
    host: '0.0.0.0',
    port: 5175,
    strictPort: true,
    https: httpsConfig,
    proxy,
  },
})
