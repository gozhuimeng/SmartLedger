<script setup lang="ts">
import { ChatDotRound, Microphone, TrendCharts, Wallet } from '@element-plus/icons-vue'
import { ElMessage } from 'element-plus'

const features = [
  { title: '智能记账', description: '收支记录、分类管理与账单统计', icon: Wallet },
  { title: 'AI 助手', description: '基于 Spring AI 的对话式记账', icon: ChatDotRound },
  { title: '语音交互', description: '语音识别（ASR）与语音播报（TTS）', icon: Microphone },
  { title: '数据洞察', description: '消费趋势与财务报表', icon: TrendCharts },
]

function handleStart() {
  ElMessage.info('项目初始化完成，业务功能待开发')
}
</script>

<template>
  <main class="home">
    <el-card class="hero-card" shadow="hover">
      <div class="brand">
        <el-icon :size="44" color="#409eff"><Wallet /></el-icon>
        <div>
          <h1>SmartLedger</h1>
          <p>智能记账小工具</p>
        </div>
      </div>

      <el-alert
        title="前端项目初始化完成：Vue 3 + TypeScript + Vite + Element Plus"
        type="success"
        :closable="false"
        show-icon
      />

      <el-row :gutter="16" class="features">
        <el-col v-for="item in features" :key="item.title" :xs="24" :sm="12" :md="6">
          <el-card shadow="never" class="feature-card">
            <el-icon :size="28" color="#409eff"><component :is="item.icon" /></el-icon>
            <h3>{{ item.title }}</h3>
            <p>{{ item.description }}</p>
          </el-card>
        </el-col>
      </el-row>

      <div class="actions">
        <el-button type="primary" size="large" @click="handleStart">开始记账</el-button>
        <el-button size="large" tag="a" href="https://element-plus.org/zh-CN/" target="_blank">
          Element Plus 文档
        </el-button>
      </div>
    </el-card>
  </main>
</template>

<style scoped>
.home {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  box-sizing: border-box;
}

.hero-card {
  width: min(960px, 100%);
  border-radius: 16px;
}

.brand {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-bottom: 24px;
}

.brand h1 {
  margin: 0;
  font-size: 30px;
  color: #303133;
}

.brand p {
  margin: 4px 0 0;
  color: #909399;
}

.features {
  margin-top: 24px;
}

.feature-card {
  margin-bottom: 16px;
  text-align: center;
  border-radius: 12px;
  background: #f8fafc;
}

.feature-card h3 {
  margin: 12px 0 8px;
  font-size: 16px;
  color: #303133;
}

.feature-card p {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: #909399;
}

.actions {
  margin-top: 12px;
  display: flex;
  justify-content: center;
  gap: 12px;
  flex-wrap: wrap;
}
</style>
