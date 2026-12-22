<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ChatDotRound,
  CollectionTag,
  Menu,
  Odometer,
  SwitchButton,
  Tickets,
  Wallet,
} from '@element-plus/icons-vue'

import { useLedgerStore } from '@/stores/ledger'
import { useUserStore } from '@/stores/user'

const route = useRoute()
const router = useRouter()
const userStore = useUserStore()
const ledgerStore = useLedgerStore()

const mobileNavOpen = ref(false)

const navItems = [
  { path: '/dashboard', label: '概览', desc: '数据看板', icon: Odometer },
  { path: '/bills', label: '账单', desc: '收支明细', icon: Tickets },
  { path: '/categories', label: '分类', desc: '分类管理', icon: CollectionTag },
  { path: '/assistant', label: 'AI 助手', desc: '智能记账', icon: ChatDotRound },
]

const pageTitle = computed(() => (route.meta.title as string) || 'SmartLedger')
const pageSubtitle = computed(() => (route.meta.subtitle as string) || '')
const avatarText = computed(() => userStore.displayName.slice(0, 1).toUpperCase())

watch(
  () => route.fullPath,
  () => {
    mobileNavOpen.value = false
  },
)

function handleCommand(command: string) {
  if (command === 'logout') {
    userStore.logout()
    ledgerStore.clear()
    ElMessage.success('已退出登录')
    router.replace('/login')
  }
}
</script>

<template>
  <div class="app-shell">
    <aside class="sidebar">
      <div class="brand">
        <div class="brand-logo">
          <el-icon :size="24"><Wallet /></el-icon>
        </div>
        <div class="brand-text">
          <strong>SmartLedger</strong>
          <span>智能记账</span>
        </div>
      </div>

      <div class="nav-label">工作台</div>
      <el-menu :default-active="route.path" router class="side-menu">
        <el-menu-item v-for="item in navItems" :key="item.path" :index="item.path">
          <el-icon><component :is="item.icon" /></el-icon>
          <div class="menu-copy">
            <span>{{ item.label }}</span>
            <small>{{ item.desc }}</small>
          </div>
        </el-menu-item>
      </el-menu>

      <div class="sidebar-foot">
        <div class="foot-card">
          <div class="foot-icon">
            <el-icon :size="18"><ChatDotRound /></el-icon>
          </div>
          <strong>试试语音记账</strong>
          <p>对 AI 助手说“昨天午饭 28 元”，自动生成记账草稿。</p>
          <el-button size="small" class="foot-btn" @click="router.push('/assistant')">
            打开助手
          </el-button>
        </div>
        <div class="prototype-tip">数据已接入后端 · 账户相互隔离</div>
      </div>
    </aside>

    <el-drawer v-model="mobileNavOpen" direction="ltr" size="260px" :with-header="false" class="mobile-drawer">
      <div class="mobile-nav">
        <div class="brand">
          <div class="brand-logo">
            <el-icon :size="24"><Wallet /></el-icon>
          </div>
          <div class="brand-text">
            <strong>SmartLedger</strong>
            <span>智能记账</span>
          </div>
        </div>
        <el-menu :default-active="route.path" router class="side-menu">
          <el-menu-item v-for="item in navItems" :key="item.path" :index="item.path">
            <el-icon><component :is="item.icon" /></el-icon>
            <div class="menu-copy">
              <span>{{ item.label }}</span>
              <small>{{ item.desc }}</small>
            </div>
          </el-menu-item>
        </el-menu>
      </div>
    </el-drawer>

    <div class="main-area">
      <header class="topbar">
        <div class="topbar-left">
          <el-button class="nav-trigger" circle :icon="Menu" @click="mobileNavOpen = true" />
          <div>
            <h1>{{ pageTitle }}</h1>
            <p>{{ pageSubtitle }}</p>
          </div>
        </div>

        <div class="topbar-right">
          <el-tag round effect="plain" class="prototype-tag">服务已连接</el-tag>
          <el-dropdown trigger="click" @command="handleCommand">
            <div class="user-chip">
              <div class="avatar">{{ avatarText }}</div>
              <div class="user-meta">
                <strong>{{ userStore.displayName }}</strong>
                <span>个人账户</span>
              </div>
            </div>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item disabled>当前账户：{{ userStore.profile?.username }}</el-dropdown-item>
                <el-dropdown-item divided command="logout" :icon="SwitchButton">
                  退出登录
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </header>

      <main class="content">
        <router-view v-slot="{ Component }">
          <transition name="page-fade" mode="out-in">
            <component :is="Component" />
          </transition>
        </router-view>
      </main>
    </div>
  </div>
</template>

<style scoped>
.app-shell {
  display: flex;
  min-height: 100vh;
  background: #f5f7fb;
}

