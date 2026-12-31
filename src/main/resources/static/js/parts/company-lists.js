// Company lists: the lists the admin makes on Admin → Company lists (any number, any name: "Salesforce", "SDE",
// "Blockchain developer", ...), each next to the jobs found right now, on the Companies pages (/companies,
// /admin/companies and "View as"): this file fills the page's <div id="companyListsMount">.
// The tabs come from the server (/api/research/lists: the visible lists, in the admin's order; the admin sees every
// list), each with its description; nothing in this file names a list. Everybody keeps his own "My status"; only the
// admin can re-import or upload the research workbook, and only his own page shows how Job Hunter reads a company (its
// job system, "feed"): a job seeker sees its careers page. The server filters, sorts and pages the rows: one page comes
// back at a time. A count of open jobs opens the Jobs page for exactly that company (/jobs?company=...); the
// "Matching" count opens its jobs with the list's keyword (or, for a list without keywords, the ones matching your
// skills). Uses ui.js, api.js and pager.js (JHPager).
// Safety (as in app.js): text is only inserted with textContent and only http(s) links become clickable.
(() => {
  'use strict';
  const mount = document.getElementById('companyListsMount');
  if (typeof el !== 'function' || !window.JHPager || !mount) return;

  const RESEARCH_PAGE_SIZE = 50;
  const MATCH_SCORE = 40;                      // "matches your skills" = relevant and scoring 40+ (ResearchService)
  const STATUSES = ['Not checked', 'Interested', 'Applied', 'Referral asked', 'Interviewing', 'Not interested'];
  // Columns of a list (by their key, see ResearchService.columnKey) that get a table column of their own when the list
  // has them, under the list's own header; every other column is in the "More" row
  const TABLE_COLUMNS = ['category', 'skills', 'hubs', 'javaFit'];
  const IN_EVERY_ROW = ['rank', 'company', 'careersPage', 'payMin', 'payMax', 'payMid', 'myStatus'];
  const PAY_KEYS = ['payMin', 'payMax', 'payMid'];
  const rs = { list: null, tabs: [], data: null, readme: null, req: 0, open: new Set(), statuses: null };
  // How Job Hunter reads a company (its job system, its feed) is for the admin's own page; a job seeker (and "View as")
  // sees the companies and their jobs only
  const showsHowCompaniesAreRead = isAdminsOwnView();

  // ================================================================ page parts

  const seg = el('div', { class: 'seg', id: 'researchSeg', role: 'tablist', 'aria-label': 'Company lists' });
  const description = el('p', { class: 'muted rs-description hidden' });
  const search = el('input', { type: 'search', name: 'researchSearch', placeholder: 'Search company, skills, city, notes…', autocomplete: 'off' });
  const category = el('select', { name: 'researchCategory', title: 'Category' }, el('option', { value: '', text: 'All categories' }));
  const status = el('select', { name: 'researchStatus', title: 'My status' }, el('option', { value: '', text: 'Any status' }),
    ...STATUSES.map(s => el('option', { value: s, text: s })));
  const matching = el('input', { type: 'checkbox', name: 'researchMatching' });
  const sort = el('select', { name: 'researchSort', title: 'Sort' },
    el('option', { value: 'rank', text: 'Sort: rank' }), el('option', { value: 'pay', text: 'Sort: pay high → low' }),
    el('option', { value: 'matching', text: 'Sort: matching jobs' }));
  const file = el('input', { type: 'file', name: 'researchFile', accept: '.xlsx', class: 'hidden' });
  const reimportBtn = el('button', { type: 'button', class: 'btn admin-only', text: 'Re-import Excel',
    title: 'Read data/research/company-lists.xlsx again (after you edited it in Excel). Your statuses here are kept.' });
  const uploadBtn = el('button', { type: 'button', class: 'btn admin-only', text: 'Upload new Excel', title: 'Replace the workbook with a new .xlsx (the old one is kept as a backup)' });
  const manageLink = el('a', { class: 'btn admin-only', href: '/admin/company-lists', text: 'Manage lists',
    title: 'Make, order, show or hide lists, upload a sheet into a list, edit its companies' });
  const readmeTitle = el('summary', { text: 'How to read this' });
  const readmeBody = el('div', { class: 'rs-readme-text' });
  const readme = el('details', { class: 'panel rs-readme hidden' }, readmeTitle, readmeBody);
  const summary = el('p', { class: 'rs-summary' });
  const thead = el('thead');
  const tbody = el('tbody');
  const tableWrap = el('div', { class: 'table-wrap panel' }, el('table', { class: 'grid rs-table', id: 'researchTable' }, thead, tbody));
  // one page of companies at a time (pager.js): a new filter starts on page 1
  const pager = JHPager.create({ size: RESEARCH_PAGE_SIZE, noun: 'companies', onPage: () => load(), scrollTo: tableWrap });
  const filters = el('div', { class: 'filters' }, seg, search, category, status,
    el('label', { class: 'check' }, matching, 'Has matching jobs now'), sort);
  const section = el('div', { id: 'companyLists' },
    isAdminsOwnView() ? el('div', { class: 'rs-actions' }, manageLink, reimportBtn, uploadBtn, file) : null,
    filters, description, readme, summary, tableWrap, pager.element);
  mount.replaceWith(section);

  // ================================================================ data

  /** The tabs: the lists this user may open, in the admin's order (once per page, and after an import). */
  async function loadTabs() {
    rs.tabs = await api('/api/research/lists');
    if (!rs.tabs.some(t => t.id === rs.list)) rs.list = rs.tabs.length ? rs.tabs[0].id : null;
    seg.replaceChildren(...rs.tabs.map(t => el('button', { type: 'button', role: 'tab', 'data-list': String(t.id),
      class: t.id === rs.list ? 'on' : null, 'aria-selected': t.id === rs.list ? 'true' : 'false',
      title: t.visible === false ? 'Hidden: job seekers do not see this list' : (t.description || null),
      onclick: () => openTab(t.id) }, tabLabel(t, t.companies))));
  }

  const tabLabel = (t, n) => t.name + (n != null ? ' ' + n : '') + (t.visible === false ? ' · hidden' : '');

  /** Loads the pager's current page of the list, with the filters and the sort (or, for "View as", that user's statuses). */
  async function load() {
    const my = ++rs.req;
    try {
      if (!rs.tabs.length || rs.list == null) await loadTabs();
      if (rs.list == null) { if (my === rs.req) showNoList(); return; }
      const [d, rm] = await Promise.all([api(viewAsUrl('/api/research?' + query())), rs.readme || api('/api/research/readme')]);
      if (my !== rs.req) return;              // a newer request wins
      rs.data = d;
      rs.readme = rm || {};
      for (const b of $$('button', seg)) {
        const t = rs.tabs.find(x => String(x.id) === b.dataset.list);
        if (t) b.textContent = tabLabel(t, (d.counts || {})[b.dataset.list] ?? t.companies);
      }
      filters.classList.remove('hidden');
      description.textContent = d.description || '';
      description.classList.toggle('hidden', !d.description);
      fillCategories(d.categories || []);
      fillStatuses(d);
      renderReadme();
      render();
      pager.show(d);
    } catch (err) { if (my === rs.req) toast('Could not load the company lists: ' + err.message); }
  }

  /** No list to show: none made yet, or the admin hides every list. */
  function showNoList() {
    filters.classList.add('hidden');
    description.classList.add('hidden');
    readme.classList.add('hidden');
    summary.replaceChildren();
    thead.replaceChildren();
    tbody.replaceChildren(el('tr', {}, el('td', { class: 'rs-empty' }, el('b', { text: 'No company list yet. ' }),
      isAdmin() ? 'Make one on Admin → Company lists (or upload the research workbook).' : 'The admin has not published a company list yet.')));
    pager.show({ items: [], total: 0, page: 0, size: pager.size, pages: 0 });
  }

  /** The list, the page and every filter for the server: it filters, sorts and pages the rows. */
  function query() {
    const p = new URLSearchParams({ list: String(rs.list), page: String(pager.page), size: String(pager.size), sort: sort.value });
    const q = search.value.trim();
    if (q) p.set('q', q);
    if (category.value) p.set('category', category.value);
    if (status.value) p.set('status', status.value);
    if (matching.checked) p.set('matching', 'true');
    return p;
  }

  /** A filter, the search or the sort changed: back to the first page, then load. */
  function reload() {
    pager.reset();
    load();
  }

  // every category of the list comes from the server (a page has only some of them)
  function fillCategories(cats) {
    const keep = category.value;
    category.replaceChildren(el('option', { value: '', text: 'All categories' }), ...cats.map(c => el('option', { value: c, text: c })));
    category.value = cats.includes(keep) ? keep : '';
    category.classList.toggle('hidden', !cats.length);
  }

  // the usual statuses, then the ones typed in the list's sheet or by the users
  function fillStatuses(d) {
    const keep = status.value;
    rs.statuses = [...new Set([...STATUSES, ...(d.statuses || []), ...rowsOf(d).map(r => r.myStatus).filter(Boolean)])];
    status.replaceChildren(el('option', { value: '', text: 'Any status' }), ...rs.statuses.map(s => el('option', { value: s, text: s })));
    status.value = rs.statuses.includes(keep) ? keep : '';
  }

  const rowsOf = d => d.items || [];
  const num = n => (n == null ? '' : String(Math.round(n * 10) / 10));
  const pay = r => (r.payMin != null && r.payMax != null ? num(r.payMin) + '–' + num(r.payMax) : r.payMid != null ? '~' + num(r.payMid) : '—');

  /** The list's own columns that get a table column: [{key, header}], in TABLE_COLUMNS order. */
  function tableColumns(d) {
    const byKey = new Map((d.columns || []).map(c => [c.key, c]));
    return TABLE_COLUMNS.filter(k => byKey.has(k)).map(k => byKey.get(k));
  }

  const hasPay = d => (d.columns || []).some(c => PAY_KEYS.includes(c.key));
  const byKeywords = d => d.matchingBy === 'keywords';

  // ================================================================ table
  function render() {
    const d = rs.data;
    if (!d) return;
    const own = tableColumns(d);
    const withPay = hasPay(d);
    const heads = ['Rank', 'Company', ...(withPay ? ['Pay ₹ LPA'] : []), ...own.map(c => c.header), 'Open jobs', 'Matching', 'My status', ''];
    thead.replaceChildren(el('tr', {}, ...heads.map((h, i) => el('th', { text: h,
      title: h === 'Matching' ? matchingMeaning(d) : null, 'data-col': i }))));
    sort.querySelector('option[value=pay]').hidden = !withPay;
    const rows = rowsOf(d);
    const inList = (d.counts || {})[String(d.list)] ?? d.total;   // the whole list; d.total = the companies these filters find
    summary.replaceChildren(
      el('b', { text: d.total + ' of ' + inList }), ' ' + d.name + ' companies · ',
      el('b', { text: String(d.withMatchingJobs) }), ' with matching jobs now (' + matchingMeaning(d) + ')',
      d.importedAt ? ' · updated ' + ago(d.importedAt) : '', isAdminsOwnView() && d.file ? ' · ' + d.file : '');
    if (!inList) {
      tbody.replaceChildren(el('tr', {}, el('td', { colspan: String(heads.length), class: 'rs-empty' },
        el('b', { text: 'No companies in this list yet. ' }), emptyListHint(d))));
      return;
    }
    tbody.replaceChildren(...rows.flatMap(r => rowFor(r, own, withPay, heads.length)));
    if (!d.total) tbody.append(el('tr', {}, el('td', { colspan: String(heads.length), class: 'rs-empty', text: 'No company matches these filters.' })));
  }

  /** What the Matching count counts for this list, in words. */
  function matchingMeaning(d) {
    if (byKeywords(d)) return 'open jobs whose title has ' + (d.keywords || []).map(k => '"' + k + '"').join(', ');
    return 'open jobs that match your skills (score ' + MATCH_SCORE + '+)';
  }

  function emptyListHint(d) {
    if (!isAdmin()) return 'The admin has not added companies to this list yet.';
    if (!d.fromWorkbook) return 'Upload a sheet or add companies on Admin → Company lists.';
    return d.fileExists ? 'Press "Re-import Excel", or fill it on Admin → Company lists.' : 'Press "Upload new Excel" and choose your research workbook (.xlsx), or fill it on Admin → Company lists.';
  }

  function rowFor(r, own, withPay, cols) {
    const dt = r.details || {};
    const detail = el('tr', { class: 'rs-detail' + (rs.open.has(r.id) ? '' : ' hidden') });
    if (rs.open.has(r.id)) detail.append(el('td', { colspan: String(cols) }, details(r)));
    const more = el('button', { type: 'button', class: 'btn ghost small', text: rs.open.has(r.id) ? 'Less' : 'More',
      'aria-expanded': rs.open.has(r.id) ? 'true' : 'false' });
    more.addEventListener('click', () => {
      const open = !rs.open.has(r.id);
      if (open) rs.open.add(r.id); else rs.open.delete(r.id);
      if (open && !detail.firstChild) detail.append(el('td', { colspan: String(cols) }, details(r)));
      detail.classList.toggle('hidden', !open);
      more.textContent = open ? 'Less' : 'More';
      more.setAttribute('aria-expanded', open ? 'true' : 'false');
    });
    const main = el('tr', { class: r.matchingJobs > 0 ? 'rs-hot' : null },
      el('td', { class: 'rs-rank', text: String(r.rank ?? '') }),
      el('td', { class: 'rs-company' }, r.careersUrl ? link(r.careersUrl, r.company) : el('b', { text: r.company }),
        r.feedRead && showsHowCompaniesAreRead ? el('span', { class: 'chip info rs-feed', text: 'feed', title: 'Its careers feed (' + r.ats + ') is read by Job Hunter: new jobs arrive by themselves' }) : null),
      withPay ? el('td', { class: 'nowrap', text: pay(r) }) : null,
      ...own.map(c => ownCell(r, dt, c.key)),
      el('td', { class: 'rs-num' }, count(r, r.openJobs, () => openJobs(r, {}),
        'Jobs from ' + r.company + ' you have not hidden or rejected')),
      el('td', { class: 'rs-num' }, count(r, r.matchingJobs, () => openMatching(r),
        'Jobs from ' + r.company + ': ' + matchingMeaning(rs.data))),
      el('td', {}, statusSelect(r)),
      el('td', {}, more));
    return [main, detail];
  }

  function ownCell(r, dt, key) {
    if (key === 'category') return el('td', { text: r.category || '' });
    if (key === 'javaFit') return el('td', {}, dt.javaFit ? el('span', { class: 'chip fit-' + dt.javaFit, text: dt.javaFit }) : '');
    return el('td', { class: key === 'skills' ? 'rs-skills' : key === 'hubs' ? 'rs-hubs' : null, text: dt[key] || '' });
  }

  function count(r, n, onOpen, title) {
    if (!n) return el('span', { class: 'rs-zero', text: '0' });
    return el('button', { type: 'button', class: 'rs-count', text: String(n),
      title: title + (r.newestJobAt ? ' · newest found ' + ago(r.newestJobAt) : ''), onclick: onOpen });
  }

  /** The Matching count: the jobs with the list's keyword the most of them have, or the ones matching your skills. */
  function openMatching(r) {
    if (byKeywords(rs.data)) openJobs(r, { q: r.matchingQuery });
    else openJobs(r, { minScore: MATCH_SCORE });
  }

  /**
   * Opens the Jobs page for exactly the company names behind the count (a text search would also match titles at
   * other companies), any date: /jobs?company=...&label=...&days=0, with &q=keyword or &min=40&match=1.
   * The admin's own list is /admin/jobs; during "View as" it is that user's Jobs page.
   */
  function openJobs(r, { minScore = 0, q = null }) {
    const names = (r.jobCompanies && r.jobCompanies.length) ? r.jobCompanies : [r.jobsQuery || r.company];
    const p = new URLSearchParams({ label: r.company, min: String(minScore), days: '0' });
    for (const name of names) p.append('company', name);
    if (minScore >= MATCH_SCORE) p.set('match', '1');
    if (q) p.set('q', q);
    const jobsPage = state.viewAs ? '/admin/view-as/' + state.viewAs.id + '/jobs' : isAdmin() ? '/admin/jobs' : '/jobs';
    location.href = jobsPage + '?' + p;
  }

  function statusSelect(r) {
    const current = r.myStatus || STATUSES[0];
    const all = rs.statuses || STATUSES;
    const opts = all.includes(current) ? all : [...all, current];
    const sel = el('select', { name: 'myStatus', class: 'rs-status', 'aria-label': 'My status for ' + r.company },
      ...opts.map(s => el('option', { value: s, text: s })));
    sel.value = current;
    sel.addEventListener('change', async () => {
      const before = r.myStatus || STATUSES[0];
      try {
        const u = await api('/api/research/' + r.id, { method: 'PATCH', body: { myStatus: sel.value } });
        r.myStatus = u.myStatus;
        r.statusChangedAt = u.statusChangedAt;
        toast(r.company + ': ' + u.myStatus);
      } catch (err) { sel.value = before; toast('Could not save: ' + err.message); }
    });
    return sel;
  }

  // ================================================================ details row
  function details(r) {
    const dt = r.details || {};
    const ln = r.links || {};
    const dl = el('dl');
    const add = (label, ...value) => dl.append(el('dt', { text: label }), el('dd', {}, ...value));
    const inTable = new Set([...IN_EVERY_ROW, ...tableColumns(rs.data).map(c => c.key)]);
    const columns = (rs.data.columns || []).filter(c => !inTable.has(c.key));
    for (const c of columns) {
      const text = dt[c.key] || '';
      const url = ln[c.key];
      if (!text && !url) continue;
      if (url && (!text || /^(source|search linkedin|careers page|link|open)$/i.test(text))) add(c.header, link(url, text || url));
      else add(c.header, ...linkify(text), url ? ' ' : null, url ? link(url, '↗ open') : null);
    }
    if (showsHowCompaniesAreRead) {
      add('Careers feed', r.feedRead ? 'Read by Job Hunter (' + r.ats + '): its new jobs arrive by themselves'
        : 'Not read automatically: check the careers page', r.careersUrl ? ' · ' : null, r.careersUrl ? link(r.careersUrl, 'careers page ↗') : null);
    } else if (r.careersUrl) add('Careers page', link(r.careersUrl, 'careers page ↗'));
    add('Jobs now', r.openJobs + ' open · ' + r.matchingJobs + ' matching (' + matchingMeaning(rs.data) + ')'
      + (byKeywords(rs.data) ? ' · ' + (r.skillJobs || 0) + ' matching your skills' : '')
      + (r.newestJobAt ? ' · newest found ' + ago(r.newestJobAt) : ''));
    if (r.statusChangedAt) add('My status', r.myStatus + ' (set here ' + day(r.statusChangedAt) + ')');
    return dl;
  }

  /** Text with its web addresses as safe links. */
  function linkify(text) {
    const out = [];
    for (const part of String(text).split(/(https?:\/\/[^\s<>"]+)/)) {
      if (!/^https?:\/\//.test(part)) { if (part) out.push(part); continue; }
      const url = part.replace(/[.,;:!?)\]]+$/, '');
      out.push(link(url, url.replace(/^https?:\/\/(www\.)?/, '').slice(0, 60) + (url.length > 70 ? '…' : '')));
      if (url.length < part.length) out.push(part.slice(url.length));
    }
    return out;
  }

  // ================================================================ read-me panel
  function renderReadme() {
    const r = rs.readme && rs.readme[String(rs.list)];
    readme.classList.toggle('hidden', !r || !r.text);
    if (!r || !r.text) return;
    readmeTitle.textContent = 'How to read the ' + (rs.data ? rs.data.name : '') + ' list';
    const lines = r.text.split('\n');
    const out = [];
    lines.forEach((line, i) => {
      const t = line.trim();
      if (!t) return;
      const heading = i > 0 && !lines[i - 1].trim() && !/^[•\-–\d]/.test(t) && t.length < 100 && !/[.:;]$/.test(t);
      out.push(el(i === 0 ? 'p' : heading ? 'h4' : 'p', { class: i === 0 ? 'rs-lead' : null }, ...linkify(t)));
    });
    readmeBody.replaceChildren(...out);
  }

  // ================================================================ controls
  function openTab(id) {
    if (rs.list === id) return;
    rs.list = id;
    for (const x of $$('button', seg)) {
      const on = x.dataset.list === String(id);
      x.classList.toggle('on', on);
      x.setAttribute('aria-selected', on ? 'true' : 'false');
    }
    rs.open.clear();
    category.value = '';                     // the other list has other categories
    reload();
  }
  let searchTimer;
  search.addEventListener('input', () => { clearTimeout(searchTimer); searchTimer = setTimeout(reload, TYPING_PAUSE_MS); });
  [category, status, sort, matching].forEach(c => c.addEventListener('change', reload));


  reimportBtn.addEventListener('click', async () => {
    reimportBtn.disabled = true;
    try {
      const r = await api('/api/research/import', { method: 'POST' });
      toast(r.message);
      rs.readme = null;
      rs.tabs = [];                            // the import may have made a list again
      await load();
    } catch (err) { toast('Could not import: ' + err.message); }
    finally { reimportBtn.disabled = false; }
  });

  uploadBtn.addEventListener('click', () => file.click());
  file.addEventListener('change', async () => {
    const f = file.files && file.files[0];
    if (!f) return;
    if (!/\.xlsx$/i.test(f.name)) { file.value = ''; return toast('Choose an Excel workbook (.xlsx)'); }
    if (f.size > 25 * 1024 * 1024) { file.value = ''; return toast('The file is larger than 25 MB'); }
    uploadBtn.disabled = true;
    try {
      // The file itself as the body (no multipart size limit), with the same CSRF header as every other change
      const data = await api('/api/research/upload', { method: 'POST', file: f });
      toast(data.message + ' (' + f.name + ')');
      rs.readme = null;
      rs.tabs = [];
      await load();
    } catch (err) { toast('Could not upload: ' + err.message); }
    finally { uploadBtn.disabled = false; file.value = ''; }
  });

  load();
})();
