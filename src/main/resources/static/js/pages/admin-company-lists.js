// Admin -> Company lists (/admin/company-lists): the company lists job seekers see as tabs on their Companies page.
// The table at the top orders the lists (Up / Down), shows or hides them and opens one; "New list" makes one.
// An opened list can be renamed, described, given keywords (a job whose title has one counts as matching) or deleted
// (after a confirmation that says what goes with it), a sheet (.xlsx / .csv) can be uploaded into it, and its
// companies can be added, edited and removed by hand. Talks to /api/admin/company-lists (ADMIN only on the server,
// research/CompanyListController) with api() from js/common/api.js, which sends the CSRF token with every change.
// Safety: text from the lists is only ever set with textContent (el()); only http(s) links become clickable (link()).
(() => {
'use strict';

const MAX_UPLOAD_BYTES = 25 * 1024 * 1024;           // the server refuses larger files (XlsxReader.MAX_FILE)
// The columns every list has (shown in their own table columns or form fields), not repeated as extra fields
const OWN_FIELDS = new Set(['rank', 'company', 'careersPage', 'payMin', 'payMax', 'payMid', 'category', 'myStatus', 'linkedin', 'notes']);
const API = '/api/admin/company-lists';

const listsBody = $('#listsTable tbody');
const newListForm = $('#newListForm');
const listPanel = $('#listPanel');
const listForm = $('#listForm');
const uploadForm = $('#uploadForm');
const rowsHead = $('#rowsTable thead');
const rowsBody = $('#rowsTable tbody');
const rowFilter = $('#rowFilter');
const rowForm = $('#rowForm');
const extraFields = $('#extraFields');

const page = { lists: [], openId: null, rows: [], editingRowId: null };
const plural = (n, word) => (n ?? 0) + ' ' + word + (n === 1 ? '' : 's');
const companies = n => (n ?? 0) + (n === 1 ? ' company' : ' companies');
const openList = () => page.lists.find(l => l.id === page.openId) || null;
/** The list's own text columns (from its uploads) beyond the ones every list has. */
const extraColumns = list => (list ? list.columns || [] : []).filter(c => !OWN_FIELDS.has(c.key));

// ================================================================ the lists

async function loadLists() {
  try {
    page.lists = await api(API);
    showLists();
    if (page.openId && !openList()) closeList();
  } catch (err) { toast('Could not load the company lists: ' + err.message); }
}

function showLists() {
  if (!page.lists.length) {
    listsBody.replaceChildren(el('tr', {}, el('td', { colspan: '6', class: 'ad-empty',
      text: 'No company list yet: make the first one below (job seekers see no Company lists until then).' })));
    return;
  }
  listsBody.replaceChildren(...page.lists.map((l, i) => listRow(l, i)));
}

function listRow(l, i) {
  const up = el('button', { type: 'button', class: 'btn small', text: '↑', title: 'Move up', 'aria-label': 'Move ' + l.name + ' up',
    disabled: i === 0, onclick: () => move(i, -1) });
  const down = el('button', { type: 'button', class: 'btn small', text: '↓', title: 'Move down', 'aria-label': 'Move ' + l.name + ' down',
    disabled: i === page.lists.length - 1, onclick: () => move(i, 1) });
  const visible = el('input', { type: 'checkbox', checked: l.visibleToVisitors, 'aria-label': 'Job seekers see ' + l.name });
  visible.addEventListener('change', () => saveList(l.id, { visibleToVisitors: visible.checked },
    l.name + (visible.checked ? ' is shown to job seekers' : ' is hidden from job seekers')));
  return el('tr', { class: l.visibleToVisitors ? null : 'ad-off' },
    el('td', {}, el('div', { class: 'ad-acts' }, up, down)),
    el('td', {}, el('b', { text: l.name }), l.workbookSheet ? el('div', { class: 'ad-sub', text: 'Also filled by the research workbook import' }) : null,
      l.description ? el('div', { class: 'ad-sub', text: l.description }) : null),
    el('td', { class: 'num', text: String(l.companies) }),
    el('td', { class: 'ad-note', text: (l.keywords || []).join(', ') || '— (skills decide)' }),
    el('td', {}, el('label', { class: 'check' }, visible, l.visibleToVisitors ? ' Visible' : ' Hidden')),
    el('td', {}, el('div', { class: 'ad-acts' },
      el('button', { type: 'button', class: 'btn small primary', text: page.openId === l.id ? 'Opened' : 'Open', onclick: () => open(l.id) }))));
}

/** Up / Down: the whole new order goes to the server, which answers with every list. */
async function move(index, step) {
  const ids = page.lists.map(l => l.id);
  const [moved] = ids.splice(index, 1);
  ids.splice(index + step, 0, moved);
  try {
    page.lists = await api(API + '/order', { method: 'POST', body: { ids } });
    showLists();
  } catch (err) { toast('Could not change the order: ' + err.message); }
}

async function saveList(id, changes, done) {
  try {
    await api(API + '/' + id, { method: 'PATCH', body: changes });
    toast(done);
    await loadLists();
    if (page.openId === id) fillListForm();
  } catch (err) { toast('Could not save: ' + err.message); await loadLists(); }
}

newListForm.addEventListener('submit', async e => {
  e.preventDefault();
  const f = newListForm.elements;
  try {
    const made = await api(API, { method: 'POST', body: { name: f.name.value, description: f.description.value,
      keywords: f.keywords.value, visibleToVisitors: f.visible.checked } });
    toast('List "' + made.name + '" made: now upload a sheet into it or add companies');
    newListForm.reset();
    f.visible.checked = true;
    await loadLists();
    open(made.id);
  } catch (err) { toast('Could not make the list: ' + err.message); }
});

// ================================================================ one opened list

async function open(id) {
  page.openId = id;
  page.editingRowId = null;
  listPanel.classList.remove('hidden');
  showLists();
  fillListForm();
  resetRowForm();
  await loadRows();
  listPanel.scrollIntoView({ behavior: 'smooth', block: 'start' });
}

function closeList() {
  page.openId = null;
  listPanel.classList.add('hidden');
}

function fillListForm() {
  const l = openList();
  if (!l) return;
  $('#listTitle').textContent = l.name + ' · ' + companies(l.companies);
  const f = listForm.elements;
  f.name.value = l.name;
  f.description.value = l.description || '';
  f.keywords.value = (l.keywords || []).join(', ');
  f.visible.checked = l.visibleToVisitors;
}

listForm.addEventListener('submit', e => {
  e.preventDefault();
  const f = listForm.elements;
  saveList(page.openId, { name: f.name.value, description: f.description.value, keywords: f.keywords.value,
    visibleToVisitors: f.visible.checked }, 'List saved');
});

$('#deleteListBtn').addEventListener('click', async () => {
  const l = openList();
  if (!l) return;
  try {
    const check = await api(API + '/' + l.id + '/delete-check');
    const question = 'Delete the list "' + l.name + '"?\n\nThis removes its ' + companies(check.companies)
      + ' and ' + plural(check.statuses, '"My status" value') + ' that job seekers set for them. This cannot be undone.';
    if (!window.confirm(question)) return;
    const gone = await api(API + '/' + l.id, { method: 'DELETE' });
    toast('Deleted "' + l.name + '": ' + gone.deletedCompanies + ' companies, ' + gone.deletedStatuses + ' statuses');
    closeList();
    await loadLists();
  } catch (err) { toast('Could not delete: ' + err.message); }
});

uploadForm.addEventListener('submit', async e => {
  e.preventDefault();
  const f = uploadForm.elements;
  const file = f.file.files && f.file.files[0];
  if (!file) return toast('Choose an .xlsx or .csv file first');
  if (!/\.(xlsx|csv)$/i.test(file.name)) return toast('Choose an Excel workbook (.xlsx) or a .csv file');
  if (file.size > MAX_UPLOAD_BYTES) return toast('The file is larger than 25 MB');
  if (f.removeMissing.checked && !window.confirm('Remove every company of this list that is not in "' + file.name
    + '", with the statuses job seekers set for them?')) return;
  const query = new URLSearchParams({ fileName: file.name, removeMissing: String(f.removeMissing.checked) });
  const button = uploadForm.querySelector('button');
  button.disabled = true;
  try {
    const result = await api(API + '/' + page.openId + '/upload?' + query, { method: 'POST', file });
    toast(result.message);
    uploadForm.reset();
    await loadLists();
    fillListForm();
    await loadRows();
  } catch (err) { toast('Could not upload: ' + err.message); }
  finally { button.disabled = false; }
});

// ================================================================ the companies of the opened list

async function loadRows() {
  const id = page.openId;
  try {
    const rows = await api(API + '/' + id + '/rows');
    if (id !== page.openId) return;               // another list was opened meanwhile
    page.rows = rows;
    showRows();
    showExtraFields();
  } catch (err) { toast('Could not load the companies: ' + err.message); }
}

function showRows() {
  const extras = extraColumns(openList()).slice(0, 3);        // a few of its own columns; the rest in the edit form
  rowsHead.replaceChildren(el('tr', {}, ...['Rank', 'Company', 'Careers page', 'LinkedIn', 'Notes', ...extras.map(c => c.header),
    'Statuses', ''].map(t => el('th', { text: t }))));
  const q = rowFilter.value.trim().toLowerCase();
  const shown = page.rows.filter(r => !q || JSON.stringify([r.company, r.details]).toLowerCase().includes(q));
  const cols = 7 + extras.length;
  if (!page.rows.length) {
    rowsBody.replaceChildren(el('tr', {}, el('td', { colspan: String(cols), class: 'ad-empty',
      text: 'No company in this list yet: upload a sheet or add one below.' })));
    return;
  }
  if (!shown.length) {
    rowsBody.replaceChildren(el('tr', {}, el('td', { colspan: String(cols), class: 'ad-empty', text: 'No company matches the search.' })));
    return;
  }
  rowsBody.replaceChildren(...shown.map(r => rowLine(r, extras)));
}

function rowLine(r, extras) {
  const details = r.details || {};
  const links = r.links || {};
  const linkedin = links.linkedin || (/^https?:\/\//i.test(details.linkedin || '') ? details.linkedin : null);
  return el('tr', { class: page.editingRowId === r.id ? 'ad-off' : null },
    el('td', { class: 'num', text: r.rank == null ? '' : String(r.rank) }),
    el('td', {}, el('b', { text: r.company })),
    el('td', {}, r.careersUrl ? link(r.careersUrl, 'careers ↗') : ''),
    el('td', {}, linkedin ? link(linkedin, 'LinkedIn ↗') : ''),
    el('td', { class: 'ad-note', text: details.notes || '' }),
    ...extras.map(c => el('td', { class: 'ad-note', text: details[c.key] || '' })),
    el('td', { class: 'num', text: String(r.statuses || 0), title: 'Job seekers who set a "My status" for this company' }),
    el('td', {}, el('div', { class: 'ad-acts' },
      el('button', { type: 'button', class: 'btn small', text: 'Edit', onclick: () => editRow(r) }),
      el('button', { type: 'button', class: 'btn small', text: 'Remove', onclick: () => removeRow(r) }))));
}

rowFilter.addEventListener('input', showRows);

/** One text field per own column of the list (from its uploads), so a typed company can fill them too. */
function showExtraFields() {
  extraFields.replaceChildren(...extraColumns(openList()).map(c =>
    el('input', { name: 'extra', 'data-key': c.key, maxlength: '2000', placeholder: c.header, 'aria-label': c.header })));
}

function editRow(r) {
  page.editingRowId = r.id;
  const f = rowForm.elements;
  const details = r.details || {};
  f.company.value = r.company || '';
  f.rank.value = r.rank == null ? '' : String(r.rank);
  f.careersUrl.value = r.careersUrl || '';
  f.linkedinUrl.value = (r.links || {}).linkedin || (/^https?:\/\//i.test(details.linkedin || '') ? details.linkedin : '');
  f.notes.value = details.notes || '';
  for (const input of $$('input[name=extra]', extraFields)) input.value = details[input.dataset.key] || '';
  $('#rowFormTitle').textContent = 'Edit ' + r.company;
  $('#rowSubmit').textContent = 'Save company';
  $('#rowCancel').classList.remove('hidden');
  showRows();
  rowForm.scrollIntoView({ behavior: 'smooth', block: 'center' });
}

function resetRowForm() {
  page.editingRowId = null;
  rowForm.reset();
  $('#rowFormTitle').textContent = 'Add a company';
  $('#rowSubmit').textContent = 'Add company';
  $('#rowCancel').classList.add('hidden');
}

$('#rowCancel').addEventListener('click', () => { resetRowForm(); showRows(); });

rowForm.addEventListener('submit', async e => {
  e.preventDefault();
  const f = rowForm.elements;
  const editing = page.editingRowId;
  const before = editing ? page.rows.find(r => r.id === editing) : null;
  const details = {};
  for (const input of $$('input[name=extra]', extraFields)) details[input.dataset.key] = input.value;
  const body = { company: f.company.value, rank: f.rank.value === '' ? null : Number(f.rank.value),
    careersUrl: f.careersUrl.value, linkedinUrl: f.linkedinUrl.value, notes: f.notes.value, details,
    // the form has no fields for these: an edit keeps them
    category: before ? before.category : null, payMin: before ? before.payMin : null, payMax: before ? before.payMax : null };
  try {
    const path = API + '/' + page.openId + '/rows' + (editing ? '/' + editing : '');
    const saved = await api(path, { method: editing ? 'PATCH' : 'POST', body });
    toast((editing ? 'Saved ' : 'Added ') + saved.company);
    resetRowForm();
    await loadLists();
    fillListForm();
    await loadRows();
  } catch (err) { toast('Could not save the company: ' + err.message); }
});

async function removeRow(r) {
  const question = 'Remove ' + r.company + ' from this list?' + (r.statuses ? '\n\n' + plural(r.statuses, 'job seeker')
    + ' set a "My status" for it; it goes too.' : '');
  if (!window.confirm(question)) return;
  try {
    await api(API + '/' + page.openId + '/rows/' + r.id, { method: 'DELETE' });
    toast('Removed ' + r.company);
    if (page.editingRowId === r.id) resetRowForm();
    await loadLists();
    fillListForm();
    await loadRows();
  } catch (err) { toast('Could not remove: ' + err.message); }
}

loadLists();
})();
