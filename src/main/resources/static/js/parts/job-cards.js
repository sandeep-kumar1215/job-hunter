// A job's card, the same on every list of jobs: Jobs, Saved, the admin's Jobs, Paste results and "View as".
// A job seeker's card links to the job's own page (/jobs/{id}) and has his own controls: Apply, Save, the application
// stage, HR contacts, notes and Hide. The admin runs the platform and does not apply: his card opens the posting and
// its HR contacts, and during "View as" shows that user's stage, Saved and Hidden read only.
// Saved, Hidden and the stage are independent (PATCH /api/jobs/{id} with {saved}, {hidden} or {status}): saving or
// hiding an application keeps it in Applications. After a change the card is drawn again and a "jh:jobchanged" event
// tells the page (the Saved page then loads its list again).
// Uses ui.js, api.js and frame.js (loadStatus); the Contacts button uses parts/contacts.js (window.JHContacts).
'use strict';

// The job's type as its card names it, when the posting is not a plain full-time job (the job's "jobType", read from
// the posting when it is stored); full-time or unknown shows nothing
const JOB_TYPE_NAMES = { INTERNSHIP: 'Internship', CONTRACT: 'Contract', PART_TIME: 'Part-time' };

/**
 * "2–4 yrs", "5+ yrs" or null: the years the job asks for, the ones the Experience filter uses (expMinYears /
 * expMaxYears, service.JobKind), else the years the matching found (expMin / expMax). unit: "yrs" or "years".
 */
function yearsOf(j, unit = 'yrs') {
  const known = j.expMinYears != null;
  const from = known ? j.expMinYears : j.expMin;
  const to = known ? j.expMaxYears : j.expMax;
  if (from == null) return null;
  return (to == null ? from + '+' : (from === to ? String(from) : from + '–' + to)) + ' ' + unit;
}

/**
 * The job's kind as chips, the same on its card and on its own page (js/pages/job.js): the years it asks for, its
 * type when it is not plain full-time, Remote, and where abroad it is (the region's name, "Europe", or "Abroad").
 */
/** True when the Jobs page's Experience filter is a band of years (0-1, 1-3 ...): jobs without stated years show too. */
function experienceBandChosen() {
  const exp = document.getElementById('exp');
  return !!(exp && exp.value && exp.value !== 'any' && exp.value !== 'intern');
}

function kindChips(j, unit) {
  const years = yearsOf(j, unit);
  const unstated = !years && j.jobType !== 'INTERNSHIP' && experienceBandChosen();
  return [
    years ? el('span', { class: 'chip', text: years, title: 'The experience the posting asks for' }) : null,
    unstated ? el('span', { class: 'chip', text: 'Experience not stated', title: 'The posting does not say how many years it asks for, so it is shown in every experience range' }) : null,
    JOB_TYPE_NAMES[j.jobType] ? el('span', { class: 'chip info', text: JOB_TYPE_NAMES[j.jobType] }) : null,
    j.remote ? el('span', { class: 'chip info', text: 'Remote' }) : null,
    j.overseas ? el('span', { class: 'chip abroad', text: j.regionLabel || 'Abroad', title: 'The job is outside India' }) : null,
  ];
}

