<script setup lang="ts">
import { computed, ref, shallowRef, watch } from 'vue'
import { ReceiptText, X, Wallet } from '@lucide/vue'
import { getLease, getSettlement, recordPayment, endLease, voidPayment } from './api/leases'
import { useLeaseRefresh } from './composables/useLeaseRefresh'
import { explain, session } from './api'
import { dateText, address } from './utils/format'
import { type Detail, type Entry, type Settlement } from './types/lease'
import { money, paymentOptions, periods, badge, renewable } from './leases'
import Modal from './Modal.vue'
import DiscardDialog from './DiscardDialog.vue'
import LeaseForm from './LeaseForm.vue'

const props = defineProps<{ initial: Detail }>()
const emit = defineEmits<{ close: []; changed: []; related: [number]; renewed: [Detail] }>()
const data = shallowRef(props.initial)
const lease = computed(() => data.value.lease)
const today = computed(() => data.value.today)
const tab = ref(0)
const busy = ref(false)
const error = ref('')
const editing = ref<'edit' | 'renew'>()
function edited(detail: Detail) {
  data.value = detail
  editing.value = undefined
  emit('changed')
}
const action = ref('')
const amount = ref<number | string>('')
const kind = ref('')
const date = ref('')
const note = ref('')
const entry = ref<Entry>()
const beforeStart = computed(() => lease.value.start > today.value)
const endAction = computed(() => (beforeStart.value ? '取消预约' : '办理退租'))
const ceiling = computed(() => (lease.value.end < today.value ? lease.value.end : today.value))

