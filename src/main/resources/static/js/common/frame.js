// The live parts of the page frame (templates/layout.html): the badges of the navigation (active applications,
// follow-ups due), the admin's refresh state and "Refresh all", and the desktop alerts.
// It reads GET /api/status now and then and tells the page about it with a "jh:status" event; when the admin's
// refresh has just finished it also sends "jh:refreshed" (the Jobs and Sources pages then load again).
// loadStatus() and pollSoon() are for the page scripts: after a change they ask for fresh counts.
// Loaded on every signed-in page after ui.js and api.js.
'use strict';

const POLL_BUSY_MS = 4000;            // the admin's status poll while a refresh runs
const POLL_ADMIN_MS = 20000;          // the admin's status poll otherwise
const POLL_VISITOR_MS = 60000;        // visitors poll less often, always: many of them share one server
const POLL_RETRY_MS = 10000;
const POLL_SOON_MS = 1500;
const frame = { timer: null, req: 0, wasRunning: false, lastGood: null };

/** Ask for fresh counts in a moment (an action just started something). */
function pollSoon() { clearTimeout(frame.timer); frame.timer = setTimeout(loadStatus, POLL_SOON_MS); }

/** Reads the status and updates the frame. The admin gets the full status; a visitor only his own counts. */
async function loadStatus() {
  clearTimeout(frame.timer);
  const myReq = ++frame.req;                  // an older answer is never shown
  try {
    const s = await api(viewAsUrl('/api/status'));
    if (myReq !== frame.req) return;
    state.statusData = s;
    showBadges(s);
    showRunState(s);
    alertStrongMatches(s);
    alertFollowUpsDue(s);
    document.dispatchEvent(new CustomEvent('jh:status', { detail: s }));
    if (isAdmin() && frame.wasRunning && !s.running) refreshFinished(s);
    frame.wasRunning = !!s.running;
    frame.timer = setTimeout(loadStatus, nextPollMs(s));
  } catch (err) {
    if (leavingForLogin || myReq !== frame.req) return;
    const run = $('#runState');
    if (run) run.textContent = 'App not reachable';
    frame.timer = setTimeout(loadStatus, POLL_RETRY_MS);
  }
}

function setBadge(id, n) {
  const badge = document.getElementById(id);
  if (badge) badge.textContent = n ? String(n) : '';
}

/**
 * The small numbers next to Applications and My contacts. Applications: the active applications (applied, at a test
 * or interview, or with an offer), the same count as the Applications page's "active" (UserJobService). Jobs has no
 * number: a count of the platform's new jobs never matched the user's own list.
 */
function showBadges(s) {
  const active = Number(s.activeApplications) || 0;
  setBadge('navApps', active);
  const apps = document.getElementById('navApps');
  if (apps) apps.title = active + ' active application' + (active === 1 ? '' : 's')
    + ': applied, at a test or interview, or with an offer (rejected ones do not count)';
  setBadge('navContacts', Number(s.contactsDue) || 0);
  const contacts = document.getElementById('navContacts');
  if (contacts) contacts.classList.toggle('due', Number(s.contactsDue) > 0);
}

/** The admin's line under the navigation: what the refresh is doing, or when it last finished. */
function showRunState(s) {
  const run = $('#runState');
  if (!run) return;
  run.classList.toggle('busy', !!s.running);
  run.textContent = s.running
    ? (s.current || 'Working…') + (s.progress ? ' · ' + s.progress : '')
    : (s.lastFinished ? 'Last refresh ' + ago(s.lastFinished) : 'Refreshes on a schedule');
  const button = $('#refreshBtn');
  if (button) button.disabled = !!s.running;
}

/** The admin's refresh or search has just ended. */
function refreshFinished(s) {
  toast('Done — ' + (s.lastExplore ? 'the refresh or search finished' : 'refresh finished'));
  document.dispatchEvent(new CustomEvent('jh:refreshed', { detail: s }));
}

