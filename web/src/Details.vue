<script setup lang="ts">
import { ref, computed, watch } from 'vue'
import { X, House, ArrowRight, Save, MessageSquareText } from '@lucide/vue'
import { toast, explain } from './api'
import { type House as Property } from './models/house'
import { dateText, address } from './utils/format'
import Modal from './Modal.vue'
import type { Directory } from './addresses'
import type { Choices } from './models/houseMerge'
import { houses } from './api/houses'
import { useHouseDraft } from './composables/useHouseDraft'
import HouseFields from './views/houses/HouseFields.vue'
import HouseMergeDialog from './views/houses/HouseMergeDialog.vue'
import DiscardDialog from './DiscardDialog.vue'
import Album from './Album.vue'
import History from './History.vue'
const props = defineProps<{ house: Property; initial: number; directory: Directory; nextCode?: string }>()
const emit = defineEmits<{ close: []; changed: [] }>()

const { draft: h, dirty, latest, differences, persist, applyChoices } = useHouseDraft(props.house)
const fields = ref<InstanceType<typeof HouseFields>>()
const warning = computed(() => fields.value?.warning)
const tab = ref(props.initial)
const busy = ref(false)
const err = ref('')
const discard = ref(false)
const saved = ref('')
const pending = ref(-1)
const visited = ref(new Set([props.initial]))
const names = computed(() =>
  h.value.id ? ['基本信息', '照片', '跟进日志', '修改日志'] : ['基本信息', '照片', '跟进日志'],
)

const fresh = () => ({ method: '电话', subject: '房东沟通', content: '' })
const follow = ref(fresh())
const saveLabel = computed(() => (pending.value > 0 ? '保存并继续' : '保存房源'))

const notes = computed(() => [...h.value.follows].sort((a, b) => b.id - a.id))

function merge(choices: Choices) {
  applyChoices(choices)
  err.value = ''
  inform('已合并到草稿，请核对后保存')
}

function choose(i: number) {
  if (busy.value) return
  err.value = ''
  saved.value = ''
  // 旧档案未补齐新版必填项时，仍能查看照片和记录跟进。
  if (
    i > 0 &&
    tab.value === 0 &&
    (!h.value.id || dirty.value) &&
    (!fields.value?.validate() || !h.value.id)
  ) {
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
  if (!fields.value?.validate()) return
  const next = pending.value
  busy.value = true
  try {
    const id = h.value.id
    const result = await persist()
    if (!result) return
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
  const data = await houses.detail(h.value.id)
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
    await houses.addFollow(h.value.id, follow.value)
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
      <HouseFields
        ref="fields"
        v-model="h"
        :directory="directory"
        :preview-code="nextCode"
        :busy="busy"
        @save="save"
      />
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
    <DiscardDialog
      v-if="discard"
      message="已上传的图片、已保存的跟进不受影响。"
      @cancel="discard = false"
      @discard="emit('close')"
    />
    <HouseMergeDialog
      v-if="latest"
      :differences="differences"
      :updated-at="latest.updatedAt"
      @close="latest = undefined"
      @apply="merge"
    />
  </Modal>
</template>
