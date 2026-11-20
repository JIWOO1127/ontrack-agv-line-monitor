// 1초마다 바뀌는 지금 시각(ms). "3분째"처럼 시간이 늘어나는 글자용.
// 쓰는 컴포넌트가 여럿이어도 타이머는 하나만 돈다. 마지막 사용자가 사라지면 멈춘다.
import { onBeforeUnmount, onMounted, ref } from 'vue'

const now = ref(Date.now())
let users = 0
let timer = null

export function useNow() {
  now.value = Date.now() // 첫 그림부터 지금 시각 (마운트 전 값이 낡아 있지 않게)
  onMounted(() => {
    users++
    now.value = Date.now()
    if (!timer) timer = setInterval(() => (now.value = Date.now()), 1000)
  })
  onBeforeUnmount(() => {
    users--
    if (users <= 0 && timer) {
      clearInterval(timer)
      timer = null
      users = 0
    }
  })
  return now
}
