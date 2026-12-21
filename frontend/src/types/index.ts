/** 1 = 支出，2 = 收入 */
export type TxType = 1 | 2

/** 1 = 手动，2 = AI，3 = 语音 */
export type BillSource = 1 | 2 | 3

export interface Category {
  id: number
  name: string
  type: TxType
  icon: string
  color: string
  /** 系统预置分类不可编辑、删除 */
  preset: boolean
}

export interface Bill {
  id: number
  categoryId: number
  type: TxType
  amount: number
  /** YYYY-MM-DD */
  billTime: string
  remark: string
  source: BillSource
  createdAt: string
}

export interface BillDraft {
  categoryId: number
  type: TxType
  amount: number
  billTime: string
  remark: string
  source: BillSource
}

export interface UserProfile {
  id: number
  username: string
  nickname: string
}
