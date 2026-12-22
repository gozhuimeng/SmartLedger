/** 1 = 支出，2 = 收入 */
export type TxType = 1 | 2

/** 1 = 手动，2 = AI，3 = 语音 */
export type BillSource = 1 | 2 | 3

export interface ApiResult<T> {
  code: number
  message: string
  data: T
}

export interface Category {
  id: number
  name: string
  type: TxType
  icon: string
  color: string
  /** 系统预置分类不可编辑、删除 */
  preset: boolean
  /** 该分类下当前未删除的账单数量 */
  billCount: number
}

export interface Bill {
  id: number
  categoryId: number
  categoryName?: string
  categoryIcon?: string
  categoryColor?: string
  type: TxType
  amount: number
  /** YYYY-MM-DD */
  billTime: string
  remark: string
  source: BillSource
}

export interface BillInput {
  categoryId: number
  type: TxType
  amount: number
  billTime: string
  remark: string
  source: BillSource
}

export interface BillPage {
  records: Bill[]
  total: number
  page: number
  size: number
  income: number
  expense: number
}

export interface CategoryInput {
  name: string
  type: TxType
  icon: string
  color: string
}

/** 后端返回并可在请求体中回传的待确认草稿 */
export interface BillDraft {
  categoryId: number
  categoryName?: string
  type: TxType
  amount: number
  billTime: string
  remark: string
  source: BillSource
}

export interface BillDraftInput {
  categoryId: number
  categoryName?: string
  type: TxType
  amount: number
  billTime: string
  remark: string
  source?: BillSource
}

export interface UserProfile {
  id: number
  username: string
  nickname: string
}

export interface AuthResponse {
  token: string
  tokenType: string
  expiresIn: number
  user: UserProfile
}

export interface StatsOverview {
  income: number
  expense: number
  balance: number
  count: number
}

export interface CategoryStat {
  categoryId: number
  name: string
  icon: string
  color: string
  amount: number
  percent: number
}

export interface TrendItem {
  month: string
  income: number
  expense: number
}

export interface AiChatRequest {
  sessionId?: string
  message: string
  pendingBill?: BillDraftInput | null
  pendingBills?: BillDraftInput[] | null
}

export interface AiProgressEvent {
  stage: 'analyzing' | 'tool' | 'finalizing' | string
  message: string
}

export interface AiChatResponse {
  sessionId: string
  reply: string
  pendingBills: BillDraft[]
  savedBills: Bill[]
}

export interface AiDraftUpdate {
  pendingBills: BillDraft[]
  savedBills: Bill[]
}

export interface ChatHistoryMessage {
  id: number
  role: 'user' | 'assistant'
  content: string
  createdAt: string
  pendingBills?: BillDraft[] | null
  savedBills?: Bill[] | null
}

export interface AiHistoryPage {
  sessionId: string
  messages: ChatHistoryMessage[]
  hasMore: boolean
  nextBeforeId: number | null
}
