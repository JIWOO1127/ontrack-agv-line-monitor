// BF 위험 카드 (T3-81): 3D 지도의 BF 위에 늘 떠 있는 카드. 서랍을 열지 않아도, 라인을 보다가도 BF 상태가 눈에 들어오게 한다.
// zoneStatus 가 비워 둔 BF 이름표 요소(hosts.BF)에 BfRiskSummary 를 올린다. 값은 관제 스토어의 경보·BF 구역·작업으로
// bfRiskSummary()(control/bfRisk.js)가 만들고, 스토어가 바뀌면 카드도 따라 바뀐다(언어를 바꿔도 마찬가지).
// mountBfCard(el, store) → unmount()   openBfAlert(store): 카드를 눌렀을 때
import { computed, createApp, h } from 'vue'
import BfRiskSummary from '@/components/control/BfRiskSummary.vue'
import { bfRiskSummary } from '@/components/control/bfRisk'

const summaryOf = (store) =>
  bfRiskSummary({ alerts: store.alerts, zone: store.zones?.BF, tasks: store.tasks })

// 카드를 눌렀을 때: BF 위험 경보를 오른쪽 경보 서랍에서 보여 달라고 알린다(경보가 없으면 서랍만 연다)
export function openBfAlert(store) {
  store.focusAlert(summaryOf(store).alertId)
}

export function mountBfCard(el, store) {
  const summary = computed(() => summaryOf(store))
  const app = createApp({ render: () => h(BfRiskSummary, { summary: summary.value }) })
  app.mount(el)
  return () => app.unmount()
}
