<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { Delete, EditPen, Plus } from '@element-plus/icons-vue'

import { useLedgerStore } from '@/stores/ledger'
import type { Category, TxType } from '@/types'

const ledger = useLedgerStore()
const loading = ref(false)
const saving = ref(false)

const activeType = ref<TxType>(1)
const shownCategories = computed(() => ledger.categories.filter((item) => item.type === activeType.value))

const expenseCount = computed(() => ledger.categories.filter((item) => item.type === 1).length)
const incomeCount = computed(() => ledger.categories.filter((item) => item.type === 2).length)

const emojiOptions = [
  '🍜', '🍔', '☕', '🛒', '🛍️', '🚇', '🚕', '🏠', '💡', '🎮',
  '🎬', '💊', '🏥', '📚', '✈️', '🐱', '🎁', '📦', '💰', '💼',
  '📈', '✨', '🎵', '🏋️',
]

const colorOptions = [
  '#f97316', '#ef4444', '#ec4899', '#8b5cf6', '#6366f1', '#3b82f6',
  '#06b6d4', '#14b8a6', '#22c55e', '#84cc16', '#f59e0b', '#64748b',
]

const dialogVisible = ref(false)
const editingId = ref<number | null>(null)
const formRef = ref<FormInstance>()
const form = reactive({
  name: '',
  type: 1 as TxType,
  icon: '🍜',
  color: '#f97316',
})

const rules: FormRules = {
  name: [
    { required: true, message: '请输入分类名称', trigger: 'blur' },
    { min: 1, max: 10, message: '分类名称为 1~10 个字符', trigger: 'blur' },
  ],
}

function openCreate() {
  editingId.value = null
  Object.assign(form, {
    name: '',
    type: activeType.value,
    icon: activeType.value === 1 ? '🍜' : '💰',
    color: activeType.value === 1 ? '#f97316' : '#22c55e',
  })
  dialogVisible.value = true
  nextTick(() => formRef.value?.clearValidate())
}

function openEdit(category: Category) {
  if (category.preset) return
  editingId.value = category.id
  Object.assign(form, {
    name: category.name,
    type: category.type,
    icon: category.icon,
    color: category.color,
  })
  dialogVisible.value = true
  nextTick(() => formRef.value?.clearValidate())
}

async function submitForm() {
  if (saving.value) return
  const valid = await formRef.value?.validate().catch(() => false)
  if (!valid) return

  const payload = {
    name: form.name.trim(),
    type: form.type,
    icon: form.icon,
    color: form.color,
  }

  const duplicate = ledger.categories.some(
    (item) =>
      item.type === payload.type &&
      item.name === payload.name &&
      item.id !== editingId.value,
  )
  if (duplicate) {
    ElMessage.warning('同类型下已存在同名分类')
    return
  }

  saving.value = true
  try {
    if (editingId.value !== null) {
      await ledger.updateCategory(editingId.value, payload)
      ElMessage.success('分类已更新')
    } else {
      await ledger.addCategory(payload)
      ElMessage.success('分类已创建')
      activeType.value = payload.type
    }
    dialogVisible.value = false
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '保存分类失败')
  } finally {
    saving.value = false
  }
}

async function handleDelete(category: Category) {
  if (category.preset) {
    ElMessage.warning('系统预置分类不可删除')
    return
  }
  if (category.billCount > 0) {
    ElMessage.warning(`该分类下已有 ${category.billCount} 笔账单，请先调整或删除相关账单`)
    return
  }

  try {
    await ElMessageBox.confirm(`确认删除自定义分类「${category.name}」吗？`, '删除分类', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }

  try {
    await ledger.removeCategory(category.id)
    ElMessage.success('分类已删除')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除分类失败')
  }
}

async function loadCategories() {
  loading.value = true
  try {
    await ledger.fetchCategories(true)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '加载分类失败')
  } finally {
    loading.value = false
  }
}

onMounted(loadCategories)
</script>

