<script setup lang="ts">
import { ref, computed, watch, nextTick } from 'vue'
import { X, House, Plus, ArrowRight, Save, MessageSquareText } from '@lucide/vue'
import { api, toast, explain } from './api'
import { type House as Property, newOwner, statuses } from './models/house'
import { dateText, address } from './utils/format'
import Modal from './Modal.vue'
import { communityOptions, keyOf, type Directory } from './addresses'
import Suggestions from './Suggestions.vue'
import Album from './Album.vue'
import History from './History.vue'
const props = defineProps<{ house: Property; initial: number; directory: Directory; nextCode?: string }>()
const emit = defineEmits<{ close: []; changed: [] }>()
const h = ref<Property>(JSON.parse(JSON.stringify(props.house)))
// 旧档案用 0 表示未录入楼层，表单中留空，沿用原有的数值存储方式。
const floor = computed<number | string>({
  get: () => h.value.floor || '',
  set: (value) => {
    h.value.floor = Number(value)
  },
})
const communities = computed(() => communityOptions(props.directory))
const districtKey = computed(() => keyOf(h.value.district))
const candidates = computed(() =>
  districtKey.value
    ? communities.value.items.filter((c) => keyOf(c.district) === districtKey.value)
    : communities.value.items,
)
const exact = computed(() => communities.value.find(h.value.community))
const current = computed(() => exact.value.find((c) => keyOf(c.district) === districtKey.value))
const communityText = computed(() => current.value?.label || h.value.community)
const mismatch = computed(() =>
  districtKey.value && exact.value.length && !current.value
    ? '该小区属于' + exact.value.map((c) => c.district).join('、') + '，请切换区县'
    : '',
)
const newCommunity = computed(() => districtKey.value && keyOf(h.value.community) && !exact.value.length)
// 手选的区县限定搜索范围，自动带出的区县随小区输入一起变化。
let autoDistrict = false
function changeCommunity(name: string, selectedDistrict?: string) {
  h.value.community = name
  if (autoDistrict || !districtKey.value) {
    h.value.district = selectedDistrict ?? (exact.value.length === 1 ? exact.value[0].district : '')
    autoDistrict = !!h.value.district
  }
  // 后缀只用来区分候选项，粘贴带后缀的名称也按原名保存。
  if (current.value) h.value.community = current.value.name
  h.value.sharedName = !!current.value?.label
}
function changeDistrict(value: string) {
  if (districtKey.value && districtKey.value !== keyOf(value)) {
    h.value.community = ''
    touched.value.delete('community')
  }
  autoDistrict = false
  h.value.district = value
  h.value.sharedName = !!current.value?.label
}
const base = (v: Property) =>
  JSON.stringify({ ...v, sharedName: null, photos: null, follows: null, updatedAt: null })
