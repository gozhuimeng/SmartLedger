import { ApiError, apiUrl, handleUnauthorized, request } from './http'
import { tokenStorage } from '@/utils/storage'
import type {
  AiChatRequest,
  AiChatResponse,
  AiDraftUpdate,
  AiHistoryPage,
  AiProgressEvent,
  ApiResult,
  AuthResponse,
  Bill,
  BillInput,
  BillPage,
  Category,
  CategoryInput,
  CategoryStat,
  ChatHistoryMessage,
  StatsOverview,
  TrendItem,
  TxType,
  UserProfile,
} from '@/types'

export const authApi = {
  login(username: string, password: string): Promise<AuthResponse> {
    return request<AuthResponse>({
      url: '/auth/login',
      method: 'POST',
      data: { username, password },
    })
  },

  register(payload: { username: string; password: string; nickname: string }): Promise<AuthResponse> {
    return request<AuthResponse>({
      url: '/auth/register',
      method: 'POST',
      data: payload,
    })
  },

  me(): Promise<UserProfile> {
    return request<UserProfile>({ url: '/auth/me' })
  },
}

export const categoryApi = {
  list(type?: TxType): Promise<Category[]> {
    return request<Category[]>({
      url: '/categories',
      params: type ? { type } : undefined,
    })
  },

  create(payload: CategoryInput): Promise<Category> {
    return request<Category>({
      url: '/categories',
      method: 'POST',
      data: payload,
    })
  },

  update(id: number, payload: CategoryInput): Promise<Category> {
    return request<Category>({
      url: `/categories/${id}`,
      method: 'PUT',
      data: payload,
    })
  },

  remove(id: number): Promise<void> {
    return request<void>({ url: `/categories/${id}`, method: 'DELETE' })
  },
}

export interface BillQueryParams {
  type?: TxType
  categoryId?: number
  startDate?: string
  endDate?: string
  keyword?: string
  page?: number
  size?: number
}

export const billApi = {
  page(params: BillQueryParams): Promise<BillPage> {
    return request<BillPage>({ url: '/bills', params })
  },

  create(payload: BillInput): Promise<Bill> {
    return request<Bill>({
      url: '/bills',
      method: 'POST',
      data: payload,
    })
  },

  update(id: number, payload: BillInput): Promise<Bill> {
    return request<Bill>({
      url: `/bills/${id}`,
      method: 'PUT',
      data: payload,
    })
  },

  remove(id: number): Promise<void> {
    return request<void>({ url: `/bills/${id}`, method: 'DELETE' })
  },
}

export const statsApi = {
  overview(month?: string): Promise<StatsOverview> {
    return request<StatsOverview>({
      url: '/stats/overview',
      params: month ? { month } : undefined,
    })
  },

  category(month?: string, type: TxType = 1): Promise<CategoryStat[]> {
    return request<CategoryStat[]>({
      url: '/stats/category',
      params: { month, type },
    })
  },

  trend(start?: string, end?: string): Promise<TrendItem[]> {
    return request<TrendItem[]>({
      url: '/stats/trend',
      params: { start, end },
    })
  },
}

export interface AiChatStreamHandlers {
  onStatus?: (event: AiProgressEvent) => void
  onToken?: (token: string) => void
  onDraftUpdate?: (update: AiDraftUpdate) => void
}

function wait(ms: number): Promise<void> {
  return new Promise((resolve) => window.setTimeout(resolve, ms))
}

/**
 * 仅对建立流式响应前的代理/连接错误做一次重试。
 * 一旦响应开始返回 SSE 数据，后续错误不再重试，避免重复执行记账等副作用。
 */
async function fetchStreamWithRetry(input: string, init: RequestInit): Promise<Response> {
  for (let attempt = 0; attempt < 3; attempt += 1) {
    try {
      const response = await fetch(input, init)
      if (attempt < 2 && [502, 503, 504].includes(response.status)) {
        await wait(400)
        continue
      }
      return response
    } catch (error) {
      if (error instanceof DOMException && error.name === 'AbortError') throw error
      if (attempt < 2) {
        await wait(400)
        continue
      }
      throw error
    }
  }
  throw new ApiError('无法连接后端服务，请确认服务已启动', -1)
}

