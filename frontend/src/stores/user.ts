import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import type { UserProfile } from '@/types'

const STORAGE_KEY = 'smartledger:user'

function loadProfile(): UserProfile | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    return raw ? (JSON.parse(raw) as UserProfile) : null
  } catch {
    return null
  }
}

export const useUserStore = defineStore('user', () => {
  const profile = ref<UserProfile | null>(loadProfile())

  const isLoggedIn = computed(() => profile.value !== null)
  const displayName = computed(() => profile.value?.nickname || profile.value?.username || '访客')

  function persist(): void {
    if (profile.value) {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(profile.value))
    } else {
      localStorage.removeItem(STORAGE_KEY)
    }
  }

  function login(username: string, nickname?: string): void {
    const trimmed = username.trim()
    profile.value = {
      id: 1,
      username: trimmed,
      nickname: nickname?.trim() || (trimmed === 'demo' ? '小周' : trimmed),
    }
    persist()
  }

  function logout(): void {
    profile.value = null
    persist()
  }

  return { profile, isLoggedIn, displayName, login, logout }
})
