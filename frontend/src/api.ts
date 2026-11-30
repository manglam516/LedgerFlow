import axios from 'axios'
import { isLosslessNumber, parse, stringify } from 'lossless-json'

export type Role = 'USER' | 'ADMIN'
export type User = { id: string; name: string; email: string; role: Role; createdAt: string }
export type Wallet = { id: string; balancePaise: bigint; currency: string; createdAt: string; updatedAt: string }
export type AdminWallet = Wallet & { userId: string }
export type TransactionType = 'TOP_UP' | 'TRANSFER' | 'REVERSAL'
export type Transaction = {
  id: string; type: TransactionType; status: 'COMPLETED' | 'REVERSED'
  amountPaise: bigint; currency: string; createdAt: string
  debitWalletId: string | null; creditWalletId: string | null
  senderName: string | null; recipientName: string | null
  originalTransactionId: string | null; reversalTransactionId: string | null
}
export type Page<T> = { items: T[]; page: number; size: number; hasNext: boolean }
type Totals = { count: number; volumePaise: bigint }
export type Analytics = {
  currency: string; totalUsers: number; totalWallets: number; totalTransactions: number
  totalWalletBalancePaise: bigint; grossPaymentVolumePaise: bigint; netPaymentVolumePaise: bigint
  topUps: Totals; transfers: Totals; reversals: Totals
}
export type Discrepancy = { walletId: string; storedPaise: bigint; ledgerPaise: bigint; accountPresent: boolean }
export type Reconciliation = Omit<Page<Discrepancy>, 'items'> & {
  checkedAt: string; walletsChecked: number; discrepancyCount: number; discrepancies: Discrepancy[]
}
export type Receipt = {
  transactionReference: string; type: TransactionType; status: 'COMPLETED'
  amountPaise: bigint; currency: string; originalTransactionReference?: string
}

function decode(data: unknown, contentType: unknown) {
  if (typeof data !== 'string' || !data || !String(contentType).includes('json')) return data
  return parse(data, (key, value) => {
    if (!isLosslessNumber(value)) return value
    return key.endsWith('Paise') ? BigInt(value.value.replace(/\.0+$/, '')) : Number(value.value)
  })
}

export const api = axios.create({
  baseURL: '/api/v1',
  allowAbsoluteUrls: false,
  timeout: 20_000,
  headers: { 'Content-Type': 'application/json' },
  // Axios gives a replay its already serialized body.
  transformRequest: [(data: unknown) => typeof data === 'string' ? data : stringify(data)],
  transformResponse: [(data, headers) => decode(data, headers.get('content-type'))],
})

export function errorMessage(error: unknown) {
  if (!axios.isAxiosError(error)) return error instanceof Error ? error.message : 'Something went wrong.'
  if (!error.response) return 'Could not reach LedgerFlow. Check your connection and try again.'
  const { status, data } = error.response
  if (status === 429) return 'Too many requests. Wait before trying again.'
  if (status === 503) return 'LedgerFlow is busy. Please try again shortly.'
  if (status >= 500) return 'LedgerFlow could not complete the request. Please try again.'
  if (typeof data?.detail === 'string') return data.detail
  switch (status) {
    case 400: return 'Check the submitted values and try again.'
    case 401: return 'Sign in with a valid email and password.'
    case 403: return 'Your account does not have access to this action.'
    case 404: return 'The requested record could not be found.'
    case 409: return 'This request conflicts with an existing record.'
    case 422: return 'The wallet cannot complete this balance change.'
    default: return 'The request failed. Please try again.'
  }
}

export const maxPaise = 9223372036854775807n
export const uuidPattern = '[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}'
const indianNumber = new Intl.NumberFormat('en-IN')

export function parseRupees(input: string, allowZero = false) {
  const match = /^(\d{1,19})(?:\.(\d{1,2}))?$/.exec(input.trim())
  if (!match) throw new Error('Enter an INR amount with up to two decimal places.')
  const paise = BigInt(match[1]) * 100n + BigInt((match[2] ?? '').padEnd(2, '0'))
  if (paise > maxPaise || (!allowZero && paise === 0n)) throw new Error('Enter an amount within the supported range.')
  return paise
}

export function money(paise: bigint) {
  const absolute = paise < 0n ? -paise : paise
  return `${paise < 0n ? '−' : ''}₹${indianNumber.format(absolute / 100n)}.${String(absolute % 100n).padStart(2, '0')}`
}

export function dateTime(value: string) {
  return new Date(value).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' })
}

export const typeLabel: Record<TransactionType, string> = { TOP_UP: 'Top-up', TRANSFER: 'Transfer', REVERSAL: 'Reversal' }