<template>
  <div class="page categories-page">
    <section class="category-toolbar">
      <div class="type-tabs">
        <button type="button" :class="{ active: activeType === 1 }" @click="activeType = 1">
          <span class="tab-dot expense"></span>
          支出分类
          <small>{{ expenseCount }}</small>
        </button>
        <button type="button" :class="{ active: activeType === 2 }" @click="activeType = 2">
          <span class="tab-dot income"></span>
          收入分类
          <small>{{ incomeCount }}</small>
        </button>
      </div>
      <el-button type="primary" :icon="Plus" @click="openCreate">新增分类</el-button>
    </section>

    <div class="category-tip">
      <span class="tip-badge">说明</span>
      <span>系统预置分类不可编辑或删除；自定义分类在删除前需先清空该分类下的账单。</span>
    </div>

    <section v-loading="loading" class="category-grid">
      <div v-for="item in shownCategories" :key="item.id" class="category-card panel-card">
        <div class="category-top">
          <div
            class="category-emoji"
            :style="{ background: `${item.color}1f`, boxShadow: `0 8px 18px ${item.color}22` }"
          >
            {{ item.icon }}
          </div>
          <el-tag :type="item.preset ? 'info' : 'primary'" effect="plain" size="small" round>
            {{ item.preset ? '系统预置' : '自定义' }}
          </el-tag>
        </div>

        <div class="category-info">
          <h3>{{ item.name }}</h3>
          <p>
            {{ ledger.categoryBillCount(item.id) }} 笔账单 ·
            {{ item.type === 1 ? '支出' : '收入' }}
          </p>
        </div>

        <div class="category-color-bar" :style="{ background: item.color }"></div>

        <div v-if="!item.preset" class="category-actions">
          <el-button size="small" :icon="EditPen" @click="openEdit(item)">编辑</el-button>
          <el-button size="small" type="danger" plain :icon="Delete" @click="handleDelete(item)">
            删除
          </el-button>
        </div>
        <div v-else class="category-lock">系统维护，不可修改</div>
      </div>

      <button type="button" class="add-category-card" @click="openCreate">
        <span class="add-circle">
          <el-icon :size="22"><Plus /></el-icon>
        </span>
        <strong>新增{{ activeType === 1 ? '支出' : '收入' }}分类</strong>
        <span>自定义名称、图标和颜色</span>
      </button>
    </section>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId !== null ? '编辑分类' : '新增分类'"
      width="min(480px, 92vw)"
      destroy-on-close
    >
      <el-form ref="formRef" :model="form" :rules="rules" label-position="top" @submit.prevent="submitForm">
        <el-form-item label="分类名称" prop="name">
          <el-input v-model="form.name" maxlength="10" show-word-limit placeholder="例如：宠物、旅行" />
        </el-form-item>

        <el-form-item label="收支类型">
          <el-radio-group v-model="form.type" :disabled="editingId !== null">
            <el-radio-button :value="1">支出</el-radio-button>
            <el-radio-button :value="2">收入</el-radio-button>
          </el-radio-group>
        </el-form-item>

        <el-form-item label="选择图标">
          <div class="emoji-grid">
            <button
              v-for="emoji in emojiOptions"
              :key="emoji"
              type="button"
              class="emoji-option"
              :class="{ active: form.icon === emoji }"
              @click="form.icon = emoji"
            >
              {{ emoji }}
            </button>
          </div>
        </el-form-item>

        <el-form-item label="主题颜色">
          <div class="color-row">
            <button
              v-for="color in colorOptions"
              :key="color"
              type="button"
              class="color-option"
              :class="{ active: form.color === color }"
              :style="{ background: color }"
              :aria-label="color"
              @click="form.color = color"
            ></button>
          </div>
        </el-form-item>

        <div class="category-preview" :style="{ background: `${form.color}12`, borderColor: `${form.color}33` }">
          <span class="preview-icon" :style="{ background: `${form.color}22` }">{{ form.icon }}</span>
          <div>
            <strong>{{ form.name || '分类预览' }}</strong>
            <small>{{ form.type === 1 ? '支出分类' : '收入分类' }}</small>
          </div>
        </div>
      </el-form>

      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="submitForm">
          {{ editingId !== null ? '保存修改' : '创建分类' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.category-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.type-tabs {
  display: inline-flex;
  padding: 5px;
  gap: 4px;
  border-radius: 12px;
  background: #e9eef6;
}

.type-tabs button {
  display: flex;
  align-items: center;
  gap: 7px;
  height: 38px;
  padding: 0 16px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: #65748c;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s;
}

.type-tabs button.active {
  background: #fff;
  color: #1f2f4a;
  box-shadow: 0 3px 10px rgba(23, 35, 59, 0.08);
}

.type-tabs small {
  min-width: 20px;
  height: 20px;
  padding: 0 6px;
  border-radius: 99px;
  display: grid;
  place-items: center;
  background: rgba(100, 116, 139, 0.12);
  font-size: 11px;
  font-weight: 700;
}

.type-tabs button.active small {
  background: #eef3ff;
  color: #3b6ef6;
}

.tab-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}

.tab-dot.expense {
  background: #ef4444;
}

.tab-dot.income {
  background: #16a34a;
}

.category-tip {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 14px;
  border-radius: 12px;
  background: #f0f5ff;
  border: 1px solid #dde8ff;
  font-size: 12px;
  color: #607394;
  line-height: 1.6;
}

.tip-badge {
  flex-shrink: 0;
  padding: 2px 8px;
  border-radius: 6px;
  background: #3b6ef6;
  color: #fff;
  font-size: 11px;
  font-weight: 600;
}

.category-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 16px;
}

