import { useEffect, useRef, useState } from 'react'
import type { PropsWithChildren, ReactNode } from 'react'
import { api, errorMessage } from './api'

type Query<T> =
  | { state: 'loading' }
  | { state: 'error'; message: string }
  | { state: 'ready'; data: T }

const noParams = {}
export function useQuery<T>(path: string, params = noParams, revision = 0) {
  const [result, setResult] = useState<{ key: string; query: Query<T> }>()
  const [retry, setRetry] = useState(0)
  const serialized = JSON.stringify(params)
  const key = JSON.stringify([path, serialized, revision, retry])

  useEffect(() => {
    const controller = new AbortController()
    api.get<T>(path, { params: JSON.parse(serialized), signal: controller.signal }).then(
      ({ data }) => { if (!controller.signal.aborted) setResult({ key, query: { state: 'ready', data } }) },
      error => { if (!controller.signal.aborted) setResult({ key, query: { state: 'error', message: errorMessage(error) } }) },
    )
    return () => controller.abort()
  }, [key, path, serialized])

  return {
    query: result?.key === key ? result.query : { state: 'loading' } as const,
    retry: () => setRetry(value => value + 1),
  }
}

export function Result<T>({ source, children }: {
  source: ReturnType<typeof useQuery<T>>
  children: (data: T) => ReactNode
}) {
  const { query, retry } = source
  if (query.state === 'loading') return <div className="panel loading" role="status">Loading…</div>
  if (query.state === 'error') return <div className="panel">
    <p role="alert" className="error">{query.message}</p><button onClick={retry}>Try again</button>
  </div>
  return children(query.data)
}

export function Heading({ title, children }: PropsWithChildren<{ title: string }>) {
  return <header className="page-heading"><h1>{title}</h1>{children && <p>{children}</p>}</header>
}

export function Pager({ page, hasNext, onChange }: {
  page: number; hasNext: boolean; onChange: (page: number) => void
}) {
  return <nav aria-label="Pagination" className="pager">
    <button disabled={page === 0} onClick={() => onChange(page - 1)}>Previous</button>
    <span>Page {page + 1}</span>
    <button disabled={!hasNext} onClick={() => onChange(page + 1)}>Next</button>
  </nav>
}

export function Table<T>({ items, columns, identify, empty = 'No records found.' }: {
  items: T[]; columns: [string, (row: T) => ReactNode][]; identify: (row: T) => string; empty?: string
}) {
  if (!items.length) return <div className="empty">{empty}</div>
  return <div className="table-wrap" tabIndex={0} role="region" aria-label="Scrollable results">
    <table><thead><tr>{columns.map(([label]) => <th key={label} scope="col">{label}</th>)}</tr></thead>
      <tbody>{items.map(item => <tr key={identify(item)}>{columns.map(([label, render]) => <td key={label}>{render(item)}</td>)}</tr>)}</tbody>
    </table>
  </div>
}

export function Confirm({ title, children, onCancel, onConfirm, busy, confirmLabel }: PropsWithChildren<{
  title: string; onCancel: () => void; onConfirm: () => void; busy: boolean; confirmLabel: string
}>) {
  const dialog = useRef<HTMLDialogElement>(null)
  useEffect(() => {
    const element = dialog.current
    element?.showModal()
    return () => { element?.close() }
  }, [])
  return <dialog ref={dialog} aria-labelledby="dialog-title" onCancel={event => {
    event.preventDefault()
    if (!busy) onCancel()
  }}>
    <h2 id="dialog-title">{title}</h2>
    {children}
    <div className="actions">
      <button autoFocus disabled={busy} onClick={onCancel}>Cancel</button>
      <button className="primary" disabled={busy} onClick={onConfirm}>{busy ? 'Submitting…' : confirmLabel}</button>
    </div>
  </dialog>
}
