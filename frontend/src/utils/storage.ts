const TOKEN_KEY = 'smartledger:token'
const USER_KEY = 'smartledger:user'

export const tokenStorage = {
  get(): string | null {
    try {
      return localStorage.getItem(TOKEN_KEY)
    } catch {
      return null
    }
  },
  set(token: string): void {
    try {
      localStorage.setItem(TOKEN_KEY, token)
    } catch {
      // 忽略存储不可用的情况
    }
  },
  clear(): void {
    try {
      localStorage.removeItem(TOKEN_KEY)
    } catch {
      // ignore
    }
  },
}

export const userStorage = {
  get<T>(): T | null {
    try {
      const raw = localStorage.getItem(USER_KEY)
      return raw ? (JSON.parse(raw) as T) : null
    } catch {
      return null
    }
  },
  set(value: unknown): void {
    try {
      localStorage.setItem(USER_KEY, JSON.stringify(value))
    } catch {
      // ignore
    }
  },
  clear(): void {
    try {
      localStorage.removeItem(USER_KEY)
    } catch {
      // ignore
    }
  },
}

export function clearAuthStorage(): void {
  tokenStorage.clear()
  userStorage.clear()
}
