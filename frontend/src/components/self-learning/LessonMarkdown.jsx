import React, { useState } from 'react';

export function splitLessonParts(src) {
  if (!src) return [];
  const normalized = src.replace(/\r/g, '');
  const rawParts = normalized.split(/\n---\s*\n/);
  return rawParts.map((part) => part.trim()).filter(Boolean);
}

export function isRunnableSnippet(code, courseId, fenceLang = '') {
  const trimmed = (code || '').trim();
  if (!trimmed || trimmed.includes('...')) return false;
  const lang = (fenceLang || '').toLowerCase();
  if (courseId === 'c' || lang === 'c') {
    return /\bmain\s*\(/.test(trimmed) && (/#include\b/.test(trimmed) || /printf\s*\(/.test(trimmed));
  }
  if (courseId === 'oop' || lang === 'java') {
    return /\bclass\s+\w+/.test(trimmed) && /\bstatic\s+void\s+main\s*\(/.test(trimmed);
  }
  if (courseId === 'dsa' || lang === 'python' || lang === 'py') {
    if (/^\s*\$/.test(trimmed)) return false;
    return trimmed.split('\n').length >= 2 && (/\bprint\s*\(/.test(trimmed) || /\bdef\s+\w+/.test(trimmed));
  }
  return false;
}

export function extractFirstRunnableCode(markdown, courseId) {
  const regex = /```([^\n]*)\n([\s\S]*?)```/g;
  let match;
  while ((match = regex.exec(markdown || '')) !== null) {
    const fenceLang = (match[1] || '').trim();
    const code = match[2] || '';
    if (isRunnableSnippet(code, courseId, fenceLang)) {
      return code.trim();
    }
  }
  return null;
}

function renderInline(text, keyPrefix = 'inl') {
  const segments = String(text).split('`');
  return segments.map((seg, idx) => {
    if (idx % 2 === 1) {
      return <code key={`${keyPrefix}-c-${idx}`} className="sl-inline-code">{seg}</code>;
    }
    const parts = [];
    const tokenRe = /(\*\*[^*]+\*\*|\*[^*\n]+\*)/g;
    let last = 0;
    let m;
    let pIdx = 0;
    while ((m = tokenRe.exec(seg)) !== null) {
      if (m.index > last) {
        parts.push(seg.slice(last, m.index));
      }
      const token = m[0];
      if (token.startsWith('**')) {
        parts.push(<strong key={`${keyPrefix}-b-${idx}-${pIdx++}`}>{token.slice(2, -2)}</strong>);
      } else {
        parts.push(<em key={`${keyPrefix}-i-${idx}-${pIdx++}`}>{token.slice(1, -1)}</em>);
      }
      last = m.index + token.length;
    }
    if (last < seg.length) {
      parts.push(seg.slice(last));
    }
    return <React.Fragment key={`${keyPrefix}-t-${idx}`}>{parts}</React.Fragment>;
  });
}

function CodeBlock({ code, fenceLang, courseId, onTryInCompiler }) {
  const [copied, setCopied] = useState(false);
  const runnable = onTryInCompiler && isRunnableSnippet(code, courseId, fenceLang);

  const handleCopy = () => {
    navigator.clipboard?.writeText(code).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    }).catch(() => {});
  };

  return (
    <div className="sl-code-block">
      <div className="sl-code-toolbar">
        <span className="sl-code-lang">{fenceLang || (courseId === 'oop' ? 'java' : courseId === 'dsa' ? 'python' : courseId)}</span>
        <div className="sl-code-actions">
          {runnable && (
            <button
              type="button"
              className="sl-try-btn"
              onClick={() => onTryInCompiler(code)}
            >
              ▶ Try in Compiler
            </button>
          )}
          <button type="button" className="sl-copy-btn" onClick={handleCopy}>
            {copied ? 'Copied' : 'Copy'}
          </button>
        </div>
      </div>
      <pre className="sl-code-pre"><code>{code}</code></pre>
    </div>
  );
}

export default function LessonMarkdown({ content, courseId, onTryInCompiler }) {
  if (!content) return null;
  const lines = content.replace(/\r/g, '').split('\n');
  const elements = [];
  let i = 0;
  let keyCounter = 0;

  while (i < lines.length) {
    const line = lines[i];
    if (!line.trim() || /^\s*---\s*$/.test(line)) {
      i++;
      continue;
    }

    // Fenced code block
    const fenceMatch = line.match(/^\s*(`{3,})(.*)$/);
    if (fenceMatch) {
      const fence = fenceMatch[1];
      const fenceLang = (fenceMatch[2] || '').trim();
      const closeRe = new RegExp(`^\\s*\`{${fence.length},}\\s*$`);
      const buf = [];
      i++;
      while (i < lines.length && !closeRe.test(lines[i])) {
        buf.push(lines[i]);
        i++;
      }
      i++;
      const nonEmpty = buf.filter((l) => l.trim());
      const minIndent = nonEmpty.length
        ? Math.min(...nonEmpty.map((l) => l.match(/^\s*/)[0].length))
        : 0;
      const cleanCode = buf.map((l) => l.slice(minIndent)).join('\n');
      elements.push(
        <CodeBlock
          key={`code-${keyCounter++}`}
          code={cleanCode}
          fenceLang={fenceLang}
          courseId={courseId}
          onTryInCompiler={onTryInCompiler}
        />,
      );
      continue;
    }

    // Headings
    const headingMatch = line.match(/^(#{2,4})\s+(.*)$/);
    if (headingMatch) {
      const level = headingMatch[1].length;
      const text = headingMatch[2].trim();
      const Tag = level === 2 ? 'h2' : level === 3 ? 'h3' : 'h4';
      const isCore = /core concepts/i.test(text);
      elements.push(
        <Tag key={`h-${keyCounter++}`} className={`sl-heading sl-h${level}${isCore ? ' is-core' : ''}`}>
          {renderInline(text, `h-${keyCounter}`)}
        </Tag>,
      );
      i++;
      continue;
    }

    // Image (e.g., ![alt](../images/01-1-biodata.svg))
    const imgMatch = line.match(/^\s*!\[([^\]]*)\]\((?:\.\.\/images\/|img\/)([\w.-]+\.svg)\)\s*$/);
    if (imgMatch) {
      const alt = imgMatch[1] || 'Lesson illustration';
      const filename = imgMatch[2];
      elements.push(
        <figure key={`img-${keyCounter++}`} className="sl-figure">
          <img src={`/self-learning/lessons/${courseId}/img/${filename}`} alt={alt} loading="lazy" />
        </figure>,
      );
      i++;
      continue;
    }

    // Table
    if (/^\s*\|/.test(line)) {
      const rows = [];
      while (i < lines.length && /^\s*\|/.test(lines[i])) {
        rows.push(lines[i++]);
      }
      const parseCells = (r) =>
        r.trim().replace(/\\\|/g, '\u0001').replace(/^\||\|$/g, '').split('|').map((c) => c.trim().replace(/\u0001/g, '|'));
      const filtered = rows.filter((r, idx) => !(idx === 1 && /^[\s|:-]+$/.test(r)));
      if (filtered.length > 0) {
        const header = parseCells(filtered[0]);
        const body = filtered.slice(1).map(parseCells);
        elements.push(
          <div key={`tbl-${keyCounter++}`} className="sl-table-scroll">
            <table className="sl-table">
              <thead>
                <tr>
                  {header.map((c, ci) => <th key={ci}>{renderInline(c, `th-${keyCounter}-${ci}`)}</th>)}
                </tr>
              </thead>
              <tbody>
                {body.map((r, ri) => (
                  <tr key={ri}>
                    {r.map((c, ci) => <td key={ci}>{renderInline(c, `td-${keyCounter}-${ri}-${ci}`)}</td>)}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>,
        );
      }
      continue;
    }

    // List
    const listRe = /^(\s*)([-*]|\d+\.)\s+(.*)$/;
    if (listRe.test(line)) {
      const items = [];
      const firstOrdered = /\d+\./.test(line.match(listRe)[2]);
      while (i < lines.length && listRe.test(lines[i])) {
        items.push(lines[i].match(listRe)[3]);
        i++;
      }
      const ListTag = firstOrdered ? 'ol' : 'ul';
      elements.push(
        <ListTag key={`list-${keyCounter++}`} className="sl-list">
          {items.map((item, idx) => (
            <li key={idx}>{renderInline(item, `li-${keyCounter}-${idx}`)}</li>
          ))}
        </ListTag>,
      );
      continue;
    }

    // Paragraph
    const paraLines = [];
    while (
      i < lines.length &&
      lines[i].trim() &&
      !/^\s*`{3,}|^#{2,4}\s|^\s*\||^\s*---\s*$|^\s*!\[/.test(lines[i]) &&
      !listRe.test(lines[i])
    ) {
      paraLines.push(lines[i++].trim());
    }
    if (paraLines.length === 0) {
      paraLines.push(lines[i++].trim());
    }
    elements.push(
      <p key={`p-${keyCounter++}`} className="sl-paragraph">
        {paraLines.map((pl, idx) => (
          <React.Fragment key={idx}>
            {idx > 0 && <br />}
            {renderInline(pl, `p-${keyCounter}-${idx}`)}
          </React.Fragment>
        ))}
      </p>,
    );
  }

  return <div className="sl-markdown">{elements}</div>;
}
