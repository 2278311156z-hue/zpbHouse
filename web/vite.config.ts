import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  build: {
    // 拼音字典独立缓存，业务代码更新时可沿用原有字典。
    rollupOptions: { output: { manualChunks: { pinyin: ['pinyin-pro'] } } },
  },
})
