<script setup lang="ts">
import { ChartColumn, X } from '@lucide/vue'
import { useRentStatistics } from './composables/useRentStatistics'
import { money } from './leases'
import Modal from './Modal.vue'

const props = defineProps<{ today: string }>()
const emit = defineEmits<{ close: [] }>()
const { scopes, scope, years, year, months, month, report, loading, error, isCurrent, goToCurrent, load } =
  useRentStatistics(props.today)
</script>

<template>
  <Modal class="rent-statistics" title="收租统计" @close="emit('close')">
    <header class="dialog-title">
      <ChartColumn />
      <h2>收租统计</h2>
      <button class="icon" aria-label="关闭" @click="emit('close')"><X /></button>
    </header>
    <div class="period-selector row">
      <div class="scopes" role="group" aria-label="统计范围">
        <button
          v-for="option in scopes"
          :key="option"
          :aria-pressed="scope === option"
          @click="scope = option"
        >
          {{ option }}
        </button>
      </div>
      <template v-if="scope !== '全部'">
        <select v-model="year" aria-label="统计年份">
          <option v-for="value in years" :key="value" :value="value">{{ value }} 年</option>
        </select>
        <select v-if="scope === '按月'" v-model="month" aria-label="统计月份">
          <option v-for="value in months" :key="value" :value="value">{{ Number(value) }} 月</option>
        </select>
        <button class="link" :disabled="isCurrent" @click="goToCurrent">
          {{ scope === '按月' ? '本月' : '本年' }}
        </button>
      </template>
      <small v-else>全部租期与收付记录</small>
    </div>
    <div class="scroll figures" aria-live="polite" :aria-busy="loading">
      <p v-if="error" class="error" role="alert">
        {{ error }} <button class="link" @click="load">重试</button>
      </p>
      <template v-if="report">
        <section>
          <div class="between">
            <h3>租金账单</h3>
            <small>共 {{ report.billCount }} 期 · {{ report.unpaidCount }} 期未收齐</small>
          </div>
          <div class="totals">
            <div>
              <small>应收租金</small><strong>{{ money(report.billed) }}</strong>
            </div>
            <div>
              <small>已收租金</small><strong class="success">{{ money(report.paid) }}</strong>
            </div>
            <div>
              <small>待收租金</small><strong class="blue">{{ money(report.billed - report.paid) }}</strong>
            </div>
          </div>
          <div class="arrears between">
            <span>待收中已逾期</span>
            <strong :class="{ red: report.overdue }">{{ money(report.overdue) }}</strong>
          </div>
          <small>按应收日统计所选范围内的账单，含尚未到期的租金。预收和补交按账期先后抵扣。</small>
        </section>
        <section>
          <h3>实际收付</h3>
          <div class="totals">
            <div>
              <small>收取租金</small><strong>{{ money(report.collected) }}</strong>
            </div>
            <div>
              <small>退还租金</small><strong>{{ money(report.refunded) }}</strong>
            </div>
            <div>
              <small>净入账</small
              ><strong :class="report.collected < report.refunded ? 'red' : 'success'">
                {{ money(report.collected - report.refunded) }}
              </strong>
            </div>
          </div>
          <small>按收付日期统计，净入账为收取租金减去退还租金。</small>
        </section>
      </template>
      <p v-else-if="loading" class="empty">正在统计…</p>
    </div>
    <footer class="dialog-actions">
      <small>统计全部租约，不含押金和已作废的流水。</small>
      <button @click="emit('close')">关闭</button>
    </footer>
  </Modal>
</template>

<style scoped>
.rent-statistics[open] {
  display: flex;
  flex-direction: column;
  width: min(630px, 94vw);
}
.period-selector {
  padding: 14px 24px 0;
  flex-wrap: wrap;
}
.period-selector select {
  width: auto;
}
.scopes {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  border-radius: 8px;
  background: #eff3fa;
  margin-right: auto;
}
.scopes button {
  padding: 0 13px;
  height: 30px;
  background: transparent;
  border: 0;
  color: #50617c;
  box-shadow: none;
}
.scopes button[aria-pressed='true'] {
  color: var(--blue);
  background: white;
  font-weight: 600;
  box-shadow: 0 1px 3px #16387022;
}
.figures {
  padding: 18px 24px 22px;
  min-height: 0;
  height: 398px;
}
.figures > p:only-child {
  min-height: min(300px, 35vh);
}
section + section {
  margin-top: 20px;
  border-top: 1px solid var(--border);
  padding-top: 18px;
}
.totals {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin: 10px 0;
  padding: 14px 16px;
  background: #f4f7fc;
  border-radius: 8px;
}
.totals strong {
  display: block;
  font-size: 19px;
  margin-top: 4px;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.arrears {
  margin: 10px 0;
}
.dialog-actions small {
  margin-right: auto;
}
</style>
