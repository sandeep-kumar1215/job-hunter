// The job seeker's start page (/home): what changed since the last visit, from the existing APIs:
// - the newest matching jobs, marked "New" when they arrived after the last visit (GET /api/jobs?sort=new)
// - the applications by stage (GET /api/applications: its counts cover every application)
// - the HR follow-ups that are due (GET /api/contacts?due=true)
// - the user's saved searches, each with its new jobs (GET /api/saved-searches): opening one marks it seen
//   (POST /api/saved-searches/{id}/seen), Rename and Delete change it (PATCH / DELETE)
// - the counts of the status (frame.js reads GET /api/status and sends "jh:status")
// The time of the last visit is kept in this browser only (localStorage), per user.
// Uses ui.js, api.js and frame.js.
(() => {
  'use strict';
  if (!document.getElementById('homeMatches')) return;

  const MATCHES_SHOWN = 6;
  const MATCHES_LOOKED_AT = 30;          // "N new since your last visit" counts among the newest 30
  const FOLLOW_UPS_SHOWN = 5;
  const MIN_SCORE = 40;                  // as the Jobs page with "Match my skills" on
  const LAST_VISIT_KEY = 'jh.lastVisit.' + state.me.id;
  const STAGES = [['APPLIED', 'waiting for a reply'], ['ASSESSMENT', 'tests'], ['INTERVIEW', 'interviews'],
    ['OFFER', 'offers'], ['REJECTED', 'rejected']];

  /** When this user last opened the start page in this browser (null the first time); now becomes the new "last". */
  function takeLastVisit() {
    let last = null;
    try {
      last = localStorage.getItem(LAST_VISIT_KEY);
      localStorage.setItem(LAST_VISIT_KEY, new Date().toISOString());
    } catch { /* private mode: every visit is the first */ }
    return last ? new Date(last) : null;
  }

  const tile = (n, label, href) => el(href ? 'a' : 'div', { class: 'kpi' + (href ? ' kpi-link' : ''), href },
    el('b', { text: String(n ?? 0) }), el('span', { text: label }));

  // ================================================================ the counts at the top
  function showStats(s) {
    const by = s.byStatus || {};
    // the active applications, counted by the server as for the menu's badge and the Applications page
    const inProgress = Number(s.activeApplications) || 0;
    $('#homeStats').replaceChildren(
      tile(s.newToday, 'new matches today', '/jobs?days=1'),
      tile(s.goodToday, 'strong matches today', '/jobs?days=1&min=60'),
      tile(inProgress, 'applications in progress', '/applications'),
      tile(by.SAVED || 0, 'saved jobs', '/saved'),
      tile(s.contactsDue || 0, 'follow-ups due', '/contacts?due=true'));
    $('#homeSkills').classList.toggle('hidden', s.hasSkills !== false);
  }

  // ================================================================ new matches since the last visit
  async function loadMatches(lastVisit) {
    const box = $('#homeMatches');
    try {
      const profile = await api('/api/profile');
      const p = new URLSearchParams({ sort: 'new', days: '30', size: String(MATCHES_LOOKED_AT),
        minScore: String(profile.skillMode ? MIN_SCORE : 0) });
      const data = await api('/api/jobs?' + p);
      const isNew = j => !lastVisit || new Date(j.firstSeen) > lastVisit;
      const fresh = data.items.filter(isNew).length;
      $('#homeMatchesNote').textContent = !lastVisit ? 'Fresh picks for you.'
        : fresh ? fresh + (fresh === MATCHES_LOOKED_AT ? '+' : '') + ' new since your last visit (' + ago(lastVisit.toISOString()) + ').'
          : 'You\'re all caught up. Here are the latest ones.';
      box.replaceChildren(...data.items.slice(0, MATCHES_SHOWN).map(j => matchRow(j, isNew(j) && !!lastVisit)));
      if (!data.items.length) box.append(empty('No matching jobs yet', 'Pick your skills, or widen your search on the Jobs page.'));
    } catch (err) { box.replaceChildren(el('p', { class: 'muted', text: 'Could not load the jobs: ' + err.message })); }
  }

  /** One job: its score as a ring, the title over company and place, and on the right its labels and when it was found. */
  function matchRow(j, isNew) {
    const ring = el('div', { class: 'ring small ' + (j.score >= 70 ? 'good' : j.score >= 50 ? 'mid' : ''), title: 'Match score ' + j.score + ' of 100' },
      el('span', { text: String(j.score) }));
    ring.style.setProperty('--p', String(j.score));
    return el('div', { class: 'item home-job' }, ring,
      el('div', { class: 'what' },
        el('a', { href: '/jobs/' + encodeURIComponent(j.id), class: 'home-job-title', text: j.title }),
        el('div', { class: 'home-job-where' }, el('b', { text: j.company || 'Company not named' }),
          j.location ? el('span', { text: j.location }) : null)),
      el('div', { class: 'chips' },
        isNew ? el('span', { class: 'chip info', text: 'New' }) : null,
        j.remote ? el('span', { class: 'chip', text: 'Remote' }) : null,
        j.overseas ? el('span', { class: 'chip abroad', text: 'Abroad' }) : null,
        el('span', { class: 'home-job-when', text: ago(j.firstSeen) })));
  }

  // ================================================================ applications by stage
  async function loadPipeline() {
    const box = $('#homePipeline');
    try {
      const d = await api('/api/applications?size=1');
      const counts = d.counts || {};
      box.replaceChildren(...STAGES.map(([stage, label]) => tile(counts[stage] || 0, label, '/applications')));
      $('#homePipelineNote').textContent = d.total
        ? d.total + ' application' + (d.total === 1 ? '' : 's') + ' · ' + (d.responseRate || 0) + '% got a reply'
        : 'No applications yet: press "Apply" on a job, or pick "Applied" in its stage list.';
    } catch (err) { box.replaceChildren(el('p', { class: 'muted', text: 'Could not load your applications: ' + err.message })); }
  }

  // ================================================================ follow-ups due
  async function loadFollowUps() {
    const box = $('#homeFollowUps');
    try {
      const d = await api('/api/contacts?due=true&size=' + FOLLOW_UPS_SHOWN);
      const items = (d && d.items) || [];
      box.replaceChildren(...items.map(c => el('div', { class: 'item' },
        el('div', { class: 'what' }, el('b', { text: c.name || c.email || c.phone || 'Contact' }),
          el('div', { class: 'muted', text: [c.role, c.company].filter(Boolean).join(' · ') })),
        el('span', { class: 'chip warn', text: c.nextFollowUp ? 'Due ' + day(c.nextFollowUp) : 'Due' }))));
      if (!items.length) box.append(el('p', { class: 'muted', text: 'No follow-up is due. Contacts you add get a follow-up date.' }));
    } catch (err) { box.replaceChildren(el('p', { class: 'muted', text: 'Could not load your contacts: ' + err.message })); }
  }

  // ================================================================ saved searches and their new jobs
  const NAME_LENGTH = 60;                // as the server allows (savedsearch.SavedSearch.MAX_NAME)
  const MAX_NEW_SHOWN = 999;             // the server stops counting there (SavedSearchService.MAX_NEW_COUNT)
  const SAVED_SEARCHES = '/api/saved-searches';

  async function loadSavedSearches() {
    const box = $('#savedSearchList');
    if (!box) return;
    try {
      const d = await api(viewAsUrl(SAVED_SEARCHES));
      showSavedSearches(d || {});
    } catch (err) { box.replaceChildren(el('p', { class: 'muted', text: 'Could not load your saved searches: ' + err.message })); }
  }

  function showSavedSearches(d) {
    const items = d.items || [];
    const totalNew = Number(d.totalNew) || 0;
    $('#savedSearchesNote').textContent = !items.length
      ? 'Press "☆ Save this search" on the Jobs page: new jobs for it then show here, and next to "Saved searches" in the menu.'
      : (totalNew ? newLabel(totalNew) + ' job' + (totalNew === 1 ? '' : 's') + ' since you last looked'
        : 'No new jobs since you last looked') + ' · ' + items.length + ' of ' + d.limit + ' saved searches';
    $('#savedSearchList').replaceChildren(...items.map(savedSearchRow));
    // the menu's badge shows the same total (frame.js)
    document.dispatchEvent(new CustomEvent('jh:saved-searches', { detail: { totalNew } }));
  }

  const newLabel = n => (n >= MAX_NEW_SHOWN ? MAX_NEW_SHOWN + '+' : String(n)) + ' new';

  /** One saved search: its name (opens the Jobs page with its filters), its filters, "N new", Rename and Delete. */
  function savedSearchRow(s) {
    const row = el('div', { class: 'item saved-search', 'data-id': s.id });
    const href = String(s.jobsLink || '').startsWith('/jobs?') ? s.jobsLink : '/jobs';
    const open = el('a', { href, text: s.name, title: 'Open the jobs of this search, newest first' });
    open.addEventListener('click', e => openSavedSearch(e, s, href));
    const fresh = Number(s.newCount) || 0;
    row.append(
      el('div', { class: 'what' }, open, el('div', { class: 'muted', text: s.summary })),
      el('div', { class: 'acts' },
        el('span', { class: 'chip' + (fresh ? ' info' : ''), text: fresh ? newLabel(fresh) : 'no new jobs' }),
        el('button', { type: 'button', class: 'btn small own-only', text: 'Rename', onclick: () => startRename(row, s) }),
        el('button', { type: 'button', class: 'btn small own-only', text: 'Delete', onclick: () => deleteSavedSearch(s) })));
    return row;
  }

  /**
   * Opening a saved search marks it seen, so its "N new" starts again from 0. A plain click waits for that before it
   * leaves; a click for a new tab (Ctrl, ⌘, Shift, middle button) lets the browser open it at once.
   */
  async function openSavedSearch(e, s, href) {
    if (state.viewAs) return;                          // the admin's "View as" reads only
    const newTab = e.ctrlKey || e.metaKey || e.shiftKey || e.button !== 0;
    const seen = api(SAVED_SEARCHES + '/' + encodeURIComponent(s.id) + '/seen', { method: 'POST' }).catch(() => null);
    if (newTab) { seen.then(loadSavedSearches); return; }
    e.preventDefault();
    await seen;
    location.href = href;
  }

  /** Rename: a small form in place of the name (never prompt()). */
  function startRename(row, s) {
    const input = el('input', { name: 'savedSearchName', maxlength: String(NAME_LENGTH), 'aria-label': 'New name', value: s.name });
    const form = el('form', { autocomplete: 'off' }, input,
      el('button', { type: 'submit', class: 'btn small primary', text: 'Save' }),
      el('button', { type: 'button', class: 'btn small', text: 'Cancel', onclick: loadSavedSearches }));
    form.addEventListener('submit', async e => {
      e.preventDefault();
      const name = input.value.trim();
      if (!name) return toast('Give the search a name');
      try {
        await api(SAVED_SEARCHES + '/' + encodeURIComponent(s.id), { method: 'PATCH', body: { name } });
        toast('Renamed to “' + name + '”');
        loadSavedSearches();
      } catch (err) { toast('Could not rename it: ' + err.message); }
    });
    row.replaceChildren(form);
    input.focus();
    input.select();
  }

  async function deleteSavedSearch(s) {
    if (!window.confirm('Delete the saved search “' + s.name + '”? Its jobs stay on the Jobs page.')) return;
    try {
      await api(SAVED_SEARCHES + '/' + encodeURIComponent(s.id), { method: 'DELETE' });
      toast('Deleted “' + s.name + '”');
      loadSavedSearches();
    } catch (err) { toast('Could not delete it: ' + err.message); }
  }

  document.addEventListener('jh:status', e => showStats(e.detail || {}));
  if (state.statusData) showStats(state.statusData);
  loadMatches(takeLastVisit());
  loadSavedSearches();
  loadPipeline();
  loadFollowUps();
})();