function jobCard(j) {
  const ring = el('div', { class: 'ring ' + (j.score >= 70 ? 'good' : j.score >= 50 ? 'mid' : ''), title: 'Match score' }, el('span', { text: String(j.score) }));
  ring.style.setProperty('--p', String(j.score));
  const chips = el('div', { class: 'chips' },
    ...kindChips(j),
    j.salary ? el('span', { class: 'chip', text: j.salary }) : null,
    // The server sends the pay estimate only for jobs that are no internship, and the Java fit only to Java people
    j.companyPay ? el('span', { class: 'chip pay', text: 'Pay estimate (company research): ' + j.companyPay,
      title: 'An estimate from the company research, not the pay of this job' }) : null,
    j.researchRank ? el('span', { class: 'chip info', text: 'Rank in company lists: ' + j.researchRank }) : null,
    j.javaFit ? el('span', { class: 'chip fit-' + j.javaFit, text: 'Java fit: ' + j.javaFit }) : null,
    j.closed ? el('span', { class: 'chip closed', text: 'Closed', title: 'This job is closed: it stays in your own lists' }) : null,
    j.stale && !j.closed ? el('span', { class: 'chip warn', text: 'May be closed', title: 'The company feed stopped listing it' }) : null,
    // A job abroad is never counted as a match (it shows "Abroad"), so it is not called "outside your skills"
    !j.relevant && j.overseas !== true && !isAdminsOwnView() ? el('span', { class: 'chip', text: 'Outside your skills' }) : null,
    j.foundBy ? el('span', { class: 'chip info', text: 'Found by "' + j.foundBy + '"' }) : null,
    ...(j.skills ? j.skills.split(', ').filter(Boolean).map(s => el('span', { class: 'chip skill', text: s })) : []));
  const meta = el('div', { class: 'meta' },
    'via ' + j.source + (j.sourceDetail ? ' · ' + j.sourceDetail : '') + (j.alsoSeenIn ? ' · also on ' + j.alsoSeenIn : ''),
    ' · found ' + ago(j.firstSeen) + (j.postedAt ? ' · posted ' + ago(j.postedAt) : ''));

  // data-id: the Jobs page keeps the cards when a finished search brings the same jobs again (jobs.js)
  const card = el('article', { class: 'job' + (j.hidden ? ' dim' : ''), 'data-id': String(j.id) });
  const main = el('div', {},
    el('h3', {}, titleLink(j)),
    el('div', { class: 'who' }, el('b', { text: j.company || '' }), j.location ? (j.company ? ' · ' : '') + j.location : ''),
    chips, meta,
    j.snippet ? el('div', { class: 'snippet', text: j.snippet }) : null);
  card.append(ring, main, isAdmin() ? adminSide(j, card, main) : applicantSide(j, card, main));
  return card;
}

// A job card's controls. Saved, Hidden and the application stage are independent: saving or hiding an application
// keeps it in Applications (PATCH /api/jobs/{id} with {saved}, {hidden} or {status}).
const STAGES = ['NEW', 'APPLIED', 'ASSESSMENT', 'INTERVIEW', 'OFFER', 'REJECTED'];
const stageName = s => (s === 'NEW' ? 'Not applied' : cap(s));

/** A visitor's own controls: Apply, Save, the application stage, HR contacts, notes and Hide. */
function applicantSide(j, card, main) {
  const notes = notesBox(j);
  const confirm = applyConfirm(j, card);
  main.append(confirm, notes);
  return el('div', { class: 'side' },
    el('button', { class: 'btn primary', text: 'Apply ↗', onclick: () => openToApply(j, confirm) }),
    el('button', { class: 'btn', text: j.saved ? '★ Saved' : '☆ Save', 'aria-pressed': String(j.saved),
      onclick: () => changeJob(j, { saved: !j.saved }, card, j.saved ? 'Removed from Saved' : 'Saved: find it under "Saved"') }),
    stageSelect(j, card),
    contactsButton(j, p => card.append(p)),
    el('div', { class: 'row-btns' },
      el('button', { class: 'btn ghost small', text: 'Notes', onclick: () => notes.classList.toggle('hidden') }),
      el('button', { class: 'btn ghost small', text: j.hidden ? 'Unhide' : 'Hide', onclick: () => changeJob(j,
        { hidden: !j.hidden }, card, j.hidden ? 'Back in your job list' : 'Hidden: find it under "Hidden"') })));
}

/**
 * The admin's side of a card: he runs the platform and does not apply, so he opens the posting and its HR contacts,
 * nothing more. While he views a visitor's data, that visitor's stage, Saved, Hidden and notes show read only.
 */
function adminSide(j, card, main) {
  if (state.viewAs && j.notes) main.append(el('div', { class: 'notes-read', text: 'Notes: ' + j.notes }));
  return el('div', { class: 'side' },
    link(j.url, 'Open posting ↗', 'btn'),
    state.viewAs ? pipelineLabels(j) : null,
    contactsButton(j, p => card.append(p)));
}

