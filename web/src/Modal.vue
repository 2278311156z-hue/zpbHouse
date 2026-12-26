<script setup lang="ts">
import {onMounted,ref} from 'vue'
defineProps<{title:string,wide?:boolean}>()
const emit=defineEmits<{close:[]}>()
const dialog=ref<HTMLDialogElement>()
onMounted(()=>dialog.value?.showModal())
</script>

<template>
  <dialog ref="dialog" :class="{wide}" :aria-label="title" @cancel.prevent="emit('close')">
    <slot/>
  </dialog>
</template>
