import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import { readFileSync, readdirSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const PDFJS = fileURLToPath(new URL('./node_modules/pdfjs-dist/', import.meta.url))

/** Decoders for scans, and fonts, which the PDF engine loads by itself from /pdfjs/ (see src/utils/pdfEngine.js). */
const pdfjsFiles = () => {
  const files = ['wasm', 'cmaps', 'standard_fonts'].flatMap((folder) => readdirSync(PDFJS + folder)
    .filter((name) => !name.startsWith('quickjs')).map((name) => `${folder}/${name}`))
  return {
    name: 'pdfjs-files',
    configureServer(server) {
      server.middlewares.use('/pdfjs/', (request, response, next) => {
        const name = request.url.split('?')[0].slice(1)
        if (!files.includes(name)) return next()
        if (name.endsWith('.js')) response.setHeader('Content-Type', 'text/javascript')
        if (name.endsWith('.wasm')) response.setHeader('Content-Type', 'application/wasm')
        response.end(readFileSync(PDFJS + name))
      })
    },
    generateBundle() {
      files.forEach((name) => this.emitFile({ type: 'asset', fileName: `pdfjs/${name}`, source: readFileSync(PDFJS + name) }))
    },
  }
}

// https://vite.dev/config/
export default defineConfig({
  plugins: [react(), pdfjsFiles()],
  // scripts/build-release.ps1 -ApiUrl points this at an empty folder, so no .env file is read.
  envDir: process.env.PORTAL_ENV_DIR || undefined,
  server: {
    port: 5173,
    open: false
  },
  build: {
    rollupOptions: {
      output: {
        // nginx does not know .mjs and sends it as a download. Browsers then refuse to run it, and no PDF opens.
        assetFileNames: ({ names }) => (names?.[0]?.endsWith('.mjs') ? 'assets/[name]-[hash].js' : 'assets/[name]-[hash][extname]'),
        manualChunks(id) {
          if (id.includes('node_modules/pdfjs-dist')) {
            return 'vendor-pdfjs';
          }
          if (id.includes('node_modules/katex')) {
            return 'vendor-katex';
          }
          if (
            id.includes('node_modules/react/') ||
            id.includes('node_modules/react-dom/') ||
            id.includes('node_modules/react-router/') ||
            id.includes('node_modules/react-router-dom/')
          ) {
            return 'vendor-react';
          }
        },
      },
    },
  },
})