.sidebar {
  width: 240px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  padding: 24px 16px 18px;
  background: linear-gradient(180deg, #0d1a2f 0%, #10223d 55%, #0b1729 100%);
  color: #fff;
  position: sticky;
  top: 0;
  height: 100vh;
  box-sizing: border-box;
}

.brand {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 0 8px 24px;
}

.brand-logo {
  width: 42px;
  height: 42px;
  border-radius: 12px;
  background: linear-gradient(135deg, #4f7cff, #38bdf8);
  display: grid;
  place-items: center;
  color: #fff;
  box-shadow: 0 8px 20px rgba(56, 132, 255, 0.35);
}

.brand-text {
  display: flex;
  flex-direction: column;
  line-height: 1.2;
}

.brand-text strong {
  font-size: 18px;
  letter-spacing: 0.2px;
}

.brand-text span {
  margin-top: 4px;
  font-size: 12px;
  color: #8ea5c4;
}

.nav-label {
  padding: 0 12px 8px;
  font-size: 11px;
  letter-spacing: 1.5px;
  color: #6f86a6;
}

.side-menu {
  border-right: none;
  background: transparent;
}

.side-menu :deep(.el-menu-item) {
  height: 54px;
  line-height: 1.2;
  margin-bottom: 6px;
  border-radius: 12px;
  color: #a8b8cf;
  padding: 0 12px;
}

.side-menu :deep(.el-menu-item .el-icon) {
  font-size: 19px;
  margin-right: 10px;
}

.side-menu :deep(.el-menu-item:hover) {
  background: rgba(255, 255, 255, 0.07);
  color: #fff;
}

.side-menu :deep(.el-menu-item.is-active) {
  color: #fff;
  background: linear-gradient(95deg, #3b6ef6, #4d8cff);
  box-shadow: 0 8px 20px rgba(46, 104, 255, 0.35);
}

.menu-copy {
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.menu-copy span {
  font-size: 14px;
  font-weight: 600;
}

.menu-copy small {
  font-size: 11px;
  opacity: 0.72;
}

.sidebar-foot {
  margin-top: auto;
}

.foot-card {
  padding: 14px;
  border-radius: 14px;
  background: rgba(255, 255, 255, 0.06);
  border: 1px solid rgba(255, 255, 255, 0.08);
}

.foot-icon {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  display: grid;
  place-items: center;
  background: rgba(79, 124, 255, 0.25);
  color: #8fb2ff;
  margin-bottom: 10px;
}

.foot-card strong {
  display: block;
  font-size: 13px;
  margin-bottom: 6px;
}

.foot-card p {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 1.6;
  color: #93a8c5;
}

.foot-btn {
  width: 100%;
  border: none;
  background: rgba(255, 255, 255, 0.12);
  color: #fff;
}

.foot-btn:hover {
  background: rgba(255, 255, 255, 0.2);
  color: #fff;
}

.prototype-tip {
  margin-top: 12px;
  text-align: center;
  font-size: 11px;
  color: #627996;
}

.main-area {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.topbar {
  height: 76px;
  flex-shrink: 0;
  padding: 0 28px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(12px);
  border-bottom: 1px solid #e8edf5;
  position: sticky;
  top: 0;
  z-index: 20;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.topbar-left h1 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: #17233b;
}

.topbar-left p {
  margin: 4px 0 0;
  font-size: 12px;
  color: #8a97ab;
}

.nav-trigger {
  display: none;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 14px;
}

.prototype-tag {
  border-color: #cfdcff;
  color: #3b6ef6;
  background: #f3f7ff;
}

.user-chip {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 5px 10px 5px 5px;
  border-radius: 999px;
  cursor: pointer;
  transition: background 0.2s;
}

.user-chip:hover {
  background: #f1f5fb;
}

.avatar {
  width: 36px;
  height: 36px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  font-weight: 700;
  color: #fff;
  background: linear-gradient(135deg, #4f7cff, #38bdf8);
}

.user-meta {
  display: flex;
  flex-direction: column;
  line-height: 1.25;
}

.user-meta strong {
  font-size: 13px;
  color: #1f2d43;
}

.user-meta span {
  font-size: 11px;
  color: #95a1b3;
}

.content {
  flex: 1;
  padding: 24px 28px 32px;
  min-width: 0;
}

.mobile-nav {
  height: 100vh;
  min-height: 100%;
  padding: 24px 16px;
  overflow-y: auto;
  color: #fff;
  background: linear-gradient(180deg, #0d1a2f 0%, #10223d 55%, #0b1729 100%);
}

.mobile-nav .brand-text strong {
  color: #fff;
}

.page-fade-enter-active,
.page-fade-leave-active {
  transition:
    opacity 0.18s ease,
    transform 0.18s ease;
}

.page-fade-enter-from {
  opacity: 0;
  transform: translateY(6px);
}

.page-fade-leave-to {
  opacity: 0;
}

@media (max-width: 960px) {
  .sidebar {
    display: none;
  }

  .nav-trigger {
    display: inline-flex;
  }

  .topbar {
    padding: 0 16px;
  }

  .content {
    padding: 18px 16px 28px;
  }

  .topbar-left p,
  .prototype-tag {
    display: none;
  }
}
</style>
