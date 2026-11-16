<script setup>
// 4단계 확인용 상태 표 (T3-8). 3D 화면(T3-12)과 별개다.
// 처음은 REST로 채우고, 그 뒤는 WebSocket으로 받은 것을 0.5초마다 한 번에 덮어쓴다 (AGENTS.md §8).
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { fetchMe, login, logout, UnauthenticatedError } from '@/api/auth'
import { fetchAgvs, fetchEquipments, fetchVehicles, fetchZones } from '@/api/tracking'
import { fetchAlerts } from '@/api/alerts'
import { CHANNELS, connectRealtime } from '@/api/realtime'
import { createUpdateBuffer } from '@/realtime/updateBuffer'
import {
  applyBatch,
  createBoard,
  marginText,
  summarize,
  summarizeAlerts,
} from '@/realtime/statusBoard'

const phase = ref('checking') // checking | login | ready | error
const user = ref(null)
const form = reactive({ employeeNo: '', password: '' })
const loginError = ref('')
const errorText = ref('')
const connection = ref('disconnected')
const board = reactive(createBoard())
const summary = computed(() => summarize(board))
const alertSummary = computed(() => summarizeAlerts(board))

const buffer = createUpdateBuffer({ apply: (batch) => applyBatch(board, batch), idField: CHANNELS })
let disconnect = null
let connectedOnce = false

async function loadAll() {
  const [equipments, zones, vehicles, agvs, alerts] = await Promise.all([
    fetchEquipments(),
    fetchZones(),
    fetchVehicles(),
    fetchAgvs(),
    fetchAlerts(),
  ])
  Object.assign(board, { equipments, zones, vehicles, agvs, alerts })
  buffer.seed('/topic/equipments', equipments)
  buffer.seed('/topic/zones', zones)
  buffer.seed('/topic/vehicles', vehicles)
  buffer.seed('/topic/agvs', agvs)
  buffer.seed('/topic/alerts', alerts)
}

function connect() {
  disconnect = connectRealtime({
    onMessage: (channel, item) => buffer.push(channel, item),
    onStatus: (status) => (connection.value = status),
    // 다시 연결되면 끊긴 동안 놓친 값을 REST로 다시 받는다
    onConnect: () => {
      if (connectedOnce) loadAll().catch(handleError)
      connectedOnce = true
    },
  })
}

function handleError(e) {
  if (e instanceof UnauthenticatedError) {
    stopRealtime()
    phase.value = 'login'
    return
  }
  errorText.value = e.message
  phase.value = 'error'
}

async function start() {
  try {
    user.value = await fetchMe()
    await loadAll()
    phase.value = 'ready'
    connect()
  } catch (e) {
    handleError(e)
  }
}

async function submitLogin() {
  loginError.value = ''
  try {
    await login(form.employeeNo, form.password)
    form.password = ''
    await start()
  } catch (e) {
    loginError.value = e.message
  }
}

function stopRealtime() {
  if (disconnect) disconnect()
  disconnect = null
  connectedOnce = false
  buffer.stop()
}

async function submitLogout() {
  stopRealtime()
  await logout()
  user.value = null
  phase.value = 'login'
}

onMounted(start)
onBeforeUnmount(stopRealtime)

// 서버는 +09:00으로 보낸다. 시:분:초만 보인다
const hms = (t) => (t ? t.slice(11, 19) : '-')
const BAD = ['FAULT', 'COMM_LOST', 'BLOCKED']
const stateClass = (s) => (s === null || s === undefined ? 'muted' : BAD.includes(s) ? 'bad' : '')
const stateText = (s) => s ?? '받은 적 없음'
const commText = (lost) =>
  lost === null || lost === undefined ? '받은 적 없음' : lost ? '끊김' : '정상'
const equipComm = (s) => (s === null ? '받은 적 없음' : s === 'COMM_LOST' ? '끊김' : '정상')
const num = (v, digits = 1) => (v === null || v === undefined ? '-' : v.toFixed(digits))
</script>

