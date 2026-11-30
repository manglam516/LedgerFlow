import { execFileSync } from 'node:child_process'
import { defineConfig, devices } from '@playwright/test'

const { LEDGERFLOW_E2E_DB_CONTAINER: database, LEDGERFLOW_E2E_BACKEND_PORT: backendPort,
  LEDGERFLOW_E2E_BROWSER_PORT: browserPort, LEDGERFLOW_E2E_CONTAINER_STACK: containerStack } = process.env
const useContainer = containerStack === 'true'
if (!database || !/^[a-f0-9]{64}$/.test(database) || !browserPort
  || (!useContainer && (!backendPort || !/^\d+$/.test(backendPort))) || !/^\d+$/.test(browserPort)
  || execFileSync('docker', ['inspect', '--format',
    '{{index .Config.Labels "com.ledgerflow.reliability"}}', database], { encoding: 'utf8' })
    .trim() !== 'disposable') {
  throw new Error('Start the isolated browser stack with scripts/verify_reliability.py or scripts/verify_containers.py')
}
const origin = `http://127.0.0.1:${browserPort}`

export default defineConfig({
  testDir: './e2e',
  timeout: 45_000,
  workers: 1,
  use: {
    baseURL: origin,
    trace: 'off',
  },
  webServer: useContainer ? undefined : {
    command: `npm run preview -- --host 127.0.0.1 --port ${browserPort} --strictPort`,
    url: origin,
    env: { LEDGERFLOW_API_TARGET: `http://127.0.0.1:${backendPort}` },
  },
  projects: [{
    name: 'chromium',
    use: { ...devices['Desktop Chrome'], channel: process.env.LEDGERFLOW_E2E_BROWSER_CHANNEL },
  }],
})
