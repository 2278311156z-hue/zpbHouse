<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { ArrowRight } from '@lucide/vue'
import { api, explain } from './api'
import { dateText } from './utils/format'
type Entry = {
  id: number
  actor: string
  event: string
  time: number
  changes: { field: string; from: string; to: string }[]
}
const props = defineProps<{ id: number }>()
const items = ref<Entry[]>([])
const more = ref(false)
const error = ref('')
const busy = ref(false)
async function load() {
  if (busy.value) return
  error.value = ''
  busy.value = true
  try {
    const cursor = items.value.at(-1)?.id ?? 0
    const page = await api<{ items: Entry[]; more: boolean }>(
      'houses/' + props.id + '/history?before=' + cursor,
    )
    items.value.push(...page.items)
    more.value = page.more
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = false
  }
}
onMounted(load)
</script>

<template>
  <div class="editor-body history">
    <article class="timeline" v-for="item in items" :key="item.id">
      <div class="row">
        <strong>{{ item.actor }}</strong
        ><span class="id-tag">{{ item.event }}</span
        ><small>{{ dateText(item.time) }}</small>
      </div>
      <div v-if="item.changes.length" class="changes">
        <div class="change" v-for="c in item.changes" :key="c.field">
          <span>{{ c.field }}</span
          ><span class="before">{{ c.from || '未填写' }}</span>
          <ArrowRight :size="15" aria-label="改为" /><span>{{ c.to || '未填写' }}</span>
        </div>
      </div>
    </article>
    <div class="error" v-if="error" role="alert">{{ error }}</div>
    <button v-if="more || error" class="link" :disabled="busy" @click="load">
      {{ busy ? '加载中…' : error ? '重试' : '查看更早记录' }}
    </button>
    <div class="empty" v-else-if="!items.length">{{ busy ? '加载中…' : '暂无修改记录' }}</div>
  </div>
</template>

<style scoped>
.changes {
  margin-top: 10px;
  padding: 4px 16px;
  border-radius: 8px;
  background: #f6f9fe;
}
.change {
  display: grid;
  grid-template-columns: minmax(100px, 16%) 1fr 18px 1fr;
  gap: 12px;
  align-items: center;
  padding: 9px 0;
  white-space: pre-wrap;
}
.change + .change {
  border-top: 1px solid var(--border);
}
.before,
.change svg {
  color: #6b7d97;
}
.change span:last-child {
  color: #184fa8;
}
.history > .link {
  margin: 14px 30px;
}
@media (max-width: 570px) {
  .change {
    grid-template-columns: 1fr 15px 1fr;
    gap: 6px;
  }
  .change span:first-child {
    grid-column: 1/-1;
    font-weight: 600;
  }
}
</style>
