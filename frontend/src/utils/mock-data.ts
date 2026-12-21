import type { Bill, BillSource, Category, TxType } from '@/types'
import { addMonths, dateInMonth, getMonthKey } from '@/utils/format'

export const mockCategories: Category[] = [
  { id: 1, name: '餐饮', type: 1, icon: '🍜', color: '#f97316', preset: true },
  { id: 2, name: '交通', type: 1, icon: '🚇', color: '#3b82f6', preset: true },
  { id: 3, name: '购物', type: 1, icon: '🛍️', color: '#ec4899', preset: true },
  { id: 4, name: '居住', type: 1, icon: '🏠', color: '#8b5cf6', preset: true },
  { id: 5, name: '娱乐', type: 1, icon: '🎮', color: '#14b8a6', preset: true },
  { id: 6, name: '医疗', type: 1, icon: '💊', color: '#ef4444', preset: true },
  { id: 7, name: '其他', type: 1, icon: '📦', color: '#94a3b8', preset: true },
  { id: 8, name: '工资', type: 2, icon: '💰', color: '#22c55e', preset: true },
  { id: 9, name: '奖金', type: 2, icon: '🎁', color: '#f59e0b', preset: true },
  { id: 10, name: '兼职', type: 2, icon: '💼', color: '#06b6d4', preset: true },
  { id: 11, name: '理财', type: 2, icon: '📈', color: '#6366f1', preset: true },
  { id: 12, name: '其他收入', type: 2, icon: '✨', color: '#84cc16', preset: true },
  { id: 13, name: '宠物', type: 1, icon: '🐱', color: '#f43f5e', preset: false },
]

function buildMockBills(): Bill[] {
  const currentMonth = getMonthKey()
  const list: Bill[] = []
  const categoryType = new Map(mockCategories.map((item) => [item.id, item.type]))
  let nextId = 1

  const add = (
    categoryId: number,
    amount: number,
    monthKey: string,
    day: number,
    remark: string,
    source: BillSource = 1,
  ) => {
    const billTime = dateInMonth(monthKey, day)
    list.push({
      id: nextId++,
      categoryId,
      type: (categoryType.get(categoryId) ?? 1) as TxType,
      amount,
      billTime,
      remark,
      source,
      createdAt: `${billTime} 12:00:00`,
    })
  }

  // 当前月演示数据
  add(1, 32.5, currentMonth, 1, '公司楼下午饭')
  add(2, 6, currentMonth, 1, '地铁通勤', 3)
  add(3, 199, currentMonth, 2, '冬季围巾')
  add(1, 45.8, currentMonth, 3, '朋友聚餐')
  add(7, 20, currentMonth, 4, '快递费')
  add(4, 1800, currentMonth, 5, '房租')
  add(5, 68, currentMonth, 6, '电影票')
  add(2, 26.5, currentMonth, 7, '打车回家', 3)
  add(1, 28, currentMonth, 8, '午饭', 2)
  add(6, 35, currentMonth, 9, '感冒药')
  add(3, 89, currentMonth, 10, '日用品')
  add(8, 12000, currentMonth, 10, '本月工资')
  add(10, 800, currentMonth, 11, '设计外包')
  add(1, 22, currentMonth, 12, '早餐 + 午饭')
  add(2, 6, currentMonth, 12, '地铁通勤')
  add(5, 128, currentMonth, 13, '游戏充值')
  add(3, 56.9, currentMonth, 14, '零食采购')
  add(9, 500, currentMonth, 14, '项目奖金')
  add(11, 36.2, currentMonth, 15, '基金收益')

  // 前 5 个月数据，用于趋势与月份切换
  const historyExpenses: Array<[number, number, string]> = [
    [1, 860, '日常餐饮'],
    [2, 180, '通勤交通'],
    [3, 520, '日常购物'],
    [4, 1800, '房租'],
    [5, 260, '休闲娱乐'],
  ]

  for (let offset = 1; offset <= 5; offset += 1) {
    const monthKey = addMonths(currentMonth, -offset)
    const factor = 1 + ((offset % 3) - 1) * 0.12
    historyExpenses.forEach(([categoryId, base, remark], index) => {
      add(categoryId, Math.round(base * factor * 100) / 100, monthKey, 3 + index * 4, remark)
    })
    add(8, 12000, monthKey, 10, '月度工资')
    if (offset % 2 === 0) {
      add(10, 600 + offset * 50, monthKey, 16, '兼职收入')
    }
    add(9, 300, monthKey, 20, '季度奖金')
  }

  return list
}

export const mockBills: Bill[] = buildMockBills()
