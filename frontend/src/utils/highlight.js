/**
 * Colours source code for reading. It returns parts as [kind, text] and never HTML, so nothing in a student's file can run.
 * Joined together the parts are always exactly the original text.
 */
const words = (text) => new Set(text.split(' '));
const C = 'auto break case char const continue default do double else enum extern float for goto if inline int long register return short signed sizeof static struct switch typedef union unsigned void volatile while bool class new delete namespace using public private protected template this throw try catch virtual true false NULL nullptr';
const COMMENT = '\\/\\/[^\\n]*|\\/\\*[\\s\\S]*?(?:\\*\\/|$)';
const STRING = '"(?:\\\\[\\s\\S]|[^"\\\\\\n])*"?|\'(?:\\\\[\\s\\S]|[^\'\\\\\\n])*\'?';
const NUMBER = '\\b\\d[\\w.]*';
const WORD = '[A-Za-z_$][\\w$]*';

const LANGUAGES = {
  c: { comment: COMMENT, string: `${STRING}|^[ \\t]*#[^\\n]*`, words: words(C) },
  java: { comment: COMMENT, string: `"""[\\s\\S]*?(?:"""|$)|${STRING}`, words: words('abstract assert boolean break byte case catch char class const continue default do double else enum extends final finally float for if implements import instanceof int interface long native new null package private protected public record return short static super switch synchronized this throw throws transient true false try var void volatile while') },
  python: { comment: '#[^\\n]*', string: `"""[\\s\\S]*?(?:"""|$)|'''[\\s\\S]*?(?:'''|$)|${STRING}`, words: words('and as assert async await break class continue def del elif else except False finally for from global if import in is lambda None nonlocal not or pass raise return True try while with yield') },
  js: { comment: COMMENT, string: `\`(?:\\\\[\\s\\S]|[^\`\\\\])*\`?|${STRING}`, words: words('async await break case catch class const continue debugger default delete do else enum export extends false finally for from function if implements import in instanceof interface let new null of private protected public return static super switch this throw true try type typeof undefined var void while yield') },
  sql: { comment: '--[^\\n]*|\\/\\*[\\s\\S]*?(?:\\*\\/|$)', string: STRING, ignoreCase: true, words: words('add all alter and as asc between by case check column constraint create database default delete desc distinct drop else end exists foreign from full group having in index inner insert into is join key left like limit not null on or order outer primary references right select set table then union unique update use values view when where') },
  css: { comment: '\\/\\*[\\s\\S]*?(?:\\*\\/|$)', string: `${STRING}|#[0-9a-fA-F]{3,8}\\b`, word: '@[\\w-]+|[\\w-]+(?=\\s*:)', words: null },
  tag: { comment: '(?!)', string: STRING, word: '<\\/?[\\w:-]*|\\/?>', words: null },
};
const HTML = /<!--[\s\S]*?(?:-->|$)|<(script|style)\b[^>]*>[\s\S]*?<\/\1\s*>|<[/!]?[a-zA-Z][^<>]*>/gi;

const BY_ENDING = {
  c: 'c', h: 'c', cpp: 'c', hpp: 'c', cc: 'c', java: 'java', py: 'python', js: 'js', jsx: 'js', ts: 'js', tsx: 'js', json: 'js',
  sql: 'sql', css: 'css', html: 'html', htm: 'html', xml: 'html', svg: 'html',
};
export const ending = (name) => (/\.([^./\\]+)$/.exec(name || '')?.[1] || '').toLowerCase();
export const languageOf = (name) => BY_ENDING[ending(name)] || null;

export function highlight(text, language) {
  if (language === 'html') {
    const parts = [];
    let end = 0;
    for (const hit of text.matchAll(HTML)) {
      if (hit.index > end) parts.push(['', text.slice(end, hit.index)]);
      const [whole, inner] = hit;
      if (whole.startsWith('<!--')) parts.push(['comment', whole]);
      else if (inner) {
        const from = whole.indexOf('>') + 1;
        const to = whole.lastIndexOf('</');
        parts.push(...highlight(whole.slice(0, from), 'tag'), ...highlight(whole.slice(from, to), inner.toLowerCase() === 'style' ? 'css' : 'js'),
          ...highlight(whole.slice(to), 'tag'));
      } else parts.push(...highlight(whole, 'tag'));
      end = hit.index + whole.length;
    }
    if (end < text.length) parts.push(['', text.slice(end)]);
    return parts;
  }
  const rules = LANGUAGES[language];
  if (!rules) return [['', text]];
  const pattern = new RegExp(`(${rules.comment})|(${rules.string})|(${NUMBER})|(${rules.word || WORD})`, 'gm');
  const parts = [];
  let end = 0;
  for (const hit of text.matchAll(pattern)) {
    const [whole, comment, string, number] = hit;
    const word = !rules.words || rules.words.has(rules.ignoreCase ? whole.toLowerCase() : whole);
    const kind = comment ? 'comment' : string ? 'string' : number ? 'number' : word ? 'word' : '';
    if (!kind) continue;
    if (hit.index > end) parts.push(['', text.slice(end, hit.index)]);
    parts.push([kind, whole]);
    end = hit.index + whole.length;
  }
  if (end < text.length) parts.push(['', text.slice(end)]);
  return parts;
}

/** The parts of each line. */
export function lines(parts) {
  const result = [[]];
  for (const [kind, text] of parts) {
    text.split('\n').forEach((piece, i) => {
      if (i) result.push([]);
      if (piece) result.at(-1).push([kind, piece]);
    });
  }
  return result;
}
