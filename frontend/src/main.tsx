import { lazy, StrictMode, Suspense, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, Navigate, NavLink, Outlet, Route, Routes, useNavigate } from 'react-router-dom'
import { api, dateTime, errorMessage, money } from './api'
import type { Page, Transaction, Wallet } from './api'
import { AuthProvider, useAuth } from './auth'
import { PaymentForm } from './payments'
import { History, TransactionDetails, TransactionTable } from './transactions'
import { Heading, Result, useQuery } from './ui'
import './styles.css'

const AdminOverview = lazy(() => import('./admin'))
const Users = lazy(() => import('./admin').then(module => ({ default: module.Users })))
const Wallets = lazy(() => import('./admin').then(module => ({ default: module.Wallets })))
const ReconciliationPage = lazy(() => import('./admin').then(module => ({ default: module.ReconciliationPage })))

function Brand() {
  return <div className="brand"><span className="mark" aria-hidden="true"><i /><i /><i /></span><span>LedgerFlow</span></div>
}

function AuthForm({ register = false }: { register?: boolean }) {
  const { user, login } = useAuth()
  const navigate = useNavigate()
  const lock = useRef(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [registered, setRegistered] = useState(false)
  if (user) return <Navigate to="/" replace />

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (lock.current) return
    const form = new FormData(event.currentTarget)
    const email = String(form.get('email')).trim()
    const password = String(form.get('password'))
    setError('')
    lock.current = true
    setBusy(true)
    try {
      if (new TextEncoder().encode(password).length > 72) throw new Error('Password must be 72 UTF-8 bytes or fewer.')
      if (register) {
        const name = String(form.get('name')).trim()
        if (!name) throw new Error('Enter your name.')
        await api.post('/auth/register', { name, email, password })
        setRegistered(true)
      } else {
        await login(email, password)
        navigate('/', { replace: true })
      }
    } catch (failure) {
      setError(errorMessage(failure))
    } finally {
      lock.current = false
      setBusy(false)
    }
  }

  return <main className="auth-layout">
    <aside className="auth-cover"><Brand /><div>
      <div className="demo-tag">Simulated funds</div>
      <h1>Your digital wallet.</h1>
      <p>Add funds, send transfers, and track every transaction.</p>
    </div></aside>
    <section className="auth-content">
      {registered ? <div className="auth-form"><Heading title="Account created">Your wallet is ready.</Heading>
        <Link className="button primary" to="/login">Sign in</Link></div>
        : <form className="auth-form" onSubmit={submit}>
          <Heading title={register ? 'Create your account' : 'Sign in'} />
          <fieldset disabled={busy}>
            {register && <label>Full name<input name="name" autoComplete="name" maxLength={100} required /></label>}
            <label>Email address<input type="email" name="email" autoComplete="email" maxLength={254} required /></label>
            <label>Password<input type="password" name="password" autoComplete={register ? 'new-password' : 'current-password'}
              minLength={register ? 8 : undefined} maxLength={72} required /></label>
            {register && <small>Use at least 8 characters and at most 72 UTF-8 bytes.</small>}
            {error && <p role="alert" className="error">{error}</p>}
            <button className="primary">{busy ? 'Please wait…' : register ? 'Create account' : 'Sign in'}</button>
          </fieldset>
          <p>{register ? 'Already have an account?' : 'New to LedgerFlow?'}{' '}
            <Link to={register ? '/login' : '/register'}>{register ? 'Sign in' : 'Create an account'}</Link></p>
        </form>}
    </section>
  </main>
}

