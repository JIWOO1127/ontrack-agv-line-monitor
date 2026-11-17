<script setup>
// 사용자 탭: 관제 요원 목록(페이지) · 발급 · 사용/중지 (docs/api/auth.md, 역할 변경·ADMIN 추가는 없음)
// 중지하면 그 사람의 로그인이 바로 끊긴다(서버) → 확인창을 띄운다.
import { computed, onMounted, ref } from 'vue'
import { PAGE_SIZE, checkNewUser, createUser, fetchUsers, setUserActive } from '@/api/users'
import { mdhm } from '@/components/control/format'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import '@/components/plans/plans.css'
import './admin.css'

const users = ref([])
const total = ref(0)
const page = ref(0)
const loading = ref(false)
const listError = ref('')
const pages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)))

const message = ref('')
const messageBad = ref(false)
function say(t, bad = false) {
  message.value = t
  messageBad.value = bad
}

async function load() {
  loading.value = true
  try {
    const r = await fetchUsers({ page: page.value, size: PAGE_SIZE })
    users.value = r.items
    total.value = r.total
    listError.value = ''
  } catch (e) {
    listError.value = `목록을 불러오지 못했습니다: ${e?.message || '알 수 없는 오류'}`
  } finally {
    loading.value = false
  }
}
function go(p) {
  if (p < 0 || p >= pages.value) return
  page.value = p
  load()
}

/* ───────── 발급 ───────── */
const draft = ref({ employeeNo: '', name: '', password: '' })
const fieldErrors = ref([])
const creating = ref(false)
const errorOf = (field) => fieldErrors.value.filter((e) => e.field === field).map((e) => e.reason)

async function onCreate() {
  if (creating.value) return
  say('')
  fieldErrors.value = checkNewUser(draft.value)
  if (fieldErrors.value.length) return
  creating.value = true
  try {
    const u = await createUser(draft.value)
    say(
      `${u?.employeeNo ?? draft.value.employeeNo} ${u?.name ?? ''} 계정을 만들었습니다. 비밀번호는 본인에게 따로 알려 주세요.`,
    )
    draft.value = { employeeNo: '', name: '', password: '' }
    await load()
  } catch (e) {
    if (e?.status === 400 && e.errors?.length) fieldErrors.value = e.errors
    else if (e?.status === 409) fieldErrors.value = [{ field: 'employee_no', reason: e.message }]
    else say(`만들지 못했습니다: ${e?.message || '알 수 없는 오류'}`, true)
  } finally {
    creating.value = false
  }
}

/* ───────── 사용/중지 ───────── */
const confirmUser = ref(null)
const toggling = ref(false)

async function toggle(u, active) {
  if (toggling.value) return
  toggling.value = true
  try {
    await setUserActive(u.employeeNo, active)
    say(
      active
        ? `${u.employeeNo} 다시 사용합니다. 새로 로그인해야 합니다.`
        : `${u.employeeNo} 중지했습니다. 로그인이 끊겼습니다.`,
    )
    await load()
  } catch (e) {
    say(`바꾸지 못했습니다: ${e?.message || '알 수 없는 오류'}`, true)
  } finally {
    toggling.value = false
    confirmUser.value = null
  }
}
function onToggle(u) {
  if (u.active) confirmUser.value = u
  else toggle(u, true)
}

onMounted(load)
</script>

