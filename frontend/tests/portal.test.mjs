// Runs with Node's own test runner: npm test. No browser, server or .env file is used.
import test, { after, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { fileURLToPath } from 'node:url';
import { createServer } from 'vite';

const API = 'http://localhost:8080';
const server = await createServer({
  root: fileURLToPath(new URL('..', import.meta.url)),
  envDir: fileURLToPath(new URL('.', import.meta.url)), // keeps private settings out of the tests
  server: { middlewareMode: true, hmr: false, ws: false, watch: null },
  optimizeDeps: { noDiscovery: true, include: [] },
  appType: 'custom',
  logLevel: 'error',
});
after(() => server.close());
const load = (path) => server.ssrLoadModule(path);

const stored = new Map();
globalThis.localStorage = {
  getItem: (key) => stored.get(key) ?? null,
  setItem: (key, value) => stored.set(key, String(value)),
  removeItem: (key) => stored.delete(key),
};
globalThis.window = new EventTarget();
globalThis.document = { hidden: false };

let calls;
let answer;
beforeEach(() => {
  calls = [];
  answer = () => Response.json({});
  stored.clear();
  document.hidden = false;
  globalThis.fetch = async (url, options = {}) => {
    calls.push({ url: String(url), method: options.method || 'GET', body: options.body && JSON.parse(options.body), headers: options.headers });
    return answer(String(url));
  };
});

test('sign-in sends the credentials and keeps the session', async () => {
  const { authService } = await load('/src/services/authService.js');
  answer = () => Response.json({ token: 'synthetic', user: { role: 'STUDENT' } });
  authService.saveAuth(await authService.login({ email: 'n1@example.test', password: 'pw' }));
  assert.deepEqual([calls[0].url, calls[0].method, calls[0].body], [`${API}/api/auth/login`, 'POST', { email: 'n1@example.test', password: 'pw' }]);
  assert.equal(authService.getAuthToken(), 'synthetic');
  await authService.logout();
  assert.equal(calls[1].url, `${API}/api/auth/logout`);
  assert.equal(calls[1].headers.Authorization, 'Bearer synthetic');
});

test('sign-in shows the server message, and a clear one without a connection', async () => {
  const { authService } = await load('/src/services/authService.js');
  answer = () => Response.json({ message: 'Invalid email or password.' }, { status: 401 });
  await assert.rejects(authService.login({ email: 'a', password: 'b' }), { message: 'Invalid email or password.', status: 401 });
  answer = () => { throw new TypeError('offline'); };
  await assert.rejects(authService.login({ email: 'a', password: 'b' }), /Unable to connect/);
});

test('there is no public registration, and staff pages are limited to staff', async () => {
  const { readFile } = await import('node:fs/promises');
  const { API_ENDPOINTS } = await load('/src/config/api.js');
  assert.ok(!Object.values(API_ENDPOINTS).some((url) => typeof url === 'string' && /register|signup/i.test(url)));
  const app = await readFile(new URL('../src/App.jsx', import.meta.url), 'utf8');
  assert.match(app, /path="\/register" element=\{<Navigate to="\/login" replace \/>\}/);
  assert.match(app, /path="\/admin\/academics" element=\{<ProtectedRoute allowedRoles=\{\['ADMIN'\]\}>/);
});

test('deleting laboratory work and older submissions uses separate addresses', async () => {
  const { API_ENDPOINTS } = await load('/src/config/api.js');
  assert.equal(API_ENDPOINTS.ADMIN_SUBMISSION_DELETE(7, 'LAB'), `${API}/api/admin/submissions/lab/7`);
  assert.equal(API_ENDPOINTS.ADMIN_SUBMISSION_DELETE(7, 'LEGACY'), `${API}/api/admin/submissions/7`);
  assert.equal(API_ENDPOINTS.TEACHER_EVALUATIONS_PDF('N1', 'Week 1', { semester: 2 }), `${API}/api/teacher/evaluations/pdf?studentId=N1&week=Week+1&semester=2`);
});

test('a program run names its coding session only when activity is recorded', async () => {
  const { compilerService } = await load('/src/services/compilerService.js');
  await compilerService.run({ language: 'c', entryFile: 'a.c', files: [], codingSession: 'abc-1' });
  await compilerService.run({ language: 'c', entryFile: 'a.c', files: [] });
  assert.deepEqual(calls.map((call) => call.url), [`${API}/api/compiler/run?session=abc-1`, `${API}/api/compiler/run`]);
});

test('coding activity follows the server clock and is sent again after a failure', async () => {
  const { CodingTracker } = await load('/src/services/codingAnalyticsService.js');
  const serverTime = Date.now() - 3600000;
  answer = () => Response.json({ enabled: true, sessionId: 's1', startedAt: serverTime });
  const tracker = new CodingTracker();
  await tracker.start({ language: 'c' });
  tracker.enqueue('CODE_INSERTED', 'a.c', 'c');
  answer = () => new Response('', { status: 503 });
  await tracker.flush();
  answer = () => new Response('', { status: 202 });
  await tracker.flush();
  await tracker.flush(); // nothing left
  assert.equal(calls.length, 3);
  assert.deepEqual(calls[1].body, calls[2].body);
  for (const event of calls[2].body.events) assert.ok(Math.abs(event.timestamp - serverTime) < 5000);
});

test('job lists refresh while running, wait longer after errors and stop at the end', async (t) => {
  const { pollJobs } = await load('/src/utils/pollJobs.js');
  t.mock.timers.enable({ apis: ['setTimeout'] });
  const settle = async () => { for (let i = 0; i < 10; i += 1) await Promise.resolve(); };
  const pass = async (ms) => { t.mock.timers.tick(ms); await settle(); };
  let loads = 0;
  let state = 'RUNNING';
  const errors = [];
  pollJobs({
    load: async () => { loads += 1; if (state === 'DOWN') throw new Error('down'); return [{ state }]; },
    isRunning: (job) => job.state === 'RUNNING', onData: () => {}, onError: (error) => errors.push(error), everyMs: 1000,
  });
  await settle();
  assert.equal(loads, 1);
  document.hidden = true;
  await pass(1000);
  assert.equal(loads, 1, 'a hidden tab stays quiet');
  document.hidden = false;
  state = 'DOWN';
  await pass(1000);
  await pass(1000);
  assert.equal(errors.length, 2);
  await pass(1000);
  assert.equal(loads, 3, 'the second wait is longer');
  state = 'DONE';
  await pass(1000);
  assert.equal(loads, 4);
  await pass(600000);
  assert.equal(loads, 4, 'nothing is running any more');
});

test('text placed in pages is escaped', async () => {
  const { escapeHtml } = await load('/src/utils/safeHtml.js');
  assert.ok(!/[<>"']/.test(escapeHtml(`<img src=x onerror="a('b')">`)));
  assert.equal(escapeHtml(null), '');
});

test('a final mark with decimals is kept, and the sections add up to it', async () => {
  const { calculateTotals, spreadFinalMark } = await load('/src/utils/marks.js');
  const sections = (maxima, score = 0) => Object.fromEntries(['objective', 'problem', 'logic', 'variables', 'observation']
    .map((key, i) => [key, { score, max: maxima[i] }]));
  for (const maxima of [[2, 2, 2, 2, 2], [2, 8, 8, 8, 8]]) {
    for (let mark = 0; mark <= 10; mark += 0.25) {
      const spread = spreadFinalMark(sections(maxima, 1), mark);
      assert.equal(calculateTotals(spread).computedFinal, mark, `${mark} of ${maxima}`);
      Object.values(spread).forEach((s) => assert.ok(s.score >= 0 && s.score <= s.max));
    }
  }
});

test('a changed mark, a review and another year are never answered from an old report', async () => {
  const { evaluationService } = await load('/src/services/evaluationService.js');
  let mark = 5;
  answer = (url) => Response.json(url.includes('/report') ? { finalScore: `${mark} / 10`, studentEmail: 'a@example.test',
    reports: { gemini: { finalScore: `${mark} / 10`, studentEmail: null } } } : {});
  const open = (year, provider = null) => evaluationService.getStudentReport('N1', 'Week 1', provider, false, 1, year, null);
  assert.equal((await open(2025)).finalScore, '5 / 10');
  mark = 7;
  assert.equal((await open(2025, 'gemini')).finalScore, '5 / 10'); // unchanged reports come from memory
  assert.equal((await open(2025, 'gemini')).studentEmail, 'a@example.test');
  assert.equal((await open(2024)).finalScore, '7 / 10');
  await evaluationService.updateScore({ studentId: 'N1', week: 'Week 1' });
  assert.equal((await open(2025)).finalScore, '7 / 10');
  mark = 8;
  await evaluationService.saveFeedback({ studentId: 'N1', week: 'Week 1' });
  assert.equal((await open(2025)).finalScore, '8 / 10');
});

test('the limits of a week narrow what the portal accepts, and no limits change nothing', async () => {
  const { weekRules } = await load('/src/utils/weekRules.js');
  const portal = { codeExtensions: ['.c', '.py', '.zip'], docExtensions: ['.pdf', '.docx'], maxFiles: 20 };
  assert.deepEqual(weekRules({}, portal), { ...portal, maxBytes: null, summary: [] });
  assert.deepEqual(weekRules({ allowedExtensions: '.c,.pdf', maxFiles: 2, maxFileMb: 5 }, portal), {
    codeExtensions: ['.c'], docExtensions: ['.pdf'], maxFiles: 2, maxBytes: 5 * 1024 * 1024,
    summary: ['File types: .c, .pdf', 'Up to 2 files', 'Up to 5 MB each'],
  });
  assert.equal(weekRules({ maxFiles: 50 }, portal).maxFiles, 20);
});

test('a preview shows only real PDF files', async () => {
  const { isPdf } = await load('/src/utils/fileContent.js');
  const bytes = (text) => new TextEncoder().encode(text);
  for (const good of ['%PDF-1.4 content', `${' '.repeat(900)}%PDF-1.4`]) assert.equal(isPdf(bytes(good)), true);
  for (const wrong of ['<script>alert(1)</script>', '', `${' '.repeat(2000)}%PDF-1.4`]) assert.equal(isPdf(bytes(wrong)), false);
});

test('the submission list and its ZIP receive the same filters', async () => {
  const { adminService } = await load('/src/services/adminService.js');
  const filters = { week: '3', branch: 'CSE', studentName: 'A & B', status: 'LATE', evaluated: 'false' };
  await adminService.getSubmissions({ ...filters, section: '', page: 0, size: 25, sort: 'WEEK', ascending: true });
  const sent = Object.fromEntries(new URL(calls[0].url).searchParams);
  assert.deepEqual(sent, { ...filters, page: '0', size: '25', sort: 'WEEK', ascending: 'true' });
});

test('deadlines are read as India time and count down to the exact moment', async () => {
  const { parseIst, timeLeft, checkFiles, weekRules } = await load('/src/utils/weekRules.js');
  assert.equal(parseIst('2027-01-05T17:00'), Date.UTC(2027, 0, 5, 11, 30));
  assert.equal(parseIst(''), null);
  const due = 1_000_000_000;
  assert.equal(timeLeft(due, due + 1), null);
  assert.equal(timeLeft(due, due), 'less than a minute left');
  assert.equal(timeLeft(due, due - 60_000), '1 minute left');
  assert.equal(timeLeft(due, due - (2 * 1440 + 61) * 60_000), '2 days 1 hour left');
  const rules = weekRules({ allowedExtensions: '.c,.pdf', maxFileMb: 1 }, { codeExtensions: ['.c', '.py'], docExtensions: ['.pdf'], maxFiles: 20 });
  const file = (name, size = 10) => ({ name, size });
  const { accepted, problem } = checkFiles([file('a.C'), file('b.py'), file('c.pdf', 2 ** 20 + 1), file('d.pdf', 2 ** 20)], rules);
  assert.deepEqual(accepted.map((f) => f.name), ['a.C', 'd.pdf']);
  assert.match(problem, /b\.py.*Larger than 1 MB: c\.pdf/);
});

test('an unchanged deadline keeps its exact time when other rules are saved', async () => {
  const { rulesInput, rulesOf } = await load('/src/utils/weekRules.js');
  const week = { deadline: Date.UTC(2027, 0, 5, 11, 30, 42, 7), allowLate: 1, requireCode: true, requirePdf: false, allowedExtensions: '.c,.py', maxFiles: 3, maxFileMb: null };
  const rules = rulesOf(week);
  assert.equal(rules.deadline, '2027-01-05T17:00');
  assert.deepEqual(rulesInput(rules, week), { requireCode: true, requirePdf: false, allowLate: true, deadline: week.deadline,
    allowedExtensions: ['.c', '.py'], maxFiles: 3, maxFileMb: null });
  assert.equal(rulesInput({ ...rules, deadline: '' }, week).deadline, null);
  assert.equal(rulesInput({ ...rules, deadline: '2027-01-05T18:00' }, week).deadline, Date.UTC(2027, 0, 5, 12, 30));
});

test('marks are read, checked and derived on the scale of their record', async () => {
  const { calculateTotals, isComplete, markProblem, parseFinalMark, parseSectionMark, shortMark, spreadFinalMark } = await load('/src/utils/marks.js');
  assert.deepEqual(parseFinalMark('15.5 / 20'), { score: 15.5, max: 20 });
  assert.deepEqual(parseFinalMark('87.5/100'), { score: 87.5, max: 100 });
  assert.deepEqual(parseFinalMark('0 / 25'), { score: 0, max: 25 });
  assert.deepEqual(parseFinalMark('7.25'), { score: 7.25, max: 10 });
  for (const missing of [null, undefined, '', 'N/A']) assert.deepEqual(parseFinalMark(missing), { score: null, max: 10 });
  assert.deepEqual(parseFinalMark('85'), { score: 85, max: null }); // no guess about the scale
  assert.deepEqual(parseSectionMark(null, 8), { score: null, max: null });
  assert.deepEqual(parseSectionMark('6.5 / 8', 2), { score: 6.5, max: 8 });
  assert.deepEqual(parseSectionMark('1.5', 2, 4), { score: 1.5, max: 4 });
  for (const [text, max, ok] of [['0', 20, true], ['20', 20, true], ['20.5', 20, false], ['-1', 20, false], ['1e999', 20, false], ['', 20, false], ['12', 25, true]]) {
    assert.equal(markProblem(text, max) === '', ok, `${text} of ${max}`);
  }
  assert.deepEqual(shortMark('15.5 / 20'), { text: '15.5/20', label: '15.5/20', share: 0.775 });
  assert.equal(shortMark('7 / 10').text, '7.0');
  assert.equal(shortMark('7.25 / 10').text, '7.25');
  assert.equal(shortMark('N/A').text, 'N/A');
  const sections = Object.fromEntries(['objective', 'problem', 'logic', 'variables', 'observation'].map((key) => [key, { score: 3, max: 4 }]));
  assert.ok(isComplete(sections));
  assert.ok(!isComplete({ ...sections, logic: { score: null, max: null } }));
  for (const finalMax of [10, 20, 25, 50, 100]) {
    assert.equal(calculateTotals(sections, finalMax).computedFinal, finalMax * 0.75);
    const full = spreadFinalMark(sections, finalMax, finalMax);
    assert.ok(Object.values(full).every((section) => section.score === section.max));
    assert.ok(Object.values(spreadFinalMark(sections, 0, finalMax)).every((section) => section.score === 0));
    const near = calculateTotals(spreadFinalMark(sections, finalMax * 0.875, finalMax), finalMax).computedFinal;
    assert.ok(Math.abs(near - finalMax * 0.875) <= finalMax / 1000, `${near} of ${finalMax}`);
  }
});

test('AI drafts are sent only with complete marks and without an assumed average', async () => {
  const { draftForm, draftRequest } = await load('/src/utils/aiDraft.js');
  const evaluation = (...totals) => ({ faculty_view: { experiments: totals.map((total, i) => ({ experiment_id: `E${i + 1}`, feedback: 'Text', marks: { total } })) } });
  const handin = { version: 3 };
  const one = draftForm(evaluation(82.5));
  assert.deepEqual(draftRequest({ jobId: 'j' }, handin, one, 'APPROVED', false),
    { jobId: 'j', decision: 'APPROVED', version: 3, marks: 82.5, feedback: 'Text', note: '', confirmed: false, experiments: [{ id: 'E1', mark: 82.5, feedback: 'Text' }] });
  const two = draftForm(evaluation(80, 60));
  assert.equal(two.marks, '');
  assert.match(draftRequest({ jobId: 'j' }, handin, two, 'APPROVED', false).error, /Final marks/);
  for (const wrong of ['', '101', '-1', 'x', '70.123', '1e1']) assert.ok(draftRequest({ jobId: 'j' }, handin, { ...two, marks: wrong }, 'APPROVED', false).error, wrong);
  assert.equal(draftRequest({ jobId: 'j' }, handin, { ...two, marks: '0' }, 'APPROVED', false).marks, 0);
  assert.ok(draftRequest({ jobId: 'j' }, handin, two, 'REJECTED', false).error);
  assert.deepEqual(draftRequest({ jobId: 'j' }, handin, { ...two, note: ' Page 2 ' }, 'REEVALUATE', false), { jobId: 'j', decision: 'REEVALUATE', note: 'Page 2' });
});

test('the evaluations of a lab submission are read for the report viewer without inventing anything', async () => {
  const { labInsights, labMarks, labOcr, labRuns, shortSection } = await server.ssrLoadModule('/src/utils/labReport.js');
  const evaluation = (...totals) => ({ faculty_view: { experiments: totals.map((total, i) => ({ experiment_id: `E${i + 1}`, title: 't', feedback: `f${i + 1}`, marks: { total, dimensions: [{ id: 'D2', name: 'Implementation and logical correctness', score: 0 }] } })), overall_strengths: ['s'] }, student_view: { did_well: [] } });
  const runs = labRuns({ handin: { revision: 2 }, held: { jobId: 'h', createdMs: 9 }, drafts: [{ jobId: 'a', createdMs: 1, state: 'DECIDED', review: { decision: 'APPROVED', marks: 0 }, evaluation: evaluation(50) }, { jobId: 'b', createdMs: 5, state: 'WAITING', evaluation: evaluation(70, 80) }] });
  assert.deepEqual(runs.map((run) => [run.jobId, run.label, run.pages.length]), [['h', 'No report, needs your check', 0], ['b', 'Draft, not official', 0], ['a', 'Approved', 0]]);
  assert.deepEqual(runs.map((run) => labMarks(run).total), [null, null, 0]); // several experiments have no total, and a mark of zero stays zero
  assert.equal(shortSection(labMarks(runs[1]).experiments[0].sections[0]), 'D2: Logic');
  assert.equal(shortSection({ id: 'D9', name: 'Unknown' }), 'D9');
  assert.deepEqual(labInsights(evaluation(1, 2)), { assessment: 'f1\n\nf2', strengths: ['s'], recommendations: [] });
  const ocr = labOcr('Note\n\n=== Page 2 (legibility: low) ===\nb  <i>\n\n=== Page 1 (legibility: high) ===\n  a\n\n=== Page 2 (legibility: high) ===\nc\n');
  assert.deepEqual(ocr.page_breakdown.map((p) => [p.page, p.text, p.note]), [[1, '  a', 'Legibility: high'], [2, 'b  <i>\n\nc', 'Legibility: low']]);
  assert.deepEqual(labOcr('no headings').page_breakdown, []);
});

test('the browser remembers how the two panels stand, and nothing else', async () => {
  const { USUAL, keepLayout, readLayout } = await load('/src/utils/viewerLayout.js');
  const kept = {};
  const storage = { getItem: (key) => kept[key] ?? null, setItem: (key, value) => { kept[key] = value; } };
  assert.deepEqual(readLayout(storage), USUAL);
  const mine = { split: 62.5, swapped: true, first: 'student', second: 'files' };
  keepLayout({ ...mine, studentId: 'N290001' }, storage);
  assert.deepEqual(readLayout(storage), mine);
  assert.doesNotMatch(JSON.stringify(kept), /N290001/);
  for (const damaged of ['{', 'null', '7', '{"split":"x","swapped":1,"first":"other"}']) assert.deepEqual(readLayout({ getItem: () => damaged }), USUAL, damaged);
  assert.equal(readLayout({ getItem: () => '{"split":99}' }).split, 75);
  const blocked = { getItem: () => { throw new Error('blocked'); }, setItem: () => { throw new Error('blocked'); } };
  assert.deepEqual(readLayout(blocked), USUAL);
  keepLayout(mine, blocked);
});

test('audit records are described in words', async () => {
  const { actionName, actorName, targetName } = await load('/src/utils/audit.js');
  assert.equal(actionName('AI_DRAFT_APPROVED'), 'AI draft approved');
  assert.equal(actorName({ actorId: 7, actorName: null }), 'Former account 7');
  assert.equal(actorName({ actorId: null }), 'System');
  assert.equal(targetName({ targetType: 'AcademicWork', targetId: '{id=5, labId=2}' }), 'Academic work id 5, labId 2');
  assert.equal(targetName({ targetType: 'EVALUATIONS', targetId: null }), 'Evaluations');
});

test('closing the page sends what waits and warns only while something is unsaved', async () => {
  const { unsaved, watchUnsaved } = await load('/src/utils/unsaved.js');
  const target = new EventTarget();
  watchUnsaved(target);
  const leave = () => !target.dispatchEvent(new Event('beforeunload', { cancelable: true }));
  assert.equal(leave(), false);
  let sent = 0;
  const change = { mark: 7 };
  const stop = unsaved.onLeave(() => { sent += 1; unsaved.keep('a', change); });
  assert.equal(leave(), true);
  assert.equal(sent, 1);
  stop();
  const newer = { mark: 8 };
  unsaved.keep('a', newer);
  unsaved.drop('a', change); // the answer to an older change must not end a newer one
  assert.equal(unsaved.get('a'), newer);
  unsaved.drop('a', newer);
  assert.equal(leave(), false);
  assert.equal(sent, 1);
});

test('a change of marks names the version it is based on and reports a conflict as such', async () => {
  const { evaluationService } = await load('/src/services/evaluationService.js');
  let sent;
  globalThis.fetch = async (url, options) => { sent = options; return new Response('{"message":"Someone else"}', { status: 409 }); };
  await assert.rejects(evaluationService.updateScore({ version: 'v1' }), (error) => error.status === 409 && error.message === 'Someone else');
  assert.equal(sent.keepalive, true);
  assert.equal(JSON.parse(sent.body).version, 'v1');
  await assert.rejects(evaluationService.saveFeedback({ version: 'v1' }), (error) => error.status === 409);
});

test('files are read without losing a character, and code is only coloured', async () => {
  const { FILES } = await import('./sampleFiles.mjs');
  const { highlight, languageOf, lines } = await load('/src/utils/highlight.js');
  const { decodeText, readNotebook, readZip } = await load('/src/utils/fileContent.js');
  const samples = [...Object.entries(FILES).filter(([name]) => languageOf(name)).map(([name, bytes]) => [name, decodeText(bytes)]),
    ['a.css', '@media print { .a:hover { color: #fff; margin: 0 2px } } /* open'], ['a.sql', "SELECT name FROM t WHERE x = 'it' -- end"],
    ['a.js', 'const a = `x ${1}`; // "quote'], ['a.java', 'String s = "open\nint x = 0x1F;'], ['a.py', 'x = """open \n# not a comment'], ['a.html', '<style>a{color:red}</style><p class="x">1 < 2 & it is'], ['a.cpp', ''], ['a.xyz', 'plain']];
  for (const [name, text] of samples) {
    const parts = highlight(text, languageOf(name));
    assert.equal(parts.map(([, part]) => part).join(''), text, name);
    assert.equal(lines(parts).length, text.split('\n').length, name);
  }
  const kinds = (name) => Object.groupBy(highlight(decodeText(FILES[name]), languageOf(name)), ([kind]) => kind);
  assert.deepEqual(kinds('main.c').word.map(([, part]) => part), ['int', 'return']);
  assert.deepEqual(kinds('main.c').comment.map(([, part]) => part), ['// starts here']);
  assert.deepEqual(kinds('Program 1 (final).py').string.map(([, part]) => part), ['"<b>area</b>"']);

  assert.equal(decodeText(FILES['notes.txt']).replace('\ufeff', ''), 'Saved by an old editor: café');
  assert.equal(decodeText(Uint8Array.of(0x63, 0x61, 0x66, 0xe9, 13, 10)), 'café\n');
  assert.equal(decodeText(FILES['old.doc']), null);
  const entries = readZip(new Uint8Array(FILES['project.zip']));
  assert.deepEqual(entries.map((e) => e.name), ['src/Main.java', 'readme.md']);
  assert.deepEqual(await Promise.all(entries.map(async (e) => decodeText(await e.read()))), ['public class Main { /* synthetic */ }', 'stored text']);
  assert.throws(() => readZip(new Uint8Array(FILES['main.c'])), /not a ZIP/);
  assert.deepEqual(readNotebook(decodeText(FILES['analysis.ipynb']))[1].outputs.map((o) => o.text || 'image'), ['42\n', 'image', 'Synthetic error']);
});