function Layout() {
  const { user, logout } = useAuth()
  const [signingOut, setSigningOut] = useState(false)
  const [signOutError, setSignOutError] = useState('')

  async function signOut() {
    setSigningOut(true)
    setSignOutError('')
    try {
      await logout()
    } catch {
      setSignOutError('Sign-out could not be confirmed. Please try again.')
    } finally {
      setSigningOut(false)
    }
  }

  if (!user) return <Navigate to="/login" replace />
  return <div className="workspace">
    <aside className="sidebar">
      <Brand />
      <nav aria-label="Wallet">
        <NavLink to="/" end>Overview</NavLink>
        <NavLink to="/top-up">Add funds</NavLink>
        <NavLink to="/transfer">Transfer</NavLink>
        <NavLink to="/transactions">Transactions</NavLink>
      </nav>
      {user.role === 'ADMIN' && <nav aria-label="Administration">
        <div className="nav-heading">Administration</div>
        <NavLink to="/admin" end>Analytics</NavLink>
        <NavLink to="/admin/users">Users</NavLink>
        <NavLink to="/admin/wallets">Wallets</NavLink>
        <NavLink to="/admin/transactions">Ledger transactions</NavLink>
        <NavLink to="/admin/reconciliation">Reconciliation</NavLink>
      </nav>}
    </aside>
    <div className="workspace-content">
      <header className="topbar">
        <span className="demo-tag">Simulated funds</span>
        <div className="account"><span className="account-name">{user.name}</span><button disabled={signingOut} onClick={signOut}>{signingOut ? 'Signing out…' : 'Sign out'}</button></div>
      </header>
      <main className="main-content">
        {signOutError && <p role="alert" className="error">{signOutError}</p>}
        <Suspense fallback={<div className="panel loading" role="status">Loading…</div>}><Outlet /></Suspense>
      </main>
    </div>
  </div>
}

function AdminOnly() {
  const { user } = useAuth()
  return user?.role === 'ADMIN' ? <Outlet /> : <Navigate to="/" replace />
}

function Dashboard() {
  const { user } = useAuth()
  const wallet = useQuery<Wallet>('/wallets/me')
  const transactions = useQuery<Page<Transaction>>('/transactions', { size: 5 })
  const [clipboard, setClipboard] = useState('')
  return <>
    <Heading title="Wallet overview">Welcome, {user?.name}.</Heading>
    <section aria-label="Wallet balance">
      <Result source={wallet}>{data => <div className="balance panel">
        <div className="balance-main"><span>Available balance</span><strong>{money(data.balancePaise)}</strong><small>{data.currency} · Updated {dateTime(data.updatedAt)}</small></div>
        <div className="actions">
          <Link className="button primary" to="/top-up">Add funds</Link>
          <Link className="button" to="/transfer">Transfer</Link>
        </div>
        <div className="wallet-id">
          <span>Wallet ID <span className="mono">{data.id}</span></span>
          <button onClick={async () => {
            try { await navigator.clipboard.writeText(data.id); setClipboard('Wallet ID copied.') }
            catch { setClipboard('Select the wallet ID to copy it.') }
          }}>Copy ID</button>
          {clipboard && <small role="status">{clipboard}</small>}
        </div>
      </div>}</Result>
    </section>
    <section className="panel table-panel">
      <div className="section-head table-heading"><h2>Recent transactions</h2><Link to="/transactions">View history</Link></div>
      <Result source={transactions}>{data => <TransactionTable items={data.items} walletId={wallet.query.state === 'ready' ? wallet.query.data.id : undefined} />}</Result>
    </section>
  </>
}

function SessionRoutes() {
  const { status, restore } = useAuth()
  if (status === 'restoring') return <main className="main-content">
    <div className="panel loading" role="status">Restoring your session…</div>
  </main>
  if (status === 'unavailable') return <main className="main-content">
    <div className="panel form-panel">
      <p role="alert" className="error">{navigator.locks
        ? 'Could not restore your session. Check your connection and try again.'
        : 'Session restoration requires a browser with Web Locks on HTTPS or localhost.'}</p>
      <div><button onClick={restore}>Try again</button></div>
    </div>
  </main>
  return <Routes>
    <Route path="/login" element={<AuthForm key="login" />} />
    <Route path="/register" element={<AuthForm key="register" register />} />
    <Route element={<Layout />}>
      <Route index element={<Dashboard />} />
      <Route path="/top-up" element={<PaymentForm key="top-up" />} />
      <Route path="/transfer" element={<PaymentForm key="transfer" transfer />} />
      <Route path="/transactions" element={<History />} />
      <Route path="/transactions/:id" element={<TransactionDetails />} />
      <Route element={<AdminOnly />}>
        <Route path="/admin" element={<AdminOverview />} />
        <Route path="/admin/users" element={<Users />} />
        <Route path="/admin/wallets" element={<Wallets />} />
        <Route path="/admin/transactions" element={<History key="admin-history" admin />} />
        <Route path="/admin/reconciliation" element={<ReconciliationPage />} />
      </Route>
      <Route path="*" element={<><Heading title="Page not found" /><Link to="/">Wallet overview</Link></>} />
    </Route>
  </Routes>
}

function App() {
  return <BrowserRouter><AuthProvider><SessionRoutes /></AuthProvider></BrowserRouter>
}

createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>)
