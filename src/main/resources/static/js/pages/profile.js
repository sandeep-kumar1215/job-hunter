// Skills and the search profile: the job seeker's /profile ("Profile & skills", with "What jobs do you want?" from
// parts/preferences.js) and the admin's /admin/search, where the same skills are his "Search words": the scheduled
// refresh searches the job sources with them. During "View as" the page shows that user's skills, read only.
// Every change re-scores the user's jobs in the background on the server.
// Uses ui.js, api.js and frame.js.
(() => {
  'use strict';
  if (!document.getElementById('skillsTable')) return;

  const termFor = name => (/(developer|engineer|sde)/i.test(name) ? name : name + ' developer');

  async function loadSkills() {
    try {
      const [skills, prof] = await Promise.all([api(viewAsUrl('/api/skills')), api(viewAsUrl('/api/profile'))]);
      const tbody = $('#skillsTable tbody');
      tbody.replaceChildren(...skills.map(skillRow));
      const f = $('#profileForm');
      f.minExperience.value = prof.minExperience;
      f.maxExperience.value = prof.maxExperience;
      f.extraSearchTerms.value = prof.extraSearchTerms || '';
      f.generalSearchTerms.value = prof.generalSearchTerms || '';
      f.maxSearchTerms.value = prof.maxSearchTerms;
      f.useSkills.checked = prof.skillMode;
      showTerms(prof);
    } catch (err) { toast('Could not load skills: ' + err.message); }
  }
  function showTerms(prof) {
    $('#effectiveTerms').replaceChildren(el('span', { class: 'muted', text: termsLabel(prof) }),
      ...prof.effectiveSearchTerms.map(t => el('span', { class: 'chip info', text: t })));
  }
  function termsLabel(prof) {
    if (isAdminsOwnView()) return 'Your search words: ';
    return prof.skillMode ? 'Searching with: ' : 'General search with: ';
  }

  /**
   * The admin's "Search with my skills" box (Search page). His job list is never matched to skills, so his
   * "Match my skills" setting only decides which of his words the scheduled refresh searches with
   * (ProfileService.searchTerms): his skills and extra terms (on), or his general search terms only (off).
   */
  async function saveSearchWithSkills(e) {
    const on = e.target.checked;
    try {
      const p = await api('/api/profile', { method: 'PUT', body: { skillMode: on } });
      showTerms(p);
      toast(on ? 'The refresh searches with your skills and extra terms' : 'The refresh searches with your general terms only');
    } catch (err) { e.target.checked = !on; toast('Could not save: ' + err.message); }
  }
  $('#profileForm').elements.useSkills.addEventListener('change', saveSearchWithSkills);
  function skillRow(s) {
    const patch = async body => {
      try { const r = await api('/api/skills/' + s.id, { method: 'PATCH', body }); toast('Saved · ' + r.rescored + ' job(s) re-scored'); }
      catch (err) { toast('Could not save: ' + err.message); loadSkills(); }   // not saved: the table shows the saved values again
    };
    const weight = el('input', { type: 'number', name: 'weight', min: '1', max: '25', value: String(s.weight) });
    weight.addEventListener('change', () => patch({ weight: Number(weight.value) }));
    const core = el('input', { type: 'checkbox', name: 'core', title: 'Core skill' }); core.checked = s.core;
    core.addEventListener('change', () => patch({ core: core.checked }));
    const search = el('input', { type: 'checkbox', name: 'searchable', title: 'Use as a search term' }); search.checked = s.searchable;
    search.addEventListener('change', () => patch({ searchable: search.checked }));
    const aliases = el('input', { type: 'text', name: 'aliases', value: s.aliases || '', placeholder: 'add…', autocomplete: 'off', title: 'Other spellings, comma separated (e.g. springboot, spring-boot)' });
    aliases.addEventListener('change', () => patch({ aliases: aliases.value }));
    return el('tr', {},
      el('td', {}, el('b', { text: s.name })), el('td', {}, weight), el('td', {}, core), el('td', {}, search), el('td', {}, aliases),
      el('td', {},
        el('button', { class: 'btn small admin-only', text: 'Explore', title: 'Search every keyword source for this skill now', onclick: async () => {
          const term = termFor(s.name);
          try {
            const r = await api('/api/explore', { method: 'POST', body: { terms: [term] } });
            if (!r.started) return toast('Another refresh is running — try again in a moment');
            // The admin's Jobs page shows what the search finds (its banner follows the search until it ends)
            location.href = '/admin/jobs?foundBy=' + encodeURIComponent(term.toLowerCase());
          } catch (err) { toast(err.message); }
        } }), ' ',
        el('button', { class: 'btn small ghost danger', text: 'Remove', onclick: async () => {
          if (!confirm('Remove the skill "' + s.name + '"? Jobs are re-scored without it.')) return;
          try { const r = await api('/api/skills/' + s.id, { method: 'DELETE' }); toast('Removed · ' + r.rescored + ' job(s) re-scored'); loadSkills(); }
          catch (err) { toast(err.message); }
        } })));
  }
  $('#addSkill').addEventListener('submit', async e => {
    e.preventDefault();
    const f = e.target;
    try {
      const r = await api('/api/skills', { method: 'POST', body: { name: f.name.value, weight: Number(f.weight.value), core: f.core.checked, searchable: f.searchable.checked } });
      toast('Added "' + r.skill.name + '" · ' + r.rescored + ' job(s) re-scored');
      f.name.value = '';
      loadSkills();
    } catch (err) { toast('Could not add: ' + err.message); }
  });
  $('#profileForm').addEventListener('submit', async e => {
    e.preventDefault();
    const f = e.target;
    try {
      const p = await api('/api/profile', { method: 'PUT', body: {
        minExperience: Number(f.minExperience.value), maxExperience: Number(f.maxExperience.value),
        extraSearchTerms: f.extraSearchTerms.value, generalSearchTerms: f.generalSearchTerms.value, maxSearchTerms: Number(f.maxSearchTerms.value) } });
      toast('Profile saved' + (p.rescored ? ' · ' + p.rescored + ' job(s) re-scored' : ''));
      showTerms(p);
    } catch (err) { toast('Could not save: ' + err.message); }
  });

  // "What jobs do you want?" was saved (parts/preferences.js): the experience range and search terms may have changed
  document.addEventListener('jh:prefs-saved', loadSkills);
  loadSkills();
})();
