import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import type { Bill, BillDraft, Category, TxType } from '@/types'
import { mockBills, mockCategories } from '@/utils/mock-data'

export const useLedgerStore = defineStore('ledger', () => {
  const categories = ref<Category[]>(mockCategories.map((item) => ({ ...item })))
  const bills = ref<Bill[]>(mockBills.map((item) => ({ ...item })))

  let nextBillId = Math.max(0, ...bills.value.map((item) => item.id)) + 1
  let nextCategoryId = Math.max(0, ...categories.value.map((item) => item.id)) + 1

  const categoryMap = computed(() => new Map(categories.value.map((item) => [item.id, item])))

  function getCategory(categoryId: number): Category | undefined {
    return categoryMap.value.get(categoryId)
  }

  function addBill(draft: BillDraft | Omit<Bill, 'id' | 'createdAt'>): Bill {
    const now = new Date()
    const createdAt = `${draft.billTime} ${String(now.getHours()).padStart(2, '0')}:${String(
      now.getMinutes(),
    ).padStart(2, '0')}:00`
    const bill: Bill = {
      id: nextBillId++,
      categoryId: draft.categoryId,
      type: draft.type,
      amount: Number(draft.amount),
      billTime: draft.billTime,
      remark: draft.remark.trim(),
      source: draft.source ?? 1,
      createdAt,
    }
    bills.value.unshift(bill)
    return bill
  }

  function updateBill(id: number, patch: Omit<Bill, 'id' | 'createdAt'>): void {
    const index = bills.value.findIndex((item) => item.id === id)
    if (index === -1) return
    bills.value[index] = {
      ...bills.value[index],
      ...patch,
      amount: Number(patch.amount),
      remark: patch.remark.trim(),
    }
  }

  function removeBill(id: number): void {
    bills.value = bills.value.filter((item) => item.id !== id)
  }

  function categoryBillCount(categoryId: number): number {
    return bills.value.filter((item) => item.categoryId === categoryId).length
  }

  function addCategory(input: { name: string; type: TxType; icon: string; color: string }): Category {
    const category: Category = {
      id: nextCategoryId++,
      name: input.name.trim(),
      type: input.type,
      icon: input.icon,
      color: input.color,
      preset: false,
    }
    categories.value.push(category)
    return category
  }

  function updateCategory(id: number, input: { name: string; icon: string; color: string }): void {
    const category = categories.value.find((item) => item.id === id)
    if (!category || category.preset) return
    category.name = input.name.trim()
    category.icon = input.icon
    category.color = input.color
  }

  function removeCategory(id: number): boolean {
    const category = categories.value.find((item) => item.id === id)
    if (!category || category.preset || categoryBillCount(id) > 0) return false
    categories.value = categories.value.filter((item) => item.id !== id)
    return true
  }

  return {
    categories,
    bills,
    categoryMap,
    getCategory,
    addBill,
    updateBill,
    removeBill,
    categoryBillCount,
    addCategory,
    updateCategory,
    removeCategory,
  }
})
