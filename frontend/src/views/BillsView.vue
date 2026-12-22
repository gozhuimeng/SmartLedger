<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import {
  Delete,
  EditPen,
  Plus,
  Refresh,
  Search,
} from '@element-plus/icons-vue'

import { billApi } from '@/api'
import { useLedgerStore } from '@/stores/ledger'
import type { Bill, BillInput, BillSource, TxType } from '@/types'
import { SOURCE_LABEL, formatDate, formatMoney } from '@/utils/format'

const route = useRoute()
const ledger = useLedgerStore()

const typeFilter = ref<'all' | TxType>('all')
const categoryFilter = ref<number | undefined>(undefined)
const dateRange = ref<string[]>([])
const keyword = ref('')
const page = ref(1)
const pageSize = ref(8)

const loading = ref(false)
const saving = ref(false)
const bills = ref<Bill[]>([])
const total = ref(0)
const summary = ref({ expense: 0, income: 0, count: 0 })

let loadTimer: number | undefined
let loadSequence = 0

const filterCategories = computed(() => {
  if (typeFilter.value === 'all') return ledger.categories
  return ledger.categories.filter((item) => item.type === typeFilter.value)
})

watch(typeFilter, () => {
  if (categoryFilter.value && !filterCategories.value.some((item) => item.id === categoryFilter.value)) {
    categoryFilter.value = undefined
  }
})

const filterSummary = computed(() => summary.value)

const pagedBills = computed(() => bills.value)

async function loadBills() {
  const sequence = ++loadSequence
  loading.value = true
  try {
    const [startDate, endDate] =
      dateRange.value.length === 2 ? dateRange.value : [undefined, undefined]
    const result = await billApi.page({
      type: typeFilter.value === 'all' ? undefined : typeFilter.value,
      categoryId: categoryFilter.value,
      startDate,
      endDate,
      keyword: keyword.value.trim() || undefined,
      page: page.value,
      size: pageSize.value,
    })
    if (sequence !== loadSequence) return
    bills.value = result.records
    total.value = result.total
    summary.value = {
      income: Number(result.income),
      expense: Number(result.expense),
      count: result.total,
    }
  } catch (error) {
    if (sequence === loadSequence) {
      ElMessage.error(error instanceof Error ? error.message : '加载账单失败')
    }
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}

function scheduleLoad(resetPage = false) {
  if (resetPage && page.value !== 1) {
    page.value = 1
  }
  if (loadTimer) window.clearTimeout(loadTimer)
  loadTimer = window.setTimeout(() => {
    loadTimer = undefined
    void loadBills()
  }, 250)
}

watch([typeFilter, categoryFilter, dateRange, keyword], () => scheduleLoad(true), {
  deep: true,
})

watch(pageSize, () => {
  if (page.value !== 1) {
    page.value = 1
  } else {
    scheduleLoad()
  }
})

watch(page, () => scheduleLoad())

function resetFilters() {
  typeFilter.value = 'all'
  categoryFilter.value = undefined
  dateRange.value = []
  keyword.value = ''
  page.value = 1
  scheduleLoad()
}

// ---------- 新增 / 编辑弹窗 ----------
const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const form = reactive({
  type: 1 as TxType,
  categoryId: undefined as number | undefined,
  amount: undefined as number | undefined,
  billTime: formatDate(),
  remark: '',
  source: 1 as BillSource,
})

const formCategories = computed(() => ledger.categories.filter((item) => item.type === form.type))

const rules: FormRules = {
  categoryId: [{ required: true, message: '请选择分类', trigger: 'change' }],
  amount: [{ required: true, message: '请输入金额', trigger: 'blur' }],
  billTime: [{ required: true, message: '请选择日期', trigger: 'change' }],
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    type: 1,
    categoryId: undefined,
    amount: undefined,
    billTime: formatDate(),
    remark: '',
    source: 1,
  })
  dialogVisible.value = true
  nextTick(() => formRef.value?.clearValidate())
}

function openEdit(bill: Bill) {
  editingId.value = bill.id
  Object.assign(form, {
    type: bill.type,
    categoryId: bill.categoryId,
    amount: bill.amount,
    billTime: bill.billTime,
    remark: bill.remark,
    source: bill.source,
  })
  dialogVisible.value = true
  nextTick(() => formRef.value?.clearValidate())
}

function handleFormTypeChange() {
  form.categoryId = undefined
}

