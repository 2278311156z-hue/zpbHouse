<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { Plus } from '@lucide/vue'
import { type House, newOwner, statuses } from '../../models/house'
import { communityOptions, keyOf, type Directory } from '../../addresses'
import { roomFields, useHouseValidation } from '../../composables/useHouseValidation'
import Suggestions from '../../Suggestions.vue'

const props = defineProps<{ directory: Directory; previewCode?: string; busy: boolean }>()
const emit = defineEmits<{ save: [] }>()
const h = defineModel<House>({ required: true })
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

const payments = ['押一付一', '押一付三', '押二付一', '半年付', '年付', '面议']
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

const { touched, contactKey, markTouched, field, warning, validate, resetValidation } = useHouseValidation(
  h,
  mismatch,
  custom,
)

watch(h, (house) => {
  autoDistrict = false
  custom.value = !!house.payment && !payments.includes(house.payment)
  customText.value = custom.value ? house.payment : ''
  resetValidation()
})
defineExpose({ warning, validate })
</script>

<template>
  <form
    ref="property"
    id="property"
    novalidate
    @focusout="markTouched"
    :inert="busy"
    @submit.prevent="emit('save')"
  >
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
      <label class="s2">建筑年代<input v-model.trim="h.year" maxlength="20" placeholder="如 2020" /></label>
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
