import { request } from './http'
import type {
  AiChatRequest,
  AiChatResponse,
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

export const aiApi = {
  chat(payload: AiChatRequest): Promise<AiChatResponse> {
    return request<AiChatResponse>({
      url: '/ai/chat',
      method: 'POST',
      timeout: 120000,
      data: payload,
    })
  },

  history(sessionId: string): Promise<ChatHistoryMessage[]> {
    return request<ChatHistoryMessage[]>({
      url: '/ai/chat/history',
      params: { sessionId },
    })
  },
}
