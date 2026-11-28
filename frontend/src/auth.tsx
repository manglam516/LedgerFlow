import { createContext, useContext, useEffect, useRef, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { isAxiosError } from 'axios'
import { api } from './api'
import type { User } from './api'

type Session = { user: User; token: string; expiresAt: number }
type Auth = { user: User | null; login: (email: string, password: string) => Promise<void>; logout: () => void }
const AuthContext = createContext<Auth | null>(null)

export function AuthProvider({ children }: PropsWithChildren) {
  const [session, setSession] = useState<Session | null>(null)
  const current = useRef<Session | null>(null)

  function logout() {
    current.current = null
    setSession(null)
  }

  useEffect(() => {
    const request = api.interceptors.request.use(config => {
      if (current.current && !config.url?.startsWith('/auth/')) {
        config.headers.set('Authorization', `Bearer ${current.current.token}`)
      }
      return config
    })
    const response = api.interceptors.response.use(undefined, (error: unknown) => {
      if (isAxiosError(error) && error.response?.status === 401 && current.current &&
          error.config?.headers.get('Authorization') === `Bearer ${current.current.token}`) logout()
      return Promise.reject(error)
    })
    return () => {
      api.interceptors.request.eject(request)
      api.interceptors.response.eject(response)
    }
  }, [])

  useEffect(() => {
    if (!session) return
    const timeout = window.setTimeout(logout, Math.max(0, session.expiresAt - Date.now()))
    return () => window.clearTimeout(timeout)
  }, [session])

  async function login(email: string, password: string) {
    const { data } = await api.post<{ accessToken: string; expiresIn: number }>('/auth/login', { email, password })
    const expiresAt = Date.now() + data.expiresIn * 1000
    const { data: user } = await api.get<User>('/users/me', {
      headers: { Authorization: `Bearer ${data.accessToken}` },
    })
    const next = { user, token: data.accessToken, expiresAt }
    current.current = next
    setSession(next)
  }

  return <AuthContext.Provider value={{ user: session?.user ?? null, login, logout }}>{children}</AuthContext.Provider>
}

export function useAuth() {
  const auth = useContext(AuthContext)
  if (!auth) throw new Error('AuthProvider is required.')
  return auth
}