// Only the admin follows a running refresh closely. A refresh can run for an hour: if every visitor polled every
// few seconds meanwhile, the visitors would slow the server down.
function nextPollMs(s) {
  if (!isAdmin()) return POLL_VISITOR_MS;
  return s.running ? POLL_BUSY_MS : POLL_ADMIN_MS;
}

// ================================================================== desktop alerts (opt-in on the Jobs page)
const alertsOn = () => !state.viewAs && localStorage.getItem('notify') === '1'
  && 'Notification' in window && Notification.permission === 'granted';

/** "2 new strong match(es)" while a page is open: only about your own jobs, never during "View as". */
function alertStrongMatches(s) {
  if (alertsOn() && frame.lastGood != null && s.goodToday > frame.lastGood) {
    new Notification('Job Hunter', { body: (s.goodToday - frame.lastGood) + ' new strong match(es)' });
  }
  frame.lastGood = s.goodToday;
}

/** One alert a day when HR follow-ups are due; a click opens My contacts. */
function alertFollowUpsDue(s) {
  const n = Number(s.contactsDue) || 0;
  if (!n || !alertsOn() || isAdmin()) return;
  const today = new Date().toISOString().slice(0, 10);
  try {
    if (localStorage.getItem('contactsNotified') === today) return;
    localStorage.setItem('contactsNotified', today);
  } catch { return; }
  const alert = new Notification('Job Hunter', { body: n + ' HR follow-up' + (n === 1 ? '' : 's') + ' due today', tag: 'jh-contacts-due' });
  alert.onclick = () => { window.focus(); location.href = '/contacts?due=true'; alert.close(); };
}

// ================================================================== saved searches: their new jobs (job seekers)
// The menu's "Saved searches" badge: the new jobs of all the user's saved searches together (GET /api/saved-searches,
// one count per saved search on the server), hidden at 0 like the other badges. Read every few minutes only: new
// jobs arrive with the refreshes, not by the second. The Home page lists them itself and sends "jh:saved-searches"
// with the total, so the frame does not ask again there; the Jobs page sends "jh:saved-searches-changed" after saving.
const SAVED_SEARCHES_POLL_MS = 300000;
const MAX_NEW_SHOWN = 999;                    // the server stops counting there (SavedSearchService.MAX_NEW_COUNT)
const savedSearchBadge = { timer: null };

function showSavedSearchBadge(totalNew) {
  const badge = document.getElementById('navSearches');
  if (!badge) return;
  const n = Number(totalNew) || 0;
  badge.textContent = n ? (n >= MAX_NEW_SHOWN ? MAX_NEW_SHOWN + '+' : String(n)) : '';
  badge.title = n + ' new job' + (n === 1 ? '' : 's') + ' for your saved searches since you last opened them';
}

async function loadSavedSearchBadge() {
  clearTimeout(savedSearchBadge.timer);
  savedSearchBadge.timer = setTimeout(loadSavedSearchBadge, SAVED_SEARCHES_POLL_MS);
  try {
    const d = await api('/api/saved-searches');
    showSavedSearchBadge(d && d.totalNew);
  } catch { /* the status poll already says when the app cannot be reached */ }
}

(() => {
  if (isAdmin() || state.viewAs || !document.getElementById('navSearches')) return;
  document.addEventListener('jh:saved-searches', e => showSavedSearchBadge(e.detail && e.detail.totalNew));
  document.addEventListener('jh:saved-searches-changed', loadSavedSearchBadge);
  if (state.view === 'home') savedSearchBadge.timer = setTimeout(loadSavedSearchBadge, SAVED_SEARCHES_POLL_MS);
  else loadSavedSearchBadge();
})();

// ================================================================== "Refresh all" (admin)
(() => {
  const button = $('#refreshBtn');
  if (!button) return;
  button.addEventListener('click', async () => {
    try {
      const r = await api('/api/refresh', { method: 'POST' });
      toast(r.started ? 'Refreshing every source — this takes a few minutes' : 'A refresh is already running');
      pollSoon();
    } catch (err) { toast('Could not start the refresh: ' + err.message); }
  });
})();

loadStatus();
