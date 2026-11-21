<script setup>
// 그림 카드 틀: 제목·설명·'표 보기'. 그림과 같은 숫자를 표로 바꿔 볼 수 있다(색만으로 읽지 않게).
// table: {head: string[], rows: (string|number|null)[][], num?: number[]} num = 오른쪽 맞춤 열 번호. 없으면 표 버튼을 숨긴다.
import { ref } from 'vue'

defineProps({
  title: { type: String, required: true },
  sub: { type: String, default: '' },
  table: { type: Object, default: null },
})
const showTable = ref(false)
</script>

<template>
  <section class="card chart-frame" data-test="chart-frame">
    <h2 class="cf-title">
      <span>{{ title }}</span>
      <button
        v-if="table"
        type="button"
        class="pv-btn cf-toggle"
        :aria-pressed="showTable"
        data-test="table-toggle"
        @click="showTable = !showTable"
      >
        {{ showTable ? '그림 보기' : '표 보기' }}
      </button>
    </h2>
    <p v-if="sub" class="cf-sub" data-test="chart-sub">{{ sub }}</p>
    <table v-if="table && showTable" class="tbl" data-test="chart-table">
      <thead>
        <tr>
          <th v-for="(h, i) in table.head" :key="i" :class="{ num: table.num?.includes(i) }">
            {{ h }}
          </th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="(row, ri) in table.rows" :key="ri">
          <td v-for="(c, ci) in row" :key="ci" :class="{ num: table.num?.includes(ci) }">
            {{ c ?? '-' }}
          </td>
        </tr>
      </tbody>
    </table>
    <slot v-else />
    <slot name="foot" />
  </section>
</template>

<style scoped>
.cf-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}
.cf-toggle {
  font-size: var(--fs-sm);
  font-weight: 400;
  padding: 1px 8px;
}
.cf-sub {
  margin: -4px 0 8px;
  font-size: var(--fs-sm);
  color: var(--text-2);
}
</style>