<template>
  <div class="ut">
    <p
      v-if="message"
      class="ad-msg"
      :class="{ bad: messageBad }"
      role="status"
      data-test="users-message"
    >
      {{ message }}
    </p>

    <section class="pv-card" aria-label="관제 요원 발급">
      <header class="pv-card-head">
        <h2>관제 요원 발급</h2>
        <span class="sub">역할은 항상 관제 요원입니다. 관리자는 1명이라 추가할 수 없습니다.</span>
      </header>
      <form class="pv-card-body new" novalidate data-test="user-form" @submit.prevent="onCreate">
        <label class="fld">
          <span>사번 (8자리 숫자)</span>
          <input
            v-model="draft.employeeNo"
            class="ad-input mono"
            :class="{ bad: errorOf('employee_no').length }"
            inputmode="numeric"
            maxlength="8"
            autocomplete="off"
            data-field="employee_no"
          />
          <span v-for="(r, i) in errorOf('employee_no')" :key="i" class="ad-err">{{ r }}</span>
        </label>
        <label class="fld">
          <span>이름</span>
          <input
            v-model="draft.name"
            class="ad-input"
            :class="{ bad: errorOf('name').length }"
            maxlength="50"
            autocomplete="off"
            data-field="name"
          />
          <span v-for="(r, i) in errorOf('name')" :key="i" class="ad-err">{{ r }}</span>
        </label>
        <label class="fld">
          <span>처음 비밀번호 (영문+숫자)</span>
          <input
            v-model="draft.password"
            class="ad-input"
            :class="{ bad: errorOf('password').length }"
            type="password"
            autocomplete="new-password"
            data-field="password"
          />
          <span v-for="(r, i) in errorOf('password')" :key="i" class="ad-err">{{ r }}</span>
        </label>
        <button type="submit" class="pv-btn primary" :disabled="creating" data-test="user-create">
          {{ creating ? '만드는 중…' : '발급' }}
        </button>
      </form>
    </section>

    <section class="pv-card ad-card" aria-label="관제 요원 목록">
      <header class="pv-card-head">
        <h2>관제 요원</h2>
        <span class="sub">{{ total }}명</span>
        <button type="button" class="pv-btn pv-right" :disabled="loading" @click="load">
          새로 고침
        </button>
      </header>
      <p v-if="listError" class="ad-msg bad lmsg">{{ listError }}</p>
      <div class="ad-scroll">
        <table>
          <thead>
            <tr>
              <th scope="col">사번</th>
              <th scope="col">이름</th>
              <th scope="col">상태</th>
              <th scope="col">만든 시각</th>
              <th scope="col">마지막 로그인</th>
              <th scope="col"><span class="sr">동작</span></th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="u in users" :key="u.employeeNo" data-test="user-row">
              <td class="mono">{{ u.employeeNo }}</td>
              <td>{{ u.name }}</td>
              <td>
                <span class="pv-badge" :class="{ bad: !u.active }">{{
                  u.active ? '사용' : '중지'
                }}</span>
              </td>
              <td class="mono">{{ u.createdAt ? mdhm(u.createdAt) : '—' }}</td>
              <td class="mono">{{ u.lastLoginAt ? mdhm(u.lastLoginAt) : '—' }}</td>
              <td>
                <div class="ad-row-actions">
                  <button
                    type="button"
                    class="pv-btn"
                    :disabled="toggling"
                    data-test="user-toggle"
                    @click="onToggle(u)"
                  >
                    {{ u.active ? '중지' : '다시 사용' }}
                  </button>
                </div>
              </td>
            </tr>
            <tr v-if="!users.length && !loading">
              <td colspan="6" class="dim">관제 요원이 없습니다</td>
            </tr>
          </tbody>
        </table>
      </div>
      <footer v-if="pages > 1" class="pager">
        <button type="button" class="pv-btn" :disabled="page === 0" @click="go(page - 1)">
          이전
        </button>
        <span class="mono">{{ page + 1 }} / {{ pages }}</span>
        <button type="button" class="pv-btn" :disabled="page + 1 >= pages" @click="go(page + 1)">
          다음
        </button>
      </footer>
    </section>

    <ConfirmDialog
      :open="!!confirmUser"
      title="관제 요원 중지"
      confirm-text="중지"
      :busy="toggling"
      @confirm="toggle(confirmUser, false)"
      @cancel="confirmUser = null"
    >
      <p class="dlg-text">
        <b class="mono">{{ confirmUser?.employeeNo }}</b> {{ confirmUser?.name }} 계정을 중지합니다.
      </p>
      <p class="dlg-text sub">
        지금 로그인한 브라우저도 모두 바로 끊깁니다. 다시 사용하면 새로 로그인해야 합니다.
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.ut {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.new {
  flex-direction: row;
  align-items: flex-start;
  flex-wrap: wrap;
}
.new > .pv-btn {
  margin-top: 19px;
}
.fld {
  display: flex;
  flex-direction: column;
  gap: 3px;
  width: 200px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.lmsg {
  margin: 10px 14px 0;
}
.pager {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 8px 14px;
}
.sr {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip: rect(0 0 0 0);
}
.dlg-text {
  margin: 0 0 6px;
}
.dlg-text.sub {
  color: var(--text-2);
  font-size: var(--fs-sm);
}
</style>
