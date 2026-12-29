/** Reads uploaded files in the browser, without running anything in them. */

/** The text of a file in UTF-8, UTF-16 or the old Windows encoding. Null: it is not text. */
export function decodeText(bytes) {
  const [a, b] = bytes;
  if (a === 0xff && b === 0xfe) return new TextDecoder('utf-16le').decode(bytes);
  if (a === 0xfe && b === 0xff) return new TextDecoder('utf-16be').decode(bytes);
  if (bytes.subarray(0, 8000).includes(0)) return null;
  let text;
  try { text = new TextDecoder('utf-8', { fatal: true }).decode(bytes); }
  catch { text = new TextDecoder('windows-1252').decode(bytes); }
  return text.replace(/\r\n?/g, '\n');
}

/** The mark may stand anywhere in the first kilobyte. */
export const isPdf = (bytes) => new TextDecoder('latin1').decode(bytes.subarray(0, 1024)).includes('%PDF-');

const LARGEST = 50 * 1024 * 1024; // a small ZIP can hold an enormous file

/** The files of a ZIP as { name, size, read() }, from its own list at the end. */
export function readZip(bytes) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let end = bytes.length - 22;
  while (end >= 0 && view.getUint32(end, true) !== 0x06054b50) end -= 1;
  if (end < 0) throw new Error('This file is damaged or is not a ZIP file.');
  const entries = [];
  let at = view.getUint32(end + 16, true);
  for (let i = view.getUint16(end + 10, true); i > 0; i -= 1) {
    if (at + 46 > bytes.length || view.getUint32(at, true) !== 0x02014b50) throw new Error('The list of files in this ZIP is damaged.');
    const method = view.getUint16(at + 10, true);
    const packed = view.getUint32(at + 20, true);
    const size = view.getUint32(at + 24, true);
    const nameLength = view.getUint16(at + 28, true);
    const start = view.getUint32(at + 42, true);
    const encrypted = view.getUint16(at + 8, true) & 1;
    const name = new TextDecoder().decode(bytes.subarray(at + 46, at + 46 + nameLength));
    at += 46 + nameLength + view.getUint16(at + 30, true) + view.getUint16(at + 32, true);
    if (name.endsWith('/')) continue; // a folder
    entries.push({
      name,
      size,
      async read() {
        if (encrypted) throw new Error('This file is protected with a password.');
        if (method !== 0 && method !== 8) throw new Error('This file is packed in a way that cannot be opened here.');
        const from = start + 30 + view.getUint16(start + 26, true) + view.getUint16(start + 28, true);
        const data = bytes.subarray(from, from + packed);
        if (method === 0) return data;
        const reader = new Blob([data]).stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();
        const parts = [];
        let length = 0;
        for (let next = await reader.read(); !next.done; next = await reader.read()) {
          length += next.value.length;
          if (length > LARGEST) { reader.cancel(); throw new Error('This file is too large to show here.'); }
          parts.push(next.value);
        }
        return new Uint8Array(await new Blob(parts).arrayBuffer());
      },
    });
  }
  return entries;
}

const inside = (node, tag) => [...node.getElementsByTagNameNS('*', tag)];
const textOf = (node, tag) => inside(node, tag).map((e) => e.textContent).join('');

/** The words of a Word, PowerPoint or Excel file (.docx, .pptx, .xlsx) as [{ title, lines }] or [{ title, rows }]. */
export async function readOffice(bytes, kind) {
  const entries = readZip(bytes);
  const open = async (entry) => new DOMParser().parseFromString(decodeText(await entry.read()) || '', 'text/xml');
  const numbered = (pattern) => entries.map((entry) => ({ entry, number: Number(pattern.exec(entry.name)?.[1]) }))
    .filter((e) => e.number).sort((x, y) => x.number - y.number);
  const parts = [];
  if (kind === 'xlsx') {
    const shared = entries.find((e) => e.name === 'xl/sharedStrings.xml');
    const strings = shared ? inside(await open(shared), 'si').map((e) => textOf(e, 't')) : [];
    for (const { entry, number } of numbered(/^xl\/worksheets\/sheet(\d+)\.xml$/)) {
      const rows = inside(await open(entry), 'row').slice(0, 1000).map((row) => {
        const cells = [];
        for (const cell of inside(row, 'c')) {
          const column = [...(cell.getAttribute('r') || '').replace(/\d/g, '')].reduce((n, c) => n * 26 + c.charCodeAt(0) - 64, 0);
          const value = cell.getAttribute('t') === 'inlineStr' ? textOf(cell, 't') : textOf(cell, 'v');
          cells[column ? column - 1 : cells.length] = cell.getAttribute('t') === 's' ? strings[Number(value)] ?? '' : value;
        }
        return Array.from(cells, (value) => value ?? '');
      });
      parts.push({ title: `Sheet ${number}`, rows });
    }
    return parts;
  }
  const paragraphs = async (entry) => inside(await open(entry), 'p').map((p) => textOf(p, 't')).filter(Boolean);
  if (kind === 'docx') {
    const main = entries.find((e) => e.name === 'word/document.xml');
    return main ? [{ title: '', lines: await paragraphs(main) }] : [];
  }
  for (const { entry, number } of numbered(/^ppt\/slides\/slide(\d+)\.xml$/)) parts.push({ title: `Slide ${number}`, lines: await paragraphs(entry) });
  return parts;
}

const joined = (value) => (Array.isArray(value) ? value.join('') : String(value ?? ''));
const plain = (text) => text.replace(/\u001b\[[0-9;]*m/g, ''); // colours of a terminal

/** The cells of a Jupyter notebook as { kind, text, outputs: [{ text } or { image }] }. */
export function readNotebook(text) {
  const book = JSON.parse(text);
  const cells = book.cells || (book.worksheets || []).flatMap((sheet) => sheet.cells || []);
  if (!Array.isArray(cells)) throw new Error('This notebook has no cells.');
  return cells.map((cell) => ({
    kind: cell.cell_type,
    number: cell.execution_count ?? cell.prompt_number,
    text: joined(cell.source ?? cell.input),
    outputs: (cell.outputs || []).map((output) => {
      const data = output.data || output;
      const type = ['image/png', 'image/jpeg', 'image/gif'].find((name) => data[name]);
      if (type) return { image: `data:${type};base64,${joined(data[type]).replace(/\s/g, '')}` };
      if (output.traceback) return { text: plain(output.traceback.join('\n')), error: true };
      return { text: plain(joined(output.text ?? data['text/plain'])) };
    }).filter((output) => output.image || output.text),
  }));
}
