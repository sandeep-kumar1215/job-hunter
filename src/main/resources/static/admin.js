// The sections of the admin's pages (admin only): Overview (/admin), Users (sign-up requests, paused accounts, invite
// links, role, Lock / Unlock, temporary password, "View as"; /admin/users), Settings (who can create an account,
// refresh schedule, backlog numbers, closed jobs, contact details for the footer; /admin/settings), the Search backlog
// (searches that found few jobs; /admin/search), HR directory approvals (/admin/hr-approvals) and Companies
// (companies-admin.js; /admin/companies). Each page names its section: <div id="adminMount" data-section="users">.
// Uses ui.js, api.js, frame.js (pollSoon), pager.js (JHPager), parts/contacts.js (JHContacts, on the approvals page)
// and account.js (JHAccount). The server answers 403 to anybody else on /api/admin/** anyway.
// Safety (as in app.js): text only through textContent; no inline handlers or styles.
(() => {
  'use strict';
  const mount = document.getElementById('adminMount');
  if (typeof el !== 'function' || !window.JHPager || !mount) return;

  const USERS_PAGE_SIZE = 25;
  const BACKLOG_PAGE_SIZE = 25;
  const APPROVALS_PAGE_SIZE = 20;
  const TURNED_OFF = '-';                     // the refresh schedule "-" means: no scheduled refresh
  // The server's limits for the backlog numbers (AdminSettings): a few backlog searches per refresh are plenty, and
  // the light backlog search between two refreshes runs every 15 to 240 minutes with 1 to 10 searches each time
  const MAX_BACKLOG_PER_REFRESH = 10;
  const MAX_BACKLOG_MIN_RESULTS = 100;
  const MIN_BACKLOG_EVERY_MINUTES = 15;
  const MAX_BACKLOG_EVERY_MINUTES = 240;
  const MIN_BACKLOG_PER_RUN = 1;
  const MAX_BACKLOG_PER_RUN = 10;
  // The server's limits for the three closed-job numbers (AdminSettings); "Never delete" is sent as 0 days
  const MIN_MISSING_READS = 1;
  const MAX_MISSING_READS = 10;
  const MIN_CLOSED_JOB_DAYS = 7;
  const MAX_CLOSED_JOB_DAYS = 365;
  const NEVER_DELETE = 0;
  // Spring cron: second minute hour day-of-month month day-of-week. Minute 15 like the default in application.yml.
  const CRON_PRESETS = [
    { label: 'Every 4 hours', cron: '0 15 */4 * * *' },
    { label: 'Every 5 hours', cron: '0 15 */5 * * *' },
    { label: 'Every 6 hours', cron: '0 15 */6 * * *' },
    { label: 'Twice a day', cron: '0 15 8,20 * * *' },
    { label: 'Off', cron: TURNED_OFF },
  ];
  const BACKLOG_STATUSES = [['', 'All'], ['WAITING', 'Waiting'], ['FETCHED', 'Fetched'], ['FAILED', 'Failed'], ['IGNORED', 'Ignored']];
  // Who may create an account (security/protection/SignUpMode), one plain sentence each. APPROVAL is the default.
  const SIGN_UP_MODES = [
    { mode: 'APPROVAL', label: 'Admin approval (default)',
      text: 'Anybody can ask for an account, and it waits on the Users page until you approve it.' },
    { mode: 'OPEN_WITH_EMAIL', label: 'Open with e-mail check',
      text: 'Anybody can sign up after proving the e-mail address; until e-mail sending is set up, this works like admin approval.' },
    { mode: 'INVITE_ONLY', label: 'Invite only',
      text: 'Only people with a one-time invite link from you (Users page, Invites) can create an account.' },
    { mode: 'CLOSED', label: 'Closed',
      text: 'Nobody can create an account, not even with an invite; existing accounts sign in as usual.' },
  ];
  // The account states in the Users table (security/AccountStatus), plus PAUSED: active, but paused for a while
  // after too many wrong passwords (security/protection/LoginThrottle)
  const ACCOUNT_STATES = { PENDING: 'Pending', ACTIVE: 'Active', DISABLED: 'Disabled', PAUSED: 'Paused' };
  const INVITE_STATES = { OPEN: 'Open', USED: 'Used', REVOKED: 'Revoked', EXPIRED: 'Expired' };
  const INVITE_NOTE_MAX = 200;                 // the server keeps at most 200 characters (Invite.note)
  const INVITE_VALID_DAYS = 7;                 // InviteService.VALID_FOR

  const nameOf = user => user.displayName || user.username;
  const plural = (n, word) => (n ?? 0) + ' ' + word + (n === 1 ? '' : 's');
  /** "Wed 23 Dec, 16:15" in the browser's language. */
  const when = iso => new Date(iso).toLocaleString(undefined, { weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });
  /** The one row of an empty table, e.g. "Nobody is waiting". */
  const emptyRow = (columns, text) => el('tr', {}, el('td', { colspan: String(columns), class: 'ad-empty', text }));
  /** A table head with these column titles. */
  const headRow = titles => el('thead', {}, el('tr', {}, ...titles.map(title => el('th', { text: title }))));

  /** "in 25 min", "in 3 h", "in 2 d": how long until a time in the future. */
  function fromNow(iso) {
    const minutes = Math.round((new Date(iso).getTime() - Date.now()) / 60000);
    if (minutes < 1) return 'now';
    if (minutes < 90) return 'in ' + minutes + ' min';
    if (minutes < 36 * 60) return 'in ' + Math.round(minutes / 60) + ' h';
    return 'in ' + Math.round(minutes / (24 * 60)) + ' d';
  }

  // ================================================================ Overview
  /** One number of the Overview. With href, the card is a link to the page where you act on it. */
  function statCard(label, value, detail, href, warn) {
    const parts = [el('span', { class: 'ad-card-label', text: label }), el('b', { text: String(value ?? 0) }),
      detail ? el('span', { class: 'ad-card-detail', text: detail }) : null];
    const cls = 'ad-card' + (warn ? ' warn' : '');
    if (!href) return el('div', { class: cls }, ...parts);
    return el('a', { class: cls + ' link', href }, ...parts);
  }

  function buildOverview() {
    const cards = el('div', { class: 'ad-cards' });
    const pane = el('div', { class: 'ad-pane' }, cards);
    let req = 0;

    async function load() {
      const my = ++req;                        // a newer request wins
      try {
        // The sign-up requests come from their own list: when it fails, the other cards still show
        const [overview, requests] = await Promise.all([api('/api/admin/overview'),
          api('/api/admin/users/pending').catch(() => null)]);
        if (my !== req) return;
        cards.replaceChildren(
          statCard('Users', overview.users, plural(overview.visitors, 'visitor'), '/admin/users'),
          ...signUpRequestsCard(requests),
          statCard('Jobs', overview.jobs, (overview.jobsToday ?? 0) + ' new today', '/admin/jobs'),
          statCard('Companies read', overview.companiesRead, overview.companyCoverage ? overview.companyCoverage.summary
            : 'careers feeds read by Job Hunter', '/admin/companies'),
          statCard('Sources with errors', overview.sourcesWithErrors, overview.sourcesWithErrors ? 'see All sources' : 'all fine',
            '/admin/sources#all-sources', overview.sourcesWithErrors > 0),
          statCard('Search backlog', overview.backlogWaiting, 'searches waiting to be fetched', '/admin/search?status=WAITING',
            overview.backlogWaiting > 0),
          statCard('HR directory', overview.contactsSuggested, 'suggestions waiting for you', '/admin/hr-approvals',
            overview.contactsSuggested > 0),
          statCard('Last refresh', overview.lastRefresh ? ago(overview.lastRefresh) : 'never',
            overview.lastRefresh ? when(overview.lastRefresh) : 'no refresh has finished yet'),
          statCard('Next refresh', overview.nextRefresh ? fromNow(overview.nextRefresh) : 'off',
            overview.nextRefresh ? when(overview.nextRefresh) : 'the scheduled refresh is off', '/admin/settings'));
      } catch (err) { if (my === req) toast('Could not load the overview: ' + err.message); }
    }
    return { pane, load };
  }

  /** The card "Sign-up requests" (a list: none when it could not be loaded). It opens the list on the Users page. */
  function signUpRequestsCard(requests) {
    if (!Array.isArray(requests)) return [];
    const waiting = requests.length;
    return [statCard('Sign-up requests', waiting, waiting ? 'waiting for your approval' : 'nobody is waiting',
      '/admin/users#sign-up-requests', waiting > 0)];
  }

  // ================================================================ Users
  /**
   * The Users page, top to bottom: the sign-up requests (Waiting for approval), the accounts paused after wrong
   * passwords, the invite links, and every account (role, status with Lock / Unlock, "View as", Reset password).
   * One load() reads the first two lists and the table together, so after any change all three agree.
   */
  function buildUsers() {
    const requests = el('tbody');              // Waiting for approval
    const requestsTitle = el('h2', { text: 'Waiting for approval' });
    const paused = el('tbody');                // Paused after wrong passwords
    const tbody = el('tbody');                 // All accounts
    const table = el('table', { class: 'grid ad-table' },
      headRow(['User', 'E-mail', 'Role', 'Account', 'Joined', 'Last login', '']), tbody);
    const wrap = el('div', { class: 'table-wrap panel' }, table);
    const pager = JHPager.create({ size: USERS_PAGE_SIZE, noun: 'users', onPage: () => load(), scrollTo: wrap });
    const invites = buildInvites();
    const pane = el('div', { class: 'ad-pane' },
      el('p', { class: 'muted ad-intro', text: 'Who may use Job Hunter. Approve or reject sign-up requests, unlock accounts that were '
        + 'paused after wrong passwords, and send invite links. In the list of all accounts, Lock signs a user out at once; the '
        + 'account cannot sign in until you unlock it, and its data is kept. "View as" shows a user\'s Jobs, Applications, '
        + 'Contacts and Company lists as that user sees them (read only). "Reset password" gives a user who forgot the password '
        + 'a temporary one, which you pass on; the user then chooses a new one.' }),
      listPanel('sign-up-requests', requestsTitle, 'People who asked for an account. Approve: they can sign in at once. '
        + 'Reject: the account stays, disabled, and cannot sign in.', ['Name', 'E-mail', 'Requested', ''], requests),
      listPanel('paused-accounts', el('h2', { text: 'Paused after wrong passwords' }), 'After several wrong passwords in a row an '
        + 'account is paused for a while, which stops password guessing. Unlock ends the pause now.',
        ['Name', 'E-mail', 'Paused until', ''], paused),
      invites.panel,
      el('h2', { class: 'ad-h2', text: 'All accounts' }),
      wrap, pager.element);
    let req = 0;

    async function load() {
      const my = ++req;                        // a newer request wins
      try {
        const [usersPage, waiting, pausedAccounts] = await Promise.all([
          api('/api/admin/users?page=' + pager.page + '&size=' + pager.size),
          api('/api/admin/users/pending'), api('/api/admin/users/paused')]);
        if (my !== req) return;
        showRequests(waiting || []);
        showPaused(pausedAccounts || []);
        const pausedUntil = new Map((pausedAccounts || []).map(account => [account.id, account.pausedUntil]));
        tbody.replaceChildren(...(usersPage.items || []).map(user => userRow(user, pausedUntil.get(user.id), load)));
        pager.show(usersPage);
      } catch (err) { if (my === req) toast('Could not load the users: ' + err.message); }
    }

    function showRequests(accounts) {
      requestsTitle.textContent = 'Waiting for approval' + (accounts.length ? ' (' + accounts.length + ')' : '');
      requests.replaceChildren(...accounts.map(account => requestRow(account, load)));
      if (!accounts.length) requests.append(emptyRow(4, 'Nobody is waiting. New sign-up requests show up here.'));
    }

    function showPaused(accounts) {
      paused.replaceChildren(...accounts.map(account => pausedRow(account, load)));
      if (!accounts.length) paused.append(emptyRow(4, 'No account is paused right now.'));
    }
    return { pane, load: () => { load(); invites.load(); } };
  }

  /** A card with a title, one sentence and a small table: the sign-up requests and the paused accounts. */
  function listPanel(id, title, intro, columns, tbody) {
    return el('section', { class: 'panel stack ad-block', id },
      title,
      el('p', { class: 'muted', text: intro }),
      el('div', { class: 'table-wrap' }, el('table', { class: 'grid ad-table' }, headRow(columns), tbody)));
  }

  /** Name and user name, the first cell of every account row. */
  function accountCell(account, extra) {
    return el('td', { class: 'ad-user' }, el('b', { text: nameOf(account) }), el('div', { class: 'ad-sub', text: account.username + (extra || '') }));
  }

  /** A sign-up request: who asked and when, with Approve and Reject. */
  function requestRow(account, reload) {
    return el('tr', {},
      accountCell(account),
      el('td', { class: 'ad-email', text: account.email || '—' }),
      el('td', { class: 'nowrap' }, when(account.createdAt), el('div', { class: 'ad-sub', text: ago(account.createdAt) })),
      el('td', { class: 'ad-acts' }, ...decisionButtons(account, reload)));
  }

  /** An account paused after too many wrong passwords: until when, with Unlock (ends the pause at once). */
  function pausedRow(account, reload) {
    const isLocked = account.status === 'DISABLED';    // locked by an admin as well: Unlock would let it in again
    return el('tr', {},
      accountCell(account),
      el('td', { class: 'ad-email', text: account.email || '—' }),
      el('td', { class: 'nowrap' }, when(account.pausedUntil),
        isLocked ? el('div', { class: 'ad-sub', text: 'also locked by an admin' }) : null),
      el('td', { class: 'ad-acts' }, el('button', { type: 'button', class: 'btn small', text: 'Unlock',
        title: 'End the pause: ' + nameOf(account) + ' can sign in again now', onclick: () => unlock(account, reload, isLocked) })));
  }

  /** One account of the table: role, status (Pending, Active, Disabled or Paused) and what the admin can do. */
  function userRow(user, pausedUntil, reload) {
    const isMe = !!state.me && state.me.id === user.id;
    const role = el('select', { name: 'role', 'aria-label': 'Role of ' + nameOf(user), disabled: isMe,
      title: isMe ? 'You cannot change your own role: another admin can' : null },
      el('option', { value: 'VISITOR', text: 'Visitor' }), el('option', { value: 'ADMIN', text: 'Admin' }));
    role.value = user.role;
    role.addEventListener('change', () => changeRole(user, role.value, reload, () => { role.value = user.role; }));

    const viewAs = isMe ? el('span', { class: 'muted', text: 'you' })
      : el('a', { class: 'btn small', text: 'View as', href: '/admin/view-as/' + encodeURIComponent(user.id) + '/jobs',
        title: 'See ' + nameOf(user) + '\'s jobs, applications, contacts and company lists (read only)' });
    // Your own password is changed in My account (account menu), which asks for the current one
    const resetBtn = isMe ? null
      : el('button', { type: 'button', class: 'btn small ghost', text: 'Reset password', title: 'Give ' + nameOf(user) + ' a temporary password',
        onclick: () => resetPassword(user, reload) });
    const accountState = user.status === 'ACTIVE' && pausedUntil ? 'PAUSED' : user.status || (user.enabled ? 'ACTIVE' : 'DISABLED');
    return el('tr', { class: user.enabled ? null : 'ad-off' },
      accountCell(user, user.google ? ' · Google' : ''),
      el('td', { class: 'ad-email', text: user.email || '—' }),
      el('td', {}, role),
      el('td', {}, el('span', { class: 'pill ad-acct ' + accountState, text: ACCOUNT_STATES[accountState] || cap(accountState) }),
        pausedUntil ? el('div', { class: 'ad-sub', text: 'paused until ' + when(pausedUntil) }) : null,
        user.mustChangePassword ? el('div', { class: 'ad-sub', text: 'password reset: waits for a new one' }) : null),
      el('td', { class: 'nowrap', text: day(user.createdAt) }),
      el('td', { class: 'nowrap', text: user.lastLoginAt ? ago(user.lastLoginAt) : 'never' }),
      el('td', { class: 'ad-acts' }, ...accessButtons(user, pausedUntil, isMe, reload), viewAs, resetBtn));
  }

  /** Approve / Reject a sign-up request, Lock an active account, Unlock a disabled or paused one. */
  function accessButtons(user, pausedUntil, isMe, reload) {
    if (user.status === 'PENDING') return decisionButtons(user, reload);
    const buttons = [];
    if (user.status === 'DISABLED' || pausedUntil) {
      buttons.push(el('button', { type: 'button', class: 'btn small', text: 'Unlock',
        title: nameOf(user) + ' can sign in again', onclick: () => unlock(user, reload, false) }));
    }
    // The server refuses to lock your own account: you would lock yourself out
    if (user.status === 'ACTIVE' && !isMe) {
      buttons.push(el('button', { type: 'button', class: 'btn small ghost danger', text: 'Lock',
        title: 'Sign ' + nameOf(user) + ' out at once: no sign-in until you unlock', onclick: () => lock(user, reload) }));
    }
    return buttons;
  }

  function decisionButtons(account, reload) {
    return [
      el('button', { type: 'button', class: 'btn small primary', text: 'Approve', title: nameOf(account) + ' can sign in at once',
        onclick: () => accountAction(account, 'approve', 'approved, can sign in now', reload) }),
      el('button', { type: 'button', class: 'btn small ghost danger', text: 'Reject', onclick: () => reject(account, reload) })];
  }

  async function reject(account, reload) {
    const name = nameOf(account);
    if (!confirm('Reject the sign-up request of ' + name + '?\n\n' + name + ' cannot sign in. The account stays in the list '
      + 'as "Disabled": Unlock lets it in later if you change your mind.')) return;
    accountAction(account, 'reject', 'sign-up request rejected', reload);
  }

  async function lock(user, reload) {
    const name = nameOf(user);
    if (!confirm('Lock the account of ' + name + '?\n\n' + name + ' is signed out at once and cannot sign in until you '
      + 'unlock the account. The data is kept.')) return;
    accountAction(user, 'lock', 'locked: signed out, cannot sign in', reload);
  }

  /** Unlock: the account may sign in again, and a pause after wrong passwords ends. isLocked: ask first. */
  async function unlock(account, reload, isLocked) {
    if (isLocked && !confirm(nameOf(account) + '\'s account is locked. Unlock it, so that it can sign in again?')) return;
    accountAction(account, 'unlock', 'unlocked, can sign in again', reload);
  }

  /** POST /api/admin/users/{id}/approve, reject, lock or unlock. The server's refusal is shown as it is. */
  async function accountAction(account, action, doneText, reload) {
    try {
      await api('/api/admin/users/' + account.id + '/' + action, { method: 'POST' });
      toast(nameOf(account) + ': ' + doneText);
      reload();
    } catch (err) { toast('Could not ' + action + ' ' + nameOf(account) + ': ' + err.message); }
  }

  /** Saves a role change; the server refuses what would leave no enabled admin (its message is shown). */
  async function changeRole(user, role, reload, undo) {
    try {
      await api('/api/admin/users/' + user.id, { method: 'PATCH', body: { role } });
      toast(nameOf(user) + ': ' + (role === 'ADMIN' ? 'now an admin' : 'now a visitor'));
      reload();
    } catch (err) { undo(); toast('Could not change ' + nameOf(user) + ': ' + err.message); }
  }

  /**
   * Reset password: the server makes a strong temporary password and keeps only its hash, so this is the only time
   * it can be shown (account.js's window). The user is signed out everywhere and must choose his own at his next login.
   */
  async function resetPassword(user, reload) {
    const name = nameOf(user);
    if (!confirm('Reset the password of ' + name + '?\n\n' + name + ' is signed out everywhere, logs in with a temporary '
      + 'password that you pass on, and then chooses a new one.')) return;
    try {
      const reset = await api('/api/admin/users/' + user.id + '/reset-password', { method: 'POST' });
      if (window.JHAccount) window.JHAccount.showTemporaryPassword(name, reset.temporaryPassword);
      else prompt('Temporary password for ' + name + ' (copy it now, it is shown only once):', reset.temporaryPassword);
      reload();
    } catch (err) { toast('Could not reset the password of ' + name + ': ' + err.message); }
  }

  // ---------------------------------------------------------------- Invites (on the Users page)
  /** Invite links: create one (shown once, to copy and send), see every invite, and revoke an open one. */
  function buildInvites() {
    const note = el('input', { name: 'inviteNote', maxlength: String(INVITE_NOTE_MAX), autocomplete: 'off',
      placeholder: 'e.g. for Priya (college friend)' });
    const create = el('button', { type: 'submit', class: 'btn primary', text: 'Create invite' });
    const form = el('form', { class: 'ad-invite-form', autocomplete: 'off' },
      el('label', {}, 'Note (only you see it)', note), create);
    const tbody = el('tbody');
    const panel = el('section', { class: 'panel stack ad-block', id: 'invites' },
      el('h2', { text: 'Invites' }),
      el('p', { class: 'muted', text: 'A one-time link for one person: it lets that person create an account, active at once, '
        + 'within ' + INVITE_VALID_DAYS + ' days. Invites work in every sign-up mode except "Closed" (Settings).' }),
      form,
      el('div', { class: 'table-wrap' }, el('table', { class: 'grid ad-table' }, headRow(['Note', 'Created', 'Expires', 'State', '']), tbody)));

    form.addEventListener('submit', async event => {
      event.preventDefault();
      create.disabled = true;
      try {
        const created = await api('/api/admin/invites', { method: 'POST', body: { note: note.value.trim() } });
        note.value = '';
        showInviteLink(location.origin + created.link);
        load();
      } catch (err) { toast('Could not create the invite: ' + err.message); }
      finally { create.disabled = false; }
    });

    let req = 0;
    async function load() {
      const my = ++req;
      try {
        const list = (await api('/api/admin/invites')) || [];
        if (my !== req) return;
        tbody.replaceChildren(...list.map(invite => inviteRow(invite, load)));
        if (!list.length) tbody.append(emptyRow(5, 'No invites yet.'));
      } catch (err) { if (my === req) toast('Could not load the invites: ' + err.message); }
    }
    return { panel, load };
  }

  /** One invite: the note, when it was made and expires, its state (and who used it), and Revoke while it is open. */
  function inviteRow(invite, reload) {
    const isOpen = invite.state === 'OPEN';
    const usedBy = invite.state === 'USED' && invite.usedBy
      ? el('div', { class: 'ad-sub', text: 'by ' + invite.usedBy + ', ' + ago(invite.usedAt) }) : null;
    const revoke = isOpen ? el('button', { type: 'button', class: 'btn small ghost danger', text: 'Revoke',
      title: 'The link stops working at once', onclick: () => revokeInvite(invite, reload) }) : null;
    return el('tr', { class: isOpen ? null : 'ad-off' },
      el('td', { class: 'ad-note', text: invite.note || '—' }),
      el('td', { class: 'nowrap', text: day(invite.createdAt) }),
      el('td', { class: 'nowrap', title: when(invite.expiresAt), text: isOpen ? fromNow(invite.expiresAt) : day(invite.expiresAt) }),
      el('td', {}, el('span', { class: 'pill ad-inv ' + invite.state, text: INVITE_STATES[invite.state] || cap(invite.state) }), usedBy),
      el('td', { class: 'ad-acts' }, revoke));
  }

  async function revokeInvite(invite, reload) {
    if (!confirm('Revoke this invite' + (invite.note ? ' (' + invite.note + ')' : '') + '?\n\nIts link stops working at once.')) return;
    try {
      await api('/api/admin/invites/' + invite.id + '/revoke', { method: 'POST' });
      toast('Invite revoked: its link no longer works');
      reload();
    } catch (err) { toast('Could not revoke the invite: ' + err.message); }
  }

  /**
   * The new invite link, shown only now: the server keeps just a scrambled copy (a hash) of its secret, so nobody can
   * show it again. Closing the window removes the link from the page.
   */
  function showInviteLink(link) {
    const copied = el('span', { class: 'ac-copied', role: 'status' });
    const copyButton = el('button', { type: 'button', class: 'btn', text: 'Copy' });
    const doneButton = el('button', { type: 'button', class: 'btn primary', text: 'Done' });
    const dialog = el('dialog', { class: 'ac-dialog', 'aria-labelledby': 'adInviteTitle' },
      el('h2', { id: 'adInviteTitle', text: 'Invite link' }),
      el('p', { text: 'Send this link to the person yourself, e.g. by e-mail or chat. It works once, within '
        + INVITE_VALID_DAYS + ' days.' }),
      el('div', { class: 'ac-secret-row' }, el('code', { class: 'ac-secret ad-invite-link', text: link }), copyButton, copied),
      el('p', { class: 'ad-warn', text: 'This link cannot be shown again: copy it now. Lost it? Revoke this invite and create a new one.' }),
      el('div', { class: 'ac-dialog-actions' }, doneButton));
    copyButton.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(link);
        copied.textContent = 'Copied';
      } catch {
        copied.textContent = 'Select the link and press Ctrl+C';
      }
    });
    doneButton.addEventListener('click', () => dialog.close());
    dialog.addEventListener('close', () => dialog.remove());
    document.body.append(dialog);
    dialog.showModal();
  }

  // ================================================================ Settings
  /** Who can create an account: the four sign-up modes as radio choices, with their own Save. */
  function buildSignUpMode() {
    const radios = SIGN_UP_MODES.map(choice => el('input', { type: 'radio', name: 'signUpMode', value: choice.mode }));
    const choices = SIGN_UP_MODES.map((choice, i) => el('label', { class: 'ad-choice' }, radios[i],
      el('span', {}, el('b', { text: choice.label }), el('span', { class: 'ad-sub', text: choice.text }))));
    const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
    const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save' });
    const form = el('form', { class: 'ad-settings ad-signup', autocomplete: 'off' },
      el('div', { class: 'panel stack' },
        el('h2', { id: 'adSignUpTitle', text: 'Who can create an account' }),
        el('p', { class: 'muted', text: 'Applies to the next sign-up at once. Accounts that exist already are not changed.' }),
        el('div', { class: 'ad-choices', role: 'radiogroup', 'aria-labelledby': 'adSignUpTitle' }, ...choices),
        el('div', { class: 'ad-save-row' }, save, unsaved)));
    let savedMode = '';
    const chosenMode = () => (radios.find(radio => radio.checked) || { value: '' }).value;
    const labelOf = mode => (SIGN_UP_MODES.find(choice => choice.mode === mode) || { label: mode }).label;

    function fill(mode) {
      savedMode = mode || '';
      for (const radio of radios) radio.checked = radio.value === savedMode;
      unsaved.classList.add('hidden');
    }
    for (const radio of radios) radio.addEventListener('change', () => unsaved.classList.toggle('hidden', chosenMode() === savedMode));

    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (!chosenMode()) return toast('Pick who can create an account');
      save.disabled = true;
      try {
        const saved = await api('/api/admin/settings/sign-up-mode', { method: 'PUT', body: { signUpMode: chosenMode() } });
        fill(saved.signUpMode);
        toast('Saved · who can create an account: ' + labelOf(saved.signUpMode));
      } catch (err) { toast('Not saved: ' + err.message); }
      finally { save.disabled = false; }
    });
    return { form, fill };
  }

  /**
   * Closed jobs (AdminSettings, used by ClosedJobService after the refreshes and by the nightly clean-up): when a job
   * counts as closed, and when a closed job that nobody keeps is deleted. Its own form and Save, like the sign-up
   * mode (PUT /api/admin/settings/closed-jobs); the server checks the numbers again.
   */
  function buildClosedJobs() {
    const numberBox = (name, min, max, hintId) => el('input', { type: 'number', name, min: String(min), max: String(max),
      step: '1', required: true, 'aria-describedby': hintId });
    const reads = numberBox('closeAfterMissingReads', MIN_MISSING_READS, MAX_MISSING_READS, 'adClosedReadsHint');
    const notSeenDays = numberBox('closeNotSeenDays', MIN_CLOSED_JOB_DAYS, MAX_CLOSED_JOB_DAYS, 'adClosedDaysHint');
    const deleteDays = numberBox('deleteClosedAfterDays', MIN_CLOSED_JOB_DAYS, MAX_CLOSED_JOB_DAYS, 'adClosedDeleteHint');
    const neverDelete = el('input', { type: 'checkbox', name: 'neverDelete' });
    const oneReadWarning = el('p', { class: 'hint ad-closed-warn hidden', role: 'status', text: 'With 1, the first read that '
      + 'misses a job closes it, even when the company\'s board left it out only for a moment. 2 or more is safer.' });
    const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
    const saveError = el('p', { class: 'hint err hidden', role: 'alert' });
    const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save closed-job settings' });
    const form = el('form', { class: 'ad-settings ad-closed', autocomplete: 'off', novalidate: true },
      el('div', { class: 'panel stack' },
        el('h2', { text: 'Closed jobs' }),
        el('p', { class: 'muted', text: 'When Job Hunter counts a job as closed, and how long it keeps closed jobs. A closed job leaves '
          + 'every job list at once. A read that looks broken (empty, failed, or missing most of a big board) never closes '
          + 'anything. A change counts from the next refresh and the next nightly clean-up.' }),
        el('label', {}, 'Missed reads before a job is closed (' + MIN_MISSING_READS + '–' + MAX_MISSING_READS + ')', reads),
        el('p', { class: 'hint', id: 'adClosedReadsHint', text: 'Company boards that list all their jobs at once (Greenhouse, Lever, '
          + 'Ashby…) prove that a job is gone: a job missing from this many successful reads in a row is closed, and until '
          + 'then it shows "May be closed".' }),
        oneReadWarning,
        el('label', {}, 'Days unseen before a job is closed (' + MIN_CLOSED_JOB_DAYS + '–' + MAX_CLOSED_JOB_DAYS + ')', notSeenDays),
        el('p', { class: 'hint', id: 'adClosedDaysHint', text: 'Every other source (job sites, alert e-mails, Telegram…) can only show '
          + 'that a job is still there, so a job that no source has listed for this many days is closed.' }),
        el('div', { class: 'ad-closed-delete' },
          el('label', {}, 'Days before a closed job is deleted (' + MIN_CLOSED_JOB_DAYS + '–' + MAX_CLOSED_JOB_DAYS + ')', deleteDays),
          el('label', { class: 'check' }, neverDelete, 'Never delete')),
        el('p', { class: 'hint', id: 'adClosedDeleteHint', text: 'The nightly clean-up deletes a closed job this many days after it '
          + 'closed, with everyone\'s scores for it; with "Never delete", closed jobs stay in the database.' }),
        el('p', { class: 'ad-closed-rule', text: 'Jobs someone saved or applied for are never deleted; they stay with a Closed badge. '
          + 'The same holds for jobs with notes, an application timeline entry or an HR contact.' }),
        saveError,
        el('div', { class: 'ad-save-row' }, save, unsaved)));
    let saved = {};

    /** The three numbers as typed (strings); "Never delete" ticked is 0 days. */
    function chosen() {
      return { closeAfterMissingReads: reads.value.trim(), closeNotSeenDays: notSeenDays.value.trim(),
        deleteClosedAfterDays: neverDelete.checked ? String(NEVER_DELETE) : deleteDays.value.trim() };
    }

    function update() {
      deleteDays.disabled = neverDelete.checked;
      oneReadWarning.classList.toggle('hidden', Number(reads.value) !== 1);
      const typed = chosen();
      unsaved.classList.toggle('hidden', Object.keys(typed).every(key => typed[key] === String(saved[key] ?? '')));
    }

    function fill(settings) {
      saved = { closeAfterMissingReads: settings.closeAfterMissingReads, closeNotSeenDays: settings.closeNotSeenDays,
        deleteClosedAfterDays: settings.deleteClosedAfterDays };
      reads.value = settings.closeAfterMissingReads ?? '';
      notSeenDays.value = settings.closeNotSeenDays ?? '';
      neverDelete.checked = settings.deleteClosedAfterDays === NEVER_DELETE;
      if (!neverDelete.checked) deleteDays.value = settings.deleteClosedAfterDays ?? '';
      saveError.classList.add('hidden');
      update();
    }

    for (const box of [reads, notSeenDays, deleteDays]) box.addEventListener('input', update);
    neverDelete.addEventListener('change', () => {
      update();
      if (!neverDelete.checked) deleteDays.focus();
    });

    /** "closed after 2 missed reads or 30 days unseen; deleted 30 days after closing" */
    function summary(settings) {
      const deleting = settings.deleteClosedAfterDays === NEVER_DELETE ? 'never deleted'
        : 'deleted ' + plural(settings.deleteClosedAfterDays, 'day') + ' after closing';
      return 'closed after ' + plural(settings.closeAfterMissingReads, 'missed read') + ' or '
        + plural(settings.closeNotSeenDays, 'day') + ' unseen; ' + deleting;
    }

    function showError(message) {
      saveError.textContent = message;
      saveError.classList.remove('hidden');
    }

    form.addEventListener('submit', async event => {
      event.preventDefault();
      const typed = chosen();
      if (Object.values(typed).some(value => value === '')) return showError('Fill in all three numbers, or tick "Never delete"');
      if (Object.values(typed).some(value => !Number.isInteger(Number(value)))) return showError('Whole numbers only, e.g. 2 or 30');
      save.disabled = true;
      try {
        const answer = await api('/api/admin/settings/closed-jobs', { method: 'PUT', body: {
          closeAfterMissingReads: Number(typed.closeAfterMissingReads), closeNotSeenDays: Number(typed.closeNotSeenDays),
          deleteClosedAfterDays: Number(typed.deleteClosedAfterDays) } });
        fill(answer);
        toast('Closed-job settings saved · ' + summary(answer));
      } catch (err) { showError('Not saved: ' + err.message); }      // names the number and its limits
      finally { save.disabled = false; }
    });
    return { form, fill };
  }

  function buildSettings() {
    const cron = el('input', { name: 'refreshCron', autocomplete: 'off', spellcheck: 'false', maxlength: '100', class: 'ad-cron',
      placeholder: '0 15 */4 * * *', 'aria-describedby': 'adCronHelp' });
    const presets = CRON_PRESETS.map(p => el('button', { type: 'button', class: 'pick', 'data-cron': p.cron, 'aria-pressed': 'false', text: p.label }));
    const cronText = el('b', { class: 'ad-cron-text' });
    const nextRuns = el('ul', { class: 'ad-runs' });
    const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
    const saveError = el('p', { class: 'hint err hidden', role: 'alert' });   // what the server refused, e.g. a wrong schedule
    const perRefresh = el('input', { type: 'number', name: 'backlogPerRefresh', min: '0', max: String(MAX_BACKLOG_PER_REFRESH), required: true });
    const minResults = el('input', { type: 'number', name: 'backlogMinResults', min: '1', max: String(MAX_BACKLOG_MIN_RESULTS), required: true });
    const everyMinutes = el('input', { type: 'number', name: 'backlogEveryMinutes', min: String(MIN_BACKLOG_EVERY_MINUTES), max: String(MAX_BACKLOG_EVERY_MINUTES), required: true });
    const perRun = el('input', { type: 'number', name: 'backlogPerRun', min: String(MIN_BACKLOG_PER_RUN), max: String(MAX_BACKLOG_PER_RUN), required: true });
    const nextBacklogSearch = el('b', { class: 'ad-cron-text' });
    const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save settings' });

    const form = el('form', { class: 'ad-settings', autocomplete: 'off', novalidate: true },
      el('div', { class: 'panel stack' },
        el('h2', { text: 'Refresh schedule' }),
        el('p', { class: 'muted', text: 'When Job Hunter reads every source by itself. A change applies at once, without a restart.' }),
        el('div', { class: 'pick-chips ad-presets' }, ...presets),
        el('label', {}, 'Schedule (cron)', cron),
        el('p', { class: 'hint', id: 'adCronHelp', text: 'Six fields: second minute hour day month weekday, e.g. 0 15 */4 * * * '
          + '= every 4 hours at minute 15 (0:15, 4:15, 8:15…). At most once an hour, to be polite to the job sites. '
          + 'A dash (-) turns the scheduled refresh off; "Refresh all" still works.' }),
        el('div', { class: 'ad-schedule' }, el('span', { class: 'muted', text: 'Now: ' }), cronText, unsaved),
        el('div', { class: 'ad-schedule' }, el('span', { class: 'muted', text: 'Next runs:' }), nextRuns)),
      el('div', { class: 'panel stack' },
        el('h2', { text: 'Search backlog' }),
        el('p', { class: 'muted', text: 'Searches on the Jobs page that found only a few jobs are kept in the backlog. A light backlog '
          + 'search between two refreshes, and every scheduled refresh, then search every source for the most wanted ones.' }),
        el('div', { class: 'row2' },
          el('label', {}, 'Backlog searches per refresh (0–' + MAX_BACKLOG_PER_REFRESH + ')', perRefresh),
          el('label', {}, 'Backlog threshold, jobs found (1–' + MAX_BACKLOG_MIN_RESULTS + ')', minResults)),
        el('p', { class: 'hint', text: 'A search that finds fewer jobs than the threshold goes into the backlog. 0 searches per refresh: '
          + 'the scheduled refreshes leave the backlog alone ("Fetch now" still works).' }),
        el('div', { class: 'row2' },
          el('label', {}, 'Backlog search every N minutes (' + MIN_BACKLOG_EVERY_MINUTES + '–' + MAX_BACKLOG_EVERY_MINUTES + ')', everyMinutes),
          el('label', {}, 'Backlog searches per run (' + MIN_BACKLOG_PER_RUN + '–' + MAX_BACKLOG_PER_RUN + ')', perRun)),
        el('p', { class: 'hint', text: 'Between two refreshes, the light backlog search looks for the next few backlog searches on every '
          + 'source, so a search people made is fetched within the hour. It runs while the scheduled refresh is on, never during another run.' }),
        el('div', { class: 'ad-schedule' }, el('span', { class: 'muted', text: 'Next backlog search: ' }), nextBacklogSearch)),
      saveError,
      el('div', {}, save));
    const signUp = buildSignUpMode();          // its own form and Save: a different setting, a different request
    const contact = buildSiteContact();        // the same: the contact details have their own form and Save
    const closedJobs = buildClosedJobs();      // the same: its own form and Save, filled from the settings below
    const pane = el('div', { class: 'ad-pane' }, signUp.form, form, closedJobs.form, contact.form);

    function markPreset() {
      const value = cron.value.trim();
      for (const button of presets) button.setAttribute('aria-pressed', String(button.dataset.cron === value));
    }

    function fill(settings) {
      cron.value = settings.refreshCron || '';
      cron.dataset.saved = cron.value;
      cronText.textContent = settings.refreshCronText || (settings.refreshCron === TURNED_OFF ? 'off' : settings.refreshCron || '');
      const runs = settings.nextRuns || [];
      nextRuns.replaceChildren(...(runs.length ? runs.map(time => el('li', { text: when(time) }))
        : [el('li', { class: 'muted', text: 'none (scheduled refresh off)' })]));
      perRefresh.value = settings.backlogPerRefresh ?? '';
      minResults.value = settings.backlogMinResults ?? '';
      everyMinutes.value = settings.backlogEveryMinutes ?? '';
      perRun.value = settings.backlogPerRun ?? '';
      nextBacklogSearch.textContent = settings.nextBacklogSearch ? when(settings.nextBacklogSearch) : 'none (scheduled refresh off)';
      saveError.classList.add('hidden');
      unsaved.classList.add('hidden');
      markPreset();
    }

    for (const button of presets) {
      button.addEventListener('click', () => { cron.value = button.dataset.cron; cron.dispatchEvent(new Event('input')); cron.focus(); });
    }
    cron.addEventListener('input', () => {
      markPreset();
      unsaved.classList.toggle('hidden', cron.value.trim() === cron.dataset.saved);
    });

    form.addEventListener('submit', async event => {
      event.preventDefault();
      if (!cron.value.trim()) return showError('Type a schedule, pick one above, or "-" for off');
      // An emptied box would be sent as 0, and 0 searches per refresh quietly turns the backlog off: ask instead
      if ([perRefresh, minResults, everyMinutes, perRun].some(box => box.value === '')) return showError('Fill in all four backlog numbers');
      save.disabled = true;
      try {
        const saved = await api('/api/admin/settings', { method: 'PUT', body: {
          refreshCron: cron.value.trim(), backlogPerRefresh: Number(perRefresh.value), backlogMinResults: Number(minResults.value),
          backlogEveryMinutes: Number(everyMinutes.value), backlogPerRun: Number(perRun.value) } });
        fill(saved);
        toast('Settings saved · refresh: ' + (saved.refreshCronText || saved.refreshCron));
      } catch (err) { showError('Not saved: ' + err.message); }      // shown right above the button
      finally { save.disabled = false; }
    });

    function showError(message) {
      saveError.textContent = message;
      saveError.classList.remove('hidden');
    }

    let req = 0;
    async function load() {
      const my = ++req;
      contact.load();
      try {
        const settings = await api('/api/admin/settings');
        if (my !== req) return;
        fill(settings);
        signUp.fill(settings.signUpMode);
        closedJobs.fill(settings);
      } catch (err) { if (my === req) toast('Could not load the settings: ' + err.message); }
    }
    return { pane, load };
  }

  /**
   * Contact details: how job seekers reach the admin (admin/SiteContactService). Shown in the footer of every page,
   * on the sign-in pages and on /contact; an empty box is not shown anywhere. The server sends the boxes with their
   * labels, hints, examples and limits (GET /api/admin/site-contact) and checks every value again when it is saved.
   */
  function buildSiteContact() {
    const boxes = new Map();                    // field key -> its input
    const grid = el('div', { class: 'ad-contact-grid' });
    const unsaved = el('span', { class: 'ad-unsaved hidden', text: 'Not saved yet' });
    const saveError = el('p', { class: 'hint err hidden', role: 'alert' });
    const save = el('button', { type: 'submit', class: 'btn primary', text: 'Save contact details' });
    const form = el('form', { class: 'ad-settings ad-contact', autocomplete: 'off', novalidate: true },
      el('div', { class: 'panel stack' },
        el('h2', { text: 'Contact details' }),
        el('p', { class: 'muted', text: 'How job seekers can reach you: shown in the footer of every page (the sign-in pages too) '
          + 'and on the Contact page. Leave a box empty to hide it. Links must start with https:// and point to the right '
          + 'website, e.g. a LinkedIn link to linkedin.com.' }),
        grid, saveError,
        el('div', { class: 'ad-save-row' }, save, unsaved,
          el('a', { href: '/contact', target: '_blank', rel: 'noopener noreferrer', text: 'Open the Contact page' }))));
    let saved = {};

    /** The boxes, made once from the server's description of the fields. */
    function buildBoxes(fields) {
      if (boxes.size) return;
      for (const field of fields) {
        const hintId = 'adContactHint-' + field.key;
        const box = el('input', { name: field.key, type: field.inputType, maxlength: String(field.maxLength),
          placeholder: field.example, autocomplete: 'off', spellcheck: 'false', 'aria-describedby': hintId });
        box.addEventListener('input', markUnsaved);
        boxes.set(field.key, box);
        grid.append(el('div', { class: 'ad-contact-field' }, el('label', {}, field.label, box),
          el('span', { class: 'ad-sub', id: hintId, text: field.hint + ' Example: ' + field.example })));
      }
    }

    function fill(answer) {
      buildBoxes(answer.fields || []);
      saved = answer.contact || {};
      for (const [key, box] of boxes) box.value = saved[key] || '';
      saveError.classList.add('hidden');
      unsaved.classList.add('hidden');
    }

    function markUnsaved() {
      const changed = [...boxes].some(([key, box]) => box.value.trim() !== (saved[key] || ''));
      unsaved.classList.toggle('hidden', !changed);
    }

    /** "linkedin.com/in/priya" is sent as "https://linkedin.com/in/priya"; a typed http:// stays, and the server refuses it. */
    function withHttps(box) {
      const value = box.value.trim();
      if (box.type !== 'url' || !value || /^[a-z][a-z0-9+.-]*:/i.test(value)) return value;
      return 'https://' + value;
    }

    form.addEventListener('submit', async event => {
      event.preventDefault();
      const body = {};
      for (const [key, box] of boxes) body[key] = withHttps(box);
      save.disabled = true;
      try {
        fill(await api('/api/admin/site-contact', { method: 'PUT', body }));
        toast('Contact details saved · every page shows them now');
      } catch (err) {
        saveError.textContent = 'Not saved: ' + err.message;           // names the box and what to type instead
        saveError.classList.remove('hidden');
      } finally { save.disabled = false; }
    });

    let req = 0;
    async function load() {
      const my = ++req;
      try {
        const answer = await api('/api/admin/site-contact');
        if (my === req) fill(answer);
      } catch (err) { if (my === req) toast('Could not load the contact details: ' + err.message); }
    }
    return { form, load };
  }

  // ================================================================ Search backlog
  function buildBacklog() {
    let status = '';                           // '' = every status
    const seg = el('div', { class: 'seg', role: 'group', 'aria-label': 'Backlog status' },
      ...BACKLOG_STATUSES.map(([value, label]) => el('button', { type: 'button', 'data-status': value, class: value === status ? 'on' : null, text: label })));
    const tbody = el('tbody');
    const table = el('table', { class: 'grid ad-table' },
      el('thead', {}, el('tr', {}, ...['Search', 'Searches', 'Users', 'Last results', 'Last searched', 'Last fetched', 'Status', '']
        .map(h => el('th', { text: h })))),
      tbody);
    const wrap = el('div', { class: 'table-wrap panel' }, table);
    const pager = JHPager.create({ size: BACKLOG_PAGE_SIZE, noun: 'searches', onPage: () => load(), scrollTo: wrap });
    const pane = el('div', { class: 'ad-pane' },
      el('p', { class: 'muted ad-intro', text: 'What users searched for on the Jobs page and found few jobs for, most searched first. '
        + '"Fetch now" searches every source for it right away (like Find jobs); "Ignore" keeps it out of the scheduled refreshes. '
        + 'A search for which every source failed 3 times in a row is "Failed", with the reason; "Retry" puts it back in the queue.' }),
      el('div', { class: 'filters' }, seg), wrap, pager.element);
    let req = 0;

    async function load() {
      const my = ++req;
      const params = new URLSearchParams({ page: String(pager.page), size: String(pager.size) });
      if (status) params.set('status', status);
      try {
        const backlogPage = await api('/api/admin/search-backlog?' + params);
        if (my !== req) return;
        const items = backlogPage.items || [];
        tbody.replaceChildren(...items.map(search => backlogRow(search, load)));
        if (!items.length) tbody.append(el('tr', {}, el('td', { colspan: '8', class: 'ad-empty', text: status
          ? 'No ' + status.toLowerCase() + ' searches.' : 'No backlog yet: searches that find fewer jobs than the setting show up here.' })));
        pager.show(backlogPage);
      } catch (err) { if (my === req) toast('Could not load the search backlog: ' + err.message); }
    }

    function setStatus(value) {
      status = value;
      for (const button of $$('button', seg)) button.classList.toggle('on', button.dataset.status === value);
      pager.reset();                           // a new filter starts on the first page
    }
    for (const button of $$('button', seg)) button.addEventListener('click', () => { setStatus(button.dataset.status); load(); });
    return { pane, load, setStatus };
  }

  /**
   * One row of the backlog: a search (query, counts, status) with Fetch now and Ignore / Restore. A FAILED search
   * shows why every source failed and gets Retry instead (back to the waiting list, with fresh attempts).
   */
  function backlogRow(search, reload) {
    const fetchBtn = el('button', { type: 'button', class: 'btn small', text: 'Fetch now', title: 'Search every source for "' + search.query + '" now' });
    fetchBtn.addEventListener('click', () => fetchNow(search, fetchBtn));
    const ignored = search.status === 'IGNORED';
    const toggle = search.status === 'FAILED'
      ? el('button', { type: 'button', class: 'btn small', text: 'Retry', title: 'Back to the waiting list: the next refreshes try it again',
        onclick: () => setBacklogStatus(search, 'WAITING', reload) })
      : el('button', { type: 'button', class: 'btn small ghost' + (ignored ? '' : ' danger'), text: ignored ? 'Restore' : 'Ignore',
        title: ignored ? 'Back to the waiting list' : 'Never fetch it in the scheduled refreshes',
        onclick: () => setBacklogStatus(search, ignored ? 'WAITING' : 'IGNORED', reload) });
    return el('tr', { class: ignored ? 'ad-off' : null },
      el('td', {}, el('b', { class: 'ad-query', text: search.query })),
      el('td', { class: 'ad-num', text: String(search.searches ?? 0) }),
      el('td', { class: 'ad-num', text: String(search.users ?? 0) }),
      el('td', { class: 'ad-num', text: String(search.lastResults ?? 0) }),
      el('td', { class: 'nowrap', text: search.lastSearchedAt ? ago(search.lastSearchedAt) : '—' }),
      el('td', { class: 'nowrap', text: search.lastFetchedAt ? ago(search.lastFetchedAt) : 'never' }),
      el('td', {}, el('span', { class: 'pill ad-st ' + search.status, text: cap(search.status) }), failureNote(search)),
      el('td', { class: 'ad-acts' }, fetchBtn, toggle));
  }

  /** Why the latest explores failed, e.g. "2 failed attempts: remotive failed (HTTP 503)"; nothing after a success. */
  function failureNote(search) {
    if (!search.failedAttempts) return null;
    return el('div', { class: 'ad-sub', text: plural(search.failedAttempts, 'failed attempt') + (search.lastError ? ': ' + search.lastError : '') });
  }

  async function fetchNow(search, button) {
    button.disabled = true;
    try {
      const answer = await api('/api/admin/search-backlog/' + search.id + '/fetch', { method: 'POST' });
      if (answer && answer.started === false) return toast('Another refresh is running: try again in a moment');
      toast('Searching every source for "' + search.query + '"… the backlog updates when it finishes');
      pollSoon();                              // the sidebar shows the search while it runs
    } catch (err) { toast('Could not start the search: ' + err.message); }
    finally { button.disabled = false; }
  }

  async function setBacklogStatus(search, status, reload) {
    try {
      await api('/api/admin/search-backlog/' + search.id, { method: 'PATCH', body: { status } });
      toast('"' + search.query + '": ' + (status === 'IGNORED' ? 'ignored' : 'waiting again'));
      reload();
    } catch (err) { toast('Could not save: ' + err.message); }
  }

  // ================================================================ HR directory approvals
  function buildApprovals() {
    const summary = el('p', { class: 'ct-summary' });
    const list = el('div', { class: 'cards ct-list' });
    const pager = JHPager.create({ size: APPROVALS_PAGE_SIZE, noun: 'suggestions', onPage: () => load(), scrollTo: list });
    const pane = el('div', { class: 'ad-pane' },
      el('p', { class: 'muted ad-intro', text: 'Contacts that users suggested for the HR directory. Approve: everyone sees the name, role, company, '
        + 'e-mail, phone and LinkedIn link (never notes or follow-ups). Reject: it stays private to the user who added it.' }),
      summary, list, pager.element);
    let req = 0;

    async function load() {
      const my = ++req;
      try {
        const suggestionsPage = await api('/api/admin/contacts/suggested?page=' + pager.page + '&size=' + pager.size);
        if (my !== req) return;
        const items = suggestionsPage.items || [];
        const total = Number(suggestionsPage.total) || 0;
        summary.replaceChildren(el('b', { text: String(total) }), total === 1 ? ' suggestion waits' : ' suggestions wait', ' for your decision');
        list.replaceChildren(...items.map(suggestion => JHContacts.suggestionCard(suggestion, load)));
        if (!items.length) list.append(empty('Nothing to approve', 'When a user presses "Suggest for HR directory" on a contact, it shows up here.'));
        pager.show(suggestionsPage);
      } catch (err) { if (my === req) toast('Could not load the suggestions: ' + err.message); }
    }
    return { pane, load };
  }

  // ================================================================ the section of this page
  const builders = {
    overview: buildOverview, users: buildUsers, settings: buildSettings, backlog: buildBacklog, approvals: buildApprovals,
    // Companies: workbook import, the search for job systems, the workbook's HR contacts (companies-admin.js)
    companies: () => (window.JHCompaniesAdmin ? window.JHCompaniesAdmin.build() : null),
  };
  const sectionName = mount.dataset.section;
  const section = builders[sectionName] ? builders[sectionName]() : null;
  if (!section) return;
  mount.replaceWith(section.pane);
  // /admin/users#sign-up-requests (a card of the Overview): the part was built just now, so scroll to it now
  const target = location.hash ? document.getElementById(location.hash.slice(1)) : null;
  if (target) target.scrollIntoView();
  // /admin/search?status=WAITING (a card of the Overview): the backlog opens on that list
  const startStatus = new URLSearchParams(location.search).get('status');
  if (section.setStatus && BACKLOG_STATUSES.some(([value]) => value === startStatus)) section.setStatus(startStatus);
  section.load();

  // A refresh or "Fetch now" just finished: the overview and the backlog have new numbers
  let wasRunning = false;
  document.addEventListener('jh:status', event => {
    const running = !!(event.detail && event.detail.running);
    if (wasRunning && !running && (sectionName === 'overview' || sectionName === 'backlog')) section.load();
    wasRunning = running;
  });
})();
