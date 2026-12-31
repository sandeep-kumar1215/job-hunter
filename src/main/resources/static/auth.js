// Job Hunter: the account pages (sign in, sign up, invite, waiting for approval, sign-up closed, first-start setup,
// change password). The Content-Security-Policy forbids inline scripts, so this file wires up the page named in
// <body data-page="...">. The server checks everything again: these checks only help people fill in the forms.
'use strict';

const $ = sel => document.querySelector(sel);

// ================================================================== small helpers

/** Spring Security keeps the CSRF token in the XSRF-TOKEN cookie; every change must send it back in a header. */
function csrfToken() {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/);
  return match ? decodeURIComponent(match[1]) : '';
}

/** Any GET makes the server set the XSRF-TOKEN cookie; this one also says which buttons to show and the sign-up mode. */
async function loadOptions() {
  try {
    const response = await fetch('/api/auth/options');
    return response.ok ? await response.json() : {};
  } catch {
    return {};
  }
}

function showNotice(text, kind = 'error') {
  const box = $('#notice');
  box.textContent = text;
  box.className = 'notice ' + kind;
  box.scrollIntoView({ block: 'nearest' });
}

function hideNotice() {
  $('#notice').className = 'notice hidden';
}

/** Sends a JSON body with the CSRF header; returns the answer, or throws an Error with the server's message. */
async function postJson(url, body) {
  if (!csrfToken()) await loadOptions();
  let response;
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-XSRF-TOKEN': csrfToken() },
      body: JSON.stringify(body),
    });
  } catch {
    throw new Error('Could not reach Job Hunter. Check your connection and try again.');
  }
  let data = null;
  try { data = await response.json(); } catch { data = null; }
  if (!response.ok) throw new Error((data && data.error) || 'Something went wrong (HTTP ' + response.status + '). Please try again.');
  return data;
}

/** The "working" state of a button: a spinner and a short text, and it cannot be pressed twice. */
function setBusy(button, busyText) {
  if (!button.dataset.text) button.dataset.text = button.textContent;
  button.disabled = true;
  button.classList.add('busy');
  button.textContent = busyText;
}

function setReady(button) {
  button.disabled = false;
  button.classList.remove('busy');
  if (button.dataset.text) button.textContent = button.dataset.text;
}

const sleep = milliseconds => new Promise(resolve => setTimeout(resolve, milliseconds));

// ================================================================== the bot puzzle (security/protection/PuzzleService)

/**
 * The server hands out a signed challenge; the browser tries the numbers 0, 1, 2, ... until the SHA-256 hash of
 * "challenge:number" starts with the asked number of zero bits (about 33,000 tries, around a second). The person
 * never notices: it runs while the person types. Hashes are made 500 at a time, which is much faster than one by one.
 */
const PUZZLE_BATCH = 500;

function leadingZeroBits(bytes) {
  let bits = 0;
  for (const value of bytes) {
    if (value === 0) { bits += 8; continue; }
    return bits + Math.clz32(value) - 24;   // clz32 counts in 32 bits; a byte has 8
  }
  return bits;
}

async function solvePuzzle(challenge, zeroBits) {
  const encoder = new TextEncoder();
  for (let start = 0; ; start += PUZZLE_BATCH) {
    const hashes = [];
    for (let number = start; number < start + PUZZLE_BATCH; number++) {
      hashes.push(crypto.subtle.digest('SHA-256', encoder.encode(challenge + ':' + number)));
    }
    const results = await Promise.all(hashes);
    for (let i = 0; i < results.length; i++) {
      if (leadingZeroBits(new Uint8Array(results[i])) >= zeroBits) return String(start + i);
    }
  }
}

/**
 * Fetches and solves a new puzzle. Resolves to { challenge, answer, fetchedAt }, or to null when the browser cannot
 * do it (no Web Crypto: the page is not opened over HTTPS or localhost). Never rejects.
 */
async function newSolvedPuzzle() {
  if (!window.crypto || !crypto.subtle) return null;
  try {
    const fetchedAt = Date.now();
    const response = await fetch('/api/auth/puzzle');
    if (!response.ok) return null;
    const puzzle = await response.json();
    const answer = await solvePuzzle(puzzle.challenge, puzzle.zeroBits);
    return { challenge: puzzle.challenge, answer, fetchedAt };
  } catch {
    return null;
  }
}

