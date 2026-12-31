// The admin's technical company table (/admin/companies): every company with its job system, its estimates, its last
// read and its error or note; the admin adds a company by its careers page and chooses which companies Job Hunter
// reads (the "Read" column). A job seeker never gets these fields: his /companies is js/pages/company-directory.js.
// One page at a time from the server (pager.js); the search runs on the server too (name, job system, industry), so it
// covers every company. The company lists of the research workbook (parts/company-lists.js) follow on the same page.
// Uses ui.js, api.js and pager.js.
(() => {
  'use strict';
  if (!document.getElementById('companiesTable')) return;

  const COMPANIES_PAGE_SIZE = 50;
  const COLUMNS = 8;
  const companiesWrap = $('#companiesTable').closest('.table-wrap');
  const companiesPager = JHPager.create({ size: COMPANIES_PAGE_SIZE, noun: 'companies', onPage: () => loadCompanies(), scrollTo: companiesWrap });
  companiesWrap.after(companiesPager.element);
  let companiesReq = 0;

  async function loadCompanies() {
    const myReq = ++companiesReq;          // a newer request wins
    const p = new URLSearchParams({ page: String(companiesPager.page), size: String(companiesPager.size) });
    const q = $('#companyFilter').value.trim();
    if (q) p.set('q', q);
    try {
      const d = await api('/api/companies?' + p);
      if (myReq !== companiesReq) return;
      const body = $('#companiesTable tbody');
      body.replaceChildren(...d.items.map(companyRow));
      if (!d.total) body.append(el('tr', {}, el('td', { colspan: String(COLUMNS), class: 'muted', text: q ? 'No company matches "' + q + '".' : 'No companies yet.' })));
      companiesPager.show(d);
    } catch (err) { if (myReq === companiesReq) toast('Could not load companies: ' + err.message); }
  }

  function companyRow(c) {
    const box = el('input', { type: 'checkbox', name: 'enabled', title: 'Read this company' });
    box.checked = c.enabled;
    box.disabled = !c.supported;
    box.addEventListener('change', async () => {
      try {
        await api('/api/companies/' + c.id, { method: 'PATCH', body: { enabled: box.checked } });
        c.enabled = box.checked;
        toast(c.name + (box.checked ? ' will be read' : ' skipped from now on'));
      } catch (err) { box.checked = c.enabled; toast('Could not save: ' + err.message); }
    });
    const system = c.supported ? el('span', { class: 'chip info', text: c.ats }) : el('span', { class: 'muted', text: 'link only' });
    // The company with its careers page and LinkedIn page, and its industry under the name
    const name = el('td', {}, c.careersUrl ? link(c.careersUrl, c.name) : c.name,
      c.linkedinUrl ? [' · ', link(c.linkedinUrl, 'LinkedIn')] : null,
      c.industry ? el('div', { class: 'meta', text: c.industry }) : null);
    const note = c.lastError ? el('td', { class: 'err', text: c.lastError }) : el('td', { class: 'muted', text: c.discoveryNote || '' });
    return el('tr', {},
      name, el('td', {}, system),
      el('td', { text: c.pay || '' }), el('td', { text: c.javaFit || '' }),
      el('td', { class: 'nowrap', text: c.lastFetched ? ago(c.lastFetched) : '—' }), el('td', { text: c.lastCount ?? '—' }),
      note, el('td', {}, box));
  }

  let companyTimer;
  $('#companyFilter').addEventListener('input', () => {
    clearTimeout(companyTimer);
    companyTimer = setTimeout(() => { companiesPager.reset(); loadCompanies(); }, TYPING_PAUSE_MS);   // a new search starts on page 1
  });
  // Only the admin's page has the form (the server refuses POST /api/companies for anybody else)
  $('#companyForm')?.addEventListener('submit', async e => {
    e.preventDefault();
    const f = e.target;
    toast('Looking at ' + f.careersUrl.value + '…');
    try {
      const r = await api('/api/companies', { method: 'POST', body: { name: f.name.value, careersUrl: f.careersUrl.value } });
      toast(r.name + ': ' + r.message);
      f.reset();
      loadCompanies();
    } catch (err) { toast('Could not add: ' + err.message); }
  });

  loadCompanies();
})();
