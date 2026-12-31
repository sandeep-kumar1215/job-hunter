// The admin's Sources page (/admin/sources): the mailboxes that bring job alerts and application e-mails, the
// Telegram bot and RSS channels, the table of every source with its health and On/Off switch, and Paste (WhatsApp
// posts). The switches: GET /api/admin/sources and PUT /api/admin/sources/{name}/enabled (AdminSourcesController).
// Admin only: the server answers 403 to anybody else on /api/mail/**, /api/channels/**, POST /api/paste and
// POST /api/refresh. Uses ui.js, api.js, frame.js (pollSoon, loadStatus) and parts/job-cards.js (Paste results).
(() => {
  'use strict';
  if (!document.getElementById('mailForm')) return;

  const sources = { presets: [] };

  // ================================================================== MAILBOXES
  async function loadMail() {
    try {
      if (!sources.presets.length) {
        sources.presets = await api('/api/mail/presets');
        $('#mailProvider').replaceChildren(...sources.presets.map(p => el('option', { value: p.id, text: p.name })));
        applyPreset();
      }
      const accounts = await api('/api/mail/accounts');
      const box = $('#mailAccounts');
      box.replaceChildren();
      if (!accounts.length) box.append(empty('No mailbox connected', 'Connect Gmail (or another mailbox) to read job alerts and track your applications automatically.'));
      for (const a of accounts) box.append(mailCard(a));
    } catch (err) { toast('Could not load mailboxes: ' + err.message); }
  }
  const selectedPreset = () => sources.presets.find(x => x.id === $('#mailProvider').value);

  // Each provider says which folders a new mailbox reads: Gmail and Google Workspace "[Gmail]/All Mail" (every message,
  // also Promotions, Social, Updates and archived mail), the others INBOX. Only Gmail and Workspace name a spam folder,
  // so only they offer "Also read Spam" (the server then adds "[Gmail]/Spam").
  function applyPreset() {
    const p = selectedPreset();
    if (!p) return;
    const f = $('#mailForm');
    f.host.value = p.host || '';
    f.port.value = p.port || 993;
    f.folders.value = p.folders || 'INBOX';
    f.readSpam.checked = false;
    $('#spamOption').classList.toggle('hidden', !p.spamFolder);
    $('#spamFolderName').textContent = p.spamFolder || '';
    $('#mailHint').replaceChildren(el('div', { text: p.passwordHelp }), p.note ? el('div', { text: p.note }) : null);
  }
  $('#mailProvider').addEventListener('change', applyPreset);
  function mailCard(a) {
    const toggle = (label, key) => {
      const c = el('input', { type: 'checkbox', name: key }); c.checked = a[key];
      c.addEventListener('change', async () => {
        try { await api('/api/mail/accounts/' + a.id, { method: 'PATCH', body: { [key]: c.checked } }); toast('Saved'); }
        catch (err) { toast(err.message); c.checked = !c.checked; }
      });
      return el('label', { class: 'check' }, c, label);
    };
    return el('div', { class: 'panel stack' },
      el('div', { class: 'app-head' },
        el('div', {}, el('h2', { text: a.label }), el('div', { class: 'muted', text: a.username + ' · ' + a.host + ' · ' + a.folders })),
        a.lastError ? el('span', { class: 'pill REJECTED', text: 'Problem' }) : a.lastChecked ? el('span', { class: 'pill OFFER', text: 'OK' }) : el('span', { class: 'pill NOTE', text: 'Not checked yet' })),
      el('div', { class: 'meta', text: a.lastChecked
        ? 'Last checked ' + ago(a.lastChecked) + ' · ' + (a.lastMessages ?? 0) + ' e-mails looked at · ' + (a.lastAlertJobs ?? 0) + ' jobs from alerts · ' + (a.lastStatusEvents ?? 0) + ' application updates'
        : 'Will be read on the next refresh (or press "Check all now").' }),
      a.lastError ? el('div', { class: 'hint err', text: a.lastError }) : null,
      el('div', { class: 'inline-form' }, toggle('Enabled', 'enabled'), toggle('Job alerts', 'readAlerts'), toggle('Track applications', 'trackApplications')),
      el('div', { class: 'inline-form' },
        el('button', { class: 'btn small', text: 'Test connection', onclick: async () => {
          const r = await api('/api/mail/accounts/' + a.id + '/test', { method: 'POST' });
          toast((r.ok ? '✓ ' : '✗ ') + r.message);
        } }),
        el('button', { class: 'btn small', text: 'Re-scan', title: 'Read the whole look-back period again on the next check', onclick: async () => {
          await api('/api/mail/accounts/' + a.id + '/rescan', { method: 'POST' });
          toast('The next check reads the look-back period again');
        } }),
        el('button', { class: 'btn small ghost danger', text: 'Remove', onclick: async () => {
          if (!confirm('Disconnect ' + a.username + '? Jobs and applications found so far are kept.')) return;
          await api('/api/mail/accounts/' + a.id, { method: 'DELETE' });
          toast('Disconnected');
          loadMail();
        } })));
  }
  $('#mailForm').addEventListener('submit', async e => {
    e.preventDefault();
    const f = e.target;
    try {
      const r = await api('/api/mail/accounts', { method: 'POST', body: {
        provider: f.provider.value, username: f.username.value, password: f.password.value, host: f.host.value, port: Number(f.port.value),
        folders: f.folders.value, readSpam: f.readSpam.checked && !!(selectedPreset() || {}).spamFolder,
        firstSyncDays: Number(f.firstSyncDays.value), readAlerts: f.readAlerts.checked, trackApplications: f.trackApplications.checked } });
      f.password.value = '';
      toast((r.test && r.test.ok ? '✓ Connected. ' : '✗ Saved, but: ') + (r.test ? r.test.message : ''));
      loadMail();
    } catch (err) { toast('Could not connect: ' + err.message); }
  });
  $('#mailCheck').addEventListener('click', async () => {
    if (switchedOff('email-alerts')) return toast('email-alerts is switched off (All sources below): switch it on to check the mailboxes');
    const r = await api('/api/mail/check', { method: 'POST' });
    toast(r.started ? 'Checking your mailboxes…' : 'A refresh is already running');
    pollSoon();
  });

  // ================================================================== CHANNELS
  async function loadChannels() {
    try {
      const d = await api('/api/channels');
      renderBot(d.bot);
      $('#rssList').replaceChildren(...(d.rss.length ? d.rss.map(feedItem) : [el('p', { class: 'muted', text: 'No feeds yet — add one or pick a suggestion.' })]));
      const added = new Set(d.rss.map(f => f.url));
      $('#rssSuggest').replaceChildren(...d.suggestions.map(s => el('div', { class: 'item' },
        el('div', { class: 'what' }, el('b', { text: s.name }), el('div', { class: 'muted', text: s.why })),
        s.url ? (added.has(s.url) ? el('span', { class: 'ok', text: 'Added' })
          : el('button', { class: 'btn small', text: 'Add', onclick: () => addFeed('RSS', s.url, s.name) })) : null)));
    } catch (err) { toast('Could not load channels: ' + err.message); }
  }
  function feedItem(f) {
    const on = el('input', { type: 'checkbox', name: 'enabled' }); on.checked = f.enabled;
    on.addEventListener('change', async () => { await api('/api/channels/' + f.id, { method: 'PATCH', body: { enabled: on.checked } }); toast('Saved'); });
    return el('div', { class: 'item' },
      el('div', { class: 'what' }, el('b', { text: f.name }),
        el('div', { class: f.lastError ? 'err' : 'muted', text: f.lastError ? f.lastError
          : f.lastFetched ? 'Read ' + ago(f.lastFetched) + ' · ' + (f.lastCount ?? 0) + ' posts' : 'Read on the next refresh' })),
      el('div', { class: 'acts' }, el('label', { class: 'check' }, on, 'On'),
        el('button', { class: 'btn small ghost danger', text: 'Remove', onclick: async () => {
          await api('/api/channels/' + f.id, { method: 'DELETE' }); toast('Removed'); loadChannels();
        } })));
  }
  async function addFeed(kind, url, name) {
    try {
      const r = await api('/api/channels', { method: 'POST', body: { kind, url, name } });
      toast('Feed added (' + r.itemsNow + ' items right now)');
      loadChannels();
    } catch (err) { toast(err.message); }
  }
  $('#rssForm').addEventListener('submit', e => { e.preventDefault(); addFeed('RSS', e.target.url.value, e.target.name.value); e.target.reset(); });

  function renderBot(b) {
    const box = $('#botBox');
    if (!b.configured) {
      const token = el('input', { type: 'password', name: 'token', placeholder: '123456789:ABC… (from @BotFather)', autocomplete: 'off', required: true });
      const form = el('form', { class: 'stack' },
        el('ol', { class: 'muted' },
          el('li', { text: 'In Telegram, open @BotFather, send /newbot, pick a name. Copy the token it gives you.' }),
          el('li', { text: 'Paste the token here and connect.' }),
          el('li', { text: 'Open your new bot and press Start. Then forward job posts to it from Telegram channels, or copy a WhatsApp message and paste it into the bot chat.' })),
        token, el('div', {}, el('button', { class: 'btn primary', text: 'Connect bot' })));
      form.addEventListener('submit', async e => {
        e.preventDefault();
        try { const r = await api('/api/channels/bot', { method: 'POST', body: { token: token.value } }); toast(r.next); loadChannels(); }
        catch (err) { toast(err.message); }
      });
      box.replaceChildren(form);
      return;
    }
    box.replaceChildren(el('div', { class: 'stack' },
      el('div', {}, 'Connected to ', el('b', { text: '@' + b.botUsername }),
        b.ownerLinked ? el('span', { class: 'tag', text: 'linked to ' + (b.ownerName || 'you'), title: 'Not you? Disconnect, connect again, then send your bot any message before anyone else does.' })
          : el('span', { class: 'tag', text: 'press Start in Telegram' })),
      b.ownerLinked ? null : el('div', { class: 'hint', text: 'Open @' + b.botUsername + ' in Telegram and press Start (or send it any message). The first chat that writes to it after you connected it becomes its owner; nobody else is listened to.' }),
      el('div', { class: 'meta', text: (b.lastPoll ? 'Checked ' + ago(b.lastPoll) + ' · ' + b.lastAdded + ' job(s) last time · checks every 2 minutes' : 'Checks every 2 minutes')
        + (b.channels ? ' · also reads ' + b.channels + ' channel(s) of yours' : '') }),
      b.lastError ? el('div', { class: 'hint err', text: b.lastError }) : null,
      b.switchedOn === false ? el('div', { class: 'hint', text: 'Switched off in All sources below: the bot is not checked until you switch telegram-bot on again. Telegram keeps the posts sent to it for 24 hours.' }) : null,
      el('div', { class: 'inline-form' },
        el('button', { class: 'btn small', text: 'Check now', disabled: b.switchedOn === false, onclick: async () => {
          // a failed check keeps the previous count: show the error, not an old "n job(s) added"
          try { const s = await api('/api/channels/bot/poll', { method: 'POST' }); toast(s.lastError ? 'Check failed: ' + s.lastError : s.lastAdded + ' job(s) added'); }
          catch (err) { toast('Check failed: ' + err.message); }
          loadChannels();
        } }),
        el('button', { class: 'btn small ghost danger', text: 'Disconnect', onclick: async () => {
          if (!confirm('Disconnect the bot?')) return;
          await api('/api/channels/bot', { method: 'DELETE' }); toast('Disconnected'); loadChannels();
        } }))));
  }

  // ================================================================== SOURCES
  // Each row: the source's On/Off switch and terms note (GET /api/admin/sources) with its last run (GET /api/status).
  // A switched-off source is not read at all (SourceSwitches on the server); the jobs it found stay until they close.
  const switches = new Map();     // source name -> { enabled, termsNote }, from the last loadSources()
  const switchedOff = name => switches.has(name) && !switches.get(name).enabled;

  async function loadSources() {
    try {
      const [s, list] = await Promise.all([api('/api/status'), api('/api/admin/sources')]);
      switches.clear();
      for (const sw of list) switches.set(sw.name, sw);
      $('#sourcesTable tbody').replaceChildren(...s.sources.map(src => sourceRow(src, s.running)));
    } catch (err) { toast('Could not load sources: ' + err.message); }
  }

  function sourceRow(src, running) {
    const sw = switches.get(src.name) || { enabled: true, termsNote: '' };
    const off = !sw.enabled;
    const health = off ? el('span', { class: 'skip', text: 'switched off' })
      : !src.configured ? el('span', { class: 'skip', text: 'needs setup' })
      : src.outcome === 'error' ? el('span', { class: 'err', text: 'error' })
      : src.outcome === 'ok' ? el('span', { class: 'ok', text: 'ok' }) : el('span', { class: 'muted', text: 'not run yet' });
    return el('tr', { class: off ? 'src-off' : null },
      el('td', {}, onOffSwitch(src.name, sw.enabled)),
      el('td', {}, el('b', { text: src.name }), sw.termsNote ? el('div', { class: 'src-terms', text: 'Terms: ' + sw.termsNote }) : null),
      el('td', { class: 'muted', text: src.description }), el('td', {}, health),
      el('td', { text: src.lastRun ? ago(src.lastRun) + (src.seconds != null ? ' · ' + src.seconds + ' s' : '') : '—' }),
      el('td', { text: src.fetched ?? '—' }), el('td', { text: src.matched ?? '—' }), el('td', { text: src.added ?? '—' }),
      el('td', { class: 'muted', text: src.configured ? (src.message || '') : src.setupHint }),
      el('td', {}, el('button', { class: 'btn small', text: 'Run', disabled: off || !src.configured || running,
        title: off ? 'Switched off: switch it on to run it' : null, onclick: async () => {
          const r = await api('/api/refresh?source=' + encodeURIComponent(src.name), { method: 'POST' });
          toast(r.started ? 'Running ' + src.name : 'A refresh is already running');
          pollSoon();
        } })));
  }

  /** One source's switch: saved at once (PUT /api/admin/sources/{name}/enabled, admin only), then a toast. */
  function onOffSwitch(name, enabled) {
    const box = el('input', { type: 'checkbox', name: 'source-' + name, 'aria-label': 'Read ' + name });
    box.checked = enabled;
    box.addEventListener('change', async () => {
      box.disabled = true;
      try {
        const r = await api('/api/admin/sources/' + encodeURIComponent(name) + '/enabled', { method: 'PUT', body: { enabled: box.checked } });
        toast(r.enabled ? name + ' is on: the next refresh reads it'
          : name + ' is off: from the next run on it is not read. The jobs it found stay until they close by the usual rules.');
        if (name === 'telegram-bot') loadChannels();
      } catch (err) {
        box.checked = !box.checked;
        toast('Could not switch ' + name + ': ' + err.message);
      }
      loadSources();
    });
    return el('label', { class: 'switch src-switch', title: enabled ? 'On: read by every refresh' : 'Off: not read' },
      box, el('span', { class: 'track' }), el('span', { class: 'label', text: enabled ? 'On' : 'Off' }));
  }

  // ================================================================== PASTE
  $('#pasteBtn').addEventListener('click', async () => {
    const text = $('#pasteText').value;
    if (!text.trim()) return toast('Paste some messages first');
    try {
      const r = await api('/api/paste', { method: 'POST', body: { text, from: $('#pasteFrom').value } });
      $('#pasteResult').replaceChildren(el('p', { class: 'muted', text: r.added + ' new job(s) added from ' + r.found + ' post(s) with a link. They are also on the Jobs page (source "paste").' }),
        ...r.jobs.map(jobCard));
      $('#pasteText').value = '';
      loadStatus();
    } catch (err) { toast('Could not add: ' + err.message); }
  });

  // A refresh just finished: the sources and the mailboxes have new numbers
  document.addEventListener('jh:refreshed', () => { loadSources(); loadMail(); });
  loadMail();
  loadChannels();
  loadSources();
})();
