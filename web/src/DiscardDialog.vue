<script setup lang="ts">
import Modal from './Modal.vue'

defineProps<{ message: string }>()
const emit = defineEmits<{ cancel: []; discard: [] }>()
</script>

<template>
  <Modal title="放弃修改" @close="emit('cancel')">
    <div class="form-stack">
      <h2>放弃未保存的内容？</h2>
      <p>{{ message }}</p>
    </div>
    <div class="dialog-actions">
      <button @click="emit('cancel')">继续编辑</button>
      <button class="danger" @click="emit('discard')">放弃修改</button>
    </div>
  </Modal>
</template>
