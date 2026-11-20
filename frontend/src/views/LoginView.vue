<script setup>
// 로그인 (사번 8자리 + 비밀번호). docs/api/auth.md
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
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
const { t, language } = useControlLocale()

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

// 오른쪽 장면의 시계 (표시 전용)
const now = ref(new Date())
let clockTimer = null
onMounted(() => {
  clockTimer = setInterval(() => {
    now.value = new Date()
  }, 10000)
})
onBeforeUnmount(() => clearInterval(clockTimer))
const pad2 = (n) => String(n).padStart(2, '0')
const clockText = computed(() => `${pad2(now.value.getHours())}:${pad2(now.value.getMinutes())}`)
const DATE_LOCALE = { ko: 'ko-KR', en: 'en-US', ja: 'ja-JP', 'zh-CN': 'zh-CN', vi: 'vi-VN' }
const dateText = computed(() =>
  new Intl.DateTimeFormat(DATE_LOCALE[language.value] ?? 'ko-KR', {
    year: 'numeric',
    month: 'long',
    day: 'numeric',
    weekday: 'long',
  }).format(now.value),
)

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
    <div class="panel">
      <div class="brand-row">
        <h1 class="brand">OnTrack</h1>
        <span class="brand-sub">{{
          t(
            '부품 공급 위험 관제',
            'Parts supply risk monitoring',
            '部品供給リスク監視',
            '零部件供应风险监控',
            'Giám sát rủi ro cung ứng linh kiện',
          )
        }}</span>
        <DisplayLanguageSettings :translate="false" />
      </div>

      <div class="form-wrap">
        <form class="card" novalidate @submit.prevent="onSubmit">
          <h2 class="title">{{ t('로그인', 'Sign in', 'ログイン', '登录') }}</h2>
          <p class="lead">
            {{
              t(
                '사번과 비밀번호를 입력하세요.',
                'Enter your employee number and password.',
                '社員番号とパスワードを入力してください。',
                '请输入工号和密码。',
                'Nhập mã nhân viên và mật khẩu.',
              )
            }}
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
              :placeholder="
                t(
                  '예: 20261116 (8자리 숫자)',
                  'e.g. 20261116 (8 digits)',
                  '例：20261116（8桁の数字）',
                  '例如：20261116（8位数字）',
                  'VD: 20261116 (8 chữ số)',
                )
              "
              :aria-invalid="Boolean(noError)"
            />
            <small v-if="noError" class="hint-err">{{ noError }}</small>
          </label>

          <label class="field">
            <span>{{ t('비밀번호', 'Password', 'パスワード', '密码') }}</span>
            <input
              v-model="password"
              name="password"
              type="password"
              autocomplete="current-password"
            />
          </label>

          <p v-if="error" class="error" role="alert">{{ error }}</p>

          <button type="submit" class="submit" :disabled="!canSubmit">
            {{
              busy
                ? t('확인 중…', 'Checking…', '確認中…', '正在验证…')
                : t('로그인', 'Sign in', 'ログイン', '登录')
            }}
          </button>

          <p v-if="isFake" class="fake-hint" data-test="fake-hint">{{ FAKE_LOGIN_HINT }}</p>
        </form>
      </div>

      <div class="foot">
        {{
          t(
            '© 2026 3조 OnTrack',
            '© 2026 Team 3 OnTrack',
            '© 2026 3班 OnTrack',
            '© 2026 第3组 OnTrack',
            '© 2026 Nhóm 3 OnTrack',
          )
        }}
      </div>
    </div>

    <div class="scene" aria-hidden="true">
      <div class="clock">{{ clockText }}</div>
      <div class="date">{{ dateText }}</div>
      <div class="plant">
        <div class="plant-en">HWASEONG EVO PLANT</div>
        <div class="plant-ko">
          {{
            t(
              '화성 EVO 플랜트',
              'Hwaseong EVO Plant',
              '華城 EVO プラント',
              '华城 EVO 工厂',
              'Nhà máy EVO Hwaseong',
            )
          }}
        </div>
        <div class="plant-sub">
          {{
            t(
              '의장공장 · AGV 부품 공급 관제',
              'Assembly plant · AGV parts supply monitoring',
              '組立工場・AGV部品供給の監視',
              '总装工厂 · AGV 零部件供应监控',
              'Nhà máy lắp ráp · Giám sát cung ứng linh kiện AGV',
            )
          }}
        </div>
      </div>
      <div class="scene-foot">
        <span>{{
          t(
            '권한이 있는 사용자만 접속할 수 있습니다.',
            'Only authorized users can sign in.',
            '権限のあるユーザーのみ接続できます。',
            '仅授权用户可以登录。',
            'Chỉ người dùng được cấp quyền mới có thể đăng nhập.',
          )
        }}</span>
        <span class="mono">OnTrack SCADA</span>
      </div>
    </div>
  </section>