let original = base(h.value)
const tab = ref(props.initial)
const busy = ref(false)
const err = ref('')
const discard = ref(false)
const saved = ref('')
const dirty = computed(() => base(h.value) !== original)
const pending = ref(-1)
const visited = ref(new Set([props.initial]))
const names = computed(() =>
  h.value.id ? ['基本信息', '照片', '跟进日志', '修改日志'] : ['基本信息', '照片', '跟进日志'],
)
const roomFields = [
  ['bedrooms', '室'],
  ['living', '厅'],
  ['bathrooms', '卫'],
  ['kitchens', '厨'],
  ['balconies', '阳台'],
] as const
const fresh = () => ({ method: '电话', subject: '房东沟通', content: '' })
const follow = ref(fresh())
const saveLabel = computed(() => (pending.value > 0 ? '保存并继续' : '保存房源'))
const payments = ['押一付一', '押一付三', '押二付一', '半年付', '年付', '面议']
const previewCode = props.nextCode
const custom = ref(!!h.value.payment && !payments.includes(h.value.payment))
const customText = ref(custom.value ? h.value.payment : '')
const selected = computed({
  get: () => (custom.value ? 'custom' : h.value.payment),
  set: (value: string) => {
    if (custom.value) customText.value = h.value.payment
    custom.value = value === 'custom'
    h.value.payment = custom.value ? customText.value : value
  },
})
const notes = computed(() => [...h.value.follows].sort((a, b) => b.id - a.id))
const property = ref<HTMLFormElement>()
const touched = ref(new Set<string>())
const checkAll = ref(false)
// Removing a contact must not transfer its validation state to the next row.
const contacts = new WeakMap<object, string>()
let contactSeq = 0
function contactKey(o: object) {
  if (!contacts.has(o)) contacts.set(o, 'owner' + ++contactSeq)
  return contacts.get(o)!
}
function markTouched(event: FocusEvent) {
  const el = event.target
  if (el instanceof HTMLInputElement && el.name) touched.value.add(el.name)
}
const issues = computed(() => {
  const errors = new Map<string, string>()
  const v = h.value
  function check(key: string, bad: boolean, message: string) {
    if (bad && (checkAll.value || touched.value.has(key))) errors.set(key, message)
  }
  check('district', !v.district.trim(), '请填写区县')
  check('community', !v.community.trim() || !!mismatch.value, mismatch.value || '请填写小区名称')
  check('building', !v.building.trim(), '请填写楼栋')
  check('unit', !v.unit.trim(), '请填写单元，无单元的房源可填“无单元”')
  check('room', !v.room.trim(), '请填写房号')
  check('address', !v.address.trim(), '请填写详细地址')
  for (const [key, label] of roomFields) {
    const min = key === 'bedrooms' ? 1 : 0
    check(
      key,
      !Number.isInteger(v[key]) || v[key] < min || v[key] > 100,
      '户型中的“' + label + '”请填 ' + min + ' 至 100 的整数',
    )
  }
  const decimal = (n: number) => Number.isFinite(n) && Number(n.toFixed(2)) === n
  check(
    'area',
    !decimal(v.area) || v.area <= 0 || v.area > 1000000,
    '请填写大于 0 且不超过 100 万的建筑面积，最多两位小数',
  )
  const provided = (n: unknown) => n !== '' && n != null
  check(
    'floor',
    !v.floor ||
      !Number.isInteger(v.floor) ||
      v.floor < -50 ||
      v.floor > 500 ||
      (v.totalFloors > 0 && v.floor > v.totalFloors),
    !v.floor ? '请填写所在楼层，不能为 0' : '请核对所在楼层及总楼层',
  )
  check(
    'totalFloors',
    provided(v.totalFloors) && (!Number.isInteger(v.totalFloors) || v.totalFloors < 0 || v.totalFloors > 500),
    '总楼层请填 0 至 500 的整数',
  )
  check(
    'rent',
    provided(v.rent) && (!decimal(v.rent) || v.rent < 0 || v.rent > 100000000),
    '月租金请填 0 至 1 亿的金额，最多两位小数',
  )
  check('payment', custom.value && !v.payment.trim(), '请填写自定义押付方式')
  v.owners.forEach((o, i) => {
    const key = contactKey(o)
    const who = i ? '第 ' + (i + 1) + ' 位联系人' : '房东'
    check(key + 'Name', !o.name.trim(), '请填写' + who + '姓名')
    const phone = o.phone.trim()
    check(
      key + 'Phone',
      !/^[0-9０-９+()（） ,，;；/\-#转]+$/.test(phone) || phone.replace(/[^0-9０-９]/g, '').length < 3,
      phone ? '请检查' + who + '的联系电话' : '请填写' + who + '的联系电话',
    )
  })
  return errors
})
function field(name: string) {
  const message = issues.value.get(name)
  return { name, 'aria-invalid': message ? true : undefined, 'aria-description': message }
}
const warning = computed(() => {
  const [first] = issues.value.values()
  return first && issues.value.size > 1 ? first + '（共 ' + issues.value.size + ' 处标红）' : first
})
function validate() {
  checkAll.value = true
  if (!issues.value.size) return true
  tab.value = 0
  void nextTick(() => {
    const input = property.value?.querySelector<HTMLInputElement>('[aria-invalid="true"]')
    input?.focus({ preventScroll: true })
    input?.scrollIntoView({ block: 'nearest' })
  })
  return false
}
function choose(i: number) {
  if (busy.value) return
  err.value = ''
  saved.value = ''
  // 旧档案未补齐新版必填项时，仍能查看照片和记录跟进。
  if (i > 0 && tab.value === 0 && (!h.value.id || dirty.value) && (!validate() || !h.value.id)) {
    pending.value = i
    return
  }
  pending.value = -1
  tab.value = i
}
function close() {
  if (busy.value) return
  if (dirty.value || follow.value.content.trim()) discard.value = true
  else emit('close')
}
function inform(text: string) {
  saved.value = text
  window.setTimeout(() => {
    if (saved.value === text) saved.value = ''
  }, 2400)
}
watch(tab, (i) => {
  visited.value.add(i)
  err.value = ''
  saved.value = ''
})
async function save() {
  if (busy.value) return
  err.value = ''
  if (!validate()) return
  const next = pending.value
  busy.value = true
  try {
    const id = h.value.id
    const result = await api<Property>(id ? 'houses/' + id : 'houses', id ? 'PUT' : 'POST', h.value)
    checkAll.value = false
    touched.value.clear()
    h.value = result
    original = base(result)
    emit('changed')
    if (next > 0) {
      pending.value = -1
      tab.value = next
    } else if (follow.value.content.trim()) {
      tab.value = 2
      inform('基本信息已保存，请确认跟进内容')
    } else {
      toast((id ? '房源已保存 · ' : '房源已添加 · ') + result.code)
      emit('close')
    }
  } catch (e) {
    err.value = explain(e)
  } finally {
    busy.value = false
  }
}
async function reload() {
  const data = await api<Property>('houses/' + h.value.id)
  h.value.photos = data.photos
  h.value.follows = data.follows
  emit('changed')
}
async function saveFollow() {
  if (busy.value) return
  busy.value = true
  err.value = ''
  try {
    if (!follow.value.content.trim()) throw new Error('请填写跟进内容')
    await api('houses/' + h.value.id + '/follows', 'POST', {
      ...follow.value,
      nextDate: '',
      assigneeId: null,
    })
    follow.value = fresh()
    await reload()
    inform('跟进已保存')
  } catch (e) {
    err.value = explain(e)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <Modal wide :title="h.id ? '编辑房源' : '新增房源'" @close="close">
    <div class="dialog-title">
      <House />
      <h2>{{ h.id ? '编辑房源' : '新增房源' }}</h2>
      <span v-if="tab !== 0" class="id-tag">{{ h.code }}</span>
      <span class="sub-address" v-if="h.id">{{ address(h) }}</span
      ><button class="icon" aria-label="关闭" @click="close"><X /></button>
    </div>
    <div class="tabs editor-tabs">
      <button v-for="(s, i) in names" :key="s" :class="{ selected: tab === i }" @click="choose(i)">
        {{ s }}<span v-if="i === 1 || i === 2">{{ i === 1 ? h.photos.length : h.follows.length }}</span>
      </button>
    </div>
    <div class="editor-body" v-if="visited.has(0)" v-show="tab === 0">
      <form ref="property" id="property" novalidate @focusout="markTouched" @submit.prevent="save">
        <div class="sect">
          <h3>
            房屋信息
            <span class="code-label"
              >房源编号 <b>{{ h.code || previewCode }}</b
              >{{ h.id ? '' : '（预计，保存时分配）' }}</span
            >
          </h3>
          <small>带 <em>*</em> 为必填项</small>
        </div>
        <div class="form-grid">
          <label class="s2"
            ><span><em>*</em>区县</span
            ><Suggestions
              :model-value="h.district"
              @update:model-value="changeDistrict"
              v-bind="field('district')"
              :items="directory.districts"
              placeholder="所在区县"
              :max="100"
          /></label>
          <label class="s4">
            <span class="between"
              ><span><em>*</em>小区名称</span>
              <small v-if="mismatch" class="red">{{ mismatch }}</small>
              <small v-else-if="exact.length > 1 && !districtKey" class="blue">同名小区，请选择区县</small>
              <small v-else-if="newCommunity" class="blue">保存时添加到地址管理</small>
            </span>
            <Suggestions
              :model-value="communityText"
              @update:model-value="changeCommunity"
              v-bind="field('community')"
              :items="candidates"
              placeholder="输入小区名称、拼音或首字母"
              :max="160"
            />
          </label>
          <label class="s2"
            ><span><em>*</em>楼栋</span
            ><input
              v-model.trim="h.building"
              v-bind="field('building')"
              required
              placeholder="如 3"
              maxlength="60"
          /></label>
          <label class="s2"
            ><span><em>*</em>单元</span
            ><input
              v-model.trim="h.unit"
              v-bind="field('unit')"
              required
              placeholder="如 1 或无单元"
              maxlength="60"
          /></label>
          <label class="s2"
            ><span><em>*</em>房号</span
            ><input v-model.trim="h.room" v-bind="field('room')" placeholder="如 801" required maxlength="60"
          /></label>
          <label class="s4"
            ><span><em>*</em>详细地址</span
            ><input
              v-model.trim="h.address"
              v-bind="field('address')"
              required
              placeholder="街道、道路及门牌号"
              maxlength="500"
          /></label>
          <div class="s5 label">
            <span><em>*</em>户型</span>
            <div class="roomfields">
              <label v-for="[key, title] in roomFields" :key="key"
                ><input
                  :aria-label="title"
                  v-model.number="h[key]"
                  v-bind="field(key)"
                  type="number"
                  :min="key === 'bedrooms' ? 1 : 0"
                  max="100"
                  required
                />{{ title }}</label
              >
            </div>
          </div>
          <label class="s3"
            ><span><em>*</em>建筑面积</span
            ><span class="field"
              ><input
                type="number"
                step=".01"
                min="0.01"
                v-model.number="h.area"
                v-bind="field('area')"
                required
              />㎡</span
            ></label
          >
          <label class="s2"
            ><span><em>*</em>所在楼层</span
            ><input
              type="number"
              min="-50"
              max="500"
              v-model.number="floor"
              v-bind="field('floor')"
              required
              placeholder="如 8"
          /></label>
          <label class="s2"
            >总楼层<input
              type="number"
              min="0"
              max="500"
              v-model.number="h.totalFloors"
              v-bind="field('totalFloors')"
          /></label>
          <label class="s2"
            >朝向<select v-model="h.orientation">
              <option value="">请选择</option>
              <option
                v-for="s in ['南北', '南', '东', '西', '北', '东西', '东南', '西南', '东北', '西北', '其他']"
                :key="s"
              >
                {{ s }}
              </option>
            </select></label
          >
          <label class="s2"
            >装修<select v-model="h.decoration">
              <option value="">请选择</option>
              <option v-for="s in ['毛坯', '简装', '精装', '豪装', '其他']" :key="s">{{ s }}</option>
            </select></label
          >
          <label class="s2"
            >梯户<select v-model="h.elevator">
              <option value="">请选择</option>
              <option>电梯</option>
              <option>步梯</option>
            </select></label
          >
          <label class="s2"
            >建筑年代<input v-model.trim="h.year" maxlength="20" placeholder="如 2020"
          /></label>
          <label class="s6"
            >配套设施<input v-model.trim="h.facilities" placeholder="如空调、洗衣机、冰箱、车位"
          /></label>
          <label class="s3">钥匙保管<input v-model.trim="h.keys" placeholder="钥匙存放或保管人" /></label>
          <label class="s3">房源标签<input v-model.trim="h.tags" placeholder="如近地铁、采光好" /></label>
        </div>
        <div class="sect"><h3>出租信息</h3></div>
        <div class="form-grid">
          <label class="s3"
            >房屋状态<select v-model="h.status">
              <option v-for="s in statuses" :key="s">{{ s }}</option>
            </select></label
          >
          <label class="s3"
            >月租金<span class="field"
              ><input v-model.number="h.rent" v-bind="field('rent')" type="number" step=".01" min="0" />元 /
              月</span
            ></label
          >
          <label class="s3"
            >押付方式<select aria-label="押付方式" v-model="selected">
              <option value="">请选择</option>
              <option v-for="s in payments" :key="s">{{ s }}</option>
              <option value="custom">自定义</option>
            </select></label
          >
          <label class="s3">可入住日期<input v-model="h.availableDate" type="date" /></label>
          <label v-if="custom" class="s6"
            ><span><em>*</em>自定义押付方式</span
            ><input
              v-model.trim="h.payment"
              v-bind="field('payment')"
              maxlength="100"
              required
              placeholder="如 押一付六"
          /></label>
        </div>
        <div class="sect">
          <h3>房东信息</h3>
          <button class="link" type="button" v-if="h.owners.length < 20" @click="h.owners.push(newOwner())">
            <Plus />添加联系人
          </button>
        </div>
        <div class="form-grid owner-group" v-for="(o, i) in h.owners" :key="contactKey(o)">
          <label class="s2"
            ><span><em>*</em>{{ i ? '联系人' : '房东姓名' }}</span
            ><input
              v-model.trim="o.name"
              v-bind="field(contactKey(o) + 'Name')"
              maxlength="100"
              required
              placeholder="姓名 / 称呼"
          /></label>
          <label class="s4"
            ><span><em>*</em>联系电话</span
            ><input
              type="tel"
              v-model.trim="o.phone"
              v-bind="field(contactKey(o) + 'Phone')"
              maxlength="100"
              required
              placeholder="多个号码用空格分隔"
          /></label>
          <label class="s2">微信<input v-model.trim="o.wechat" placeholder="微信号" /></label>
          <label class="s4"
            ><span class="between"
              >联系备注<button v-if="i" type="button" class="link red" @click="h.owners.splice(i, 1)">
                移除
              </button></span
            ><input v-model.trim="o.notes" placeholder="方便联系时间等"
          /></label>
        </div>
        <label class="notes"
          >房源备注<textarea
            rows="2"
            v-model="h.notes"
            maxlength="5000"
            placeholder="补充房屋情况、看房要求等，团队成员均可见"
          />
        </label>
      </form>
    </div>
    <div class="editor-body" v-if="visited.has(1)" v-show="tab === 1">
      <Album :h="h" :reload="reload" @busy="(v) => (busy = v)" />
    </div>
    <div class="editor-body" v-if="visited.has(2)" v-show="tab === 2">
      <form class="follow-form" @submit.prevent="saveFollow">
        <div class="sect"><h3>写跟进</h3></div>
        <div class="form-grid">
          <label class="s6"
            >跟进事项<select v-model="follow.subject">
              <option
                v-for="s in ['房东沟通', '看房安排', '房屋维护', '租客沟通', '到访核实', '其他']"
                :key="s"
              >
                {{ s }}
              </option>
            </select></label
          >
          <label class="s6"
            >跟进方式<select v-model="follow.method">
              <option v-for="s in ['电话', '微信', '面谈', '上门', '其他']" :key="s">{{ s }}</option>
            </select></label
          >
        </div>
        <textarea
          required
          v-model="follow.content"
          aria-label="跟进内容"
          maxlength="2000"
          rows="3"
          placeholder="这次沟通的结果、需要跟进的事项…"
        />
        <div class="between">
          <small>记录将保存至当前房源的跟进日志</small
          ><button class="primary" :disabled="busy"><MessageSquareText />保存跟进</button>
        </div>
      </form>
      <div class="sect">
        <h3>跟进记录</h3>
        <small>共 {{ notes.length }} 条</small>
      </div>
      <div v-if="!notes.length" class="empty">还没有跟进记录</div>
      <article class="timeline" v-for="t in notes" :key="t.id">
        <div class="row">
          <strong>{{ t.authorName }}</strong
          ><span class="id-tag">{{ t.subject }} · {{ t.method }}</span
          ><small>{{ dateText(t.createdAt) }}</small>
        </div>
        <p>{{ t.content }}</p>
      </article>
    </div>
    <History v-if="tab === 3 && h.id" :id="h.id" />
    <div class="dialog-actions sticky">
      <div class="foot-info">
        <span v-if="tab === 0 && warning" role="alert" class="red">{{ warning }}</span>
        <span v-else-if="err" role="alert" class="red">{{ err }}</span>
        <span v-else-if="saved" class="success">{{ saved }}</span>
        <span v-else-if="pending > 0"
          >请先保存基本信息，再{{
            pending === 1 ? '上传照片' : pending === 2 ? '写跟进' : '查看修改日志'
          }}。</span
        >
        <span v-else-if="dirty">基本信息尚未保存</span>
        <span v-else-if="h.id">{{ h.creatorName }} 创建于 {{ dateText(h.createdAt, false) }}</span>
      </div>
      <button @click="close" :disabled="busy">{{ tab ? '关闭' : '取消' }}</button>
      <button class="primary" v-if="tab === 0" form="property" type="submit" :disabled="busy">
        <Save />{{ saveLabel }}<ArrowRight v-if="pending > 0" />
      </button>
      <button v-else-if="dirty" class="primary" @click="choose(0)">返回基本信息</button>
    </div>
    <Modal v-if="discard" title="放弃修改" @close="discard = false">
      <div class="form-stack">
        <h2>放弃未保存的内容？</h2>
        <p>已上传的图片、已保存的跟进不受影响。</p>
      </div>
      <div class="dialog-actions">
        <button @click="discard = false">继续编辑</button
        ><button class="danger" @click="emit('close')">放弃修改</button>
      </div>
    </Modal>
  </Modal>
</template>

<style scoped>
#property :deep(input[aria-invalid='true']),
#property .field:has(input[aria-invalid='true']),
#property .roomfields label:has(input[aria-invalid='true']) {
  border-color: var(--red);
  background-color: #fff6f5;
}
#property :deep(input[aria-invalid='true']:focus),
#property .field:has(input[aria-invalid='true']:focus) {
  box-shadow: 0 0 0 3px #d742451c;
}
#property .field input[aria-invalid='true'] {
  background: transparent;
  box-shadow: none;
}
#property .roomfields label:has(input[aria-invalid='true']) {
  color: var(--red);
  box-shadow: inset 0 0 0 1px var(--red);
  border-radius: 4px;
}
#property .roomfields input[aria-invalid='true'] {
  background: transparent;
  box-shadow: none;
}
</style>
