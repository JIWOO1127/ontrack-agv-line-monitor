import { createApp } from 'vue'
import { createPinia } from 'pinia'

import './styles/tokens.css'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/http'
import { useSessionStore } from './stores/session'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)

// 로그인이 풀리면(서버 401) 사용자 정보를 비우고 로그인 화면으로
const session = useSessionStore(pinia)
setUnauthorizedHandler(() => {
  session.handleUnauthorized()
  const current = router.currentRoute.value
  if (!current.meta.public) router.replace({ name: 'login', query: { redirect: current.fullPath } })
})

app.mount('#app')
