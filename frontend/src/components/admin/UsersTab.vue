<script setup>
// 사용자 탭: 관제 요원 목록(페이지) · 발급 · 사용/중지 (docs/api/auth.md, 역할 변경·ADMIN 추가는 없음)
// 중지하면 그 사람의 로그인이 바로 끊긴다(서버) → 확인창을 띄운다.
import { computed, onMounted, ref } from 'vue'
import { PAGE_SIZE, checkNewUser, createUser, fetchUsers, setUserActive } from '@/api/users'
import { mdhm } from '@/components/control/format'
import ConfirmDialog from '@/components/plans/ConfirmDialog.vue'
import { useControlLocale } from '@/domain/controlLocale'
import '@/components/plans/plans.css'
import './admin.css'
const { t } = useControlLocale()
const validationReason = (ko) => t(ko, 'Validation error', '検証エラー', '验证错误')
const errorDetail = (message) =>
  t(message || '알 수 없는 오류', message || 'Unknown error', 'サーバーエラー', '服务器错误')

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
    listError.value = `${t('목록을 불러오지 못했습니다', 'Could not load the list', '一覧を読み込めませんでした', '无法加载列表')}: ${errorDetail(e?.message)}`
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
const errorOf = (field) =>
  fieldErrors.value.filter((e) => e.field === field).map((e) => validationReason(e.reason))

