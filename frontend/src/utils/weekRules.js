const list = (extensions) => String(extensions || '').split(',').filter(Boolean);

/** The limits a teacher set for one week, narrowed to what the portal accepts. Without limits nothing changes. */
export function weekRules(week, { codeExtensions, docExtensions, maxFiles }) {
  const allowed = list(week.allowedExtensions);
  const keep = (extensions) => (allowed.length ? extensions.filter((extension) => allowed.includes(extension)) : extensions);
  return {
    codeExtensions: keep(codeExtensions),
    docExtensions: keep(docExtensions),
    maxFiles: Math.min(week.maxFiles || maxFiles, maxFiles),
    maxBytes: week.maxFileMb ? week.maxFileMb * 1024 * 1024 : null,
    // Shown to the student only when the teacher limited something.
    summary: [
      allowed.length ? `File types: ${allowed.join(', ')}` : '',
      week.maxFiles ? `Up to ${week.maxFiles} ${week.maxFiles === 1 ? 'file' : 'files'}` : '',
      week.maxFileMb ? `Up to ${week.maxFileMb} MB each` : '',
    ].filter(Boolean),
  };
}

/** What remains until a deadline, in the two largest units. Null when there is nothing left. */
export function timeLeft(deadline, now) {
  const minutes = Math.ceil((deadline - now) / 60000);
  if (now > deadline) return null;
  if (minutes < 1) return 'less than a minute left';
  const parts = [[Math.floor(minutes / 1440), 'day'], [Math.floor(minutes / 60) % 24, 'hour'], [minutes % 60, 'minute']]
    .filter(([count]) => count).slice(0, 2).map(([count, unit]) => `${count} ${unit}${count === 1 ? '' : 's'}`);
  return `${parts.join(' ')} left`;
}

/** The value of a date and time field, read as India time wherever the browser is. Null when it is empty. */
export function parseIst(value) {
  if (!value) return null;
  const time = Date.parse(`${value.length === 16 ? `${value}:00` : value}+05:30`);
  return Number.isNaN(time) ? null : time;
}

/** Splits a group of files into those a week accepts and a sentence about the others. */
export function checkFiles(files, { codeExtensions, docExtensions, maxBytes }) {
  const extension = (file) => file.name.slice(file.name.lastIndexOf('.')).toLowerCase();
  const allowed = [...codeExtensions, ...docExtensions];
  const wrong = files.filter((file) => !allowed.includes(extension(file)));
  const large = files.filter((file) => !wrong.includes(file) && maxBytes != null && file.size > maxBytes);
  return {
    accepted: files.filter((file) => !wrong.includes(file) && !large.includes(file)),
    problem: [
      wrong.length ? `Not accepted this week: ${wrong.map((file) => file.name).join(', ')}.` : '',
      large.length ? `Larger than ${maxBytes / 1024 / 1024} MB: ${large.map((file) => file.name).join(', ')}.` : '',
    ].filter(Boolean).join(' '),
  };
}

const inputFormat = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Kolkata', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});

/** A time as the value of a date and time field, in India time. */
export function istInput(timestamp) {
  if (timestamp == null) return '';
  const t = Object.fromEntries(inputFormat.formatToParts(timestamp).map(({ type, value }) => [type, value]));
  return `${t.year}-${t.month}-${t.day}T${t.hour}:${t.minute}`;
}

/** The rules of a week as the fields of the editor hold them. */
export function rulesOf(week) {
  return {
    deadline: istInput(week.deadline),
    allowLate: Boolean(week.allowLate),
    requireCode: Boolean(week.requireCode),
    requirePdf: Boolean(week.requirePdf),
    types: String(week.allowedExtensions || '').split(',').filter(Boolean),
    maxFiles: week.maxFiles == null ? '' : String(week.maxFiles),
    maxFileMb: week.maxFileMb == null ? '' : String(week.maxFileMb),
  };
}

/** The same rules as the server expects them. An unchanged deadline keeps its seconds. */
export function rulesInput(rules, week) {
  return {
    requireCode: rules.requireCode,
    requirePdf: rules.requirePdf,
    allowLate: rules.allowLate,
    deadline: rules.deadline === istInput(week.deadline) ? week.deadline ?? null : parseIst(rules.deadline),
    allowedExtensions: rules.types,
    maxFiles: rules.maxFiles === '' ? null : Number(rules.maxFiles),
    maxFileMb: rules.maxFileMb === '' ? null : Number(rules.maxFileMb),
  };
}
