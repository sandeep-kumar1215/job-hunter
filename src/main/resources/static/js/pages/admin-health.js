// Admin → Overview → Health (health/SelfTestService; GET /api/admin/health, POST /api/admin/health/run): the result
// of the newest self-test, green (all fine), amber (look at it soon) or red (job seekers miss jobs now), one line per
// check with its numbers, when it ran, and "Run self-test now". The self-test only reads the database, so the button
// answers in a few seconds. The page has a place for the card: <div id="healthMount"> (templates/admin/overview.html).
// Uses ui.js (el, toast) and api.js (api, with the CSRF token). Safety: text only through textContent (el()).
(() => {
  'use strict';
  const mount = document.getElementById('healthMount');
  if (typeof el !== 'function' || typeof api !== 'function' || !mount) return;

  const API = '/api/admin/health';
  const HISTORY_SHOWN = 14;                    // SelfTestService.KEEP_RUNS
  const STATUS_TEXT = { PASS: 'All fine', WARN: 'Look at it soon', FAIL: 'Needs action now' };
  const CHECK_TEXT = { PASS: 'Pass', WARN: 'Warning', FAIL: 'Fail' };
  /** "Tue 29 Dec, 07:00" in the browser's language. */
  const when = iso => new Date(iso).toLocaleString(undefined, { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });

  const badge = el('span', { class: 'hc-badge' });
  const ranAt = el('p', { class: 'muted hc-when' });
  const list = el('ul', { class: 'hc-list' });
  const earlierRuns = el('p', { class: 'hint hc-history' });
  const runButton = el('button', { type: 'button', class: 'btn primary', text: 'Run self-test now' });
  const card = el('section', { class: 'panel stack hc-card', id: 'health', 'aria-labelledby': 'healthTitle' },
    el('div', { class: 'view-head' },
      el('div', {}, el('h2', { id: 'healthTitle', text: 'Health' }),
        el('p', { class: 'muted', text: 'The self-test checks after every refresh and every morning that searches, '
          + 'places, internships, sources and company readers still give job seekers jobs. It only reads the database.' })),
      runButton),
    el('div', { class: 'hc-head' }, badge, ranAt),
    list, earlierRuns);

  /** "java 120 · python 45": the numbers of one check. */
  function numbersText(numbers) {
    return Object.entries(numbers || {}).map(([name, value]) => name + ' ' + value).join(' · ');
  }

  function checkLine(check) {
    const numbers = numbersText(check.numbers);
    return el('li', { class: 'hc-check ' + check.status },
      el('span', { class: 'hc-dot ' + check.status, text: CHECK_TEXT[check.status] || check.status }),
      el('div', { class: 'hc-text' },
        el('b', { text: check.title }),
        el('span', { text: check.message }),
        numbers ? el('span', { class: 'ad-sub', text: numbers }) : null));
  }

  function showReport(report, past) {
    if (!report) {
      badge.className = 'hc-badge NONE';
      badge.textContent = 'Not run yet';
      ranAt.textContent = 'No self-test has run yet. It runs after the next refresh and every day at 07:00.';
      list.replaceChildren();
      earlierRuns.textContent = '';
      return;
    }
    badge.className = 'hc-badge ' + report.overall;
    badge.textContent = STATUS_TEXT[report.overall] || report.overall;
    ranAt.textContent = 'Last run ' + when(report.ranAt) + ' (' + report.trigger + ', ' + report.tookMs + ' ms)';
    list.replaceChildren(...(report.checks || []).map(checkLine));
    earlierRuns.textContent = historyText(past || []);
  }

  /** "Earlier: Tue 29 Dec, 04:15 Pass · ...": the stored runs before the newest one. */
  function historyText(past) {
    const earlier = past.slice(1, HISTORY_SHOWN);
    if (!earlier.length) return '';
    return 'Earlier: ' + earlier.map(run => when(run.ranAt) + ' ' + (CHECK_TEXT[run.overall] || run.overall)).join(' · ');
  }

  async function load() {
    try {
      const view = await api(API);
      showReport(view.latest, view.history);
    } catch (err) { toast('Could not load the health check: ' + err.message); }
  }

  runButton.addEventListener('click', async () => {
    runButton.disabled = true;
    try {
      const report = await api(API + '/run', { method: 'POST' });
      toast('Self-test: ' + (STATUS_TEXT[report.overall] || report.overall));
      await load();
    } catch (err) { toast('The self-test could not run: ' + err.message); }
    finally { runButton.disabled = false; }
  });

  mount.replaceWith(card);
  load();
})();