.category-card {
  position: relative;
  padding: 18px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  transition:
    transform 0.2s,
    box-shadow 0.2s;
}

.category-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 12px 26px rgba(23, 35, 59, 0.07);
}

.category-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.category-emoji {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  display: grid;
  place-items: center;
  font-size: 24px;
}

.category-info {
  margin-top: 14px;
}

.category-info h3 {
  margin: 0;
  font-size: 16px;
  color: #1c2b45;
}

.category-info p {
  margin: 5px 0 0;
  font-size: 12px;
  color: #8d9aad;
}

.category-color-bar {
  height: 3px;
  width: 34px;
  border-radius: 99px;
  margin-top: 14px;
  opacity: 0.85;
}

.category-actions {
  display: flex;
  gap: 8px;
  margin-top: 14px;
}

.category-actions .el-button {
  flex: 1;
  margin-left: 0;
}

.category-lock {
  margin-top: 14px;
  padding: 6px 0;
  font-size: 12px;
  color: #a1acbb;
}

.add-category-card {
  min-height: 200px;
  border: 1.5px dashed #cbd6e8;
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.55);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: #7c8da6;
  cursor: pointer;
  transition: all 0.2s;
}

.add-category-card:hover {
  border-color: #7da0ff;
  background: #f5f8ff;
  color: #3b6ef6;
}

.add-category-card strong {
  font-size: 14px;
  color: #405272;
}

.add-category-card span:last-child {
  font-size: 12px;
  color: #9aa7b8;
}

.add-circle {
  width: 42px;
  height: 42px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  background: #eef3ff;
  color: #3b6ef6;
}

.emoji-grid {
  display: grid;
  grid-template-columns: repeat(8, 1fr);
  gap: 7px;
  width: 100%;
}

.emoji-option {
  height: 36px;
  border: 1px solid #e8edf5;
  border-radius: 9px;
  background: #fff;
  font-size: 18px;
  cursor: pointer;
  transition: all 0.15s;
}

.emoji-option:hover {
  border-color: #aac0ff;
  background: #f5f8ff;
}

.emoji-option.active {
  border-color: #3b6ef6;
  background: #eef3ff;
  box-shadow: 0 0 0 2px rgba(59, 110, 246, 0.12);
}

.color-row {
  display: flex;
  flex-wrap: wrap;
  gap: 9px;
}

.color-option {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  border: 2px solid #fff;
  padding: 0;
  cursor: pointer;
  box-shadow: 0 0 0 1px #e5eaf2;
  transition: transform 0.15s;
}

.color-option:hover {
  transform: scale(1.1);
}

.color-option.active {
  box-shadow: 0 0 0 2px #3b6ef6;
  transform: scale(1.08);
}

.category-preview {
  display: flex;
  align-items: center;
  gap: 11px;
  padding: 12px 14px;
  border: 1px solid;
  border-radius: 12px;
}

.preview-icon {
  width: 40px;
  height: 40px;
  border-radius: 11px;
  display: grid;
  place-items: center;
  font-size: 20px;
}

.category-preview strong {
  display: block;
  font-size: 14px;
  color: #23324a;
}

.category-preview small {
  font-size: 11px;
  color: #8b98aa;
}

@media (max-width: 700px) {
  .category-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
    gap: 12px;
  }

  .category-card {
    padding: 14px;
  }

  .category-emoji {
    width: 42px;
    height: 42px;
    font-size: 21px;
  }

  .category-actions {
    flex-direction: column;
    gap: 6px;
  }

  .add-category-card {
    min-height: 180px;
    padding: 12px;
    text-align: center;
  }

  .emoji-grid {
    grid-template-columns: repeat(6, 1fr);
  }
}

@media (max-width: 420px) {
  .category-toolbar {
    align-items: stretch;
  }

  .type-tabs {
    width: 100%;
  }

  .type-tabs button {
    flex: 1;
    justify-content: center;
    padding: 0 8px;
  }

  .category-toolbar > .el-button {
    width: 100%;
  }
}
</style>
