import { createContext, useCallback, useContext, useEffect, useRef, useState } from 'react'
import type { PropsWithChildren } from 'react'
import { isAxiosError } from 'axios'
import { api } from './api'
import type { User } from './api'

type Session = { user: User; accessToken: string }
type State =
  | { status: 'restoring' | 'unavailable' | 'guest'; user: null }
  | { status: 'authenticated'; user: User }

type Auth = State & {
  login: (email: string, password: string) => Promise<void>
  logout: () => Promise<void>
  restore: () => void
}

type RequestSession = { epoch: string; userId: string; retried?: boolean }

declare module 'axios' {
  interface AxiosRequestConfig {
    ledgerflowSession?: RequestSession
  }
}

const AuthContext = createContext<Auth | null>(null)
const epochKey = 'ledgerflow:session-change'
const sessionHeaders = { 'X-LedgerFlow-Session': '1' }

function epoch() {
  return localStorage.getItem(epochKey) ?? ''
}

function sessionLock<T>(work: () => Promise<T>) {
  if (!navigator.locks) {
    return Promise.reject<T>(new Error('Sign-in requires Web Locks in a secure browser context. Use HTTPS or localhost.'))
  }
  return navigator.locks.request('ledgerflow:session-cookie', work)
}

export function AuthProvider({ children }: PropsWithChildren) {
  const [state, setState] = useState<State>({ status: 'restoring', user: null })
  const current = useRef<{ session: Session; epoch: string } | null>(null)
  const pending = useRef<{ epoch: string; promise: Promise<Session | null> } | null>(null)

  const setSession = useCallback((session: Session | null, version: string) => {
    current.current = session ? { session, epoch: version } : null
    setState(session ? { status: 'authenticated', user: session.user } : { status: 'guest', user: null })
  }, [])

  const refresh = useCallback((version: string) => {
    if (pending.current?.epoch === version) return pending.current.promise
    const promise = sessionLock(async () => {
      if (epoch() !== version) return null
      try {
        const { data } = await api.post<Session>('/auth/refresh', undefined, { headers: sessionHeaders })
        setSession(data, version)
        return data
      } catch (failure) {
        if (isAxiosError(failure) && failure.response?.status === 401) {
          setSession(null, version)
          return null
        }
        throw failure
      }
    }).finally(() => {
      if (pending.current?.promise === promise) pending.current = null
    })
    pending.current = { epoch: version, promise }
    return promise
  }, [setSession])

  const restore = useCallback(() => {
    current.current = null
    setState({ status: 'restoring', user: null })
    let version: string | undefined
    void Promise.resolve().then(() => {
      version = epoch()
      return refresh(version)
    }).catch(() => {
      if (version === undefined || epoch() === version) setState({ status: 'unavailable', user: null })
    })
  }, [refresh])

  useEffect(() => {
    const request = api.interceptors.request.use(config => {
      if (config.url?.startsWith('/auth/')) return config
      const active = current.current
      const original = config.ledgerflowSession
      if (original && (original.epoch !== epoch() || original.userId !== active?.session.user.id)) {
        throw new Error('The session changed. Review the operation before trying again.')
      }
      if (active && active.epoch === epoch()) {
        config.ledgerflowSession ??= { epoch: active.epoch, userId: active.session.user.id }
        config.headers.set('Authorization', `Bearer ${active.session.accessToken}`)
      }
      return config
    })
    const response = api.interceptors.response.use(undefined, async (failure: unknown) => {
      if (!isAxiosError(failure) || failure.response?.status !== 401) throw failure
      const config = failure.config
      const original = config?.ledgerflowSession
      if (!config || !original || original.retried || original.epoch !== epoch()) throw failure

      const active = current.current?.session
      const alreadyRenewed = active && config.headers.get('Authorization') !== `Bearer ${active.accessToken}`
      const renewed = alreadyRenewed ? active : await refresh(original.epoch)
      if (!renewed || renewed.user.id !== original.userId || original.epoch !== epoch()) throw failure
      config.ledgerflowSession = { ...original, retried: true }
      return api.request(config)
    })

    function sessionChanged(event: StorageEvent) {
      if (event.key === epochKey || event.key === null) restore()
    }
    window.addEventListener('storage', sessionChanged)
    restore()
    return () => {
      window.removeEventListener('storage', sessionChanged)
      api.interceptors.request.eject(request)
      api.interceptors.response.eject(response)
    }
  }, [refresh, restore])

  function publish(session: Session | null, previousVersion: string) {
    // This marker is only a coordination signal. It carries no credential or user data.
    const version = crypto.randomUUID()
    try {
      localStorage.setItem(epochKey, version)
      setSession(session, version)
    } catch (failure) {
      setSession(session, previousVersion)
      throw failure
    }
  }

  function login(email: string, password: string) {
    return sessionLock(async () => {
      const previousVersion = epoch()
      const { data } = await api.post<Session>('/auth/login', { email, password }, { headers: sessionHeaders })
      publish(data, previousVersion)
    })
  }

  function logout() {
    return sessionLock(async () => {
      const previousVersion = epoch()
      await api.post('/auth/logout', undefined, { headers: sessionHeaders })
      publish(null, previousVersion)
    })
  }

  return <AuthContext.Provider value={{ ...state, login, logout, restore }}>{children}</AuthContext.Provider>
}

export function useAuth() {
  const auth = useContext(AuthContext)
  if (!auth) throw new Error('AuthProvider is required.')
  return auth
}
