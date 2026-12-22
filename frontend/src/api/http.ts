import axios, { AxiosError, type AxiosRequestConfig } from 'axios'

import type { ApiResult } from '@/types'
import { clearAuthStorage, tokenStorage } from '@/utils/storage'

export class ApiError extends Error {
  code: number

  constructor(message: string, code: number) {
    super(message)
    this.name = 'ApiError'
    this.code = code
  }
}

const http = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL ?? '/api',
  timeout: 30000,
})

http.interceptors.request.use((config) => {
  const token = tokenStorage.get()
  if (token) {
    config.headers = config.headers ?? {}
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response.data,
  (error) => Promise.reject(error),
)

function isAuthRequest(url?: string): boolean {
  return Boolean(url && /\/auth\/(login|register)$/.test(url))
}

export function apiUrl(path: string): string {
  const base = String(import.meta.env.VITE_API_BASE_URL ?? '/api').replace(/\/+$/, '')
  return `${base}/${path.replace(/^\/+/, '')}`
}

export function handleUnauthorized(): void {
  clearAuthStorage()
  const path = `${window.location.pathname}${window.location.search}`
  if (window.location.pathname === '/login') return
  window.location.assign(`/login?redirect=${encodeURIComponent(path)}`)
}

export async function request<T>(config: AxiosRequestConfig): Promise<T> {
  try {
    const result = (await http.request(config)) as unknown as ApiResult<T>
    if (!result || typeof result !== 'object' || typeof result.code !== 'number') {
      throw new ApiError('服务器返回格式异常', 500)
    }
    if (result.code !== 0) {
      throw new ApiError(result.message || '请求失败', result.code)
    }
    return result.data
  } catch (error) {
    if (error instanceof ApiError) throw error

    if (axios.isAxiosError(error)) {
      const axiosError = error as AxiosError<ApiResult<unknown>>
      const status = axiosError.response?.status ?? -1
      const serverMessage = axiosError.response?.data?.message
      if (status === 401 && !isAuthRequest(config.url) && tokenStorage.get()) {
        handleUnauthorized()
        throw new ApiError(serverMessage || '登录已过期，请重新登录', 401)
      }
      if (serverMessage) {
        throw new ApiError(serverMessage, status)
      }
      if (status === 401) {
        throw new ApiError('用户名或密码错误', 401)
      }
      if (status === 403) {
        throw new ApiError('无权执行该操作', 403)
      }
      if (status === 404) {
        throw new ApiError('请求的资源不存在', 404)
      }
      if (axiosError.code === 'ECONNABORTED') {
        throw new ApiError('请求超时，请稍后重试', status)
      }
      if (!axiosError.response) {
        throw new ApiError('无法连接后端服务，请确认服务已启动', status)
      }
      throw new ApiError(`请求失败（${status}）`, status)
    }

    throw new ApiError('请求失败，请稍后重试', -1)
  }
}

export default http
