<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import { FileSignature, Search, X } from '@lucide/vue'
import { address, formatMoney } from './utils/format'
import { saveLease } from './api/leases'
import { explain } from './api'
import { houses } from './api/houses'
import DiscardDialog from './DiscardDialog.vue'
import { type House, type HousePage } from './models/house'
import { type Detail, type Lease } from './types/lease'
import { money, periods, yearEnd } from './leases'
import Modal from './Modal.vue'
const props = defineProps<{ today: string; initial?: Lease; renew?: boolean }>()
const emit = defineEmits<{ close: []; saved: [Detail] }>()
const lease = props.initial
const renew = props.renew
const locked = !renew && !!lease?.finished
const firstDay =
  renew && lease ? new Date(Date.parse(lease.end + 'T00:00:00Z') + 86400000).toISOString().slice(0, 10) : ''
const title = renew ? '续租' : lease ? '编辑租约' : '新增租约'
const query = ref('')
const house = shallowRef<House>()
const options = shallowRef<HousePage>()
const opened = ref(false)
const busy = ref(false)
const error = ref('')
const lookupError = ref('')
const tenant = ref(lease?.tenant ?? '')
const phone = ref(lease?.phone ?? '')
const notes = ref(renew ? '' : (lease?.notes ?? ''))
const start = ref(renew ? firstDay : (lease?.start ?? props.today))
const end = ref(renew ? '' : (lease?.end ?? ''))
const cycle = ref(lease?.cycle ?? 1)
const rent = ref<number | string>(lease ? lease.rent / 100 : '')
const deposit = ref<number | string>(!renew && lease ? lease.deposit / 100 : 0)
const label = computed(() => {
  const property = lease ?? house.value
  return property ? property.district + ' · ' + address(property) : ''
})
let seq = 0
let timer = 0
async function lookup() {
  const id = ++seq
  try {
    const data = await houses.page('size=20&q=' + encodeURIComponent(query.value.trim()), 1)
    if (id === seq) {
      options.value = data
      lookupError.value = ''
    }
  } catch (e) {
    if (id === seq) lookupError.value = explain(e)
  }
}
function search() {
  opened.value = true
  options.value = undefined
  seq++
  clearTimeout(timer)
  timer = window.setTimeout(lookup, 160)
}
onBeforeUnmount(() => {
  seq++
  clearTimeout(timer)
})
function choose(row: House) {
  house.value = row
  opened.value = false
  query.value = ''
  rent.value = row.rent || ''
  const months = row.payment.startsWith('押一') ? 1 : row.payment.startsWith('押二') ? 2 : 0
  deposit.value = (Math.round(row.rent * 100) * months) / 100
  cycle.value = ({ 押一付三: 3, 季付: 3, 半年付: 6, 年付: 12 } as Record<string, number>)[row.payment] || 1
}
if (!lease || renew) {
  watch(
    start,
    (now, prev) => {
      if (!end.value || (prev && end.value === yearEnd(prev))) end.value = yearEnd(now)
    },
    { immediate: true },
  )
}
const discard = ref(false)
const fields = computed(() => ({
  tenant: tenant.value,
  phone: phone.value,
  start: start.value,
  end: end.value,
  rent: rent.value,
  deposit: deposit.value,
  cycle: cycle.value,
  notes: notes.value,
}))
// 等自动带出的续租日期和默认到期日都就绪后再记录初值。
const initialFields = JSON.stringify(fields.value)
async function submit() {
  if (!lease && !house.value) {
    error.value = '请先搜索并选择房源'
    return
  }
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    const data = await saveLease(fields.value, house.value, lease, renew)
    emit('saved', data)
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = false
  }
}
function close() {
  if (busy.value) return
  if (house.value || JSON.stringify(fields.value) !== initialFields) discard.value = true
  else emit('close')
}
</script>

