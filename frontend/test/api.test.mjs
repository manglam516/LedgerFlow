import assert from 'node:assert/strict'
import { test } from 'node:test'
import { AxiosError } from 'axios'
import { api, errorMessage, maxPaise, money, parseRupees } from '../src/api.ts'

test('converts INR to integer paise without rounding', () => {
  assert.equal(parseRupees(' 100.50 '), 10050n)
  assert.equal(parseRupees('0.01'), 1n)
  assert.equal(parseRupees('92233720368547758.07'), maxPaise)
  assert.equal(parseRupees('0', true), 0n)
})

test('rejects malformed, zero, fractional-paise and overflowing payments', () => {
  for (const input of ['', '0', '0.00', '1e3', '-1', '1,200', '0.001', '92233720368547758.08']) {
    assert.throws(() => parseRupees(input), Error, input)
  }
})

test('formats negative amounts and values beyond safe integer precision', () => {
  assert.equal(money(-5n), '−₹0.05')
  assert.equal(money(9007199254740993n), '₹9,00,71,99,25,47,409.93')
})

test('serializes an exact signed BIGINT as a JSON integer on the wire', async () => {
  await api.post('/top-ups', { amountPaise: maxPaise, currency: 'INR' }, {
    adapter: async config => {
      assert.equal(config.data, '{"amountPaise":9223372036854775807,"currency":"INR"}')
      return { config, status: 201, statusText: 'Created', headers: {}, data: '' }
    },
  })
})

test('deserializes nested monetary values exceeding signed BIGINT', async () => {
  const { data } = await api.get('/admin/analytics', {
    adapter: async config => ({
      config, status: 200, statusText: 'OK', headers: { 'Content-Type': 'application/json' },
      data: '{"topUps":{"count":2,"volumePaise":18446744073709551615.00},"netPaymentVolumePaise":-1}',
    }),
  })
  assert.deepEqual(data, { topUps: { count: 2, volumePaise: 18446744073709551615n }, netPaymentVolumePaise: -1n })
})

test('rejects invalid fractional paise from the API', async () => {
  await assert.rejects(api.get('/wallets/me', {
    adapter: async config => ({
      config, status: 200, statusText: 'OK', headers: { 'Content-Type': 'application/json' },
      data: '{"balancePaise":1.5}',
    }),
  }), SyntaxError)
})

test('provides actionable messages for transport and business failures', () => {
  assert.match(errorMessage(new AxiosError('network')), /Check your connection/)
  assert.equal(errorMessage(new AxiosError('invalid', undefined, undefined, undefined, {
    status: 422, data: { detail: 'Insufficient funds' },
  })), 'Insufficient funds')
})

test('keeps a serialized retry payload and idempotency key unchanged', async () => {
  const body = '{"amountPaise":9223372036854775807,"currency":"INR"}'
  await api.post('/top-ups', body, {
    headers: { 'Idempotency-Key': 'retry-payment' },
    adapter: async config => {
      assert.equal(config.data, body)
      assert.equal(config.headers.get('Idempotency-Key'), 'retry-payment')
      return { config, status: 201, statusText: 'Created', headers: {}, data: '' }
    },
  })
})

test('keeps retryable service failures distinct from business rejections', () => {
  const error = status => new AxiosError('failed', undefined, undefined, undefined, {
    status, data: { detail: 'Internal diagnostic' },
  })
  assert.match(errorMessage(error(503)), /busy.*try again/)
  assert.match(errorMessage(error(500)), /could not complete/)
  assert.equal(errorMessage(error(422)), 'Internal diagnostic')
})
