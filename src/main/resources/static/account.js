// Job Hunter: the account menu (top right) and the My account page.
// - Menu: the name button opens My account, Job preferences (visitors), Admin (the admin), Setup & help and Log out.
//   Keyboard: Enter, Space or an arrow key opens it; the arrow keys, Home and End move through it; Escape closes it
//   and puts the focus back on the button; Tab leaves it. A click outside closes it too.
// - My account: the user's own name, e-mail and password (GET / PUT /api/account, POST /api/account/password).
// - JHAccount.showTemporaryPassword(): the one-time window of Admin -> Users -> Reset password (admin.js).
// Self-contained on purpose (its own small helpers): the menu is part of the shared page header of every page
// (templates/layout.html), and its items follow plain page addresses (/account, /profile, /admin, /help).
// The /account page (templates/account/account.html) has a place for My account: <div id="accountMount">.
// Safety (as in app.js): text only through textContent, no inline handlers or styles (strict CSP).
(() => {
  'use strict';
  const menuButton = document.getElementById('userMenuButton');
  if (!menuButton) return;

  const popup = document.getElementById('userPop');
  const menu = document.getElementById('userMenuList');
  const logoutItem = document.getElementById('logoutBtn');
  // The server's rule and its message (security/protection/PasswordPolicy: MIN_LENGTH, TOO_SHORT)
  const MIN_PASSWORD_LENGTH = 12;
  const TOO_SHORT = 'Use at least ' + MIN_PASSWORD_LENGTH + ' characters. A few words work well, for example "monsoon tea at five".';
  // Where each menu item leads: a view of the one-page dashboard, or the page address of the multi-page design
  const DESTINATIONS = {
    account: { view: 'account', page: '/account' },
    security: { view: 'account', page: '/account/security' },
    preferences: { view: 'skills', page: '/profile' },
    admin: { view: 'admin', page: '/admin' },
    help: { view: 'help', page: '/help' },
  };
  const onDashboard = () => typeof showView === 'function';

  // ================================================================ small helpers
  /** A new element: props are class, text or any attribute; kids are elements or texts. */
  function make(tag, props = {}, ...kids) {
    const element = document.createElement(tag);
    for (const [name, value] of Object.entries(props)) {
      if (value == null || value === false) continue;
      if (name === 'class') element.className = value;
      else if (name === 'text') element.textContent = value;
      else element.setAttribute(name, value === true ? '' : value);
    }
    for (const kid of kids) if (kid != null) element.append(kid);
    return element;
  }

  /** Spring Security's CSRF token from the XSRF-TOKEN cookie; every change sends it back in a header. */
  function csrfToken() {
    const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/);
    return match ? decodeURIComponent(match[1]) : '';
  }

  /** Calls the account API with JSON. Returns the answer, or throws an Error with the server's own message. */
  async function send(path, method = 'GET', body) {
    const headers = {};
    if (method !== 'GET') {
      if (!csrfToken()) await fetch('/api/me');          // no cookie yet: any answer from the server sets it
      headers['X-XSRF-TOKEN'] = csrfToken();
      headers['Content-Type'] = 'application/json';
    }
    const response = await fetch(path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    if (response.status === 401) {
      location.href = '/login';
      throw new Error('Please log in again');
    }
    let data = null;
    try { data = await response.json(); } catch { data = null; }
    if (!response.ok) throw new Error((data && data.error) || 'Something went wrong (HTTP ' + response.status + ')');
    return data;
  }

  // ================================================================ the menu
  const isOpen = () => !popup.classList.contains('hidden');

  /** The items this user can see: Admin is hidden for visitors, Job preferences for the admin (app.css). */
  function visibleItems() {
    return [...menu.querySelectorAll('[role="menuitem"]')].filter(item => item.getClientRects().length > 0);
  }

  function openMenu(focusLastItem) {
    popup.classList.remove('hidden');
    menuButton.setAttribute('aria-expanded', 'true');
    const items = visibleItems();
    if (items.length) items[focusLastItem ? items.length - 1 : 0].focus();
  }

  function closeMenu(focusTheButton) {
    if (!isOpen()) return;
    popup.classList.add('hidden');
    menuButton.setAttribute('aria-expanded', 'false');
    if (focusTheButton) menuButton.focus();
  }

  /** The item an arrow key, Home or End moves to (round and round), or -1 for any other key. */
  function targetIndex(key, current, count) {
    if (key === 'ArrowDown') return (current + 1) % count;
    if (key === 'ArrowUp') return (current - 1 + count) % count;
    if (key === 'Home') return 0;
    if (key === 'End') return count - 1;
    return -1;
  }

  /** Keys inside the open menu. Tab leaves it as usual, and closes it. */
  function onMenuKey(event) {
    if (event.key === 'Tab') {
      closeMenu(false);
      return;
    }
    const items = visibleItems();
    if (!items.length) return;
    const target = targetIndex(event.key, items.indexOf(document.activeElement), items.length);
    if (target < 0) return;
    event.preventDefault();
    items[target].focus();
  }

  menuButton.addEventListener('click', () => (isOpen() ? closeMenu(false) : openMenu(false)));
  menuButton.addEventListener('keydown', event => {
    if (event.key !== 'ArrowDown' && event.key !== 'ArrowUp') return;
    event.preventDefault();
    openMenu(event.key === 'ArrowUp');
  });
  menu.addEventListener('keydown', onMenuKey);
  document.addEventListener('keydown', event => {
    if (event.key === 'Escape' && isOpen()) closeMenu(true);
  });
  document.addEventListener('click', event => {
    if (isOpen() && !document.getElementById('userMenu').contains(event.target)) closeMenu(false);
  });
  for (const item of menu.querySelectorAll('[data-account-action]')) {
    item.addEventListener('click', () => {
      closeMenu(false);
      openDestination(item.dataset.accountAction);
    });
  }
  // On the dashboard app.js logs out on this item; on a page without app.js this file does it
  logoutItem.addEventListener('click', () => closeMenu(false));
  if (!onDashboard()) logoutItem.addEventListener('click', logOut);

  /**
   * "Last sign-in: 24 Dec 2026, 22:54 on Chrome on Windows", once after each sign-in: the server answers show=true
   * only for the first page of a new session (security/sessions/DevicesController). A stranger's sign-in stands out.
   */
  async function showLastSignIn() {
    try {
      const response = await fetch('/api/account/last-sign-in');
      if (!response.ok) return;
      const last = await response.json();
      if (!last.show || typeof toast !== 'function') return;
      const when = new Date(last.time).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });
      toast('Last sign-in: ' + when + ' on ' + (last.device || 'an unknown device')
        + '. Not you? Open Account & security.');
    } catch {
      // only a courtesy: the page works without it
    }
  }
  if (!onDashboard()) showLastSignIn();

  /** Opens what a menu item names (DESTINATIONS). */
  function openDestination(name) {
    const destination = DESTINATIONS[name];
    if (!destination) return;
    if (!onDashboard()) {
      location.href = destination.page;
    } else if (name === 'account') {
      openAccount();
    } else if (name === 'admin' && window.JHAdmin) {
      window.JHAdmin.open('overview');                  // admin.js: the Admin tab with its first section
      focusHeading(document.getElementById('view-admin'));
    } else {
      showView(destination.view);
      if (name === 'preferences') showPreferencesCard();
      else focusHeading(document.getElementById('view-' + destination.view));
    }
  }

  /** Job preferences: the "What jobs do you want?" card at the top of the Skills tab (preferences.js). */
  function showPreferencesCard() {
    const card = document.getElementById('prefsCard');
    if (!card) return;
    card.scrollIntoView({ block: 'nearest' });
    focusHeading(card);
  }

  /** Moves the keyboard focus to the first heading of what just opened, so a screen reader starts there. */
  function focusHeading(container) {
    const heading = container && container.querySelector('h1, h2');
    if (!heading) return;
    heading.tabIndex = -1;
    heading.focus({ preventScroll: true });
  }

  /** Spring Security logs out on POST /logout (with the CSRF header) and sends the browser on to /login?logout. */
  async function logOut() {
    try {
      if (!csrfToken()) await fetch('/api/me');
      const response = await fetch('/logout', { method: 'POST', headers: { 'X-XSRF-TOKEN': csrfToken() } });
      location.href = response.redirected ? response.url : '/login';
    } catch {
      location.href = '/login';
    }
  }

  // ================================================================ My account
  const fields = {
    username: make('dd'), role: make('dd'), google: make('dd'), password: make('dd'),
    displayName: make('input', { name: 'displayName', maxlength: '80', autocomplete: 'name' }),
    email: make('input', { type: 'email', name: 'email', maxlength: '200', autocomplete: 'email', inputmode: 'email' }),
    loginName: make('input', { type: 'text', name: 'username', autocomplete: 'username', class: 'hidden', readonly: true }),
    currentPassword: make('input', { type: 'password', name: 'currentPassword', maxlength: '72', autocomplete: 'current-password' }),
    newPassword: make('input', { type: 'password', name: 'newPassword', required: true, minlength: String(MIN_PASSWORD_LENGTH),
      maxlength: '72', autocomplete: 'new-password' }),
    confirm: make('input', { type: 'password', name: 'confirm', required: true, minlength: String(MIN_PASSWORD_LENGTH),
      maxlength: '72', autocomplete: 'new-password' }),
  };
  const currentField = make('label', {}, 'Current password', fields.currentPassword);
  const passwordTitle = make('h2', { text: 'Password' });
  const detailsStatus = make('p', { class: 'ac-status', role: 'status' });
  const passwordStatus = make('p', { class: 'ac-status', role: 'status' });

  const detailsForm = make('form', { class: 'panel stack', id: 'accountDetailsForm' },
    make('h2', { text: 'Your details' }),
    make('dl', { class: 'ac-facts' },
      make('dt', { text: 'Username' }), fields.username,
      make('dt', { text: 'Role' }), fields.role,
      make('dt', { text: 'Google sign-in' }), fields.google,
      make('dt', { text: 'Password' }), fields.password),
    make('label', {}, 'Display name', fields.displayName),
    make('label', {}, 'E-mail (optional)', fields.email),
    make('p', { class: 'hint', text: 'You can sign in with this e-mail instead of your username. "Continue with Google" '
      + 'never uses an e-mail typed here: it only opens this account once Google is linked to it.' }),
    detailsStatus,
    make('div', {}, make('button', { type: 'submit', class: 'btn primary', text: 'Save details' })));

  const passwordForm = make('form', { class: 'panel stack', id: 'accountPasswordForm' },
    passwordTitle, fields.loginName, currentField,
    make('label', {}, 'New password (at least ' + MIN_PASSWORD_LENGTH + ' characters: a few words work well)', fields.newPassword),
    make('label', {}, 'Repeat the new password', fields.confirm),
    make('p', { class: 'hint', text: 'After a change, your other devices and browsers are signed out, and "Keep me '
      + 'signed in" stops working there. This browser stays signed in.' }),
    passwordStatus,
    make('div', {}, make('button', { type: 'submit', class: 'btn primary', text: 'Change password' })));

  const accountView = make('section', { class: 'view', id: 'view-account' },
    make('div', { class: 'view-head' }, make('div', {},
      make('h1', { text: 'My account' }),
      make('p', { class: 'muted', text: 'Your name, e-mail and password. Only you can change them.' }))),
    make('p', { class: 'hint ac-own-note', text: '"View as" is on: this page still shows and changes your own account, '
      + 'not the account of the user you are viewing.' }),
    make('div', { class: 'grid2' }, detailsForm, passwordForm));
  const accountMount = document.getElementById('accountMount');
  if (accountMount) {
    accountView.classList.add('active');
    accountMount.replaceWith(accountView);
  } else if (onDashboard()) {
    (document.querySelector('main') || document.body).append(accountView);
  }

  /** Opens My account and loads the account fresh (another tab may have changed it). */
  async function openAccount() {
    if (onDashboard()) showView('account');
    focusHeading(accountView);
    showStatus(detailsStatus, '');
    showStatus(passwordStatus, '');
    try {
      fillAccount(await send('/api/account'));
    } catch (error) {
      showStatus(detailsStatus, 'Could not load your account: ' + error.message, true);
    }
  }

  /** Puts the answer of GET / PUT /api/account into the page. */
  function fillAccount(account) {
    fields.username.textContent = account.username;
    fields.role.textContent = account.role === 'ADMIN' ? 'Admin' : 'Visitor';
    fields.google.textContent = account.googleLinked ? 'Linked: "Continue with Google" opens this account' : 'Not linked';
    fields.password.textContent = account.hasPassword ? 'Set' : 'Not set yet: you sign in with Google';
    fields.displayName.value = account.displayName || '';
    fields.email.value = account.email || '';
    fields.loginName.value = account.username;          // tells the browser's password manager which account this is
    // An account made through "Continue with Google" has no password yet: it sets its first one, nothing to confirm
    passwordTitle.textContent = account.hasPassword ? 'Password' : 'Set a password';
    currentField.classList.toggle('hidden', !account.hasPassword);
    fields.currentPassword.required = account.hasPassword;
  }

  function showStatus(line, message, isError = false) {
    line.textContent = message;
    line.classList.toggle('err', isError);
    line.setAttribute('role', isError ? 'alert' : 'status');
  }

  detailsForm.addEventListener('submit', async event => {
    event.preventDefault();
    const button = detailsForm.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
      const saved = await send('/api/account', 'PUT', { displayName: fields.displayName.value, email: fields.email.value });
      fillAccount(saved);
      showNewNameInHeader(saved);
      showStatus(detailsStatus, 'Saved.');
    } catch (error) {
      showStatus(detailsStatus, 'Not saved: ' + error.message, true);
    } finally {
      button.disabled = false;
    }
  });

  passwordForm.addEventListener('submit', async event => {
    event.preventDefault();
    if (Array.from(fields.newPassword.value).length < MIN_PASSWORD_LENGTH) {
      showStatus(passwordStatus, TOO_SHORT, true);
      return;
    }
    if (fields.newPassword.value !== fields.confirm.value) {
      showStatus(passwordStatus, 'The two new passwords are not the same.', true);
      return;
    }
    const button = passwordForm.querySelector('button[type="submit"]');
    button.disabled = true;
    try {
      const saved = await send('/api/account/password', 'POST',
        { currentPassword: fields.currentPassword.value, newPassword: fields.newPassword.value });
      passwordForm.reset();
      fillAccount(saved);
      showStatus(passwordStatus, 'Password changed. Your other devices are signed out.');
    } catch (error) {
      showStatus(passwordStatus, 'Not changed: ' + error.message, true);
    } finally {
      button.disabled = false;
    }
  });

  /** The top-right name and the menu's account line show the saved name and e-mail at once. */
  function showNewNameInHeader(account) {
    const name = account.displayName || account.username;
    for (const id of ['userName', 'userFullName']) {
      const element = document.getElementById(id);
      if (element) element.textContent = name;
    }
    const login = document.getElementById('userLogin');
    if (login) login.textContent = account.email ? account.username + ' · ' + account.email : account.username;
  }

  // ================================================================ Admin -> Users -> Reset password
  /**
   * Shows a temporary password this one time, with a Copy button. The server keeps only a hash of it, so when the
   * window closes the password is gone from the page as well.
   */
  function showTemporaryPassword(name, password) {
    const copied = make('span', { class: 'ac-copied', role: 'status' });
    const copyButton = make('button', { type: 'button', class: 'btn', text: 'Copy' });
    const doneButton = make('button', { type: 'button', class: 'btn primary', text: 'Done' });
    const dialog = make('dialog', { class: 'ac-dialog', 'aria-labelledby': 'acDialogTitle' },
      make('h2', { id: 'acDialogTitle', text: 'Temporary password for ' + name }),
      make('p', { text: 'Give it to ' + name + ' yourself, in person or by phone. It is shown only now: '
        + 'Job Hunter keeps only a scrambled copy (a hash).' }),
      make('div', { class: 'ac-secret-row' }, make('code', { class: 'ac-secret', text: password }), copyButton, copied),
      make('p', { class: 'muted', text: name + ' is signed out everywhere. After logging in with this password, '
        + name + ' must choose a new one before doing anything else.' }),
      make('div', { class: 'ac-dialog-actions' }, doneButton));
    copyButton.addEventListener('click', async () => {
      try {
        await navigator.clipboard.writeText(password);
        copied.textContent = 'Copied';
      } catch {
        copied.textContent = 'Select the password and press Ctrl+C';
      }
    });
    doneButton.addEventListener('click', () => dialog.close());
    dialog.addEventListener('close', () => dialog.remove());
    document.body.append(dialog);
    dialog.showModal();
  }

  window.JHAccount = Object.freeze({ openAccount, showTemporaryPassword });
  if (accountMount) openAccount();                       // the /account page: load the account now
})();
