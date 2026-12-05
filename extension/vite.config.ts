import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'

const path = (p: string) => fileURLToPath(new URL(p, import.meta.url))

// Расширение грузится распакованным из dist/. Без минификации: сборщики банков внедряются
// в страницу через Function.toString() и должны оставаться читаемыми и самодостаточными.
export default defineConfig({
  plugins: [vue()],
  build: {
    outDir: 'dist',
    emptyOutDir: true,
    minify: false,
    target: 'es2022',
    modulePreload: false,
    rollupOptions: {
      input: {
        panel: path('panel.html'),
        background: path('src/background.ts'),
      },
      output: {
        entryFileNames: '[name].js',
        chunkFileNames: 'chunks/[name].js',
        assetFileNames: 'assets/[name][extname]',
      },
    },
  },
})
