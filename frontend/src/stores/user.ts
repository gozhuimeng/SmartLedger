import { computed, ref } from 'vue'
import { defineStore } from 'pinia'

import { authApi } from '@/api'
import type { UserProfile } from '@/types'
import { clearAuthStorage, tokenStorage, userStorage } from '@/utils/storage'

function loadProfile(): UserProfile | null {
  return userStorage.get<UserProfile>()
}

export const useUserStore = defineStore('user', () => {
  const token = ref<string | null>(tokenStorage.get())
  const profile = ref<UserProfile | null>(token.value ? loadProfile() : null)

  const isLoggedIn = computed(() => Boolean(token.value))
  const displayName = computed(() => profile.value?.nickname || profile.value?.username || '用户')

  function persist(): void {
    if (token.value) {
      tokenStorage.set(token.value)
    } else {
      tokenStorage.clear()
    }
    if (profile.value) {
      userStorage.set(profile.value)
    } else {
      userStorage.clear()
    }
  }

  function applyAuth(nextToken: string, user: UserProfile): void {
    token.value = nextToken
    profile.value = user
    persist()
  }

  async function login(username: string, password: string): Promise<UserProfile> {
    const result = await authApi.login(username, password)
    applyAuth(result.token, result.user)
    return result.user
  }

  async function register(payload: {
    username: string
    password: string
    nickname: string
  }): Promise<UserProfile> {
    const result = await authApi.register(payload)
    applyAuth(result.token, result.user)
    return result.user
  }

  async function fetchProfile(): Promise<UserProfile | null> {
    if (!token.value) return null
    try {
      const user = await authApi.me()
      profile.value = user
      userStorage.set(user)
      return user
    } catch (error) {
      logout()
      throw error
    }
  }

  function logout(): void {
    token.value = null
    profile.value = null
    clearAuthStorage()
  }

  return { token, profile, isLoggedIn, displayName, login, register, fetchProfile, logout }
})
