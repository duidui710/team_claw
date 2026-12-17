import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import path from 'node:path'

// Two test conventions coexist in this repo:
//   - `test/**/*.test.ts` — pre-existing files using the Node `node:test`
//     runner (run via `node --test test/<file>.test.ts`).
//   - `src/**/__tests__/*.test.ts` — vitest tests for new code.
//
// Scope vitest to `src/**` so it never picks up the node:test files (which
// don't export describe/it/expect and would otherwise fail discovery).
export default defineConfig({
  plugins: [vue()],
  test: {
    include: ['src/**/*.{test,spec}.{ts,tsx}'],
    setupFiles: ['./src/test/setup.ts'],
    // Existing component fixtures exercise local authentication. Session-mode
    // tests explicitly select user-center with vi.stubEnv.
    env: { VITE_IDENTITY_MODE: 'local' },
    // DOMPurify is designed and regression-tested against browser DOM and
    // jsdom. happy-dom diverges on node ownership and causes recent DOMPurify
    // releases to fail closed by removing otherwise-safe wrapper elements.
    environment: 'jsdom',
  },
  resolve: {
    alias: {
      '@': path.resolve(__dirname, 'src'),
    },
  },
})
