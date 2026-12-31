// Admin → Settings: the three cards that make the site the admin's own, without a code change
// (admin/SiteSettingsService; GET /api/admin/site-settings, one PUT per card):
//   Site texts                   the app name and tagline (header, tab titles, footer, sign-in pages) and the
//                                landing page's headline and sub-line
//   Suggestions for job seekers  the "Pick your skills" chips of the Jobs page and the target role ideas of the
//                                Profile page, one per line ("Spring Boot = springboot, spring-boot")
//   Cities                       the Jobs page's Location list, one city per line with its other names
// An emptied box goes back to the default. The server checks every box again and says which line is wrong.
// The page has a place for the cards: <div id="siteSettingsMount"> (templates/admin/settings.html).
// Uses ui.js (el, toast) and api.js (api, with the CSRF token). Safety: text only through textContent and value.
(() => {
  'use strict';
  const mount = document.getElementById('siteSettingsMount');
  if (typeof el !== 'function' || typeof api !== 'function' || !mount) return;

  const API = '/api/admin/site-settings';
  const MAX_LIST_LENGTH = 2000;                // the most one list may hold (SiteSettingsService.MAX_LIST_LENGTH)
  const TEXT_BOXES = [
    { key: 'appName', label: 'App name', hint: 'The header of every page, the tab titles, the footer and the sign-in pages.' },
    { key: 'tagline', label: 'Tagline', hint: 'The small line under the name in the header and on the sign-in pages.' },
    { key: 'headline', label: 'Landing page headline', hint: 'The big title of the start page for visitors (/).' },
    { key: 'subline', label: 'Landing page sub-line', hint: 'The sentence under the headline.', long: true },
  ];

  /**
   * One card: its own form, Save button, "Not saved yet" mark and the server's refusal above the button.
   * boxes: [{ key, input }]; send() saves and returns the server's answer; fill(answer) shows it.
   */
  function card(title, intro, content, saveText, previewLink) {
    const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
    const error = el('p', { class: 'hint err hidden', role: 'alert' });
    const save = el('button', { type: 'submit', class: 'btn primary', text: saveText });
    const form = el('form', { class: 'ad-settings ad-site', autocomplete: 'off', novalidate: true },
      el('div', { class: 'panel stack' }, el('h2', { text: title }), el('p', { class: 'muted', text: intro }),
        ...content, error,
        el('div', { class: 'ad-save-row' }, save, unsaved,
          previewLink ? el('a', { href: previewLink.href, target: '_blank', rel: 'noopener noreferrer', text: previewLink.text }) : null)));
    return {
      form, save,
      changed(isChanged) { unsaved.classList.toggle('hidden', !isChanged); },
      showError(message) { error.textContent = message; error.classList.toggle('hidden', !message); },
    };
  }

  /** A box with its label and hint; a textarea for the lists and the sub-line. */
  function box(label, hint, input) {
    return el('div', { class: 'ad-contact-field' }, el('label', {}, label, input), el('span', { class: 'ad-sub', text: hint }));
  }

  /** "Back to the default" for a list box: puts the default list in the box (Save keeps it). */
  function defaultButton(input, defaults, key, onChange) {
    return el('button', { type: 'button', class: 'btn small', text: 'Put back the default list',
      onclick: () => { input.value = defaults[key] || ''; onChange(); input.focus(); } });
  }

  /** Lines of a box that are not empty: "3 lines". */
  function countOf(text) {
    return text.split('\n').filter(line => line.trim()).length;
  }

  // ================================================================ Site texts
  function buildTexts() {
    const inputs = new Map(TEXT_BOXES.map(b => [b.key, b.long
      ? el('textarea', { name: b.key, rows: '3', spellcheck: 'true' })
      : el('input', { name: b.key, type: 'text', autocomplete: 'off', spellcheck: 'false' })]));
    const grid = el('div', { class: 'ad-contact-grid' }, ...TEXT_BOXES.map(b => box(b.label, b.hint, inputs.get(b.key))));
    const part = card('Site texts', 'The name and words of your site. Every page shows a change at once; an emptied box '
      + 'goes back to the default (its grey example). Visitors see the landing page when they are signed out.', [grid],
      'Save site texts');
    let saved = {};

    function fill(answer) {
      const limits = answer.limits || {};
      saved = answer.texts || {};
      for (const b of TEXT_BOXES) {
        const input = inputs.get(b.key);
        input.value = saved[b.key] || '';
        input.placeholder = (answer.defaults || {})[b.key] || '';
        if (limits[b.key]) input.maxLength = limits[b.key];
      }
      part.showError('');
      part.changed(false);
    }
    const markChanged = () => part.changed([...inputs].some(([key, input]) => input.value.trim() !== (saved[key] || '')));
    for (const input of inputs.values()) input.addEventListener('input', markChanged);

    part.form.addEventListener('submit', async event => {
      event.preventDefault();
      const body = {};
      for (const [key, input] of inputs) body[key] = input.value.trim();
      part.save.disabled = true;
      try {
        fill(await api(API + '/texts', { method: 'PUT', body }));
        toast('Site texts saved · every page shows them now');
      } catch (err) { part.showError('Not saved: ' + err.message); }
      finally { part.save.disabled = false; }
    });
    return { form: part.form, fill };
  }

  // ================================================================ Suggestions for job seekers
  function buildSuggestions() {
    const skills = el('textarea', { name: 'skills', rows: '10', spellcheck: 'false', class: 'ad-lines',
      placeholder: 'Java\nSpring Boot = springboot, spring-boot\nBlockchain = solidity, web3' });
    const roles = el('textarea', { name: 'roles', rows: '10', spellcheck: 'false', class: 'ad-lines',
      placeholder: 'Software Engineer\nHR Executive\nBlockchain Developer' });
    const counts = el('p', { class: 'hint' });
    let saved = { skills: '', roles: '' };
    let defaults = {};
    const markChanged = () => {
      part.changed(skills.value.trim() !== saved.skills || roles.value.trim() !== saved.roles);
      counts.textContent = countOf(skills.value) + ' skills · ' + countOf(roles.value) + ' roles';
    };
    const part = card('Suggestions for job seekers',
      'The skills a new job seeker can pick with one click on the Jobs page ("Pick your skills"), and the role ideas '
      + 'offered while he types a target role on the Profile page. One per line. A skill may have other names after '
      + '"=", separated by commas: a job that uses one of them matches too.',
      [el('div', { class: 'ad-contact-grid' },
        el('div', { class: 'ad-contact-field' },
          box('Skills', 'For example: HR = human resources, recruiter. Up to 60 skills, 8 other names each, '
            + MAX_LIST_LENGTH + ' characters in all.', skills),
          defaultButton(skills, defaults, 'skills', () => markChanged())),
        el('div', { class: 'ad-contact-field' },
          box('Target roles', 'For example: Blockchain Developer. Up to 60 roles, no commas.', roles),
          defaultButton(roles, defaults, 'roles', () => markChanged()))),
      counts], 'Save suggestions');

    function fill(answer) {
      saved = { skills: answer.skills || '', roles: answer.roles || '' };
      Object.assign(defaults, { skills: answer.defaultSkills || '', roles: answer.defaultRoles || '' });
      skills.value = saved.skills;
      roles.value = saved.roles;
      part.showError('');
      markChanged();
    }
    skills.addEventListener('input', markChanged);
    roles.addEventListener('input', markChanged);

    part.form.addEventListener('submit', async event => {
      event.preventDefault();
      part.save.disabled = true;
      try {
        fill(await api(API + '/suggestions', { method: 'PUT', body: { skills: skills.value, roles: roles.value } }));
        toast('Suggestions saved · job seekers see them now');
      } catch (err) { part.showError('Not saved: ' + err.message); }
      finally { part.save.disabled = false; }
    });
    return { form: part.form, fill };
  }

  // ================================================================ Cities
  function buildCities() {
    const cities = el('textarea', { name: 'cities', rows: '14', spellcheck: 'false', class: 'ad-lines',
      placeholder: 'Bengaluru = Bangalore, Bengalooru\nDelhi NCR = Delhi, New Delhi, Gurugram, Gurgaon, Noida' });
    const counts = el('p', { class: 'hint' });
    let saved = '';
    const defaults = {};
    const markChanged = () => {
      part.changed(cities.value.trim() !== saved);
      counts.textContent = countOf(cities.value) + ' cities · ' + cities.value.trim().length + ' of ' + MAX_LIST_LENGTH
        + ' characters';
    };
    const part = card('Cities',
      'The Location list of the Jobs page, in this order. One city per line; after "=" the other names job posts use '
      + 'for it, separated by commas, e.g. "Bengaluru = Bangalore, Bengalooru": a search for any of them finds the jobs '
      + 'of all. A line can also be a region: "Delhi NCR = Delhi, New Delhi, Gurugram, Noida". A name in two lines '
      + 'belongs to the smaller one ("Gurgaon" alone means Gurugram). A city that is not in the list can still be '
      + 'typed in "Another city…".',
      [box('Cities, one per line', 'Up to ' + MAX_LIST_LENGTH + ' characters in all (about 60 cities with their other '
        + 'names); letters, digits, spaces and . \' ( ) & / -',
        cities), defaultButton(cities, defaults, 'cities', () => markChanged()), counts],
      'Save cities', { href: '/admin/jobs', text: 'Open the Jobs page' });

    function fill(answer) {
      saved = answer.cities || '';
      defaults.cities = answer.defaultCities || '';
      cities.value = saved;
      part.showError('');
      markChanged();
    }
    cities.addEventListener('input', markChanged);

    part.form.addEventListener('submit', async event => {
      event.preventDefault();
      part.save.disabled = true;
      try {
        const answer = await api(API + '/cities', { method: 'PUT', body: { cities: cities.value } });
        fill(answer);
        toast('Cities saved · the Location filter uses ' + countOf(answer.cities || '') + ' cities now');
      } catch (err) { part.showError('Not saved: ' + err.message); }
      finally { part.save.disabled = false; }
    });
    return { form: part.form, fill };
  }

  // ================================================================ start
  const parts = [buildTexts(), buildSuggestions(), buildCities()];
  mount.replaceWith(el('div', { class: 'ad-pane ad-site-pane', id: 'siteSettings' }, ...parts.map(p => p.form)));
  (async () => {
    try {
      const answer = await api(API);
      for (const p of parts) p.fill(answer);
    } catch (err) { toast('Could not load the site texts, suggestions and cities: ' + err.message); }
  })();
})();
