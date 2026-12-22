import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { categoryApi } from '@/api'
import type { Category, CategoryInput } from '@/types'

export const useLedgerStore = defineStore('ledger', () => {
  const categories = ref<Category[]>([])
  const categoriesLoaded = ref(false)
  const categoriesLoading = ref(false)

  const categoryMap = computed(() => new Map(categories.value.map((item) => [item.id, item])))

  async function fetchCategories(force = false): Promise<void> {
    if (categoriesLoading.value) return
    if (!force && categoriesLoaded.value) return
    categoriesLoading.value = true
    try {
      categories.value = await categoryApi.list()
      categoriesLoaded.value = true
    } finally {
      categoriesLoading.value = false
    }
  }

  function getCategory(categoryId: number): Category | undefined {
    return categoryMap.value.get(categoryId)
  }

  function categoryBillCount(categoryId: number): number {
    return getCategory(categoryId)?.billCount ?? 0
  }

  async function addCategory(input: CategoryInput): Promise<Category> {
    const created = await categoryApi.create(input)
    categories.value.push(created)
    return created
  }

  async function updateCategory(id: number, input: CategoryInput): Promise<Category> {
    const updated = await categoryApi.update(id, input)
    const index = categories.value.findIndex((item) => item.id === id)
    if (index !== -1) {
      categories.value[index] = updated
    }
    return updated
  }

  async function removeCategory(id: number): Promise<void> {
    await categoryApi.remove(id)
    categories.value = categories.value.filter((item) => item.id !== id)
  }

  function clear(): void {
    categories.value = []
    categoriesLoaded.value = false
  }

  return {
    categories,
    categoriesLoaded,
    categoriesLoading,
    categoryMap,
    fetchCategories,
    getCategory,
    categoryBillCount,
    addCategory,
    updateCategory,
    removeCategory,
    clear,
  }
})
