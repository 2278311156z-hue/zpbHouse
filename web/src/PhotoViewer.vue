<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { ChevronLeft, ChevronRight, ImageOff, X, ZoomIn, ZoomOut } from '@lucide/vue'
import { photoUrl, type Photo } from './models/house'
import Modal from './Modal.vue'

const props = defineProps<{ photos: Photo[]; start: number; name: string }>()
const emit = defineEmits<{ close: [] }>()
const index = ref(props.start)
const photo = computed(() => props.photos[index.value])
const stage = ref<HTMLDivElement>()
const image = ref<HTMLImageElement>()
const failed = ref(false)
const loaded = ref(false)
const zoom = ref<{ width: string; height: string }>()
function slide(step: number) {
  if (props.photos.length <= 1) return
  zoom.value = undefined
  loaded.value = failed.value = false
  index.value = (index.value + step + props.photos.length) % props.photos.length
}
async function toggleZoom(event?: MouseEvent) {
  const box = stage.value
  const img = image.value
  if (!box || !img || !img.naturalWidth) return
  if (zoom.value) {
    zoom.value = undefined
    return
  }
  // Zoom around the spot being inspected, or center the image for keyboard navigation.
  const fit = Math.min(box.clientWidth / img.naturalWidth, box.clientHeight / img.naturalHeight)
  const factor = Math.max(1, fit * 2)
  const rect = box.getBoundingClientRect()
  const x = event?.detail ? event.clientX - rect.left - rect.width / 2 : 0
  const y = event?.detail ? event.clientY - rect.top - rect.height / 2 : 0
  zoom.value = { width: img.naturalWidth * factor + 'px', height: img.naturalHeight * factor + 'px' }
  await nextTick()
  box.scrollTo(
    (box.scrollWidth - box.clientWidth) / 2 + (x * factor) / fit,
    (box.scrollHeight - box.clientHeight) / 2 + (y * factor) / fit,
  )
}
</script>

<template>
  <Modal class="photo-dialog" title="照片预览" @close="emit('close')">
    <div
      class="viewer"
      @keydown.left.prevent="slide(-1)"
      @keydown.right.prevent="slide(1)"
      @dragstart.prevent
      @drop.stop.prevent
      @dragover.stop.prevent
    >
      <header class="between">
        <strong :title="name">{{ name }}</strong>
        <div class="row">
          <button
            class="icon"
            :disabled="!loaded"
            :aria-label="zoom ? '适应窗口' : '放大图片'"
            :title="zoom ? '适应窗口' : '放大图片'"
            @click="toggleZoom()"
          >
            <ZoomOut v-if="zoom" /><ZoomIn v-else />
          </button>
          <button class="icon" autofocus aria-label="关闭预览" title="关闭预览 (Esc)" @click="emit('close')">
            <X />
          </button>
        </div>
      </header>
      <div class="lightbox">
        <button
          v-if="photos.length > 1"
          class="icon"
          aria-label="上一张"
          title="上一张 (←)"
          @click="slide(-1)"
        >
          <ChevronLeft />
        </button>
        <div class="stage" ref="stage" :class="{ zoomed: zoom }">
          <div v-if="failed" role="alert"><ImageOff />照片无法加载，请重新打开房源后重试。</div>
          <button
            v-else
            class="picture"
            :aria-label="zoom ? '缩小预览' : '放大预览'"
            :style="zoom"
            @click="toggleZoom($event)"
          >
            <img
              :key="photo.id"
              ref="image"
              :src="photoUrl(photo)"
              :alt="photo.category + ' ' + (index + 1)"
              draggable="false"
              @load="loaded = true"
              @error="failed = true"
            />
          </button>
        </div>
        <button
          v-if="photos.length > 1"
          class="icon"
          aria-label="下一张"
          title="下一张 (→)"
          @click="slide(1)"
        >
          <ChevronRight />
        </button>
      </div>
      <footer aria-live="polite">
        {{ photo.category }}<span v-if="photo.cover">封面</span> · {{ index + 1 }} / {{ photos.length }}
      </footer>
    </div>
  </Modal>
</template>

<style scoped>
.photo-dialog {
  width: min(1600px, 96vw);
  height: 92vh;
  max-width: 96vw;
  background: #101b2c;
  color: white;
  overflow: hidden;
}
.photo-dialog::backdrop {
  background: #06101eba;
}
.viewer {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: 12px 16px 0;
  gap: 10px;
}
.viewer header {
  padding: 0 2px 0 6px;
}
.viewer strong {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: #fff;
  font-weight: 500;
  font-size: 15px;
}
.viewer button {
  color: #fff;
  border: 0;
  background: transparent;
}
.viewer button:not(.picture):hover {
  background: #ffffff20;
  color: #fff;
}
.lightbox {
  display: flex;
  gap: 12px;
  align-items: center;
  flex: 1;
  min-height: 0;
}
.lightbox .icon {
  width: 36px;
  height: 36px;
  background: #ffffff10;
  border-radius: 50%;
}
.lightbox .icon svg {
  width: 22px;
  height: 22px;
}
.stage {
  width: 100%;
  height: 100%;
  min-width: 0;
  overflow: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: #697788 transparent;
}
.viewer .picture,
.viewer .picture:hover {
  display: block;
  background: transparent;
  padding: 0;
  width: 100%;
  height: 100%;
  min-width: 100%;
  min-height: 100%;
  cursor: zoom-in;
  border-radius: 0;
}
.viewer .zoomed .picture {
  cursor: zoom-out;
}
.picture:focus-visible {
  outline-offset: -2px;
}
.viewer img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: contain;
  user-select: none;
}
.stage [role='alert'],
.viewer footer {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  color: #ced8eb;
  height: 100%;
}
.viewer footer {
  height: auto;
  font-size: 13px;
  padding-bottom: 11px;
}
.viewer footer span {
  color: #d5e5ff;
  background: #305788;
  border-radius: 4px;
  padding: 1px 6px;
  font-size: 12px;
}
@media (max-width: 650px) {
  .viewer {
    padding: 8px 4px 0;
  }
  .lightbox {
    gap: 4px;
  }
  .lightbox .icon {
    width: 24px;
    height: 28px;
  }
  .viewer header .row {
    gap: 3px;
  }
}
</style>
