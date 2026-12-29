// Small invented files of every kind that the viewer shows. Nothing here comes from a student.
import { deflateRawSync } from 'node:zlib';

const text = (value) => Buffer.from(value, 'utf8');

function pdf(objects) {
  let body = Buffer.from('%PDF-1.4\n', 'latin1');
  const at = objects.map((object, i) => {
    const start = body.length;
    body = Buffer.concat([body, Buffer.from(`${i + 1} 0 obj\n`), object, Buffer.from('\nendobj\n')]);
    return start;
  });
  const table = `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n${at.map((n) => `${String(n).padStart(10, '0')} 00000 n \n`).join('')}`;
  return Buffer.concat([body, Buffer.from(`${table}trailer\n<< /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${body.length}\n%%EOF`)]);
}
const stream = (head, data) => Buffer.concat([Buffer.from(`<< ${head} /Length ${data.length} >>\nstream\n`), data, Buffer.from('\nendstream')]);

/** Two pages of text with a font that is not in the file. */
export const PAGES = pdf([
  text('<< /Type /Catalog /Pages 2 0 R >>'), text('<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>'),
  ...[5, 6].map((n) => text(`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] /Contents ${n} 0 R /Resources << /Font << /F 7 0 R >> >> >>`)),
  ...['Synthetic page one', 'Synthetic page two'].map((words) => stream('', text(`BT /F 24 Tf 20 300 Td (${words}) Tj ET`))),
  text('<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>'),
]);

/** A page as an office scanner writes it: one picture in fax compression, with a black square in the middle. */
const FAX = Buffer.from('JqGSL/////////////INm1n///////////////////////////////////////////////////////////////////////////////x/////////////gAgAgA==', 'base64');
export const SCAN = pdf([
  text('<< /Type /Catalog /Pages 2 0 R >>'), text('<< /Type /Pages /Kids [3 0 R] /Count 1 >>'),
  text('<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources << /XObject << /I 5 0 R >> >> >>'),
  stream('', text('200 0 0 200 0 0 cm /I Do')),
  stream('/Type /XObject /Subtype /Image /Width 200 /Height 200 /ColorSpace /DeviceGray /BitsPerComponent 1 /Filter /CCITTFaxDecode /DecodeParms << /K -1 /Columns 200 /Rows 200 /BlackIs1 true >>', FAX),
]);

export function zip(files) {
  const parts = [];
  const list = [];
  let at = 0;
  for (const [name, content, stored] of files) {
    const data = Buffer.from(content);
    const packed = stored ? data : deflateRawSync(data);
    const title = text(name);
    const common = Buffer.alloc(26);
    common.writeUInt16LE(20, 0); common.writeUInt16LE(stored ? 0 : 8, 4);
    common.writeUInt32LE(packed.length, 14); common.writeUInt32LE(data.length, 18); common.writeUInt16LE(title.length, 22);
    const local = Buffer.concat([Buffer.from('PK\x03\x04', 'latin1'), common, title, packed]);
    const tail = Buffer.alloc(14);
    tail.writeUInt32LE(at, 10);
    list.push(Buffer.concat([Buffer.from('PK\x01\x02\x14\x00', 'latin1'), common, tail, title]));
    parts.push(local);
    at += local.length;
  }
  const directory = Buffer.concat(list);
  const end = Buffer.alloc(22);
  end.write('PK\x05\x06', 'latin1');
  end.writeUInt16LE(list.length, 8); end.writeUInt16LE(list.length, 10); end.writeUInt32LE(directory.length, 12); end.writeUInt32LE(at, 16);
  return Buffer.concat([...parts, directory, end]);
}

export const DOT = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==', 'base64');

export const FILES = {
  'main.c': text('#include <stdio.h>\nint main() { // starts here\n\treturn 0;\n}\n'),
  'Program 1 (final).py': text('def area(r):\n    # circle\n    return 3.14 * r\nprint("<b>area</b>")\n'),
  'index.html': text('<!DOCTYPE html>\n<script>parent.hacked = 1; window.hacked = 1</script>\n<h1 onclick="hacked()">Synthetic heading</h1>\n<img src=x onerror="window.hacked=1">\n'),
  'notes.txt': Buffer.concat([Buffer.from([0xff, 0xfe]), Buffer.from('Saved by an old editor: café', 'utf16le')]),
  'analysis.ipynb': text(JSON.stringify({ nbformat: 4, nbformat_minor: 5, metadata: {}, cells: [
    { cell_type: 'markdown', source: ['# Synthetic title'] },
    { cell_type: 'code', execution_count: 3, source: ['import numpy\n', 'print(41 + 1)'], outputs: [
      { output_type: 'stream', name: 'stdout', text: ['42\n'] }, { output_type: 'display_data', data: { 'image/png': DOT.toString('base64'), 'text/plain': 'figure' } },
      { output_type: 'error', ename: 'E', evalue: '', traceback: ['\u001b[31mSynthetic error\u001b[0m'] }] }] })),
  'record.pdf': PAGES,
  'scan.pdf': SCAN,
  'broken.pdf': text('%PDF-1.4 and nothing else'),
  'not really.pdf': text('only text'),
  'project.zip': zip([['src/', ''], ['src/Main.java', 'public class Main { /* synthetic */ }'], ['readme.md', 'stored text', true]]),
  'report.docx': zip([['word/document.xml', '<w:document xmlns:w="w"><w:p><w:r><w:t>First </w:t></w:r><w:r><w:t>paragraph</w:t></w:r></w:p><w:p><w:r><w:t>Second</w:t></w:r></w:p></w:document>']]),
  'slides.pptx': zip([['ppt/slides/slide10.xml', '<p:sld xmlns:p="p" xmlns:a="a"><a:p><a:r><a:t>Last slide</a:t></a:r></a:p></p:sld>'], ['ppt/slides/slide2.xml', '<p:sld xmlns:p="p" xmlns:a="a"><a:p><a:r><a:t>Early slide</a:t></a:r></a:p></p:sld>']]),
  'marks.xlsx': zip([['xl/sharedStrings.xml', '<sst xmlns="s"><si><t>Total</t></si></sst>'], ['xl/worksheets/sheet1.xml', '<worksheet xmlns="s"><sheetData><row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1"><v>42</v></c></row></sheetData></worksheet>']]),
  'old.doc': Buffer.from([0xd0, 0xcf, 0x11, 0xe0, 0, 0, 0, 0]),
  'dot.png': DOT,
};
