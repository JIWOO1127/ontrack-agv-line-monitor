// API 호출은 src/api/ 에만 둔다 (AGENTS.md §8).
// 개발 중에는 vite가 /api 를 백엔드(8080)로 넘겨 준다. 배포에서는 nginx가 넘겨 준다.
export async function fetchHealth() {
  const res = await fetch('/api/health')
  // 503(DB DOWN)도 본문을 읽어서 보여 준다.
  if (res.status !== 200 && res.status !== 503) {
    throw new Error(`HTTP ${res.status}`)
  }
  return res.json()
}
