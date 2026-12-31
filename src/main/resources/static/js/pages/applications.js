// The Applications page (/applications, and the admin's "View as"): every job the user applied to, its stage and its
// timeline, one page at a time. The counts above the list cover every application. "Add step" adds a note or a step
// the user marks himself (test, interview, offer, ...). The admin runs the platform and does not apply: he reads a
// user's applications only through "View as", without "Add step" (the server refuses it for him anyway: 403).
// Uses ui.js, api.js, frame.js, pager.js, parts/job-cards.js (contactsButton) and parts/contacts.js.
(() => {
  'use strict';
  if (!document.getElementById('apps')) return;

  const APPS_PAGE_SIZE = 20;
  const appsPager = JHPager.create({ size: APPS_PAGE_SIZE, noun: 'applications', onPage: () => loadApplications(), scrollTo: $('#apps') });
  $('#apps').after(appsPager.element);
  let appsReq = 0;

  async function loadApplications() {
    const myReq = ++appsReq;              // a newer request wins
    try {
      const d = await api(viewAsUrl('/api/applications?page=' + appsPager.page + '&size=' + appsPager.size));
      if (myReq !== appsReq) return;
      const c = d.counts || {};
      // "active": still in progress, the number next to Applications in the menu (the server counts both the same way)
      $('#appKpis').replaceChildren(
        kpi(d.total, 'applications'),
        kpi(d.active || 0, 'active', 'Applied, at a test or interview, or with an offer: the number next to Applications in the menu'),
        kpi(c.APPLIED || 0, 'waiting'), kpi(c.ASSESSMENT || 0, 'tests'), kpi(c.INTERVIEW || 0, 'interviews'),
        kpi(c.OFFER || 0, 'offers'), kpi(c.REJECTED || 0, 'rejected'), kpi((d.responseRate || 0) + '%', 'got a reply'));
      const list = $('#apps');
      list.replaceChildren(...d.items.map(appCard));
      if (!d.total) list.append(empty('No applications yet', state.viewAs
        ? state.viewAs.name + ' has not applied to a job yet.'
        : 'Mark a job "Applied": press "Apply" on it, or pick "Applied" in its stage list.'));
      appsPager.show(d);
      const un = $('#unlinked');
      un.replaceChildren(...(d.unlinked || []).map(e => el('div', { class: 'item' },
        el('div', { class: 'what' }, el('span', { class: 'pill ' + e.kind, text: cap(e.kind) }), ' ', el('b', { text: e.company || '' }),
          el('div', { class: 'muted', text: (e.subject || '') + ' · ' + day(e.occurredAt) })))));
      // E-mails of a connected mailbox that match no application: most users have none, so the box stays hidden
      $('#unlinkedBox').classList.toggle('hidden', !(d.unlinked || []).length);
    } catch (err) { if (myReq === appsReq) toast('Could not load applications: ' + err.message); }
  }
  function kpi(n, label, title) { return el('div', { class: 'kpi', title }, el('b', { text: String(n) }), el('span', { text: label })); }

  function appCard(it) {
    const j = it.job;
    // The admin reads applications only through "View as" (read only): no "Add step" for him
    const form = isAdmin() ? null : stepForm(j);
    const card = el('article', { class: 'app-card' },
      el('div', { class: 'app-head' },
        el('div', {},
          el('h3', {}, titleLink(j)),
          el('div', { class: 'who' }, el('b', { text: j.company || '' }), j.location ? ' · ' + j.location : ''),
          el('div', { class: 'meta' }, 'Applied ' + (it.appliedAt ? day(it.appliedAt) + ' (' + it.daysSinceApplied + ' days ago)' : '—'),
            it.followUp ? el('span', { class: 'followup', text: ' · No reply for 10+ days: consider a polite follow-up' }) : null)),
        el('div', { class: 'ct-app-side' }, el('span', { class: 'pill ' + j.status, text: cap(j.status) }),
          contactsButton(j, p => (form ? form.before(p) : card.append(p))))),
      el('ul', { class: 'timeline' }, ...it.events.map(e => el('li', {},
        el('span', { class: 'pill ' + e.kind, text: cap(e.kind) }), ' ', e.subject || '',
        el('span', { class: 'when', text: day(e.occurredAt) + (e.origin === 'email' ? ' · from ' + (e.accountLabel || 'e-mail') : '') })))),
      form);
    return card;
  }

  /** "Add step" under an application: a note, or a step the user marks himself (test, interview, offer, ...). */
  function stepForm(j) {
    const kind = el('select', { name: 'kind' }, ...['NOTE', 'APPLIED', 'ASSESSMENT', 'INTERVIEW', 'OFFER', 'REJECTED'].map(k => el('option', { value: k, text: cap(k) })));
    const text = el('input', { name: 'text', placeholder: 'e.g. HR call Monday 11 am', maxlength: '300', autocomplete: 'off' });
    const form = el('form', { class: 'inline-form' }, kind, text, el('button', { class: 'btn small primary', text: 'Add step' }));
    form.addEventListener('submit', async e => {
      e.preventDefault();
      try {
        await api('/api/applications/' + j.id + '/events', { method: 'POST', body: { kind: kind.value, text: text.value } });
        toast('Added to the timeline');
        loadApplications();
      } catch (err) { toast('Could not add: ' + err.message); }
    });
    return form;
  }

  loadApplications();
})();
