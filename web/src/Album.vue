<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { ImagePlus, Star, Trash2, ArrowLeft, ArrowRight, ZoomIn } from '@lucide/vue'
import { address } from './utils/format'
import { api, session, explain } from './api'
import { cover, type House, type Photo, photoUrl } from './models/house'
import Modal from './Modal.vue'
import PhotoViewer from './PhotoViewer.vue'
const props = defineProps<{ h: House; reload: () => Promise<void> }>()
const emit = defineEmits<{ busy: [boolean] }>()
const categories = ['室内图', '户型图', '其他']
const category = ref(cover(props.h)?.category || categories[0])
const items = computed(() => props.h.photos.filter((p) => p.category === category.value))
const picker = ref<HTMLInputElement>()
const view = ref(-1)
const remove = ref<Photo>()
const dragging = ref(false)
const busy = ref(false)
const notice = ref('')
const error = ref('')
const full = computed(() => props.h.photos.length >= 30)
let dragReset = 0
function selectCategory(selected: string) {
  category.value = selected
  notice.value = ''
  error.value = ''
}

function clearDrag() {
  clearTimeout(dragReset)
  dragging.value = false
}
function dragOver(event: DragEvent) {
  const data = event.dataTransfer
  if (!data?.types.includes('Files') || busy.value || full.value) {
    if (data) data.dropEffect = 'none'
    return clearDrag()
  }
  data.dropEffect = 'copy'
  dragging.value = true
  // 按 Esc 取消外部拖拽时，WebView2 可能不触发 dragleave。
  clearTimeout(dragReset)
  dragReset = window.setTimeout(clearDrag, 800)
}
function dragLeave(event: DragEvent) {
  if (
    event.currentTarget instanceof Element &&
    event.relatedTarget instanceof Node &&
    event.currentTarget.contains(event.relatedTarget)
  ) {
    return
  }
  clearDrag()
}
// 切换到照片页后，焦点可能还在上方页签。只在相册可见且没有其他弹窗时接收粘贴。
const album = ref<HTMLElement>()
function paste(event: ClipboardEvent) {
  if (!album.value?.getClientRects().length || view.value >= 0 || remove.value || busy.value || full.value) {
    return
  }
  const files = event.clipboardData?.files
  if (!files?.length || !Array.from(files).every((file) => file.type.startsWith('image/'))) return
  event.preventDefault()
  void upload(files)
}
onMounted(() => album.value?.closest('dialog')?.addEventListener('paste', paste))
onBeforeUnmount(() => {
  album.value?.closest('dialog')?.removeEventListener('paste', paste)
  clearDrag()
})
function setBusy(v: boolean) {
  busy.value = v
  emit('busy', v)
}
async function upload(files: FileList | null) {
  clearDrag()
  if (!files?.length || busy.value) return
  notice.value = ''
  const list = Array.from(files)
  if (picker.value) picker.value.value = ''
  if (list.length + props.h.photos.length > 30) {
    error.value = '每套房源最多 30 张照片'
    return
  }
  setBusy(true)
  error.value = ''
  const failures: string[] = []
  for (let i = 0; i < list.length; i++) {
    const file = list[i]
    notice.value = '正在上传 ' + (i + 1) + ' / ' + list.length
    if (file.size > 15 * 1024 * 1024) {
      failures.push(file.name + ' 超过 15 MB')
      continue
    }
    const form = new FormData()
    form.set('file', file)
    form.set('category', category.value)
    try {
      await api('houses/' + props.h.id + '/photos', 'POST', form)
    } catch (e) {
      failures.push(file.name + ' ' + explain(e))
    }
  }
  try {
    await props.reload()
    notice.value = '已上传 ' + (list.length - failures.length) + ' 张图片'
  } catch (e) {
    notice.value = ''
    failures.push(explain(e))
  }
  error.value = failures.join(' / ')
  setBusy(false)
}
async function perform(p: Photo, move: number | 'cover' | 'remove') {
  if (busy.value) return
  setBusy(true)
  error.value = notice.value = ''
  remove.value = undefined
  try {
    if (typeof move === 'number') {
      const ids = props.h.photos.map((x) => x.id)
      const a = ids.indexOf(p.id)
      const b = ids.indexOf(items.value[items.value.indexOf(p) + move].id)
      ;[ids[a], ids[b]] = [ids[b], ids[a]]
      await api('houses/' + props.h.id + '/order', 'POST', { ids })
      notice.value = '排序已更新'
    } else if (move === 'cover') {
      await api('photos/' + p.id + '/cover', 'POST')
      notice.value = '封面已更新'
    } else {
      await api('photos/' + p.id, 'DELETE')
      notice.value = '图片已移除'
    }
    await props.reload()
  } catch (e) {
    error.value = explain(e)
  } finally {
    setBusy(false)
  }
}
</script>

