// Small helpers that every page script uses: $ / $$ (find elements), el() (build elements), safe links, dates and
// the toast message at the bottom. Loaded first on every signed-in page (templates/layout.html, fragment "scripts").
// Safety: text from job sources is only ever inserted with textContent (never as HTML), and only http(s) / mailto
// links are made clickable. No inline handlers or styles: the strict Content-Security-Policy forbids them.
'use strict';

const $ = (sel, root = document) => root.querySelector(sel);
const $$ = (sel, root = document) => [...root.querySelectorAll(sel)];
const TYPING_PAUSE_MS = 300;          // wait until the user stops typing before searching

/** A new element: attrs are class, text, on<event> handlers or any attribute; kids are elements or texts. */
function el(tag, attrs = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v == null || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on') && typeof v === 'function') e.addEventListener(k.slice(2), v);
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const kid of kids.flat()) if (kid != null && kid !== false) e.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
  return e;
}

const safeHref = url => (/^(https?:\/\/|mailto:)/i.test(url || '') ? url : null);
/** A link that opens in a new tab, or plain text when the address is not a web or mail address. */
function link(url, text, cls) {
  const href = safeHref(url);
  return href ? el('a', { href, target: '_blank', rel: 'noopener noreferrer', class: cls, text }) : el('span', { text });
}
function ago(iso) {
  if (!iso) return '';
  const s = (Date.now() - new Date(iso).getTime()) / 1000;
  if (s < 90) return 'just now';
  if (s < 3600) return Math.round(s / 60) + ' min ago';
  if (s < 86400) return Math.round(s / 3600) + ' h ago';
  return Math.round(s / 86400) + ' d ago';
}
const day = iso => (iso ? new Date(iso).toLocaleDateString(undefined, { day: 'numeric', month: 'short', year: 'numeric' }) : '');
function toast(msg) {
  const t = $('#toast');
  t.textContent = msg;
  t.classList.remove('hidden');
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => t.classList.add('hidden'), 4200);
}
function cap(s) { return s ? s[0] + s.slice(1).toLowerCase() : s; }
function empty(title, text) { return el('div', { class: 'empty' }, el('b', { text: title }), text); }
