<script setup lang="ts">
import { onMounted, ref } from 'vue'
defineProps<{ title: string; wide?: boolean }>()
const emit = defineEmits<{ close: [] }>()
const dialog = ref<HTMLDialogElement>()
onMounted(() => dialog.value?.showModal())
</script>

<template>
  <!-- 取消系统选文件时，input 的 cancel 会冒泡，只响应当前对话框自己的取消。 -->
  <dialog ref="dialog" :class="{ wide }" :aria-label="title" @cancel.self.prevent="emit('close')">
    <slot />
  </dialog>
</template>