/** A visitor's stage, Saved and Hidden as plain labels ("View as" is read only). */
function pipelineLabels(j) {
  return el('div', { class: 'chips' },
    el('span', { class: 'pill ' + j.status, text: stageName(j.status) }),
    j.saved ? el('span', { class: 'chip', text: '★ Saved' }) : null,
    j.hidden ? el('span', { class: 'chip', text: 'Hidden' }) : null);
}

/** The application stage of a job: "Not applied", Applied, Assessment, Interview, Offer or Rejected. */
function stageSelect(j, card) {
  const select = el('select', { title: 'Application stage', name: 'stage' },
    ...STAGES.map(s => el('option', { value: s, text: stageName(s), selected: s === j.status })));
  select.addEventListener('change', () => changeJob(j, { status: select.value }, card, stageMessage(select.value)));
  return select;
}

function stageMessage(stage) {
  if (stage === 'APPLIED') return 'Marked applied: it is now in Applications';
  if (stage === 'NEW') return 'Marked not applied';
  return 'Marked ' + stage.toLowerCase();
}

/** "Did you apply?" under a job, after Apply opened the posting of a job not applied to yet. */
function applyConfirm(j, card) {
  const box = el('div', { class: 'confirm hidden' }, 'Did you apply?',
    el('button', { class: 'btn small primary', text: 'Yes, mark applied',
      onclick: () => changeJob(j, { status: 'APPLIED' }, card, stageMessage('APPLIED')) }),
    el('button', { class: 'btn small ghost', text: 'Not yet', onclick: () => box.classList.add('hidden') }));
  return box;
}

/** Apply opens the official posting; for a job not applied to yet it then asks whether you did. */
function openToApply(j, confirm) {
  const href = safeHref(j.url);
  if (href) window.open(href, '_blank', 'noopener');
  if (j.status === 'NEW') confirm.classList.remove('hidden');
}

/** The notes of a job, hidden until "Notes" is pressed; a change is saved at once. */
function notesBox(j) {
  const notes = el('textarea', { class: 'notes hidden', name: 'notes', rows: '2', placeholder: 'Notes: referral, HR contact, interview date…' });
  notes.value = j.notes || '';
  notes.addEventListener('change', async () => {
    try { await api('/api/jobs/' + j.id, { method: 'PATCH', body: { notes: notes.value } }); toast('Notes saved'); }
    catch (err) { toast('Could not save the notes: ' + err.message); }
  });
  return notes;
}

// HR contacts of a job: parts/contacts.js builds the panel on the first click
function contactsButton(j, place) {
  const label = n => (n > 0 ? 'Contacts (' + n + ')' : 'Add contact');
  const b = el('button', { type: 'button', class: 'btn small ct-toggle' + (j.contacts > 0 ? ' has' : ''), text: label(j.contacts),
    title: 'HR / recruiter contacts for this job', 'aria-expanded': 'false' });
  let panel = null;
  b.addEventListener('click', () => {
    if (!window.JHContacts) return toast('Contacts are not loaded yet: reload the page');
    if (!panel) {
      panel = window.JHContacts.panel(j, n => { b.textContent = label(n); b.classList.toggle('has', n > 0); });
      place(panel);
    } else panel.classList.toggle('hidden');
    b.setAttribute('aria-expanded', String(!panel.classList.contains('hidden')));
  });
  return b;
}

/** Saves one change of the user's own state of a job (its stage, saved or hidden) and redraws its card. */
async function changeJob(j, change, card, doneMessage) {
  try {
    const updated = await api('/api/jobs/' + j.id, { method: 'PATCH', body: change });
    card.replaceWith(jobCard(updated));
    toast(doneMessage);
    document.dispatchEvent(new CustomEvent('jh:jobchanged', { detail: updated }));
    loadStatus();
  } catch (err) {
    card.replaceWith(jobCard(j));              // not saved (e.g. during "View as"): the card shows the saved state again
    toast('Could not update: ' + err.message);
  }
}

/** A job seeker opens the job's own page; the admin (no job pages: he does not apply) opens the posting itself. */
function titleLink(j) {
  if (isAdmin()) return link(j.url, j.title);
  return el('a', { href: '/jobs/' + encodeURIComponent(j.id), text: j.title });
}
