import { useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { Link, useParams } from 'react-router-dom'
import { dateTime, money, typeLabel, uuidPattern } from './api'
import type { Page, Transaction } from './api'
import { useAuth } from './auth'
import { hasPendingReversal, ReverseTransaction } from './payments'
import { Heading, Pager, Result, Table, useQuery } from './ui'

export function Status({ status }: { status: Transaction['status'] }) {
  return <span className={`badge ${status === 'COMPLETED' ? 'success' : 'muted'}`}>
    {status === 'COMPLETED' ? 'Completed' : 'Reversed'}
  </span>
}

export function TransactionTable({ items, onSelect, walletId }: {
  items: Transaction[]; onSelect?: (item: Transaction) => void; walletId?: string
}) {
  return <Table items={items} identify={item => item.id} empty="No transactions found." columns={[
    ['Transaction', item => <div className="transaction-name">
      <span className={`transaction-icon ${item.type.toLowerCase()}`} aria-hidden="true">
        {item.type === 'TOP_UP' ? '+' : item.type === 'TRANSFER' ? '↔' : '↶'}
      </span>
      <div>{onSelect
        ? <button className="text-link" onClick={() => onSelect(item)}>{typeLabel[item.type]}</button>
        : <Link to={`/transactions/${item.id}`}>{typeLabel[item.type]}</Link>}
        <small className="mono">{item.id.slice(0, 8)}</small></div>
    </div>],
    ['Date', item => dateTime(item.createdAt)],
    ['Status', item => <Status status={item.status} />],
    ['Amount', item => {
      const outgoing = item.debitWalletId === walletId
      const incoming = item.creditWalletId === walletId
      return <span className={`amount ${incoming ? 'success' : ''}`}>{incoming ? '+' : outgoing ? '−' : ''}{money(item.amountPaise)}</span>
    }],
  ]} />
}

function Details({ transaction, walletLinks = false }: { transaction: Transaction; walletLinks?: boolean }) {
  function participant(name: string | null, walletId: string | null) {
    return walletId ? <><strong>{name ?? 'Wallet owner'}</strong><span className="mono block">{walletId}</span></> : 'System clearing'
  }
  function reference(id: string | null) {
    if (!id) return '—'
    return walletLinks ? <Link to={`/transactions/${id}`} className="mono">{id}</Link> : <span className="mono">{id}</span>
  }
  const rows: [string, ReactNode][] = [
    ['Amount', money(transaction.amountPaise)],
    ['Status', <Status status={transaction.status} />],
    ['Posted', dateTime(transaction.createdAt)],
    ['Transaction ID', <span className="mono">{transaction.id}</span>],
    ['Sender (debited)', participant(transaction.senderName, transaction.debitWalletId)],
    ['Recipient (credited)', participant(transaction.recipientName, transaction.creditWalletId)],
    ['Original transaction', reference(transaction.originalTransactionId)],
    ['Reversal transaction', reference(transaction.reversalTransactionId)],
  ]
  return <dl className="details">{rows.map(([key, value]) => <div key={key}><dt>{key}</dt><dd>{value}</dd></div>)}</dl>
}

export function TransactionDetails() {
  const { id } = useParams()
  const source = useQuery<Transaction>(`/transactions/${encodeURIComponent(id ?? '')}`)
  return <>
    <Link className="back-link" to="/transactions">Transactions</Link>
    <Heading title="Transaction details" />
    <Result source={source}>{item => <section className="panel"><h2>{typeLabel[item.type]}</h2><Details transaction={item} walletLinks /></section>}</Result>
  </>
}

export function History({ admin = false }: { admin?: boolean }) {
  const { user } = useAuth()
  const [filters, setFilters] = useState<Record<string, string>>({})
  const [page, setPage] = useState(0)
  const [selected, setSelected] = useState<Transaction>()
  const [reversing, setReversing] = useState(false)
  const [message, setMessage] = useState('')
  const [error, setError] = useState('')
  const source = useQuery<Page<Transaction>>(admin ? '/admin/transactions' : '/transactions', { ...filters, page })

  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const next = Object.fromEntries([...form].map(([key, value]) => [key, String(value).trim()]).filter(([, value]) => value))
    for (const field of ['from', 'to']) {
      if (next[field]) next[field] = new Date(`${next[field]}T00:00:00`).toISOString()
    }
    if (next.from && next.to && next.from >= next.to) {
      setError('The end date must be after the start date.')
      return
    }
    setError('')
    setSelected(undefined)
    setPage(0)
    setFilters(next)
  }

  return <>
    <Heading title={admin ? 'Ledger transactions' : 'Transaction history'} />
    <form className="panel filters" onSubmit={apply} onReset={() => {
      setFilters({}); setPage(0); setSelected(undefined); setError('')
    }}>
      {admin && <label>Wallet ID<input name="walletId" pattern={uuidPattern} /></label>}
      <label><span id="history-type-label">Type</span><select aria-labelledby="history-type-label" name="type"><option value="">All types</option>
        {Object.entries(typeLabel).map(([value, text]) => <option key={value} value={value}>{text}</option>)}
      </select></label>
      <label><span id="history-status-label">Status</span><select aria-labelledby="history-status-label" name="status"><option value="">All statuses</option><option value="COMPLETED">Completed</option><option value="REVERSED">Reversed</option></select></label>
      <label>From date<input type="date" name="from" /></label>
      <label>Before date<input type="date" name="to" /></label>
      <div className="actions"><button className="primary">Apply filters</button><button type="reset">Clear</button></div>
      {error && <p className="error" role="alert">{error}</p>}
    </form>
    {message && <p className="notice" role="status">{message}</p>}
    {selected && <section className="panel">
      <div className="section-head"><h2>{typeLabel[selected.type]} details</h2><button onClick={() => setSelected(undefined)}>Close details</button></div>
      <Details transaction={selected} />
      {selected.type !== 'REVERSAL' && (selected.status === 'COMPLETED' || hasPendingReversal(user!.id, selected.id)) &&
        <button className="danger" onClick={() => setReversing(true)}>
          {hasPendingReversal(user!.id, selected.id) ? 'Retry reversal' : 'Reverse transaction'}
        </button>}
    </section>}
    {selected && reversing && <ReverseTransaction transaction={selected} onCancel={() => setReversing(false)} onPosted={receipt => {
      setReversing(false)
      setSelected(undefined)
      setMessage(`Reversal completed. Reference ${receipt.transactionReference}`)
      source.retry()
    }} />}
    <Result source={source}>{data => <section className="panel table-panel">
      <TransactionTable items={data.items} onSelect={admin ? setSelected : undefined} />
      <Pager page={data.page} hasNext={data.hasNext} onChange={next => { setPage(next); setSelected(undefined) }} />
    </section>}</Result>
  </>
}
