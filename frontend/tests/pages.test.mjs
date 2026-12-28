// Runs the real pages in an installed Chrome or Edge: npm run test:pages
// Every request to the server is answered here. No backend, .env file, account or internet connection is used.
// PORTAL_BROWSER chooses another browser; PORTAL_TEST_ROOT another copy of the frontend.
import test, { after, beforeEach, afterEach } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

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

/** `answer(url, method, body)` returns the JSON of a request, a promise of it, or throws { status }. */
async function open(path, role, answer) {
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
      body: Buffer.from(JSON.stringify(data)).toString('base64'),
    }).catch(() => {}); // the page has given the request up
  };
  listeners.add(listen);
  await call('Page.enable');
  await call('Runtime.enable');
  await call('Fetch.enable', { patterns: [{ urlPattern: `${API}/*` }] });
  await call('Emulation.setDeviceMetricsOverride', { width: 1366, height: 900, deviceScaleFactor: 1, mobile: false });
  const user = { id: 1, name: 'Synthetic Person', email: 'person@example.test', role, enabled: true, emailVerified: true };
  await call('Page.addScriptToEvaluateOnNewDocument', { source: `localStorage.setItem('auth_token', ${JSON.stringify(token)}); localStorage.setItem('auth_user', ${JSON.stringify(JSON.stringify(user))});` });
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

const evaluation = (url, broken = () => false) => {
  if (url.pathname.endsWith('/submissions/filters')) return CHOICES;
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

test('AI evaluation jobs: true counts, forced re-run after a confirmation, and the evaluation ZIP', { skip }, async () => {
  const job = (id, more) => ({
    id, createdAt: '2026-01-15T10:00:00Z', status: 'PARTIAL', workIds: [11], workMeta: [{ courseName: LAB.labName, weekNumber: 1, sectionName: '1', branch: 'CSE' }],
    totalStudents: 6, reportCount: 1, skipped: 3, failed: 2, canRetry: true, canRerun: true, runNo: 1, silent: false, notification: 'SENT', message: '', evaluator: 'V1', ...more,
  });
  const jobs = [job('done'), job('busy', { status: 'RUNNING', canRetry: false, canRerun: false, message: 'Reading page 2' })];
  let refuse = true;
  await open('/admin/academics?tab=ai-export', 'ADMIN', (url, method) => {
    const path = url.pathname;
    if (path.endsWith('/force-rerun')) {
      if (refuse) throw Object.assign(new Error('Evaluation already queued or running'), { status: 409 });
      jobs.unshift(job('again', { status: 'QUEUED', canRetry: false, canRerun: false, runNo: 2, silent: true, notification: 'NOT_SENT', reportCount: 0, skipped: 0, failed: 0 }));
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
  await page.click('Re-run 1 student');
  await page.until("!document.querySelector('.aie-modal')");
  assert.deepEqual(sent('/force-rerun').at(-1).body, { evaluator: 'V1', students: [{ workId: 11, studentId: 'N290001' }] });

  await menu(await page.run("[...document.querySelectorAll('.aie-jobs tbody tr')].findIndex((r) => r.innerText.includes('3 skipped'))"));
  await page.run(`${item('Export evaluation ZIP')}.click()`);
  await page.until(shows('Download ZIP'));
  await page.run("document.querySelector('.aie-modal input[type=checkbox]').click()");
  await page.click('Download ZIP');
  await page.until(shows('Evaluation ZIP downloaded.'));
  assert.deepEqual(sent('/ai-evaluations/export').at(-1).body, { jobId: 'done', studentPdfs: true });
});

test('evaluator V2: chosen on purpose, V1 by default, shown on jobs and reports', { skip }, async () => {
  let v2Profile = null;
  const job = { id: 'two', createdAt: '2026-01-15T10:00:00Z', status: 'PARTIAL', workIds: [11], totalStudents: 2, reportCount: 1, skipped: 1, failed: 0,
    canRetry: false, canRerun: true, runNo: 1, silent: true, notification: 'NOT_SENT', message: '', evaluator: 'V2',
    workMeta: [{ courseName: LAB.labName, weekNumber: 1, sectionName: '1', branch: 'CSE', v2Profile: 'Web Technologies' }] };
  const answer = (url, method) => {
    const path = url.pathname;
    if (path.endsWith('/force-rerun')) return { id: 'x', studentCount: 2, leftOut: 0, evaluator: 'V2' };
    if (path.endsWith('/two/report')) return { evaluator: 'V2', html: `<html><body><p>page for ${url.searchParams.get('view')}</p><script>parent.hacked = 1</script></body></html>` };
    if (path.endsWith('/ai-evaluations/two')) return { ...job, reportPages: { '11/N290001': ['faculty', 'student'] }, results: [
      { workId: 11, studentId: 'N290001', handinId: 5, revision: 1, status: 'DRAFT', message: 'Draft' },
      { workId: 11, studentId: 'N290002', handinId: 6, revision: 1, status: 'NEEDS_REVIEW', message: 'V2 cannot read this file type: .zip.' }] };
    if (path.endsWith('/ai-evaluations')) return method === 'POST' ? { id: 'two', status: 'QUEUED', studentCount: 1, evaluator: 'V2' } : [job];
    const value = evaluation(url);
    if (path.endsWith('/student-statuses')) value.weekMeta.v2Profile = v2Profile;
    return value;
  };
  const select = "document.querySelector('.aie-evaluator select')";
  // A subject without a V2 profile cannot choose it.
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(shows('N290001'));
  await page.until(select);
  assert.deepEqual(await page.run(`[${select}.value, ${select}.options[1].disabled]`), ['V1', true]);

  v2Profile = 'Web Technologies';
  await open('/admin/academics?tab=ai-export&workId=11', 'ADMIN', answer);
  await page.until(`${select} && !${select}.options[1].disabled`);
  assert.equal(await page.run(`${select}.value`), 'V1');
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
  assert.match(await page.text(), /N290001[\s\S]*Evaluator V2/);
  for (const [button, view] of [['Faculty report', 'faculty'], ['Student report', 'student']]) {
    await page.run(`[...document.querySelectorAll('.aie-report-item button')].find((b) => b.textContent === '${button}').click()`);
    await page.until("document.querySelector('iframe.aie-pdf-frame')");
    assert.deepEqual(await page.run("(({ srcdoc, sandbox }) => [srcdoc.includes('page for " + view + "'), sandbox.length])(document.querySelector('iframe.aie-pdf-frame'))"), [true, 0]);
    assert.match(await page.run("document.querySelector('.aie-modal').innerText"), /Evaluator V2[\s\S]*Draft/);
    await page.run("document.querySelector('[aria-label=\"Close report\"]').click()");
    await page.until("!document.querySelector('.aie-modal')");
  }
  assert.equal(await page.run('window.hacked'), undefined);

  await page.run("document.querySelector('.aie-menu-trigger').click()");
  await page.run("[...document.querySelectorAll('[role=menuitem]')][0].click()");
  await page.until(shows('Force re-run?'));
  const again = "document.querySelector('.aie-modal .aie-evaluator select')";
  assert.equal(await page.run(`${again}.value`), 'V1');
  await page.set(again, 'V2');
  await page.click('Re-run all students');
  await page.until(shows('Re-run with V2 queued for 2 students.'));
  assert.deepEqual(sent('/force-rerun'), { evaluator: 'V2' });
});
