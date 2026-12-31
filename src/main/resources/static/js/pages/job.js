// One job's own page (/jobs/{id}): the full description, why it matches you (which of your skills it asks for), the
// company (careers page, LinkedIn, its other jobs), your actions (Apply, Save, the stage, Hide, notes), your
// timeline for it and its HR contacts. The job comes from GET /api/jobs/{id}; every change is PATCH /api/jobs/{id},
// after which the page is drawn again from the answer. The job's id is in <main data-job-id> (templates/seeker/job.html).
// Safety: every text from the job source goes in through textContent (el); only http(s) / mailto links are clickable.
// Uses ui.js, api.js, frame.js, parts/job-cards.js (stage names, titleLink, kindChips) and parts/contacts.js (JHContacts.panel).
(() => {
  'use strict';
  const root = document.getElementById('jobPage');
  if (!root) return;
  const jobId = document.getElementById('content').dataset.jobId;
  let details = null;                     // the last answer of GET /api/jobs/{id}

  async function load() {
    try {
      details = await api('/api/jobs/' + encodeURIComponent(jobId));
      draw();
    } catch (err) {
      root.replaceChildren(empty('This job is not available', 'It may have been removed, or the address is wrong. '
        + 'Find more on the Jobs page. (' + err.message + ')'));
    }
  }

  /** Saves a change of your own state of the job (stage, saved, hidden or notes) and draws the page again. */
  async function change(body, doneMessage) {
    try {
      details.job = await api('/api/jobs/' + encodeURIComponent(jobId), { method: 'PATCH', body });
      draw();
      toast(doneMessage);
      loadStatus();
    } catch (err) { toast('Could not save: ' + err.message); draw(); }
  }

  // ================================================================ the page
  function draw() {
    const j = details.job;
    document.title = j.title + ' · Job Hunter';
    root.replaceChildren(
      head(j),
      el('div', { class: 'job-layout' },
        el('div', { class: 'job-main' }, whyItMatches(j), description(j), timeline(details.events || [])),
        el('aside', { class: 'job-aside' }, actions(j), companyCard(j), contactsBox(j))));
  }

  function head(j) {
    const ring = el('div', { class: 'ring ' + (j.score >= 70 ? 'good' : j.score >= 50 ? 'mid' : ''), title: 'Your match score' },
      el('span', { text: String(j.score) }));
    ring.style.setProperty('--p', String(j.score));
    return el('div', { class: 'job-head panel' }, ring,
      el('div', {},
        el('h1', { text: j.title }),
        el('div', { class: 'who' }, el('b', { text: j.company || '' }), j.location ? (j.company ? ' · ' : '') + j.location : ''),
        el('div', { class: 'chips' },
          ...kindChips(j, 'years'),            // the years, the type, Remote and the region (parts/job-cards.js)
          j.salary ? el('span', { class: 'chip', text: j.salary }) : null,
          j.companyPay ? el('span', { class: 'chip pay', text: 'Pay estimate (company research): ' + j.companyPay,
            title: 'An estimate from the company research, not the pay of this job' }) : null,
          j.closed ? el('span', { class: 'chip closed', text: 'Closed', title: 'This job is closed: it stays in your own lists' }) : null,
          j.stale && !j.closed ? el('span', { class: 'chip warn', text: 'May be closed', title: 'The company feed stopped listing it' }) : null,
          el('span', { class: 'pill ' + j.status, text: stageName(j.status) }),
          j.saved ? el('span', { class: 'chip', text: '★ Saved' }) : null,
          j.hidden ? el('span', { class: 'chip', text: 'Hidden' }) : null),
        el('div', { class: 'meta' }, 'via ' + j.source + (j.sourceDetail ? ' · ' + j.sourceDetail : '')
          + (j.alsoSeenIn ? ' · also on ' + j.alsoSeenIn : '') + ' · found ' + ago(j.firstSeen)
          + (j.postedAt ? ' · posted ' + ago(j.postedAt) : ''))));
  }

  /** Which of your skills the posting asks for: the server's match (JobMatch.matchedSkills) and score. */
  function whyItMatches(j) {
    const skills = j.skills ? j.skills.split(', ').filter(Boolean) : [];
    const verdict = j.overseas === true ? 'A job abroad: shown because of where you search, never counted as a match.'
      : j.score >= 70 ? 'A strong match for you.' : j.score >= 50 ? 'A fair match for you.'
        : j.relevant ? 'A weak match: few of your skills.' : 'Outside your skills.';
    return el('section', { class: 'panel' },
      el('h2', { text: 'Why it matches you' }),
      el('p', {}, el('b', { text: 'Score ' + j.score + ' of 100. ' }), verdict),
      skills.length
        ? el('div', {}, el('span', { class: 'muted', text: 'Your skills in this posting: ' }),
          el('div', { class: 'chips' }, ...skills.map(s => el('span', { class: 'chip skill', text: s }))))
        : el('p', { class: 'muted', text: 'None of your skills appear in this posting. Add skills on your Profile page, or read the description below.' }),
      el('p', { class: 'hint', text: 'The score adds up: a developer job title, your skills found in the posting, the years it asks for '
        + 'against your experience range, India or remote, and how recent it is. No AI is involved.' }));
  }

  /** The posting's text line by line (a pasted post keeps its lines): text nodes with a <br> between them, never HTML. */
  function textLines(text) {
    const box = el('div', { class: 'job-description' });
    text.split('\n').forEach((line, index) => {
      if (index > 0) box.append(el('br'));
      box.append(document.createTextNode(line));
    });
    return box;
  }

  function description(j) {
    const text = (details.description || '').trim();
    return el('section', { class: 'panel' },
      el('h2', { text: 'The job' }),
      text ? textLines(text)
        : el('p', { class: 'muted', text: 'The source sent no description. Open the official posting to read it.' }),
      el('p', {}, link(j.url, 'Open the official posting ↗', 'btn')));
  }

  function timeline(events) {
    if (!events.length) return null;
    return el('section', { class: 'panel' },
      el('h2', { text: 'Your timeline' }),
      el('ul', { class: 'timeline' }, ...events.map(e => el('li', {},
        el('span', { class: 'pill ' + e.kind, text: cap(e.kind) }), ' ', e.subject || '',
        el('span', { class: 'when', text: day(e.occurredAt) + (e.origin === 'email' ? ' · from ' + (e.accountLabel || 'e-mail') : '') })))));
  }

  // ================================================================ your actions
  function actions(j) {
    const confirmBox = el('div', { class: 'confirm hidden' }, 'Did you apply?',
      el('button', { class: 'btn small primary', text: 'Yes, mark applied', onclick: () => change({ status: 'APPLIED' }, stageMessage('APPLIED')) }),
      el('button', { class: 'btn small ghost', text: 'Not yet', onclick: () => confirmBox.classList.add('hidden') }));
    const stage = el('select', { name: 'stage', 'aria-label': 'Application stage' },
      ...STAGES.map(s => el('option', { value: s, text: stageName(s), selected: s === j.status })));
    stage.addEventListener('change', () => change({ status: stage.value }, stageMessage(stage.value)));
    const notes = el('textarea', { name: 'notes', rows: '4', maxlength: '2000', placeholder: 'Notes: referral, HR contact, interview date…' });
    notes.value = j.notes || '';
    notes.addEventListener('change', () => change({ notes: notes.value }, 'Notes saved'));
    return el('section', { class: 'panel stack' },
      el('h2', { text: 'Your actions' }),
      el('button', { class: 'btn primary', text: 'Apply on the official site ↗', onclick: () => {
        const href = safeHref(j.url);
        if (href) window.open(href, '_blank', 'noopener');
        if (j.status === 'NEW') confirmBox.classList.remove('hidden');
      } }),
      confirmBox,
      el('button', { class: 'btn', text: j.saved ? '★ Saved' : '☆ Save', 'aria-pressed': String(j.saved),
        onclick: () => change({ saved: !j.saved }, j.saved ? 'Removed from Saved' : 'Saved: find it under "Saved"') }),
      el('label', {}, 'Application stage', stage),
      el('label', {}, 'Notes (only you see them)', notes),
      el('button', { class: 'btn ghost small', text: j.hidden ? 'Unhide' : 'Hide this job', onclick: () => change({ hidden: !j.hidden },
        j.hidden ? 'Back in your job list' : 'Hidden: find it under Jobs → Hidden') }));
  }

  function companyCard(j) {
    if (!j.company) return null;
    const more = '/jobs?' + new URLSearchParams({ company: j.company, label: j.company });
    return el('section', { class: 'panel stack' },
      el('h2', { text: j.company }),
      details.careersUrl ? link(details.careersUrl, 'Careers page ↗') : null,
      details.linkedinUrl ? link(details.linkedinUrl, 'LinkedIn page ↗') : null,
      el('a', { href: more, text: 'More open jobs at ' + j.company }));
  }

  /** The HR contacts of this job, with a quick add form (parts/contacts.js). */
  function contactsBox(j) {
    if (!window.JHContacts) return null;
    return el('section', { class: 'panel' }, window.JHContacts.panel(j, () => {}));
  }

  load();
})();
