import { fileURLToPath, URL } from 'node:url'

import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import vueDevTools from 'vite-plugin-vue-devtools'

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue(), vueDevTools()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  server: {
    // 개발 중 /api, /ws 요청을 로컬 백엔드로 넘긴다 (CORS 설정 없이, 세션 쿠키 그대로).
    // 서버 없이 볼 때는 VITE_API_MODE=fake(기본)라 이 프록시를 쓰지 않는다.
    proxy: {
      '/api': 'http://localhost:8080',
      // WebSocket(STOMP). Host를 바꾸지 않아야(changeOrigin 없음) 서버의 같은 출처 검사를 통과한다
      '/ws': { target: 'ws://localhost:8080', ws: true },
    },
  },
})
