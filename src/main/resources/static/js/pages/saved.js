// The Saved page (/saved, and the admin's "View as"): every job the user saved. Saving is separate from applying:
// a saved job keeps its stage, and an application stays in Applications when it is saved or not.
// The list is GET /api/jobs?status=SAVED (the user's own list: no score, skill or date filter), one page at a time.
// Uses ui.js, api.js, frame.js, pager.js and parts/job-cards.js (jobCard).
(() => {
  'use strict';
  const list = document.getElementById('savedJobs');
  if (!list) return;

  const SAVED_PAGE_SIZE = 30;
  let req = 0;
  const pager = JHPager.create({ size: SAVED_PAGE_SIZE, noun: 'saved jobs', onPage: () => load(), scrollTo: list });
  list.after(pager.element);

  async function load() {
    const my = ++req;                    // a newer request wins
    const p = new URLSearchParams({ status: 'SAVED', sort: $('#savedSort').value, page: String(pager.page), size: String(pager.size) });
    try {
      const data = await api(viewAsUrl('/api/jobs?' + p));
      if (my !== req) return;
      $('#savedSubtitle').textContent = data.total + ' saved job' + (data.total === 1 ? '' : 's');
      list.replaceChildren(...data.items.map(jobCard));
      if (!data.total) list.append(empty('No saved jobs yet', state.viewAs ? state.viewAs.name + ' has not saved a job yet.'
        : 'Press "☆ Save" on a job to keep it here. Saving is separate from applying.'));
      pager.show(data);
    } catch (err) { if (my === req) toast('Could not load your saved jobs: ' + err.message); }
  }

  $('#savedSort').addEventListener('change', () => { pager.reset(); load(); });
  // A job was changed on this page (e.g. "★ Saved" pressed again): the list shows what is saved now
  document.addEventListener('jh:jobchanged', () => load());
  load();
})();
