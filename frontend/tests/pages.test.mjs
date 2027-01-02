// Runs the real pages in an installed Chrome or Edge: npm run test:pages
// Every request to the server is answered here. No backend, .env file, account or internet connection is used.
// PORTAL_BROWSER chooses another browser; PORTAL_TEST_ROOT another copy of the frontend.
import test, { after, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { build, createServer } from 'vite';
import { FILES } from './sampleFiles.mjs';

const API = 'http://localhost:8080';
const BROWSERS = [
  process.env.PORTAL_BROWSER,
  'C:/Program Files/Google/Chrome/Application/chrome.exe',
  'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
  '/usr/bin/google-chrome', '/usr/bin/chromium',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
];
const program = BROWSERS.find((path) => path && existsSync(path));
const skip = program ? false : 'No Chrome or Edge was found. Set PORTAL_BROWSER.';
const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

let folder; let server; let child; let socket; let site;
const waiting = new Map();
const listeners = new Set();
let lastId = 0;
const send = (method, params = {}, sessionId) => new Promise((resolve, reject) => {
  waiting.set(++lastId, { resolve, reject });
  socket.send(JSON.stringify({ id: lastId, method, params, sessionId }));
});

if (program) {
  folder = mkdtempSync(join(tmpdir(), 'portal-pages-'));
  server = await createServer({
    root: process.env.PORTAL_TEST_ROOT || fileURLToPath(new URL('..', import.meta.url)),
    envDir: fileURLToPath(new URL('.', import.meta.url)), // keeps private settings out of the tests
    cacheDir: join(folder, 'vite'),
    server: { host: '127.0.0.1', port: 0, open: false, hmr: false, watch: null, fs: { strict: false } },
    logLevel: 'error',
  });
  await server.listen();
  site = `http://127.0.0.1:${server.httpServer.address().port}`;
  child = spawn(program, ['--headless=new', '--disable-gpu', '--no-first-run', '--no-default-browser-check', '--disable-extensions',
    '--disable-background-networking', '--disable-sync', '--disable-component-update', '--remote-debugging-port=0',
    `--user-data-dir=${join(folder, 'profile')}`, '--host-resolver-rules=MAP * ~NOTFOUND , EXCLUDE localhost , EXCLUDE 127.0.0.1', 'about:blank'],
  { stdio: ['ignore', 'ignore', 'pipe'] });
  const address = await new Promise((resolve, reject) => {
    let text = '';
    child.stderr.on('data', (part) => { text += part; const hit = text.match(/ws:\/\/\S+/); if (hit) resolve(hit[0]); });
    setTimeout(() => reject(new Error('The browser did not start.')), 20_000).unref();
  });
  socket = new WebSocket(address);
  await new Promise((resolve) => { socket.onopen = resolve; });
  socket.onmessage = ({ data }) => {
    const message = JSON.parse(data);
    if (!message.id) { listeners.forEach((listen) => listen(message)); return; }
    const { resolve, reject } = waiting.get(message.id);
    waiting.delete(message.id);
    if (message.error) reject(new Error(message.error.message)); else resolve(message.result);
  };
}

after(async () => {
  if (!program) return;
  await send('Browser.close').catch(() => {});
  await server.close();
  await sleep(500);
  rmSync(folder, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
});

const token = `x.${Buffer.from(JSON.stringify({ sub: '1', exp: 4_000_000_000 })).toString('base64url')}.x`;
let page;

/** `answer(url, method, body)` returns the JSON of a request, the bytes of a file, a promise of them, or throws { status }. `before` runs first in the page. */
async function open(path, role, answer, before = '') {
  const { browserContextId } = await send('Target.createBrowserContext');
  const { targetId } = await send('Target.createTarget', { url: 'about:blank', browserContextId });
  const { sessionId } = await send('Target.attachToTarget', { targetId, flatten: true });
  const call = (method, params) => send(method, params, sessionId);
  const requests = [];
  const errors = [];
  const listen = async (message) => {
    if (message.sessionId !== sessionId) return;
    if (message.method === 'Runtime.exceptionThrown') errors.push(message.params.exceptionDetails.exception?.description);
    if (message.method === 'Page.javascriptDialogOpening') call('Page.handleJavaScriptDialog', { accept: true }).catch(() => {});
    if (message.method !== 'Fetch.requestPaused') return;
    const { requestId, request } = message.params;
    let status = 200;
    let data = {};
    if (request.method !== 'OPTIONS') {
      const url = new URL(request.url);
      const body = request.postData ? JSON.parse(request.postData) : null;
      requests.push({ url, method: request.method, body });
      try {
        data = (await answer(url, request.method, body)) ?? {};
      } catch (failure) {
        status = failure.status || 500;
        data = { message: failure.message || 'Synthetic failure' };
      }
    }
    call('Fetch.fulfillRequest', {
      requestId,
      responseCode: status,
      responseHeaders: [['Access-Control-Allow-Origin', site], ['Access-Control-Allow-Credentials', 'true'], ['Access-Control-Allow-Headers', 'authorization,content-type'],
        ['Access-Control-Allow-Methods', 'GET,POST,PUT,PATCH,DELETE'], ['Content-Type', 'application/json']].map(([name, value]) => ({ name, value })),
      body: (Buffer.isBuffer(data) ? data : Buffer.from(JSON.stringify(data))).toString('base64'),
    }).catch(() => {}); // the page has given the request up
  };
  listeners.add(listen);
  await call('Page.enable');
  await call('Runtime.enable');
  await call('Fetch.enable', { patterns: [{ urlPattern: `${API}/*` }] });
  await call('Emulation.setDeviceMetricsOverride', { width: 1366, height: 900, deviceScaleFactor: 1, mobile: false });
  const user = { id: 1, name: 'Synthetic Person', email: 'person@example.test', role, enabled: true, emailVerified: true };
  await call('Page.addScriptToEvaluateOnNewDocument', { source: `localStorage.setItem('auth_token', ${JSON.stringify(token)}); localStorage.setItem('auth_user', ${JSON.stringify(JSON.stringify(user))});${before}` });
  const run = async (expression) => {
    const result = await call('Runtime.evaluate', { expression, awaitPromise: true, returnByValue: true });
    if (result.exceptionDetails) throw new Error(result.exceptionDetails.exception?.description || 'evaluation');
    return result.result.value;
  };
  page = {
    run,
    requests,
    errors,
    text: () => run('document.body.innerText'),
    until: async (expression, what = expression) => {
      const end = Date.now() + 15_000;
      while (Date.now() < end) {
        if (await run(`Boolean(${expression})`).catch(() => false)) return;
        await sleep(50);
      }
      assert.fail(`Did not happen: ${what}\n${(await run('document.body.innerText')).slice(0, 1500)}`);
    },
    set: (element, value) => run(`(() => { const e = ${element};
      const type = { SELECT: HTMLSelectElement, TEXTAREA: HTMLTextAreaElement }[e.tagName] || HTMLInputElement;
      Object.getOwnPropertyDescriptor(type.prototype, 'value').set.call(e, ${JSON.stringify(value)});
      e.dispatchEvent(new Event(e.tagName === 'SELECT' ? 'change' : 'input', { bubbles: true })); })()`),
    click: (label) => run(`(() => { const b = [...document.querySelectorAll('button, a')].find((e) => e.offsetParent && !e.disabled && e.textContent.includes(${JSON.stringify(label)}));
      if (!b) throw new Error('No button ' + ${JSON.stringify(label)}); b.click(); })()`),
    call,
    close: async () => { listeners.delete(listen); await send('Target.disposeBrowserContext', { browserContextId }); },
  };
  await call('Page.navigate', { url: site + path });
}

beforeEach(() => { page = null; });
afterEach(async () => {
  if (!page) return;
  const { errors } = page;
  await page.close();
  assert.deepEqual(errors, []);
});

const fail = (status = 500) => { throw Object.assign(new Error('Synthetic failure'), { status }); };
const field = (label) => `[...document.querySelectorAll('label')].find((l) => l.textContent.trim().startsWith(${JSON.stringify(label)}))?.querySelector('select')`;
const shows = (text) => `document.body.innerText.includes(${JSON.stringify(text)})`;

const LAB = { labId: 1, labName: 'SYNTHETIC LAB', courseId: 1, sessionYear: 2026, semester: 2, branch: 'CSE', engineeringYear: 'E1', section: '1', facultyIds: [2] };
const CHOICES = {
  labs: [LAB, { ...LAB, labId: 2, labName: 'OTHER LAB', courseId: 2 }],
  weeks: [{ workId: 11, labId: 1, weekNumber: 1, title: 'First' }, { workId: 12, labId: 1, weekNumber: 2, title: 'Second' }],
  faculty: [], defaultSessionYear: 2026, defaultSemester: 2,
};
const work = (studentId, workId) => ({
  ...LAB, rowKey: `${workId}:${studentId}`, studentId, studentName: `Student ${studentId}`, workId, weekNumber: workId - 10, weekTitle: 'Week', dueDate: 1768419200000,
  published: true, handinId: workId * 100, revision: 1, submittedAt: 1768400000000, late: false, marks: null, feedback: null, reviewed: false,
  submissionStatus: 'SUBMITTED', reviewStatus: '—', aiDraft: false, facultyNames: 'Synthetic Teacher',
  files: [{ id: 1, filename: 'main.c' }, { id: 2, filename: 'report.pdf' }],
});

test('issue 100: after a failed load the choices are requested again, and a failure is not shown as an empty list', { skip }, async () => {
  let broken = true;
  await open('/submissions', 'ADMIN', (url) => {
    if (broken) fail();
    if (url.pathname.endsWith('/submissions/filters')) return CHOICES;
    if (url.pathname.endsWith('/submissions/students')) return { rows: [work('N290001', 11)], totalRows: 1, page: 0, size: 25, totalPages: 1 };
    return {};
  });
  await page.until(shows('Synthetic failure'));
  assert.doesNotMatch(await page.text(), /No student submissions|No published lab weeks/);
  broken = false;
  await page.set(field('Status'), 'SUBMITTED');
  await page.until(shows('N290001'));
  assert.match(await page.run(`${field('Lab')}.textContent`), /SYNTHETIC LAB/);
  assert.doesNotMatch(await page.text(), /Synthetic failure/);
  // The list itself fails: no message about an empty list either.
  broken = true;
  await page.set(field('Status'), 'LATE');
  await page.until(shows('Synthetic failure'));
  assert.doesNotMatch(await page.text(), /No student submissions|No published lab weeks|N290001/);
});

const analytics = (url, totalSessions, name) => {
  const number = Number(url.searchParams.get('page'));
  return {
    trackingEnabled: true, totalSessions, totalStudents: 1, totalTrackedMs: 0, totalCompileAttempts: 0, totalCompileSuccesses: 0, totalCompileFailures: 0, totalRuntimeErrors: 0,
    sessions: number * Number(url.searchParams.get('size')) >= totalSessions ? [] : [{
      sessionId: `s${number}`, userName: `${name} page ${number}`, userEmail: 'student@example.test', language: 'c', status: 'ENDED', startedAt: 1768400000000,
      activeDurationMs: 0, compileAttempts: 0, compileSuccesses: 0, compileFailures: 0, totalEvents: 0, snapshotCount: 0,
    }],
  };
};
const overviews = () => page.requests.filter((r) => r.url.pathname.endsWith('/coding-analytics/overview')).map((r) => r.url.searchParams);
const NEXT = 'document.querySelector(\'[aria-label="Next Page"]\')';

test('issue 101: paging keeps the applied filters and never ends on an empty page', { skip }, async () => {
  let total = 1000;
  await open('/admin/coding-analytics', 'ADMIN', (url) => (url.pathname.endsWith('/overview')
    ? analytics(url, total, url.searchParams.get('studentName') || 'Everyone') : { enabled: true }));
  await page.until(shows('Everyone page 0'));
  await page.set("document.getElementById('session-studentName')", 'typed only');
  await page.run(`${NEXT}.click()`);
  await page.until(shows('Everyone page 1'));
  assert.equal(overviews().at(-1).get('studentName'), null);
  await page.click('Apply filters');
  await page.until(shows('typed only page 0'));
  // Fewer sessions than before: the page beyond the end becomes the last page.
  total = 1;
  await page.run(`${NEXT}.click()`);
  await page.until(`!${NEXT} && ${shows('typed only page 0')}`);
  assert.equal(overviews().at(-1).get('page'), '0');
  assert.doesNotMatch(await page.text(), /No coding sessions/);
});

test('issue 148: a slow answer to earlier filters never replaces the newer one', { skip }, async () => {
  let release;
  const slow = new Promise((resolve) => { release = resolve; });
  await open('/admin/coding-analytics', 'ADMIN', async (url) => {
    if (!url.pathname.endsWith('/overview')) return { enabled: true };
    const name = url.searchParams.get('studentName') || 'Everyone';
    if (name === 'Slow') await slow;
    return analytics(url, 1000, name);
  });
  await page.until(shows('Everyone page 0'));
  const name = "document.getElementById('session-studentName')";
  await page.set(name, 'Slow');
  await page.click('Apply filters');
  while (!overviews().some((q) => q.get('studentName') === 'Slow')) await sleep(20);
  await page.set(name, 'Quick');
  await page.click('Apply filters');
  await page.until(shows('Quick page 0'));
  release();
  await sleep(400);
  assert.match(await page.text(), /Quick page 0/);
  assert.doesNotMatch(await page.text(), /Slow page/);
});

/** The same list as EvaluationVersions.java. */
const VERSIONS = { defaultVersion: 'V0', legacyVersion: 'V2', versions: [['V0', 'v0.4 – Context-Aware Evaluation'], ['V2', 'Legacy – Existing Evaluation'],
  ['V1', 'Legacy – V1'], ['V3', 'Legacy – V3']].map(([id, label]) => ({ id, label, legacy: id !== 'V0' })) };
const evaluation = (url, broken = () => false) => {
  if (url.pathname.endsWith('/submissions/filters')) return CHOICES;
  if (url.pathname.endsWith('/ai-evaluations/versions')) return VERSIONS;
  const workId = Number(url.searchParams.get('workId'));
  if (broken(workId)) fail();
  if (url.pathname.endsWith('/submissions/students')) return { rows: [work(`N29000${workId - 10}`, workId)], totalRows: 1, page: 0, size: 100, totalPages: 1 };
  if (url.pathname.endsWith('/student-statuses')) return { workId, weekMeta: { workId, courseName: LAB.labName, manualAvailable: true }, statuses: {} };
  return { rows: [], jobs: [], items: [], totalRows: 0, totalPages: 0 };
};

test('issue 102: the week of a link is opened once and does not come back', { skip }, async () => {
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', (url) => evaluation(url));
  await page.until(shows('N290001'));
  assert.equal(await page.run(`${field('Week')}.value`), '11');
  const loads = () => page.requests.filter((r) => r.url.pathname.endsWith('/submissions/filters')).length;
  for (const semester of ['1', '2']) {
    const before = loads();
    if (!await page.run("Boolean(document.querySelector('.aie-term-popover'))")) await page.run("document.querySelector('.aie-term-pill').click()");
    await page.until(field('Semester'));
    await page.set(field('Semester'), semester);
    while (loads() === before) await sleep(20);
    await sleep(200);
    assert.equal(await page.run(`${field('Subject / Lab')}.value`), '');
    assert.doesNotMatch(await page.text(), /N290001/);
  }
  await page.set(field('Subject / Lab'), 'OTHER LAB');
  await sleep(200);
  assert.equal(await page.run(`${field('Subject / Lab')}.value`), 'OTHER LAB');
});

test('issue 149: students of the previous week disappear when the next week cannot be loaded', { skip }, async () => {
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', (url) => evaluation(url, (workId) => workId === 12));
  await page.until(shows('N290001'));
  await page.set(field('Week'), '12');
  await page.until(shows('Synthetic failure'));
  assert.doesNotMatch(await page.text(), /N290001/);
  await page.set(field('Week'), '11');
  await page.until(shows('N290001'));
});

const marks = {
  finalScore: '7 / 10', totalScore: '7 / 10', objectiveScore: '1 / 2', problemUnderstandingScore: '2 / 2', logicScore: '2 / 2', variablesScore: '1 / 2', observationScore: '1 / 2',
};
const grid = (semester, reviewed) => {
  const scope = { courseId: 1, semester, sessionYear: 2026 };
  return {
    assignedClassCount: 1, assignedStudentCount: 1, teacherScoped: true, totalStudents: 1, branches: ['CSE'], sections: ['1'], years: ['E1'], semesters: [1, 2], sessionYears: [2026],
    cohorts: [{ branch: 'CSE', section: '1', year: 'E1' }], subjects: [{ ...scope, branch: 'CSE', labName: LAB.labName, cohorts: [{ branch: 'CSE', section: '1', year: 'E1' }] }],
    currentSemester: 2, currentSessionYear: 2026, selectedSemester: semester, selectedSessionYear: 2026, selectedCourseId: 1, weeks: ['Week 1'],
    rows: [{
      studentId: 'N290001', studentName: `Term ${semester}`, branch: 'CSE', year: 'E1', section: '1', labMarks: {}, moreEvaluations: {},
      evaluations: { 'Week 1': { ...marks, ...scope, studentId: 'N290001', week: 'Week 1', subject: LAB.labName, provider: 'gemini', availableProviders: ['gemini'], conflict: false,
        geminiScore: marks.finalScore, providers: { gemini: { ...marks, provider: 'gemini' } }, reviewed, feedbackText: null } },
    }],
  };
};
const report = () => {
  const one = { ...marks, courseId: 1, semester: 2, sessionYear: 2026, studentId: 'N290001', week: 'Week 1', provider: 'gemini', availableProviders: ['gemini'], labMarks: false,
    feedbackText: '', reviewed: false, feedbackVersion: 'f1', marksVersion: 'm1', pdfAvailable: false };
  return { ...one, reports: { gemini: one } };
};
const teacher = (state) => (url, method, body) => {
  if (url.pathname.endsWith('/evaluations/grid')) return grid(Number(url.searchParams.get('semester') || 2), state.reviewed);
  if (url.pathname.endsWith('/evaluations/report')) return report();
  if (url.pathname.endsWith('/evaluations/score')) return { ...marks, ...body, success: true, marksVersion: 'm2' };
  if (url.pathname.endsWith('/evaluations/feedback')) { state.reviewed = body.reviewed; return { ...body, version: 'f2' }; }
  return {};
};
const REVIEW_TAG = "document.querySelector('.expanded-review-tag')";
const showWeek = async () => {
  await page.until("document.querySelector('.score-chip-btn')");
  if (!await page.run(`Boolean(${REVIEW_TAG})`)) await page.run("document.querySelector('.score-chip-btn').click()");
  await page.until(REVIEW_TAG);
};
const openReport = async () => {
  await showWeek();
  await page.run("document.querySelector('.btn-view-report-primary').click()");
  await page.until("document.querySelector('.feedback-textarea') && document.querySelector('.marks-stepper-input')");
};

test('issue 145: a change of marks does not show unsaved feedback as saved in the table', { skip }, async () => {
  await open('/teacher', 'TEACHER', teacher({ reviewed: false }));
  await openReport();
  await page.click('✓ Yes');
  await page.set("document.querySelector('.feedback-textarea')", 'Not saved yet');
  await page.set("document.querySelector('.marks-stepper-input')", '8');
  await page.until("/Saved/.test(document.querySelector('.marks-status-area')?.innerText || '')");
  assert.ok(page.requests.some((r) => r.url.pathname.endsWith('/evaluations/score')));
  assert.ok(!page.requests.some((r) => r.url.pathname.endsWith('/evaluations/feedback')));
  await page.click('Back to');
  await showWeek();
  assert.match(await page.run(`${REVIEW_TAG}.innerText`), /Not Reviewed/i);
  assert.match(await page.run("document.querySelector('.score-chip-btn').innerText"), /8/);
});

test('report viewer of the older reports: both models, the OCR text and the PDF beside each other', { skip }, async () => {
  const words = { strengths: ['Clear loops'], recommendations: ['Label the axes'], assessment: 'A sound start', grade: 'B', status: 'Approved', sectionId: 'SEC1', pdfAvailable: true };
  const one = (provider) => ({ ...report(), ...words, provider, modelName: `${provider}-model`, availableProviders: ['gemini', 'ollama'], ocr: { text: 'first page', num_pages: 1, page_breakdown: [{ page: 1, text: 'first page' }] } });
  const answer = teacher({ reviewed: false });
  await open('/teacher', 'TEACHER', (url, ...rest) => {
    if (url.pathname.endsWith('/evaluations/pdf')) return FILES['record.pdf'];
    if (url.pathname.endsWith('/evaluations/report')) return { ...one('gemini'), reports: { gemini: one('gemini'), ollama: one('ollama') } };
    return answer(url, ...rest);
  });
  await openReport();
  assert.deepEqual(await page.run("[...document.querySelectorAll('.model-select-pill-btn')].map((b) => b.innerText + b.classList.contains('active'))"), ['🤖 Geminitrue', '🦙 Ollamafalse']);
  assert.match(await page.text(), /Student ID: N290001[\s\S]*SEC1[\s\S]*Gemini • gemini-model[\s\S]*Grade:\s*B[\s\S]*Clear loops[\s\S]*Label the axes/);
  await page.click('🦙 Ollama');
  await page.until(shows('Ollama • ollama-model'));
  await page.click('Side-by-Side');
  await page.until(shows('OCR Extracted Text'));
  assert.equal(await page.run("document.querySelectorAll('.model-select-pill-btn').length"), 0);
  await page.until("document.querySelectorAll('.pdf-column canvas').length === 2");
  assert.match(await page.run("document.querySelector('.pdf-column').innerText"), /Student Uploaded PDF[\s\S]*2 Pages[\s\S]*115%[\s\S]*Fit[\s\S]*Open[\s\S]*Download PDF/);
  await page.until("[...document.querySelectorAll('.pdf-column canvas')].every((c) => c.width > 300)");
  await page.click('Gemini Report');
  await page.until(shows('Gemini Evaluation Report'));
  await page.until("document.querySelector('.side-by-side-report-scroll-view .report-summary-banner')");
});

test('teacher dashboard: the stored class is shown, and changed assignments appear without a new sign-in', { skip }, async () => {
  let rows = [['N290001', 'CSE-05'], ['N290002', 'CSE-05']];
  let gone = false;
  await open('/teacher', 'TEACHER', (url) => {
    if (!url.pathname.endsWith('/evaluations/grid')) return {};
    if (gone && url.searchParams.get('courseId')) throw Object.assign(new Error('You are not assigned'), { status: 403 });
    const base = grid(2, false);
    const lab = (id) => ({ ...base.subjects[0], courseId: id, labName: `LAB ${id}` });
    return { ...base, subjects: gone ? [lab(2), lab(3)] : [lab(1), lab(2)],
      rows: rows.map(([studentId, section]) => ({ ...base.rows[0], studentId, studentName: `Person ${studentId}`, section, year: 'E3', evaluations: {} })) };
  });
  await page.until(shows('No student here is'));
  await page.click('Show all students');
  await page.until(shows('N290002'));
  // The section was once worked out from the digits of the ID.
  assert.deepEqual(await page.run("[...document.querySelectorAll('.student-academic-text')].map((e) => e.innerText)"), Array(2).fill('CSE • E3 • CSE-05'));
  assert.deepEqual(await page.run("[...document.querySelectorAll('#filter-section option')].map((o) => o.value)"), ['ALL', 'CSE-05']);
  await page.set("document.getElementById('filter-section')", 'CSE-05');
  await page.until("document.querySelectorAll('.student-score-tr').length === 2");

  // A remembered selection is read again: a class was taken away and another one assigned.
  const course = "[...document.querySelectorAll('select')].find((s) => [...s.options].some((o) => o.value === '1' && o.text.includes('LAB 1')))";
  await page.set(course, '1');
  await page.until(`${shows('N290002')} && ${course}.value === '1'`);
  await page.set(course, 'ALL');
  await page.until(shows('N290002'));
  rows = [['N290003', '4']];
  gone = true;
  await page.set(course, '1');
  await page.until(`${shows('N290003')} && !${shows('N290002')}`);
  assert.equal(await page.run("document.querySelector('.student-academic-text').innerText"), 'CSE • E3 • CSE-04');
  assert.doesNotMatch(await page.text(), /You are not assigned/);
});

test('teacher dashboard: AI reports stand in the table, the filter starts with evaluated students, and approving works there', { skip }, async () => {
  let approved = false;
  const ai = (state, score) => ({ 'Week 1': [{ week: 'Week 1', courseId: 1, subject: LAB.labName, workId: 11, state, score, evaluator: 'V2.2', createdMs: 1 }] });
  const mark = { week: 'Week 1', subject: LAB.labName, courseId: 1, workId: 11, handinId: 5, revision: 1, score: '82 / 100', conflict: false };
  const draft = { jobId: 'job', createdMs: 1, revision: 1, evaluator: 'V2.2', state: 'WAITING', pages: ['faculty', 'student'],
    evaluation: { faculty_view: { attention_flags: [], experiments: [{ experiment_id: 'Week 1', title: 'First', feedback: 'Good', marks: { total: 82, dimensions: [] } }], evidence: [], viva_questions: [] },
      student_view: { overall_summary: 'Good', did_well: [], improve: [], next_steps: [] } } };
  await open('/teacher', 'TEACHER', (url, method) => {
    if (method === 'POST' && url.pathname.includes('/ai-drafts/')) { approved = true; return {}; }
    if (url.pathname.endsWith('/ai-drafts/page')) return { html: '<p>page</p>' };
    if (url.pathname.endsWith('/ai-drafts')) return { drafts: [approved ? { ...draft, state: 'DECIDED', review: { decision: 'APPROVED', marks: 82, reviewedMs: 2 } } : draft], held: null, handin: { id: 5, revision: 1, marks: null, version: 0, reviewVersion: 0 }, canDecide: true, evaluationReport: null };
    if (!url.pathname.endsWith('/evaluations/grid')) return {};
    const base = grid(2, false);
    const row = (studentId, more) => ({ ...base.rows[0], studentId, studentName: `Person ${studentId}`, evaluations: {}, labMarks: {}, aiReports: {}, ...more });
    return { ...base, rows: [approved ? row('N290001', { labMarks: { 'Week 1': [mark] } }) : row('N290001', { aiReports: ai('WAITING', '82 / 100') }),
      row('N290002', { aiReports: ai('HELD', null) }), row('N290003'), row('N290004', { labMarks: { 'Week 1': [mark] } })] };
  });
  const filter = "document.getElementById('filter-evaluation')";
  const ids = () => page.run("[...document.querySelectorAll('.student-id-text')].map((e) => e.innerText)");
  await page.until("document.querySelectorAll('.student-score-tr').length === 3");
  assert.deepEqual(await page.run(`[...${filter}.options].map((o) => o.text)`),
    ['Evaluated (3)', 'Waiting for review (1)', 'Needs a manual check (1)', 'Reviewed (1)', 'Not evaluated (1)', 'All students (4)']);
  // Beside the search, not among the other filters.
  assert.equal(await page.run(`${filter}.closest('.evaluation-group').previousElementSibling.contains(document.getElementById('filter-search'))`), true);
  for (const [value, expected] of [['ALL', ['N290001', 'N290002', 'N290003', 'N290004']], ['NONE', ['N290003']], ['CHECK', ['N290002']], ['REVIEWED', ['N290004']], ['WAITING', ['N290001']]]) {
    await page.set(filter, value);
    await page.until(`document.querySelectorAll('.student-score-tr').length === ${expected.length}`);
    assert.deepEqual(await ids(), expected);
  }
  await page.click('Clear');
  await page.until(`${filter}.value === 'EVALUATED' && document.querySelectorAll('.student-score-tr').length === 3`);
  assert.deepEqual(await page.run("[...document.querySelectorAll('.score-chip-ai')].map((e) => e.innerText.replace(/\\s+/g, ' '))"), ['AI 82.0/100', 'Check']);

  await page.run("document.querySelector('.score-chip-ai').click()");
  await page.until("document.querySelector('.expanded-week-card .total-metric')?.innerText.includes('82 / 100')");
  await page.click('View Report');
  await page.until(shows('Draft, not official'));
  await page.click('Approve and save marks');
  await page.until("document.querySelector('.lv-state-chip')?.innerText === 'Approved'");
  await page.click('← Back');
  await page.until("document.querySelectorAll('.score-chip-ai').length === 1");
  assert.equal(await page.run(`${filter}.options[3].text`), 'Reviewed (2)');
});

const pane = (side) => `document.querySelector('[aria-label="${side} panel"]')`;

test('report viewer of lab submissions: two panels show any report or file, and missing parts do no harm', { skip }, async () => {
  const names = ['criteria one', 'Implementation and logical correctness', 'Results', 'Conceptual', 'documentation'];
  const evaluation = (total) => ({
    faculty_view: { attention_flags: [], evidence: [], viva_questions: [], experiments: [{ experiment_id: 'E1', title: 'Part', feedback: 'Fine',
      marks: { total, dimensions: names.map((name, i) => ({ id: `D${i + 1}`, name, score: 10 + i, evidence_refs: [], rationale: '', confidence: 'high' })) } }] },
    student_view: { overall_summary: 'A sound start', did_well: ['Clear loops'], improve: ['Label the axes'], next_steps: [] } });
  const files = [[1, 'main.c'], [2, 'record.pdf'], [3, 'analysis.ipynb'], [4, 'broken.pdf']].map(([id, filename]) => ({ id, filename }));
  let decided = null;
  const drafts = () => [
    { jobId: 'new', createdMs: 3, revision: 2, evaluator: 'V2.2', pages: ['faculty', 'student', 'ocr'], evaluation: evaluation(60), state: decided ? 'DECIDED' : 'WAITING', ...(decided && { review: decided }) },
    { jobId: 'old', createdMs: 1, revision: 1, evaluator: 'V1', pages: [], evaluation: evaluation(40), state: 'OUTDATED' }];
  const answer = (canDecide) => (url, method, body) => {
    const path = url.pathname;
    const file = /\/files\/(\d+)$/.exec(path);
    if (file) return FILES[file[1] === '9' ? 'main.c' : files[file[1] - 1].filename];
    if (method === 'POST' && path.includes('/ai-drafts/')) { decided = { decision: body.decision, marks: body.marks, reviewer: 'Synthetic Teacher', reviewedMs: 4 }; return {}; }
    if (path.endsWith('/ai-drafts/page')) return url.searchParams.get('view') === 'ocr'
      ? { text: 'Automatic transcription.\n\n=== Page 1 (legibility: high) ===\n<h1>$a and $b</h1>\n\n=== Page 2 (legibility: low) ===\nsecond page\n' }
      : { html: `<p>page for ${url.searchParams.get('view')}</p><script>parent.hacked = 1</script>` };
    if (path.endsWith('/ai-drafts')) return { drafts: drafts(), held: null, canDecide, evaluationReport: null, handin: { id: 5, revision: 2, marks: null, version: 0, files } };
    if (path.endsWith('/history')) return [{ id: 5, revision: 2, files }, { id: 4, revision: 1, files: [{ id: 9, filename: 'earlier.c' }] }];
    if (!path.endsWith('/evaluations/grid')) return {};
    const base = grid(2, false);
    return { ...base, rows: [{ ...base.rows[0], evaluations: {}, labMarks: {}, aiReports: { 'Week 1': [{ week: 'Week 1', courseId: 1, subject: LAB.labName, workId: 11, state: 'WAITING', score: '60 / 100', evaluator: 'V2.2', createdMs: 3 }] } }] };
  };
  const shown = (side) => `${pane(side)}.querySelector('.lv-view.shown')`;
  const start = async () => {
    await page.until("document.querySelector('.score-chip-ai')");
    await page.run("document.querySelector('.score-chip-ai').click()");
    await page.until("document.querySelectorAll('.expanded-week-card .exp-metric-card').length === 6");
    await page.click('View Report');
    await page.until(`${shown('Left')}?.querySelector('iframe.lab-report-frame')?.srcdoc.includes('page for faculty')`);
  };
  const choose = (side, label) => page.run(`[...${pane(side)}.querySelectorAll('.lv-tab')].find((b) => b.textContent.includes('${label}')).click()`);
  const more = (side, view) => page.set(`${pane(side)}.querySelector('.lv-more')`, view);
  const file = (side, name) => page.run(`[...${shown(side)}.querySelectorAll('.lv-file')].find((b) => b.textContent.includes('${name}')).click()`);
  const label = (name) => page.run(`document.querySelector('[aria-label="${name}"]').click()`);

  await open('/teacher', 'TEACHER', answer(true));
  await start();
  // The teacher report on the left, the student's PDF on the right, and both fill the screen without scrolling the page.
  await page.until(`${shown('Right')}.querySelector('canvas')?.width > 0`);
  assert.match(await page.run("document.querySelector('.lv-top').innerText"), /N\d+[\s\S]*SYNTHETIC LAB[\s\S]*Week 1[\s\S]*V2\.2[\s\S]*60 \/ 100[\s\S]*Draft, not official/);
  assert.deepEqual(await page.run("[...document.querySelectorAll('.lv-panel')].map((p) => [...p.querySelectorAll('.lv-tab')].map((b) => b.innerText.replace(/[^\\w ]/g, '').trim() + b.getAttribute('aria-pressed')))"),
    [['Teacher reporttrue', 'Student reportfalse', 'PDFfalse', 'Files 4false'], ['Teacher reportfalse', 'Student reportfalse', 'PDFtrue', 'Files 4false']]);
  assert.equal(await page.run('document.documentElement.scrollHeight <= innerHeight && document.documentElement.scrollWidth <= innerWidth'), true);
  assert.match(await page.run(`${shown('Right')}.innerText`), /2 Pages[\s\S]*100%[\s\S]*Page 1 \/ 2[\s\S]*Download PDF/);
  await page.run(`${shown('Right')}.querySelector('[aria-label="Next page"]').click()`);
  await page.until(`${shown('Right')}.innerText.includes('Page 2 / 2')`);
  const width = () => page.run(`${shown('Right')}.querySelector('canvas').getBoundingClientRect().width`);
  const before = await width();
  await page.run(`${shown('Right')}.querySelector('[title="Zoom In"]').click()`);
  await page.until(`${shown('Right')}.querySelector('canvas').getBoundingClientRect().width > ${before * 1.1}`);

  // Another part and back: the PDF is still at its page and was not loaded again.
  const loads = () => page.requests.filter((r) => r.url.pathname.endsWith('/files/2')).length;
  const loaded = loads();
  await choose('Right', 'Student report');
  await page.until(`${shown('Right')}.querySelector('iframe')?.srcdoc.includes('page for student')`);
  await choose('Right', 'PDF');
  await page.until(`${shown('Right')}.innerText.includes('Page 2 / 2')`);
  assert.equal(loads(), loaded);

  // What was read stays exactly as it is: neither HTML nor a formula.
  await more('Left', 'ocr');
  await page.until(`${shown('Left')}.innerText.includes('<h1>$a and $b</h1>')`);
  assert.match(await page.run(`${shown('Left')}.innerText`), /Legibility: low[\s\S]*second page/);
  await page.run(`${shown('Left')}.querySelector('.ocr-page-btn-compact:last-child').click()`);
  await page.until(`!${shown('Left')}.innerText.includes('$a and $b')`);
  await more('Left', 'ai');
  await page.until(`${shown('Left')}.innerText.includes('Verify marks and source evidence')`);

  // Every file in every panel. The code comes first, because the PDF has its own button.
  await choose('Left', 'Files');
  await page.until(`${shown('Left')}.innerText.includes('return 0;')`);
  await file('Left', 'analysis.ipynb');
  await page.until(`${shown('Left')}.innerText.includes('Synthetic title')`);
  await choose('Right', 'Files');
  await page.until(`${shown('Right')}.innerText.includes('return 0;')`);
  await file('Right', 'broken.pdf');
  await page.until(`${shown('Right')}.querySelector('iframe, [role=alert]')`);
  await choose('Right', 'PDF');
  await file('Right', 'broken.pdf'); // two PDF files: both can be chosen there as well
  await page.until(`${shown('Right')}.querySelector('iframe, [role=alert]')`);

  // The line between the panels, one panel alone, and the other side.
  const wide = (side) => page.run(`Math.round(${pane(side)}.getBoundingClientRect().width)`);
  const half = await wide('Left');
  const key = (name) => page.run(`document.querySelector('.lv-divider').dispatchEvent(new KeyboardEvent('keydown', { key: '${name}', bubbles: true }))`);
  for (let i = 0; i < 5; i += 1) { await key('ArrowRight'); await sleep(30); }
  assert.ok(await wide('Left') > half * 1.15);
  const grip = await page.run("(() => { const b = document.querySelector('.lv-divider').getBoundingClientRect(); return [b.x + b.width / 2, b.y + b.height / 2]; })()");
  const mouse = (type, x) => page.call('Input.dispatchMouseEvent', { type, x, y: grip[1], button: 'left', buttons: 1, clickCount: 1 });
  await mouse('mousePressed', grip[0]);
  for (const x of [grip[0] - 80, 500, 410]) await mouse('mouseMoved', x); // over the report on the left
  await mouse('mouseReleased', 410);
  await page.until(`Math.abs(${pane('Left')}.getBoundingClientRect().right - 403) < 12`);
  await label('Show only this panel');
  assert.ok(await wide('Left') > half * 1.9);
  await label('Show both panels');
  await page.click('Swap sides');
  await page.until(`${shown('Right')}.innerText.includes('Synthetic title')`);
  assert.deepEqual(await page.run("(({ split, ...rest }) => [split > 25 && split < 40, rest])(JSON.parse(localStorage.getItem('report-viewer-layout')))"), [true, { swapped: true, first: 'files', second: 'pdf' }]);
  await page.click('Swap sides');

  // An evaluation without report pages, of an earlier hand-in: said plainly, with the files of that hand-in.
  await page.set("document.querySelector('.lv-run select')", 'old');
  await page.until(`${shown('Left')}?.innerText.includes('earlier.c')`);
  assert.match(await page.run(`${shown('Right')}.innerText`), /No PDF was handed in/);
  await page.click('Show the other files');
  await page.until(`${shown('Right')}.innerText.includes('earlier.c')`);
  await choose('Right', 'Teacher report');
  await page.until(`${shown('Right')}.innerText.includes('Teacher report not available')`);
  await page.click('Show the AI draft');
  await page.until(`${shown('Right')}.innerText.includes('Verify marks and source evidence')`);
  assert.doesNotMatch(await page.text(), /Approve and save marks/);
  await page.click('Details');
  await page.until(shows('this draft can no longer be approved'));

  // What was typed stays when the form is closed, another part is shown or another evaluation is opened. Only the approval saves it.
  await page.set("document.querySelector('.lv-run select')", 'new');
  await page.until(shows('Approve and save marks'));
  await page.click('Feedback and more');
  for (const text of ['A sound start', 'Clear loops', 'Label the axes']) assert.ok((await page.text()).includes(text));
  assert.deepEqual(await page.run("[...document.querySelectorAll('.lv-bar .lv-sections li')].map((s) => s.querySelector('strong').innerText)"), ['10', '11', '12', '13', '14']);
  await page.set("document.querySelector('.lv-sheet textarea')", 'Typed by the teacher');
  await page.run("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
  await page.until("!document.querySelector('.lv-sheet')");
  await choose('Left', 'Student report');
  await page.set("document.querySelector('.lv-run select')", 'old');
  await page.until("document.querySelector('.lv-total').innerText === '40 / 100'");
  await page.set("document.querySelector('.lv-run select')", 'new');
  await page.until(shows('Approve and save marks'));
  await page.run("document.querySelector('.marks-stepper-btn.increment').click()");
  await page.until("document.querySelector('.lv-mark input').value === '61'");
  await page.click('Feedback and more');
  await page.until("document.querySelector('.lv-sheet textarea')?.value === 'Typed by the teacher'");
  await page.click('Reject draft');
  await page.until(shows('Write a short reason.'));
  await page.click('Feedback and more');
  await page.set("document.querySelector('.lv-mark input')", '101');
  await page.click('Approve and save marks'); // a wrong mark is not sent, and the form opens with the reason
  await page.until("document.querySelector('.lv-sheet [role=alert]')");
  await page.set("document.querySelector('.lv-mark input')", '61');
  assert.equal(page.requests.some((r) => r.method !== 'GET'), false);
  await page.click('Approve and save marks');
  await page.until("document.querySelector('.lv-state-chip').innerText === 'Approved'");
  const sent = page.requests.find((r) => r.method === 'POST').body;
  assert.deepEqual([sent.jobId, sent.marks, sent.experiments[0].mark, sent.feedback], ['new', 61, 61, 'Typed by the teacher']);
  assert.equal(await page.run("document.querySelector('.lv-total').innerText"), '61 / 100');
  assert.equal(await page.run('window.hacked'), undefined);

  // A phone shows one panel at a time.
  await page.call('Emulation.setDeviceMetricsOverride', { width: 390, height: 800, deviceScaleFactor: 1, mobile: true });
  await page.until("document.querySelectorAll('.lv-panel').length === 1");
  assert.equal(await page.run('document.documentElement.scrollWidth <= innerWidth'), true);

  // An administrator reads the same reports and decides nothing.
  decided = null;
  await page.close();
  await open('/teacher', 'ADMIN', answer(false));
  await start();
  await page.click('Details');
  await page.until(shows('A teacher of this lab has to approve it.'));
  assert.equal(await page.run("document.querySelectorAll('.marks-stepper-btn, .lv-approve, .lv-sheet textarea').length"), 0);
});

test('report viewer: marks that are official already are replaced only after a tick', { skip }, async () => {
  const sections = [{ id: 'D1', name: 'Completion', score: 15, evidence_refs: [], rationale: '', confidence: 'high' }];
  const part = (id, total) => ({ experiment_id: id, title: `Part ${id}`, feedback: 'Fine', marks: { total, dimensions: sections } });
  let refused = false;
  const answer = (url, method) => {
    const path = url.pathname;
    if (method === 'POST') { refused = !refused; if (refused) fail(409); return {}; }
    if (path.endsWith('/submissions/filters')) return CHOICES;
    if (path.endsWith('/submissions/students')) return { rows: [{ ...work('N290001', 11), aiDraft: true }], totalRows: 1, page: 0, size: 25, totalPages: 1 };
    if (path.endsWith('/ai-drafts')) return { held: null, canDecide: true, evaluationReport: null, handin: { id: 5, version: 3, revision: 1, marks: 40, reviewedBy: 'Synthetic Teacher', files: [] },
      drafts: [{ jobId: 'two', createdMs: 2, revision: 1, evaluator: 'V2.2', state: 'WAITING', pages: [], evaluation: { faculty_view: { attention_flags: [], evidence: [], viva_questions: [], experiments: [part('E1', 60), part('E2', 70)] },
        student_view: { overall_summary: 'Good', did_well: [], improve: [], next_steps: [] } } }] };
    return {};
  };
  await open('/submissions', 'TEACHER', answer);
  await page.until(shows('N290001'));
  await page.run("document.querySelector('.sub-st-expand-btn').click()");
  await page.until("document.querySelector('.expanded-week-card')");
  await page.click('View Report');
  await page.until(shows('No PDF was handed in'));
  assert.match(await page.text(), /E1: 60 \/ 100 · E2: 70 \/ 100/); // two experiments are never averaged
  assert.equal(await page.run("document.querySelector('.lv-mark input').value"), '');
  await page.set("document.querySelector('.lv-mark input')", '65');
  await page.click('Approve and save marks');
  await page.until(shows('already has official marks. Tick'));
  const posts = () => page.requests.filter((r) => r.method === 'POST');
  assert.equal(posts().length, 0);
  await page.run("document.querySelector('.lv-sheet input[type=checkbox]').click()");
  await page.click('Approve and save marks'); // the server refuses once, and the values are still there
  await page.until(shows('Synthetic failure'));
  await page.click('Approve and save marks');
  for (let i = 0; i < 60 && posts().length < 2; i += 1) await sleep(50);
  assert.deepEqual(posts().map(({ body }) => [body.marks, body.confirmed, body.version, body.experiments.map((e) => e.mark)]), Array(2).fill([65, true, 3, [60, 70]]));
});

test('profile: teachers see their classes and subjects, administrators their access, and only students a class of their own', { skip }, async () => {
  const [year, month] = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Kolkata', year: 'numeric', month: 'numeric' }).format(Date.now()).split('-').map(Number);
  const term = { sessionYear: month >= 6 ? year : year - 1, semester: month >= 6 && month <= 11 ? 1 : 2 };
  const lab = (id, courseId, name, section, more) => ({ id, courseId, name, branch: 'CSE', year: 'E2', section, weekCount: 12, publishedCount: 4, ...term, ...more });
  let labs = [lab(1, 1, 'DATA LAB', '3'), lab(2, 1, 'DATA LAB', '5', { weekCount: 0, publishedCount: 0 }), lab(3, 2, 'WEB LAB', '3'), lab(4, 3, 'OLD LAB', '1', { sessionYear: 2020 })];
  const saved = [];
  const answer = (role) => (url, method, body) => {
    if (url.pathname.endsWith('/faculty/labs')) return labs;
    if (!url.pathname.endsWith('/profile')) return {};
    if (method === 'PATCH') saved.push(body);
    return { id: 1, name: body?.name || 'Synthetic Person', email: 'person@example.test', role, authProvider: 'GOOGLE', branch: 'CSE', academicYear: 'E2', section: 'Section 3' };
  };
  await open('/profile', 'TEACHER', answer('TEACHER'));
  await page.until("document.querySelectorAll('.assigned-subject').length >= 2");
  assert.match(await page.text(), /2 subjects, 3 classes/);
  assert.deepEqual(await page.run("[...document.querySelectorAll('.assigned-classes > .assigned-subjects .assigned-subject')].map((s) => [s.querySelector('h4').innerText, ...[...s.querySelectorAll('a')].map((a) => a.querySelector('strong').innerText + '|' + a.querySelector('span').innerText + '|' + a.getAttribute('href'))])"),
    [['DATA LAB', 'CSE • E2 • CSE-03|4 of 12 weeks published|/teacher/labs/1', 'CSE • E2 • CSE-05|No weeks yet|/teacher/labs/2'], ['WEB LAB', 'CSE • E2 • CSE-03|4 of 12 weeks published|/teacher/labs/3']]);
  assert.match(await page.run("document.querySelector('.assigned-other summary').innerText"), /2020–2021 · Semester \d \(1 class\)/);
  assert.equal(await page.run("document.querySelectorAll('#profile-branch, #profile-year, #profile-section, .profile-badge-pill').length"), 0);
  await page.set("document.getElementById('profile-name')", 'New Name');
  await page.click('Save');
  await page.until(shows('Profile updated successfully.'));
  assert.deepEqual(saved, [{ name: 'New Name' }]);

  labs = [];
  await page.close();
  await open('/profile', 'TEACHER', answer('TEACHER'));
  await page.until(shows('no classes are assigned to you'));

  await page.close();
  await open('/profile', 'ADMIN', answer('ADMIN'));
  await page.until(shows('Administrator Access'));
  assert.equal(await page.run("document.querySelectorAll('#profile-branch, .profile-badge-pill, .assigned-subject').length"), 0);

  await page.close();
  await open('/profile', 'STUDENT', answer('STUDENT'));
  await page.until("document.getElementById('profile-section')?.value === 'Section 3'");
  assert.deepEqual(await page.run("['branch', 'year', 'section'].map((f) => [document.getElementById('profile-' + f).value, document.getElementById('profile-' + f).disabled])"), [['CSE', true], ['E2', true], ['Section 3', true]]);
  assert.equal(await page.run("document.querySelectorAll('.assigned-classes').length"), 0);
});

test('issue 146: after saving feedback the table is loaded again instead of shown from memory', { skip }, async () => {
  await open('/teacher', 'TEACHER', teacher({ reviewed: false }));
  const semester = "[...document.querySelectorAll('select')].find((s) => [...s.options].some((o) => /Sem/i.test(o.text)) && s.options.length === 2)";
  const visitTerms = async () => {
    await page.until(semester);
    for (const term of ['1', '2']) {
      await page.set(semester, term);
      await page.until(shows(`Term ${term}`));
    }
  };
  await visitTerms(); // both tables are in memory now
  await openReport();
  await page.click('✓ Yes');
  await page.click('Save Feedback');
  await page.until("!document.body.innerText.includes('Feedback not saved yet') && !document.body.innerText.includes('Saving...')");
  await page.click('Back to');
  await showWeek();
  assert.match(await page.run(`${REVIEW_TAG}.innerText`), /^✓ Reviewed/i);
  await visitTerms();
  await showWeek();
  assert.match(await page.run(`${REVIEW_TAG}.innerText`), /^✓ Reviewed/i);
});

test('issue 147: a lesson that was unticked stays unticked after a connection failure', { skip }, async () => {
  const stored = { completed: null };
  let release;
  const slow = new Promise((resolve) => { release = resolve; });
  let ticks = 0;
  await open('/student/self-learning', 'STUDENT', async (url, method, body) => {
    if (method === 'GET') return { preferredLanguage: 'en', topics: [] };
    if (body.completed && ++ticks === 1) { await slow; fail(503); }
    if (body.completed || body.undo) stored.completed = body.completed;
    return { topics: [] };
  });
  await page.until("document.querySelector('.sl-iframe')?.contentDocument?.readyState === 'complete'");
  await page.until(shows('')); // the listener is attached with the frame
  const tell = (completed) => page.run(`document.querySelector('.sl-iframe').contentWindow.eval(${JSON.stringify(
    `parent.postMessage({ type: 'sl:done', courseId: 'c', topicNumber: 1, completed: ${completed} }, location.origin)`)})`);
  await tell(true);
  while (!ticks) await sleep(20);
  await tell(false);
  while (stored.completed !== false) await sleep(20);
  release(); // the first choice fails only now, after the second was saved
  await sleep(300);
  await page.run("window.dispatchEvent(new Event('online'))");
  await sleep(400);
  assert.equal(stored.completed, false);
  assert.equal(ticks, 1);
});

test('issue 172: older feedback never replaces newer feedback, and the typed text stays', { skip }, async () => {
  let version = 'v1';
  let text = 'first text';
  const saves = [];
  await open('/teacher/feedback', 'TEACHER', (url, method, body) => {
    if (method === 'POST') {
      saves.push(body);
      if (body.version !== version) fail(409);
      version = 'v3';
      text = body.feedbackText;
      return { reviewed: false, feedbackText: text, version };
    }
    if (!url.pathname.includes('submissions')) return {};
    return {
      content: [{ id: 1, studentId: 'N290001', studentName: 'Asha', week: 1, weekDisplay: 'Week 1', semester: 2, sessionYear: 2026, courseId: 1,
        reviewed: false, feedbackText: text, feedbackVersion: version }],
      currentPage: 0, totalPages: 1, totalElements: 1,
    };
  });
  const edit = "[...document.querySelectorAll('td button')].at(-1)";
  await page.until(`${shows('N290001')} && ${edit}`);
  await page.run(`${edit}.click()`);
  await page.until("document.querySelector('form textarea')");
  version = 'v2'; // somebody else saves now
  text = 'text of somebody else';
  await page.set("document.querySelector('form textarea')", 'my text');
  await page.click('Save Feedback');
  await page.until(shows('Someone else changed this feedback'));
  assert.equal(await page.run("document.querySelector('form textarea').value"), 'my text');
  assert.equal(text, 'text of somebody else');
  await sleep(300);
  await page.click('Cancel');
  await page.run(`${edit}.click()`);
  await page.until("document.querySelector('form textarea')?.value === 'text of somebody else'");
  await page.set("document.querySelector('form textarea')", 'both texts');
  await page.click('Save Feedback');
  await page.until("!document.querySelector('form textarea')");
  assert.deepEqual(saves.map((save) => save.version), ['v1', 'v2']);
  assert.equal(text, 'both texts');
});

test('AI evaluation jobs: pause, continue and cancel, one by one or all together', { skip }, async () => {
  const job = (id, weekNumber, more) => ({
    id, createdAt: '2026-01-15T10:00:00Z', status: 'QUEUED', workIds: [11], workMeta: [{ courseName: LAB.labName, weekNumber, sectionName: '1', branch: 'CSE' }], totalStudents: 20, reportCount: 0, skipped: 0, failed: 0,
    canRetry: false, canRerun: false, canControl: true, runNo: 1, silent: false, notification: 'NOT_SENT', message: 'Waiting for the evaluation workstation.', evaluator: 'V0', evaluatorName: 'v0.4', ...more,
  });
  const jobs = [job('a', 1, { status: 'RUNNING', message: 'Evaluating submission 7 of 20' }), job('b', 2), job('c', 3),
    job('d', 4, { status: 'COMPLETED', canControl: false, canRerun: true, reportCount: 20 }), job('v3', 5, { status: 'RUNNING', evaluator: 'V3', canControl: false })];
  const after = { PAUSE: ['PAUSED', 'Paused by the administrator.'], CONTINUE: ['QUEUED', 'Waiting for the evaluation workstation.'], CANCEL: ['CANCELLED', 'Cancelled by the administrator.'] };
  let refuse = false;
  await open('/admin/academics?tab=ai-export', 'ADMIN', (url, method, body) => {
    if (url.pathname.endsWith('/control') && method === 'POST') {
      if (refuse) fail(500);
      const { action, ids } = page.requests.at(-1).body;
      for (const j of jobs.filter((x) => ids.includes(x.id))) Object.assign(j, { status: after[action][0], message: after[action][1], canControl: action !== 'CANCEL', canRerun: action === 'CANCEL' });
      return { changed: ids.length, unchanged: 0 };
    }
    if (url.pathname.endsWith('/ai-evaluations')) return jobs;
    return evaluation(url, method, body);
  });
  await page.until(shows('Evaluation Reports'));
  await page.click('Evaluation Reports');
  await page.until(shows('Evaluating submission 7 of 20'));
  const row = (n) => `document.querySelectorAll('.aie-jobs tbody tr')[${n}]`;
  const buttons = (n) => page.run(`[...${row(n)}.querySelectorAll('.aie-job-actions > button:not(.aie-menu-trigger)')].map((b) => b.textContent)`);
  const press = (n, label) => page.run(`[...${row(n)}.querySelectorAll('button')].find((b) => b.textContent === '${label}').click()`);
  const states = () => page.run("[...document.querySelectorAll('.aie-jobs td[data-label=Status]')].map((e) => e.innerText.trim())");
  const sent = () => page.requests.filter((r) => r.url.pathname.endsWith('/control')).map((r) => r.body);
  assert.deepEqual([await buttons(0), await buttons(3), await buttons(4)], [['Pause', 'Cancel'], ['View Results'], ['Progress']]); // finished work and V3 cannot be paused

  await press(0, 'Pause');
  await page.until(`${shows('Paused: 1 evaluation.')} && ${row(0)}.innerText.includes('PAUSED')`);
  assert.deepEqual([await buttons(0), await states()], [['Continue', 'Cancel'], ['PAUSED', 'QUEUED', 'QUEUED', 'COMPLETED', 'RUNNING']]);
  await press(0, 'Continue');
  await page.until(`${shows('Back in the queue: 1 evaluation.')} && !${row(0)}.innerText.includes('PAUSED')`);
  await page.until(shows('Pause all (3)')); // the list loads again after the message
  await page.click('Pause all (3)');
  await page.until(shows('Paused: 3 evaluations.'));
  await page.until(shows('Continue all (3)'));
  await page.click('Continue all (3)');
  await page.until(shows('Back in the queue: 3 evaluations.'));
  assert.deepEqual(sent().map((b) => `${b.action} ${b.ids}`), ['PAUSE a', 'CONTINUE a', 'PAUSE a,b,c', 'CONTINUE a,b,c']);

  await page.until(shows('Pause all (3)'));
  // Cancelling asks first. "Keep" and Escape change nothing.
  await press(1, 'Cancel');
  await page.until(shows('Cancel this evaluation?'));
  assert.match(await page.text(), /week 2: 20 students will get no report[\s\S]*cannot be undone[\s\S]*Earlier reports and approved marks stay/);
  await page.click('Keep');
  await page.until("!document.querySelector('.aie-modal')");
  assert.equal(sent().length, 4);
  refuse = true;
  await press(1, 'Cancel');
  await page.click('Yes, cancel 1 evaluation');
  await page.until("document.querySelector('.aie-modal')?.innerText.includes('Synthetic failure')");
  refuse = false;
  await page.click('Yes, cancel 1 evaluation');
  await page.until(`!document.querySelector('.aie-modal') && ${row(1)}.innerText.includes('CANCELLED')`);
  assert.deepEqual(await buttons(1), ['View Results']);
  await page.until(shows('Cancel all (2)'));
  await page.click('Cancel all (2)');
  await page.until(shows('Cancel 2 evaluations?'));
  assert.match(await page.text(), /40 students/);
  await page.click('Yes, cancel 2 evaluations');
  await page.until(`${shows('Cancelled: 2 evaluations.')} && !document.querySelector('.aie-btn-stop')`);
  assert.deepEqual([sent().at(-1), await states()], [{ action: 'CANCEL', ids: ['a', 'c'] }, ['CANCELLED', 'CANCELLED', 'CANCELLED', 'COMPLETED', 'RUNNING']]);
  assert.equal(await page.run("document.querySelectorAll('.aie-btn-pause, .aie-btn-stop').length"), 0);
});

test('AI evaluation jobs: true counts, forced re-run after a confirmation, and the evaluation ZIP', { skip }, async () => {
  const job = (id, more) => ({
    id, createdAt: '2026-01-15T10:00:00Z', status: 'PARTIAL', workIds: [11], workMeta: [{ courseName: LAB.labName, weekNumber: 1, sectionName: '1', branch: 'CSE' }],
    totalStudents: 6, reportCount: 1, skipped: 3, failed: 2, canRetry: true, canRerun: true, runNo: 1, silent: false, notification: 'SENT', message: '', evaluator: 'V1', evaluatorName: 'V1', ...more,
  });
  const jobs = [job('done'), job('busy', { status: 'RUNNING', canRetry: false, canRerun: false, message: 'Reading page 2' })];
  let refuse = true;
  await open('/admin/academics?tab=ai-export', 'ADMIN', (url, method) => {
    const path = url.pathname;
    if (path.endsWith('/force-rerun')) {
      if (refuse) throw Object.assign(new Error('Evaluation already queued or running'), { status: 409 });
      jobs.unshift(job(`again${jobs.length}`, { status: 'QUEUED', canRetry: false, canRerun: false, runNo: 2, silent: true, notification: 'NOT_SENT', reportCount: 0, skipped: 0, failed: 0 }));
      return { id: 'again', studentCount: 6, leftOut: 0, evaluator: 'V1' };
    }
    if (path.endsWith('/export') && method === 'POST') return { zip: true };
    if (path.endsWith('/ai-evaluations')) return jobs;
    if (path.endsWith('/ai-evaluations/done')) {
      return { ...jobs.find((j) => j.id === 'done'), results: [{ workId: 11, studentId: 'N290001', handinId: 5, revision: 1, status: 'SKIPPED', message: 'Held' }] };
    }
    return evaluation(url);
  });
  await page.until(shows('Evaluation Reports'));
  await page.click('Evaluation Reports');
  await page.until(shows('1 generated · 3 skipped · 2 failed'));
  await page.click('View Results');
  await page.until(shows('1 generated · 3 skipped · 2 failed · Email: SENT'));

  const sent = (end) => page.requests.filter((r) => r.method === 'POST' && r.url.pathname.endsWith(end));
  const menu = (row) => page.run(`document.querySelectorAll('.aie-menu-trigger')[${row}].click()`);
  const item = (label) => `[...document.querySelectorAll('[role=menuitem]')].find((e) => e.textContent === ${JSON.stringify(label)})`;
  await menu(1);
  await page.until(item('Force re-run'));
  assert.equal(await page.run(`${item('Force re-run')}.disabled`), true); // still running
  await menu(1);
  await page.until("!document.querySelector('.aie-menu')");

  await menu(0);
  await page.until("document.activeElement?.getAttribute('role') === 'menuitem'");
  await page.run("document.activeElement.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }))");
  await page.until("!document.querySelector('.aie-menu') && document.activeElement.classList.contains('aie-menu-trigger')");
  await menu(0);
  await page.run(`${item('Force re-run')}.click()`);
  await page.until(shows('Force re-run?'));
  assert.match(await page.text(), /All 6 students[\s\S]*already have a report[\s\S]*No email is sent/);
  await page.click('Cancel');
  await page.until("!document.querySelector('.aie-modal')");
  assert.equal(sent('/force-rerun').length, 0);

  await menu(0);
  await page.run(`${item('Force re-run')}.click()`);
  // The default evaluator has no profile for this subject. Nothing else is taken instead: a person has to choose.
  const rerunButton = "[...document.querySelectorAll('.aie-modal-foot button')].at(-1)";
  const rerunSelect = "document.querySelector('.aie-modal .aie-evaluator select')";
  await page.until(`${rerunSelect}?.options.length === 5`);
  assert.deepEqual(await page.run(`[${rerunSelect}.value, ${rerunSelect}.selectedOptions[0].text, ${rerunButton}.disabled]`), ['', 'Choose an evaluator', true]);
  await page.set(rerunSelect, 'V1');
  await page.until(`!${rerunButton}.disabled`);
  // Two quick clicks send one request, and a refusal stays visible in the box.
  await page.run("(() => { const b = [...document.querySelectorAll('.aie-modal-foot button')].at(-1); b.click(); b.click(); })()");
  await page.until("document.querySelector('.aie-modal')?.innerText.includes('already queued')");
  assert.equal(sent('/force-rerun').length, 1);
  refuse = false;
  await page.click('Re-run all students');
  await page.until(`${shows('Re-run with V1 queued for 6 students. No email will be sent.')} && ${shows('Run 2')}`);
  assert.deepEqual(sent('/force-rerun').at(-1).body, { evaluator: 'V1' });

  await page.run("[...document.querySelectorAll('.aie-report-item button')].find((b) => b.textContent === 'Re-run').click()");
  await page.until(shows('N290001 will be evaluated again'));
  await page.set(rerunSelect, 'V1');
  await page.click('Re-run 1 student');
  await page.until("!document.querySelector('.aie-modal')");
  assert.deepEqual(sent('/force-rerun').at(-1).body, { evaluator: 'V1', students: [{ workId: 11, studentId: 'N290001' }] });
  // The list loads again and gets a new first row. Only then is the place of a row certain.
  await page.until("document.querySelectorAll('.aie-jobs tbody tr').length === 4");

  await menu(await page.run("[...document.querySelectorAll('.aie-jobs tbody tr')].findIndex((r) => r.innerText.includes('3 skipped'))"));
  await page.run(`${item('Export evaluation ZIP')}.click()`);
  await page.until(shows('Download ZIP'));
  assert.match(await page.text(), /all files that the student handed in/);
  await page.click('Download ZIP');
  await page.until(shows('Evaluation ZIP downloaded.'));
  assert.deepEqual(sent('/ai-evaluations/export').at(-1).body, { jobId: 'done' });
});

test('AI evaluation time report: the job, each submission, and what was tried again', { skip }, async () => {
  const start = Date.parse('2026-01-15T10:00:10Z');
  const job = { id: 'timed', createdAt: '2026-01-15T10:00:00Z', startedAt: '2026-01-15T10:00:10Z', finishedAt: '2026-01-15T10:05:25Z', status: 'COMPLETED', workIds: [11],
    totalStudents: 1, reportCount: 1, skipped: 0, failed: 0, canRetry: false, canRerun: true, runNo: 1, silent: true, notification: 'NOT_SENT', message: '', evaluator: 'V2',
    evaluatorName: 'V2.2', workMeta: [{ workId: 11, courseName: LAB.labName, weekNumber: 1, sectionName: '1', branch: 'CSE' }] };
  const old = { ...job, id: 'old', startedAt: null, finishedAt: null };
  const events = [
    { at: start, step: 'ocr_page', page: 1, seconds: 2, result: 'ok' }, { at: start, step: 'ocr', seconds: 3 },
    { at: start + 9000, step: 'evaluation', seconds: 100 },
    { at: start + 14000, step: 'model', stage: 'evaluator', attempt: 1, seconds: 10, result: 'failed_checks', problems: 2, output: 100 },
    { at: start + 25000, step: 'model', stage: 'evaluator', attempt: 2, seconds: 75.4, result: 'ok', output: 200 }];
  await open('/admin/academics?tab=ai-export', 'ADMIN', (url) => {
    if (url.pathname.endsWith('/timed/times')) return { ...job, recorded: true, starts: 1, waitedSeconds: 10, workedSeconds: 315, elapsedSeconds: 325,
      steps: [{ at: start, step: 'gpu_wait', seconds: 4 }], students: [{ workId: 11, studentId: 'N290001', status: 'EVALUATED', startedAt: start, finishedAt: start + 109000,
        totalSeconds: 103, ocrSeconds: 3, ocrPages: 1, ocrReused: false, secondReadingSeconds: 0, evaluationSeconds: 100, modelSeconds: 85.4, modelCalls: 2, retries: 1,
        retrySeconds: 75.4, outputTokens: 300, otherSeconds: 14.6, stages: [{ stage: 'evaluator', calls: 2, retries: 1, seconds: 85.4 }], events }] };
    if (url.pathname.endsWith('/old/times')) return { ...old, recorded: false, starts: 1, waitedSeconds: null, workedSeconds: null, elapsedSeconds: null, steps: [], students: [] };
    if (url.pathname.endsWith('/ai-evaluations')) return [job, old];
    return evaluation(url);
  });
  await page.until(shows('Evaluation Reports'));
  await page.click('Evaluation Reports');
  await page.until(shows('took 5 min 15 s'));
  const report = async (row) => {
    await page.run(`document.querySelectorAll('.aie-menu-trigger')[${row}].click()`);
    await page.until("[...document.querySelectorAll('[role=menuitem]')].some((e) => e.textContent === 'Time report')");
    await page.run("[...document.querySelectorAll('[role=menuitem]')].find((e) => e.textContent === 'Time report').click()");
  };
  const text = () => page.run("document.querySelector('.aie-modal').innerText");
  await report(0);
  await page.until(shows('Steps for the whole evaluation'));
  assert.match(await text(), /Created[\s\S]*Started[\s\S]*Finished[\s\S]*10 s[\s\S]*5 min 15 s[\s\S]*5 min 25 s/);
  assert.match(await text(), /N290001[\s\S]*OCR 3 s · Model 1 min 25 s · tried again 1×\s+1 min 43 s/);
  await page.run("document.querySelector('.aie-times-body details').open = true");
  await page.until(shows('Step by step'));
  assert.match(await text(), /3 s · 1 page[\s\S]*1 min 25 s · 2 calls[\s\S]*1 time · 1 min 15 s/);
  assert.match(await text(), /Marks and report · 100 tokens\s+10 s\s+Not accepted: 2 problems\s+15:30:35\s+Marks and report · tried again \(2\) · 200 tokens/);
  await page.run("(() => { window.saved = []; URL.createObjectURL = (blob) => { blob.text().then((t) => window.saved.push(t)); return 'blob:none'; }; HTMLAnchorElement.prototype.click = () => {}; })()");
  await page.click('Download (CSV)');
  await page.until('window.saved.length === 1');
  assert.match(await page.run('window.saved[0]'), /N290001,"?.*week 1"?,.*Marks and report · tried again \(2\),75\.4,,,200,Accepted/);
  await page.run("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
  await page.until("!document.querySelector('.aie-modal')");
  await report(1);
  await page.until(shows('were not kept for this evaluation'));
  assert.match(await text(), /Started\s+Not recorded/);
});

test('evaluator V2: chosen on purpose, v0 by default, shown on jobs and reports', { skip }, async () => {
  let v2Profile = null;
  const job = { id: 'two', createdAt: '2026-01-15T10:00:00Z', status: 'PARTIAL', workIds: [11], totalStudents: 2, reportCount: 1, skipped: 1, failed: 0,
    canRetry: false, canRerun: true, runNo: 1, silent: true, notification: 'NOT_SENT', message: '', evaluator: 'V2', evaluatorName: 'V2.1',
    workMeta: [{ courseName: LAB.labName, weekNumber: 1, sectionName: '1', branch: 'CSE', v2Profile: 'Web Technologies' }] };
  const answer = (url, method) => {
    const path = url.pathname;
    if (path.endsWith('/force-rerun')) return { id: 'x', studentCount: 2, leftOut: 0, evaluator: 'V2' };
    if (path.endsWith('/two/report')) return url.searchParams.get('view') === 'ocr' ? { evaluator: 'V2.1', text: 'read from <b>page</b> one' } : { evaluator: 'V2.1', html: `<html><body><p>page for ${url.searchParams.get('view')}</p><script>parent.hacked = 1</script></body></html>` };
    if (path.endsWith('/ai-evaluations/two')) return { ...job, reportPages: { '11/N290001': ['faculty', 'student', 'ocr'], '11/N290002': ['ocr'] }, results: [
      { workId: 11, studentId: 'N290001', handinId: 5, revision: 1, status: 'DRAFT', message: 'Draft' },
      { workId: 11, studentId: 'N290002', handinId: 6, revision: 1, status: 'NEEDS_REVIEW', message: 'V2 cannot read this file type: .zip.' }] };
    if (path.endsWith('/ai-evaluations')) return method === 'POST' ? { id: 'two', status: 'QUEUED', studentCount: 1, evaluator: 'V2' } : [job];
    const value = evaluation(url);
    if (path.endsWith('/student-statuses')) value.weekMeta.v2Profile = v2Profile;
    return value;
  };
  const select = "document.querySelector('.aie-evaluator select')";
  const option = (id) => `[...${select}.options].find((o) => o.value === '${id}')`;
  // Without a profile neither v0 nor V2 can be chosen, and nothing is chosen for the person.
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(shows('N290001'));
  await page.until(`${select}?.options.length === 5`);
  assert.deepEqual(await page.run(`[${select}.value, ${option('V0')}.disabled, ${option('V2')}.disabled, ${option('V1')}.disabled]`), ['', true, true, false]);
  await page.until(shows('v0.4 has no profile for this subject'));
  assert.equal(await page.run("document.querySelector('.aie-sticky-bar .aie-send-btn').disabled"), true);

  v2Profile = 'Web Technologies';
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(`${select}?.value === 'V0'`);
  assert.deepEqual(await page.run(`[...${select}.options].map((o) => o.text)`), ['v0.4 – Context-Aware Evaluation', 'Legacy – Existing Evaluation (V2.2)', 'Legacy – V1', 'Legacy – V3 (Gemini + Qwen)']);
  await page.set(select, 'V2');
  await page.until(shows('Set for this subject'));
  await page.run("document.querySelector('.aie-sticky-bar .aie-send-btn').click()");
  await page.until(shows('No email is sent.'));
  await page.run("[...document.querySelectorAll('.aie-modal-foot button')].at(-1).click()");
  await page.until("!document.querySelector('.aie-modal')");
  const sent = (end) => page.requests.filter((r) => r.method === 'POST' && r.url.pathname.endsWith(end)).at(-1).body;
  assert.equal(sent('/ai-evaluations').evaluator, 'V2');
  assert.equal(sent('/ai-evaluations').assignments[0].manual, '');

  await page.run("[...document.querySelectorAll('.aie-tab')].at(-1).click()");
  await page.until(shows('1 generated · 1 need review'));
  await page.click('View Results');
  await page.until("document.querySelectorAll('.aie-report-item').length === 2");
  await page.run("document.querySelectorAll('.aie-report-item')[1].open = true");
  await page.until(shows('V2 cannot read this file type: .zip.'));
  assert.match(await page.text(), /N290001[\s\S]*Evaluator V2\.1/);
  for (const [button, view] of [['Faculty report', 'faculty'], ['Student report', 'student']]) {
    await page.run(`[...document.querySelectorAll('.aie-report-item button')].find((b) => b.textContent === '${button}').click()`);
    await page.until("document.querySelector('iframe.aie-pdf-frame')");
    assert.deepEqual(await page.run("(({ srcdoc, sandbox }) => [srcdoc.includes('page for " + view + "'), sandbox.length])(document.querySelector('iframe.aie-pdf-frame'))"), [true, 0]);
    assert.match(await page.run("document.querySelector('.aie-modal').innerText"), /Evaluator V2\.1[\s\S]*Draft/);
    await page.run("document.querySelector('[aria-label=\"Close report\"]').click()");
    await page.until("!document.querySelector('.aie-modal')");
  }
  await page.run("[...document.querySelectorAll('.aie-report-item')][1].querySelector('button.aie-btn-ghost:last-of-type') && [...document.querySelectorAll('.aie-report-item button')].filter((b) => b.textContent === 'OCR text')[1].click()");
  await page.until(shows('read from <b>page</b> one'));
  assert.match(page.requests.at(-1).url.search, /studentId=N290002&view=ocr/);
  await page.run("document.querySelector('[aria-label=\"Close report\"]').click()");
  assert.equal(await page.run('window.hacked'), undefined);

  await page.run("document.querySelector('.aie-menu-trigger').click()");
  await page.run("[...document.querySelectorAll('[role=menuitem]')][0].click()");
  await page.until(shows('Force re-run?'));
  const again = "document.querySelector('.aie-modal .aie-evaluator select')";
  assert.equal(await page.run(`${again}.value`), 'V0');
  await page.set(again, 'V2');
  await page.click('Re-run all students');
  await page.until(shows('Re-run with V2.2 queued for 2 students.'));
  assert.deepEqual(sent('/force-rerun'), { evaluator: 'V2' });
});

test('evaluator v0: sent when nobody chose, and the default comes from the portal', { skip }, async () => {
  let versions = VERSIONS;
  const answer = (url, method) => {
    if (url.pathname.endsWith('/ai-evaluations/versions')) return versions || fail();
    if (url.pathname.endsWith('/ai-evaluations')) return method === 'POST' ? { id: 'zero', status: 'QUEUED', studentCount: 1, evaluator: 'V0' } : [];
    const value = evaluation(url);
    if (url.pathname.endsWith('/student-statuses')) value.weekMeta.v2Profile = 'Web Technologies';
    return value;
  };
  const select = "document.querySelector('.aie-evaluator select')";
  const button = "document.querySelector('.aie-sticky-bar .aie-send-btn')";
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(`${select}?.value === 'V0' && !${button}.disabled`);
  await page.run(`${button}.click()`);
  await page.until("document.querySelector('.aie-confirm-grid')?.innerText.includes('v0.4')");
  await page.run("[...document.querySelectorAll('.aie-modal-foot button')].at(-1).click()");
  await page.until(shows('for AI evaluation with v0.4. No email will be sent.'));
  const sent = page.requests.filter((r) => r.method === 'POST' && r.url.pathname.endsWith('/ai-evaluations')).at(-1).body;
  assert.deepEqual([sent.evaluator, sent.assignments[0].manual], ['V0', '']);

  versions = { ...VERSIONS, defaultVersion: 'V2' }; // EVALUATION_DEFAULT_VERSION=legacy
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(`${select}?.value === 'V2'`);
  versions = null;
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(shows('The evaluators could not be loaded'));
  assert.equal(await page.run(`${button}.disabled`), true);
});

test('report viewer: what v0 knew is shown to faculty, and only an administrator can judge a relationship', { skip }, async () => {
  const draft = (jobId, evaluator, createdMs) => ({ jobId, createdMs, revision: 1, evaluator, state: 'WAITING', pages: ['faculty', 'student'],
    evaluation: { faculty_view: { attention_flags: [], evidence: [], viva_questions: [], experiments: [{ experiment_id: 'E1', title: 'Part', feedback: 'Fine', marks: { total: 80, dimensions: [] } }] },
      student_view: { overall_summary: 'Good', did_well: [], improve: [], next_steps: [] } } });
  const relation = (ref, text, status, linkId) => ({ ref, kind: 'RELATION', text, label: 'Academic relationship', source: 'Course profile', status, score: 0.8, thisWeek: true, linkId });
  const context = { state: 'DRAFT', ocrState: 'OK', ocrReused: true, codeFiles: 2, vectorState: 'OK', vectorCount: 1, graphState: 'OK', graphCount: 2, model: 'qwen3.5:9b', configVersion: 'v0 0.1, kit v2.2', finishedMs: 1768400000000,
    retrieval: { items: [{ ref: 'K1', kind: 'KNOWLEDGE', text: 'Write a <b>class</b>.', label: 'Lab manual, page 1', source: 's', status: 'VERIFIED', score: 0.83, thisWeek: true, linkId: null },
      relation('G1', 'Week 1 → covers → Loops', 'INFERRED', 7), relation('G2', 'Week 1 → covers → Classes', 'VERIFIED', null)], earlier: [{ week: 0, feedback: 'Explain your loops.', practice: ['Loops'] }] },
    trace: { ocr: { pages: 3 }, code: [{ name: 'Main.java', language: 'Java', lines: 1 }, { name: 'a.ipynb', language: 'Jupyter notebook', cells: 4 }], use: { uses: { K1: ['E1 D2'] } },
      evidence: [{ experiment: 'E1', dimension: 'D1', name: 'Completion', evidence: [{ id: 'E1', place: 'Main.java, line 1', finding: 'Prints the sum' }] }, { experiment: 'E1', dimension: 'D2', name: 'Method', evidence: [] }] } };
  let known = context;
  const answer = (url) => {
    const path = url.pathname;
    if (path.endsWith('/submissions/filters')) return CHOICES;
    if (path.endsWith('/submissions/students')) return { rows: [{ ...work('N290001', 11), aiDraft: true }], totalRows: 1, page: 0, size: 25, totalPages: 1 };
    if (path.endsWith('/ai-drafts/context')) return known || fail();
    if (path.endsWith('/ai-drafts/page')) return { html: '<p>page</p>' };
    if (path.endsWith('/ai-drafts')) return { drafts: [draft('zero', 'v0.2', 2), draft('old', 'V2.2', 1)], held: null, canDecide: false, handin: { version: 0, revision: 1, files: [] }, evaluationReport: null };
    return {};
  };
  const panel = "document.querySelector('.context-panel')";
  const start = async (role) => {
    await open('/submissions', role, answer);
    await page.until(shows('N290001'));
    await page.run("document.querySelector('.sub-st-expand-btn').click()");
    await page.until("document.querySelector('.expanded-week-card')");
    await page.click('View Report');
    await page.until("document.querySelector('.lv-more')");
  };
  const show = async () => {
    await page.set("document.querySelector('.lv-more')", 'context');
    await page.until(panel);
  };
  const asked = () => page.requests.filter((r) => r.url.pathname.endsWith('/ai-drafts/context')).length;
  await start('ADMIN');
  assert.match(await page.run("document.querySelector('.lv-run').innerText"), /v0\.2/);
  assert.equal(asked(), 0); // only when somebody opens it
  await show();
  await page.until(`${panel}.querySelector('.context-body')`);
  const text = await page.run(`${panel}.innerText`);
  for (const part of [/All pages were read, 3 pages\. The stored text was used again\./, /Main\.java · Java · 1 line/, /a\.ipynb · Jupyter notebook · 4 cells/, /Course knowledge \(pgvector\)\s+Found 1/, /83% similar/,
    /Found by a program, 80%/, /Verified/, /Main\.java, line 1: Prints the sum/, /None\. Check this mark yourself\./, /Week 0: Explain your loops\. To practise: Loops\./]) assert.match(text, part);
  await page.run(`${panel}.querySelector('.context-item summary').click()`);
  await page.until(`${panel}.innerText.includes('Write a <b>class</b>.') && ${panel}.innerText.includes('E1 D2')`);
  assert.equal(await page.run(`${panel}.querySelectorAll('.context-decide').length`), 1);
  await page.click('Confirm');
  await page.until(shows('This counts from the next evaluation.'));
  const decided = page.requests.filter((r) => r.method === 'POST').at(-1);
  assert.deepEqual([decided.url.pathname, decided.body], ['/api/academics/ai-evaluations/relationships/7', { status: 'VERIFIED' }]);
  // An evaluation of another version has no such panel.
  await page.set("document.querySelector('.lv-run select')", 'old');
  await page.until(`!${panel}`);

  // Teachers read. A search that is not set up is said so, and is no empty result.
  known = { ...context, vectorState: 'NOT_CONFIGURED', vectorCount: 0, retrieval: { ...context.retrieval, vectorReason: 'No embedding model is set, so semantic search is off.', items: context.retrieval.items.slice(1) } };
  await start('TEACHER');
  await show();
  await page.until(`${panel}.querySelector('.context-body')`);
  assert.match(await page.run(`${panel}.innerText`), /Not set up No embedding model is set/);
  assert.equal(await page.run(`${panel}.querySelectorAll('.context-decide').length`), 0);
  known = null;
  await start('TEACHER');
  await show();
  await page.until(`${panel}.querySelector('[role=alert] button')`);
});

test('evaluator V3: off with its reason, then stages, saved text, retry of one stage and the comparison', { skip }, async () => {
  const reason = 'V3 is waiting for billing.';
  let off = reason;
  let job = { id: 'three', createdAt: '2026-01-15T10:00:00Z', startedAt: '2026-01-15T10:00:05Z', finishedAt: '2026-01-15T10:05:05Z', status: 'PARTIAL', workIds: [11], totalStudents: 3, reportCount: 1,
    skipped: 0, failed: 2, canRetry: true, canRerun: true, runNo: 1, silent: true, notification: 'NOT_SENT', message: '', evaluator: 'V3', evaluatorName: 'V3',
    config: { ocrProvider: 'Gemini API', ocrModel: 'gemini-test', evaluationModel: 'qwen3.5:9b' }, workMeta: [{ courseName: LAB.labName, weekNumber: 1, sectionName: '1', branch: 'CSE', v2Profile: 'Web Technologies' }] };
  const student = (id, more) => ({ workId: 11, studentId: id, ocrState: 'COMPLETED', evaluationState: 'COMPLETED', outcome: 'EVALUATED', stage: '', message: '', ocrWaitSeconds: 1, pdfSeconds: 0.2, ocrSeconds: 12.5,
    ocrReused: false, evaluationWaitSeconds: 3, evaluationSeconds: 250, evaluationAttempts: 1, pages: { all: 2, read: 2, unread: 0, failed: 0 }, gemini: { requests: 3, retries: 1, inputTokens: 2000, outputTokens: 400 },
    modelStages: [{ stage: 'code_reader', calls: 1, retries: 0, seconds: 40 }, { stage: 'evaluator', calls: 1, retries: 0, seconds: 90 }], modelRetries: 0, reportSeconds: 0.4,
    skippedStages: ['PaddleOCR', 'Qwen page reading'], ocrStartedAt: '2026-01-15T10:00:05Z', reportSavedAt: '2026-01-15T10:05:00Z', ...more });
  const students = [student('N290001'),
    student('N290002', { ocrState: 'FAILED', evaluationState: 'WAITING_FOR_OCR', outcome: 'FAILED', message: 'Gemini was overloaded. 1 of 2 pages were read and are kept.', pages: { all: 2, read: 1, unread: 0, failed: 1 }, evaluationSeconds: null, reportSavedAt: null, modelStages: [], reportSeconds: null }),
    student('N290003', { evaluationState: 'FAILED', outcome: 'FAILED', message: 'The evaluation stopped on the workstation.' })];
  const answer = (url, method) => {
    const path = url.pathname;
    if (path.endsWith('/three/progress')) return { id: 'three', ocr: { COMPLETED: 2, FAILED: 1 }, evaluation: { COMPLETED: 1, FAILED: 1, WAITING_FOR_OCR: 1 }, students };
    if (path.endsWith('/three/extraction')) return { provider: 'Gemini API', model: 'gemini-test', state: 'COMPLETED', pageCount: 2, pages: [
      { page: 1, state: 'OK', blocks: [{ kind: 'code', text: 'if a => b:\n    prnt("<b>x</b>")' }], unclear: ['line 2: the last sign'] }, { page: 2, state: 'UNREAD', blocks: [], unclear: [] }] };
    if (path.endsWith('/three/retry')) { job = { ...job, status: 'RUNNING' }; return { id: 'three', studentCount: 1, evaluator: 'V3' }; }
    if (path.endsWith('/ai-exports/filters')) return { sessionYears: [], semesters: [], branches: [], years: [], courses: [], sections: [], works: [] };
    if (path.endsWith('/ai-exports/preview')) return { snapshotHash: 'h', totals: { submittedCount: 1 }, rows: [{ workId: 11, weekNumber: 1, weekTitle: 'Week 1', courseName: LAB.labName, submittedCount: 1, manualAvailable: true }] };
    if (path.endsWith('/comparison')) return [{ evaluatorName: 'V2.2', submissions: 4, reports: 3, needReview: 1, failed: 0, failurePercent: 0, averageSeconds: 956, fastestSeconds: 900, slowestSeconds: 1222, averageOcrSeconds: 560, averageEvaluationSeconds: 396, retries: 2, measured: 3, reusedReadings: 1 }];
    if (path.endsWith('/ai-evaluations')) return method === 'POST' ? { id: 'three', status: 'QUEUED', studentCount: 1, evaluator: 'V3' } : [job];
    const value = evaluation(url);
    if (path.endsWith('/student-statuses')) Object.assign(value.weekMeta, { v2Profile: 'Web Technologies', v3Unavailable: off });
    return value;
  };
  const select = "document.querySelector('.aie-evaluator select')";
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  const third = `[...(${select}?.options || [])].find((o) => o.value === 'V3')`;
  await page.until(`${select}?.value === 'V0'`);
  assert.equal(await page.run(`${third}.disabled`), true);
  assert.match(await page.text(), new RegExp(reason));

  // The setup under Export ZIP asks as well, and does not offer V3 before the answer.
  await page.click('Export');
  await page.until(shows('Evaluate selected (1)'));
  await page.click('Evaluate selected (1)');
  await page.until(`document.querySelector('.aie-v3-off')?.textContent === ${JSON.stringify(reason)}`);
  assert.equal(await page.run(`${third}.disabled`), true);

  off = null;
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(`${third}?.disabled === false`);
  await page.set(select, 'V3');
  await page.run("document.querySelector('.aie-sticky-bar .aie-send-btn').click()");
  await page.until(shows('sends the pages of each record to Google'));
  await page.run("[...document.querySelectorAll('.aie-modal-foot button')].at(-1).click()");
  await page.until("!document.querySelector('.aie-modal')");
  const sent = (end) => page.requests.filter((r) => r.method === 'POST' && r.url.pathname.endsWith(end)).at(-1).body;
  assert.equal(sent('/ai-evaluations').evaluator, 'V3');

  await page.run("[...document.querySelectorAll('.aie-tab')].at(-1).click()");
  await page.until(shows('1 generated · 2 failed'));
  await page.click('Progress');
  await page.until("document.querySelectorAll('.aie-modal .aie-report-item').length === 3");
  const modal = () => page.run("document.querySelector('.aie-modal').innerText");
  assert.match(await modal(), /OCR provider: Gemini API \(gemini-test\) · Evaluation model: qwen3\.5:9b/);
  assert.match(await modal(), /0 waiting · 0 working · 2 done · 1 failed/);
  assert.match(await modal(), /5 min/);
  await page.run("document.querySelectorAll('.aie-modal .aie-report-item').forEach((d) => { d.open = true })");
  assert.match(await modal(), /PaddleOCR, Qwen page reading: SKIPPED/);
  assert.match(await modal(), /1 of 2 pages were read and are kept/);
  await page.click('Show the text');
  await page.until(shows('Gemini could not read this page. It does not count as missing work.'));
  assert.equal(await page.run("document.querySelector('.aie-v3-page pre').textContent"), 'if a => b:\n    prnt("<b>x</b>")');
  await page.run("document.querySelector('[aria-label=\"Close text read by gemini\"]').click()");
  await page.click('Evaluate again (keeps the text)');
  await page.until(shows('1 student queued again.'));
  assert.deepEqual(sent('/three/retry'), { stage: 'EVALUATION', students: [{ workId: 11, studentId: 'N290003' }] });
  await page.click('Retry failed OCR');
  await page.until("!document.querySelector('.aie-v3-actions button:disabled')");
  assert.deepEqual(sent('/three/retry'), { stage: 'OCR' });
  await page.run("document.querySelector('[aria-label=\"Close v3 progress\"]').click()");
  await page.click('Compare versions');
  await page.until(shows('15 min 56 s'));
  assert.match(await modal(), /A faster version is not a better one/);
});

const names = Object.keys(FILES);
const openFile = async (name) => {
  await page.run(`document.querySelector('[title=${JSON.stringify(`View ${name}`)}]').click()`);
  await page.until("document.querySelector('.file-viewer')");
};
const body = "document.querySelector('.file-viewer .pdf-modal-body')";
const closeFile = async () => {
  await page.run("document.querySelector('[aria-label=\"Close preview\"]').click()");
  await page.until("!document.querySelector('.file-viewer')");
};
/** How much of a drawn page is dark, from 0 to 1. */
const dark = (index) => `(() => { const c = document.querySelectorAll('.file-viewer canvas')[${index}]; if (!c?.width) return 0;
  const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data; let n = 0;
  for (let i = 0; i < d.length; i += 4) if (d[i] < 128 && d[i + 3] > 128) n += 1; return n / (d.length / 4); })()`;

test('View shows every kind of uploaded file to a teacher, and nothing in a file runs', { skip }, async () => {
  const row = { ...work('N290001', 11), files: names.map((filename, i) => ({ id: 100 + i, filename })) };
  await open('/submissions', 'TEACHER', (url) => {
    const file = /\/files\/(\d+)$/.exec(url.pathname);
    if (file) return FILES[names[file[1] - 100]];
    if (url.pathname.endsWith('/submissions/filters')) return CHOICES;
    if (url.pathname.endsWith('/submissions/students')) return { rows: [row], totalRows: 1, page: 0, size: 25, totalPages: 1 };
    if (url.pathname.endsWith('/history')) return [];
    if (url.pathname.endsWith('/ai-drafts')) return { drafts: [], held: null };
    return {};
  });
  await page.until(shows('N290001'));
  await page.run("document.querySelector('.sub-st-expand-btn').click()");
  await page.until("document.querySelectorAll('.submitted-file').length === " + names.length);
  const expected = {
    'main.c': ['#include <stdio.h>', 'return 0;'], 'Program 1 (final).py': ['print("<b>area</b>")'], 'index.html': ['<h1 onclick="hacked()">Synthetic heading</h1>'],
    'notes.txt': ['Saved by an old editor: café'], 'analysis.ipynb': ['# Synthetic title', 'Code [3]', 'print(41 + 1)', '42', 'Synthetic error'],
    'report.docx': ['First paragraph', 'Second'], 'slides.pptx': ['Early slide', 'Last slide'], 'marks.xlsx': ['Total', '42'],
    'broken.pdf': ['Preview not available', 'damaged'], 'not really.pdf': ['not a PDF, although its name says so'], 'old.doc': ['older Office format', 'Download instead'],
  };
  for (const [name, texts] of Object.entries(expected)) {
    await openFile(name);
    for (const text of texts) await page.until(`${body}.innerText.includes(${JSON.stringify(text)})`, `${name}: ${text}`);
    assert.equal(page.requests.at(-1).url.pathname, `/api/academics/files/${100 + names.indexOf(name)}`);
    assert.match(await page.run("document.querySelector('.file-viewer .pdf-modal-header').innerText"), /N290001 · Student N290001/);
    await closeFile();
  }
  await openFile('main.c');
  await page.until("document.querySelector('.file-viewer .code-word')");
  assert.deepEqual(await page.run("[...document.querySelectorAll('.file-viewer .code-word')].map((e) => e.textContent)"), ['int', 'return']);
  assert.equal(await page.run("document.querySelectorAll('.file-line').length"), 5);
  // Another file of the same submission, chosen in the window.
  await page.set("document.querySelector('.file-viewer select')", String(100 + names.indexOf('record.pdf')));
  await page.until(`${dark(0)} > 0.005`, 'the text of the first page is drawn');
  assert.match(await page.run(`${body}.innerText`), /2 pages/);
  await page.until(`${dark(1)} > 0.005`, 'the text of the second page is drawn');
  await closeFile();
  await openFile('scan.pdf');
  await page.until(`${dark(0)} > 0.3 && ${dark(0)} < 0.4`, 'the scanned square is drawn');
  await closeFile();
  await openFile('analysis.ipynb');
  await page.until("document.querySelector('.file-notebook img')?.naturalWidth === 1");
  await closeFile();
  await openFile('dot.png');
  await page.until("document.querySelector('.file-pages img')?.naturalWidth === 1");
  await closeFile();
  await openFile('project.zip');
  await page.until(shows('2 files in this ZIP'));
  await page.run("document.querySelector('[aria-label=\"View src/Main.java\"]').click()");
  await page.until("document.querySelector('.file-viewer .code-comment')?.textContent === '/* synthetic */'");
  await page.click('All files of the ZIP');
  await page.until(shows('2 files in this ZIP'));
  await page.run("document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))");
  await page.until("!document.querySelector('.file-viewer')");
  assert.equal(await page.run('window.hacked'), undefined);
  assert.equal(await page.run("Boolean(document.querySelector('.sub-st-detail-inner'))"), true); // the row stays open
});

test('View works for the files of both systems in the administrator list', { skip }, async () => {
  const entry = (id, source, files) => ({ id, source, studentId: `N29000${id}`, userName: `Person ${id}`, week: 1, courseName: LAB.labName, sessionYear: 2026, semester: 2,
    branch: 'CSE', year: 'E1', section: '1', version: 1, updatedAt: '2026-01-15T10:00:00Z', reviewed: false, files });
  let refuse = false;
  await open('/admin', 'ADMIN', (url) => {
    const path = url.pathname;
    if (path.includes('/files/')) { if (refuse) throw Object.assign(new Error('You cannot open this file.'), { status: 403 }); return path.startsWith('/api/submissions/') ? FILES['index.html'] : FILES['main.c']; }
    if (/submissions$/.test(path)) return { submissions: [entry(1, 'LAB', [{ id: 7, originalFilename: 'main.c' }]), entry(2, 'DIRECT', [{ id: 7, originalFilename: 'index.html' }])], totalItems: 2, totalFiles: 2 };
    return path.endsWith('/filters') ? {} : [];
  });
  const tab = "[...document.querySelectorAll('.admin-tab-btn')].find((b) => /Submissions/.test(b.textContent))";
  await page.until(tab);
  await page.run(`${tab}.click()`);
  await page.until(shows('N290001'));
  for (const [label, path, text] of [['View main.c of N290001', '/api/academics/files/7', 'return 0;'], ['View index.html of N290002', '/api/submissions/2/files/7', 'Synthetic heading']]) {
    await page.run(`document.querySelector('[aria-label="${label}"]').click()`);
    await page.until(`document.querySelector('.file-code')?.innerText.includes('${text}')`);
    assert.equal(page.requests.at(-1).url.pathname, path);
    assert.match(await page.run("document.querySelector('.file-viewer .pdf-modal-subtitle').innerText"), new RegExp(label.slice(-7)));
    await closeFile();
  }
  refuse = true;
  await page.run("document.querySelector('[aria-label=\"View main.c of N290001\"]').click()");
  await page.until(shows('You cannot open this file.'));
  assert.equal(await page.run('window.hacked'), undefined);
});

const FAST = 'const every = setInterval; window.setInterval = (run, ms) => every(run, ms >= 60000 ? 200 : ms);'; // a minute passes quickly

test('a finished evaluation appears for the teacher by itself, with its report pages and the OCR text', { skip }, async () => {
  let done = false;
  let broken = false;
  const faculty = { experiments: [{ experiment_id: 'E1', title: 'Part', feedback: 'Fine', marks: { total: 80, dimensions: [] } }], evidence: [], viva_questions: [] };
  const draft = { jobId: 'j1', createdMs: 1768400000001, revision: 1, evaluator: 'V2.1', state: 'WAITING', pages: ['faculty', 'student', 'ocr'],
    evaluation: { faculty_view: faculty, student_view: { overall_summary: 'Good', did_well: [], improve: [], next_steps: [] } } };
  const answer = (url) => {
    const path = url.pathname;
    if (path.endsWith('/submissions/filters')) return CHOICES;
    if (path.endsWith('/submissions/students')) {
      if (broken) fail();
      const count = url.searchParams.get('status') === 'AI_DRAFT' && !done ? 0 : 1;
      return { rows: count ? [{ ...work('N290001', 11), aiDraft: done }] : [], totalRows: count, page: 0, size: 25, totalPages: 1 };
    }
    if (path.endsWith('/history')) return [{ id: 5, revision: 1, version: 0, submitted: 1768400000000, late: false, marks: null, feedback: null, files: [{ id: 1, filename: 'main.c' }] }];
    if (path.endsWith('/ai-drafts/page')) return url.searchParams.get('view') === 'ocr' ? { evaluator: 'V2.1', text: 'read from page one' } : { evaluator: 'V2.1', html: `<p>page for ${url.searchParams.get('view')}</p>` };
    if (path.endsWith('/ai-drafts')) return done ? { drafts: [draft], held: null, canDecide: true, handin: { version: 0, marks: null }, evaluationReport: null }
      : { drafts: [], canDecide: true, handin: { version: 0 }, held: { jobId: 'j0', createdMs: 1768400000000, evaluator: 'V2.1', message: 'Two pages could not be read.', pages: ['ocr'] } };
    if (path.endsWith('/evaluations/grid')) return grid(2, false);
    return {};
  };
  await open('/submissions', 'TEACHER', answer, FAST);
  await page.until(shows('N290001'));
  await page.run("document.querySelector('.sub-st-expand-btn').click()");
  await page.until(shows('Two pages could not be read.'));
  await page.until("document.querySelector('.academic-history textarea')");
  await page.set("document.querySelector('.academic-history textarea')", 'typed before the report came');
  done = true;
  await page.until("document.querySelector('.sub-st-ai-draft')");
  await page.until("document.querySelector('.expanded-week-card .total-metric')?.innerText.includes('80 / 100')");
  assert.equal(await page.run("document.querySelector('.academic-history textarea').value"), 'typed before the report came');
  // A short failure in the background changes nothing on the page.
  broken = true;
  await sleep(700);
  assert.match(await page.text(), /N290001/);
  assert.doesNotMatch(await page.text(), /Synthetic failure/);
  broken = false;
  await page.click('View Report');
  for (const [button, view] of [[null, 'faculty'], ['Student report', 'student']]) { // the faculty report opens by itself
    if (button) await page.click(button);
    await page.until(`document.querySelector('.lv-view.shown iframe.lab-report-frame')?.srcdoc.includes('page for ${view}')`);
    assert.equal(await page.run("document.querySelector('.lv-view.shown iframe.lab-report-frame').sandbox.length"), 0);
  }
  await page.set("document.querySelector('.lv-more')", 'ocr');
  await page.until(shows('read from page one'));
  const asked = page.requests.filter((r) => r.url.pathname.endsWith('/ai-drafts/page')).at(-1).url;
  assert.equal(asked.pathname, '/api/academics/weeks/11/ai-drafts/page');
  assert.deepEqual(Object.fromEntries(asked.searchParams), { studentId: 'N290001', jobId: 'j1', view: 'ocr' });
  await page.click('← Back'); // the list is as it was
  await page.until("document.querySelector('.academic-history textarea')?.value === 'typed before the report came'");

  // The dashboard says so too, and leads to exactly these reports.
  await page.close();
  done = false;
  await open('/teacher', 'TEACHER', answer, FAST);
  await page.until(shows('Term 2'));
  assert.doesNotMatch(await page.text(), /for your review/);
  done = true;
  await page.until(shows('1 AI report waits for your review.'));
  await page.click('Open reports');
  await page.until(shows('Student N290001'));
  const list = page.requests.filter((r) => r.url.pathname.endsWith('/submissions/students') && r.url.searchParams.get('size') === '25').at(-1).url.searchParams;
  assert.deepEqual([list.get('status'), list.get('sessionYear')], ['AI_DRAFT', null]);
});

/** A small portal with two classes. Mails are sent one at each request for the progress. */
const mailPortal = () => {
  const state = { mails: {}, batch: null, failing: 'N290002', posts: [] };
  const person = (number, extra) => ({ studentId: `N29000${number}`, name: `Synthetic Student ${number}`, email: `n29000${number}@example.test`, marks: `8${number} / 100`, checked: false,
    evaluatedMs: 1768400000000, problem: null, mail: null, mailError: null, mailMs: null, ...extra });
  const students = [person(1, { checked: true }), person(2), person(3), person(4, { marks: null }), person(5, { problem: 'A teacher rejected this report.' })];
  const list = () => students.map((student) => ({ ...student, ...state.mails[student.studentId] }));
  const lab = (labId, year, section, subject, weeks) => ({ labId, sessionYear: 2026, semester: 2, year, branch: 'CSE', section, subject, weeks });
  const week = (workId, number) => ({ workId, week: number, title: `Week ${number}`, ready: 4, sent: list().filter((student) => student.mail === 'SENT').length });
  const step = () => {
    const next = Object.keys(state.mails).find((id) => state.mails[id].mail === 'WAITING');
    if (!next) return;
    const failed = next === state.failing;
    state.mails[next] = failed ? { mail: 'FAILED', mailError: 'The email address was not accepted.' } : { mail: 'SENT', mailMs: 1768419200000 };
    state.batch[failed ? 'failedCount' : 'sentCount'] += 1;
    state.batch.pendingCount -= 1;
  };
  state.answer = (role) => (url, method, body) => {
    const path = url.pathname.replace('/api/email', '');
    if (path === '/status') return { configured: true };
    if (path === '/lab-reports') {
      const labs = [lab(1, 'E2', 'CSE-03', 'DSP', [week(11, 1), week(12, 2)]), lab(2, 'E2', 'CSE-04', 'WT', [week(21, 4)]), lab(4, 'E3', 'CSE-01', 'ML', [week(41, 1)])];
      return role === 'TEACHER' ? [...labs.slice(0, 2), lab(3, 'E2', 'CSE-05', 'WT', [])] : labs;
    }
    if (path === '/history') {
      const failed = url.searchParams.get('failedOnly') === 'true';
      const items = Object.entries(state.mails).map(([id, mail], index) => ({ id: index + 1, studentId: id, studentName: `Synthetic Student ${id.at(-1)}`, email: 'x@example.test',
        subject: `[RGUKT Lab Portal] DSP Week 1 report - ${id}`, status: mail.mail, errorMessage: mail.mailError, sentAt: '2026-01-15T10:00:00Z' })).filter((item) => !failed || item.status === 'FAILED');
      return { items, totalItems: items.length };
    }
    if (method === 'POST') state.posts.push([path, body]);
    if (/^\/retry\/\d+$/.test(path)) { state.mails[state.failing] = { mail: 'SENT', mailMs: 1768419200000 }; return {}; }
    if (path === '/batches/7') { step(); return { ...state.batch }; }
    if (path === '/batches/7/retry') {
      state.failing = '';
      for (const mail of Object.values(state.mails)) if (mail.mail === 'FAILED') mail.mail = 'WAITING';
      Object.assign(state.batch, { failedCount: 0, pendingCount: 1 });
      return { ...state.batch };
    }
    const [, , workId, student] = path.split('/');
    if (student) return { subject: 'DSP Week 1 report', attachment: 'Lab_Report.html', html: '<p>Dear student</p><script>parent.hacked = 1</script>' };
    if (method === 'POST') {
      for (const id of body.studentIds) state.mails[id] = { mail: 'WAITING' };
      state.batch = { id: 7, totalRecipients: body.studentIds.length, sentCount: 0, failedCount: 0, pendingCount: body.studentIds.length };
      return { ...state.batch };
    }
    return { leftToday: 250, week: { workId: Number(workId), week: 1, sessionYear: 2026, semester: 2, courseId: 1, subject: 'DSP', branch: 'CSE', year: 'E2', section: 'CSE-03', students: list() } };
  };
  return state;
};
const TICKED = "[...document.querySelectorAll('.send-students input:checked')].map((e) => e.closest('li').querySelector('small').textContent)";
const SEND_BUTTON = "document.querySelector('.send-bar .btn-primary')";

test('teachers send the reports of one of their classes: week, students, confirmation, progress, and the failed one again', { skip }, async () => {
  const portal = mailPortal();
  await open('/email-reports', 'TEACHER', portal.answer('TEACHER'));
  await page.until(shows('CSE-03'));
  assert.equal(await page.run("[...document.querySelectorAll('.send-class')].map((e) => e.disabled).join()"), 'false,false,true'); // the last class has nothing yet
  assert.equal(await page.run("document.querySelectorAll('.send-students').length"), 0);
  await page.click('CSE-03');
  await page.until(shows('Week 2')); // two weeks: the teacher chooses
  assert.equal(await page.run("document.querySelectorAll('.send-students').length"), 0);
  await page.click('Week 1');
  await page.until(shows('Synthetic Student 5'));
  assert.deepEqual(await page.run(TICKED), ['N290001', 'N290002', 'N290003', 'N290004']);
  assert.match(await page.text(), /A teacher rejected this report\./);

  // The mail can be read before it is sent, and nothing in it runs.
  await page.run("document.querySelector('.send-students .send-link').click()");
  await page.until("document.querySelector('.send-dialog iframe')?.getAttribute('sandbox') === ''");
  assert.equal(await page.run('window.hacked ?? null'), null);
  await page.click('Close');
  await page.until("!document.querySelector('.send-dialog')");

  await page.run("document.querySelectorAll('.send-students input')[3].click()");
  await page.set("document.querySelector('.send-message textarea')", 'See you on Monday');
  await page.until(`${SEND_BUTTON}.textContent === 'Send 3 reports'`);
  await page.click('Send 3 reports');
  await page.until("document.querySelector('.send-dialog')");
  assert.match(await page.run("document.querySelector('.send-dialog').innerText"), /CSE-03, DSP, week 1[\s\S]*not checked 2 of these marks yet[\s\S]*not final/);
  assert.equal(portal.posts.length, 0);
  await page.click('Cancel');
  await page.until("!document.querySelector('.send-dialog')");
  assert.equal(portal.posts.length, 0);
  await page.click('Send 3 reports');
  await page.click('Send now');
  await page.until(shows('2 sent, 1 failed.'));
  assert.deepEqual(portal.posts, [['/lab-reports/11', { studentIds: ['N290001', 'N290002', 'N290003'], message: 'See you on Monday', again: false }]]);
  await page.until(shows('Failed: The email address was not accepted.'));
  await page.until("document.querySelector('.send-week small').textContent === '2 of 4 sent'");
  assert.deepEqual(await page.run(TICKED), []);
  assert.equal(await page.run(`${SEND_BUTTON}.disabled`), true);

  await page.click('Try the failed ones again');
  await page.until(shows('3 reports sent.'));
  // Whoever has the report is left out, unless chosen on purpose.
  await page.click('Not sent (1)');
  await page.until(`${SEND_BUTTON}.textContent === 'Send 1 report'`);
  await page.click('All (4)');
  await page.click('Send 4 reports');
  await page.until(shows('3 students got this report before and will get it again.'));
  await page.click('Send now');
  await page.until(shows('4 reports sent.'));
  assert.equal(portal.posts.at(-1)[1].again, true);
});

test('administrators find a class by year, branch, class and subject, and see all sent mails', { skip }, async () => {
  const portal = mailPortal();
  await open('/email-reports', 'ADMIN', portal.answer('ADMIN'));
  await page.until(field('Year'));
  const options = (label) => page.run(`[...${field(label)}.options].map((o) => o.text).join()`);
  assert.equal(await options('Year'), 'Choose,E2,E3');
  assert.equal(await page.run(`${field('Class')}.disabled`), true);
  assert.equal(await page.run(`Boolean(${field('Term')})`), false); // only one term
  await page.set(field('Year'), 'E3');
  await page.until(shows('Synthetic Student 1')); // one branch, class, subject and week: all filled in
  await page.set(field('Year'), 'E2');
  await page.until("!document.querySelector('.send-students')");
  assert.equal(await options('Class'), 'Choose,CSE-03,CSE-04');
  await page.set(field('Class'), 'CSE-04');
  await page.until(`${field('Subject')}.value === 'WT' && ${shows('Synthetic Student 1')}`);
  assert.equal(page.requests.at(-1).url.pathname, '/api/email/lab-reports/21');

  Object.assign(portal.mails, { N290001: { mail: 'SENT' }, N290002: { mail: 'FAILED', mailError: 'The email address was not accepted.' } });
  await page.click('Sent mails');
  await page.until(shows('DSP Week 1 report - N290001'));
  await page.run("document.querySelector('.send-check input').click()");
  await page.until(`${shows('N290002')} && !${shows('N290001')}`);
  await page.click('Try again');
  await page.until(shows('No mail was found.'));
  assert.equal(portal.posts.at(-1)[0], '/retry/2');
  assert.equal(await page.run("document.querySelector('.send-more a').getAttribute('href')"), '/email-reports/more');
});

test('teachers and administrators change the name of a subject', { skip }, async () => {
  let name = 'Java Lab (26CS2181)';
  const lab = { id: 1, courseId: 9, name, sectionId: 4, branch: 'CSE', sessionYear: 2026, semester: 2, year: 'E1', section: '1', weekCount: 1, publishedCount: 1 };
  const answer = (url, method, sent) => {
    const path = url.pathname;
    if (path.endsWith('/lab-courses/9') && method === 'PATCH') {
      if (!sent.name.includes('(26CS2181)')) throw Object.assign(new Error('Keep the subject code (26CS2181) at the end of the name.'), { status: 400 });
      name = sent.name.trim();
      return {};
    }
    if (path.endsWith('/faculty/labs')) return [{ ...lab, name }];
    if (path.endsWith('/academics/labs/1')) return { lab: { ...lab, name }, weeks: [] };
    if (path.endsWith('/branches')) return [{ branch: 'CSE', sessionYear: 2026, semester: 2, students: 1 }];
    if (/\/academics\/20\d\d\/\d\/CSE$/.test(path)) return { sections: [{ id: 4, year: 'E1', section: '1', students: 1, registered: 1 }], courses: [{ id: 9, name }, { id: 10, name: 'Other' }], labs: [{ ...lab, name, faculty: [] }], weeks: [] };
    return [];
  };
  const box = "document.querySelector('.subject-name-form input')";
  for (const [path, role, next] of [['/teacher/labs/1', 'TEACHER', 'Java Programming (26CS2181)'], ['/admin/academics?view=labs&session=2026&semester=2&branch=CSE', 'ADMIN', 'Object Oriented Java (26CS2181)']]) {
    await open(path, role, answer);
    await page.until(shows(name));
    await page.until(shows('Edit subject name')); // the name can be on the page a moment before the button
    await page.click('Edit subject name');
    await page.until(box);
    assert.match(await page.text(), /all sections of this branch and semester[\s\S]*Keep the subject code \(26CS2181\)/);
    await page.set(box, 'Lost code');
    await page.click('Save name');
    await page.until(shows('Keep the subject code (26CS2181) at the end of the name.'));
    await page.set(box, next);
    await page.click('Save name');
    await page.until(`!${box} && ${shows(next)}`);
    const text = await page.text();
    assert.doesNotMatch(text, /Java Lab/);
    const patch = page.requests.filter((r) => r.method === 'PATCH').at(-1);
    assert.deepEqual([patch.url.pathname, patch.body], ['/api/academics/lab-courses/9', { name: next }]);
    if (role === 'TEACHER') assert.equal(await page.run("document.querySelector('.faculty-class-name').textContent"), next);
    await page.close();
  }
  page = null;
});

test('the finished website has no file type that nginx does not know', { skip }, async () => {
  const out = join(folder, 'dist');
  await build({ root: process.env.PORTAL_TEST_ROOT || fileURLToPath(new URL('..', import.meta.url)), envDir: fileURLToPath(new URL('.', import.meta.url)), logLevel: 'error', build: { outDir: out } });
  const assets = readdirSync(join(out, 'assets'));
  assert.deepEqual(assets.filter((name) => !/\.(js|css|svg|png|jpe?g|webp|woff2?|ttf)$/.test(name)), []);
  assert.ok(assets.some((name) => /^pdf\.worker.*\.js$/.test(name)));
  for (const name of ['wasm/jbig2.wasm', 'wasm/openjpeg.wasm', 'cmaps/UniJIS-UTF16-H.bcmap', 'standard_fonts/FoxitSerif.pfb']) {
    assert.ok(existsSync(join(out, 'pdfjs', name)), name);
  }
});
