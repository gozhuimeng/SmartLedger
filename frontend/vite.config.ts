import http from 'node:http'
import { fileURLToPath, URL } from 'node:url'

import vue from '@vitejs/plugin-vue'
import { defineConfig, type Plugin } from 'vite'

// 不复用 keep-alive 连接，避免后端关闭空闲连接后代理拿到失效 socket 返回 502
const proxyAgent = new http.Agent({ keepAlive: false })

// 延长 Vite 自身空闲连接超时，避免浏览器侧代理复用已被 Vite 关闭的连接
const devKeepAlivePlugin: Plugin = {
  name: 'smartledger-dev-keepalive',
  configureServer(server) {
    const httpServer = server.httpServer
    if (!(httpServer instanceof http.Server)) return
    httpServer.keepAliveTimeout = 600_000
    httpServer.headersTimeout = 601_000
    httpServer.requestTimeout = 0
  },
}

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue(), devKeepAlivePlugin],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    host: '0.0.0.0',
    port: 5175,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true,
        agent: proxyAgent,
        configure: (proxy) => {
          // 浏览器通过局域网 IP / 域名访问 Vite 时，开发代理与页面同源，不需要后端 CORS；
          // 移除 Origin，避免局域网来源不在默认 CORS 白名单时被后端直接拒绝为 403。
          proxy.on('proxyReq', (proxyReq) => {
            proxyReq.removeHeader('origin')
          })
          proxy.on('error', (error) => {
            console.error(`[vite-proxy] ${error.message}`)
          })
        },
      },
      '/ws': {
        target: 'ws://127.0.0.1:8080',
        ws: true,
        changeOrigin: true,
      },
    },
  },
})
