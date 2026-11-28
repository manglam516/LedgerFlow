import { useState } from 'react'
import type { FormEvent } from 'react'
import { isAxiosError } from 'axios'
import { Link } from 'react-router-dom'
import { api, errorMessage, money, parseRupees, uuidPattern } from './api'
import type { Receipt, Transaction } from './api'
import { useAuth } from './auth'
import { Confirm, Heading } from './ui'

type Draft = { amount: string; receiver?: string }
type Attempt = { draft: Draft; key: string }
const uuid = new RegExp(`^${uuidPattern}$`)
const inFlight = new Set<string>()

function storageKey(userId: string, path: string) {
  return `ledgerflow:payment:${userId}:${path}`
}

function readAttempt(key: string): Attempt | null {
  try {
    const raw = sessionStorage.getItem(key)
    return raw ? JSON.parse(raw) : null
  } catch {
    return null
  }
}

function usePayment(path: string) {
  const { user } = useAuth()
  const storage = storageKey(user!.id, path)
  const [pending, setPending] = useState(() => readAttempt(storage))
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function submit(draft: Draft): Promise<Receipt | undefined> {
    if (inFlight.has(storage)) {
      setError('This payment is already being submitted. Please wait before retrying.')
      return
    }
    inFlight.add(storage)
    setBusy(true)
    setError('')
    try {
      const attempt = readAttempt(storage) ?? pending ?? { draft, key: crypto.randomUUID() }
      const { amount, receiver } = attempt.draft
      const body = amount ? {
        amountPaise: parseRupees(amount),
        currency: 'INR',
        ...(receiver ? { receiverWalletId: receiver } : {}),
      } : undefined
      try {
        sessionStorage.setItem(storage, JSON.stringify(attempt))
      } catch {
        throw new Error('Enable session storage so LedgerFlow can safely retry this payment.')
      }
      setPending(attempt)
      const { data } = await api.post<Receipt>(path, body, { headers: { 'Idempotency-Key': attempt.key } })
      if (!data?.transactionReference) throw new Error('The server response did not confirm the payment.')
      sessionStorage.removeItem(storage)
      setPending(null)
      return data
    } catch (failure) {
      const status = isAxiosError(failure) ? failure.response?.status : undefined
      const rejected = status === 400 || status === 404 || status === 409 || status === 422
      if (rejected) {
        sessionStorage.removeItem(storage)
        setPending(null)
      }
      setError(errorMessage(failure))
    } finally {
      inFlight.delete(storage)
      setBusy(false)
    }
  }

  return { pending, busy, error, submit }
}

export function PaymentForm({ transfer = false }: { transfer?: boolean }) {
  const label = transfer ? 'Transfer funds' : 'Add funds'
  const payment = usePayment(transfer ? '/transfers' : '/top-ups')
  const [draft, setDraft] = useState<Draft>(() => payment.pending?.draft ?? { amount: '', receiver: transfer ? '' : undefined })
  const [review, setReview] = useState<Draft>()
  const [validation, setValidation] = useState('')
  const [receipt, setReceipt] = useState<Receipt>()

  function prepare(event: FormEvent) {
    event.preventDefault()
    setValidation('')
    try {
      const candidate = payment.pending?.draft ?? draft
      parseRupees(candidate.amount)
      const receiver = candidate.receiver?.trim().toLowerCase()
      if (transfer && !uuid.test(receiver ?? '')) throw new Error('Enter the recipient’s full wallet ID.')
      setReview({ amount: candidate.amount.trim(), receiver })
    } catch (error) {
      setValidation(errorMessage(error))
    }
  }

  async function confirm() {
    if (!review) return
    const result = await payment.submit(review)
    setReview(undefined)
    if (result) setReceipt(result)
  }

  return <>
    <Heading title={label}>{transfer ? 'Send simulated INR to another LedgerFlow wallet.' : 'Add simulated INR to your wallet.'}</Heading>
    {receipt ? <section className="panel form-panel" role="status">
      <p className="success">Payment completed</p>
      <h2>{money(receipt.amountPaise)}</h2>
      <p>Reference <span className="mono">{receipt.transactionReference}</span></p>
      <div className="actions">
        <Link className="button primary" to={`/transactions/${receipt.transactionReference}`}>View transaction</Link>
        <button onClick={() => { setReceipt(undefined); setDraft({ amount: '', receiver: transfer ? '' : undefined }) }}>Start another payment</button>
      </div>
    </section> : <form onSubmit={prepare} className="panel form-panel">
      {payment.pending && <p className="notice">This payment is awaiting confirmation. Retry it with the original payment key.</p>}
      {transfer && <label>Recipient wallet ID<input required value={draft.receiver} readOnly={!!payment.pending}
        onChange={event => setDraft({ ...draft, receiver: event.target.value })} spellCheck={false} /></label>}
      <label>Amount in INR<input required inputMode="decimal" placeholder="0.00" maxLength={22}
        value={draft.amount} readOnly={!!payment.pending} onChange={event => setDraft({ ...draft, amount: event.target.value })} /></label>
      {(validation || payment.error) && <p className="error" role="alert">{validation || payment.error}</p>}
      <div><button className="primary" disabled={payment.busy}>{payment.pending ? 'Review retry' : 'Review payment'}</button></div>
    </form>}
    {review && <Confirm title="Confirm payment" busy={payment.busy} confirmLabel={payment.pending ? 'Retry payment' : label}
      onCancel={() => setReview(undefined)} onConfirm={confirm}>
      <p>{money(parseRupees(review.amount))} in simulated funds</p>
      {review.receiver && <p>Recipient <span className="mono">{review.receiver}</span></p>}
    </Confirm>}
  </>
}

export function hasPendingReversal(userId: string, transactionId: string) {
  return !!readAttempt(storageKey(userId, `/transactions/${transactionId}/reverse`))
}

export function ReverseTransaction({ transaction, onCancel, onPosted }: {
  transaction: Transaction; onCancel: () => void; onPosted: (receipt: Receipt) => void
}) {
  const payment = usePayment(`/transactions/${transaction.id}/reverse`)
  return <Confirm title="Confirm full reversal" busy={payment.busy} onCancel={onCancel}
    confirmLabel={payment.pending ? 'Retry reversal' : 'Reverse transaction'} onConfirm={async () => {
      const receipt = await payment.submit({ amount: '' })
      if (receipt) onPosted(receipt)
    }}>
    <p>Reverse {money(transaction.amountPaise)} by posting a compensating transaction.</p>
    <p className="mono">{transaction.id}</p>
    {payment.error && <p className="error" role="alert">{payment.error}</p>}
  </Confirm>
}
