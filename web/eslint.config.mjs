import js from '@eslint/js'
import { defineConfig, globalIgnores } from 'eslint/config'
import vue from 'eslint-plugin-vue'
import globals from 'globals'
import ts from 'typescript-eslint'
import vueParser from 'vue-eslint-parser'

export default defineConfig(
  globalIgnores(['**/node_modules/**', '**/dist/**', '**/target/**']),
  js.configs.recommended,
  {
    files: ['**/*.mjs'],
    languageOptions: { globals: globals.node },
  },
  {
    files: ['**/*.{ts,vue}'],
    extends: [ts.configs.recommended],
    languageOptions: { globals: globals.browser },
    rules: {
      '@typescript-eslint/consistent-type-imports': ['error', { fixStyle: 'inline-type-imports' }],
      'no-debugger': 'error',
      'one-var': ['error', 'never'],
      curly: ['error', 'multi-line'],
    },
  },
  {
    files: ['**/*.vue'],
    extends: [vue.configs['flat/essential']],
    languageOptions: { parser: vueParser, parserOptions: { parser: ts.parser } },
    rules: {
      'vue/no-restricted-syntax': [
        'error',
        {
          selector: 'VOnExpression[body.length>1]',
          message: '多步事件请提取为具名函数，避免模板格式化改变语义。',
        },
      ],
      'vue/multi-word-component-names': [
        'error',
        {
          ignores: [
            'Addresses',
            'Album',
            'Backups',
            'Connection',
            'Details',
            'History',
            'Leases',
            'Modal',
            'Suggestions',
            'Workspace',
          ],
        },
      ],
    },
  },
)
