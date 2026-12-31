// Talking to the server: api() calls the JSON API with the CSRF header and turns errors into clear messages.
// Who is signed in comes from the page itself: templates/layout.html writes the role, the user id and, for the admin's
// "View as", the viewed user onto <body> (data-role, data-user-id, data-view-as-id, data-view-as-name), so a page
// script knows at once what to show. Hiding a button is only for comfort: the server checks every request itself
// (SecurityConfig and CurrentUser). Loaded on every signed-in page, right after ui.js.
'use strict';

const pageData = document.body.dataset;   // what templates/layout.html wrote onto <body>
const state = {
  me: { id: Number(pageData.userId), role: pageData.role },
  // The admin's "View as" (/admin/view-as/{id}/...): { id, name } of the user whose data the page shows, or null
  viewAs: pageData.viewAsId ? { id: Number(pageData.viewAsId), name: pageData.viewAsName || 'this user' } : null,
  // Which page this is ('jobs', 'contacts', ...; 'admin' on every admin page), for scripts shared by several pages
  view: (pageData.page || '').startsWith('admin') ? 'admin' : pageData.page,
  statusData: null,   // the last GET /api/status (frame.js)
};

const ONLY_ADMIN = 'Only the admin can do that';
const VIEW_AS_READ_ONLY = 'You are viewing another user\'s data, read only: press "Stop" in the yellow bar to change your own';
const isAdmin = () => state.me.role === 'ADMIN';
// The admin on his own data, not a visitor's through "View as": no personal pipeline, and no skill matching of his list
const isAdminsOwnView = () => isAdmin() && !state.viewAs;

// Spring Security keeps a CSRF token in the XSRF-TOKEN cookie. Every change (POST, PUT, PATCH, DELETE) sends it back
// in the X-XSRF-TOKEN header. Another website cannot read our cookies, so it cannot send changes in the user's name.
async function readCsrfCookie() {
  if (window.cookieStore) {                         // the modern cookie API (Chrome, Edge, Safari; https or localhost)
    const cookie = await window.cookieStore.get('XSRF-TOKEN');
    return cookie ? cookie.value : '';
  }
  const prefix = 'XSRF-TOKEN=';                     // other browsers
  const cookie = document.cookie.split('; ').find(c => c.startsWith(prefix));
  return cookie ? decodeURIComponent(cookie.slice(prefix.length)) : '';
}

async function csrfToken() {
  const token = await readCsrfCookie();
  if (token) return token;
  await fetch('/api/me');                           // no cookie yet: any answer from the server sets it
  return readCsrfCookie();
}

let leavingForLogin = false;
function goToLogin() {
  if (leavingForLogin) return;           // several requests can fail at the same moment: leave only once
  leavingForLogin = true;
  location.href = '/login';
}

// Logged out (the session ended): the API answers 401, or the server sent the request on to the login page
const isLoggedOut = r => r.status === 401 || (r.redirected && /^\/login(\.html)?$/.test(new URL(r.url).pathname));

// Changes to personal data (job status, notes, steps, contacts, "My status", skills, profile, saved searches). The
// server always saves them for the logged-in user, so while the admin views another user's data they would land in
// his OWN data.
const PERSONAL_CHANGE = /^\/api\/(jobs|applications|contacts|directory|skills|profile|saved-searches|research\/\d)/;

/** Calls the JSON API. opts: method, body (sent as JSON) or file (sent as it is). Throws an Error with the server's message. */
async function api(path, opts = {}) {
  const method = opts.method || 'GET';
  const headers = {};
  let body;
  if (method !== 'GET' && state.viewAs && PERSONAL_CHANGE.test(path)) { toast(VIEW_AS_READ_ONLY); throw new Error(VIEW_AS_READ_ONLY); }
  if (method !== 'GET') headers['X-XSRF-TOKEN'] = await csrfToken();
  if (opts.file !== undefined) { body = opts.file; headers['Content-Type'] = 'application/octet-stream'; }
  else if (opts.body !== undefined) { body = JSON.stringify(opts.body); headers['Content-Type'] = 'application/json'; }
  const r = await fetch(path, { method, headers, body });
  if (isLoggedOut(r)) { goToLogin(); throw new Error('Please log in again'); }
  const data = await readJson(r);
  const serverMessage = (data && (data.error || data.message)) || ('HTTP ' + r.status);
  if (r.status === 403) {
    // A visitor asked for an admin action. The admin may do everything, so for him a 403 means the security
    // token was refused: the server's own message then says what to do ("reload the page").
    const message = isAdmin() ? serverMessage : ONLY_ADMIN;
    toast(message);
    throw new Error(message);
  }
  if (!r.ok) throw new Error(serverMessage);
  return data;
}

/** The JSON body of a response, or null when it has none (or it is not JSON). */
async function readJson(r) {
  const text = await r.text();
  try { return text ? JSON.parse(text) : null; } catch { return null; }
}

/** The address with ?userId= added while the admin views another user's data ("View as"). */
function viewAsUrl(path) {
  if (!state.viewAs) return path;
  return path + (path.includes('?') ? '&' : '?') + 'userId=' + encodeURIComponent(state.viewAs.id);
}