</template>

<style scoped>
.login {
  display: grid;
  grid-template-columns: 440px 1fr;
  height: 100%;
  background: var(--bg-scene);
}

/* 왼쪽: 로그인 패널 */
.panel {
  display: flex;
  flex-direction: column;
  padding: 40px 48px 28px;
  background: var(--surface);
  border-right: 1px solid var(--line);
  overflow-y: auto;
}
.brand-row {
  display: flex;
  align-items: center;
  gap: 10px;
}
.brand {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  letter-spacing: -0.01em;
}
.brand-sub {
  margin-left: auto;
  color: var(--text-3);
  font-size: var(--fs-sm);
}
.form-wrap {
  margin: auto 0;
  padding: 32px 0;
}
.card {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.title {
  margin: 0 0 -10px;
  font-size: 20px;
  font-weight: 600;
}
.lead {
  margin: 0 0 12px;
  color: var(--text-2);
  line-height: 1.6;
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.field span {
  font-size: var(--fs-sm);
  font-weight: 500;
  color: var(--text-2);
}
.field input {
  height: 38px;
  padding: 0 12px;
  border: 1px solid var(--line);
  border-radius: var(--radius);
  background: var(--surface-2);
  font: inherit;
  font-size: 14px;
  outline: none;
}
.field input[aria-invalid='true'] {
  border-color: var(--critical);
}
.field input:focus {
  border-color: var(--text);
  background: var(--surface);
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
  height: 42px;
  margin-top: 4px;
  border: 0;
  border-radius: var(--radius);
  background: var(--text);
  color: var(--text-inverse);
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
}
.submit:disabled {
  background: var(--line-strong);
  cursor: default;
}
.fake-hint {
  margin: 0;
  padding: 10px 12px;
  font-size: var(--fs-sm);
  line-height: 1.6;
  color: var(--text-2);
  background: var(--surface-2);
  border: 1px solid var(--line);
  border-radius: var(--radius);
}
.foot {
  padding-top: 14px;
  border-top: 1px solid var(--line);
  font-size: var(--fs-sm);
  color: var(--text-3);
}

/* 오른쪽: 잠금화면형 공장 이름 + 시계 */
.scene {
  position: relative;
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 64px 80px;
  /* 배경 사진은 출처 확인 전이라 쓰지 않는다(T3-85 리뷰 의견). 단색 어두운 배경 */
  background: #1c1c1a;
  color: #fff;
}
.scene > * {
  position: relative;
}
.clock {
  font-family: var(--font-mono);
  font-size: 96px;
  line-height: 1;
  letter-spacing: -0.02em;
}
.date {
  margin-top: 14px;
  font-size: 18px;
  color: rgba(255, 255, 255, 0.8);
}
.plant {
  margin-top: 72px;
  padding-top: 24px;
  border-top: 2px solid #fff;
}
.plant-en {
  font-family: var(--font-mono);
  font-size: 14px;
  letter-spacing: 0.24em;
  color: rgba(255, 255, 255, 0.8);
}
.plant-ko {
  margin-top: 10px;
  font-size: 88px;
  font-weight: 600;
  line-height: 1.1;
  letter-spacing: -0.03em;
}
.plant-sub {
  margin-top: 14px;
  font-size: 16px;
  color: rgba(255, 255, 255, 0.8);
}
.scene > .scene-foot {
  position: absolute;
  left: 80px;
  right: 80px;
  bottom: 28px;
  display: flex;
  justify-content: space-between;
  font-size: var(--fs-sm);
  color: rgba(255, 255, 255, 0.65);
}

@media (max-width: 900px) {
  .login {
    grid-template-columns: 1fr;
  }
  .scene {
    display: none;
  }
  .panel {
    padding: 28px 16px;
  }
}
</style>
