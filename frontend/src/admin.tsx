import { useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { dateTime, money, parseRupees, uuidPattern } from './api'
import type { AdminWallet, Analytics, Discrepancy, Page, Reconciliation, User } from './api'
import { Heading, Pager, Result, Table, useQuery } from './ui'

export default function AdminOverview() {
  const source = useQuery<Analytics>('/admin/analytics')
  return <>
    <Heading title="Admin overview">All-time activity across LedgerFlow wallets.</Heading>
    <Result source={source}>{data => {
      const activity = [
        { label: 'Top-ups', ...data.topUps },
        { label: 'Transfers', ...data.transfers },
        { label: 'Reversals', ...data.reversals },
      ]
      return <>
        <div className="stats-grid">
          {[
            ['Users', data.totalUsers.toLocaleString()],
            ['Wallets', data.totalWallets.toLocaleString()],
            ['Posted transactions', data.totalTransactions.toLocaleString()],
            ['Wallet liabilities', money(data.totalWalletBalancePaise)],
            ['Gross payment volume', money(data.grossPaymentVolumePaise)],
            ['Net payment volume', money(data.netPaymentVolumePaise)],
          ].map(([label, value]) => <div className="panel stat" key={label}><span>{label}</span><strong>{value}</strong></div>)}
        </div>
        <section className="panel">
          <h2>Transactions by type</h2>
          <div className="chart">
            <ResponsiveContainer width="100%" height="100%">
              <BarChart data={activity} margin={{ left: 0, right: 12, top: 12 }}>
                <CartesianGrid strokeDasharray="4 4" vertical={false} stroke="#e1ebe5" />
                <XAxis dataKey="label" tickLine={false} axisLine={false} />
                <YAxis width={44} allowDecimals={false} tickLine={false} axisLine={false} />
                <Tooltip />
                <Bar dataKey="count" name="Posted transactions" fill="#278665" radius={[6, 6, 0, 0]} />
              </BarChart>
            </ResponsiveContainer>
          </div>
          <Table items={activity} identify={row => row.label} columns={[
            ['Type', row => row.label], ['Count', row => row.count.toLocaleString()], ['Volume', row => money(row.volumePaise)],
          ]} />
        </section>
      </>
    }}</Result>
  </>
}

function Directory<T extends { id: string }>({ title, path, children, columns }: {
  title: string; path: string; children: ReactNode; columns: [string, (item: T) => ReactNode][]
}) {
  const [filters, setFilters] = useState<Record<string, string>>({})
  const [page, setPage] = useState(0)
  const [error, setError] = useState('')
  const source = useQuery<Page<T>>(path, { ...filters, page })

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    try {
      const next = Object.fromEntries([...form].map(([key, value]) => [key, String(value).trim()]).filter(([, value]) => value))
      if (next.minBalancePaise) next.minBalancePaise = String(parseRupees(next.minBalancePaise, true))
      setFilters(next)
      setPage(0)
      setError('')
    } catch (failure) {
      setError((failure as Error).message)
    }
  }

  return <>
    <Heading title={title} />
    <form className="panel filters" onSubmit={apply} onReset={() => { setPage(0); setFilters({}); setError('') }}>
      {children}
      <div className="actions"><button className="primary">Apply filters</button><button type="reset">Clear</button></div>
      {error && <p role="alert" className="error">{error}</p>}
    </form>
    <Result source={source}>{data => <section className="panel table-panel">
      <Table items={data.items} identify={row => row.id} columns={columns} />
      <Pager page={data.page} hasNext={data.hasNext} onChange={setPage} />
    </section>}</Result>
  </>
}

export function Users() {
  return <Directory<User> title="Users" path="/admin/users" columns={[
    ['Name', row => <strong>{row.name}</strong>], ['Email', row => row.email], ['Role', row => <span className="badge">{row.role}</span>],
    ['User ID', row => <span className="mono">{row.id}</span>], ['Joined', row => dateTime(row.createdAt)],
  ]}>
    <label>Email<input name="email" type="email" placeholder="Exact email address" maxLength={254} /></label>
    <label><span id="user-role-label">Role</span><select aria-labelledby="user-role-label" name="role"><option value="">All roles</option><option>USER</option><option>ADMIN</option></select></label>
  </Directory>
}

export function Wallets() {
  return <Directory<AdminWallet> title="Wallets" path="/admin/wallets" columns={[
    ['Wallet ID', row => <span className="mono">{row.id}</span>], ['User ID', row => <span className="mono">{row.userId}</span>],
    ['Balance', row => <span className="amount">{money(row.balancePaise)}</span>], ['Created', row => dateTime(row.createdAt)],
    ['Updated', row => dateTime(row.updatedAt)],
  ]}>
    <label>User ID<input name="userId" pattern={uuidPattern} /></label>
    <label>Minimum balance in INR<input name="minBalancePaise" inputMode="decimal" maxLength={22} /></label>
  </Directory>
}

export function ReconciliationPage() {
  const [page, setPage] = useState(0)
  const source = useQuery<Reconciliation>('/admin/reconciliation', { page })
  return <>
    <div className="section-head">
      <Heading title="Reconciliation">Compare stored wallet balances with ledger entries.</Heading>
      <button disabled={source.query.state === 'loading'} onClick={() => { setPage(0); source.retry() }}>Run check</button>
    </div>
    <Result source={source}>{data => <>
      <p className="notice">Checked {data.walletsChecked.toLocaleString()} wallets on {dateTime(data.checkedAt)}. {data.discrepancyCount.toLocaleString()} discrepancies.</p>
      <section className="panel table-panel">
        <Table<Discrepancy> items={data.discrepancies} identify={row => row.walletId} empty="All checked wallets reconcile." columns={[
          ['Wallet ID', row => <span className="mono">{row.walletId}</span>], ['Stored balance', row => money(row.storedPaise)],
          ['Ledger balance', row => money(row.ledgerPaise)], ['Ledger account', row => row.accountPresent ? 'Present' : 'Missing'],
        ]} />
        <Pager page={data.page} hasNext={data.hasNext} onChange={setPage} />
      </section>
    </>}</Result>
  </>
}