// ================================================================== password fields

/** "Show" / "Hide" buttons next to the password fields. */
function wireRevealButtons() {
  for (const button of document.querySelectorAll('.reveal')) {
    const input = document.getElementById(button.getAttribute('aria-controls'));
    button.addEventListener('click', () => {
      const showing = input.type === 'text';
      input.type = showing ? 'password' : 'text';
      button.textContent = showing ? 'Show' : 'Hide';
      button.setAttribute('aria-pressed', String(!showing));
      input.focus();
    });
  }
}

/** "Caps Lock is on" under a password field while Caps Lock is on (it explains many "wrong password" errors). */
function wireCapsLockWarnings() {
  for (const box of document.querySelectorAll('.password-box')) {
    const warning = box.parentElement.querySelector('.caps');
    if (!warning) continue;
    const input = box.querySelector('input');
    const update = event => {
      if (event.getModifierState) warning.classList.toggle('hidden', !event.getModifierState('CapsLock'));
    };
    input.addEventListener('keydown', update);
    input.addEventListener('keyup', update);
    input.addEventListener('blur', () => warning.classList.add('hidden'));
  }
}

// The same rules as the server's PasswordPolicy (security/protection), in short. The server also checks the full
// list of the 10,000 most common passwords; here only the most common words are known.
const MIN_PASSWORD_LENGTH = 12;
const MAX_PASSWORD_BYTES = 72;
const RUNS = ['012345678901234567890123456789', '987654321098765432109876543210', 'abcdefghijklmnopqrstuvwxyz',
  'zyxwvutsrqponmlkjihgfedcba', 'qwertyuiopasdfghjklzxcvbnm', '1qaz2wsx3edc4rfv5tgb6yhn7ujm8ik9ol0p', 'qazwsxedcrfvtgbyhnujmikolp'];
const COMMON_WORDS = ['password', 'passw0rd', 'qwerty', 'iloveyou', 'welcome', 'admin', 'letmein', 'monkey', 'dragon',
  'sunshine', 'princess', 'football', 'cricket', 'baseball', 'superman', 'batman', 'starwars', 'master', 'shadow',
  'computer', 'internet', 'whatever', 'trustno1', 'india', 'jobhunter', 'abc123', 'login', 'secret', 'freedom'];

function lengthOf(text) {
  return Array.from(text).length;   // counts characters, also outside the basic alphabet
}

function isRepeated(text) {
  if (new Set(text).size < 5) return true;
  for (let size = 1; size <= text.length / 2; size++) {
    if (text.length % size === 0 && text.slice(0, size).repeat(text.length / size) === text) return true;
  }
  return false;
}

/** Why this password cannot be used, in plain words; null when the server will accept it (unless it is on its list). */
function passwordProblem(password) {
  const missing = MIN_PASSWORD_LENGTH - lengthOf(password);
  if (missing > 0) return 'Use at least 12 characters (' + missing + ' more). A few words work well.';
  if (new TextEncoder().encode(password).length > MAX_PASSWORD_BYTES) return 'Too long: use at most 72 characters.';
  const lower = password.toLowerCase();
  if (isRepeated(lower)) return 'Too easy to guess: it repeats the same few characters.';
  if (RUNS.some(run => run.includes(lower))) return 'Too easy to guess: it is a simple run such as 123456 or qwerty.';
  const core = lower.replace(/^[^\p{L}]+|[^\p{L}]+$/gu, '');
  if (COMMON_WORDS.includes(core)) return 'Too common: add a few unusual words.';
  return null;
}

/** 1 weak ... 4 strong, with the reason, for the meter under the field. */
function strengthOf(password) {
  const problem = passwordProblem(password);
  if (problem) return { score: 1, text: problem };
  const words = password.trim().split(/\s+/).length;
  const kinds = [/[a-z]/, /[A-Z]/, /[0-9]/, /[^A-Za-z0-9]/].filter(kind => kind.test(password)).length;
  if (lengthOf(password) >= 16 || words >= 4) return { score: 4, text: 'Strong: long phrases like this are very hard to guess.' };
  if (kinds >= 2 || words >= 3) return { score: 3, text: 'Good. One more word would make it even stronger.' };
  return { score: 2, text: 'Fair: add another word or two to make it stronger.' };
}

