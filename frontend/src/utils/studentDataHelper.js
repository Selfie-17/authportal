/** Student details as the portal stores them. A missing detail stays empty: it is never guessed from the student's ID. */

/** The short code of a year, such as E3. Older records hold only the number. */
export function yearCode(year) {
  const code = String(year ?? '').trim().toUpperCase();
  return /^[1-4]$/.test(code) ? `E${code}` : code;
}

/**
 * Extracts student ID from an institutional email address (e.g. n241003@rguktn.ac.in, r241003@rguktrkv.ac.in -> N241003, R241003).
 */
export function extractStudentIdFromEmail(email) {
  if (!email || typeof email !== 'string') return null;
  const username = email.split('@')[0];
  const match = username.match(/^([A-Za-z]\d{6})/);
  if (match) {
    return match[1].toUpperCase();
  }
  return null;
}

// Roster imports sometimes prefix the name with the ID already shown next to it.
export function studentDisplayName(name, studentId) {
  const fullName = name?.trim() || '';
  const id = String(studentId ?? '').trim();
  if (!id || !fullName.toUpperCase().startsWith(id.toUpperCase())) return fullName;
  return fullName.slice(id.length).replace(/^[-_\s:]+/, '') || fullName;
}
