<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowDown,
  ArrowRight,
  ArrowUp,
  ChatDotRound,
  MagicStick,
  Money,
  Plus,
  Tickets,
  TrendCharts,
  Wallet,
} from '@element-plus/icons-vue'

import { billApi, statsApi } from '@/api'
import { useUserStore } from '@/stores/user'
import type { Bill, StatsOverview, TxType } from '@/types'
import {
  addMonths,
  formatMoney,
  formatMonthLabel,
  formatShortMonth,
  getMonthKey,
} from '@/utils/format'

const router = useRouter()
const userStore = useUserStore()

const currentMonth = getMonthKey()
const selectedMonth = ref(currentMonth)
const activeCategoryId = ref<number | null>(null)
const loading = ref(false)

const monthOptions = Array.from({ length: 6 }, (_, index) => {
  const key = addMonths(currentMonth, -index)
  return { value: key, label: formatMonthLabel(key) }
})

const greeting = computed(() => {
  const hour = new Date().getHours()
  if (hour < 12) return '上午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const selectedMonthLabel = computed(() => formatMonthLabel(selectedMonth.value))

function formatYuan(value: number): string {
  return `${value < 0 ? '-' : ''}¥${formatMoney(Math.abs(value))}`
}

function normalizeOverview(overview: StatsOverview): StatsOverview {
  return {
    income: Number(overview.income),
    expense: Number(overview.expense),
    balance: Number(overview.balance),
    count: Number(overview.count),
  }
}

const summary = ref<StatsOverview>({ income: 0, expense: 0, balance: 0, count: 0 })
const prevSummary = ref<StatsOverview>({ income: 0, expense: 0, balance: 0, count: 0 })
const categoryStats = ref<
  Array<{
    id: number
    name: string
    icon: string
    color: string
    amount: number
    percent: number
  }>
>([])
const trend = ref<Array<{ key: string; label: string; income: number; expense: number }>>([])
const recentBills = ref<Bill[]>([])

function changeHint(current: number, previous: number): { text: string; up: boolean | null } {
  if (previous === 0) return { text: '暂无上月对比', up: null }
  const diff = ((current - previous) / Math.abs(previous)) * 100
  return { text: `较上月 ${diff >= 0 ? '+' : ''}${diff.toFixed(1)}%`, up: diff >= 0 }
}

const statCards = computed(() => {
  const s = summary.value
  const p = prevSummary.value
  return [
    {
      key: 'income',
      label: '收入',
      value: s.income,
      icon: Money,
      tone: 'green',
      hint: changeHint(s.income, p.income),
    },
    {
      key: 'expense',
      label: '支出',
      value: s.expense,
      icon: Wallet,
      tone: 'red',
      hint: changeHint(s.expense, p.expense),
    },
    {
      key: 'balance',
      label: '结余',
      value: s.balance,
      icon: TrendCharts,
      tone: 'blue',
      hint: changeHint(s.balance, p.balance),
    },
    {
      key: 'count',
      label: '记账笔数',
      value: s.count,
      icon: Tickets,
      tone: 'amber',
      hint: changeHint(s.count, p.count),
      suffix: '笔',
    },
  ]
})

const activeCategory = computed(
  () => categoryStats.value.find((item) => item.id === activeCategoryId.value) ?? null,
)

const donutStyle = computed(() => {
  if (categoryStats.value.length === 0) return { background: '#eef1f6' }
  const activeId = activeCategory.value?.id ?? null
  let cursor = 0
  const segments = categoryStats.value.map((item) => {
    const start = cursor
    cursor += item.percent
    const color = activeId !== null && activeId !== item.id ? `${item.color}38` : item.color
    return `${color} ${start.toFixed(2)}% ${cursor.toFixed(2)}%`
  })
  return { background: `conic-gradient(${segments.join(', ')})` }
})

function handleDonutHover(event: MouseEvent) {
  const target = event.currentTarget as HTMLElement | null
  if (!target || categoryStats.value.length === 0) return

  const rect = target.getBoundingClientRect()
  const dx = event.clientX - (rect.left + rect.width / 2)
  const dy = event.clientY - (rect.top + rect.height / 2)
  // 鼠标在中心孔区域时不选中任何分类
  if (Math.sqrt(dx * dx + dy * dy) < rect.width * 0.3) {
    activeCategoryId.value = null
    return
  }

  // conic-gradient 从顶部 12 点方向顺时针绘制：
  // 将几何角度转换为 0~360° 后，再换算成百分比与各分类占比比较
  let angle = (Math.atan2(dy, dx) * 180) / Math.PI + 90
  if (angle < 0) angle += 360
  const pointerPercent = (angle / 360) * 100

  let cursor = 0
  for (const item of categoryStats.value) {
    cursor += item.percent
    if (pointerPercent <= cursor) {
      activeCategoryId.value = item.id
      return
    }
  }
  activeCategoryId.value = null
}

function clearActiveCategory() {
  activeCategoryId.value = null
}

const trendMax = computed(() => Math.max(1, ...trend.value.flatMap((item) => [item.income, item.expense])))

function barHeight(value: number): string {
  return `${Math.max(3, (value / trendMax.value) * 100)}%`
}

const quickPrompts = ['我本月花了多少？', '帮我记一笔：昨天午饭 28 元', '分析一下我的消费结构']

function goPrompt(prompt: string) {
  router.push({ path: '/assistant', query: { q: prompt } })
}

function goCategoryBills(categoryId: number) {
  const range = monthRange(selectedMonth.value)
  router.push({
    path: '/bills',
    query: {
      type: '1',
      categoryId: String(categoryId),
      startDate: range.start,
      endDate: range.end,
    },
  })
}

function handleDonutClick(event: MouseEvent) {
  handleDonutHover(event)
  if (activeCategoryId.value !== null) {
    goCategoryBills(activeCategoryId.value)
  }
}

function goMonthBills(monthKey: string) {
  const range = monthRange(monthKey)
  router.push({
    path: '/bills',
    query: { startDate: range.start, endDate: range.end },
  })
}

function goTrendTypeBills(monthKey: string, type: TxType) {
  const range = monthRange(monthKey)
  router.push({
    path: '/bills',
    query: { type: String(type), startDate: range.start, endDate: range.end },
  })
}

function goRecentBill(bill: Bill) {
  router.push({
    path: '/bills',
    query: {
      type: String(bill.type),
      categoryId: String(bill.categoryId),
      startDate: bill.billTime,
      endDate: bill.billTime,
    },
  })
}

function typeText(type: number): string {
  return type === 1 ? '支出' : '收入'
}

function monthRange(monthKey: string): { start: string; end: string } {
  const [year, month] = monthKey.split('-').map(Number)
  const lastDay = new Date(year, month, 0).getDate()
  return {
    start: `${monthKey}-01`,
    end: `${monthKey}-${String(lastDay).padStart(2, '0')}`,
  }
}

let loadSequence = 0

async function loadDashboard() {
  const sequence = ++loadSequence
  loading.value = true
  const month = selectedMonth.value
  const range = monthRange(month)
  try {
    const [current, previous, categories, trendItems, recent] = await Promise.all([
      statsApi.overview(month),
      statsApi.overview(addMonths(month, -1)),
      statsApi.category(month, 1),
      statsApi.trend(addMonths(month, -5), month),
      billApi.page({ startDate: range.start, endDate: range.end, page: 1, size: 6 }),
    ])
    if (sequence !== loadSequence) return
    summary.value = normalizeOverview(current)
    prevSummary.value = normalizeOverview(previous)
    categoryStats.value = categories.map((item) => ({
      id: item.categoryId,
      name: item.name,
      icon: item.icon,
      color: item.color,
      amount: Number(item.amount),
      percent: Number(item.percent),
    }))
    trend.value = trendItems.map((item) => ({
      key: item.month,
      label: formatShortMonth(item.month),
      income: Number(item.income),
      expense: Number(item.expense),
    }))
    recentBills.value = recent.records
  } catch (error) {
    if (sequence === loadSequence) {
      ElMessage.error(error instanceof Error ? error.message : '加载概览数据失败')
    }
  } finally {
    if (sequence === loadSequence) loading.value = false
  }
}

watch(selectedMonth, () => {
  activeCategoryId.value = null
  void loadDashboard()
})

onMounted(() => {
  void loadDashboard()
})
</script>

<template>
  <div v-loading="loading" class="page dashboard-page">
    <section class="welcome-row">
      <div>
        <h2>{{ greeting }}，{{ userStore.displayName }} 👋</h2>
        <p>
          {{ selectedMonthLabel }} 共记录 {{ summary.count }} 笔账单，收入
          <strong class="income-text">{{ formatYuan(summary.income) }}</strong>，支出
          <strong class="expense-text">{{ formatYuan(summary.expense) }}</strong>
        </p>
      </div>
      <div class="welcome-actions">
        <el-select v-model="selectedMonth" class="month-select" placeholder="选择月份">
          <el-option v-for="item in monthOptions" :key="item.value" :label="item.label" :value="item.value" />
        </el-select>
        <el-button type="primary" :icon="Plus" @click="router.push({ path: '/bills', query: { action: 'create' } })">
          记一笔
        </el-button>
      </div>
    </section>

    <section class="stat-grid">
      <div v-for="card in statCards" :key="card.key" class="stat-card panel-card">
        <div class="stat-top">
          <div class="stat-icon" :class="card.tone">
            <el-icon :size="22"><component :is="card.icon" /></el-icon>
          </div>
          <span class="stat-label">{{ card.label }}</span>
        </div>
        <div class="stat-value">
          {{ card.suffix ? card.value : formatYuan(card.value) }}
          <small v-if="card.suffix">{{ card.suffix }}</small>
        </div>
        <div class="stat-hint" :class="{ down: card.hint.up === false }">
          <el-icon v-if="card.hint.up !== null" :size="12">
            <ArrowUp v-if="card.hint.up" />
            <ArrowDown v-else />
          </el-icon>
          {{ card.hint.text }}
        </div>
      </div>
    </section>

    <section class="chart-grid">
      <el-card class="panel-card category-card" shadow="never">
        <template #header>
          <div class="card-heading">
            <div>
              <h3>支出分类</h3>
              <p>{{ selectedMonthLabel }} 支出构成 · 点击分类查看账单</p>
            </div>
            <el-tag effect="plain" round size="small">共 {{ categoryStats.length }} 类</el-tag>
          </div>
        </template>

        <div v-if="categoryStats.length" class="category-body">
          <div class="donut-wrap">
            <div
              class="donut"
              :class="{ 'has-active': activeCategory }"
              :style="donutStyle"
              role="button"
              tabindex="0"
              aria-label="查看支出分类账单"
              @mousemove="handleDonutHover"
              @mouseleave="clearActiveCategory"
              @click="handleDonutClick"
              @keydown.enter="activeCategory && goCategoryBills(activeCategory.id)"
            >
              <div class="donut-hole">
                <template v-if="activeCategory">
                  <span>{{ activeCategory.icon }} {{ activeCategory.name }}</span>
                  <strong>{{ formatYuan(activeCategory.amount) }}</strong>
                  <small>{{ activeCategory.percent.toFixed(1) }}%</small>
                </template>
                <template v-else>
                  <span>总支出</span>
                  <strong>{{ formatYuan(summary.expense) }}</strong>
                </template>
              </div>
            </div>
          </div>

          <div class="category-legend">
            <button
              v-for="item in categoryStats"
              :key="item.id"
              type="button"
              class="legend-item"
              :class="{ active: activeCategoryId === item.id }"
              @mouseenter="activeCategoryId = item.id"
              @mouseleave="clearActiveCategory"
              @click="goCategoryBills(item.id)"
            >
              <div class="legend-head">
                <span class="legend-name">
                  <span class="legend-dot" :style="{ background: item.color }"></span>
                  {{ item.icon }} {{ item.name }}
                </span>
                <span class="legend-amount">{{ formatYuan(item.amount) }}</span>
              </div>
              <div class="legend-bar">
                <span :style="{ width: `${Math.max(3, item.percent)}%`, background: item.color }"></span>
              </div>
              <div class="legend-percent">{{ item.percent.toFixed(1) }}%</div>
            </button>
          </div>
        </div>
        <el-empty v-else description="本月还没有支出记录" :image-size="80" />
      </el-card>

      <el-card class="panel-card trend-card" shadow="never">
        <template #header>
          <div class="card-heading">
            <div>
              <h3>收支趋势</h3>
              <p>近 6 个月收入与支出对比 · 点击柱体筛选账单</p>
            </div>
            <div class="trend-legend">
              <span><i class="income-dot"></i>收入</span>
              <span><i class="expense-dot"></i>支出</span>
            </div>
          </div>
        </template>

        <div class="trend-chart">
          <div v-for="item in trend" :key="item.key" class="trend-col" @click="goMonthBills(item.key)">
            <div class="trend-tooltip">
              <strong>{{ item.label }}</strong>
              <span><i class="income-dot"></i>收入 {{ formatYuan(item.income) }}</span>
              <span><i class="expense-dot"></i>支出 {{ formatYuan(item.expense) }}</span>
            </div>
            <div class="bar-pair">
              <button
                type="button"
                class="bar income"
                :class="{ current: item.key === selectedMonth }"
                :style="{ height: barHeight(item.income) }"
                :aria-label="`${item.label}收入账单`"
                @click.stop="goTrendTypeBills(item.key, 2)"
              ></button>
              <button
                type="button"
                class="bar expense"
                :class="{ current: item.key === selectedMonth }"
                :style="{ height: barHeight(item.expense) }"
                :aria-label="`${item.label}支出账单`"
                @click.stop="goTrendTypeBills(item.key, 1)"
              ></button>
            </div>
            <span class="trend-month" :class="{ current: item.key === selectedMonth }">{{ item.label }}</span>
          </div>
        </div>

        <div class="trend-foot">
          <div>
            <span>本月收入</span>
            <strong class="income-text">{{ formatYuan(summary.income) }}</strong>
          </div>
          <div>
            <span>本月支出</span>
            <strong class="expense-text">{{ formatYuan(summary.expense) }}</strong>
          </div>
          <div>
            <span>本月结余</span>
            <strong>{{ formatYuan(summary.balance) }}</strong>
          </div>
        </div>
      </el-card>
    </section>

    <section class="bottom-grid">
      <el-card class="panel-card recent-card" shadow="never">
        <template #header>
          <div class="card-heading">
            <div>
              <h3>最近账单</h3>
              <p>{{ selectedMonthLabel }} 最新记录</p>
            </div>
            <el-button link type="primary" @click="router.push('/bills')">
              查看全部 <el-icon class="el-icon--right"><ArrowRight /></el-icon>
            </el-button>
          </div>
        </template>

        <div v-if="recentBills.length" class="bill-list">
          <button
            v-for="bill in recentBills"
            :key="bill.id"
            type="button"
            class="bill-row"
            @click="goRecentBill(bill)"
          >
            <div
              class="bill-icon"
              :style="{
                background: `${bill.categoryColor ?? '#94a3b8'}1a`,
                color: bill.categoryColor ?? '#64748b',
              }"
            >
              {{ bill.categoryIcon ?? '📦' }}
            </div>
            <div class="bill-main">
              <strong>{{ bill.categoryName ?? '未分类' }}</strong>
              <span>{{ bill.remark || typeText(bill.type) }} · {{ bill.billTime }}</span>
            </div>
            <div class="bill-amount" :class="bill.type === 2 ? 'money-income' : 'money-expense'">
              {{ bill.type === 2 ? '+' : '-' }}¥{{ formatMoney(bill.amount) }}
            </div>
          </button>
        </div>
        <el-empty v-else description="本月还没有账单" :image-size="80" />
      </el-card>

      <el-card class="panel-card ai-card" shadow="never">
        <div class="ai-glow"></div>
        <div class="ai-head">
          <div class="ai-icon">
            <el-icon :size="22"><ChatDotRound /></el-icon>
          </div>
          <div>
            <h3>AI 记账助手</h3>
            <p>用一句话完成记账或查询</p>
          </div>
        </div>

        <div class="ai-bubble">
          <el-icon><MagicStick /></el-icon>
          <span>“昨天打车 32 元”</span>
        </div>
        <p class="ai-desc">自动识别金额、分类和时间，生成草稿后由你确认入账。</p>

        <div class="prompt-list">
          <button v-for="prompt in quickPrompts" :key="prompt" type="button" class="prompt-chip" @click="goPrompt(prompt)">
            <span>{{ prompt }}</span>
            <el-icon><ArrowRight /></el-icon>
          </button>
        </div>

        <el-button type="primary" class="ai-btn" @click="router.push('/assistant')">
          打开 AI 助手
        </el-button>
      </el-card>
    </section>
  </div>
</template>

<style scoped>
.welcome-row {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.welcome-row h2 {
  margin: 0;
  font-size: 24px;
  font-weight: 750;
  color: #15233b;
}

.welcome-row p {
  margin: 8px 0 0;
  font-size: 13px;
  color: #7c8aa0;
}

.income-text {
  color: #16a34a;
}

.expense-text {
  color: #ef4444;
}

.welcome-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.month-select {
  width: 150px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.stat-card {
  padding: 18px 20px;
}

.stat-top {
  display: flex;
  align-items: center;
  gap: 10px;
}

.stat-icon {
  width: 38px;
  height: 38px;
  border-radius: 11px;
  display: grid;
  place-items: center;
}

.stat-icon.green {
  background: #e8f8ef;
  color: #16a34a;
}

.stat-icon.red {
  background: #fdeeee;
  color: #ef4444;
}

.stat-icon.blue {
  background: #eaf1ff;
  color: #3b6ef6;
}

.stat-icon.amber {
  background: #fff4e3;
  color: #d97706;
}

.stat-label {
  font-size: 13px;
  color: #7f8da2;
}

.stat-value {
  margin-top: 15px;
  font-size: 25px;
  line-height: 1.15;
  font-weight: 750;
  color: #14233d;
  letter-spacing: -0.3px;
  word-break: break-all;
}

.stat-value small {
  margin-left: 4px;
  font-size: 13px;
  font-weight: 600;
  color: #8a97ab;
}

.stat-hint {
  margin-top: 10px;
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: #16a34a;
}

.stat-hint.down {
  color: #ef4444;
}

.chart-grid {
  display: grid;
  grid-template-columns: minmax(0, 0.95fr) minmax(0, 1.6fr);
  gap: 16px;
}

.category-body {
  display: flex;
  align-items: center;
  gap: 22px;
}

.donut-wrap {
  flex-shrink: 0;
  display: grid;
  place-items: center;
}

.donut {
  width: 172px;
  height: 172px;
  border-radius: 50%;
  padding: 0;
  display: grid;
  place-items: center;
  position: relative;
  transition:
    transform 0.25s ease,
    box-shadow 0.25s ease;
}

.donut:hover,
.donut.has-active {
  transform: scale(1.04);
  box-shadow: 0 14px 30px rgba(23, 35, 59, 0.13);
}

.donut-hole {
  width: 104px;
  height: 104px;
  border-radius: 50%;
  padding: 0 8px;
  box-sizing: border-box;
  background: #fff;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  box-shadow: inset 0 0 0 1px #f1f4f9;
  transition:
    transform 0.25s ease,
    box-shadow 0.25s ease;
}

.donut:hover .donut-hole,
.donut.has-active .donut-hole {
  transform: scale(1.02);
  box-shadow:
    inset 0 0 0 1px #e7eef8,
    0 6px 14px rgba(23, 35, 59, 0.08);
}

.donut-hole span {
  max-width: 100%;
  font-size: 11px;
  color: #8e9bad;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.donut-hole strong {
  margin-top: 5px;
  font-size: 15px;
  color: #1d2c44;
}

.donut-hole small {
  margin-top: 3px;
  font-size: 10px;
  font-weight: 600;
  color: #7f8da2;
}

.category-legend {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.legend-item {
  position: relative;
  width: 100%;
  padding-right: 42px;
  border: none;
  background: transparent;
  text-align: left;
  font: inherit;
  color: inherit;
  cursor: pointer;
  transform-origin: left center;
  transition:
    transform 0.22s ease,
    opacity 0.22s ease;
}

.legend-item:hover,
.legend-item.active {
  transform: scale(1.03);
}

.legend-item:hover .legend-name,
.legend-item.active .legend-name {
  color: #1d2c44;
}

.legend-item:hover .legend-percent,
.legend-item.active .legend-percent {
  color: #3b6ef6;
  font-weight: 600;
}

.legend-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 12px;
}

.legend-name {
  color: #4c5a70;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.legend-dot {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-right: 4px;
}

.legend-amount {
  color: #1f2d43;
  font-weight: 600;
}

.legend-bar {
  height: 6px;
  border-radius: 99px;
  background: #eef1f6;
  overflow: hidden;
}

.legend-bar span {
  display: block;
  height: 100%;
  border-radius: 99px;
  transform-origin: left center;
  transition:
    width 0.3s ease,
    transform 0.22s ease,
    filter 0.22s ease;
}

.legend-item:hover .legend-bar span,
.legend-item.active .legend-bar span {
  transform: scaleY(1.4);
  filter: saturate(1.15);
}

.legend-percent {
  position: absolute;
  right: 0;
  bottom: -3px;
  font-size: 11px;
  color: #9aa6b7;
  width: 38px;
  text-align: right;
}

.trend-legend {
  display: flex;
  gap: 14px;
  font-size: 12px;
  color: #7d8a9e;
}

.trend-legend span {
  display: flex;
  align-items: center;
  gap: 6px;
}

.trend-legend i {
  width: 8px;
  height: 8px;
  border-radius: 3px;
}

.income-dot {
  background: #3b6ef6;
}

.expense-dot {
  background: #f59e0b;
}

.trend-chart {
  position: relative;
  height: 210px;
  display: flex;
  align-items: flex-end;
  gap: 10px;
  padding: 10px 4px 0;
  border-bottom: 1px solid #f0f3f8;
}

.trend-col {
  position: relative;
  flex: 1;
  height: 100%;
  display: flex;
  flex-direction: column;
  align-items: center;
  min-width: 0;
  border-radius: 10px;
  cursor: pointer;
  transition: background 0.22s ease;
}

.trend-col:hover {
  background: linear-gradient(180deg, rgba(59, 110, 246, 0.06), rgba(59, 110, 246, 0));
}

.trend-tooltip {
  position: absolute;
  top: -2px;
  left: 50%;
  z-index: 4;
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 8px 10px;
  border-radius: 10px;
  background: #1d2b44;
  color: #eef3fb;
  box-shadow: 0 10px 24px rgba(23, 35, 59, 0.22);
  font-size: 11px;
  white-space: nowrap;
  pointer-events: none;
  opacity: 0;
  visibility: hidden;
  transform: translate(-50%, 4px);
  transition:
    opacity 0.18s ease,
    transform 0.18s ease,
    visibility 0.18s;
}

.trend-tooltip strong {
  font-size: 11px;
  color: #dbe7ff;
}

.trend-tooltip span {
  display: flex;
  align-items: center;
  gap: 6px;
}

.trend-tooltip i {
  display: inline-block;
  width: 7px;
  height: 7px;
  border-radius: 2px;
}

.trend-tooltip .income-dot {
  background: #7ea2ff;
}

.trend-tooltip .expense-dot {
  background: #fbbf24;
}

.trend-col:hover .trend-tooltip {
  opacity: 1;
  visibility: visible;
  transform: translate(-50%, 0);
}

.bar-pair {
  height: 180px;
  width: 100%;
  display: flex;
  align-items: flex-end;
  justify-content: center;
  gap: 7px;
}

.bar {
  display: block;
  width: 15px;
  max-width: 18px;
  padding: 0;
  border: none;
  border-radius: 6px 6px 3px 3px;
  cursor: pointer;
  transform-origin: bottom center;
  transition:
    height 0.3s ease,
    transform 0.22s ease,
    filter 0.22s ease,
    opacity 0.22s ease;
}

.trend-col:hover .bar {
  transform: scaleX(1.22);
  filter: saturate(1.15);
}

.trend-col:hover .bar.income {
  filter: drop-shadow(0 4px 6px rgba(59, 110, 246, 0.25)) saturate(1.15);
}

.trend-col:hover .bar.expense {
  filter: drop-shadow(0 4px 6px rgba(245, 158, 11, 0.25)) saturate(1.15);
}

.trend-col:hover .bar:not(.current) {
  opacity: 0.95;
}

.bar.income {
  background: linear-gradient(180deg, #5b8dff, #3b6ef6);
}

.bar.expense {
  background: linear-gradient(180deg, #fcc35d, #f59e0b);
}

.bar:not(.current) {
  opacity: 0.55;
}

.trend-month {
  margin-top: 9px;
  font-size: 12px;
  color: #94a0b1;
}

.trend-month {
  transition:
    color 0.2s ease,
    transform 0.2s ease;
}

.trend-month.current {
  color: #2f61e8;
  font-weight: 700;
}

.trend-col:hover .trend-month {
  color: #1d2b44;
  font-weight: 700;
  transform: translateY(-1px);
}

.trend-col:hover .trend-month.current {
  color: #2f61e8;
}

.trend-foot {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed #eef1f6;
}

.trend-foot div {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.trend-foot span {
  font-size: 11px;
  color: #8e9bad;
}

.trend-foot strong {
  font-size: 16px;
  color: #1c2b45;
}

.trend-foot strong.income-text {
  color: #16a34a;
}

.trend-foot strong.expense-text {
  color: #ef4444;
}

.bottom-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.55fr) minmax(300px, 0.85fr);
  gap: 16px;
}

.bottom-grid > * {
  min-width: 0;
}

.bill-list {
  display: flex;
  flex-direction: column;
}

.bill-row {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 11px 0;
  border: none;
  border-bottom: 1px solid #f2f5f9;
  background: transparent;
  font: inherit;
  text-align: left;
  color: inherit;
  cursor: pointer;
}

.bill-row:hover {
  background: #fafcff;
}

.bill-row:first-child {
  padding-top: 0;
}

.bill-row:last-child {
  border-bottom: none;
  padding-bottom: 0;
}

.bill-icon {
  width: 38px;
  height: 38px;
  flex-shrink: 0;
  border-radius: 11px;
  display: grid;
  place-items: center;
  font-size: 18px;
}

.bill-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.bill-main strong {
  font-size: 13px;
  color: #26344b;
}

.bill-main span {
  font-size: 12px;
  color: #95a1b2;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.bill-amount {
  font-size: 14px;
  font-weight: 700;
  white-space: nowrap;
}

.ai-card {
  position: relative;
  overflow: hidden;
  background: linear-gradient(155deg, #f6f9ff 0%, #eef4ff 100%);
  border-color: #dce7ff;
}

.ai-card :deep(.el-card__body) {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  min-height: 100%;
  overflow: hidden;
}

.ai-glow {
  position: absolute;
  width: 190px;
  height: 190px;
  right: 0;
  top: -64px;
  border-radius: 50%;
  background: radial-gradient(circle, rgba(79, 124, 255, 0.2), transparent 68%);
  pointer-events: none;
}

.ai-head {
  display: flex;
  align-items: center;
  gap: 12px;
}

.ai-icon {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  color: #fff;
  background: linear-gradient(135deg, #3b6ef6, #38bdf8);
  box-shadow: 0 8px 18px rgba(59, 110, 246, 0.28);
}

.ai-head h3 {
  margin: 0;
  font-size: 16px;
  color: #1a2c4e;
}

.ai-head p {
  margin: 3px 0 0;
  font-size: 12px;
  color: #7c8fab;
}

.ai-bubble {
  margin-top: 16px;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 11px 13px;
  border-radius: 11px;
  background: #fff;
  border: 1px solid #e1ebff;
  color: #3c5b9a;
  font-size: 13px;
  font-weight: 600;
}

.ai-bubble .el-icon {
  color: #3b6ef6;
}

.ai-desc {
  margin: 10px 0 14px;
  font-size: 12px;
  line-height: 1.7;
  color: #7788a2;
}

.prompt-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.prompt-chip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 12px;
  border: 1px solid #dfe8fa;
  border-radius: 10px;
  background: rgba(255, 255, 255, 0.72);
  color: #40577e;
  font-size: 12px;
  text-align: left;
  cursor: pointer;
  transition: all 0.2s;
}

.prompt-chip:hover {
  border-color: #9ab5ff;
  background: #fff;
  color: #2f61e8;
  transform: translateX(2px);
}

.ai-btn {
  margin-top: 16px;
  width: 100%;
}

@media (max-width: 1200px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .chart-grid,
  .bottom-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 620px) {
  .stat-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }

  .stat-card {
    padding: 14px;
  }

  .stat-icon {
    width: 34px;
    height: 34px;
  }

  .stat-label {
    font-size: 12px;
  }

  .stat-value {
    margin-top: 12px;
    font-size: 19px;
  }

  .stat-hint {
    margin-top: 8px;
    font-size: 11px;
  }

  .category-body {
    flex-direction: column;
  }

  .category-legend {
    width: 100%;
  }

  .welcome-actions {
    width: 100%;
  }

  .month-select {
    flex: 1;
  }

  .trend-legend {
    display: none;
  }

  .trend-tooltip {
    top: 16px;
    gap: 3px;
    padding: 6px 8px;
    font-size: 10px;
  }

  .trend-col:first-child .trend-tooltip {
    left: 0;
    transform: translate(0, 4px);
  }

  .trend-col:first-child:hover .trend-tooltip {
    transform: translate(0, 0);
  }

  .trend-col:last-child .trend-tooltip {
    left: auto;
    right: 0;
    transform: translate(0, 4px);
  }

  .trend-col:last-child:hover .trend-tooltip {
    transform: translate(0, 0);
  }
}
</style>
