// "Save this search" on the Jobs page (templates/seeker/jobs.html): saves the filters of the address as jobs.js keeps
// them (q, where, exp, type, loc, company) under a name, with POST /api/saved-searches. The Home page then shows how
// many new jobs each saved search has, and the menu's "Saved searches" badge counts them together (frame.js).
// A small form under the button asks for the name (never prompt()); it starts with the search words, or else a
// summary of the filters. Job seekers only: the admin's page has no button, and "View as" hides it (own-only).
// Uses ui.js and api.js.
(() => {
  'use strict';
  const button = document.getElementById('saveSearchBtn');
  const form = document.getElementById('saveSearchForm');
  if (!button || !form || isAdmin() || state.viewAs) return;

  const NAME_LENGTH = 60;                     // as the server allows (savedsearch.SavedSearch.MAX_NAME)
  const TEXT_FILTERS = ['q', 'where', 'exp', 'type', 'loc'];
  const nameBox = $('#saveSearchName');

  /** The filters of the address: { q, where, exp, type, loc, company: [...] }; a missing one is null. */
  function currentFilters() {
    const address = new URLSearchParams(location.search);
    const filters = {};
    for (const name of TEXT_FILTERS) filters[name] = (address.get(name) || '').trim() || null;
    filters.company = address.getAll('company').map(c => c.trim()).filter(Boolean);
    return filters;
  }

  /** "“java” · Remote · Internship · Pune": the filters as the page's own controls name them. */
  function describe(filters) {
    const parts = [];
    if (filters.q) parts.push('“' + filters.q + '”');
    const place = $('#whereSeg button.on');
    parts.push(place ? place.textContent : 'India');
    if (filters.exp) parts.push($('#exp').selectedOptions[0].text);
    if (filters.type) parts.push($('#type').selectedOptions[0].text);
    if (filters.loc) parts.push(filters.loc);
    if (filters.company.length) parts.push(filters.company.length === 1 ? filters.company[0] : filters.company.length + ' companies');
    return parts.join(' · ');
  }

  function openForm() {
    const filters = currentFilters();
    $('#saveSearchWhat').textContent = 'Saves: ' + describe(filters) + '. Home shows the new jobs for it.';
    nameBox.value = (filters.q || describe(filters)).slice(0, NAME_LENGTH);
    showForm(true);
    nameBox.focus();
    nameBox.select();
  }

  function showForm(show) {
    form.classList.toggle('hidden', !show);
    button.setAttribute('aria-expanded', String(show));
  }

  async function save(e) {
    e.preventDefault();
    const name = nameBox.value.trim();
    if (!name) return toast('Give the search a name');
    const submit = form.querySelector('button[type=submit]');
    submit.disabled = true;
    try {
      const saved = await api('/api/saved-searches', { method: 'POST', body: { name, ...currentFilters() } });
      showForm(false);
      toast('Saved “' + saved.name + '”: Home shows its new jobs');
      document.dispatchEvent(new CustomEvent('jh:saved-searches-changed'));
    } catch (err) { toast('Could not save the search: ' + err.message); }
    finally { submit.disabled = false; }
  }

  button.addEventListener('click', () => (form.classList.contains('hidden') ? openForm() : showForm(false)));
  $('#saveSearchCancel').addEventListener('click', () => showForm(false));
  form.addEventListener('submit', save);
})();
