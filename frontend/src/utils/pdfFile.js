import { academicRequest } from '../services/academicsService';

/** Loads a stored file and makes sure it really is a PDF before anything tries to show it. */
export async function fetchPdf(path, signal) {
  const response = await academicRequest(path, { signal, cache: 'no-store' });
  const data = new Uint8Array(await response.arrayBuffer());
  // The mark may stand anywhere in the first kilobyte.
  if (!new TextDecoder('latin1').decode(data.subarray(0, 1024)).includes('%PDF-')) {
    throw new Error('This file is not a PDF, although its name says so.');
  }
  return data;
}