<template>
  <section class="board">
    <h2>설비·차량·AGV 상태</h2>

    <p v-if="phase === 'checking'">확인 중…</p>

    <form v-else-if="phase === 'login'" class="login" @submit.prevent="submitLogin">
      <label
        >사번 <input v-model="form.employeeNo" name="employee_no" autocomplete="username"
      /></label>
      <label>
        비밀번호
        <input
          v-model="form.password"
          name="password"
          type="password"
          autocomplete="current-password"
        />
      </label>
      <button type="submit">로그인</button>
      <p v-if="loginError" class="bad">{{ loginError }}</p>
    </form>

    <p v-else-if="phase === 'error'" class="bad">불러오기 실패: {{ errorText }}</p>

    <template v-else>
      <p class="bar">
        <span>{{ user?.name }} ({{ user?.role }})</span>
        <span
          >실시간: <b :class="connection === 'connected' ? '' : 'bad'">{{ connection }}</b></span
        >
        <span>
          완료 {{ summary.done }}대 · 재공 {{ summary.wip }}대 · 재작업 {{ summary.reworked }}대 ·
          순서 이상 {{ summary.outOfOrder }}대
        </span>
        <button type="button" @click="submitLogout">로그아웃</button>
      </p>

      <!-- 경보·권고는 한 줄 요약만 (자세한 화면·확인 버튼은 3D 화면, docs/api/alerts.md) -->
      <p data-test="alerts" :class="alertSummary.critical > 0 ? 'bad' : ''">
        열린 경보 {{ alertSummary.open }}건 (심각 {{ alertSummary.critical }}) ·
        <template v-if="alertSummary.lineStop">
          정지 권고 {{ alertSummary.lineStop.level }} 여유
          {{ marginText(alertSummary.lineStop) }}
          <template v-if="alertSummary.lineStop.causes.length">
            — {{ alertSummary.lineStop.causes[0].message }}
          </template>
        </template>
        <template v-else>정지 권고 없음</template>
      </p>

      <h3>설비 ({{ board.equipments.length }})</h3>
      <table data-test="equipments">
        <thead>
          <tr>
            <th>설비</th>
            <th>상태</th>
            <th>현재 차량</th>
            <th>고장 코드</th>
            <th>통신</th>
            <th>마지막 수신</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="e in board.equipments" :key="e.equip_id">
            <td>{{ e.equip_id }}</td>
            <td :class="stateClass(e.state)">{{ stateText(e.state) }}</td>
            <td>{{ e.current_body_no ?? '-' }}</td>
            <td>{{ e.alarm_code ?? '-' }}</td>
            <td :class="stateClass(e.state === 'COMM_LOST' ? 'COMM_LOST' : e.state)">
              {{ equipComm(e.state) }}
            </td>
            <td>{{ hms(e.last_received_at) }}</td>
          </tr>
        </tbody>
      </table>

      <h3>라인·BF ({{ board.zones.length }})</h3>
      <table data-test="zones">
        <thead>
          <tr>
            <th>구역</th>
            <th>상태</th>
            <th>점유</th>
            <th>정지 이유</th>
            <th>마지막 수신</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="z in board.zones" :key="z.zone_id">
            <td>{{ z.zone_id }}</td>
            <td :class="stateClass(z.state)">{{ stateText(z.state) }}</td>
            <td>{{ z.occupied === null ? '-' : `${z.occupied} / ${z.capacity}` }}</td>
            <td>{{ z.stop_reason ?? '-' }}</td>
            <td>{{ hms(z.last_received_at) }}</td>
          </tr>
        </tbody>
      </table>

      <h3>차량 ({{ board.vehicles.length }})</h3>
      <table data-test="vehicles">
        <thead>
          <tr>
            <th>차체 번호</th>
            <th>사양</th>
            <th>상태</th>
            <th>현재 공정</th>
            <th>재작업</th>
            <th>순서 이상</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="v in board.vehicles" :key="v.body_no">
            <td>{{ v.body_no }}</td>
            <td>{{ v.spec ?? '-' }}</td>
            <td>{{ v.status === 'DONE' ? '완료' : '진행 중' }}</td>
            <td>{{ v.current_step ? `${v.current_step} ${v.current_phase}` : '-' }}</td>
            <td :class="v.reworked ? 'warn' : ''">
              {{ v.reworked ? `${v.rework_count}회` : '-' }}
            </td>
            <td :class="v.out_of_order ? 'bad' : ''">{{ v.out_of_order ? '있음' : '-' }}</td>
          </tr>
        </tbody>
      </table>

      <h3>AGV ({{ board.agvs.length }})</h3>
      <table data-test="agvs">
        <thead>
          <tr>
            <th>AGV</th>
            <th>위치 (x, y)</th>
            <th>노드</th>
            <th>배터리 %</th>
            <th>주행</th>
            <th>작업</th>
            <th>통신</th>
            <th>마지막 수신</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="a in board.agvs" :key="a.agv_id">
            <td>{{ a.agv_id }}</td>
            <td>{{ a.x === null ? '-' : `${num(a.x)}, ${num(a.y)}` }}</td>
            <td>{{ a.last_node_id ?? '-' }}</td>
            <td>{{ num(a.battery_charge, 0) }}</td>
            <td>{{ a.driving === null ? '-' : a.driving ? '주행' : '정지' }}</td>
            <td>{{ a.order_id ?? '-' }}</td>
            <td :class="a.comm_lost === null ? 'muted' : a.comm_lost ? 'bad' : ''">
              {{ commText(a.comm_lost) }}
            </td>
            <td>{{ hms(a.last_received_at) }}</td>
          </tr>
        </tbody>
      </table>
    </template>
  </section>
</template>

<style scoped>
.board {
  font-family: system-ui, sans-serif;
}
.bar {
  display: flex;
  flex-wrap: wrap;
  gap: 16px;
  align-items: center;
}
.login {
  display: flex;
  gap: 12px;
  align-items: center;
  flex-wrap: wrap;
}
table {
  border-collapse: collapse;
  margin-bottom: 16px;
  font-variant-numeric: tabular-nums;
}
th,
td {
  border: 1px solid #d0d7de;
  padding: 4px 8px;
  text-align: left;
}
th {
  background: #f6f8fa;
}
.bad {
  color: #cf222e;
  font-weight: 600;
}
.warn {
  color: #9a6700;
  font-weight: 600;
}
.muted {
  color: #6e7781;
}
</style>
