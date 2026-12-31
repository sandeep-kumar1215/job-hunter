// Job Hunter: the 2-step step of signing in (/login/two-step). The password was right; this page asks for the code
// from the authenticator app, or (an admin without 2-step verification) sets it up first. Nobody is signed in until
// the server accepts the code. No inline scripts are allowed (Content-Security-Policy), so this file does it all.
'use strict';

const $ = sel => document.querySelector(sel);
const API = '/api/sign-in/two-step';

/** Spring Security keeps the CSRF token in the XSRF-TOKEN cookie; every change sends it back in a header. */
function csrfToken() {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]*)/);
  return match ? decodeURIComponent(match[1]) : '';
}

function showNotice(text, kind = 'error') {
  const box = $('#notice');
  box.textContent = text;
  box.className = 'notice ' + kind;
}

function show(id) {
  for (const step of ['#codeStep', '#setupStep', '#recoveryStep']) $(step).classList.toggle('hidden', step !== id);
}

/** The server's answer as JSON; a 401 means nothing waits for a code any more, so the password comes next. */
async function call(method, url, body) {
  const options = { method, headers: { 'X-XSRF-TOKEN': csrfToken() } };
  if (body !== undefined) {
    options.headers['Content-Type'] = 'application/json';
    options.body = JSON.stringify(body);
  }
  const response = await fetch(url, options);
  let data = null;
  try { data = await response.json(); } catch { data = null; }
  if (response.ok) return data;
  const error = new Error((data && data.error) || 'Something went wrong (HTTP ' + response.status + ')');
  error.status = response.status;
  throw error;
}

function backToPassword(message) {
  showNotice(message + ' Opening the sign-in page…');
  for (const form of document.querySelectorAll('form')) form.querySelector('button').disabled = true;
  setTimeout(() => { location.href = '/login'; }, 2500);
}

function failed(error) {
  if (error.status === 401) backToPassword(error.message);
  else showNotice(error.message);
}

// ================================================================== the code

function setUpCodeStep(step) {
  if (step.displayName) $('#codeLead').textContent = 'Hello ' + step.displayName
    + '. Open your authenticator app and type the 6-digit code for Job Hunter.';
  show('#codeStep');
  const form = $('#codeForm');
  form.addEventListener('submit', async event => {
    event.preventDefault();
    const button = form.querySelector('button');
    button.disabled = true;
    try {
      const done = await call('POST', API, {
        code: form.elements.code.value, trustThisBrowser: form.elements.trustThisBrowser.checked });
      location.href = done.next;
    } catch (error) {
      failed(error);
      form.elements.code.value = '';
      form.elements.code.focus();
      if (error.status !== 401) button.disabled = false;
    }
  });
}

// ================================================================== the admin's setup

async function setUpSetupStep() {
  show('#setupStep');
  try {
    const setup = await call('POST', API + '/setup');
    $('#setupKey').textContent = setup.key;
    $('#qrCode').src = setup.qrCode + '?t=' + Date.now();
  } catch (error) {
    failed(error);
    return;
  }
  const form = $('#setupForm');
  form.addEventListener('submit', async event => {
    event.preventDefault();
    const button = form.querySelector('button');
    button.disabled = true;
    try {
      const done = await call('POST', API + '/setup/confirm', { code: form.elements.code.value });
      showRecoveryCodes(done.recoveryCodes, done.next);
    } catch (error) {
      failed(error);
      if (error.status !== 401) button.disabled = false;
    }
  });
}

function showRecoveryCodes(codes, next) {
  const list = $('#recoveryCodes');
  list.replaceChildren(...codes.map(code => Object.assign(document.createElement('li'), { textContent: code })));
  $('#continueLink').href = next;
  $('#cancelLink').classList.add('hidden');
  $('#notice').className = 'notice hidden';
  $('#copyCodes').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(codes.join('\n'));
      showNotice('Copied. Paste them somewhere safe.', 'ok');
    } catch {
      showNotice('Could not copy: select the codes and copy them by hand.');
    }
  });
  show('#recoveryStep');
}

// ================================================================== the admin's contact details (the footer)

// The admin's contact details (Admin → Settings → Contact details) at the foot of the card, as on the other sign-in
// pages (auth.js does the same there). GET /api/site/contact answers only the filled ones, with links the server has
// checked; still, only mailto:, tel: and https:// become links, and texts go in as textContent.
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

// The admin may rename the site (Admin → Settings → Site texts): as on the other sign-in pages (auth.js does the
// same there), GET /api/site/settings gives the name and the tagline for the elements marked data-site-text, and
// the tab title ends with the name. Until then, or when it cannot be read, the default words stay.
const SITE_TEXTS = ['appName', 'tagline'];
const DEFAULT_APP_NAME = 'Job Hunter';

async function showSiteTexts() {
  let site;
  try {
    const response = await fetch('/api/site/settings');
    if (!response.ok) return;
    site = await response.json();
  } catch {
    return;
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

$('#cancelLink').addEventListener('click', async event => {
  event.preventDefault();
  try { await call('POST', API + '/cancel'); } catch { /* back to the sign-in page anyway */ }
  location.href = '/login';
});

(async () => {
  try {
    const step = await call('GET', API);
    if (step.step === 'SETUP') await setUpSetupStep();
    else setUpCodeStep(step);
  } catch (error) {
    failed(error);
  }
})();
