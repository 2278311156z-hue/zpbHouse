<script setup lang="ts">
import { computed, reactive } from 'vue'
import { Split, X } from '@lucide/vue'
import Modal from '../../Modal.vue'
import type { Choices, Difference } from '../../models/houseMerge'
import { dateText } from '../../utils/format'

const props = defineProps<{ differences: Difference[]; updatedAt: number }>()
const emit = defineEmits<{ apply: [Choices]; close: [] }>()
const choices = reactive<Choices>({})
const unresolved = computed(
  () => props.differences.filter((row) => !row.source && !choices[row.field]).length,
)
const options = [
  { key: 'local', label: '我的修改' },
  { key: 'server', label: '服务器最新' },
] as const
</script>

<template>
  <Modal class="compare" title="核对房源修改" @close="emit('close')">
    <header class="dialog-title">
      <Split />
      <h2>核对房源修改</h2>
      <button class="icon" aria-label="关闭对比" @click="emit('close')"><X /></button>
    </header>
    <div class="comparison-body">
      <p>这套房源已于 {{ dateText(updatedAt) }} 更新。你的修改仍在当前窗口。</p>
      <small>只有一方修改的内容会自动保留。双方都改过的项目，请选择要采用的内容。</small>
      <div
        v-for="row in differences"
        :key="row.field"
        class="difference"
        role="group"
        :aria-label="row.label"
      >
        <header class="between">
          <strong>{{ row.label }}</strong>
          <span v-if="row.source">自动保留{{ row.source === 'local' ? '我的修改' : '服务器最新' }}</span>
          <span v-else-if="!choices[row.field]" class="red">请选择</span>
          <span v-else class="blue">已选择</span>
        </header>
        <small class="original">原值 {{ row.original }}</small>
        <div class="options">
          <label
            v-for="option in options"
            :key="option.key"
            :class="{ chosen: (row.source || choices[row.field]) === option.key, selectable: !row.source }"
          >
            <span class="row">
              <input
                v-if="!row.source"
                type="radio"
                :name="'merge-' + row.field"
                :value="option.key"
                :aria-label="option.label"
                v-model="choices[row.field]"
              />
              {{ option.label }}
            </span>
            <span class="value">{{ row[option.key] }}</span>
          </label>
        </div>
      </div>
      <p v-if="!differences.length" class="blue">当前内容与最新档案一致，可以直接载入最新版本。</p>
    </div>
    <footer class="dialog-actions">
      <small class="foot-info" aria-live="polite">{{
        unresolved ? '还有 ' + unresolved + ' 项需要选择' : '合并后请核对表单，再点击保存。'
      }}</small>
      <button @click="emit('close')">返回编辑</button>
      <button class="primary" :disabled="unresolved > 0" @click="emit('apply', choices)">合并到草稿</button>
    </footer>
  </Modal>
</template>

<style scoped>
.compare[open] {
  width: min(760px, 94vw);
  max-height: 86vh;
  display: flex;
  flex-direction: column;
}
.comparison-body {
  padding: 18px 24px;
  overflow-y: auto;
  overscroll-behavior: contain;
}
.comparison-body p {
  margin: 0 0 6px;
}
.difference {
  margin-top: 16px;
  border-top: 1px solid var(--border);
  padding-top: 12px;
}
.difference header span {
  font-size: 13px;
}
.original,
.value {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.original {
  display: block;
  margin: 6px 0 10px;
}
.options {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.options label {
  border: 1px solid var(--border);
  border-radius: 7px;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.options .row {
  font-size: 13px;
  gap: 6px;
}
.options input {
  width: 16px;
  height: 16px;
  accent-color: var(--blue);
}
.selectable {
  cursor: pointer;
}
.options label.chosen {
  background: #f2f7ff;
  border-color: #9dbfff;
}
.chosen .row {
  color: var(--blue);
}
@media (max-width: 560px) {
  .options {
    grid-template-columns: 1fr;
  }
  .dialog-actions {
    flex-wrap: wrap;
  }
  .foot-info {
    width: 100%;
  }
}
</style>