function wireStrengthMeter(input) {
  const meter = document.querySelector('.meter[data-for="' + input.id + '"]');
  if (!meter) return;
  const text = meter.querySelector('.meter-text');
  const startText = text.textContent;
  input.addEventListener('input', () => {
    if (!input.value) {
      meter.dataset.strength = '0';
      text.textContent = startText;
      return;
    }
    const strength = strengthOf(input.value);
    meter.dataset.strength = String(strength.score);
    text.textContent = strength.text;
  });
}

/** The checks every "new password" form makes before sending; returns the problem or null. */
function newPasswordProblem(password, confirm) {
  const problem = passwordProblem(password);
  if (problem) return problem;
  if (password !== confirm) return 'The two passwords are not the same.';
  return null;
}

// ================================================================== the sign-in page

// After a failed login the server sends people back with ?error, plus a code for some reasons (LoginFailureHandler,
// SignInGuardFilter). Only these fixed texts are shown, never text from the address. A wrong user name and a wrong
// password get the same message on purpose: nobody can find out which accounts exist.
const LOGIN_MESSAGES = new Map([
  ['disabled', 'This account is disabled. Ask the admin to enable it again.'],
  // The same words whether the typed e-mail or user name has an account or not (LoginThrottle pauses both alike)
  ['paused', 'Too many sign-in attempts with this e-mail or user name. Please wait 15 minutes, then try again. '
    + 'Forgot the password? The admin can reset it.'],
  ['wait', 'Too many sign-in attempts from your network. Please wait 15 minutes, then try again.'],
  ['check', 'Please try again: your browser was still finishing its security check.'],
  ['google', 'Google sign-in did not work or was cancelled. Try again, or sign in with your e-mail and password.'],
  ['google-refused', 'This Google account cannot sign in here: its e-mail address belongs to an account that uses '
    + 'another Google account. Use that Google account or your e-mail and password, or ask the admin.'],
  ['google-closed', 'New accounts cannot be made with Google right now: sign-up is closed or needs an invite from the admin.'],
]);
const WRONG_LOGIN_MESSAGE = 'E-mail, user name or password is not correct. Check them and try again.';
/** How long the sign-in button waits for the puzzle before it sends the form without it. */
const PUZZLE_WAIT_MS = 8000;

/** The server sends people back here with ?error, ?logout or ?expired in the address. */
function showMessageFromAddress() {
  const params = new URLSearchParams(location.search);
  if (params.has('error')) showNotice(LOGIN_MESSAGES.get(params.get('error')) || WRONG_LOGIN_MESSAGE);
  else if (params.has('logout')) showNotice('You are signed out.', 'info');
  else if (params.has('expired')) showNotice('Your session has ended. Please sign in again.', 'info');
}

async function showGoogleButtonIfConfigured() {
  const options = await loadOptions();
  if (options.google) $('#googleBox').classList.remove('hidden');
}

/**
 * A normal form post, so the browser's password manager works. The puzzle is solved in the background as soon as
 * the page opens; the server asks for it only after 3 wrong passwords, but it is always sent along.
 */
function setUpLoginPage() {
  showMessageFromAddress();
  showGoogleButtonIfConfigured();
  wireRevealButtons();
  wireCapsLockWarnings();
  const form = $('#loginForm');
  const button = form.querySelector('button[type="submit"]');
  let puzzle = newSolvedPuzzle();
  let sending = false;
  // "Back" from the next page can show this page again as it was left: ready it again, with a fresh puzzle
  window.addEventListener('pageshow', event => {
    if (!event.persisted) return;
    sending = false;
    setReady(button);
    puzzle = newSolvedPuzzle();
  });

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (sending) return;                         // no double submit
    sending = true;
    setBusy(button, 'Signing in…');
    const solved = await Promise.race([puzzle, sleep(PUZZLE_WAIT_MS).then(() => null)]);
    if (solved) {
      $('#puzzle').value = solved.challenge;
      $('#puzzleAnswer').value = solved.answer;
    }
    $('#csrf').value = csrfToken();
    form.submit();                                // sends the form as it is (no second submit event)
  });
}