<template>
  <Modal :title="title" class="lease-form" @close="close">
    <header class="dialog-title">
      <FileSignature />
      <h2>{{ title }}</h2>
      <button class="icon" aria-label="关闭" @click="close"><X /></button>
    </header>
    <form @submit.prevent="submit">
      <div class="form-stack">
        <div class="label picker">
          {{ lease ? '签约房源' : '选择房源' }}
          <div v-if="lease || house" class="between hint">
            <strong>{{ label }}</strong>
            <span v-if="renew && lease">原租约 {{ lease.end }} 到期</span>
            <button v-if="!lease" type="button" class="link" @click="house = undefined">重新选择</button>
          </div>
          <template v-else>
            <div class="field">
              <Search /><input
                v-model="query"
                type="search"
                autocomplete="off"
                maxlength="90"
                placeholder="输入小区或门牌，选择房源"
                aria-label="选择房源"
                @input="search"
                @focus="search"
                @blur="opened = false"
                @keydown.enter.prevent="search"
                @keydown.esc.stop="opened = false"
              />
            </div>
            <div v-if="opened" class="choices">
              <small v-if="lookupError">{{ lookupError }}</small>
              <small v-else-if="!options">正在查找…</small>
              <small v-else-if="!options.items.length">没有匹配的房源，请先在房源管理中建档</small>
              <template v-else>
                <button
                  v-for="h in options.items"
                  :key="h.id"
                  type="button"
                  class="between"
                  @mousedown.prevent
                  @click="choose(h)"
                >
                  <strong>{{ address(h) }}</strong>
                  <small
                    >{{ h.district }} · {{ h.status }} ·
                    {{ h.rent ? formatMoney(h.rent) + ' 元/月' : '租金待定' }}</small
                  >
                </button>
                <small v-if="options.total > options.items.length">仅显示前 20 套，请输入更详细的门牌</small>
              </template>
            </div>
          </template>
        </div>
        <div class="form-grid">
          <label class="s6"
            >租客姓名<input v-model.trim="tenant" required maxlength="50" placeholder="请输入租客姓名"
          /></label>
          <label class="s6"
            >租客电话<input
              v-model.trim="phone"
              required
              type="tel"
              maxlength="30"
              placeholder="请输入联系电话"
          /></label>
          <label class="s6"
            >起租日<input
              v-model="start"
              :disabled="locked"
              type="date"
              required
              :min="firstDay || '0001-01-01'"
              max="9999-12-31"
          /></label>
          <label class="s6"
            >到期日（含当天）<input
              v-model="end"
              :disabled="locked"
              type="date"
              required
              :min="start"
              max="9999-12-31"
          /></label>
          <label class="s4"
            >月租（元）<input
              v-model="rent"
              :disabled="locked"
              type="number"
              required
              min="0.01"
              step="0.01"
              placeholder="月租金"
          /></label>
          <label class="s4"
            >押金（元）<input v-model="deposit" :disabled="locked" type="number" required min="0" step="0.01"
          /></label>
          <label class="s4"
            >收租周期<select v-model="cycle" :disabled="locked">
              <option v-for="(v, k) in periods" :key="k" :value="+k">{{ v }}</option>
            </select></label
          >
        </div>
        <label
          >租约备注<textarea
            v-model="notes"
            maxlength="1000"
            rows="2"
            placeholder="选填，可记录租约约定"
          ></textarea>
        </label>
        <small v-if="renew && lease"
          >确认后生成新租约。原收付记录和押金余额
          {{ money(lease.held) }} 保留在原租约中单独结算。续租无需另收押金时请填 0。</small
        >
        <small v-else-if="locked">租约已结束，仅可修改租客姓名、电话和备注。</small>
        <small v-else-if="lease">
          <template v-if="lease.received || lease.held"
            >已收租金 {{ money(lease.received) }}，押金余额 {{ money(lease.held) }}。</template
          >
          修改租期、月租或周期后将重算账单，已收租金按账期先后抵扣，原收付记录保留。
        </small>
        <small v-else
          >每期首日收租，尾月不足一个月按该租赁月实际天数折算。签约后请按线下实收金额登记租金及押金。</small
        >
        <div v-if="error" role="alert" class="error">{{ error }}</div>
      </div>
      <footer class="dialog-actions">
        <button type="button" @click="close">取消</button>
        <button class="primary" :disabled="busy">
          {{ renew ? '确认续租' : lease ? '保存修改' : '确认签约' }}
        </button>
      </footer>
    </form>
    <DiscardDialog
      v-if="discard"
      message="本次填写的租约信息尚未保存。"
      @cancel="discard = false"
      @discard="emit('close')"
    />
  </Modal>
</template>

<style scoped>
.lease-form {
  width: min(640px, 95vw);
}
.picker {
  position: relative;
}
.picker .hint {
  flex-wrap: wrap;
  overflow-wrap: anywhere;
}
.picker .hint span {
  color: #526d98;
}
.choices {
  position: absolute;
  top: calc(100% + 4px);
  background: white;
  border: 1px solid var(--border);
  border-radius: 8px;
  width: 100%;
  z-index: 2;
  box-shadow: 0 5px 22px #1227471c;
  max-height: 260px;
  overflow: auto;
}
.choices > small {
  padding: 12px;
}
.choices button {
  width: 100%;
  border: 0;
  height: 40px;
  justify-content: space-between;
}
.choices strong {
  overflow: hidden;
  text-overflow: ellipsis;
}
.choices button small {
  flex: none;
}
input:user-invalid {
  border-color: var(--red);
  box-shadow: 0 0 0 2px #f4303010;
}
@media (max-width: 520px) {
  .s4 {
    grid-column: span 6;
  }
  .choices button small {
    display: none;
  }
}
</style>
