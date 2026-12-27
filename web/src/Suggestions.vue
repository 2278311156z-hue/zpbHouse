<script setup lang="ts">
import { computed, ref, useId, nextTick } from 'vue'
import { ChevronDown } from '@lucide/vue'
import { keyOf, matchesName } from './addresses'

defineOptions({ inheritAttrs: false })
type Option = { id: number; name: string; district?: string; label?: string }
const props = defineProps<{ modelValue: string; items: Option[]; placeholder: string; max: number }>()
const emit = defineEmits<{ 'update:modelValue': [name: string, district?: string] }>()
const model = computed({ get: () => props.modelValue, set: (value) => emit('update:modelValue', value) })
const id = useId()
const opened = ref(false)
const query = ref('')
const active = ref(-1)
const limit = ref(50)
const matches = computed(() =>
  query.value ? props.items.filter((v) => matchesName(v.label || v.name, query.value)) : props.items,
)
const list = ref<HTMLElement>()
function show(text = '') {
  query.value = keyOf(text)
  opened.value = true
  active.value = -1
  limit.value = 50
  if (list.value) list.value.scrollTop = 0
}
function close() {
  if (model.value !== model.value.trim()) model.value = model.value.trim()
  opened.value = false
}
function choose(item: Option) {
  emit('update:modelValue', item.name, item.district)
  opened.value = false
}
async function move(dir: number) {
  if (!opened.value) show()
  active.value = Math.min(matches.value.length - 1, Math.max(0, active.value + dir))
  limit.value = Math.max(limit.value, active.value + 1)
  await nextTick()
  list.value?.children[active.value]?.scrollIntoView({ block: 'nearest' })
}
function enter(event: KeyboardEvent) {
  if (event.isComposing || !opened.value || active.value < 0) return
  event.preventDefault()
  choose(matches.value[active.value])
}
function dismissMatches(event: KeyboardEvent) {
  if (!opened.value || !matches.value.length) return
  event.preventDefault()
  close()
}

function more() {
  const el = list.value
  if (el && el.scrollTop + el.clientHeight >= el.scrollHeight - 8) limit.value += 50
}
</script>

<template>
  <span class="suggest">
    <input
      v-bind="$attrs"
      v-model="model"
      required
      :placeholder="placeholder"
      :maxlength="max"
      autocomplete="off"
      role="combobox"
      aria-autocomplete="list"
      :aria-controls="id"
      :aria-expanded="opened && !!matches.length"
      :aria-activedescendant="opened && active >= 0 ? id + '-' + active : undefined"
      @click="!opened && show()"
      @focus="!$attrs['aria-invalid'] && show()"
      @blur="close"
      @input="show(($event.target as HTMLInputElement).value)"
      @keydown.down.prevent="move(1)"
      @keydown.up.prevent="move(-1)"
      @keydown.enter="enter"
      @keydown.esc="dismissMatches"
    />
    <ChevronDown v-if="items.length" :size="14" />
    <span v-if="opened && matches.length" ref="list" role="listbox" :id="id" @scroll="more">
      <span
        v-for="(v, i) in matches.slice(0, limit)"
        :key="v.id"
        role="option"
        :id="id + '-' + i"
        :aria-selected="i === active"
        @mousedown.prevent
        @click.prevent="choose(v)"
      >
        <span>{{ v.label || v.name }}</span
        ><small v-if="v.district && !v.label">{{ v.district }}</small>
      </span>
    </span>
  </span>
</template>

<style scoped>
.suggest {
  position: relative;
  display: block;
}
input {
  width: 100%;
  padding-right: 28px;
}
svg {
  position: absolute;
  right: 10px;
  top: 11px;
  pointer-events: none;
  color: #727f96;
}
[role='listbox'] {
  position: absolute;
  z-index: 3;
  top: calc(100% + 3px);
  left: 0;
  width: 100%;
  overflow: auto;
  max-height: 198px;
  padding: 4px;
  background: white;
  border: 1px solid var(--edge);
  border-radius: 7px;
  box-shadow: 0 5px 18px #19355820;
  overscroll-behavior: contain;
}
[role='option'] {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  overflow-wrap: anywhere;
  cursor: pointer;
  padding: 6px 9px;
  border-radius: 4px;
  font-size: 14px;
}
[role='option'] small {
  flex: none;
  max-width: 44%;
}
[role='option']:hover,
[aria-selected='true'] {
  background: var(--light);
  color: var(--blue);
}
</style>
