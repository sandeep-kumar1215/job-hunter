// Admin → Settings → Self-test searches (health/HealthSearchesService; GET and PUT /api/admin/health/searches): the
// searches the daily self-test runs on the Jobs page's query, one per line ("java", "data analyst"). Each must find
// open jobs; 0 jobs turns the Health card red. An emptied box goes back to the default list; the server checks every
// line again and says which one is wrong. The page has a place for the card: <div id="healthSearchesMount">
// (templates/admin/settings.html). Uses ui.js (el, toast) and api.js (api, with the CSRF token).
// Safety: text only through textContent and value.
(() => {
  'use strict';
  const mount = document.getElementById('healthSearchesMount');
  if (typeof el !== 'function' || typeof api !== 'function' || !mount) return;

  const API = '/api/admin/health/searches';
  const box = el('textarea', { name: 'healthSearches', id: 'healthSearches', rows: '8', spellcheck: 'false',
    class: 'ad-lines', placeholder: 'internship\njava\ndata analyst' });
  const counts = el('p', { class: 'hint' });
  const error = el('p', { class: 'hint err hidden', role: 'alert' });
  const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
  const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save searches' });
  const putBackDefaults = el('button', { type: 'button', class: 'btn small', text: 'Put back the default list' });
  let saved = '';
  let defaults = '';
  let maxSearches = 20;                        // the server's limit (HealthSearchesService.MAX_SEARCHES), from its answer

  const form = el('form', { class: 'ad-settings ad-site', autocomplete: 'off', novalidate: true },
    el('div', { class: 'panel stack' },
      el('h2', { text: 'Self-test searches' }),
      el('p', { class: 'muted', text: 'The searches the self-test runs after every refresh and every morning, as a '
        + 'student would type them on the Jobs page (all places, "Match my skills" off). A search with no open job '
        + 'turns the Health card on the Overview red; fewer than 5 jobs turns it amber. One search per line.' }),
      el('div', { class: 'ad-contact-field' },
        el('label', { for: 'healthSearches', text: 'Searches, one per line' }), box,
        el('span', { class: 'ad-sub', text: 'For example: internship, java, data analyst. Up to 20 searches.' }),
        putBackDefaults),
      counts, error,
      el('div', { class: 'ad-save-row' }, save, unsaved,
        el('a', { href: '/admin#health', text: 'See the Health card' }))));

  function markChanged() {
    unsaved.classList.toggle('hidden', box.value.trim() === saved);
    const searches = box.value.split('\n').filter(line => line.trim()).length;
    counts.textContent = searches + ' of ' + maxSearches + ' searches';
  }

  function showError(message) {
    error.textContent = message;
    error.classList.toggle('hidden', !message);
  }

  function fill(answer) {
    saved = answer.searches || '';
    defaults = answer.defaultSearches || '';
    maxSearches = (answer.limits && answer.limits.searches) || maxSearches;
    box.value = saved;
    showError('');
    markChanged();
  }

  box.addEventListener('input', markChanged);
  putBackDefaults.addEventListener('click', () => { box.value = defaults; markChanged(); box.focus(); });
  form.addEventListener('submit', async event => {
    event.preventDefault();
    save.disabled = true;
    try {
      const answer = await api(API, { method: 'PUT', body: { searches: box.value } });
      fill(answer);
      toast('Self-test searches saved · ' + answer.count + ' searches');
    } catch (err) { showError('Not saved: ' + err.message); }
    finally { save.disabled = false; }
  });

  mount.replaceWith(el('div', { class: 'ad-pane ad-site-pane', id: 'selfTestSearches' }, form));
  (async () => {
    try { fill(await api(API)); } catch (err) { toast('Could not load the self-test searches: ' + err.message); }
  })();
})();
