// HR contacts: recruiters and HR people for your jobs and companies, added by you or picked up automatically from
// job posts and recruiter e-mails. Job Hunter never looks people up online.
// Two lists, each on its own page (the page has a place for it, this file fills it):
//  - "My contacts" (/contacts, <div id="contactsMount">): your own contacts (private: only you and the admin see
//    them), with notes and follow-ups.
//  - "HR directory" (/hr-directory, <div id="directoryMount">): contacts that users suggested and the admin approved,
//    open to everyone (shared fields only). "Save to my contacts" copies one into your own list; the admin approves
//    or rejects the suggestions on /admin/hr-approvals (admin.js, with JHContacts.suggestionCard).
// Uses ui.js, api.js, frame.js (loadStatus) and pager.js (JHPager). Job and application cards (parts/job-cards.js)
// show a job's contacts with JHContacts.panel(job, onCount).
// Safety (as in app.js): text only via textContent; only https:, mailto: and tel: links, checked here.
(() => {
  'use strict';
  if (typeof el !== 'function' || typeof api !== 'function' || !window.JHPager) return;

  const STATUSES = ['To contact', 'Contacted', 'Replied', 'Referral asked', 'Referred', 'Not useful'];
  const CLOSED = new Set(['Referred', 'Not useful']);          // no follow-up reminders for these
  const SOURCES = { manual: 'You', post: 'Job post', email: 'E-mail', directory: 'HR directory', workbook: 'Workbook (unverified)' };
  const SOURCE_TIPS = { manual: 'Added by you', post: 'Found in a job post you pasted or forwarded', email: 'Found in a recruiter e-mail',
    directory: 'Saved from the HR directory', workbook: 'Imported from a companies workbook: check it before you rely on it' };
  const FIELDS = ['name', 'role', 'company', 'email', 'phone', 'linkedinUrl', 'status', 'nextFollowUp', 'notes'];
  const CONTACTS_PAGE_SIZE = 30;
  const DIRECTORY_PAGE_SIZE = 30;
  const EXPORT_URL = '/api/contacts/export.csv';
  const cs = { req: 0, companies: [] };

  // ================================================================ safe links: only these become clickable
  // "'" is allowed: o'brien@acme.com is a valid address (the href is set as an attribute, never parsed as HTML)
  const mailHref = u => (/^mailto:[^\s<>"`\\]+@[^\s<>"'`\\]+$/i.test(u || '') ? u : null);
  const telHref = u => (/^tel:\+?\d{5,15}$/.test(u || '') ? u : null);
  const waHref = u => (/^https:\/\/wa\.me\/\d{6,15}$/.test(u || '') ? u : null);
  function httpsHref(u) {
    if (!/^https:\/\//i.test(u || '')) return null;
    try { const x = new URL(u); return x.protocol === 'https:' && !x.username && !x.password ? x.href : null; } catch { return null; }
  }

  // ================================================================ small helpers
  const pad = n => String(n).padStart(2, '0');
  const todayIso = () => { const d = new Date(); return d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()); };
  const daysUntil = iso => Math.round((Date.parse(iso) - Date.parse(todayIso())) / 864e5);
  const isDue = c => !!c.nextFollowUp && !CLOSED.has(c.status) && daysUntil(c.nextFollowUp) <= 0;
  const shortDay = iso => new Date(iso + 'T00:00:00').toLocaleDateString(undefined, { day: 'numeric', month: 'short' });
  const title = c => c.name || c.email || c.phone || (c.linkedinUrl ? 'LinkedIn contact' : 'Contact');
  const withCurrent = (list, v) => (v && !list.includes(v) ? [...list, v] : list);
  const clean = body => Object.fromEntries(Object.entries(body).filter(([, v]) => v !== ''));   // a new contact: leave blanks out
  const statusChanged = () => { if (typeof loadStatus === 'function') loadStatus(); };      // refreshes the "due" badge

  function initials(c) {
    const base = c.name || (c.email || '').split('@')[0] || c.company || '?';
    const parts = base.replace(/[^\p{L}\p{N}]+/gu, ' ').trim().split(' ').filter(Boolean);
    if (!parts.length) return '?';
    return (parts[0][0] + (parts.length > 1 ? parts[parts.length - 1][0] : '')).toUpperCase();
  }

  function followChip(c) {
    if (!c.nextFollowUp || CLOSED.has(c.status)) return null;
    const d = daysUntil(c.nextFollowUp);
    if (Number.isNaN(d)) return null;
    if (d < 0) return el('span', { class: 'chip ct-bad', text: 'Overdue ' + -d + ' d' });
    if (d === 0) return el('span', { class: 'chip warn', text: 'Follow up today' });
    return el('span', { class: 'chip', text: 'In ' + d + ' d' });
  }

  async function copy(c) {
    const text = [[c.name, c.role].filter(Boolean).join(', '), c.company, c.email, c.phone, httpsHref(c.linkedinUrl)].filter(Boolean).join('\n');
    try { await navigator.clipboard.writeText(text); toast('Copied: ' + text.replace(/\n/g, ' · ')); }
    catch { toast('The browser did not allow copying'); }
  }

  // ================================================================ ways to reach a person (my contacts and the directory)
  /** E-mail, phone and LinkedIn as links: write, call, or open the profile. */
  function reachLine(c) {
    const linkedin = httpsHref(c.linkedinUrl);
    if (!c.email && !c.phone && !linkedin) return null;
    return el('div', { class: 'ct-reach' },
      reachLink(mailHref(c.mailtoUrl), c.email, 'Write an e-mail'),
      reachLink(telHref(c.telUrl), c.phone, 'Call'),
      reachLink(linkedin, linkedin && linkedin.replace(/^https:\/\/(www\.)?/, '').replace(/\/$/, ''), 'Open the LinkedIn profile (new tab)', true));
  }

  /** One of these links; plain text when the server made no safe address for it, and nothing without a text. */
  function reachLink(href, text, tip, newTab) {
    if (!text) return null;
    if (!href) return el('span', { class: 'ct-sel', text });
    return el('a', { class: 'ct-link', href, text, title: tip, target: newTab ? '_blank' : null, rel: newTab ? 'noopener noreferrer' : null });
  }

  /** One-click buttons: E-mail, Call, WhatsApp, LinkedIn (only the ones the contact has). */
  function reachButtons(c) {
    const a = (href, text, tip, newTab) => (href ? el('a', { class: 'btn small', href, text, title: tip,
      target: newTab ? '_blank' : null, rel: newTab ? 'noopener noreferrer' : null }) : null);
    return [
      a(mailHref(c.mailtoUrl), 'E-mail', 'Write to ' + (c.email || title(c))),
      a(telHref(c.telUrl), 'Call', 'Call ' + (c.phone || title(c))),
      a(waHref(c.whatsappUrl), 'WhatsApp', 'Open a WhatsApp chat (new tab)', true),
      a(httpsHref(c.linkedinUrl), 'LinkedIn', 'Open the LinkedIn profile (new tab)', true),
    ];
  }

  /** My private contacts can be offered to the HR directory, except a copy saved from it: that person is in it already. */
  const canSuggest = c => c.visibility === 'PRIVATE' && c.source !== 'directory';

  /** Where a contact of mine stands with the HR directory (nothing while it is private). */
  function sharingChip(c) {
    if (c.visibility === 'SUGGESTED') {
      return el('span', { class: 'chip ct-share', text: 'Suggested for HR directory', title: 'Waiting for the admin to approve it' });
    }
    if (c.visibility === 'PUBLIC') {
      return el('span', { class: 'chip ct-share public', text: 'In HR directory', title: 'Everyone can see its name, role, company, e-mail, phone and LinkedIn link' });
    }
    return null;
  }

  // ================================================================ one contact
  /** A contact card with its quick actions. opts.inJob: inside a job's panel (no job line); opts.onRemoved: after Delete. */
  function card(first, opts = {}) {
    let c = first;
    const box = el('article');
    const patch = body => api('/api/contacts/' + c.id, { method: 'PATCH', body });
    const save = async (body, okText) => {
      const u = await patch(body);
      draw(u);
      if (okText) toast(okText);
      statusChanged();
      return u;
    };

    function draw(next) {
      c = next;
      box.className = 'ct-card' + (opts.inJob ? ' compact' : '') + (isDue(c) ? ' due' : '');

      const status = el('select', { name: 'status', class: 'ct-status', 'data-s': c.status, 'aria-label': 'Status of ' + title(c) },
        ...withCurrent(STATUSES, c.status).map(s => el('option', { value: s, text: s })));
      status.value = c.status || STATUSES[0];
      status.addEventListener('change', async () => {
        try { await save({ status: status.value }, title(c) + ': ' + status.value); }
        catch (err) { status.value = c.status; toast('Could not save: ' + err.message); }
      });

      // typing a year fires "change" for 0002, 0020, … : save only a cleared field or a real date, a moment later
      const follow = el('input', { type: 'date', name: 'nextFollowUp', value: c.nextFollowUp || null, 'aria-label': 'Next follow-up with ' + title(c) });
      let followTimer;
      follow.addEventListener('change', () => {
        clearTimeout(followTimer);
        followTimer = setTimeout(async () => {
          const v = follow.value;
          if ((v || '') === (c.nextFollowUp || '') || (v && !/^(19|20)\d\d-\d\d-\d\d$/.test(v))) return;
          try { await save({ nextFollowUp: v }, v ? 'Follow up on ' + shortDay(v) : 'Follow-up removed'); }
          catch (err) { follow.value = c.nextFollowUp || ''; toast('Could not save: ' + err.message); }
        }, 700);
      });

      const who = opts.inJob ? null : el('div', { class: 'ct-who' },
        c.company ? el('b', { text: c.company }) : null,
        c.jobId ? [c.company ? ' · for ' : 'For ', c.jobUrl ? link(c.jobUrl, c.jobTitle || 'a job') : el('span', { text: c.jobTitle || 'a job' }),
          c.jobStatus ? el('span', { class: 'pill ct-jobst ' + c.jobStatus, text: cap(c.jobStatus) }) : null] : null);

      const reach = reachLine(c);

      const src = SOURCES[c.source] ? c.source : 'manual';
      const meta = el('div', { class: 'meta ct-meta' },
        el('span', { class: 'chip ct-src ' + src, text: SOURCES[src], title: SOURCE_TIPS[src] + (c.sourceDetail ? ': ' + c.sourceDetail : '') }),
        sharingChip(c),
        c.sourceDetail ? el('span', { class: 'ct-detail', text: c.sourceDetail, title: c.sourceDetail }) : null,
        el('span', { text: (c.createdAt ? 'added ' + ago(c.createdAt) : '') + (c.lastContactedAt ? ' · contacted ' + ago(c.lastContactedAt) : '') }));

      const acts = el('div', { class: 'ct-acts' },
        ...reachButtons(c),
        el('button', { type: 'button', class: 'btn small ghost', text: 'Copy', title: 'Copy name, company, e-mail, phone and LinkedIn link', onclick: () => copy(c) }),
        el('button', { type: 'button', class: 'btn small ghost', text: 'Contacted now', onclick: contactedNow,
          title: 'You just wrote or called: saves the time, status "Contacted", follow-up in 7 days' }),
        el('button', { type: 'button', class: 'btn small ghost', text: 'Edit', onclick: edit }),
        canSuggest(c) ? el('button', { type: 'button', class: 'btn small ghost', text: 'Suggest for HR directory', onclick: suggest,
          title: 'Offer this contact to everyone in the HR directory (after the admin approves it). Your notes and follow-ups stay private.' }) : null,
        el('button', { type: 'button', class: 'btn small ghost danger', text: 'Delete', onclick: remove }));

      // notes: saved when the box loses focus, without redrawing the card (it stays open)
      const notesBox = el('textarea', { name: 'notes', rows: '3', maxlength: '2000', placeholder: 'What you talked about, referral asked on…' });
      notesBox.value = c.notes || '';
      const preview = el('span', { class: 'ct-notes-preview', text: (c.notes || '').replace(/\s+/g, ' ') });
      const label = el('span', { class: 'ct-notes-label', text: c.notes ? 'Notes' : 'Add a note' });
      notesBox.addEventListener('change', async () => {
        try {
          c = await patch({ notes: notesBox.value });
          label.textContent = c.notes ? 'Notes' : 'Add a note';
          preview.textContent = (c.notes || '').replace(/\s+/g, ' ');
          toast('Notes saved');
        } catch (err) { toast('Could not save the notes: ' + err.message); }
      });
      const notes = el('details', { class: 'ct-notes' }, el('summary', {}, label, preview), notesBox);

      box.replaceChildren(
        el('div', { class: 'ct-avatar', 'aria-hidden': 'true', text: initials(c) }),
        el('div', { class: 'ct-body' },
          el('div', { class: 'ct-title' }, el('b', { text: title(c) }), c.role ? el('span', { class: 'ct-role', text: c.role }) : null),
          who, reach, meta, acts, notes),
        el('div', { class: 'ct-side' }, status,
          el('label', { class: 'ct-date' }, el('span', { text: 'Next follow-up' }), follow), followChip(c)));
    }

    async function contactedNow() {
      try {
        const u = await save({ contactedNow: true });
        toast('Marked contacted' + (u.nextFollowUp ? ' · follow up on ' + shortDay(u.nextFollowUp) : ''));
      } catch (err) { toast('Could not save: ' + err.message); }
    }

    async function suggest() {
      try {
        const u = await api('/api/contacts/' + c.id + '/suggest', { method: 'POST' });
        draw(u && u.id ? u : { ...c, visibility: 'SUGGESTED' });
        toast(title(c) + ' is suggested for the HR directory: the admin decides');
      } catch (err) { toast('Could not suggest: ' + err.message); }
    }

    function edit() {
      const open = $('.ct-form', box);
      if (open) { open.remove(); return; }
      const f = contactForm({ values: c, submitText: 'Save changes', onCancel: () => f.remove(),
        // every field is sent, so a field you emptied is cleared
        onSave: body => save(body, 'Saved ' + (body.name || title(c))) });
      box.append(f);
      f.elements.namedItem('name').focus();
    }

    async function remove() {
      if (!confirm('Delete ' + title(c) + (c.company ? ' (' + c.company + ')' : '') + '? This cannot be undone.')) return;
      try {
        await api('/api/contacts/' + c.id, { method: 'DELETE' });
        box.remove();
        toast('Deleted ' + title(c));
        if (typeof opts.onRemoved === 'function') opts.onRemoved();
        statusChanged();
      } catch (err) { toast('Could not delete: ' + err.message); }
    }

    draw(first);
    return box;
  }

  // ================================================================ add / edit form
  function contactForm({ values = {}, compact = false, submitText, onSave, onCancel }) {
    const v = k => (values[k] == null ? '' : String(values[k]));
    // initial values as attributes, so form.reset() goes back to them (the company of a job's quick form)
    const input = (name, attrs) => el('input', { name, autocomplete: 'off', value: v(name) || null, ...attrs });
    const field = (label, control, cls) => el('label', { class: 'ct-field' + (cls ? ' ' + cls : '') }, el('span', { text: label }), control);
    const fields = [
      field('Name', input('name', { maxlength: '120', placeholder: 'e.g. Priya Sharma' })),
      field('Role', input('role', { maxlength: '120', placeholder: 'HR, recruiter, hiring manager…' })),
      field('Company', input('company', { maxlength: '160', placeholder: 'Company' })),
      field('E-mail', input('email', { type: 'email', maxlength: '200', placeholder: 'name@company.com' })),
      field('Phone', input('phone', { type: 'tel', maxlength: '40', placeholder: '+91 98765 43210' })),
      field('LinkedIn profile', input('linkedinUrl', { type: 'url', maxlength: '300', placeholder: 'https://www.linkedin.com/in/…',
        title: 'Paste the profile link from your browser' })),
    ];
    if (!compact) {
      const current = v('status') || STATUSES[0];
      const st = el('select', { name: 'status' }, ...withCurrent(STATUSES, current).map(s => el('option', { value: s, text: s, selected: s === current })));
      const notes = el('textarea', { name: 'notes', rows: '3', maxlength: '2000', placeholder: 'Referral asked on…, what you talked about…', text: v('notes') });
      fields.push(field('Status', st), field('Next follow-up', input('nextFollowUp', { type: 'date' })), field('Notes', notes, 'full'));
    }
    const submit = el('button', { type: 'submit', class: 'btn primary' + (compact ? ' small' : ''), text: submitText });
    // The server's answer when the contact cannot be saved stays next to the form (the toast is gone after 4 seconds)
    const problem = el('p', { class: 'ct-form-error err hidden', role: 'alert' });
    const showProblem = text => { problem.textContent = text; problem.classList.toggle('hidden', !text); };
    const f = el('form', { class: 'ct-form' + (compact ? ' compact' : ''), autocomplete: 'off', novalidate: true },
      el('div', { class: 'ct-grid' }, ...fields),
      problem,
      el('div', { class: 'ct-form-acts' }, submit,
        onCancel ? el('button', { type: 'button', class: 'btn ghost' + (compact ? ' small' : ''), text: 'Cancel', onclick: onCancel }) : null,
        compact ? null : el('span', { class: 'ct-form-hint', text: 'Only you (and the admin) see your contacts. Job Hunter never looks people up online.' })));
    f.addEventListener('submit', async e => {
      e.preventDefault();
      const body = {};
      for (const k of FIELDS) { const ctl = f.elements.namedItem(k); if (ctl) body[k] = ctl.value.trim(); }
      if (!body.name && !body.email && !body.phone && !body.linkedinUrl) {
        showProblem('Fill in at least a name, an e-mail, a phone number or a LinkedIn link.');
        return;
      }
      showProblem('');
      submit.disabled = true;
      try {
        await onSave(body);
      } catch (err) {
        showProblem('Could not save: ' + err.message);
        toast('Could not save: ' + err.message);
      } finally {
        submit.disabled = false;
      }
    });
    return f;
  }

  // ================================================================ My contacts (the parts of the /contacts page)

  const search = el('input', { type: 'search', name: 'contactSearch', placeholder: 'Search name, company, e-mail, phone, notes…',
    autocomplete: 'off', 'aria-label': 'Search contacts' });
  const statusSel = el('select', { name: 'contactStatus', title: 'Status' }, el('option', { value: '', text: 'Any status' }),
    ...STATUSES.map(s => el('option', { value: s, text: s })));
  const companySel = el('select', { name: 'contactCompany', title: 'Company' }, el('option', { value: '', text: 'All companies' }));
  const dueBox = el('input', { type: 'checkbox', name: 'contactDue' });
  const addBtn = el('button', { type: 'button', class: 'btn primary', text: 'Add contact', 'aria-expanded': 'false' });
  const addForm = contactForm({ submitText: 'Save contact', onCancel: () => toggleAdd(false), onSave: async body => {
    const c = await api('/api/contacts', { method: 'POST', body: clean(body) });
    addForm.reset();
    toggleAdd(false);
    toast('Saved ' + title(c));
    statusChanged();
    reload();                                  // the newest contact is on the first page
  } });
  const addPanel = el('div', { class: 'panel ct-add hidden' }, el('h2', { text: 'Add a contact' }), addForm);
  const summary = el('p', { class: 'ct-summary' });
  const list = el('div', { class: 'cards ct-list' });
  // one page of contacts at a time (pager.js): a new filter starts on page 1
  const minePager = JHPager.create({ size: CONTACTS_PAGE_SIZE, noun: 'contacts', onPage: () => load(), scrollTo: list });
  const exportLink = el('a', { class: 'btn', href: EXPORT_URL, text: 'Export CSV' });
  const headActs = el('div', { class: 'ct-head-acts' }, addBtn, exportLink);
  const minePane = el('div', {}, addPanel,
    el('div', { class: 'filters' }, search, statusSel, companySel, el('label', { class: 'check' }, dueBox, 'Follow-up due')),
    summary, list, minePager.element);

  // the HR directory pane (filled by loadDirectory below)
  const dirSearch = el('input', { type: 'search', name: 'directorySearch', placeholder: 'Search name, role, company, e-mail…',
    autocomplete: 'off', 'aria-label': 'Search the HR directory' });
  const dirCompany = el('select', { name: 'directoryCompany', title: 'Company' }, el('option', { value: '', text: 'All companies' }));
  const dirSummary = el('p', { class: 'ct-summary' });
  const dirList = el('div', { class: 'cards ct-list' });
  const dirPager = JHPager.create({ size: DIRECTORY_PAGE_SIZE, noun: 'contacts', onPage: () => loadDirectory(), scrollTo: dirList });
  const directoryPane = el('div', {},
    el('div', { class: 'filters' }, dirSearch, dirCompany),
    dirSummary, dirList, dirPager.element);

  // ================================================================ into the page
  // The page names its places: /contacts has #contactsMount (and #contactsActions for Add contact and Export CSV),
  // /hr-directory has #directoryMount. A page without them only uses JHContacts (the job and application cards).
  const mineMount = document.getElementById('contactsMount');
  const directoryMount = document.getElementById('directoryMount');
  if (mineMount) {
    mineMount.replaceWith(minePane);
    const actions = document.getElementById('contactsActions');
    if (actions) actions.replaceWith(headActs); else minePane.prepend(headActs);
  }
  if (directoryMount) directoryMount.replaceWith(directoryPane);

  function toggleAdd(open) {
    addPanel.classList.toggle('hidden', !open);
    addBtn.setAttribute('aria-expanded', String(open));
    if (open) addForm.elements.namedItem('name').focus();
  }
  addBtn.addEventListener('click', () => toggleAdd(addPanel.classList.contains('hidden')));

  const filtered = () => !!(search.value.trim() || statusSel.value || companySel.value || dueBox.checked);

  /** Loads the pager's current page of my contacts (or, for the admin's "View as", that user's). */
  async function load() {
    const my = ++cs.req;                       // a newer request wins
    const p = new URLSearchParams({ page: String(minePager.page), size: String(minePager.size) });
    if (search.value.trim()) p.set('q', search.value.trim());
    if (statusSel.value) p.set('status', statusSel.value);
    if (companySel.value) p.set('company', companySel.value);
    if (dueBox.checked) p.set('due', 'true');
    try {
      const d = await api(viewAsUrl('/api/contacts?' + p));
      if (my !== cs.req) return;
      const items = (d && d.items) || [];
      fillCompanies((d && d.companies) || []);
      Object.assign(cs, { count: Number(d && d.total) || 0, due: Number(d && d.due) || 0, filtered: filtered() });
      renderSummary();
      // after a delete the page is loaded again: the next contact moves up and the totals stay right
      list.replaceChildren(...items.map(c => card(c, { onRemoved: load })));
      if (!cs.count) {
        list.append(filtered()
          ? el('div', { class: 'empty' }, el('b', { text: 'No contact matches these filters' }),
            el('button', { type: 'button', class: 'btn small', text: 'Clear filters', onclick: () => {
              search.value = ''; statusSel.value = ''; companySel.value = ''; dueBox.checked = false; reload();
            } }))
          : emptyAll());
      }
      minePager.show(d);
    } catch (err) { if (my === cs.req) toast('Could not load contacts: ' + err.message); }
  }

  /** A filter or the search changed: back to the first page, then load. */
  function reload() {
    minePager.reset();
    load();
  }

  // "3 contacts · 1 follow-up due": the due part follows every status poll (Contacted now, a new date, Delete)
  function renderSummary() {
    const n = cs.count, due = cs.due;
    summary.replaceChildren(el('b', { text: String(n) }), ' ' + (n === 1 ? 'contact' : 'contacts') + (cs.filtered ? ' for these filters' : ''),
      ...(due ? [' · ', el('b', { text: String(due) }), due === 1 ? ' follow-up due' : ' follow-ups due'] : []));
  }

  // the server sends every company that has contacts now (a company whose last contact went away drops out)
  function fillCompanies(names) {
    const keep = companySel.value;
    const list = withCurrent(names.filter(n => typeof n === 'string' && n), keep);   // keep the chosen one while it is on
    if (list.join('\n') === cs.companies.join('\n')) return;
    cs.companies = list;
    companySel.replaceChildren(el('option', { value: '', text: 'All companies' }), ...list.map(n => el('option', { value: n, text: n })));
    companySel.value = keep;
  }

  function emptyAll() {
    return el('div', { class: 'empty ct-empty' },
      el('b', { text: 'No HR contacts yet' }),
      el('p', { text: 'Press "Add contact", use the Contacts button on a job or an application, or save one from the HR directory.' }),
      el('div', { class: 'admin-only' },
        el('p', { text: 'Contacts are also added automatically:' }),
        el('ul', {},
          el('li', { text: 'from job posts you paste (Paste tab) or forward to your Telegram bot: the recruiter\'s name, e-mail, phone number or LinkedIn link in the post' }),
          el('li', { text: 'from recruiter e-mails in the mailboxes you connected' }))),
      el('p', { text: 'Job Hunter never looks people up online: it keeps only what you type, paste, forward or receive.' }));
  }

  let searchTimer;
  search.addEventListener('input', () => { clearTimeout(searchTimer); searchTimer = setTimeout(reload, 250); });
  [statusSel, companySel, dueBox].forEach(c => c.addEventListener('change', reload));

  // ================================================================ the HR directory
  const ds = { req: 0, companies: [] };

  /** Loads the pager's current page of the directory (the same for everybody: no "View as" here). */
  async function loadDirectory() {
    const my = ++ds.req;                       // a newer request wins
    const p = new URLSearchParams({ page: String(dirPager.page), size: String(dirPager.size) });
    if (dirSearch.value.trim()) p.set('q', dirSearch.value.trim());
    if (dirCompany.value) p.set('company', dirCompany.value);
    try {
      const d = await api('/api/directory?' + p);
      if (my !== ds.req) return;
      const items = (d && d.items) || [];
      fillDirectoryCompanies((d && d.companies) || []);
      const total = Number(d && d.total) || 0;
      dirSummary.replaceChildren(el('b', { text: String(total) }), total === 1 ? ' contact' : ' contacts', ' in the HR directory');
      dirList.replaceChildren(...items.map(directoryCard));
      if (!total) dirList.replaceChildren(emptyDirectory());
      dirPager.show(d);
    } catch (err) { if (my === ds.req) toast('Could not load the HR directory: ' + err.message); }
  }

  /** The directory search changed: back to the first page, then load. */
  function reloadDirectory() {
    dirPager.reset();
    loadDirectory();
  }

  function fillDirectoryCompanies(names) {
    const keep = dirCompany.value;
    const list = withCurrent(names.filter(n => typeof n === 'string' && n), keep);
    if (list.join('\n') === ds.companies.join('\n')) return;
    ds.companies = list;
    dirCompany.replaceChildren(el('option', { value: '', text: 'All companies' }), ...list.map(n => el('option', { value: n, text: n })));
    dirCompany.value = keep;
  }

  function emptyDirectory() {
    const filteredNow = !!(dirSearch.value.trim() || dirCompany.value);
    return el('div', { class: 'empty' },
      el('b', { text: filteredNow ? 'No directory contact matches this search' : 'The HR directory is empty so far' }),
      filteredNow ? null : 'Suggest one of your contacts with "Suggest for HR directory" in My contacts: after the admin approves it, everybody can reach that recruiter.');
  }

  /** A shared contact: only its work details, with E-mail / Call / LinkedIn and "Save to my contacts". */
  function directoryCard(d) {
    const save = el('button', { type: 'button', class: 'btn small primary', text: 'Save to my contacts' });
    save.addEventListener('click', async () => {
      save.disabled = true;
      try {
        const r = await api('/api/directory/' + d.id + '/save', { method: 'POST' });
        const isNew = !(r && r.created === false);
        save.textContent = isNew ? 'Saved ✓' : 'Already in my contacts';
        toast(isNew ? title(d) + ' is now in your contacts' : 'You already have ' + title(d) + ' in your contacts');
        statusChanged();
      } catch (err) { save.disabled = false; toast('Could not save: ' + err.message); }
    });
    return el('article', { class: 'ct-card ct-dir' },
      el('div', { class: 'ct-avatar', 'aria-hidden': 'true', text: initials(d) }),
      el('div', { class: 'ct-body' },
        el('div', { class: 'ct-title' }, el('b', { text: title(d) }), d.role ? el('span', { class: 'ct-role', text: d.role }) : null),
        d.company ? el('div', { class: 'ct-who' }, el('b', { text: d.company })) : null,
        reachLine(d),
        el('div', { class: 'ct-acts' }, ...reachButtons(d),
          el('button', { type: 'button', class: 'btn small ghost', text: 'Copy', title: 'Copy name, company, e-mail, phone and LinkedIn link', onclick: () => copy(d) }))),
      el('div', { class: 'ct-side' }, save));
  }

  let dirTimer;
  dirSearch.addEventListener('input', () => { clearTimeout(dirTimer); dirTimer = setTimeout(reloadDirectory, 250); });
  dirCompany.addEventListener('change', reloadDirectory);

  // ---------------------------------------------------------------- the admin's approvals (/admin/hr-approvals)
  const ADMIN_CONTACTS_URL = '/api/admin/contacts';

  /** A suggested contact with Approve (PUBLIC) and Reject (PRIVATE), for the admin's page. onDecided() after either. */
  function suggestionCard(sg, onDecided) {
    const box = el('article', { class: 'ct-card ct-dir' });
    const decide = async (visibility, doneText) => {
      try {
        await api(ADMIN_CONTACTS_URL + '/' + sg.id + '/visibility', { method: 'PATCH', body: { visibility } });
        box.remove();
        toast(doneText);
        if (typeof onDecided === 'function') onDecided(visibility);
      } catch (err) { toast('Could not save: ' + err.message); }
    };
    const by = 'Suggested by ' + (sg.ownerName || 'a user') + (sg.suggestedAt ? ' ' + ago(sg.suggestedAt) : '');
    box.append(
      el('div', { class: 'ct-avatar', 'aria-hidden': 'true', text: initials(sg) }),
      el('div', { class: 'ct-body' },
        el('div', { class: 'ct-title' }, el('b', { text: title(sg) }), sg.role ? el('span', { class: 'ct-role', text: sg.role }) : null),
        sg.company ? el('div', { class: 'ct-who' }, el('b', { text: sg.company })) : null,
        reachLine(sg),
        el('div', { class: 'meta ct-meta', text: by + (sg.sourceDetail ? ' · ' + sg.sourceDetail : '') })),
      el('div', { class: 'ct-side' },
        el('button', { type: 'button', class: 'btn small primary', text: 'Approve', onclick: () => decide('PUBLIC', title(sg) + ' is in the HR directory') }),
        el('button', { type: 'button', class: 'btn small ghost danger', text: 'Reject', onclick: () => decide('PRIVATE', title(sg) + ' stays private') })));
    return box;
  }

  // ================================================================ job / application cards (app.js)
  /** The contacts of one job with a quick add form, for job and application cards. onCount(n) after every change. */
  function panel(job, onCount) {
    const note = el('p', { class: 'muted ct-pnote', text: 'Loading contacts…' });
    const items = el('div', { class: 'ct-plist' });
    const changed = () => {
      const n = $$('.ct-card', items).length;
      // only the admin's contacts are picked up by themselves (from his pasted posts and mailboxes)
      note.textContent = 'No contacts for this job yet: add the recruiter or HR person below.' + (isAdmin()
        ? ' Names, e-mails, phone numbers and LinkedIn links in job posts and recruiter e-mails are added by themselves.' : '');
      note.classList.toggle('hidden', n > 0);
      if (typeof onCount === 'function') onCount(n);
    };
    const opts = { inJob: true, onRemoved: changed };
    const quick = contactForm({ compact: true, values: { company: job.company || '' }, submitText: 'Add contact', onSave: async body => {
      const c = await api('/api/contacts', { method: 'POST', body: { ...clean(body), jobId: job.id } });
      items.prepend(card(c, opts));
      quick.reset();
      changed();
      toast('Saved ' + title(c));
      statusChanged();
    } });
    const box = el('div', { class: 'ct-panel' },
      el('div', { class: 'ct-panel-head', text: 'HR contacts' + (job.company ? ' · ' + job.company : '') }), note, items, quick);
    (async () => {
      try {
        const d = await api(viewAsUrl('/api/contacts?jobId=' + encodeURIComponent(job.id)));
        items.replaceChildren(...((d && d.items) || []).map(c => card(c, opts)));
        changed();
      } catch (err) { note.textContent = 'Could not load the contacts: ' + err.message; }
    })();
    return box;
  }
  window.JHContacts = Object.freeze({ panel, suggestionCard });

  // ================================================================ start
  // "Follow-up due" follows every status poll (Contacted now, a new date, Delete); frame.js draws the badge
  document.addEventListener('jh:status', e => {
    const n = Number(e.detail && e.detail.contactsDue) || 0;
    if (typeof cs.count === 'number' && cs.due !== n && !state.viewAs) { cs.due = n; renderSummary(); }
  });
  exportLink.href = viewAsUrl(EXPORT_URL);     // "View as": that user's export (the server allows ?userId= only for the admin)
  dueBox.checked = new URLSearchParams(location.search).get('due') === 'true';    // /contacts?due=true from Home
  if (mineMount) load();
  if (directoryMount) loadDirectory();
})();
