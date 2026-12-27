<script setup lang="ts">
import { ref, shallowRef } from 'vue'
import { Download, FileSpreadsheet, Upload, X } from '@lucide/vue'
import { api, explain } from './api'
import { dateText } from './utils/format'
import Modal from './Modal.vue'

interface Report {
  accepted: number[]
  skipped: { line: number; reason: string }[]
  sample: string[]
}

const props = defineProps<{ query: string }>()
const emit = defineEmits<{ changed: [] }>()
const opened = ref(false)
const busy = ref('')
const error = ref('')
const notice = ref('')
const done = ref(false)
const input = ref<HTMLInputElement>()
const selected = shallowRef<File>()
const report = shallowRef<Report>()

function reset() {
  selected.value = undefined
  report.value = undefined
  error.value = notice.value = ''
  done.value = false
}
function close() {
  if (busy.value) return
  opened.value = false
  reset()
}
async function download(template: boolean) {
  if (busy.value) return
  error.value = notice.value = ''
  busy.value = template ? '正在准备模板…' : '正在导出筛选结果…'
  try {
    const url = '/api/excel/' + (template ? 'template' : 'export?' + props.query)
    const response = await fetch(url, { cache: 'no-store', signal: AbortSignal.timeout(60000) })
    if (!response.ok) {
      const result = await response.json().catch(() => null)
      throw new Error(result?.message || '下载失败，请稍后重试')
    }
    const link = document.createElement('a')
    link.download = template ? '房源导入模板.xlsx' : '房源信息-' + dateText(Date.now(), false) + '.xlsx'
    const href = URL.createObjectURL(await response.blob())
    link.href = href
    document.body.append(link)
    link.click()
    link.remove()
    window.setTimeout(() => URL.revokeObjectURL(href), 60000)
    notice.value = '已开始下载 ' + link.download
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = ''
  }
}
async function upload(commit: boolean) {
  const file = selected.value
  if (!file || busy.value) return
  const preview = report.value
  if (commit && (!preview?.accepted.length || done.value)) return
  const form = new FormData()
  form.set('file', file)
  if (commit && preview) form.set('accepted', preview.accepted.join(','))
  busy.value = commit ? '正在导入…' : '正在检查表格…'
  error.value = notice.value = ''
  try {
    const next = await api<Report>(commit ? 'excel/import' : 'excel/preview', 'POST', form)
    if (commit && preview) {
      next.skipped = [...preview.skipped, ...next.skipped].sort((a, b) => a.line - b.line)
      done.value = true
      if (next.accepted.length) emit('changed')
    }
    report.value = next
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = ''
  }
}
function pick() {
  const file = input.value?.files?.[0]
  if (!file) return
  reset()
  if (input.value) input.value.value = ''
  if (!/\.xlsx$/i.test(file.name) || file.size > 5 * 1024 * 1024) {
    error.value = '请选择 5 MB 以内的 .xlsx 表格'
    return
  }
  selected.value = file
  void upload(false)
}
</script>

<template>
  <button @click="opened = true" title="房源导入导出"><FileSpreadsheet />Excel</button>
  <Modal v-if="opened" @close="close" title="Excel 导入导出">
    <div class="dialog-title">
      <FileSpreadsheet />
      <h2>Excel 导入导出</h2>
      <button class="icon" aria-label="关闭 Excel 工具" :disabled="!!busy" @click="close"><X /></button>
    </div>
    <div class="form-stack excel-tools">
      <div class="between" v-if="!report">
        <div>
          <h3>导出房源</h3>
          <small>当前筛选的全部房源和房东资料</small>
        </div>
        <button :disabled="!!busy" @click="download(false)"><Download />导出 Excel</button>
      </div>
      <div v-if="!report" class="excel-section">
        <div class="between">
          <h3>批量导入房源</h3>
          <button class="link" :disabled="!!busy" @click="download(true)">下载模板</button>
        </div>
        <p>
          按模板填写带 * 的必填项，每行一套。无单元可填“无单元”，所在楼层不能填
          0。仅新增房源，重复地址和有误的行会跳过。
        </p>
      </div>
      <input ref="input" type="file" hidden accept=".xlsx" aria-label="房源表格" @change="pick" />
      <div class="excel-file">
        <button :class="{ primary: !report }" :disabled="!!busy" @click="input?.click()">
          <Upload />{{ selected ? '重新选择' : '选择 Excel 文件' }}
        </button>
        <small :title="selected?.name">{{ selected?.name || '仅 .xlsx，最多 1,000 套，5 MB 以内' }}</small>
      </div>
      <template v-if="report">
        <div class="summary" role="status">
          <strong :class="done ? 'success' : 'blue'"
            >{{ done ? '已导入' : '可导入' }} {{ report.accepted.length }} 套</strong
          >
          · 跳过 {{ report.skipped.length }} 行
        </div>
        <div v-if="report.sample.length && !done" class="examples">
          <small v-for="sample in report.sample" :key="sample">{{ sample }}</small>
        </div>
        <div v-if="report.skipped.length" class="issues" tabindex="0">
          <div v-for="item in report.skipped" :key="item.line">
            <b>第 {{ item.line }} 行</b><span>{{ item.reason }}</span>
          </div>
        </div>
      </template>
      <p v-if="error" class="error" role="alert">{{ error }}</p>
      <small v-else-if="busy || notice" role="status" :class="{ success: !busy }">{{ busy || notice }}</small>
    </div>
    <div class="dialog-actions">
      <button :disabled="!!busy" @click="close">{{ done ? '完成' : '关闭' }}</button>
      <button
        v-if="report?.accepted.length && !done"
        :disabled="!!busy"
        @click="upload(true)"
        class="primary"
      >
        确认导入 {{ report.accepted.length }} 套
      </button>
    </div>
  </Modal>
</template>

<style scoped>
.excel-tools {
  font-size: 14px;
  font-weight: 400;
}
.excel-section {
  border-top: 1px solid var(--border);
  padding-top: 17px;
}
.excel-section p {
  margin-top: 8px;
  font-size: 13px;
}
.excel-file {
  display: flex;
  align-items: center;
  gap: 11px;
}
.excel-file small,
.examples small {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.summary {
  padding: 10px 12px;
  border-radius: 6px;
  background: var(--light);
  color: #52617a;
}
.issues {
  max-height: min(29vh, 225px);
  overflow: auto;
  padding: 0 12px;
  background: #fff8ed;
  border-radius: 6px;
  color: #88511e;
  font-size: 13px;
}
.issues div {
  display: flex;
  gap: 10px;
  padding: 9px 0;
}
.issues div + div {
  border-top: 1px solid #f4e7d6;
}
.issues b {
  flex: none;
  font-weight: 500;
}
.issues span {
  overflow-wrap: anywhere;
}
</style>
