import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

// 관리자 웹은 nginx가 /admin 아래로 서빙한다 (아키텍처 v10). base가 그 기준 경로다
// 로컬 개발: 브라우저는 개발 서버(5173)만 부르고, 개발 서버가 /api 요청을 메인 API로 넘긴다
//   → 브라우저 입장에서는 같은 주소라 메인 API에 CORS 설정이 필요 없다
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  return {
    base: '/admin/',
    plugins: [react()],
    server: {
      proxy: {
        '/api': {
          target: env.API_PROXY_TARGET || 'http://localhost:8080',
          changeOrigin: true,
        },
      },
    },
  }
})
