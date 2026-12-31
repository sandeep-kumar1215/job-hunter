// Admin → Companies (admin only): import a companies file (.xlsx or .csv, with a template, a preview grouped into new /
// updated / unchanged / missing rows, the admin's choice for the missing ones, the history of imports, and the import
// folder that is read at start-up), the search for the companies' job systems (the coverage line, the careers pages per
// refresh, "Check the next ... now", "Check all now" with its progress and Stop, then "Read their jobs now") and the review of the file's HR
// contacts, company by company, with the approved contacts that a newer sheet changes.
// Loaded after app.js and pager.js and before admin.js, which shows it as one of its sections through
// window.JHCompaniesAdmin.build() -> { pane, load }. Uses app.js helpers (el, api, toast, link, safeHref, ago, day,
// state, pollSoon) and JHPager. The server answers 403 to visitors on /api/admin/** anyway.
// Safety (as in app.js): text only through textContent; links only through link() (http, https and mailto only).
(() => {
  'use strict';
  if (typeof el !== 'function' || typeof api !== 'function' || !window.JHPager) return;

  const MAX_FILE_BYTES = 25 * 1024 * 1024;        // the server's limit (XlsxReader.MAX_FILE)
  const REVIEW_PAGE_SIZE = 20;
  const DISCOVERY_STEP = 'company-discovery';      // CompanyDiscoveryStep.NAME: what the status says while it runs
  const RESULTS = { DETECTED: 'Job system found', LINK_ONLY: 'Link only', FAILED: 'Failed', WAITING: 'Next time' };

  // "1 company", "2 companies", "3 HR contacts": a word that ends in a consonant and "y" takes "ies"
  const plural = (n, word) => (n ?? 0) + ' '
    + (n === 1 ? word : /[^aeiou]y$/.test(word) ? word.slice(0, -1) + 'ies' : word + 's');
  const none = () => el('span', { class: 'muted', text: '—' });

  /** One number, in the look of the Overview's cards. */
  function card(label, value, detail, warn) {
    return el('div', { class: 'ad-card' + (warn ? ' warn' : '') },
      el('span', { class: 'ad-card-label', text: label }), el('b', { text: String(value ?? 0) }),
      detail ? el('span', { class: 'ad-card-detail', text: detail }) : null);
  }

  // ================================================================ import a companies file
  const IMPORT_URL = '/api/admin/companies/import';
  const FILE_TYPES = /\.(xlsx|csv)$/i;
  const COMPANY_GROUPS = [['added', 'New'], ['updated', 'Updated'], ['unchanged', 'Unchanged'], ['missing', 'Missing from this file']];
  const CONTACT_GROUPS = COMPANY_GROUPS.concat([['changesWaiting', 'Approved, changed in the sheet (wait for you below)']]);
  const CHOICES = {
    KEEP: 'kept', STOP_READING: 'stop reading', WITHDRAW_SUGGESTED: 'withdraw not approved', WITHDRAW_ALL: 'withdraw all',
  };

  function buildImport(onImported) {
    const file = el('input', { type: 'file', name: 'companiesWorkbook', accept: '.xlsx,.csv', class: 'hidden' });
    const choose = el('button', { type: 'button', class: 'btn primary', text: 'Choose a file…' });
    const result = el('div', { class: 'stack' });
    const columns = el('div', { class: 'ad-sub' });
    const columnsBox = el('details', {}, el('summary', { text: 'Column names Job Hunter knows' }), columns);
    const folder = buildImportFolder();
    const history = buildHistory();
    const panel = el('div', { class: 'panel stack' },
      el('h2', { text: 'Import companies and HR contacts' }),
      el('p', { class: 'muted', text: 'An Excel workbook (.xlsx, one table per sheet) or a CSV file (one table). Job Hunter finds the tables '
        + 'by their headers, whatever the sheets are called: a table needs a Company column, and its other columns say what it holds '
        + '(careers page, LinkedIn page, industry for companies; team inbox, HR person, HR LinkedIn for HR contacts). One sheet may '
        + 'hold both. The file is read here, on this computer: it is not sent anywhere else. You first see what it would change. '
        + 'Upload the updated sheet whenever it changes: nothing is added twice, the job systems and feeds of known companies stay '
        + 'as they are, and search shortcuts (Google searches) are not stored as careers pages.' }),
      el('div', { class: 'inline-form' }, choose, file,
        el('a', { class: 'btn ghost', href: '/api/admin/companies/template.xlsx', download: 'job-hunter-companies-template.xlsx',
          text: 'Download template (.xlsx)' }),
        el('a', { class: 'btn ghost small', href: '/api/admin/companies/template/companies.csv', download: 'job-hunter-companies.csv',
          text: 'Companies .csv' }),
        el('a', { class: 'btn ghost small', href: '/api/admin/companies/template/hr-contacts.csv', download: 'job-hunter-hr-contacts.csv',
          text: 'HR contacts .csv' })),
      folder.element, columnsBox, result, history.element);
    let columnsLoaded = false;

    choose.addEventListener('click', () => file.click());
    file.addEventListener('change', () => {
      const chosen = file.files && file.files[0];
      file.value = '';
      if (chosen) preview(chosen);
    });
    columnsBox.addEventListener('toggle', () => { if (!columnsLoaded) loadColumns(); });

    async function loadColumns() {
      try {
        const list = await api('/api/admin/companies/columns');
        columnsLoaded = true;
        columns.replaceChildren(el('ul', {}, ...list.map(c => el('li', {}, el('b', { text: c.header }),
          ' (' + c.table + ')' + (c.alsoAccepted.length ? ': also ' + c.alsoAccepted.join(', ') : '')))));
      } catch (err) { columns.textContent = 'Could not load the column names: ' + err.message; }
    }

    async function preview(chosen) {
      if (!FILE_TYPES.test(chosen.name)) return toast('Choose an Excel workbook (.xlsx) or a CSV file (.csv)');
      if (chosen.size > MAX_FILE_BYTES) return toast('The file is larger than 25 MB');
      choose.disabled = true;
      result.replaceChildren(el('p', { class: 'muted', text: 'Reading ' + chosen.name + '…' }));
      try {
        const params = new URLSearchParams({ preview: 'true', fileName: chosen.name });
        const answer = await api(IMPORT_URL + '?' + params, { method: 'POST', file: chosen });
        showResult(answer, chosen);
      } catch (err) {
        result.replaceChildren(el('p', { class: 'hint err', text: 'Could not read ' + chosen.name + ': ' + err.message }));
      } finally { choose.disabled = false; }
    }

    async function importFile(chosen, button, choices) {
      button.disabled = true;
      choose.disabled = true;
      try {
        const params = new URLSearchParams({ fileName: chosen.name, missingCompanies: choices.companies, missingContacts: choices.contacts });
        const answer = await api(IMPORT_URL + '?' + params, { method: 'POST', file: chosen });
        showResult(answer, chosen);
        toast(chosen.name + ' imported: ' + plural(answer.companies.added, 'new company') + ', '
          + plural(answer.contacts.added, 'new HR contact'));
        onImported();
        history.load();
      } catch (err) {
        toast('Could not import: ' + err.message);
        button.disabled = false;
      } finally { choose.disabled = false; }
    }

    function showResult(answer, chosen) {
      const heading = answer.preview ? 'What importing ' + chosen.name + ' would do (nothing is saved yet):' : chosen.name + ' is imported:';
      const parts = [el('p', {}, el('b', { text: heading })), tablesRead(answer), summaryList(answer),
        groupsOf('Companies', answer.companyGroups, COMPANY_GROUPS), groupsOf('HR contacts', answer.contactGroups, CONTACT_GROUPS),
        otherNames(answer.matchedUnderOtherName || [])];
      if (answer.preview) {
        const choices = missingChoices(answer);
        const importBtn = el('button', { type: 'button', class: 'btn primary', text: 'Import' });
        const cancelBtn = el('button', { type: 'button', class: 'btn ghost', text: 'Cancel' });
        importBtn.addEventListener('click', () => importFile(chosen, importBtn, choices.values()));
        cancelBtn.addEventListener('click', () => result.replaceChildren());
        parts.push(choices.element, el('div', { class: 'inline-form' }, importBtn, cancelBtn));
      } else {
        parts.push(missingDone(answer));
      }
      result.replaceChildren(...parts.filter(Boolean));
    }

    function load() { history.load(); folder.load(); }
    return { panel, load };
  }

  /** The import folder: where it is, what it does, and the files waiting there for the next start (ImportFolder). */
  function buildImportFolder() {
    const element = el('div', { class: 'stack' });
    let req = 0;

    async function load() {
      const my = ++req;
      try {
        const view = await api('/api/admin/companies/import-folder');
        if (my === req) show(view);
      } catch (err) { if (my === req) element.replaceChildren(el('p', { class: 'hint err', text: 'Could not load the import folder: ' + err.message })); }
    }

    function show(view) {
      if (!view.on) {
        element.replaceChildren(el('p', { class: 'ad-sub', text: 'The import folder is off (jobhunter.imports.folder is empty).' }));
        return;
      }
      const lines = [el('p', { class: 'ad-sub' }, 'Import folder: ', el('b', { class: 'ad-email', text: view.folder }),
        '. Put an .xlsx or .csv file there and restart Job Hunter: it is imported once at the start, like an upload here (the '
        + 'HR contacts wait for your approval below, no row is ever deleted), then renamed to <name>.imported-<date>. A file '
        + 'that cannot be imported is renamed to <name>.failed-<date>, with the reason under Earlier imports.')];
      if (view.waiting && view.waiting.length) {
        lines.push(el('p', { class: 'ad-sub' }, el('b', { text: 'Waiting for the next start: ' }), view.waiting.join(', ')));
      }
      element.replaceChildren(...lines);
    }
    return { element, load };
  }

  /** Which sheets were read, and which were left out (with the reason). */
  function tablesRead(answer) {
    const lines = (answer.tables || []).map(text => el('li', { text: 'Read: ' + text }))
      .concat((answer.leftOut || []).map(text => el('li', { class: 'ad-sub', text: 'Left out: ' + text })));
    return lines.length ? el('ul', {}, ...lines) : null;
  }

  function summaryList(answer) {
    const co = answer.companies;
    const ct = answer.contacts;
    const lines = [
      'Companies: ' + co.inFile + ' in the file · ' + co.added + ' new · ' + co.updated + ' updated · ' + co.unchanged + ' unchanged'
        + (co.missing ? ' · ' + co.missing + ' missing from this file' : ''),
      'Careers pages: ' + co.careersPages + ' (' + co.readersFound + ' with a job system the app reads right in the address) · '
        + 'LinkedIn pages: ' + co.linkedinPages,
      'HR contacts: ' + ct.inFile + ' in the file · ' + ct.added + ' new · ' + ct.updated + ' updated · ' + ct.unchanged
        + ' already there · ' + ct.notUsable + ' not usable (the e-mail address or LinkedIn profile did not pass the checks)'
        + (ct.changesWaiting ? ' · ' + ct.changesWaiting + ' approved ones changed in the sheet' : '')
        + (ct.missing ? ' · ' + ct.missing + ' missing from this file' : ''),
    ];
    if (answer.rowsWithoutName) lines.push('Rows without a company name, left out: ' + answer.rowsWithoutName);
    return el('ul', {}, ...lines.map(text => el('li', { text })));
  }

  /** One table's rows by what the import does with them: a closed list per group, with the first 50 names. */
  function groupsOf(title, groups, labels) {
    if (!groups) return null;
    const items = labels.map(([key, label]) => {
      const group = groups[key];
      if (!group || !group.count) return null;
      const names = group.names.map(text => el('li', { text }));
      if (group.count > group.names.length) names.push(el('li', { class: 'muted', text: '… and ' + (group.count - group.names.length) + ' more' }));
      return el('details', { class: 'ad-group' + (key === 'missing' ? ' warn' : '') },
        el('summary', { text: label + ': ' + group.count }), el('ul', {}, ...names));
    }).filter(Boolean);
    return items.length ? el('div', { class: 'ad-groups' }, el('b', { text: title }), ...items) : null;
  }

  /** What to do with the rows that an earlier file brought and this one no longer has (default: keep them). */
  function missingChoices(answer) {
    const co = answer.companies;
    const ct = answer.contacts;
    const companies = co.missing ? el('select', { name: 'missingCompanies', 'aria-label': 'Companies missing from this file' },
      el('option', { value: 'KEEP', text: 'Keep them as they are' }),
      el('option', { value: 'STOP_READING', text: 'Stop reading their jobs (' + co.missingRead + ' still read): nothing is deleted, '
        + 'saved and applied jobs stay, the Read switch turns a company back on' })) : null;
    const contacts = ct.missing ? el('select', { name: 'missingContacts', 'aria-label': 'HR contacts missing from this file' },
      el('option', { value: 'KEEP', text: 'Keep them as they are' }),
      el('option', { value: 'WITHDRAW_SUGGESTED', text: 'Withdraw the ' + ct.missingWaiting + ' not approved yet (ones you worked '
        + 'with stay as your private contacts)' }),
      el('option', { value: 'WITHDRAW_ALL', text: 'Withdraw them and take the ' + ct.missingApproved + ' approved ones out of the '
        + 'HR directory (they stay your private contacts)' })) : null;
    const rows = [];
    if (companies) rows.push(el('label', {}, plural(co.missing, 'company') + ' that an earlier file added are not in this one:', companies));
    if (contacts) rows.push(el('label', {}, plural(ct.missing, 'HR contact') + ' from an earlier file are not in this one:', contacts));
    const element = rows.length ? el('div', { class: 'stack ad-missing' }, ...rows,
      el('p', { class: 'ad-sub', text: 'Companies and contacts you added by hand are never touched.' })) : null;
    return {
      element,
      values: () => ({ companies: companies ? companies.value : 'KEEP', contacts: contacts ? contacts.value : 'KEEP' }),
    };
  }

  /** After the import: what the choice for the missing rows did. */
  function missingDone(answer) {
    const co = answer.companies;
    const ct = answer.contacts;
    const lines = [];
    if (co.stoppedReading) lines.push(plural(co.stoppedReading, 'company') + ' no longer read (switch Read back on in the table below)');
    if (ct.withdrawn) lines.push(plural(ct.withdrawn, 'suggested contact') + ' withdrawn');
    if (ct.keptInUse) lines.push(plural(ct.keptInUse, 'contact') + ' you worked with made private instead of withdrawn');
    if (ct.madePrivate) lines.push(plural(ct.madePrivate, 'approved contact') + ' taken out of the HR directory (private to you now)');
    return lines.length ? el('ul', {}, ...lines.map(text => el('li', { text }))) : null;
  }

  // ================================================================ the history of imports
  function buildHistory() {
    const tbody = el('tbody');
    const element = el('details', {}, el('summary', { text: 'Earlier imports' }),
      el('div', { class: 'table-wrap' }, el('table', { class: 'grid ad-table' },
        el('thead', {}, el('tr', {}, ...['When', 'File', 'Admin', 'Companies', 'HR contacts', 'Missing rows'].map(h => el('th', { text: h })))),
        tbody)));
    let req = 0;

    async function load() {
      const my = ++req;
      try {
        const entries = await api('/api/admin/companies/imports');
        if (my !== req) return;
        tbody.replaceChildren(...(entries.length ? entries.map(historyRow)
          : [el('tr', {}, el('td', { colspan: '6', class: 'ad-empty', text: 'No import yet.' }))]));
      } catch (err) { if (my === req) toast('Could not load the earlier imports: ' + err.message); }
    }
    return { element, load };
  }

  function historyRow(entry) {
    if (entry.failure) {
      return el('tr', {},
        el('td', { class: 'nowrap', text: entry.importedAt ? day(entry.importedAt) + ' · ' + ago(entry.importedAt) : '' }),
        el('td', { class: 'ad-sub', text: entry.fileName || '' }),
        el('td', { text: entry.adminName || '' }),
        el('td', { colspan: '3', class: 'hint err', text: 'Not imported: ' + entry.failure }));
    }
    return el('tr', {},
      el('td', { class: 'nowrap', text: entry.importedAt ? day(entry.importedAt) + ' · ' + ago(entry.importedAt) : '' }),
      el('td', { class: 'ad-sub', text: entry.fileName || '' }),
      el('td', { text: entry.adminName || '' }),
      el('td', { text: entry.companiesInFile + ' in file · ' + entry.companiesAdded + ' new · ' + entry.companiesUpdated + ' updated · '
        + entry.companiesMissing + ' missing' + (entry.companiesStopped ? ' (' + entry.companiesStopped + ' no longer read)' : '') }),
      el('td', { text: entry.contactsInFile + ' in file · ' + entry.contactsAdded + ' new · ' + entry.contactsUpdated + ' updated · '
        + entry.contactsChangesWaiting + ' changes waiting · ' + entry.contactsMissing + ' missing'
        + (entry.contactsWithdrawn ? ' (' + entry.contactsWithdrawn + ' withdrawn)' : '') }),
      el('td', { class: 'ad-sub', text: 'Companies: ' + (CHOICES[entry.missingCompanies] || 'kept') + ' · contacts: '
        + (CHOICES[entry.missingContacts] || 'kept') }));
  }

  /** Companies matched by their LinkedIn page, a similar name or their careers website: worth a look. */
  function otherNames(matches) {
    if (!matches.length) return null;
    return el('details', {},
      el('summary', { text: plural(matches.length, 'company') + ' matched under another name: please check' }),
      el('ul', {}, ...matches.map(text => el('li', { text }))));
  }

  // ================================================================ the search for job systems
  const CHECK_ALL_POLL_MS = 3000;                 // while "Check all now" runs, its numbers refresh this often
  const MIN_CHECKED_FOR_ESTIMATE = 3;

  function buildDiscovery(isShown) {
    const coverage = el('p', { class: 'ct-summary' });
    const cards = el('div', { class: 'ad-cards' });
    const lastRun = el('p', { class: 'muted' });
    // Shown while the admin has switched the source "company-discovery" off in Admin -> Sources: nothing is checked then
    const switchedOff = el('p', { class: 'ad-warn hidden', text: 'Company discovery is switched off in Admin -> Sources: '
      + 'no careers page is checked, not by the refresh and not by the buttons below. Switch it on there to check them.' });
    const perRun = el('input', { type: 'number', name: 'discoveryPerRun', min: '10', max: '500', step: '10',
      'aria-label': 'Careers pages to check per run' });
    const saveBtn = el('button', { type: 'button', class: 'btn small', text: 'Save' });
    const perRunHint = el('span', { class: 'ad-sub' });
    const checkBtn = el('button', { type: 'button', class: 'btn primary', text: 'Check the next 100 now' });
    const allBtn = el('button', { type: 'button', class: 'btn', text: 'Check all now' });
    const stopBtn = el('button', { type: 'button', class: 'btn ghost danger hidden', text: 'Stop' });
    const allStatus = el('div', { class: 'stack' });
    const recentBody = el('tbody');
    const recent = el('div', { class: 'table-wrap' }, el('table', { class: 'grid ad-table' },
      el('thead', {}, el('tr', {}, ...['Company', 'Result', 'Job system', 'Why', 'Checked'].map(h => el('th', { text: h })))),
      recentBody));
    const panel = el('div', { class: 'panel stack' },
      el('h2', { text: 'Finding the companies\' job systems' }),
      coverage, switchedOff,
      el('p', { class: 'muted', text: 'Every refresh looks at the next companies that have a careers page but no job feed yet (as many as '
        + 'you choose below): one request per company (its careers page, after its robots.txt allows it). When the page shows a job '
        + 'system the app reads (Greenhouse, Lever, Zoho Recruit, Workday, …), that same refresh and every later one read that '
        + 'company\'s jobs. Otherwise the company stays a careers link with the reason, and is looked at again after 30 days. '
        + 'Check all now looks at every waiting company at once, in the background and with the same polite pause. Bot checks such '
        + 'as Cloudflare\'s are never got around, and Workday pages are never requested here.' }),
      cards, lastRun,
      el('div', { class: 'inline-form' }, el('label', {}, 'Careers pages to check per run ', perRun), saveBtn, perRunHint),
      el('div', { class: 'inline-form' }, checkBtn, allBtn, stopBtn),
      allStatus, el('h3', { text: 'Last checked' }), recent);
    let req = 0;
    let poll;
    let perRunTouched = false;

    async function load() {
      const my = ++req;
      try {
        const progress = await api('/api/admin/companies/discovery');
        if (my === req) show(progress);
      } catch (err) { if (my === req) toast('Could not load the companies\' progress: ' + err.message); }
    }

    function show(p) {
      const size = p.batchSize || 100;
      const runs = Math.ceil((p.waiting || 0) / size);
      coverage.textContent = p.coverage ? p.coverage.summary : '';
      cards.replaceChildren(
        card('Read by the refresh', p.readByRefresh, 'companies with a job feed'),
        card('Job system found', p.detected, 'by this search or the import'),
        card('Waiting', p.waiting, p.waiting ? 'about ' + plural(runs, 'more run') + ', or Check all now' : 'nothing to check now',
          p.waiting > 0),
        card('Link only', p.linkOnly, 'checked again after 30 days'),
        card('Failed', p.failed, 'page not readable; again after 30 days', p.failed > 0),
        card('No careers page', p.withoutCareersPage, 'nothing to look at'));
      const all = p.checkAll;
      const checkingAll = !!(all && all.running);
      lastRun.textContent = checkingAll ? '' : p.running ? 'Checking now: ' + (p.current || '…')
        : p.lastRun ? 'Last run ' + ago(p.lastRun.finishedAt) + ': ' + p.lastRun.checked + ' checked · ' + p.lastRun.detected
          + ' job systems found · ' + p.lastRun.linkOnly + ' link only · ' + p.lastRun.failed + ' failed · '
          + p.lastRun.waiting + ' for next time'
        : 'No run since Job Hunter started.';
      if (!perRunTouched) perRun.value = String(size);
      perRun.min = String(p.minPerRun || 10);
      perRun.max = String(p.maxPerRun || 500);
      perRunHint.textContent = (p.minPerRun || 10) + ' to ' + (p.maxPerRun || 500) + '; each page takes a second or two with the polite pause';
      checkBtn.textContent = 'Check the next ' + size + ' now';
      const off = p.switchedOn === false;
      switchedOff.classList.toggle('hidden', !off);
      checkBtn.disabled = off || !!p.running || !p.waiting;
      allBtn.textContent = 'Check all now' + (p.waiting ? ' (' + p.waiting + ' waiting)' : '');
      allBtn.disabled = off || !!p.running || !p.waiting;
      stopBtn.classList.toggle('hidden', !checkingAll);
      stopBtn.disabled = checkingAll && all.stopRequested;
      stopBtn.textContent = checkingAll && all.stopRequested ? 'Stopping…' : 'Stop';
      allStatus.replaceChildren(...checkAllLines(all, p.readByRefresh));
      const rows = (p.recent || []).map(recentRow);
      recentBody.replaceChildren(...(rows.length ? rows
        : [el('tr', {}, el('td', { colspan: '5', class: 'ad-empty', text: 'No company has been checked yet.' }))]));
      clearTimeout(poll);
      if (checkingAll && isShown()) poll = setTimeout(load, CHECK_ALL_POLL_MS);
    }

    /** "Check all now": its numbers while it runs, and after it the offer to read the new companies' jobs. */
    function checkAllLines(all, withReader) {
      if (!all) return [];
      const numbers = all.checked + ' of ' + all.total + ' checked · ' + all.detected + ' found readers · ' + all.linkOnly
        + ' link only · ' + all.failed + ' failed · ' + all.left + ' waiting' + (all.nextTime ? ' · ' + all.nextTime + ' for next time' : '');
      if (all.running) {
        return [el('p', {}, el('b', { text: 'Checking all waiting companies: ' }), numbers
          + (all.current ? ' · now: ' + all.current : '') + timeLeft(all))];
      }
      const lines = [el('p', { class: 'muted', text: 'Check all ' + (all.stopped ? 'stopped' : 'finished') + ' '
        + ago(all.finishedAt) + ': ' + numbers }) ];
      if (all.detected > 0) {
        const readBtn = el('button', { type: 'button', class: 'btn primary small', text: 'Read their jobs now' });
        readBtn.addEventListener('click', () => readNewCompanies(readBtn));
        lines.push(el('div', { class: 'inline-form' }, readBtn, el('span', { class: 'ad-sub', text: plural(all.detected, 'company')
          + ' got a job reader. This runs the company feeds now (all ' + withReader + ' companies with a reader, the new ones among '
          + 'them; a few minutes) instead of waiting for the next refresh.' })));
      }
      return lines;
    }

    /** " · about 12 min left", from the pace so far. */
    function timeLeft(all) {
      if (!all.startedAt || all.checked < MIN_CHECKED_FOR_ESTIMATE || !all.left) return '';
      const perCompany = (Date.now() - new Date(all.startedAt).getTime()) / all.checked;
      const minutes = Math.max(1, Math.round(perCompany * all.left / 60000));
      return ' · about ' + minutes + ' min left';
    }

    async function readNewCompanies(button) {
      button.disabled = true;
      try {
        const answer = await api('/api/admin/companies/discovery/read-new', { method: 'POST' });
        if (answer && answer.started === false) {
          button.disabled = false;
          return toast('Another refresh is running: the new companies are read by it or by the next one');
        }
        toast('Reading the companies\' jobs now… the new jobs appear as they come in');
        pollSoon();
      } catch (err) { button.disabled = false; toast('Could not start the read: ' + err.message); }
    }

    perRun.addEventListener('input', () => { perRunTouched = true; });
    saveBtn.addEventListener('click', async () => {
      const value = Number(perRun.value);
      saveBtn.disabled = true;
      try {
        const progress = await api('/api/admin/companies/discovery/settings', { method: 'PUT', body: { perRun: value } });
        perRunTouched = false;
        show(progress);
        toast('Saved: every refresh checks ' + plural(value, 'careers page'));
      } catch (err) { toast('Could not save: ' + err.message); } finally { saveBtn.disabled = false; }
    });

    checkBtn.addEventListener('click', async () => {
      checkBtn.disabled = true;
      try {
        const answer = await api('/api/admin/companies/discovery/check', { method: 'POST' });
        if (answer && answer.switchedOff) { load(); return toast(answer.message); }
        if (answer && answer.started === false) {
          checkBtn.disabled = false;
          return toast('Another refresh or check is running: try again when it has finished');
        }
        toast('Checking the next ' + (answer.batchSize || 100) + ' companies… one or two seconds each');
        pollSoon();                            // the status poll reloads these numbers while the check runs
      } catch (err) { checkBtn.disabled = false; toast('Could not start the check: ' + err.message); }
    });

    allBtn.addEventListener('click', async () => {
      allBtn.disabled = true;
      try {
        const answer = await api('/api/admin/companies/discovery/check-all', { method: 'POST' });
        if (answer && answer.switchedOff) { load(); return toast(answer.message); }
        if (answer && answer.started === false) {
          allBtn.disabled = false;
          return toast('A check is running already: try again when it has finished');
        }
        toast('Checking all ' + plural(answer.checkAll ? answer.checkAll.total : 0, 'waiting company')
          + ' in the background… you can leave this page');
        load();
      } catch (err) { allBtn.disabled = false; toast('Could not start the check: ' + err.message); }
    });

    stopBtn.addEventListener('click', async () => {
      stopBtn.disabled = true;
      try {
        await api('/api/admin/companies/discovery/check-all/stop', { method: 'POST' });
        toast('Stopping after the company it is checking…');
        load();
      } catch (err) { stopBtn.disabled = false; toast('Could not stop the check: ' + err.message); }
    });
    return { panel, load };
  }

  function recentRow(check) {
    return el('tr', {},
      el('td', {}, check.careersUrl ? link(check.careersUrl, check.name) : el('span', { text: check.name })),
      el('td', { class: 'nowrap', text: RESULTS[check.status] || '' }),
      el('td', { text: check.atsType || '' }),
      el('td', { class: 'ad-sub', text: check.note || '' }),
      el('td', { class: 'nowrap', text: check.checkedAt ? ago(check.checkedAt) : '' }));
  }

  // ================================================================ the workbook's HR contacts
  function buildReview() {
    const changes = buildSheetChanges();
    const summary = el('p', { class: 'ct-summary' });
    const search = el('input', { type: 'search', name: 'reviewCompany', placeholder: 'Filter by company…', 'aria-label': 'Filter by company' });
    const tbody = el('tbody');
    const table = el('table', { class: 'grid ad-table' },
      el('thead', {}, el('tr', {}, ...['Company', 'Team inboxes', 'HR people', ''].map(h => el('th', { text: h })))), tbody);
    const wrap = el('div', { class: 'table-wrap' }, table);
    const pager = JHPager.create({ size: REVIEW_PAGE_SIZE, noun: 'companies', onPage: () => load(), scrollTo: wrap });
    const panel = el('div', { class: 'panel stack' },
      el('h2', { text: 'HR contacts from the workbook' }),
      el('p', { class: 'muted', text: 'A research tool found these, so they may be wrong or out of date: nobody else sees them until you '
        + 'approve them for the HR directory. Check where an e-mail address was found, or the LinkedIn profile, then decide for a '
        + 'company\'s contacts in one click. They are in your own Contacts too (private to you), and one by one under HR directory.' }),
      changes.element, summary, el('div', { class: 'filters' }, search), wrap, pager.element);
    let req = 0;
    let typing;

    async function load() {
      changes.load();
      const my = ++req;
      const params = new URLSearchParams({ page: String(pager.page), size: String(pager.size) });
      if (search.value.trim()) params.set('q', search.value.trim());
      try {
        const answer = await api('/api/admin/contacts/review?' + params);
        if (my !== req) return;
        const items = answer.items || [];
        summary.replaceChildren(el('b', { text: String(answer.waiting ?? 0) }), ' contacts from the workbook wait for your decision, at ',
          el('b', { text: plural(answer.total, 'company') }));
        tbody.replaceChildren(...items.map(company => reviewRow(company, load)));
        if (!items.length) tbody.append(el('tr', {}, el('td', { colspan: '4', class: 'ad-empty', text: search.value.trim()
          ? 'No company matches "' + search.value.trim() + '".' : 'Nothing waits: import a file with HR contacts.' })));
        pager.show(answer);
      } catch (err) { if (my === req) toast('Could not load the workbook contacts: ' + err.message); }
    }

    search.addEventListener('input', () => {
      clearTimeout(typing);
      typing = setTimeout(() => { pager.reset(); load(); }, TYPING_PAUSE_MS);
    });
    return { panel, load };
  }

  /** Approved contacts that a newer sheet changes: each change waits here to be accepted or ignored. */
  function buildSheetChanges() {
    const tbody = el('tbody');
    const summary = el('p', { class: 'ct-summary' });
    const element = el('div', { class: 'stack hidden' },
      el('h3', { text: 'Approved contacts changed in the sheet' }),
      el('p', { class: 'muted', text: 'These contacts are in the HR directory, so a new sheet never changes them by itself. Accept takes '
        + 'the sheet\'s value; Ignore keeps the contact as it is (the same change from a later sheet stays ignored).' }),
      summary,
      el('div', { class: 'table-wrap' }, el('table', { class: 'grid ad-table' },
        el('thead', {}, el('tr', {}, ...['Company', 'Contact', 'Changed in the sheet', ''].map(h => el('th', { text: h })))), tbody)));
    let req = 0;

    async function load() {
      const my = ++req;
      try {
        const answer = await api('/api/admin/contacts/review/changes?size=50');
        if (my !== req) return;
        const items = answer.items || [];
        element.classList.toggle('hidden', !answer.total);
        summary.replaceChildren(el('b', { text: String(answer.total ?? 0) }), ' changes wait for your decision'
          + (answer.total > items.length ? ' (the first ' + items.length + ' are shown)' : ''));
        tbody.replaceChildren(...items.map(change => changeRow(change, load)));
      } catch (err) { if (my === req) toast('Could not load the changed contacts: ' + err.message); }
    }
    return { element, load };
  }

  function changeRow(change, reload) {
    const accept = el('button', { type: 'button', class: 'btn small', text: 'Accept' });
    const ignore = el('button', { type: 'button', class: 'btn small ghost', text: 'Ignore' });
    const decide = async (button, action, done) => {
      accept.disabled = true;
      ignore.disabled = true;
      try {
        await api('/api/admin/contacts/review/changes/' + encodeURIComponent(change.id) + '/' + action, { method: 'POST' });
        toast((change.company || change.contact) + ': ' + done);
        reload();
      } catch (err) { accept.disabled = false; ignore.disabled = false; toast('Could not save: ' + err.message); }
    };
    accept.addEventListener('click', () => decide(accept, 'accept', change.field + ' updated'));
    ignore.addEventListener('click', () => decide(ignore, 'ignore', 'kept as it is'));
    return el('tr', {},
      el('td', {}, el('b', { text: change.company || '' })),
      el('td', { class: 'ad-email', text: change.contact || '' }),
      el('td', {}, el('span', { text: change.field + ': ' }), el('span', { class: 'ad-sub', text: change.oldValue || '(empty)' }),
        ' → ', el('b', { text: change.newValue || '' })),
      el('td', { class: 'ad-acts' }, accept, ignore));
  }

  function reviewRow(company, reload) {
    const inboxes = company.inboxes.map(contact => el('div', {}, link('mailto:' + contact.email, contact.email),
      safeHref(contact.sourceDetail) ? el('div', { class: 'ad-sub' }, link(contact.sourceDetail, 'where it was found')) : null));
    const people = company.people.map(contact => el('div', {},
      contact.linkedinUrl ? link(contact.linkedinUrl, contact.name || 'LinkedIn profile') : el('span', { text: contact.name || '' }),
      contact.email ? el('div', { class: 'ad-sub' }, link('mailto:' + contact.email, contact.email)) : null));
    const buttons = [];
    if (inboxes.length) buttons.push(decideButton(company, 'INBOXES', 'PUBLIC', 'Approve inboxes', reload));
    if (people.length) buttons.push(decideButton(company, 'PEOPLE', 'PUBLIC', 'Approve people', reload));
    buttons.push(decideButton(company, 'ALL', 'PRIVATE', 'Reject all', reload));
    return el('tr', {},
      el('td', {}, el('b', { text: company.company })),
      el('td', {}, ...(inboxes.length ? inboxes : [none()])),
      el('td', {}, ...(people.length ? people : [none()])),
      el('td', { class: 'ad-acts' }, ...buttons));
  }

  function decideButton(company, kind, visibility, label, reload) {
    const approve = visibility === 'PUBLIC';
    const button = el('button', { type: 'button', class: approve ? 'btn small' : 'btn small ghost danger', text: label });
    button.addEventListener('click', async () => {
      button.disabled = true;
      try {
        const decision = await api('/api/admin/contacts/review/decide', { method: 'POST',
          body: { companyKey: company.companyKey, kind, visibility } });
        toast(company.company + ': ' + plural(decision.changed, 'contact')
          + (approve ? ' approved for the HR directory' : ' rejected (they stay private to you)')
          + (decision.skipped ? ' · ' + decision.skipped + ' left as they were' : ''));
        reload();
      } catch (err) { button.disabled = false; toast('Could not save: ' + err.message); }
    });
    return button;
  }

  // ================================================================ the section
  function build() {
    let pane = null;
    const isShown = () => !!pane && state.view === 'admin' && !pane.classList.contains('hidden');
    const discovery = buildDiscovery(isShown);
    const review = buildReview();
    const workbook = buildImport(() => { discovery.load(); review.load(); });
    pane = el('div', { class: 'ad-pane' }, workbook.panel, discovery.panel, review.panel);

    // While a check runs (and once when it ends) the status poll brings fresh numbers
    let wasChecking = false;
    document.addEventListener('jh:status', event => {
      const status = event.detail || {};
      const checking = !!status.running && status.current === DISCOVERY_STEP;
      if ((checking || wasChecking) && isShown()) discovery.load();
      wasChecking = checking;
    });

    function load() {
      discovery.load();
      review.load();
      workbook.load();
    }
    return { pane, load };
  }

  window.JHCompaniesAdmin = Object.freeze({ build });
})();