export const aiApi = {
  chat(payload: AiChatRequest): Promise<AiChatResponse> {
    return request<AiChatResponse>({
      url: '/ai/chat',
      method: 'POST',
      timeout: 120000,
      data: payload,
    })
  },

  async chatStream(payload: AiChatRequest, handlers: AiChatStreamHandlers = {}): Promise<AiChatResponse> {
    const controller = new AbortController()
    const timeout = window.setTimeout(() => controller.abort(), 120000)
    try {
      const token = tokenStorage.get()
      const response = await fetchStreamWithRetry(apiUrl('/ai/chat/stream'), {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          ...(token ? { Authorization: `Bearer ${token}` } : {}),
        },
        body: JSON.stringify(payload),
        signal: controller.signal,
      })

      if (!response.ok) {
        let message =
          response.status >= 500
            ? `后端服务暂时不可用（HTTP ${response.status}），请稍后重试`
            : '请求失败，请稍后重试'
        let code = response.status
        try {
          const body = (await response.json()) as ApiResult<unknown>
          if (body?.message) message = body.message
          if (typeof body?.code === 'number') code = body.code
        } catch {
          // 非 JSON 错误响应时使用默认提示
        }
        if (response.status === 401 && token) handleUnauthorized()
        throw new ApiError(message, code)
      }
      if (!response.body) {
        throw new ApiError('当前浏览器不支持流式响应', 500)
      }

      const reader = response.body.getReader()
      const decoder = new TextDecoder('utf-8')
      let buffer = ''
      let finalResponse: AiChatResponse | null = null

      const handleEvent = (rawEvent: string) => {
        let eventName = 'message'
        const dataLines: string[] = []
        for (const line of rawEvent.split('\n')) {
          if (line.startsWith('event:')) {
            eventName = line.slice(6).trim()
          } else if (line.startsWith('data:')) {
            dataLines.push(line.slice(5).trimStart())
          }
        }
        if (!dataLines.length) return

        let parsed: unknown
        try {
          parsed = JSON.parse(dataLines.join('\n'))
        } catch {
          return
        }

        if (eventName === 'status') {
          const event = parsed as AiProgressEvent
          if (event?.message) handlers.onStatus?.(event)
        } else if (eventName === 'token') {
          const event = parsed as { content?: string }
          if (typeof event?.content === 'string' && event.content) {
            handlers.onToken?.(event.content)
          }
        } else if (eventName === 'draft_update') {
          const update = parsed as AiDraftUpdate
          if (update && Array.isArray(update.pendingBills) && Array.isArray(update.savedBills)) {
            handlers.onDraftUpdate?.(update)
          }
        } else if (eventName === 'done') {
          const result = parsed as ApiResult<AiChatResponse>
          if (result.code !== 0) {
            throw new ApiError(result.message || 'AI 服务返回错误', result.code)
          }
          finalResponse = result.data
        } else if (eventName === 'error') {
          const result = parsed as ApiResult<unknown>
          throw new ApiError(result.message || 'AI 服务暂时不可用，请稍后重试', result.code ?? 503)
        }
      }

      while (true) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true }).replace(/\r\n/g, '\n')
        let boundary = buffer.indexOf('\n\n')
        while (boundary !== -1) {
          const rawEvent = buffer.slice(0, boundary)
          buffer = buffer.slice(boundary + 2)
          handleEvent(rawEvent)
          boundary = buffer.indexOf('\n\n')
        }
      }
      buffer += decoder.decode().replace(/\r\n/g, '\n')
      if (buffer.trim()) handleEvent(buffer)

      if (!finalResponse) {
        throw new ApiError('AI 服务未返回完整结果，请稍后重试', 503)
      }
      return finalResponse
    } catch (error) {
      if (error instanceof ApiError) throw error
      if (error instanceof DOMException && error.name === 'AbortError') {
        throw new ApiError('请求超时，请稍后重试', -1)
      }
      throw new ApiError('无法连接后端服务，请确认服务已启动', -1)
    } finally {
      window.clearTimeout(timeout)
    }
  },

  history(sessionId: string): Promise<ChatHistoryMessage[]> {
    return request<ChatHistoryMessage[]>({
      url: '/ai/chat/history',
      params: { sessionId },
    })
  },

  historyPage(params: { sessionId?: string; limit?: number; beforeId?: number | null }): Promise<AiHistoryPage> {
    return request<AiHistoryPage>({
      url: '/ai/chat/history/page',
      params: {
        ...(params.sessionId ? { sessionId: params.sessionId } : {}),
        ...(params.limit ? { limit: params.limit } : {}),
        ...(params.beforeId ? { beforeId: params.beforeId } : {}),
      },
    })
  },
}
