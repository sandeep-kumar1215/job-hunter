// Admin → Settings → Search synonyms (admin/SearchSynonymsService; GET and PUT /api/admin/search-synonyms): groups
// of words the Jobs page's search finds for each other, one group per line, e.g.
// "intern = internship, interns, trainee, apprentice": a search for any name of a line also finds the jobs that use
// another one. An emptied box goes back to the default list; the server checks every line again and says which one
// is wrong. The page has a place for the card: <div id="searchSynonymsMount"> (templates/admin/settings.html).
// Uses ui.js (el, toast) and api.js (api, with the CSRF token). Safety: text only through textContent and value.
(() => {
  'use strict';
  const mount = document.getElementById('searchSynonymsMount');
  if (typeof el !== 'function' || typeof api !== 'function' || !mount) return;

  const API = '/api/admin/search-synonyms';
  const box = el('textarea', { name: 'synonyms', rows: '14', spellcheck: 'false', class: 'ad-lines',
    placeholder: 'intern = internship, interns, trainee, apprentice\nml = machine learning' });
  const counts = el('p', { class: 'hint' });
  const error = el('p', { class: 'hint err hidden', role: 'alert' });
  const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
  const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save synonyms' });
  const putBackDefaults = el('button', { type: 'button', class: 'btn small', text: 'Put back the default list' });
  let saved = '';
  let defaults = '';
  let maxLength = 2000;                        // the server's limit (SearchSynonymsService.MAX_LIST_LENGTH), from its answer

  const form = el('form', { class: 'ad-settings ad-site', autocomplete: 'off', novalidate: true },
    el('div', { class: 'panel stack' },
      el('h2', { text: 'Search synonyms' }),
      el('p', { class: 'muted', text: 'Words that mean the same to a job seeker. A search for one name of a line also '
        + 'finds the jobs with the others: "java internship" finds "Java Developer Intern". One group per line, the '
        + 'other names after "=", separated by commas. A short name (2 or 3 letters, like ml or qa) is only found as a '
        + 'whole word; one-letter words and filler words (in, for, jobs) are never searched for.' }),
      el('div', { class: 'ad-contact-field' },
        el('label', {}, 'Groups, one per line', box),
        el('span', { class: 'ad-sub', text: 'For example: sde = software development engineer, software engineer. '
          + 'Up to 100 groups, 12 other names each.' }),
        putBackDefaults),
      counts, error,
      el('div', { class: 'ad-save-row' }, save, unsaved,
        el('a', { href: '/admin/jobs', target: '_blank', rel: 'noopener noreferrer', text: 'Try a search on the Jobs page' }))));

  function markChanged() {
    unsaved.classList.toggle('hidden', box.value.trim() === saved);
    const groups = box.value.split('\n').filter(line => line.trim()).length;
    counts.textContent = groups + ' group' + (groups === 1 ? '' : 's') + ' · ' + box.value.trim().length + ' of '
      + maxLength + ' characters';
  }

  function showError(message) {
    error.textContent = message;
    error.classList.toggle('hidden', !message);
  }

  function fill(answer) {
    saved = answer.synonyms || '';
    defaults = answer.defaultSynonyms || '';
    maxLength = (answer.limits && answer.limits.listLength) || maxLength;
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
      const answer = await api(API, { method: 'PUT', body: { synonyms: box.value } });
      fill(answer);
      toast('Search synonyms saved · the search uses ' + answer.groups + ' groups now');
    } catch (err) { showError('Not saved: ' + err.message); }
    finally { save.disabled = false; }
  });

  mount.replaceWith(el('div', { class: 'ad-pane ad-site-pane', id: 'searchSynonyms' }, form));
  (async () => {
    try { fill(await api(API)); } catch (err) { toast('Could not load the search synonyms: ' + err.message); }
  })();
})();
