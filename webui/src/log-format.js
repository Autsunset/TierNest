const entities = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
const escapeHtml = value => value.replace(/[&<>"']/g, character => entities[character]);
const escapeRegExp = value => value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
const token = /(\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}:\d{2})|(\b(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?:\/[0-9]{1,2})?\b)|(\bINFO\b|\[INFO\])|(\bWARN(?:ING)?\b|\[WARN(?:ING)?\])|(\bERROR\b|\[ERROR\]|\bFAIL\b)/g;

function tokenClass(match) {
  if (match[1]) return 'log-token-time';
  if (match[2]) return 'log-token-ip';
  if (match[3]) return 'log-token-info';
  if (match[4]) return 'log-token-warn';
  return 'log-token-error';
}

// Both iterators are already in text order. Merge their boundaries in one
// pass, escaping only the raw text and never searching generated markup.
function renderLine(raw, search) {
  const tokens = raw.matchAll(token);
  const matches = search && raw.matchAll(search);
  let syntax = tokens.next().value;
  let hit = matches?.next().value;
  let html = '<div class="log-line">';
  let position = 0;
  while (position < raw.length) {
    const inToken = syntax && syntax.index <= position;
    const inSearch = hit && hit.index <= position;
    const tokenBoundary = inToken ? syntax.index + syntax[0].length : syntax?.index ?? raw.length;
    const searchBoundary = inSearch ? hit.index + hit[0].length : hit?.index ?? raw.length;
    const end = Math.min(tokenBoundary, searchBoundary);
    const content = escapeHtml(raw.slice(position, end));
    let classes = inToken ? tokenClass(syntax) : '';
    if (inSearch) classes += classes ? ' log-token-highlight' : 'log-token-highlight';
    html += classes ? `<span class="${classes}">${content}</span>` : content;
    if (inToken && end === tokenBoundary) syntax = tokens.next().value;
    if (inSearch && end === searchBoundary) hit = matches.next().value;
    position = end;
  }
  return html + '</div>';
}

export function createLogFormatter(keyword) {
  const needle = String(keyword ?? '');
  const search = needle ? new RegExp(escapeRegExp(needle), 'gi') : null;
  return line => renderLine(String(line), search);
}

export function formatLogLine(rawLine, keyword = '') {
  return createLogFormatter(keyword)(rawLine);
}

export function filterLogLines(lines, keyword) {
  const needle = String(keyword).toLowerCase();
  return needle ? lines.filter(line => line.toLowerCase().includes(needle)) : lines;
}
