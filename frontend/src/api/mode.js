// 데이터 모드: 'fake'(기본, 서버 없이 예시 데이터) | 'server'(실제 백엔드)
// .env 또는 실행할 때 VITE_API_MODE=server 로 바꾼다.
export function apiMode() {
  return import.meta.env.VITE_API_MODE === 'server' ? 'server' : 'fake'
}

export function isFakeMode() {
  return apiMode() === 'fake'
}
