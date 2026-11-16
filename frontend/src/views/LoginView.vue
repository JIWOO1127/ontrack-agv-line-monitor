<script setup>
// 로그인 (사번 8자리 + 비밀번호). docs/api/auth.md
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { apiMode } from '@/api/mode'
import { ApiError } from '@/api/http'
import { EMPLOYEE_NO_RE, FAKE_LOGIN_HINT } from '@/api/auth'
import { useSessionStore } from '@/stores/session'
import { safeRedirect } from '@/router/redirect'

const session = useSessionStore()
const router = useRouter()
const route = useRoute()

const isFake = apiMode() !== 'server'
const employeeNo = ref('')
const password = ref('')
const busy = ref(false)
const error = ref('')

const noError = computed(() =>
  employeeNo.value && !EMPLOYEE_NO_RE.test(employeeNo.value.trim())
    ? '사번은 8자리 숫자입니다.'
    : '',
)
const canSubmit = computed(
  () => EMPLOYEE_NO_RE.test(employeeNo.value.trim()) && password.value.length > 0 && !busy.value,
)

// 서버 오류 코드 → 화면 문구
function messageOf(e) {
  if (!(e instanceof ApiError)) return '로그인하지 못했습니다. 잠시 뒤 다시 시도해 주세요.'
  switch (e.code) {
    case 'INVALID_CREDENTIALS':
      return '사번 또는 비밀번호가 맞지 않습니다.'
    case 'ACCOUNT_DEACTIVATED':
      return '비활성화 된 계정입니다.'
    case 'ADMIN_ALREADY_LOGGED_IN':
      return e.message || '이미 다른 브라우저에서 로그인 중입니다.'
    case 'VALIDATION_ERROR':
      return e.errors[0]?.reason || e.message
    case 'NETWORK_ERROR':
      return '서버에 연결할 수 없습니다.'
    default:
      return e.message || '로그인하지 못했습니다.'
  }
}

async function onSubmit() {
  if (!canSubmit.value) return
  busy.value = true
  error.value = ''
  try {
    await session.login(employeeNo.value.trim(), password.value)
    password.value = ''
    await router.replace(safeRedirect(route.query.redirect))
  } catch (e) {
    error.value = messageOf(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="login">
    <form class="card" novalidate @submit.prevent="onSubmit">
      <h1 class="brand">OnTrack</h1>
      <p class="sub">의장공장 관제</p>

      <label class="field">
        <span>사번</span>
        <input
          v-model="employeeNo"
          name="employeeNo"
          class="num"
          inputmode="numeric"
          autocomplete="username"
          maxlength="8"
          placeholder="8자리 숫자"
          :aria-invalid="Boolean(noError)"
        />
        <small v-if="noError" class="hint-err">{{ noError }}</small>
      </label>

      <label class="field">
        <span>비밀번호</span>
        <input v-model="password" name="password" type="password" autocomplete="current-password" />
      </label>

      <p v-if="error" class="error" role="alert">{{ error }}</p>

      <button type="submit" class="submit" :disabled="!canSubmit">
        {{ busy ? '확인 중…' : '로그인' }}
      </button>

      <p v-if="isFake" class="fake-hint" data-test="fake-hint">{{ FAKE_LOGIN_HINT }}</p>
    </form>
  </section>
</template>

<style scoped>
.login {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  padding: 16px;
  background: var(--bg-scene);
}
.card {
  width: 340px;
  max-width: 100%;
  padding: 28px 24px;
  background: var(--surface);
  border: 1px solid var(--line);
  border-radius: var(--radius);
  box-shadow: var(--shadow);
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.brand {
  margin: 0;
  font-size: var(--fs-xl);
}
.sub {
  margin: -10px 0 4px;
  color: var(--text-2);
}
.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.field span {
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.field input {
  height: 34px;
  padding: 0 10px;
  border: 1px solid var(--line-strong);
  border-radius: var(--radius);
  background: var(--surface);
  font: inherit;
}
.field input:focus {
  outline: 2px solid var(--select);
  outline-offset: -1px;
}
.hint-err,
.error {
  color: var(--critical);
}
.error {
  margin: 0;
  padding: 8px 10px;
  background: var(--critical-bg);
  border-radius: var(--radius);
}
.submit {
  height: 36px;
  border: 0;
  border-radius: var(--radius);
  background: var(--text);
  color: var(--text-inverse);
  font-weight: 600;
  cursor: pointer;
}
.submit:disabled {
  background: var(--line-strong);
  cursor: default;
}
.fake-hint {
  margin: 0;
  padding: 8px 10px;
  font-size: var(--fs-sm);
  color: var(--text-2);
  background: var(--surface-2);
  border-radius: var(--radius);
}
</style>
