// Admin → Settings → Regions: the regions abroad that the Jobs page lists on their own (Europe, USA, Middle East,
// Japan, ...), one per line with the place names that put a job in it: "Japan = Tokyo, Osaka, Yokohama"
// (admin/RegionSettingsService; GET and PUT /api/admin/regions). India is always the first list and Remote the second;
// the regions follow in the order of the lines. An emptied box goes back to the default list. The server checks the
// box again and says which line is wrong; after a save it works out the region of every stored job again.
// Under it, "Keep every job in": the regions where every job is kept, whatever its title (PUT .../keep-every-job).
// The page has a place for the card: <div id="regionsMount"> (templates/admin/settings.html).
// Uses ui.js (el, toast) and api.js (api, with the CSRF token). Safety: text only through textContent and value.
(() => {
  'use strict';
  const mount = document.getElementById('regionsMount');
  if (typeof el !== 'function' || typeof api !== 'function' || !mount) return;

  const API = '/api/admin/regions';

  const regions = el('textarea', { name: 'regions', rows: '10', spellcheck: 'false', class: 'ad-lines',
    placeholder: 'Europe = United Kingdom, London, Germany, Berlin\nJapan = Tokyo, Osaka, Yokohama' });
  const counts = el('p', { class: 'hint' });
  const switchLine = el('p', { class: 'hint' });         // the Jobs page's switch as saved: India · Remote · ... · All
  const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
  const error = el('p', { class: 'hint err hidden', role: 'alert' });
  const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save regions' });
  const putBack = el('button', { type: 'button', class: 'btn small', text: 'Put back the default list' });
  const form = el('form', { class: 'ad-settings ad-site', autocomplete: 'off', novalidate: true },
    el('div', { class: 'panel stack' },
      el('h2', { text: 'Regions' }),
      el('p', { class: 'muted', text: 'The places abroad that get a list of their own on the Jobs page, after India (always '
        + 'first: Job Hunter is for job seekers in India) and Remote. One region per line; after "=" the place names job '
        + 'posts use for it (countries, cities, states), separated by commas, e.g. "Japan = Tokyo, Osaka, Yokohama". A job '
        + 'abroad is in the region whose place its location names first. In every region Job Hunter also keeps the '
        + 'internships and entry-level jobs it finds, for students. Job seekers pick their regions under "Where I want '
        + 'to work".' }),
      el('div', { class: 'ad-contact-field' },
        el('label', {}, 'Regions, one per line', regions),
        el('span', { class: 'ad-sub', text: 'Up to 12 regions with up to 80 place names each, 2000 characters in all; '
          + 'letters, digits, spaces and . \' ( ) & / -. A place belongs to one region only.' })),
      putBack, counts, switchLine, error,
      el('div', { class: 'ad-save-row' }, save, unsaved,
        el('a', { href: '/admin/jobs', target: '_blank', rel: 'noopener noreferrer', text: 'Open the Jobs page' }))));
  // "Keep every job in": few jobs reach Job Hunter from some regions, so none of theirs is left out
  const keepEvery = el('input', { type: 'text', name: 'keepEveryJob', maxlength: '300', autocomplete: 'off',
    placeholder: 'Middle East, Japan' });
  const keepUnsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
  const keepError = el('p', { class: 'hint err hidden', role: 'alert' });
  const keepSave = el('button', { type: 'submit', class: 'btn primary', text: 'Save' });
  const keepDefault = el('span', { class: 'ad-sub' });
  const keepForm = el('form', { class: 'ad-settings ad-site', autocomplete: 'off', novalidate: true },
    el('div', { class: 'panel stack' },
      el('h2', { text: 'Keep every job in these regions' }),
      el('p', { class: 'muted', text: 'In most regions abroad Job Hunter keeps only remote jobs, internships, entry-level '
        + 'jobs and jobs named by the search words, so the list is not filled with jobs nobody here looks for. In the '
        + 'regions named here it keeps every job it finds, whatever its title: useful where few jobs reach Job Hunter. '
        + 'Region names separated by commas; empty = none. Applies to the jobs read from the next refresh on.' }),
      el('div', { class: 'ad-contact-field' }, el('label', {}, 'Regions', keepEvery), keepDefault),
      keepError,
      el('div', { class: 'ad-save-row' }, keepSave, keepUnsaved)));
  let keepSaved = '';
  let saved = '';
  let defaults = '';

  const lineCount = text => text.split('\n').filter(line => line.trim()).length;

  function markChanged() {
    unsaved.classList.toggle('hidden', regions.value.trim() === saved);
    counts.textContent = lineCount(regions.value) + ' regions · ' + regions.value.trim().length + ' of 2000 characters';
  }

  function showError(message) {
    error.textContent = message;
    error.classList.toggle('hidden', !message);
  }

  function fillKeepEvery(answer) {
    keepSaved = answer.keepEveryJob || '';
    keepEvery.value = keepSaved;
    keepDefault.textContent = 'Default: ' + (answer.defaultKeepEveryJob || 'none');
    keepError.classList.add('hidden');
    keepUnsaved.classList.add('hidden');
  }

  function fill(answer) {
    fillKeepEvery(answer);
    saved = answer.regions || '';
    defaults = answer.defaultRegions || '';
    regions.value = saved;
    switchLine.textContent = 'The Jobs page shows: '
      + (answer.switchOptions || []).map(option => option.label).join(' · ');
    showError('');
    markChanged();
  }

  regions.addEventListener('input', markChanged);
  putBack.addEventListener('click', () => { regions.value = defaults; markChanged(); regions.focus(); });

  form.addEventListener('submit', async event => {
    event.preventDefault();
    save.disabled = true;
    try {
      const answer = await api(API, { method: 'PUT', body: { regions: regions.value } });
      fill(answer);
      toast('Regions saved · the jobs abroad are sorted into them in the background');
    } catch (err) { showError('Not saved: ' + err.message); }          // names the line and what to change
    finally { save.disabled = false; }
  });

  keepEvery.addEventListener('input', () => keepUnsaved.classList.toggle('hidden', keepEvery.value.trim() === keepSaved));
  keepForm.addEventListener('submit', async event => {
    event.preventDefault();
    keepSave.disabled = true;
    try {
      fillKeepEvery(await api(API + '/keep-every-job', { method: 'PUT', body: { regions: keepEvery.value } }));
      toast('Saved · every job of these regions is kept from the next refresh on');
    } catch (err) {
      keepError.textContent = 'Not saved: ' + err.message;          // names the region it does not know
      keepError.classList.remove('hidden');
    } finally { keepSave.disabled = false; }
  });

  mount.replaceWith(el('div', { class: 'ad-pane ad-site-pane', id: 'regionSettings' }, form, keepForm));
  (async () => {
    try {
      fill(await api(API));
    } catch (err) { toast('Could not load the regions: ' + err.message); }
  })();
})();
