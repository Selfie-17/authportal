// The legacy build also runs in browsers that are a few years old, as on some lab computers.
import * as pdfjs from 'pdfjs-dist/legacy/build/pdf.min.mjs';
import workerUrl from 'pdfjs-dist/legacy/build/pdf.worker.min.mjs?url';

pdfjs.GlobalWorkerOptions.workerSrc = workerUrl;

/** Starts to load a PDF from { data } or { url }. Without the files under /pdfjs/ fax-type scans stay blank (see vite.config.js). */
export function openPdf(source) {
  return pdfjs.getDocument({
    ...source, wasmUrl: '/pdfjs/wasm/', cMapUrl: '/pdfjs/cmaps/', standardFontDataUrl: '/pdfjs/standard_fonts/',
  });
}
