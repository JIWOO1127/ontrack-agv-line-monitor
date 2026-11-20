<script setup>
// 로그인 (사번 8자리 + 비밀번호). docs/api/auth.md
import { computed, ref, shallowRef } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { apiMode } from '@/api/mode'
import { ApiError } from '@/api/http'
import { EMPLOYEE_NO_RE, FAKE_LOGIN_HINT } from '@/api/auth'
import { useSessionStore } from '@/stores/session'
import { safeRedirect } from '@/router/redirect'
import { useControlLocale } from '@/domain/controlLocale'
import DisplayLanguageSettings from '@/components/layout/DisplayLanguageSettings.vue'

const session = useSessionStore()
const router = useRouter()
const route = useRoute()
const { t } = useControlLocale()

const isFake = apiMode() !== 'server'
const employeeNo = ref('')
const password = ref('')
const busy = ref(false)
const failure = shallowRef(null)
const error = computed(() => (failure.value ? messageOf(failure.value) : ''))

const noError = computed(() =>
  employeeNo.value && !EMPLOYEE_NO_RE.test(employeeNo.value.trim())
    ? t(
        '사번은 8자리 숫자입니다.',
        'Employee numbers have eight digits.',
        '社員番号は 8 桁の数字です。',
        '工号为 8 位数字。',
      )
    : '',
)
const canSubmit = computed(
  () => EMPLOYEE_NO_RE.test(employeeNo.value.trim()) && password.value.length > 0 && !busy.value,
)

// 서버 오류 코드 → 화면 문구
function messageOf(e) {
  if (!(e instanceof ApiError))
    return t(
      '로그인하지 못했습니다. 잠시 뒤 다시 시도해 주세요.',
      'Sign-in failed. Try again shortly.',
      'ログインできませんでした。しばらくしてから再試行してください。',
      '登录失败，请稍后重试。',
    )
  switch (e.code) {
    case 'INVALID_CREDENTIALS':
      return t(
        '사번 또는 비밀번호가 맞지 않습니다.',
        'The employee number or password is incorrect.',
        '社員番号またはパスワードが正しくありません。',
        '工号或密码不正确。',
      )
    case 'ACCOUNT_DEACTIVATED':
      return t(
        '비활성화 된 계정입니다.',
        'This account is disabled.',
        'このアカウントは無効です。',
        '此账号已停用。',
      )
    case 'ADMIN_ALREADY_LOGGED_IN':
      return t(
        e.message || '이미 다른 브라우저에서 로그인 중입니다.',
        'This administrator is already signed in on another browser.',
        '管理者は別のブラウザーですでにログインしています。',
        '此管理员已在其他浏览器中登录。',
      )
    case 'VALIDATION_ERROR':
      return t(
        e.errors[0]?.reason || e.message,
        'Check the employee number and password.',
        '社員番号とパスワードを確認してください。',
        '请检查工号和密码。',
      )
    case 'NETWORK_ERROR':
      return t(
        '서버에 연결할 수 없습니다.',
        'Could not connect to the server.',
        'サーバーに接続できません。',
        '无法连接服务器。',
      )
    default:
      return t(
        e.message || '로그인하지 못했습니다.',
        'Sign-in failed.',
        'ログインできませんでした。',
        '登录失败。',
      )
  }
}

async function onSubmit() {
  if (!canSubmit.value) return
  busy.value = true
  failure.value = null
  try {
    await session.login(employeeNo.value.trim(), password.value)
    password.value = ''
    await router.replace(safeRedirect(route.query.redirect))
  } catch (e) {
    failure.value = e
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="login">
    <form class="card" novalidate @submit.prevent="onSubmit">
      <div class="login-heading">
        <h1 class="brand">OnTrack</h1>
        <DisplayLanguageSettings :translate="false" />
      </div>
      <p class="sub">
        {{ t('의장공장 관제', 'Assembly plant monitoring', '組立工場の監視', '总装工厂监控') }}
      </p>

      <label class="field">
        <span>{{ t('사번', 'Employee number', '社員番号', '工号') }}</span>
        <input
          v-model="employeeNo"
          name="employeeNo"
          class="num"
          inputmode="numeric"
          autocomplete="username"
          maxlength="8"
          :placeholder="t('8자리 숫자', '8 digits', '8 桁の数字', '8 位数字')"
          :aria-invalid="Boolean(noError)"
        />
        <small v-if="noError" class="hint-err">{{ noError }}</small>
      </label>

      <label class="field">
        <span>{{ t('비밀번호', 'Password', 'パスワード', '密码') }}</span>
        <input v-model="password" name="password" type="password" autocomplete="current-password" />
      </label>

      <p v-if="error" class="error" role="alert">{{ error }}</p>

      <button type="submit" class="submit" :disabled="!canSubmit">
        {{
          busy
            ? t('확인 중…', 'Checking…', '確認中…', '正在验证…')
            : t('로그인', 'Sign in', 'ログイン', '登录')
        }}
      </button>

      <p v-if="isFake" class="fake-hint" data-test="fake-hint">
        {{
          t(
            FAKE_LOGIN_HINT,
            'Demo mode: use any eight-digit employee number. Use admin as the password for administrator access.',
            'デモモードでは任意の 8 桁の社員番号を使います。管理者として入るにはパスワードに admin を入力してください。',
            '演示模式可使用任意 8 位工号。以管理员身份登录时请输入密码 admin。',
          )
        }}
      </p>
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
.login-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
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
