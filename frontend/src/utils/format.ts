import type { BillSource } from '@/types'

function pad2(value: number): string {
  return String(value).padStart(2, '0')
}

/** 本地日期格式化为 YYYY-MM-DD */
export function formatDate(date: Date = new Date()): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`
}

export function daysAgo(days: number): string {
  const date = new Date()
  date.setDate(date.getDate() - days)
  return formatDate(date)
}

/** 获取 YYYY-MM */
export function getMonthKey(date: Date = new Date()): string {
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}`
}

/** 对 YYYY-MM 做月份加减 */
export function addMonths(monthKey: string, delta: number): string {
  const [year, month] = monthKey.split('-').map(Number)
  const date = new Date(year, month - 1 + delta, 1)
  return getMonthKey(date)
}

/** 指定月份中的某一天（自动限制在当前日期以内） */
export function dateInMonth(monthKey: string, day: number): string {
  const [year, month] = monthKey.split('-').map(Number)
  const lastDay = new Date(year, month, 0).getDate()
  const now = new Date()
  const currentKey = getMonthKey(now)
  let safeDay = Math.min(Math.max(day, 1), lastDay)
  if (monthKey === currentKey) {
    safeDay = Math.min(safeDay, now.getDate())
  }
  return `${monthKey}-${pad2(safeDay)}`
}

export function formatMonthLabel(monthKey: string): string {
  const [year, month] = monthKey.split('-')
  return `${year}年${Number(month)}月`
}

export function formatShortMonth(monthKey: string): string {
  const [, month] = monthKey.split('-')
  return `${Number(month)}月`
}

export function formatMoney(value: number): string {
  return Number(value).toLocaleString('zh-CN', {
    minimumFractionDigits: 2,
    maximumFractionDigits: 2,
  })
}

export function formatClock(date: Date = new Date()): string {
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}`
}

export const TYPE_LABEL: Record<1 | 2, string> = {
  1: '支出',
  2: '收入',
}

export const SOURCE_LABEL: Record<BillSource, string> = {
  1: '手动',
  2: 'AI 助手',
  3: '语音',
}