// ================================================================== sign-up and invite

/**
 * The sign-up form (also on the invite page): checks the fields, waits for the puzzle, sends them as JSON to
 * POST /api/register. The answer is PENDING (the request waits for the admin: the "waiting" page opens) or ACTIVE
 * (invited: signed in, the dashboard opens). After a refusal a new puzzle is solved, because the old one may be used up.
 */
function setUpSignUpForm(inviteSecret) {
  const form = $('#accountForm');
  const button = form.querySelector('button[type="submit"]');
  wireRevealButtons();
  wireCapsLockWarnings();
  wireStrengthMeter(form.elements.password);
  let puzzle = newSolvedPuzzle();
  let sending = false;

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (sending) return;
    const problem = signUpProblem(form);
    if (problem) {
      showNotice(problem);
      return;
    }
    sending = true;
    hideNotice();
    setBusy(button, 'Creating your account…');
    try {
      const answer = await sendSignUp(form, await puzzle, inviteSecret);
      location.href = answer.status === 'ACTIVE' ? '/' : '/pending?new';
    } catch (error) {
      showNotice(error.message);
      puzzle = newSolvedPuzzle();
      sending = false;
      setReady(button);
    }
  });
}

function signUpProblem(form) {
  const fields = form.elements;
  if (!fields.displayName.value.trim()) return 'Type your full name.';
  if (!fields.email.value.trim() || !fields.email.checkValidity()) return 'Type a valid e-mail address, for example priya@example.com.';
  const passwordProblemText = newPasswordProblem(fields.password.value, fields.confirm.value);
  if (passwordProblemText) return passwordProblemText;
  if (!fields.acceptedTerms.checked) return 'Please tick the box to accept the Terms and the Privacy notice.';
  return null;
}

/** The server refuses forms sent within 3 seconds of the puzzle (bots are that fast); people never are. */
const MIN_FORM_TIME_MS = 3500;

async function sendSignUp(form, solved, inviteSecret) {
  if (!solved) throw new Error('Your browser could not run the security check. Open Job Hunter over HTTPS or on localhost, then reload the page.');
  const waitMore = solved.fetchedAt + MIN_FORM_TIME_MS - Date.now();
  if (waitMore > 0) await sleep(waitMore);
  const fields = form.elements;
  return postJson('/api/register', {
    displayName: fields.displayName.value.trim(),
    email: fields.email.value.trim(),
    password: fields.password.value,
    acceptedTerms: fields.acceptedTerms.checked,
    website: fields.website.value,
    puzzle: solved.challenge,
    puzzleAnswer: solved.answer,
    invite: inviteSecret || null,
  });
}

/** Sign-up without an invite works only while the admin lets everybody ask (APPROVAL or OPEN_WITH_EMAIL). */
async function setUpRegisterPage() {
  setUpSignUpForm(null);   // at once: a form sent before the script took it over would put the password in the address
  const options = await loadOptions();
  if (options.signUpMode === 'CLOSED' || options.signUpMode === 'INVITE_ONLY') {
    location.replace('/signup-closed');
    return;
  }
  if (options.google) $('#googleBox').classList.remove('hidden');
}

/** The invite link is /invite#secret: the part after "#" never reaches the server's logs. */
async function setUpInvitePage() {
  const secret = decodeURIComponent(location.hash.slice(1));
  let check = { valid: false };
  if (secret) {
    try {
      check = await postJson('/api/auth/invite-check', { invite: secret });
    } catch (error) {
      showNotice(error.message);
    }
  }
  if (!check.valid) {
    $('#inviteProblem').classList.remove('hidden');
    $('#lead').textContent = 'This invite link cannot be used.';
    return;
  }
  const until = new Date(check.expiresAt).toLocaleDateString(undefined, { day: 'numeric', month: 'long' });
  $('#lead').textContent = 'The admin invited you: your account is ready as soon as you create it. The link works until ' + until + '.';
  $('#accountForm').classList.remove('hidden');
  setUpSignUpForm(secret);
}

