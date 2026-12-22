<script setup lang="ts">
import { computed, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ChatDotRound,
  Lock,
  Microphone,
  TrendCharts,
  User,
  Wallet,
} from '@element-plus/icons-vue'

import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()

const mode = ref<'login' | 'register'>('login')
const loading = ref(false)
const form = reactive({
  username: '',
  password: '',
  nickname: '',
  confirmPassword: '',
})

const submitText = computed(() => (mode.value === 'login' ? '登录并进入' : '注册并进入'))

const highlights = [
  { icon: ChatDotRound, title: 'AI 对话记账', desc: '一句话完成记账、查询与分析' },
  { icon: Microphone, title: '语音输入与播报', desc: '流式语音转写，回复可随时播报' },
  { icon: TrendCharts, title: '清晰的消费洞察', desc: '月度概览、分类占比与收支趋势' },
]

function switchMode(next: 'login' | 'register') {
  mode.value = next
  form.password = ''
  form.confirmPassword = ''
}

async function handleSubmit() {
  if (loading.value) return
  const username = form.username.trim()
  const password = form.password
  if (!username || !password) {
    ElMessage.warning('请输入用户名和密码')
    return
  }
  if (mode.value === 'register') {
    if (username.length < 3 || username.length > 30 || !/^[a-zA-Z0-9_-]+$/.test(username)) {
      ElMessage.warning('用户名需为 3~30 位字母、数字、下划线或短横线')
      return
    }
    if (!form.nickname.trim()) {
      ElMessage.warning('请输入昵称')
      return
    }
    if (password.length < 6 || password.length > 72) {
      ElMessage.warning('密码长度应为 6~72 位')
      return
    }
    if (password !== form.confirmPassword) {
      ElMessage.warning('两次输入的密码不一致')
      return
    }
  }

  loading.value = true
  try {
    if (mode.value === 'login') {
      await userStore.login(username, password)
    } else {
      await userStore.register({
        username,
        password,
        nickname: form.nickname.trim(),
      })
    }
    ElMessage.success(mode.value === 'login' ? '登录成功，欢迎回来' : '注册成功，已为你创建独立账户')
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/dashboard'
    await router.replace(redirect)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '操作失败，请稍后重试')
  } finally {
    loading.value = false
  }
}
</script>

<template>
  <div class="login-page">
    <section class="intro-panel">
      <div class="glow glow-a"></div>
      <div class="glow glow-b"></div>

      <div class="intro-content">
        <div class="brand">
          <div class="brand-logo">
            <el-icon :size="26"><Wallet /></el-icon>
          </div>
          <div>
            <strong>SmartLedger</strong>
            <span>智能记账 · 个人独立应用</span>
          </div>
        </div>

        <div class="intro-copy">
          <span class="eyebrow">AI-POWERED LEDGER</span>
          <h1>让每一笔收支，<br />都变得简单而清晰。</h1>
          <p>结合大语言模型、语音识别与语音合成，用一个懂你的记账助手，轻松管理个人财务。</p>
        </div>

        <div class="highlight-list">
          <div v-for="item in highlights" :key="item.title" class="highlight-item">
            <div class="highlight-icon">
              <el-icon :size="20"><component :is="item.icon" /></el-icon>
            </div>
            <div>
              <strong>{{ item.title }}</strong>
              <p>{{ item.desc }}</p>
            </div>
          </div>
        </div>

        <div class="intro-foot">每个账户的数据相互独立，仅自己可见</div>
      </div>
    </section>

    <section class="form-panel">
      <div class="form-card">
        <div class="form-head">
          <h2>{{ mode === 'login' ? '欢迎回来' : '创建你的账户' }}</h2>
          <p>{{ mode === 'login' ? '登录后继续管理你的个人账单' : '只需填写少量信息即可开始使用' }}</p>
        </div>

        <div class="mode-switch">
          <button type="button" :class="{ active: mode === 'login' }" @click="switchMode('login')">
            登录
          </button>
          <button type="button" :class="{ active: mode === 'register' }" @click="switchMode('register')">
            注册
          </button>
        </div>

        <el-form label-position="top" size="large" @submit.prevent="handleSubmit">
          <el-form-item label="用户名">
            <el-input v-model="form.username" :prefix-icon="User" placeholder="请输入用户名" clearable />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="昵称">
            <el-input v-model="form.nickname" :prefix-icon="User" placeholder="在应用内显示的昵称" maxlength="20" />
          </el-form-item>

          <el-form-item label="密码">
            <el-input
              v-model="form.password"
              :prefix-icon="Lock"
              type="password"
              placeholder="请输入密码"
              show-password
              @keydown.enter="handleSubmit"
            />
          </el-form-item>

          <el-form-item v-if="mode === 'register'" label="确认密码">
            <el-input
              v-model="form.confirmPassword"
              :prefix-icon="Lock"
              type="password"
              placeholder="请再次输入密码"
              show-password
              @keydown.enter="handleSubmit"
            />
          </el-form-item>

          <el-button type="primary" class="submit-btn" :loading="loading" @click="handleSubmit">
            {{ submitText }}
          </el-button>
        </el-form>

        <div class="demo-tip">
          <el-icon><ChatDotRound /></el-icon>
          <span>登录与注册由后端校验，每个账户的数据相互独立、仅自己可见。</span>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped>
