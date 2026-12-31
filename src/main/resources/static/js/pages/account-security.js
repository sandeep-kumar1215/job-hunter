// Account & security (/account/security): 2-step verification, devices, recent sign-ins and Google, always for the
// signed-in user's own account. Everything goes through the JSON APIs with api() (js/common/api.js):
// /api/account (Google, has a password), /api/account/two-step, /api/account/devices, /api/account/sign-ins.
// Sensitive changes ask for the password again, and for a code when 2-step verification is on. The recovery codes
// are shown once, right after they are made. Text from the server is only ever set with textContent (el()).
'use strict';

const RESULT_TEXT = {
  SUCCESS: 'Signed in', GOOGLE: 'Signed in with Google', KEEP_SIGNED_IN: 'Kept signed in',
  RECOVERY_CODE: 'Signed in with a recovery code', WRONG_PASSWORD: 'Wrong password', TWO_STEP_FAILED: 'Wrong 2-step code',
  PAUSED: 'Paused: too many wrong passwords', DISABLED: 'Account disabled',
};
const KIND_TEXT = { SESSION: 'Signed in now', KEEP_SIGNED_IN: '"Keep me signed in"', TRUSTED_BROWSER: 'Skips the 2-step code' };
const security = { hasPassword: true };

const when = iso => (iso ? new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' }) : '');

let fieldCount = 0;

/**
 * A form field with its name, its own id and a label that names it (screen readers read the label; browsers fill in
 * a field by its name and autocomplete). The page shows several of these forms at once, so each id gets a number.
 * Returns [label, input]: both go into the form, the label first.
 */
function labelledField(labelText, name, attrs) {
  const id = name + '-' + (++fieldCount);
  const input = el('input', { ...attrs, id, name });
  return [el('label', { for: id, class: 'ac-field-label', text: labelText }), input];
}

/** A small form: the password (when the account has one), a code if asked, a button; then action(password, code). */
function confirmForm(buttonText, withCode, action) {
  const passwordField = security.hasPassword ? labelledField('Your password', 'current-password',
    { type: 'password', autocomplete: 'current-password', placeholder: 'Your password', required: true }) : null;
  const codeField = withCode ? labelledField('2-step code', 'two-step-code', {
    inputmode: 'numeric', autocomplete: 'one-time-code', maxlength: '11', required: true,
    placeholder: 'Code from your app, or a recovery code' }) : null;
  const password = passwordField ? passwordField[1] : null;
  const code = codeField ? codeField[1] : null;
  const button = el('button', { class: 'btn small', type: 'submit', text: buttonText });
  const form = el('form', { class: 'inline-form' }, passwordField, codeField, button);
  form.addEventListener('submit', async event => {
    event.preventDefault();
    button.disabled = true;
    try {
      await action(password ? password.value : '', code ? code.value : null);
    } catch (error) {
      toast(error.message);
    } finally {
      button.disabled = false;
    }
  });
  return form;
}

// ================================================================== 2-step verification

async function loadTwoStep() {
  const status = await api('/api/account/two-step');
  $('#twoStepMount').replaceChildren(status.on ? twoStepOn(status) : twoStepOff(status));
}

function twoStepOff(status) {
  const why = status.required ? 'It is required for admins: set it up now.'
    : 'A code from your phone at every sign-in keeps your account safe even if your password leaks.';
  return el('div', { class: 'stack' },
    el('p', {}, el('span', { class: 'chip warn', text: 'Off' }), ' ', why),
    confirmForm('Set up 2-step verification', false, async password => {
      showSetup(await api('/api/account/two-step/setup', { method: 'POST', body: { password } }));
    }));
}

function twoStepOn(status) {
  const off = status.required
    ? el('p', { class: 'hint', text: 'Admins must keep 2-step verification on.' })
    : el('div', {}, el('p', { class: 'muted', text: 'Turn it off:' }),
      confirmForm('Turn off', true, async (password, code) => {
        await api('/api/account/two-step/off', { method: 'POST', body: { password, code } });
        toast('2-step verification is off');
        await loadTwoStep();
      }));
  return el('div', { class: 'stack' },
    el('p', {}, el('span', { class: 'chip pay', text: 'On' }),
      ' Every sign-in asks for a code from your authenticator app. ',
      el('span', { class: 'muted', text: status.recoveryCodesLeft + ' of 10 recovery codes left.' })),
    el('p', { class: 'muted', text: 'New recovery codes (the old ones stop working):' }),
    confirmForm('New recovery codes', true, async (password, code) => {
      const done = await api('/api/account/two-step/recovery-codes', { method: 'POST', body: { password, code } });
      showRecoveryCodes(done.recoveryCodes);
    }),
    el('p', { class: 'muted', text: 'Moving to a new phone? Set it up again:' }),
    confirmForm('Set up again', true, async (password, code) => {
      showSetup(await api('/api/account/two-step/setup', { method: 'POST', body: { password, code } }));
    }),
    off);
}

function showSetup(setup) {
  const codeField = labelledField('6-digit code from the app', 'setup-code', { inputmode: 'numeric',
    autocomplete: 'one-time-code', maxlength: '7', required: true, placeholder: '6-digit code' });
  const code = codeField[1];
  const button = el('button', { class: 'btn small primary', type: 'submit', text: 'Turn on' });
  const form = el('form', { class: 'inline-form' }, codeField, button);
  form.addEventListener('submit', async event => {
    event.preventDefault();
    button.disabled = true;
    try {
      const done = await api('/api/account/two-step/confirm', { method: 'POST', body: { code: code.value } });
      showRecoveryCodes(done.recoveryCodes);
    } catch (error) {
      toast(error.message);
      button.disabled = false;
    }
  });
  $('#twoStepMount').replaceChildren(el('div', { class: 'stack' },
    el('p', { text: '1. Install a free authenticator app on your phone (Google Authenticator, Microsoft Authenticator, '
      + 'or another). 2. Add an account and scan this QR code. 3. Type the 6-digit code the app shows.' }),
    el('img', { src: setup.qrCode + '?t=' + Date.now(), alt: 'QR code with your secret key', width: '200', height: '200' }),
    el('p', { class: 'hint' }, 'Cannot scan? Type this key: ', el('code', { text: setup.key })),
    form));
}

function showRecoveryCodes(codes) {
  const copy = el('button', { class: 'btn small', type: 'button', text: 'Copy the codes' });
  copy.addEventListener('click', () => navigator.clipboard.writeText(codes.join('\n'))
    .then(() => toast('Copied: paste them somewhere safe'), () => toast('Select the codes and copy them by hand')));
  const done = el('button', { class: 'btn small primary', type: 'button', text: 'I have saved them' });
  done.addEventListener('click', loadTwoStep);
  $('#twoStepMount').replaceChildren(el('div', { class: 'stack' },
    el('p', {}, el('b', { text: 'Save your recovery codes now. ' }),
      'If you lose your phone, each code signs you in once instead of the app. They are shown only now.'),
    el('div', { class: 'chips' }, codes.map(text => el('span', { class: 'chip', text }))),
    el('div', { class: 'inline-form' }, copy, done)));
}

// ================================================================== devices

async function loadDevices() {
  const devices = await api('/api/account/devices');
  const mount = $('#devicesMount');
  if (!devices.length) {
    mount.replaceChildren(empty('No devices', 'Nothing is signed in right now.'));
    return;
  }
  const rows = devices.map(device => el('tr', {},
    el('td', {}, el('b', { text: device.device || 'Unknown device' }),
      device.thisDevice ? el('span', { class: 'chip info', text: 'This device' }) : null),
    el('td', { text: KIND_TEXT[device.kind] || device.kind }),
    el('td', { text: device.address || '' }),
    el('td', { text: when(device.since) }),
    el('td', { text: device.lastActive ? ago(device.lastActive) : '' }),
    el('td', {}, device.thisDevice ? null : signOutButton(device))));
  mount.replaceChildren(el('div', { class: 'table-wrap' }, el('table', { class: 'grid' },
    el('thead', {}, el('tr', {}, ['Device', 'Kind', 'Address', 'Since', 'Last active', ''].map(text => el('th', { text })))),
    el('tbody', {}, rows))));
}

function signOutButton(device) {
  const button = el('button', { class: 'btn small', type: 'button',
    text: device.kind === 'TRUSTED_BROWSER' ? 'Forget' : 'Sign out' });
  button.addEventListener('click', async () => {
    button.disabled = true;
    try {
      await api('/api/account/devices/' + encodeURIComponent(device.id) + '/sign-out', { method: 'POST' });
      toast('Signed out: ' + (device.device || 'the device'));
      await loadDevices();
    } catch (error) {
      toast(error.message);
      button.disabled = false;
    }
  });
  return button;
}

$('#signOutEverywhere').addEventListener('click', async () => {
  if (!confirm('Sign out every other device? This browser stays signed in.')) return;
  try {
    await api('/api/account/devices/sign-out-everywhere', { method: 'POST' });
    toast('Every other device is signed out');
    await loadDevices();
  } catch (error) {
    toast(error.message);
  }
});

// ================================================================== sign-in history and Google

async function loadHistory() {
  const signIns = await api('/api/account/sign-ins');
  const mount = $('#historyMount');
  if (!signIns.length) {
    mount.replaceChildren(empty('No sign-ins yet', ''));
    return;
  }
  const rows = signIns.map(signIn => el('tr', {},
    el('td', { text: when(signIn.time) }),
    el('td', {}, el('span', { class: signIn.success ? 'chip pay' : 'chip warn', text: RESULT_TEXT[signIn.result] || signIn.result })),
    el('td', { text: signIn.device || '' }),
    el('td', { text: signIn.address || '' })));
  mount.replaceChildren(el('div', { class: 'table-wrap' }, el('table', { class: 'grid' },
    el('thead', {}, el('tr', {}, ['When', 'Result', 'Device', 'Address'].map(text => el('th', { text })))),
    el('tbody', {}, rows))));
}

function showGoogle(account) {
  const linked = account.googleLinked;
  $('#googleMount').replaceChildren(el('p', {},
    el('span', { class: linked ? 'chip pay' : 'chip', text: linked ? 'Linked' : 'Not linked' }), ' ',
    linked ? 'You can sign in with "Continue with Google".' : 'You sign in with your username or e-mail and password.'));
}

(async () => {
  try {
    const account = await api('/api/account');
    security.hasPassword = account.hasPassword;
    showGoogle(account);
    await Promise.all([loadTwoStep(), loadDevices(), loadHistory()]);
  } catch (error) {
    toast(error.message);
  }
})();
