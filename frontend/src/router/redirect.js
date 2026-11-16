// 로그인 뒤 돌아갈 주소: 이 앱 안의 경로만 받는다 (//다른사이트 같은 것은 버림)
export function safeRedirect(value) {
  const v = Array.isArray(value) ? value[0] : value
  if (typeof v !== 'string' || !v.startsWith('/') || v.startsWith('//') || v.startsWith('/login'))
    return '/'
  return v
}