// ================================================================== waiting for approval, sign-up closed

function setUpPendingPage() {
  if (new URLSearchParams(location.search).has('new')) {
    $('#title').textContent = 'Thank you! Your request was sent';
    $('#lead').textContent = 'The admin checks every new account. You can sign in with your e-mail and password as soon as it is approved.';
  }
}

async function setUpClosedPage() {
  const options = await loadOptions();
  if (options.signUpMode === 'INVITE_ONLY') {
    $('#title').textContent = 'Job Hunter is invite-only';
    $('#lead').textContent = 'New accounts need an invite link from the admin. Ask the person who told you about Job Hunter.';
  } else if (options.signUpMode && options.signUpMode !== 'CLOSED') {
    $('#title').textContent = 'Sign-up is open';
    $('#lead').textContent = 'You can ask for an account now.';
    $('#openSignUp').classList.remove('hidden');
  }
}

// ================================================================== first-start setup

function setUpSetupPage() {
  const form = $('#accountForm');
  const button = form.querySelector('button[type="submit"]');
  wireRevealButtons();
  wireCapsLockWarnings();
  wireStrengthMeter(form.elements.password);
  // An online server asks for its one-time setup code (security/SetupCode): only then the field shows
  loadOptions().then(options => {    // also sets the CSRF cookie
    if (options.setupCodeRequired) $('#setupCodeField').classList.remove('hidden');
  });
  let sending = false;

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (sending) return;
    const fields = form.elements;
    if (!fields.username.checkValidity()) {
      showNotice('Username must be 3-40 characters: letters, digits, dot (.), dash (-) or underscore (_).');
      return;
    }
    const problem = newPasswordProblem(fields.password.value, fields.confirm.value);
    if (problem) {
      showNotice(problem);
      return;
    }
    sending = true;
    setBusy(button, 'Creating the admin account…');
    try {
      await postJson('/api/setup', {
        username: fields.username.value.trim(), displayName: fields.displayName.value.trim(), password: fields.password.value,
        setupCode: fields.setupCode.value.trim() });
      location.href = '/';
    } catch (error) {
      showNotice(error.message);
      sending = false;
      setReady(button);
    }
  });
}

// ================================================================== change password

/**
 * Change-password page: the server sends a user here after the admin reset his password (PasswordChangeFilter);
 * it also works at any other time. GET /api/account says whether the account has a password yet (one made through
 * Google may not); POST /api/account/password saves the new one, and then the dashboard opens.
 */
async function setUpChangePasswordPage() {
  const form = $('#passwordForm');
  const button = form.querySelector('button[type="submit"]');
  $('#logoutForm').addEventListener('submit', () => { $('#logoutCsrf').value = csrfToken(); });
  wireRevealButtons();
  wireCapsLockWarnings();
  wireStrengthMeter(form.elements.newPassword);
  let account = null;
  let sending = false;

  // Taken over at once: a form sent before the script took it over would put the passwords in the address
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (sending || !account) return;
    if (account.hasPassword && !form.elements.currentPassword.value) {
      showNotice('Type your current password.');
      return;
    }
    const problem = newPasswordProblem(form.elements.newPassword.value, form.elements.confirm.value);
    if (problem) {
      showNotice(problem);
      return;
    }
    sending = true;
    setBusy(button, 'Saving…');
    try {
      await postJson('/api/account/password', {
        currentPassword: form.elements.currentPassword.value, newPassword: form.elements.newPassword.value });
      location.href = '/';
    } catch (error) {
      showNotice(error.message);
      sending = false;
      setReady(button);
    }
  });

  account = await loadAccount();
  if (!account) return;
  form.elements.username.value = account.username;      // tells the browser's password manager which account this is
  if (account.mustChangePassword) {
    $('#lead').textContent = 'The admin has reset your password. Choose your own new password to continue.';
  }
  if (!account.hasPassword) {                             // nothing to confirm: this sets the first password
    $('#currentField').classList.add('hidden');
    form.elements.currentPassword.required = false;
  }
}