async function submitForm() {
  if (saving.value) return
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid || form.categoryId === undefined || form.amount === undefined) return

  const payload: BillInput = {
    categoryId: form.categoryId,
    type: form.type,
    amount: Number(form.amount),
    billTime: form.billTime,
    remark: form.remark.trim(),
    source: form.source,
  }

  saving.value = true
  try {
    if (editingId.value !== null) {
      await billApi.update(editingId.value, payload)
      ElMessage.success('账单已更新')
      dialogVisible.value = false
      if (loadTimer) window.clearTimeout(loadTimer)
      await loadBills()
    } else {
      await billApi.create(payload)
      ElMessage.success('已记入账单')
      dialogVisible.value = false
      if (page.value !== 1) {
        page.value = 1
      } else {
        if (loadTimer) window.clearTimeout(loadTimer)
        await loadBills()
      }
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存账单失败')
  } finally {
    saving.value = false
  }
}

async function handleDelete(bill: Bill) {
  try {
    await ElMessageBox.confirm(
      `确认删除这笔${bill.type === 1 ? '支出' : '收入'} ¥${formatMoney(bill.amount)} 吗？删除后无法恢复。`,
      '删除账单',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  try {
    await billApi.remove(bill.id)
    ElMessage.success('账单已删除')
    if (bills.value.length === 1 && page.value > 1) {
      page.value -= 1
    } else {
      if (loadTimer) window.clearTimeout(loadTimer)
      await loadBills()
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除账单失败')
  }
}

function applyRouteFilters() {
  const query = route.query
  if (query.type === '1' || query.type === '2') {
    typeFilter.value = Number(query.type) as TxType
  }
  if (typeof query.categoryId === 'string') {
    const categoryId = Number(query.categoryId)
    if (Number.isInteger(categoryId) && categoryId > 0) {
      categoryFilter.value = categoryId
    }
  }
  if (typeof query.keyword === 'string' && query.keyword.trim()) {
    keyword.value = query.keyword.trim()
  }
  const datePattern = /^\d{4}-\d{2}-\d{2}$/
  if (
    typeof query.startDate === 'string' &&
    typeof query.endDate === 'string' &&
    datePattern.test(query.startDate) &&
    datePattern.test(query.endDate)
  ) {
    dateRange.value = [query.startDate, query.endDate]
  }
}

onMounted(async () => {
  try {
    await ledger.fetchCategories(true)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载分类失败')
  }
  applyRouteFilters()
  await loadBills()
  if (route.query.action === 'create') openCreate()
})

onBeforeUnmount(() => {
  if (loadTimer) window.clearTimeout(loadTimer)
})
</script>

<template>
  <div class="page bills-page">
    <el-card class="panel-card filter-card" shadow="never">
      <div class="filter-bar">
        <el-radio-group v-model="typeFilter" class="type-filter">
          <el-radio-button value="all">全部</el-radio-button>
          <el-radio-button :value="1">支出</el-radio-button>
          <el-radio-button :value="2">收入</el-radio-button>
        </el-radio-group>

        <el-select v-model="categoryFilter" placeholder="全部分类" clearable>
          <el-option
            v-for="item in filterCategories"
            :key="item.id"
            :label="`${item.icon} ${item.name}`"
            :value="item.id"
          />
        </el-select>

        <el-date-picker
          v-model="dateRange"
          type="daterange"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          value-format="YYYY-MM-DD"
          class="date-filter"
        />

        <el-input v-model="keyword" placeholder="搜索备注或分类" clearable :prefix-icon="Search" />

        <div class="filter-actions">
          <el-button :icon="Refresh" @click="resetFilters">重置</el-button>
          <el-button type="primary" :icon="Plus" @click="openCreate">新增账单</el-button>
        </div>
      </div>
    </el-card>

    <el-card v-loading="loading" class="panel-card list-card" shadow="never">
      <template #header>
        <div class="list-head">
          <div class="summary-chips">
            <span class="summary-chip">共 <strong>{{ filterSummary.count }}</strong> 笔</span>
            <span class="summary-chip expense">支出 <strong>¥{{ formatMoney(filterSummary.expense) }}</strong></span>
            <span class="summary-chip income">收入 <strong>¥{{ formatMoney(filterSummary.income) }}</strong></span>
          </div>
          <el-button type="primary" :icon="Plus" class="mobile-add-btn" @click="openCreate">
            记一笔
          </el-button>
        </div>
      </template>

      <!-- 桌面端表格 -->
      <div class="desktop-table">
        <el-table :data="pagedBills" style="width: 100%" empty-text="没有符合条件的账单">
          <el-table-column label="日期" prop="billTime" width="118" />
          <el-table-column label="类型" width="82">
            <template #default="{ row }">
              <el-tag :type="row.type === 2 ? 'success' : 'danger'" effect="light" round size="small">
                {{ row.type === 2 ? '收入' : '支出' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="分类" min-width="130">
            <template #default="{ row }">
              <div class="category-cell">
                <span
                  class="category-icon"
                  :style="{
                    background: `${ledger.getCategory(row.categoryId)?.color ?? '#94a3b8'}1a`,
                  }"
                >
                  {{ ledger.getCategory(row.categoryId)?.icon ?? '📦' }}
                </span>
                {{ ledger.getCategory(row.categoryId)?.name ?? '未分类' }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="备注" prop="remark" min-width="170" show-overflow-tooltip>
            <template #default="{ row }">
              <span :class="{ muted: !row.remark }">{{ row.remark || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="来源" width="100">
            <template #default="{ row }">
              <el-tag effect="plain" size="small" round>
                {{ SOURCE_LABEL[row.source as BillSource] }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="金额" width="130" align="right">
            <template #default="{ row }">
              <strong :class="row.type === 2 ? 'money-income' : 'money-expense'">
                {{ row.type === 2 ? '+' : '-' }}¥{{ formatMoney(row.amount) }}
              </strong>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="150" align="right" fixed="right">
            <template #default="{ row }">
              <el-button link type="primary" :icon="EditPen" @click="openEdit(row)">编辑</el-button>
              <el-button link type="danger" :icon="Delete" @click="handleDelete(row)">删除</el-button>
            </template>
          </el-table-column>
        </el-table>
      </div>

      <!-- 移动端卡片列表 -->
      <div class="mobile-bill-list">
        <div v-for="bill in pagedBills" :key="bill.id" class="mobile-bill-card">
          <div
            class="mobile-icon"
            :style="{ background: `${ledger.getCategory(bill.categoryId)?.color ?? '#94a3b8'}1a` }"
          >
            {{ ledger.getCategory(bill.categoryId)?.icon ?? '📦' }}
          </div>
          <div class="mobile-main">
            <div class="mobile-title-row">
              <strong>{{ ledger.getCategory(bill.categoryId)?.name ?? '未分类' }}</strong>
              <strong :class="bill.type === 2 ? 'money-income' : 'money-expense'">
                {{ bill.type === 2 ? '+' : '-' }}¥{{ formatMoney(bill.amount) }}
              </strong>
            </div>
            <p>{{ bill.remark || '无备注' }}</p>
            <div class="mobile-meta">
              <span>{{ bill.billTime }}</span>
              <span>{{ SOURCE_LABEL[bill.source] }}</span>
              <div class="mobile-actions">
                <el-button link type="primary" size="small" :icon="EditPen" @click="openEdit(bill)">编辑</el-button>
                <el-button link type="danger" size="small" :icon="Delete" @click="handleDelete(bill)">删除</el-button>
              </div>
            </div>
          </div>
        </div>
        <el-empty v-if="pagedBills.length === 0" description="没有符合条件的账单" :image-size="80" />
      </div>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="page"
          v-model:page-size="pageSize"
          :total="total"
          :page-sizes="[8, 15, 30]"
          layout="total, sizes, prev, pager, next"
          :pager-count="5"
          background
          hide-on-single-page
        />
      </div>
    </el-card>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId !== null ? '编辑账单' : '新增账单'"
      width="min(520px, 92vw)"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="submitForm">
        <el-form-item label="收支类型">
          <el-radio-group v-model="form.type" @change="handleFormTypeChange">
            <el-radio-button :value="1">支出</el-radio-button>
            <el-radio-button :value="2">收入</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <div class="form-grid">
          <el-form-item label="分类" prop="categoryId">
            <el-select v-model="form.categoryId" placeholder="请选择分类" style="width: 100%">
              <el-option
                v-for="item in formCategories"
                :key="item.id"
                :label="`${item.icon} ${item.name}`"
                :value="item.id"
              />
            </el-select>
          </el-form-item>

          <el-form-item label="金额（元）" prop="amount">
            <el-input-number
              v-model="form.amount"
              :min="0.01"
              :precision="2"
              :step="10"
              controls-position="right"
              placeholder="0.00"
              style="width: 100%"
            />
          </el-form-item>

          <el-form-item label="日期" prop="billTime">
            <el-date-picker
              v-model="form.billTime"
              type="date"
              value-format="YYYY-MM-DD"
              placeholder="选择日期"
              style="width: 100%"
            />
          </el-form-item>

          <el-form-item label="备注">
            <el-input v-model="form.remark" maxlength="60" show-word-limit placeholder="写点备注（可选）" />
          </el-form-item>
        </div>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">
          {{ editingId !== null ? '保存修改' : '确认记账' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-card :deep(.el-card__body) {
  padding: 16px 18px;
}

.filter-bar {
  display: grid;
  grid-template-columns: max-content 140px minmax(210px, 260px) minmax(150px, 1fr) auto;
  gap: 12px;
  align-items: center;
}

.type-filter {
  flex-wrap: nowrap;
  width: max-content;
}

.type-filter :deep(.el-radio-button) {
  flex-shrink: 0;
}

.type-filter :deep(.el-radio-button__inner) {
  white-space: nowrap;
}

.date-filter {
  width: 100% !important;
  min-width: 0 !important;
}

.filter-bar > * {
  min-width: 0;
}

.filter-actions {
  display: flex;
  gap: 8px;
  justify-content: flex-end;
}

.list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.summary-chips {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}

.summary-chip {
  padding: 5px 11px;
  border-radius: 99px;
  background: #f3f6fb;
  font-size: 12px;
  color: #6f7e94;
}

.summary-chip strong {
  color: #1d2b43;
}

.summary-chip.expense strong {
  color: #ef4444;
}

.summary-chip.income strong {
  color: #16a34a;
}

.mobile-add-btn {
  display: none;
}

.category-cell {
  display: flex;
  align-items: center;
  gap: 8px;
}

.category-icon {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: grid;
  place-items: center;
  font-size: 14px;
}

.pagination-wrap {
  display: flex;
  justify-content: flex-end;
  margin-top: 18px;
}

.mobile-bill-list {
  display: none;
}

.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  column-gap: 14px;
}

@media (max-width: 1260px) {
  .filter-bar {
    grid-template-columns: minmax(0, 0.85fr) minmax(0, 1.15fr);
  }

  .type-filter {
    grid-column: 1 / -1;
  }

  .filter-actions {
    justify-content: flex-end;
  }
}

@media (max-width: 1240px) {
  .desktop-table {
    display: none;
  }

  .mobile-bill-list {
    display: flex;
    flex-direction: column;
    gap: 10px;
  }

  .mobile-bill-card {
    display: flex;
    gap: 12px;
    padding: 13px;
    border-radius: 12px;
    border: 1px solid #edf1f7;
    background: #fbfcfe;
  }

  .mobile-icon {
    width: 40px;
    height: 40px;
    flex-shrink: 0;
    border-radius: 11px;
    display: grid;
    place-items: center;
    font-size: 19px;
  }

  .mobile-main {
    flex: 1;
    min-width: 0;
  }

  .mobile-title-row {
    display: flex;
    align-items: center;
    justify-content: space-between;
    gap: 8px;
    font-size: 14px;
  }

  .mobile-main p {
    margin: 5px 0;
    font-size: 12px;
    color: #7f8da1;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .mobile-meta {
    display: flex;
    align-items: center;
    gap: 8px;
    flex-wrap: wrap;
    font-size: 11px;
    color: #9aa6b7;
  }

  .mobile-actions {
    margin-left: auto;
    display: flex;
  }

  .pagination-wrap {
    justify-content: center;
  }
}

@media (max-width: 860px) {
  .filter-bar {
    grid-template-columns: minmax(0, 1fr);
  }

  .filter-bar > * {
    grid-column: 1 / -1 !important;
    width: 100%;
    max-width: 100%;
  }

  .filter-bar .el-select,
  .filter-bar .el-date-editor,
  .filter-bar .el-input {
    width: 100% !important;
  }

  .filter-actions {
    justify-content: stretch;
  }

  .filter-actions .el-button {
    flex: 1;
  }

  .type-filter {
    width: 100%;
  }

  .type-filter :deep(.el-radio-button) {
    flex: 1;
  }

  .type-filter :deep(.el-radio-button__inner) {
    width: 100%;
  }

  .pagination-wrap {
    overflow: hidden;
  }

  .pagination-wrap :deep(.el-pagination__total),
  .pagination-wrap :deep(.el-pagination__sizes) {
    display: none;
  }

  .mobile-add-btn {
    display: inline-flex;
  }

  .list-card :deep(.el-card__header) {
    padding: 13px 14px;
  }

  .list-card :deep(.el-card__body) {
    padding: 14px;
  }
}

@media (max-width: 520px) {
  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