const settlement = shallowRef<Settlement>()
const kinds = computed(() => paymentOptions(lease.value))
const limit = computed(() => kinds.value.find((k) => k.name === kind.value)?.max ?? 0)
const payLabel = computed(() => (lease.value.refund ? '登记收退' : '登记收款'))
const inPayment = computed(() => action.value === payLabel.value)
const prompt = computed(() =>
  lease.value.state !== '待结算'
    ? ''
    : lease.value.checkedOut
      ? '退租已办理，请按实际收付分别登记剩余款项。'
      : '原租约已到期，请在本租约中结清剩余租金和押金。',
)
function setDefault() {
  const choice = kinds.value.find((k) => k.name === kind.value)
  amount.value = choice ? (choice.default / 100).toFixed(2) : ''
}
const discard = ref(false)
// 只同步正在浏览的详情，期间不改变当前标签、编辑草稿或收付表单。
let lastRevision = ''
useLeaseRefresh(
  () => Boolean(editing.value || action.value || busy.value),
  () => lastRevision,
  async (revision, stale) => {
    const before = data.value
    const latest = await getLease(before.lease.id)
    if (stale() || before !== data.value) return
    data.value = latest
    lastRevision = revision
  },
)
const entryFields = () => JSON.stringify([kind.value, amount.value, date.value, note.value])
let initialFields = ''
function open(name: string, selected?: Entry) {
  error.value = ''
  note.value = ''
  entry.value = selected
  kind.value = kinds.value[0]?.name ?? ''
  setDefault()
  date.value = name === endAction.value ? ceiling.value : today.value
  initialFields = entryFields()
  action.value = name
}
let ticket = 0
watch([action, date], async () => {
  settlement.value = undefined
  const id = ++ticket
  if (action.value !== endAction.value) return
  error.value = ''
  if (!date.value) return
  try {
    const result = await getSettlement(lease.value.id, date.value)
    if (id !== ticket) return
    if (result.version !== lease.value.version) {
      error.value = '租约已更新，请关闭详情后重新打开核对'
      return
    }
    settlement.value = result
  } catch (e) {
    if (id === ticket) error.value = explain(e)
  }
})
function dismiss() {
  if (busy.value) return
  if (entryFields() !== initialFields) discard.value = true
  else closeAction()
}
function closeAction() {
  discard.value = false
  action.value = ''
}
async function save() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  try {
    let response: Detail
    if (inPayment.value) {
      response = await recordPayment(lease.value, kind.value, amount.value, date.value, note.value)
    } else if (action.value === endAction.value) {
      response = await endLease(lease.value, date.value, note.value)
    } else {
      if (!entry.value) return
      response = await voidPayment(lease.value, entry.value.id, note.value)
    }
    action.value = ''
    data.value = response
    tab.value = 1
    emit('changed')
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Modal wide title="租约详情" class="lease-details" @close="emit('close')">
    <header class="dialog-title">
      <ReceiptText />
      <h2>租约详情</h2>
      <span class="badge" :class="badge(lease)">{{ lease.state }}</span>
      <button v-if="lease.previousId" class="link" @click="emit('related', lease.previousId)">
        查看原租约
      </button>
      <button v-if="lease.renewalId" class="link" @click="emit('related', lease.renewalId)">查看续租</button>
      <button class="icon" aria-label="关闭" @click="emit('close')"><X /></button>
    </header>
    <div class="intro">
      <div>
        <h3>{{ address(lease) }}</h3>
        <p>{{ lease.district }}&ensp;·&ensp;{{ lease.tenant }}&ensp;{{ lease.phone }}</p>
        <small
          >{{ lease.start }} 至 {{ lease.end }}&ensp;·&ensp;{{ money(lease.rent) }} / 月&ensp;·&ensp;{{
            periods[lease.cycle]
          }}</small
        >
      </div>
      <div class="row">
        <button @click="editing = 'edit'">编辑租约</button>
        <button v-if="renewable(lease)" @click="editing = 'renew'">续租</button>
        <button v-if="!lease.finished && !lease.renewalId" @click="open(endAction)">{{ endAction }}</button>
        <button v-if="kinds.length" class="primary" @click="open(payLabel)"><Wallet />{{ payLabel }}</button>
      </div>
    </div>
    <div class="summary">
      <div>
        <small>租期应收租金</small><strong>{{ money(lease.balance.total) }}</strong>
      </div>
      <div>
        <small>已收租金</small><strong>{{ money(lease.received) }}</strong>
      </div>
      <div>
        <small>当前待收租金</small
        ><strong :class="{ red: lease.balance.overdue }">{{ money(lease.balance.due) }}</strong>
      </div>
      <div>
        <small>押金余额 / 约定押金</small
        ><strong>{{ money(lease.held) }} / {{ money(lease.deposit) }}</strong>
      </div>
      <div v-if="lease.finished">
        <small>待退总额</small><strong :class="{ red: lease.refund }">{{ money(lease.refund) }}</strong>
      </div>
      <div v-else>
        <small>待收押金</small><strong>{{ money(lease.depositDue) }}</strong>
      </div>
    </div>
    <div v-if="prompt" class="hint">{{ prompt }}</div>
    <div class="tabs editor-tabs">
      <button
        v-for="(name, i) in ['租金账单', '收付记录', '租约信息']"
        :key="name"
        :class="{ selected: tab === i }"
        @click="tab = i"
      >
        {{ name }}<span v-if="i < 2">{{ i === 0 ? data.bills.length : data.payments.length }}</span>
      </button>
    </div>
    <div class="scroll" :key="tab">
      <template v-if="tab === 0">
        <table v-if="data.bills.length">
          <thead>
            <tr>
              <th>期次</th>
              <th>计租区间</th>
              <th>应收日</th>
              <th>应收</th>
              <th>实收</th>
              <th>剩余</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="(b, i) in data.bills" :key="b.start">
              <td>{{ i + 1 }}</td>
              <td>{{ b.start }} 至 {{ b.end }}</td>
              <td>{{ b.start }}</td>
              <td>{{ money(b.due) }}</td>
              <td>{{ money(b.paid) }}</td>
              <td>{{ money(b.due - b.paid) }}</td>
              <td>
                <span v-if="b.paid === b.due" class="badge green">已收齐</span>
                <span v-else-if="b.start < today" class="badge red">已欠租</span>
                <span v-else-if="b.start === today" class="badge orange">今日应收</span>
                <span v-else class="badge">未到期</span>
              </td>
            </tr>
          </tbody>
        </table>
        <div v-else class="empty">预约已取消，无应收租金</div>
      </template>
      <template v-if="tab === 1">
        <table v-if="data.payments.length">
          <thead>
            <tr>
              <th>收付日期</th>
              <th>款项</th>
              <th>金额</th>
              <th>登记人 / 时间</th>
              <th>备注</th>
              <th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in data.payments" :key="row.id">
              <td>{{ row.paidOn }}</td>
              <td>{{ row.delta < 0 ? '退' : '' }}{{ row.category }}</td>
              <td :class="{ voided: row.voidedBy }">{{ money(Math.abs(row.delta)) }}</td>
              <td>
                {{ row.operator }}<small>{{ dateText(row.createdAt) }}</small>
              </td>
              <td class="memo">
                {{ row.note || '—'
                }}<small v-if="row.voidedBy"
                  >{{ row.voidedBy }} 于 {{ dateText(row.voidedAt) }} 作废，{{ row.reason }}</small
                >
              </td>
              <td>
                <span v-if="row.voidedBy" class="red">已作废</span>
                <template v-else
                  ><span class="success">已登记</span>
                  <template v-if="session.user?.admin"
                    ><i /><button class="text-btn" @click="open('作废流水', row)">作废</button></template
                  >
                </template>
              </td>
            </tr>
          </tbody>
        </table>
        <div v-else class="empty">暂无收付记录</div>
      </template>
      <dl v-else>
        <dt>签约登记</dt>
        <dd>{{ lease.author }}&#x3000;{{ dateText(lease.createdAt) }}</dd>
        <dt>租约备注</dt>
        <dd>{{ lease.notes || '—' }}</dd>
        <template v-if="lease.checkedOut">
          <dt>{{ lease.checkedOut < lease.start ? '取消预约' : '退租登记' }}</dt>
          <dd>{{ lease.closer }}&#x3000;{{ lease.checkedOut }}</dd>
          <dt>结算备注</dt>
          <dd>{{ lease.closingNote || '—' }}</dd>
        </template>
      </dl>
    </div>
    <footer class="dialog-actions">
      <small class="foot-info">租金按账期先后抵扣。这里只登记已在线下完成的收付。</small>
      <button @click="emit('close')">关闭</button>
    </footer>
  </Modal>
  <LeaseForm
    v-if="editing"
    :initial="lease"
    :today="today"
    :renew="editing === 'renew'"
    @close="editing = undefined"
    @saved="editing === 'renew' ? emit('renewed', $event) : edited($event)"
  />
  <Modal v-if="action" :title="action" @close="dismiss">
    <header class="dialog-title">
      <h2>{{ action }}</h2>
      <button class="icon" aria-label="关闭" @click="dismiss"><X /></button>
    </header>
    <form @submit.prevent="save">
      <div class="form-stack">
        <strong>{{ address(lease) }} · {{ lease.tenant }}</strong>
        <template v-if="inPayment">
          <label
            >款项<select v-model="kind" @change="setDefault">
              <option v-for="k in kinds" :key="k.name">{{ k.name }}</option>
            </select></label
          >
          <label
            >本次金额（元）<input
              v-model="amount"
              type="number"
              step="0.01"
              min="0.01"
              :max="limit / 100"
              required
          /></label>
          <small>最多可登记 {{ money(limit) }}，请核对线下实收或实退金额。</small>
          <label>收付日期<input v-model="date" type="date" required :max="today" /></label>
        </template>
        <template v-else-if="action === endAction">
          <label v-if="!beforeStart"
            >最后租住日（含当天）<input v-model="date" type="date" :min="lease.start" :max="ceiling" required
          /></label>
          <div v-if="settlement" class="hint">
            <div class="between">
              实际租期应收租金<strong>{{ money(settlement.total) }}</strong>
            </div>
            <div class="between">
              {{ settlement.rentalDifference < 0 ? '待退租金' : '待补租金'
              }}<strong>{{ money(Math.abs(settlement.rentalDifference)) }}</strong>
            </div>
            <div class="between">
              待退押金<strong>{{ money(settlement.held) }}</strong>
            </div>
          </div>
          <small>确认后将结束租约，无法撤销。剩余款项需按实际收付另行登记。</small>
        </template>
        <template v-else-if="entry">
          <div class="error">
            {{ entry.paidOn }}&#x3000;{{ entry.delta < 0 ? '退' : '' }}{{ entry.category }}&#x3000;{{
              money(Math.abs(entry.delta))
            }}
          </div>
          <small>作废后将重新计算账单，保留原始流水和作废原因。</small>
        </template>
        <label
          >{{ entry ? '作废原因' : '备注'
          }}<textarea
            v-model.trim="note"
            rows="2"
            maxlength="500"
            :required="!!entry"
            :placeholder="entry ? '请填写作废原因' : '选填'"
          ></textarea>
        </label>
        <div v-if="error" role="alert" class="error">{{ error }}</div>
      </div>
      <footer class="dialog-actions">
        <button type="button" @click="dismiss">取消</button>
        <button
          :class="entry ? 'danger' : 'primary'"
          :disabled="busy || (action === endAction && !settlement)"
        >
          {{ entry ? '确认作废' : inPayment ? '确认登记' : beforeStart ? '确认取消预约' : '确认退租' }}
        </button>
      </footer>
    </form>
    <DiscardDialog
      v-if="discard"
      message="本次填写的收退或结算信息尚未提交。"
      @cancel="discard = false"
      @discard="closeAction"
    />
  </Modal>
