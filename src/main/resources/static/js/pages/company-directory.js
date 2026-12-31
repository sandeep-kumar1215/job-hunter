// The company directory of a job seeker (/companies and the admin's "View as"): every company with its industry, its
// open jobs and its careers and LinkedIn pages. The server sends only those fields (companies.CompanyDirectory), one
// page at a time (pager.js), searched by name or industry and sorted by name or by open jobs. A count of open jobs
// opens the Jobs page with exactly that company's jobs. The admin's technical table is js/pages/companies.js.
// Uses ui.js, api.js and pager.js.
(() => {
  'use strict';
  const table = document.getElementById('directoryTable');
  if (!table) return;

  const DIRECTORY_PAGE_SIZE = 50;
  const COLUMNS = 4;
  const wrap = table.closest('.table-wrap');
  const search = $('#directorySearch');
  const sort = $('#directorySort');
  const pager = JHPager.create({ size: DIRECTORY_PAGE_SIZE, noun: 'companies', onPage: () => load(), scrollTo: wrap });
  wrap.after(pager.element);
  let req = 0;

  /** Loads the pager's current page with the search and the sort. */
  async function load() {
    const myReq = ++req;                   // a newer request wins
    const p = new URLSearchParams({ page: String(pager.page), size: String(pager.size), sort: sort.value });
    const q = search.value.trim();
    if (q) p.set('q', q);
    try {
      const d = await api(viewAsUrl('/api/companies?' + p));
      if (myReq !== req) return;
      const body = $('tbody', table);
      body.replaceChildren(...d.items.map(companyRow));
      if (!d.total) body.append(el('tr', {}, el('td', { colspan: String(COLUMNS), class: 'muted',
        text: q ? 'No company matches "' + q + '".' : 'No companies yet.' })));
      pager.show(d);
    } catch (err) { if (myReq === req) toast('Could not load companies: ' + err.message); }
  }

  function companyRow(c) {
    return el('tr', {},
      el('td', {}, el('div', { class: 'company-name' },
        el('span', { class: 'company-letter', 'aria-hidden': 'true', text: c.name.charAt(0).toUpperCase() }), el('b', { text: c.name }))),
      el('td', {}, c.industry ? el('span', { class: 'chip industry', text: c.industry }) : el('span', { class: 'muted', text: '–' })),
      el('td', { class: 'num' }, openJobs(c)),
      el('td', {}, el('div', { class: 'company-links' },
        c.careersUrl ? linkButton(c.careersUrl, 'Careers ↗', 'careers') : null,
        c.linkedinUrl ? linkButton(c.linkedinUrl, 'LinkedIn ↗', 'linkedin') : null)));
  }

  /** A link to another website that looks like a small button; "kind" gives it its colour and its place in the row. */
  function linkButton(url, text, kind) {
    const a = link(url, text);
    a.classList.add('link-button', kind);
    return a;
  }

  /** The open jobs as a link to them on the Jobs page, or "0". */
  function openJobs(c) {
    if (!c.openJobs) return el('span', { class: 'muted', title: 'No open jobs right now', text: '–' });
    return el('a', { href: jobsLink(c), class: 'job-count', text: String(c.openJobs), title: 'Show the open jobs at ' + c.name });
  }

  /**
   * The Jobs page with exactly the company names behind the count, as the count was made: every place, any date,
   * every score (/jobs?company=Acme&label=Acme&where=all&days=0&min=0). During "View as" it is that user's Jobs page.
   */
  function jobsLink(c) {
    const p = new URLSearchParams({ label: c.name, where: 'all', days: '0', min: '0' });
    for (const name of (c.jobCompanies.length ? c.jobCompanies : [c.name])) p.append('company', name);
    const jobsPage = state.viewAs ? '/admin/view-as/' + state.viewAs.id + '/jobs' : '/jobs';
    return jobsPage + '?' + p;
  }

  /** The search or the sort changed: back to the first page, then load. */
  function reload() {
    pager.reset();
    load();
  }

  let typingTimer;
  search.addEventListener('input', () => { clearTimeout(typingTimer); typingTimer = setTimeout(reload, TYPING_PAUSE_MS); });
  sort.addEventListener('change', reload);

  load();
})();
