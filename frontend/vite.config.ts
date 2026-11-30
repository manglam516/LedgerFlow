import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, '.', 'LEDGERFLOW_')
  const proxy = {
    '/api': {
      target: env.LEDGERFLOW_API_TARGET || 'http://127.0.0.1:8080',
      changeOrigin: true,
    },
  }
  const headers = {
    'Content-Security-Policy': "default-src 'self'; script-src 'self'; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'",
    'X-Frame-Options': 'DENY',
    'X-Content-Type-Options': 'nosniff',
    'Referrer-Policy': 'no-referrer',
  }
  return { plugins: [react(), tailwindcss()], server: { proxy }, preview: { proxy, headers } }
})
