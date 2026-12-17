import tsParser from '@typescript-eslint/parser'
import tsPlugin from '@typescript-eslint/eslint-plugin'
import vuePlugin from 'eslint-plugin-vue'

const scriptRules = {
  'no-debugger': 'error',
  'no-dupe-keys': 'error',
  'no-unreachable': 'error',
  'no-constant-condition': ['error', { checkLoops: false }],
}

export default [
  {
    ignores: ['dist/**', 'node_modules/**', 'coverage/**', 'src/types/components.d.ts'],
  },
  {
    files: ['**/*.ts'],
    plugins: {
      '@typescript-eslint': tsPlugin,
    },
    languageOptions: {
      parser: tsParser,
      parserOptions: {
        ecmaVersion: 'latest',
        sourceType: 'module',
      },
    },
    rules: scriptRules,
  },
  ...vuePlugin.configs['flat/essential'],
  {
    files: ['**/*.vue'],
    plugins: {
      '@typescript-eslint': tsPlugin,
    },
    languageOptions: {
      parserOptions: {
        parser: tsParser,
        ecmaVersion: 'latest',
        sourceType: 'module',
        extraFileExtensions: ['.vue'],
      },
    },
    rules: {
      ...scriptRules,
      // Existing route/page components intentionally use concise one-word
      // names; naming policy is not a correctness gate.
      'vue/multi-word-component-names': 'off',
      // Forms are passed as reactive objects and intentionally edited by
      // child dialogs. Replacing the prop object itself remains forbidden.
      'vue/no-mutating-props': ['error', { shallowOnly: true }],
    },
  },
]