/** The signed-in user's account; null after opening the login page (not signed in) or showing what went wrong. */
async function loadAccount() {
  try {
    const response = await fetch('/api/account');
    if (response.status === 401) {
      location.href = '/login';
      return null;
    }
    if (response.ok) return await response.json();
    showNotice('Could not load your account (HTTP ' + response.status + '). Reload the page.');
  } catch {
    showNotice('Could not reach Job Hunter. Check that it is running, then reload the page.');
  }
  return null;
}

// ================================================================== the admin's contact details (the footer)

// The admin's contact details (Admin → Settings → Contact details) at the foot of the card, as in the footer of every
// other page. GET /api/site/contact answers only the filled ones, with links the server has checked
// (admin/SiteContactService); still, only mailto:, tel: and https:// become links, and texts go in as textContent.
const CONTACT_ICONS = '/img/contact-icons.svg#';
const SAFE_CONTACT_LINK = /^(https:\/\/|mailto:|tel:)/;
const SVG_NS = 'http://www.w3.org/2000/svg';

function contactIcon(kind) {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', 'contact-icon');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG_NS, 'use');
  use.setAttribute('href', CONTACT_ICONS + kind);
  svg.append(use);
  return svg;
}

/** One way to get in touch: e-mail and phones with their text, profiles as a round icon. Web links open a new tab. */
function contactLink(item) {
  const link = document.createElement('a');
  link.href = item.href;
  link.title = item.label + ': ' + item.text;
  link.setAttribute('aria-label', link.title);
  if (item.href.startsWith('https://')) {
    link.target = '_blank';
    link.rel = 'noopener noreferrer';
  }
  link.append(contactIcon(item.kind));
  if (item.iconOnly) link.classList.add('icon-only');
  else link.append(document.createTextNode(item.text));
  return link;
}

async function showSiteContact() {
  const box = document.getElementById('siteContact');
  if (!box) return;
  let contact = {};
  try {
    const response = await fetch('/api/site/contact');
    if (response.ok) contact = await response.json();
  } catch {
    return;                                        // no details: the card simply shows none
  }
  const links = (contact.links || []).filter(item => SAFE_CONTACT_LINK.test(item.href) && /^[a-z]+$/.test(item.kind));
  if (!links.length) return;
  if (contact.name) box.append(Object.assign(document.createElement('b'), { textContent: contact.name }));
  box.append(...links.map(contactLink));
  box.classList.remove('hidden');
}

// ================================================================== the site's name and tagline (the brand line)

// The admin may rename the site (Admin → Settings → Site texts). These pages are plain files, so the name and the
// tagline come from GET /api/site/settings: every element marked data-site-text="appName" or "tagline" gets its text
// (as textContent), and the tab title ends with the name. Until then, or when it cannot be read, the pages show the
// default words they were written with.
const SITE_TEXTS = ['appName', 'tagline'];
const DEFAULT_APP_NAME = 'Job Hunter';

async function showSiteTexts() {
  let site;
  try {
    const response = await fetch('/api/site/settings');
    if (!response.ok) return;
    site = await response.json();
  } catch {
    return;                                        // the default name and tagline stay
  }
  for (const box of document.querySelectorAll('[data-site-text]')) {
    const key = box.dataset.siteText;
    if (SITE_TEXTS.includes(key) && typeof site[key] === 'string' && site[key]) box.textContent = site[key];
  }
  if (typeof site.appName === 'string' && site.appName && document.title.endsWith(DEFAULT_APP_NAME)) {
    document.title = document.title.slice(0, -DEFAULT_APP_NAME.length) + site.appName;
  }
}

// ================================================================== start

showSiteTexts();
showSiteContact();
const page = document.body.dataset.page;
if (page === 'login') setUpLoginPage();
if (page === 'register') setUpRegisterPage();
if (page === 'invite') setUpInvitePage();
if (page === 'pending') setUpPendingPage();
if (page === 'signup-closed') setUpClosedPage();
if (page === 'setup') setUpSetupPage();
if (page === 'change-password') setUpChangePasswordPage();
