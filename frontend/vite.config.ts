import http from 'node:http'
import { fileURLToPath, URL } from 'node:url'

import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'

// 不复用 keep-alive 连接，避免后端关闭空闲连接后代理拿到失效 socket 返回 502
const proxyAgent = new http.Agent({ keepAlive: false })

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue()],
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