async function onCreate() {
  if (creating.value) return
  say('')
  fieldErrors.value = checkNewUser(draft.value)
  if (fieldErrors.value.length) return
  creating.value = true
  try {
    const u = await createUser(draft.value)
    say(
      t(
        `${u?.employeeNo ?? draft.value.employeeNo} ${u?.name ?? ''} 계정을 만들었습니다. 비밀번호는 본인에게 따로 알려 주세요.`,
        `Created account ${u?.employeeNo ?? draft.value.employeeNo} ${u?.name ?? ''}. Share the password privately.`,
        `アカウント ${u?.employeeNo ?? draft.value.employeeNo} ${u?.name ?? ''} を作成しました。パスワードは本人に個別に伝えてください。`,
        `已创建账户 ${u?.employeeNo ?? draft.value.employeeNo} ${u?.name ?? ''}。请单独告知本人密码。`,
        `Đã tạo tài khoản ${u?.employeeNo ?? draft.value.employeeNo} ${u?.name ?? ''}. Hãy báo mật khẩu riêng cho người dùng.`,
      ),
    )
    draft.value = { employeeNo: '', name: '', password: '' }
    await load()
  } catch (e) {
    if (e?.status === 400 && e.errors?.length) fieldErrors.value = e.errors
    else if (e?.status === 409) fieldErrors.value = [{ field: 'employee_no', reason: e.message }]
    else
      say(
        `${t('만들지 못했습니다', 'Could not create the account', '作成できませんでした', '无法创建账户')}: ${errorDetail(e?.message)}`,
        true,
      )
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
        ? t(
            `${u.employeeNo} 다시 사용합니다. 새로 로그인해야 합니다.`,
            `${u.employeeNo} is active again. A new login is required.`,
            `${u.employeeNo} を再有効化しました。再ログインが必要です。`,
            `${u.employeeNo} 已重新启用，需要重新登录。`,
            `${u.employeeNo} đã được kích hoạt lại. Cần đăng nhập mới.`,
          )
        : t(
            `${u.employeeNo} 중지했습니다. 로그인이 끊겼습니다.`,
            `${u.employeeNo} was suspended and signed out.`,
            `${u.employeeNo} を停止し、ログアウトしました。`,
            `${u.employeeNo} 已停用并退出登录。`,
            `${u.employeeNo} đã bị tạm ngưng và đăng xuất.`,
          ),
    )
    await load()
  } catch (e) {
    say(
      `${t('바꾸지 못했습니다', 'Could not update the account', '変更できませんでした', '无法更新账户')}: ${errorDetail(e?.message)}`,
      true,
    )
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
      class="aa-msg"
      :class="{ bad: messageBad }"
      role="status"
      data-test="users-message"
    >
      {{ message }}
    </p>

    <section
      class="ut-new"
      :aria-label="t('관제 요원 발급', 'Create operator', '管制担当者の発行', '创建监控员')"
    >
      <h2>
        {{ t('관제 요원 발급', 'Create operator', '管制担当者の発行', '创建监控员') }}
        <span class="sub">{{
          t(
            '역할은 항상 관제 요원입니다. 관리자는 1명이라 추가할 수 없습니다.',
            'The role is always operator. Only one administrator is allowed.',
            '役割は常に管制担当者です。管理者は1人のみです。',
            '角色始终为监控员，管理员只能有一名。',
          )
        }}</span>
      </h2>
      <form class="new" novalidate data-test="user-form" @submit.prevent="onCreate">
        <label class="fld">
          <span>{{
            t(
              '사번 (8자리 숫자)',
              'Employee number (8 digits)',
              '社員番号（8桁）',
              '工号（8位数字）',
            )
          }}</span>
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
          <span>{{ t('이름', 'Name', '名前', '姓名') }}</span>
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
          <span>{{
            t(
              '처음 비밀번호 (영문+숫자)',
              'Initial password (letters + numbers)',
              '初期パスワード（英字＋数字）',
              '初始密码（字母+数字）',
            )
          }}</span>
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
        <button type="submit" class="aa-btn primary" :disabled="creating" data-test="user-create">
          {{
            creating
              ? t('만드는 중…', 'Creating…', '作成中…', '正在创建…')
              : t('발급', 'Create', '発行', '创建')
          }}
        </button>
      </form>
    </section>

    <div class="aa-bar">
      <span class="aa-count"
        >{{ t('관제 요원', 'Operators', '管制担当者', '监控员') }}
        <span class="mono">{{ total }}</span
        >{{ t('명', 'users', '人', '人', 'người dùng') }}</span
      >
      <div class="aa-right">
        <button type="button" class="aa-btn" :disabled="loading" @click="load">
          {{ t('새로 고침', 'Refresh', '更新', '刷新') }}
        </button>
      </div>
    </div>
    <p v-if="listError" class="aa-msg bad">{{ listError }}</p>
    <div class="aa-body">
      <section
        class="aa-grid"
        :aria-label="t('관제 요원 목록', 'Operator list', '管制担当者一覧', '监控员列表')"
      >
        <table>
          <thead>
            <tr>
              <th scope="col">{{ t('사번', 'Employee number', '社員番号', '工号') }}</th>
              <th scope="col">{{ t('이름', 'Name', '名前', '姓名') }}</th>
              <th scope="col">{{ t('상태', 'Status', '状態', '状态') }}</th>
              <th scope="col">{{ t('만든 시각', 'Created', '作成日時', '创建时间') }}</th>
              <th scope="col">
                {{ t('마지막 로그인', 'Last login', '最終ログイン', '最后登录') }}
              </th>
              <th scope="col" class="r">
                <span class="sr">{{ t('동작', 'Actions', '操作', '操作') }}</span>
              </th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="u in users" :key="u.employeeNo" data-test="user-row">
              <td class="mono key">{{ u.employeeNo }}</td>
              <td>{{ u.name }}</td>
              <td>
                <span class="ut-state" :class="{ off: !u.active }">{{
                  u.active
                    ? t('사용', 'Active', '有効', '启用')
                    : t('중지', 'Suspended', '停止', '停用')
                }}</span>
              </td>
              <td class="mono">{{ u.createdAt ? mdhm(u.createdAt) : '—' }}</td>
              <td class="mono">{{ u.lastLoginAt ? mdhm(u.lastLoginAt) : '—' }}</td>
              <td>
                <div class="ad-row-actions">
                  <button
                    type="button"
                    class="aa-btn sm"
                    :disabled="toggling"
                    data-test="user-toggle"
                    @click="onToggle(u)"
                  >
                    {{
                      u.active
                        ? t('중지', 'Suspend', '停止', '停用')
                        : t('다시 사용', 'Reactivate', '再有効化', '重新启用')
                    }}
                  </button>
                </div>
              </td>
            </tr>
            <tr v-if="!users.length && !loading">
              <td colspan="6" class="dim">
                {{
                  t('관제 요원이 없습니다', 'No operators', '管制担当者がいません', '没有监控员')
                }}
              </td>
            </tr>
          </tbody>
        </table>
      </section>
    </div>
    <footer v-if="pages > 1" class="pager">
      <button type="button" class="aa-btn sm" :disabled="page === 0" @click="go(page - 1)">
        {{ t('이전', 'Previous', '前へ', '上一页') }}
      </button>
      <span class="mono">{{ page + 1 }} / {{ pages }}</span>
      <button type="button" class="aa-btn sm" :disabled="page + 1 >= pages" @click="go(page + 1)">
        {{ t('다음', 'Next', '次へ', '下一页') }}
      </button>
    </footer>

    <ConfirmDialog
      :open="!!confirmUser"
      :title="t('관제 요원 중지', 'Suspend operator', '管制担当者を停止', '停用监控员')"
      :confirm-text="t('중지', 'Suspend', '停止', '停用')"
      :busy="toggling"
      @confirm="toggle(confirmUser, false)"
      @cancel="confirmUser = null"
    >
      <p class="dlg-text">
        <b class="mono">{{ confirmUser?.employeeNo }}</b> {{ confirmUser?.name }}
        {{
          t(
            '계정을 중지합니다.',
            'account will be suspended.',
            'のアカウントを停止します。',
            '账户将被停用。',
          )
        }}
      </p>
      <p class="dlg-text sub">
        {{
          t(
            '지금 로그인한 브라우저도 모두 바로 끊깁니다. 다시 사용하면 새로 로그인해야 합니다.',
            'All current browser sessions will be disconnected. Reactivation requires a new login.',
            '現在ログイン中のブラウザーはすべて切断されます。再有効化後は再ログインが必要です。',
            '当前已登录的浏览器会立即断开，重新启用后需要重新登录。',
          )
        }}
      </p>
    </ConfirmDialog>
  </div>
</template>

<style scoped>
.ut {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.ut-new {
  flex: none;
  padding: 10px 16px 12px;
  background: var(--surface);
  border-bottom: 1px solid var(--line);
}
.ut-new h2 {
  margin: 0 0 8px;
  font-size: var(--fs-md);
  font-weight: 600;
}
.ut-new h2 .sub {
  margin-left: 8px;
  color: var(--text-2);
  font-size: var(--fs-sm);
  font-weight: 400;
}
.new {
  display: flex;
  flex-direction: row;
  align-items: flex-start;
  flex-wrap: wrap;
  gap: 8px 12px;
}
.new > .aa-btn {
  margin-top: 19px;
  height: 30px;
}
.fld {
  display: flex;
  flex-direction: column;
  gap: 3px;
  width: 200px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
.ut-state {
  font-size: var(--fs-sm);
}
.ut-state.off {
  color: var(--critical);
}
.pager {
  flex: none;
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  padding: 8px 16px;
  background: var(--surface);
  border-top: 1px solid var(--line);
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
