// Admin -> Security (/admin/security): the security log, newest first, one page at a time, with filters for the kind
// of event, the username and the days. Reads /api/admin/security-log (ADMIN only on the server) with api() and draws
// the pager with JHPager (js/common/pager.js). Text from the server is only ever set with textContent (el()).
'use strict';

const EVENT_TEXT = {
  SIGN_IN_FAILED: 'Failed sign-in', ACCOUNT_PAUSED: 'Account paused', PASSWORD_CHANGED: 'Password changed',
  PASSWORD_RESET: 'Password reset', ROLE_CHANGED: 'Role changed', ACCOUNT_DISABLED: 'Account disabled',
  ACCOUNT_ENABLED: 'Account enabled', ACCOUNT_APPROVED: 'Account approved', ACCOUNT_REJECTED: 'Account rejected',
  INVITE_CREATED: 'Invite created', INVITE_REVOKED: 'Invite revoked', SIGN_UP: 'Sign-up',
  TWO_STEP_ENABLED: '2-step turned on', TWO_STEP_DISABLED: '2-step turned off', TWO_STEP_FAILED: 'Wrong 2-step code',
  RECOVERY_CODE_USED: 'Recovery code used', RECOVERY_CODES_RENEWED: 'New recovery codes',
  DEVICE_SIGNED_OUT: 'Device signed out', SIGNED_OUT_EVERYWHERE: 'Signed out everywhere',
  REMEMBER_ME_THEFT: 'Copied "Keep me signed in" cookie',
};
const WARNINGS = new Set(['SIGN_IN_FAILED', 'ACCOUNT_PAUSED', 'TWO_STEP_FAILED', 'TWO_STEP_DISABLED', 'REMEMBER_ME_THEFT']);
const LOG_PAGE_SIZE = 50;

const filters = $('#logFilters');
const logMount = $('#logMount');
const logPager = JHPager.create({ size: LOG_PAGE_SIZE, noun: 'events', onPage: loadLog, scrollTo: logMount });
logMount.after(logPager.element);

const when = iso => (iso ? new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'medium' }) : '');

async function loadTypes() {
  const types = await api('/api/admin/security-log/types');
  filters.elements.type.append(...types.map(type => el('option', { value: type, text: EVENT_TEXT[type] || type })));
}

async function loadLog() {
  const query = new URLSearchParams({ page: logPager.page, size: logPager.size });
  for (const name of ['type', 'user', 'from', 'to']) {
    const value = filters.elements[name].value.trim();
    if (value) query.set(name, value);
  }
  try {
    const data = await api('/api/admin/security-log?' + query);
    showLog(data.items);
    logPager.show(data);
  } catch (error) {
    logMount.replaceChildren(empty('Could not load the log', error.message));
  }
}

function showLog(events) {
  if (!events.length) {
    logMount.replaceChildren(empty('Nothing found', 'No event matches these filters.'));
    return;
  }
  const rows = events.map(event => el('tr', {},
    el('td', { class: 'nowrap', text: when(event.time) }),
    el('td', {}, el('span', { class: WARNINGS.has(event.type) ? 'chip warn' : 'chip', text: EVENT_TEXT[event.type] || event.type })),
    el('td', { text: event.username || '(unknown account)' }),
    el('td', { text: event.actor || '' }),
    el('td', { text: event.address || '' }),
    el('td', { text: event.detail || '' })));
  logMount.replaceChildren(el('div', { class: 'table-wrap' }, el('table', { class: 'grid' },
    el('thead', {}, el('tr', {}, ['When', 'What', 'Account', 'By', 'Address', 'Details'].map(text => el('th', { text })))),
    el('tbody', {}, rows))));
}

filters.addEventListener('submit', event => {
  event.preventDefault();
  logPager.reset();
  loadLog();
});

loadTypes().catch(error => toast(error.message));
loadLog();