<template>
  <div
    class="album"
    ref="album"
    @dragstart.prevent
    @dragover.prevent="dragOver"
    @dragleave="dragLeave"
    @dragend="clearDrag"
    @pointerdown="clearDrag"
    @drop.prevent="upload($event.dataTransfer?.files || null)"
  >
    <div class="between">
      <div class="seg">
        <button
          type="button"
          v-for="s in categories"
          :key="s"
          :disabled="busy"
          :class="{ chosen: category === s }"
          :aria-pressed="category === s"
          @click="selectCategory(s)"
        >
          {{ s }}<span>{{ h.photos.filter((p) => p.category === s).length }}</span>
        </button>
      </div>
      <input
        hidden
        type="file"
        ref="picker"
        accept=".jpg,.jpeg,.png,.webp"
        multiple
        @change="upload(picker?.files || null)"
      />
      <small>已用 {{ h.photos.length }} / 30</small>
    </div>
    <p class="album-hint" role="status" :class="{ success: notice }">
      {{
        notice ||
        (full
          ? '已达 30 张上限，移除部分照片后可继续添加。'
          : '点击照片查看大图 · 支持 JPG、PNG、WebP，单张不超过 15 MB')
      }}
    </p>
    <div v-if="error" class="error" role="alert">{{ error }}</div>
    <div class="photos">
      <div class="photo" v-for="(p, i) in items" :key="p.id">
        <button
          class="photo-view"
          :disabled="busy"
          @click="view = i"
          :aria-label="'预览' + category + (i + 1)"
        >
          <img :src="photoUrl(p, true)" :alt="category + (i + 1)" draggable="false" />
          <span v-if="p.cover">封面</span><ZoomIn aria-hidden="true" />
        </button>
        <div class="between">
          <button
            :disabled="p.cover || busy"
            @click="perform(p, 'cover')"
            class="text-btn"
            :class="{ current: p.cover }"
          >
            <Star :size="14" />{{ p.cover ? '当前封面' : '设为封面' }}
          </button>
          <div class="row mini">
            <template v-if="items.length > 1">
              <button title="前移" class="icon" :disabled="busy || i === 0" @click="perform(p, -1)">
                <ArrowLeft />
              </button>
              <button
                title="后移"
                class="icon"
                :disabled="busy || i === items.length - 1"
                @click="perform(p, 1)"
              >
                <ArrowRight />
              </button>
            </template>
            <button
              title="删除图片"
              v-if="session.user?.admin || session.user?.id === p.uploaderId"
              class="icon remove"
              :disabled="busy"
              @click="remove = p"
            >
              <Trash2 />
            </button>
          </div>
        </div>
      </div>
      <div v-if="!full" class="add-photo" :class="{ dragging }">
        <ImagePlus :size="28" />{{ dragging ? '松开上传到' : '拖入' }}{{ category }}
        <small>也可按 Ctrl + V 粘贴图片</small>
        <button type="button" :disabled="busy" @click="picker?.click()">从电脑选择</button>
      </div>
    </div>
    <PhotoViewer v-if="items[view]" :photos="items" :start="view" :name="address(h)" @close="view = -1" />
    <Modal v-if="remove" title="移除图片" @close="remove = undefined">
      <div class="form-stack">
        <h2>确定移除这张图片？</h2>
        <img class="preview" :src="photoUrl(remove, true)" />
      </div>
      <div class="dialog-actions">
        <button @click="remove = undefined">取消</button
        ><button class="danger" @click="perform(remove, 'remove')">确认移除</button>
      </div>
    </Modal>
  </div>
</template>
