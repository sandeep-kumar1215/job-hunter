// "What jobs do you want?": a card at the top of the Profile page with the user's job preferences: target roles,
// experience level, job types, where he wants to work, education and words to avoid. On the server (MatchService)
// they decide which job titles score highest, which titles are left out, how the years a job asks for are judged and
// which regions abroad can give him matches (India is always one: everybody's main list). Saving re-scores
// his jobs in the background, like a skill change. During the admin's "View as" it shows that user's preferences,
// read only (api() refuses personal changes then). The page has a place for it: <div id="prefsMount">.
// Uses ui.js and api.js; after a save it sends "jh:prefs-saved" (pages/profile.js then loads the skills again).
// Safety (as in app.js): text only through textContent (el), no inline handlers or styles (strict CSP).
(() => {
  'use strict';
  const mount = document.getElementById('prefsMount');
  if (typeof el !== 'function' || typeof api !== 'function' || !mount) return;

  const PREFERENCES_URL = '/api/profile/preferences';
  const MAX_ROLES = 10;               // the server's limits (ProfileService)
  const MAX_AVOID_WORDS = 15;
  const MAX_ROLE_LENGTH = 60;
  const MAX_AVOID_WORD_LENGTH = 40;
  const MAX_EDUCATION_LENGTH = 200;
  const LEVEL_LABELS = { INTERNSHIP: 'Internship', FRESHER: 'Fresher', JUNIOR: 'Junior', MID: 'Mid level', SENIOR: 'Senior' };
  const JOB_TYPES = [['FULL_TIME', 'Full-time'], ['INTERNSHIP', 'Internship'], ['CONTRACT', 'Contract'], ['PART_TIME', 'Part-time']];
  // loaded: false until the saved preferences are shown. Saving an empty card would remove his saved roles and words.
  const prefs = { roles: [], avoid: [], req: 0, loaded: false };

  // ================================================================ the card (index.html stays untouched)
  const roleChips = el('div', { class: 'chips pref-chips', id: 'prefRoles' });
  const roleInput = el('input', { type: 'text', name: 'newRole', maxlength: String(MAX_ROLE_LENGTH), list: 'prefRoleIdeas',
    placeholder: 'Add a role, e.g. Data Analyst', 'aria-label': 'Add a target role', autocomplete: 'off' });
  // Offered while typing a role (a <datalist>, loadRoleIdeas); any other role works just as well
  const roleIdeas = el('datalist', { id: 'prefRoleIdeas' });
  const level = el('select', { name: 'experienceLevel', 'aria-label': 'Experience level' });
  const rangeNote = el('p', { class: 'pref-note' });
  const typeBoxes = JOB_TYPES.map(([value]) => el('input', { type: 'checkbox', name: 'jobTypes', value }));
  // "Where I want to work": India (always on) and the admin's regions abroad, as the server lists them (fillRegions)
  const INDIA = 'india';
  const regionChoices = el('div', { class: 'pref-regions' });
  let regionBoxes = [];
  const education = el('input', { type: 'text', name: 'education', maxlength: String(MAX_EDUCATION_LENGTH),
    placeholder: 'e.g. B.Tech CSE, MBA, B.Com', autocomplete: 'off' });
  const avoidChips = el('div', { class: 'chips pref-chips', id: 'prefAvoid' });
  const avoidInput = el('input', { type: 'text', name: 'newAvoidWord', maxlength: String(MAX_AVOID_WORD_LENGTH),
    placeholder: 'Add a word, e.g. night shift', 'aria-label': 'Add a word to avoid', autocomplete: 'off' });
  const defaultWords = el('p', { class: 'pref-note' });
  const saveBtn = el('button', { type: 'submit', class: 'btn primary own-only', text: 'Save preferences' });

  const form = el('form', { id: 'prefsForm', autocomplete: 'off' },
    el('div', { class: 'pref-grid' },
      el('div', { class: 'pref-field' },
        el('span', { class: 'pref-label', text: 'Target roles' }),
        roleChips,
        el('div', { class: 'pref-add own-only' }, roleInput, roleIdeas,
          el('button', { type: 'button', class: 'btn small', text: 'Add', onclick: () => addFrom(roleInput, prefs.roles, MAX_ROLES, 'roles') })),
        el('p', { class: 'pref-note', text: 'A job title with one of your roles gets the most points. Your skills still count.' })),
      el('div', { class: 'pref-field' },
        el('label', { class: 'pref-label' }, 'Experience level', level),
        rangeNote,
        el('fieldset', { class: 'pref-types' }, el('legend', { class: 'pref-label', text: 'Job types' }),
          ...JOB_TYPES.map(([, label], i) => el('label', { class: 'check' }, typeBoxes[i], label))),
        el('fieldset', { class: 'pref-types' }, el('legend', { class: 'pref-label', text: 'Where I want to work' }),
          regionChoices),
        el('p', { class: 'pref-note', text: 'India is always included. A job in a region you pick counts as one of '
          + 'your matches when it fits your skills; every region has its own list on the Jobs page anyway.' })),
      el('div', { class: 'pref-field' },
        el('label', { class: 'pref-label' }, 'Education (optional)', education),
        el('p', { class: 'pref-note', text: 'A job that asks for one of your degrees gets a few extra points; a missing one never costs any.' })),
      el('div', { class: 'pref-field' },
        el('span', { class: 'pref-label', text: 'Words to avoid in job titles' }),
        avoidChips,
        el('div', { class: 'pref-add own-only' }, avoidInput,
          el('button', { type: 'button', class: 'btn small', text: 'Add', onclick: () => addFrom(avoidInput, prefs.avoid, MAX_AVOID_WORDS, 'words') })),
        el('details', { class: 'pref-defaults' },
          el('summary', { text: 'Without target roles, titles with these words are left out too' }), defaultWords))),
    el('div', { class: 'pref-actions' }, saveBtn));

  const card = el('div', { class: 'panel prefs', id: 'prefsCard' },
    el('h2', { text: 'What jobs do you want?' }),
    el('p', { class: 'muted', text: 'Any field, any level: tell Job Hunter what you look for and every job is scored for you. '
      + 'Saving re-scores your jobs in the background.' }),
    form);
  mount.replaceWith(card);

  // ================================================================ chips: target roles and words to avoid
  /** "a, b ,c" -> ["a", "b", "c"] */
  const splitList = text => String(text || '').split(',').map(s => s.trim()).filter(Boolean);
  const sameText = (a, b) => a.toLowerCase() === b.toLowerCase();

  /** Moves what is typed in the box (several at once with commas) into the list. False when the box was empty. */
  function addFrom(input, list, max, what) {
    const items = splitList(input.value);
    if (!items.length) return false;
    for (const item of items) {
      if (list.some(x => sameText(x, item))) continue;
      if (list.length >= max) { toast('Up to ' + max + ' ' + what + ': remove one first'); break; }
      list.push(item);
    }
    input.value = '';
    renderChips();
    return true;
  }

  function chip(text, list) {
    return el('span', { class: 'chip pref-chip' }, el('span', { text }),
      el('button', { type: 'button', class: 'pref-remove own-only', title: 'Remove', 'aria-label': 'Remove ' + text, text: '×',
        onclick: () => {
          const i = list.indexOf(text);
          if (i >= 0) list.splice(i, 1);   // never splice(-1): that would remove the last chip
          renderChips();
        } }));
  }

  function renderChips() {
    roleChips.replaceChildren(...(prefs.roles.length ? prefs.roles.map(r => chip(r, prefs.roles))
      : [el('span', { class: 'muted', text: 'None yet: developer job titles count until you add your own' })]));
    // The server's rule (MatchService.exclusions): the default list applies while you have no target roles, and your
    // own words come on top of it
    const noWords = prefs.roles.length ? 'None: with your own roles, only your own words leave titles out'
      : 'None of your own: the default list below applies';
    avoidChips.replaceChildren(...(prefs.avoid.length ? prefs.avoid.map(w => chip(w, prefs.avoid))
      : [el('span', { class: 'muted', text: noWords })]));
  }

  // Enter in a box adds what was typed (instead of saving the whole form)
  for (const [input, list, max, what] of [[roleInput, prefs.roles, MAX_ROLES, 'roles'], [avoidInput, prefs.avoid, MAX_AVOID_WORDS, 'words']]) {
    input.addEventListener('keydown', e => {
      if (e.key !== 'Enter') return;
      e.preventDefault();
      addFrom(input, list, max, what);
    });
  }

  // ================================================================ experience level
  const years = (min, max) => (min === max ? min + ' years' : min + '–' + max + ' years');

  function fillLevels(levels, chosen) {
    level.replaceChildren(el('option', { value: '', text: 'Not set' }),
      ...levels.map(l => el('option', { value: l.name, text: (LEVEL_LABELS[l.name] || l.name) + ' · ' + years(l.minYears, l.maxYears) })));
    level.value = chosen || '';
  }

  function showRange(d) {
    rangeNote.textContent = 'Your range now: ' + years(d.minExperience, d.maxExperience)
      + '. Picking a level sets it to that level\'s years; fine-tune it under Search profile.';
  }

  // ================================================================ where he wants to work
  /** One box per choice (India first, always ticked: everybody's main list), ticked for the regions he picked. */
  function fillRegions(options, chosen) {
    regionBoxes = options.map(o => {
      const box = el('input', { type: 'checkbox', name: 'regions', value: o.key });
      box.checked = o.key === INDIA || chosen.includes(o.key);
      box.disabled = o.key === INDIA;
      return box;
    });
    regionChoices.replaceChildren(...options.map((o, i) => el('label', { class: 'check' }, regionBoxes[i], o.label)));
  }

  // ================================================================ loading and saving
  /** Fills the card with saved preferences (from GET or PUT). */
  function fill(d) {
    // The lists are refilled, not replaced: the Add buttons and the Enter keys hold on to these very arrays
    prefs.roles.splice(0, prefs.roles.length, ...splitList(d.targetRoles));
    prefs.avoid.splice(0, prefs.avoid.length, ...splitList(d.avoidWords));
    fillLevels(d.levels || [], d.experienceLevel);
    showRange(d);
    typeBoxes.forEach(box => { box.checked = (d.jobTypes || []).includes(box.value); });
    fillRegions(d.regionOptions || [], d.regions || [INDIA]);
    education.value = d.education || '';
    defaultWords.textContent = (d.defaultAvoidWords || []).join(', ');
    renderChips();
    prefs.loaded = true;
  }

  /** Loads the preferences of whoever the Skills tab shows (yourself, or the user of "View as"). */
  async function load() {
    const my = ++prefs.req;
    prefs.loaded = false;                          // until this answer is shown, the card may show someone else's
    try {
      const d = await api(viewAsUrl(PREFERENCES_URL));
      if (my === prefs.req) fill(d);               // a newer request wins
    } catch (err) { if (my === prefs.req) toast('Could not load your job preferences: ' + err.message); }
  }

  form.addEventListener('submit', async e => {
    e.preventDefault();
    if (!prefs.loaded) {                                             // an empty card would overwrite what he saved
      toast('Your job preferences are still loading: try again in a moment');
      return load();
    }
    addFrom(roleInput, prefs.roles, MAX_ROLES, 'roles');           // typed but not added yet counts too
    addFrom(avoidInput, prefs.avoid, MAX_AVOID_WORDS, 'words');
    const jobTypes = typeBoxes.filter(box => box.checked).map(box => box.value);
    if (!jobTypes.length) return toast('Pick at least one job type, e.g. Full-time');
    saveBtn.disabled = true;
    prefs.req++;                                                     // a load still on its way is older than this save
    const body = { targetRoles: prefs.roles.join(', '), experienceLevel: level.value, education: education.value.trim(),
      avoidWords: prefs.avoid.join(', '), jobTypes };
    // Only once the choices are shown: without them an empty list would remove the regions he picked
    if (regionBoxes.length) body.regions = regionBoxes.filter(box => box.checked && box.value !== INDIA).map(box => box.value);
    try {
      const d = await api(PREFERENCES_URL, { method: 'PUT', body });
      fill(d);
      toast('Preferences saved · your jobs are being re-scored');
      document.dispatchEvent(new CustomEvent('jh:prefs-saved'));  // the experience range and search terms may have changed
    } catch (err) { toast('Could not save your preferences: ' + err.message); }
    finally { saveBtn.disabled = false; }
  });

  /**
   * The role ideas the admin chose (Admin → Settings → Suggestions for job seekers, GET /api/site/settings).
   * Without them the box still takes any role.
   */
  async function loadRoleIdeas() {
    try {
      const site = await api('/api/site/settings');
      const roles = Array.isArray(site && site.roles) ? site.roles : [];
      roleIdeas.replaceChildren(...roles.map(role => el('option', { value: role })));
    } catch { /* no ideas: any role can still be typed */ }
  }

  renderChips();
  load();
  loadRoleIdeas();
})();