.login-page {
  min-height: 100vh;
  display: grid;
  grid-template-columns: minmax(420px, 1.05fr) minmax(420px, 0.95fr);
  background: #f7f9fc;
}

.intro-panel {
  position: relative;
  overflow: hidden;
  color: #fff;
  background:
    radial-gradient(circle at 85% 15%, rgba(79, 124, 255, 0.32), transparent 36%),
    linear-gradient(150deg, #0a1628 0%, #0f2342 58%, #102d54 100%);
  display: flex;
  align-items: center;
  padding: 56px clamp(36px, 6vw, 84px);
}

.glow {
  position: absolute;
  border-radius: 50%;
  filter: blur(10px);
  opacity: 0.6;
  pointer-events: none;
}

.glow-a {
  width: 340px;
  height: 340px;
  right: -120px;
  bottom: -80px;
  background: radial-gradient(circle, rgba(56, 189, 248, 0.25), transparent 68%);
}

.glow-b {
  width: 220px;
  height: 220px;
  left: -90px;
  top: 24%;
  background: radial-gradient(circle, rgba(99, 102, 241, 0.25), transparent 68%);
}

.intro-content {
  position: relative;
  z-index: 1;
  max-width: 520px;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
}

.brand-logo {
  width: 46px;
  height: 46px;
  border-radius: 13px;
  display: grid;
  place-items: center;
  background: linear-gradient(135deg, #4f7cff, #38bdf8);
  box-shadow: 0 10px 28px rgba(56, 132, 255, 0.35);
}

.brand strong {
  display: block;
  font-size: 20px;
  letter-spacing: 0.3px;
}

.brand span {
  display: block;
  margin-top: 3px;
  font-size: 12px;
  color: #8da5c8;
}

.intro-copy {
  margin-top: 72px;
}

.eyebrow {
  display: inline-block;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 2.2px;
  color: #7fa6ff;
  margin-bottom: 16px;
}

.intro-copy h1 {
  margin: 0 0 20px;
  font-size: clamp(32px, 3.6vw, 48px);
  line-height: 1.25;
  font-weight: 800;
  letter-spacing: 0.3px;
}

.intro-copy p {
  margin: 0;
  max-width: 440px;
  font-size: 15px;
  line-height: 1.9;
  color: #a9bddb;
}

.highlight-list {
  margin-top: 44px;
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.highlight-item {
  display: flex;
  align-items: center;
  gap: 14px;
}

.highlight-icon {
  width: 40px;
  height: 40px;
  flex-shrink: 0;
  border-radius: 11px;
  display: grid;
  place-items: center;
  color: #9db9ff;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.08);
}

.highlight-item strong {
  display: block;
  font-size: 14px;
  color: #eaf1ff;
}

.highlight-item p {
  margin: 4px 0 0;
  font-size: 12px;
  color: #8ea5c8;
}

.intro-foot {
  margin-top: 48px;
  font-size: 12px;
  color: #6882a7;
}

.form-panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 36px 24px;
}

.form-card {
  width: min(400px, 100%);
  padding: 8px 0;
}

.form-head h2 {
  margin: 0;
  font-size: 28px;
  color: #17233b;
}

.form-head p {
  margin: 8px 0 0;
  font-size: 13px;
  color: #8a97ab;
}

.mode-switch {
  display: flex;
  gap: 6px;
  padding: 5px;
  margin: 26px 0 22px;
  border-radius: 12px;
  background: #edf1f7;
}

.mode-switch button {
  flex: 1;
  height: 38px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: #6c7a90;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s;
}

.mode-switch button.active {
  color: #2f61e8;
  background: #fff;
  box-shadow: 0 3px 10px rgba(23, 35, 59, 0.08);
}

.form-card :deep(.el-form-item__label) {
  color: #4a586e;
  font-weight: 600;
  font-size: 13px;
  margin-bottom: 4px;
}

.form-card :deep(.el-input__wrapper) {
  border-radius: 10px;
  box-shadow: 0 0 0 1px #dfe6f0 inset;
}

.submit-btn {
  width: 100%;
  height: 44px;
  margin-top: 6px;
  border-radius: 10px;
  font-weight: 600;
}

.demo-tip {
  margin-top: 22px;
  display: flex;
  gap: 8px;
  align-items: flex-start;
  padding: 12px 14px;
  border-radius: 10px;
  background: #f0f5ff;
  color: #5e7194;
  font-size: 12px;
  line-height: 1.6;
}

.demo-tip .el-icon {
  margin-top: 2px;
  color: #4f7cff;
  flex-shrink: 0;
}

@media (max-width: 900px) {
  .login-page {
    grid-template-columns: 1fr;
  }

  .intro-panel {
    display: none;
  }

  .form-panel {
    min-height: 100vh;
  }
}
</style>