</template>

<style scoped>
dialog.wide.lease-details {
  width: min(930px, 95vw);
  height: min(730px, 94vh);
}
.dialog-title {
  flex-wrap: wrap;
}
.dialog-title .link {
  margin-left: 6px;
  font-size: 13px;
}
.intro,
.summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.intro {
  padding: 8px 24px 16px;
  overflow-wrap: anywhere;
}
.intro .row {
  flex: none;
  flex-wrap: wrap;
  max-width: 100%;
}
.intro p {
  margin: 3px 0;
}
.summary {
  margin: 0 24px 4px;
  background: #f5f8fd;
  border-radius: 8px;
  padding: 14px 18px;
  overflow: auto;
  white-space: nowrap;
}
.summary strong {
  font-size: 16px;
}
.lease-details > .hint {
  margin: 5px 24px;
}
th,
td {
  padding-block: 12px;
}
.memo {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-width: 225px;
}
.voided {
  text-decoration: line-through;
  color: var(--muted);
}
dl {
  display: grid;
  grid-template-columns: 100px 1fr;
  padding: 8px 24px;
  gap: 18px;
}
dt {
  color: var(--muted);
}
dd {
  margin: 0;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.form-stack strong {
  overflow-wrap: anywhere;
}
.form-stack .hint .between + .between {
  margin-top: 6px;
}
input:user-invalid,
textarea:user-invalid {
  border-color: var(--red);
}
@media (max-width: 760px) {
  .intro {
    align-items: start;
    flex-direction: column;
  }
  .summary {
    padding: 6px 12px;
  }
  .intro p {
    margin: 0;
  }
}
@media (max-height: 580px) {
  .intro {
    padding-block: 0;
  }
  .summary {
    padding-block: 3px;
  }
  .intro p,
  .intro small {
    display: none;
  }
}
</style>
