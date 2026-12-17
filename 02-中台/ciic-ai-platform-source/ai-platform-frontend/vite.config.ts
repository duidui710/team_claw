import { defineConfig } from 'vite';
import vue from '@vitejs/plugin-vue';

export default defineConfig({
  plugins: [vue()],
  server: {
    watch: { usePolling: true, interval: 500 },
    fs: { strict: true, deny: ['**/*.private.*', '**/runtime/**', '**/.env*', '**/*credentials*'] },
    proxy: { '/api': { target: process.env.PLATFORM_API_TARGET || 'http://127.0.0.1:18093', changeOrigin: false, ws: true } },
  },
  build: {
    sourcemap: false,
  },
});
