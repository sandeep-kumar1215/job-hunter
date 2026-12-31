// The Jobs page: /jobs for a job seeker, /admin/jobs for the admin, and /admin/view-as/{id}/jobs ("View as").
// Every filter lives in the address, e.g. /jobs?q=java&where=remote&page=2, so Back, refresh and bookmarks work:
// a change of a filter writes the address (history.pushState), Back reads it again (popstate).
// A job seeker's list is matched to his skills ("Match my skills"); a new user first sees "Pick your skills".
// A search (words in the search box) shows every job that has the words: the skills only sort them, the score and
// date filters do not apply (userdata.JobFilter); "Only jobs that match my skills" narrows it again.
// The admin's list shows every job collected, and his "Find jobs" box searches every source on the internet.
// Uses ui.js, api.js, frame.js, pager.js and parts/job-cards.js (jobCard).
(() => {
  'use strict';
  if (!document.getElementById('jobs')) return;

  const JOBS_PAGE_SIZE = 30;
  const DEFAULT_MIN_SCORE = 40;          // a job seeker with "Match my skills" on sees jobs from this score up
  const DEFAULT_DAYS = '7';
  const NEW_SKILL_POINTS = 10;
  const RECHECK_AFTER_MS = 5000;         // matching runs in the background on the server: look once more after a moment
  const SEARCH_PAUSE_MS = 400;           // the list follows the search box once typing pauses this long ...
  const FINISHED_PAUSE_MS = 2500;        // ... and a pause this long finishes the search (see finishSearch)
  const jobs = { req: 0, status: 'ACTIVE', where: 'india', foundBy: '', companyFilter: null, skillMode: true, hasSkills: null,
    minScoreDefault: DEFAULT_MIN_SCORE, onlyMySkills: false, shownQ: null, descriptions: false };

  // The user's own lists (buttons above the jobs) show every job he saved, hid or applied to: the server leaves the
  // score, skill and date filters out for them (userdata.JobFilter). Each list with the words the subtitle uses.
  const OWN_LISTS = { SAVED: 'saved', HIDDEN: 'hidden', APPLIED: 'applied', ASSESSMENT: 'at the test stage',
    INTERVIEW: 'at the interview stage', OFFER: 'with an offer', REJECTED: 'rejected' };
  const isOwnList = () => Object.hasOwn(OWN_LISTS, jobs.status);
  // A region abroad (Europe, USA, Japan, ...): the user picked it on purpose, it has far fewer jobs than India, and
  // its jobs score lower (no India points). So there "Match my skills" shows every job naming one of his skills, of
  // any date and score; India, Remote and All keep the usual defaults. A score or date he sets himself still applies.
  const NOT_ABROAD = ['india', 'remote', 'all'];
  const isRegionAbroad = () => !NOT_ABROAD.includes(jobs.where);
  const defaultMinScore = () => isRegionAbroad() ? '0' : String(jobs.minScoreDefault);
  const defaultDays = () => isRegionAbroad() ? '0' : DEFAULT_DAYS;
  const LISTS = ['ACTIVE', 'NEW', 'SAVED', 'APPLIED', 'ASSESSMENT', 'INTERVIEW', 'OFFER', 'REJECTED', 'HIDDEN', 'ALL'];
  // "Where": India (the default, always first), then the regions of GET /api/site/regions (loadRegions); until that
  // list arrives, or when it cannot be read, the buttons of the page itself (GET /api/jobs?where=)
  const DEFAULT_PLACE = 'india';
  const places = new Map($$('#whereSeg button').map(b => [b.dataset.w, b.textContent]));
  // "Location": a city of the list or, with "Another city…", the city typed in the box (?loc= in the address,
  // GET /api/jobs?location=). The server finds a city by any of its names: Bengaluru also finds Bangalore.
  const OTHER_CITY = '*other';

  // One page of jobs at a time (pager.js), starting on the page of the address (?page=2 is the second page)
  const startPage = Math.max(0, (Number(new URLSearchParams(location.search).get('page')) || 1) - 1);
  const jobsPager = JHPager.create({ size: JOBS_PAGE_SIZE, noun: 'jobs', page: startPage, scrollTo: $('#jobs'),
    onPage: () => { writeAddress(true); loadJobs(); } });
  $('#jobs').after(jobsPager.element);

  // ================================================================ the address <-> the filters
  /** Puts the filters of the address into the controls (on start, and after Back or Forward). */
  function readAddress() {
    const p = new URLSearchParams(location.search);
    $('#q').value = p.get('q') || '';
    selectList(LISTS.includes(p.get('list')) ? p.get('list') : 'ACTIVE');
    selectPlace(places.has(p.get('where')) ? p.get('where') : DEFAULT_PLACE);
    setLocation(p.get('loc') || '');
    $('#minScore').value = p.has('min') ? p.get('min') : defaultMinScore();
    $('#minScoreOut').textContent = $('#minScore').value;
    $('#days').value = p.get('days') || defaultDays();
    if (!$('#days').value) $('#days').value = defaultDays();           // a value that is not in the list
    setChoice('#exp', p.get('exp'));
    setChoice('#type', p.get('type'));
    setSource(p.get('source') || '');
    $('#sort').value = p.get('sort') === 'new' ? 'new' : 'score';
    jobs.foundBy = p.get('foundBy') || '';
    jobs.onlyMySkills = p.get('mine') === '1';
    jobs.descriptions = p.get('desc') === '1';
    const companies = p.getAll('company').filter(Boolean);
    jobs.companyFilter = companies.length
      ? { names: companies, label: p.get('label') || companies[0], matching: p.get('match') === '1' } : null;
    showFoundBanner(false);
  }

  /** The source list is filled from the status: a source from the address is added at once, so it can be chosen. */
  function setSource(name) {
    const sel = $('#source');
    if (name && ![...sel.options].some(o => o.value === name)) sel.append(el('option', { value: name, text: name }));
    sel.value = name;
  }

  /** Experience or Job type from the address; a value the list does not have means "any". */
  function setChoice(selector, value) {
    const sel = $(selector);
    sel.value = [...sel.options].some(o => o.value === value) ? value : '';
  }

  /** Writes the filters into the address. push: a new history entry (a filter changed); otherwise it replaces it. */
  function writeAddress(push) {
    const p = new URLSearchParams();
    const q = $('#q').value.trim();
    if (q) p.set('q', q);
    if (jobs.status !== 'ACTIVE') p.set('list', jobs.status);
    if (jobs.where !== DEFAULT_PLACE) p.set('where', jobs.where);
    if (chosenLocation()) p.set('loc', chosenLocation());
    if ($('#exp').value) p.set('exp', $('#exp').value);
    if ($('#type').value) p.set('type', $('#type').value);
    if ($('#minScore').value !== defaultMinScore()) p.set('min', $('#minScore').value);
    if ($('#days').value !== defaultDays()) p.set('days', $('#days').value);
    if ($('#source').value) p.set('source', $('#source').value);
    if ($('#sort').value !== 'score') p.set('sort', $('#sort').value);
    if (jobs.foundBy) p.set('foundBy', jobs.foundBy);
    if (jobs.onlyMySkills) p.set('mine', '1');
    if (jobs.descriptions && q) p.set('desc', '1');
    if (jobs.companyFilter) {
      for (const name of jobs.companyFilter.names) p.append('company', name);
      p.set('label', jobs.companyFilter.label);
      if (jobs.companyFilter.matching) p.set('match', '1');
    }
    if (jobsPager.page > 0) p.set('page', String(jobsPager.page + 1));
    const address = location.pathname + (p.toString() ? '?' + p : '');
    if (address === location.pathname + location.search) return;
    if (push) history.pushState(null, '', address);
    else history.replaceState(null, '', address);
  }

  window.addEventListener('popstate', () => {
    readAddress();
    loadJobs();
  });

  // ================================================================ the list
  /** True when the box has a word the server looks for (2 characters or more: "c#" yes, "p" no). */
  const hasSearchWord = text => /[\p{L}\p{N}][\p{L}\p{N}+#.]/u.test(text);
  /** A search of the jobs for finding new ones (in the user's own lists the words only narrow his list). */
  const isSearching = () => hasSearchWord($('#q').value) && !isOwnList();

  /** The request for the current filters. record: this search is finished, count it for the backlog (finishSearch). */
  function jobQuery(record) {
    const p = new URLSearchParams({
      status: jobs.status, where: jobs.where, minScore: $('#minScore').value, source: $('#source').value, foundBy: jobs.foundBy,
      days: jobs.foundBy ? '0' : $('#days').value, q: $('#q').value.trim(), sort: $('#sort').value,
      page: String(jobsPager.page), size: String(jobsPager.size),
    });
    if (chosenLocation()) p.set('location', chosenLocation());
    if ($('#exp').value) p.set('exp', $('#exp').value);
    if ($('#type').value) p.set('type', $('#type').value);
    // Opened from a count on the Companies page: exactly that company's jobs, any date
    const cf = jobs.companyFilter;
    if (cf) {
      for (const n of cf.names) p.append('company', n);
      p.set('mode', cf.matching ? 'skills' : 'all');
      p.set('days', '0');
    } else if (isSearching() && jobs.onlyMySkills) {
      p.set('mode', 'skills');               // "Only jobs that match my skills" under a search
    }
    if (isSearching() && jobs.descriptions) p.set('desc', '1');   // "Also search job descriptions"
    if (record) p.set('record', '1');
    return p;
  }

  /** Loads the pager's current page of jobs; record: see jobQuery. */
  async function loadJobs({ record = false } = {}) {
    const myReq = ++jobs.req;              // a newer request always wins (no stale results)
    showFiltersForList();
    const q = $('#q').value.trim();
    setLoading(true);
    try {
      const data = await api(viewAsUrl('/api/jobs?' + jobQuery(record)));
      if (myReq !== jobs.req) return;
      const sameJobs = jobs.shownQ === q && sameIds(data.items);
      jobs.shownQ = q;
      $('#jobsSubtitle').textContent = jobsSubtitle(data);
      showActiveFilters(data);
      showSearchNote(data, q);
      jobsPager.show(data);
      if (sameJobs) return;                // the finished search found what the list shows: keep the cards as they are
      $('#jobs').replaceChildren(...data.items.map(jobCard));
      if (data.total === 0) $('#jobs').append(empty(emptyJobsTitle(data), emptyJobsHint(data)));
    } catch (err) { if (myReq === jobs.req) toast('Could not load jobs: ' + err.message); }
    finally { if (myReq === jobs.req) setLoading(false); }
  }

  /** The list while its jobs load: dimmed, "Loading jobs…" in the subtitle, aria-busy for screen readers. */
  function setLoading(on) {
    $('#jobs').classList.toggle('loading', on);
    $('#jobs').setAttribute('aria-busy', String(on));
    if (on) $('#jobsSubtitle').textContent = 'Loading jobs…';
  }

  /** True when the cards on the page are exactly these jobs, in this order. */
  function sameIds(items) {
    const shown = $$('#jobs [data-id]').map(card => card.dataset.id);
    return shown.length > 0 && shown.length === items.length && items.every((job, i) => String(job.id) === shown[i]);
  }

  /** "12 jobs matching your skills", "3 jobs saved · ...", "40 jobs for “java”" ... */
  function jobsSubtitle(data) {
    const count = data.total + ' job' + (data.total === 1 ? '' : 's');
    if (isOwnList()) return count + ' ' + OWN_LISTS[jobs.status] + ' · the score, skill and date filters do not apply here';
    if ((data.searchTerms || []).length) return count + ' for “' + $('#q').value.trim() + '”';
    if (data.skillMode) return count + (state.viewAs ? ' matching ' + state.viewAs.name + '\'s skills' : ' matching your skills');
    if (isAdminsOwnView()) return count + ' (every job collected: the admin\'s list is not narrowed to skills)';
    return count + ' (general search: everything collected)';
  }

  /**
   * The score and date filters do not apply to the user's own lists, nor to a search (it shows every job that has
   * its words), so they are greyed out meanwhile.
   */
  function showFiltersForList() {
    const off = isOwnList() || isSearching();
    const why = isOwnList() ? 'Your own lists show every job you put there'
      : 'A search shows every job that has its words: your score only sorts them';
    for (const filter of [$('#minScore'), $('#days')]) {
      filter.disabled = off;
      filter.title = off ? why : (filter.id === 'days' ? 'Found within' : '');
    }
  }

  /** Marks one of the list buttons above the jobs as chosen (ACTIVE, NEW, SAVED, ...). */
  function selectList(name) {
    jobs.status = name;
    $$('#statusSeg button').forEach(b => b.classList.toggle('on', b.dataset.s === name));
  }

  /** The user picks a place: a score and date still at the old place's defaults follow the new place's (isRegionAbroad). */
  function changePlace(name) {
    const scoreWasDefault = $('#minScore').value === defaultMinScore();
    const daysWereDefault = $('#days').value === defaultDays();
    selectPlace(name);
    if (scoreWasDefault) { $('#minScore').value = defaultMinScore(); $('#minScoreOut').textContent = $('#minScore').value; }
    if (daysWereDefault) $('#days').value = defaultDays();
  }

  /** Marks one of the "Where" buttons as chosen (india, remote, international, all, or a region of the server). */
  function selectPlace(name) {
    jobs.where = name;
    $$('#whereSeg button').forEach(b => {
      b.classList.toggle('on', b.dataset.w === name);
      b.setAttribute('aria-pressed', String(b.dataset.w === name));
    });
  }

  /** Puts a city into the Location filter: one of the list (in any case), or else "Another city…" with the text. */
  function setLocation(text) {
    const city = text.trim();
    const listed = [...$('#loc').options].find(o => o.value && o.value !== OTHER_CITY && o.value.toLowerCase() === city.toLowerCase());
    $('#loc').value = listed ? listed.value : city ? OTHER_CITY : '';
    $('#locOther').value = listed ? '' : city;
    $('#locOther').classList.toggle('hidden', $('#loc').value !== OTHER_CITY);
  }

  /** The city of the Location filter, or '' for any place. */
  function chosenLocation() {
    return $('#loc').value === OTHER_CITY ? $('#locOther').value.trim() : $('#loc').value;
  }

  // ================================================================ "Where": the regions of the server
  /**
   * The Where buttons from GET /api/site/regions (web/RegionsController): [{ key, label }, ...], India first, then
   * Remote, the admin's regions abroad (Europe, USA, Middle East, Japan, ...) and All. India is the default. When the
   * list cannot be read, the page's own buttons stay; a place of the address the list does not have falls back to India.
   */
  async function loadRegions() {
    let regions;
    try { regions = await api('/api/site/regions'); } catch { return; }
    const list = (Array.isArray(regions) ? regions : []).filter(r => r && r.key && r.label);
    if (!list.length) return;
    list.sort((a, b) => (b.key === DEFAULT_PLACE) - (a.key === DEFAULT_PLACE));     // India first, whatever comes
    places.clear();
    for (const r of list) places.set(r.key, r.label);
    $('#whereSeg').replaceChildren(...list.map(r => el('button', { type: 'button', 'data-w': r.key, text: r.label })));
  }

  // ================================================================ the filters in use, as chips
  /**
   * One chip per filter that is not at its default: the search words, the Location (as the server understood it,
   * e.g. "bangalore" -> Bengaluru), the Where switch, Experience, Job type, the source, "Only my skills" under a
   * search, and the score and date filters of the lists for finding jobs. The × of a chip sets that filter back to
   * its default and loads the list again.
   */
  function showActiveFilters(data) {
    const chips = [];
    const q = $('#q').value.trim();
    if (q) chips.push(filterChip('Search: ' + q, () => { $('#q').value = ''; }, alsoFindsTitle(data)));
    if (data.location) chips.push(filterChip('Location: ' + data.location, () => setLocation(''), locationTitle(data)));
    if (jobs.where !== DEFAULT_PLACE) chips.push(filterChip('Where: ' + (places.get(jobs.where) || cap(jobs.where)), () => changePlace(DEFAULT_PLACE)));
    if ($('#exp').value) chips.push(filterChip('Experience: ' + $('#exp').selectedOptions[0].text, () => { $('#exp').value = ''; }));
    if ($('#type').value) chips.push(filterChip('Job type: ' + $('#type').selectedOptions[0].text, () => { $('#type').value = ''; }));
    if ($('#source').value) chips.push(filterChip('Source: ' + $('#source').value, () => { $('#source').value = ''; }));
    if (isSearching() && jobs.onlyMySkills && !jobs.companyFilter) {
      chips.push(filterChip('Only my skills', () => { jobs.onlyMySkills = false; }));
    }
    if (!isOwnList() && !isSearching() && $('#minScore').value !== defaultMinScore()) {
      chips.push(filterChip('Min score: ' + $('#minScore').value, () => {
        $('#minScore').value = defaultMinScore();
        $('#minScoreOut').textContent = $('#minScore').value;
      }));
    }
    if (!isOwnList() && !isSearching() && $('#days').value !== defaultDays()) {
      chips.push(filterChip('Found: ' + $('#days').selectedOptions[0].text, () => { $('#days').value = defaultDays(); }));
    }
    $('#activeFilters').replaceChildren(...chips);
  }

  /** "Also finds: intern, trainee, apprentice · Bengaluru": the other names the server looked for, per word. */
  function alsoFindsTitle(data) {
    const others = (data.searchTerms || []).flatMap(t => t.alsoFinds || []);
    return others.length ? 'Also finds: ' + others.join(', ') : null;
  }

  /** "Also finds: Bangalore" for a city with other names. */
  function locationTitle(data) {
    const others = (data.locationNames || []).filter(n => n !== data.location.toLowerCase());
    return others.length ? 'Also finds: ' + others.join(', ') : null;
  }

  function filterChip(label, clear, title) {
    const remove = el('button', { type: 'button', 'aria-label': 'Remove the filter ' + label, title: 'Remove', text: '×' });
    remove.addEventListener('click', () => { clear(); reloadJobs(); });
    return el('span', { class: 'chip filter-chip', title }, el('span', { text: label }), remove);
  }

  // ================================================================ the search's note
  /**
   * Under a search: "Showing every job for 'java internship'; your skills only sort them · Only jobs that match my
   * skills" (or the other way round once narrowed), and what the search backlog does for it (backlogNote).
   */
  function showSearchNote(data, q) {
    const note = $('#searchNote');
    const searched = (data.searchTerms || []).length > 0 && !isOwnList();
    const parts = [];
    if (searched && !jobs.companyFilter) parts.push(...everyJobNote(data, q), ...descriptionNote(data));
    const backlog = searched ? backlogNote(data.searchStatus) : null;
    if (backlog) parts.push(backlog);
    note.replaceChildren(...parts);
    note.classList.toggle('hidden', !parts.length);
  }

  /**
   * The search in the backlog (searchStatus of GET /api/jobs, search.SearchLogService.SearchStatus: queued, query,
   * status, nextExploreAt, lastFetchedAt). WAITING: more job sites are searched for it soon; FETCHED: when they
   * were; FAILED: nothing to say here (the admin sees it in the backlog).
   */
  function backlogNote(status) {
    if (!status || !status.queued) return null;
    const what = '“' + (status.query || $('#q').value.trim()) + '”';
    if (status.status === 'WAITING') {
      return el('span', { class: 'backlog', text: 'We are searching more job sites for ' + what + '; new jobs appear here '
        + whenNewJobsAppear(status.nextExploreAt) + '.' });
    }
    if (status.status === 'FETCHED' && status.lastFetchedAt) {
      return el('span', { class: 'muted', text: 'More job sites were searched for ' + what + ' (' + clockOf(status.lastFetchedAt) + ').' });
    }
    return null;
  }

  const BACKLOG_SOON_MINUTES = 30;          // "within about 30 minutes" while the next backlog search is that close

  /** "within about 30 minutes", or "after about 14:30" when the next backlog search is later than that. */
  function whenNewJobsAppear(nextExploreAt) {
    const minutes = nextExploreAt ? (new Date(nextExploreAt).getTime() - Date.now()) / 60000 : null;
    if (minutes == null || minutes <= BACKLOG_SOON_MINUTES) return 'within about ' + BACKLOG_SOON_MINUTES + ' minutes';
    return 'after about ' + clockOf(nextExploreAt);
  }

  /** "14:05" today, otherwise "29 Dec 2026, 14:05". */
  function clockOf(iso) {
    const at = new Date(iso);
    const time = at.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    return at.toDateString() === new Date().toDateString() ? time : day(iso) + ', ' + time;
  }

  function everyJobNote(data, q) {
    if (isAdminsOwnView()) return [el('span', { text: 'Showing every job for “' + q + '”.' })];
    if (data.skillMode) {
      return [el('span', { text: 'Showing the jobs for “' + q + '” that match your skills.' }),
        noteButton('Show every job for this search', false)];
    }
    return [el('span', { text: 'Showing every job for “' + q + '”; your skills only sort them.' }),
      noteButton('Only jobs that match my skills', true)];
  }

  /**
   * A search that names a company ("Acme Tech") shows that company's jobs first and leaves the descriptions out
   * (companyNamed of GET /api/jobs): every posting that only mentions the name is not one of its jobs. A button
   * puts the descriptions back; when nothing else had the words they were searched anyway (descriptionFallback).
   */
  function descriptionNote(data) {
    if (data.descriptionFallback) {
      return [el('span', { text: ' No job title or company has these words: showing the jobs whose description mentions them.' })];
    }
    if (!data.companyNamed) return [];
    if (data.descriptions) {
      return [el('span', { text: ' Job descriptions searched too.' }), descriptionButton('Only this company and job titles', false)];
    }
    return [el('span', { text: ' The jobs of companies with this name come first; job descriptions are not searched.' }),
      descriptionButton('Also search job descriptions', true)];
  }

  function descriptionButton(text, on) {
    return el('button', { type: 'button', class: 'link-btn', text, onclick: () => { jobs.descriptions = on; reloadJobs(); } });
  }

  function noteButton(text, onlyMine) {
    return el('button', { type: 'button', class: 'link-btn', text, onclick: () => { jobs.onlyMySkills = onlyMine; reloadJobs(); } });
  }

  // ================================================================ when nothing is found
  function emptyJobsTitle(data) {
    if (isOwnList()) return 'Nothing here yet';
    if ((data.searchTerms || []).length) return 'No job has all of these words yet';
    return 'No jobs for these filters yet';
  }

  function emptyJobsHint(data) {
    if (isOwnList()) return emptyOwnListHint();
    if (jobs.foundBy) return 'The search may still be running, or nothing matched. Try "Show all jobs".';
    if ((data.searchTerms || []).length) {
      return 'Try fewer or other words, check the spelling, set "Where" to All, or clear Experience and Job type.';
    }
    if (isAdminsOwnView()) return 'Press "Refresh all", lower the minimum score or widen "Found within".';
    if (jobs.hasSkills === false) return 'Pick your skills above, or switch "Match my skills" off to see every job.';
    if (isRegionAbroad()) {
      return 'No job here names one of your skills yet. Switch "Match my skills" off to see every job in '
        + (places.get(jobs.where) || 'this region') + ', or tick it in Profile → "Where I want to work".';
    }
    return 'Lower the minimum score, widen "Found within", or switch "Match my skills" off.';
  }

  function emptyOwnListHint() {
    if (state.viewAs) return state.viewAs.name + ' has no job in this list.';
    if (jobs.status === 'SAVED') return 'Press "☆ Save" on a job to keep it here.';
    if (jobs.status === 'HIDDEN') return 'Jobs you hide wait here; "Unhide" puts one back in your list.';
    return 'Pick the stage in a job\'s list, or press "Apply" on it.';
  }

  /** A filter or the search changed: back to the first page, into the address, then load. */
  function reloadJobs(push = true, options = {}) {
    jobsPager.reset();
    writeAddress(push);
    loadJobs(options);
  }

  let typingTimer;
  /** Loads the list once the user stops typing in the "Another city" box (one request instead of one per key). */
  function loadJobsSoon() {
    clearTimeout(typingTimer);
    typingTimer = setTimeout(() => reloadJobs(false), TYPING_PAUSE_MS);
  }

  // ================================================================ the search box
  // The list follows the box once typing pauses (SEARCH_PAUSE_MS). Only a finished search is sent with record=1, and
  // only that one counts for the search backlog (the server logs it): Enter, the Search button, or no typing for
  // FINISHED_PAUSE_MS. Never one per key: "p", "py", "pyt" ... on the way to "python developer" are not searches.
  const searchTimers = { pause: null, finished: null };
  let lastRecorded = '';

  function searchTyped() {
    jobs.descriptions = false;             // a new search starts precise (descriptionNote)
    clearTimeout(searchTimers.pause);
    clearTimeout(searchTimers.finished);
    searchTimers.pause = setTimeout(() => reloadJobs(false), SEARCH_PAUSE_MS);
    searchTimers.finished = setTimeout(finishSearch, FINISHED_PAUSE_MS);
  }

  /** The search is finished: load it (once) with record=1, unless this very search was counted already. */
  function finishSearch() {
    clearTimeout(searchTimers.pause);
    clearTimeout(searchTimers.finished);
    const q = $('#q').value.trim();
    const record = hasSearchWord(q) && q !== lastRecorded;
    if (!record && q === jobs.shownQ) return;          // the list already shows it and there is nothing to count
    if (record) lastRecorded = q;
    reloadJobs(true, { record });
  }

  $('#q').addEventListener('input', searchTyped);
  // Enter or the Search button finishes the search at once
  $('#searchForm').addEventListener('submit', e => { e.preventDefault(); finishSearch(); });

  // ================================================================ the other filters
  $$('#statusSeg button').forEach(b => b.addEventListener('click', () => {
    selectList(b.dataset.s);
    reloadJobs();
  }));
  // The Where buttons can be replaced (loadRegions): one listener on their box serves the new ones too
  $('#whereSeg').addEventListener('click', e => {
    const button = e.target.closest('button[data-w]');
    if (!button) return;
    changePlace(button.dataset.w);
    reloadJobs();
  });
  ['#days', '#source', '#sort', '#exp', '#type'].forEach(s => $(s).addEventListener('change', () => reloadJobs()));
  // "Another city…" opens the box for the city; the list waits until something is typed there
  $('#loc').addEventListener('change', () => {
    const other = $('#loc').value === OTHER_CITY;
    $('#locOther').classList.toggle('hidden', !other);
    if (other) { $('#locOther').focus(); if (!$('#locOther').value.trim()) return; }
    reloadJobs();
  });
  $('#locOther').addEventListener('input', loadJobsSoon);
  $('#minScore').addEventListener('input', () => { $('#minScoreOut').textContent = $('#minScore').value; });
  $('#minScore').addEventListener('change', () => reloadJobs());

  // ================================================================ banners: "Find jobs" results, one company
  function showFoundBanner(searching) {
    const b = $('#foundBanner');
    if (jobs.companyFilter) {
      b.replaceChildren(
        el('span', {}, 'Showing ', jobs.companyFilter.matching ? 'jobs matching your skills' : 'all open jobs', ' at ',
          el('b', { text: jobs.companyFilter.label })),
        el('button', { class: 'btn small', text: 'Show all jobs', onclick: () => { jobs.companyFilter = null; showFoundBanner(); reloadJobs(); } }));
      b.classList.remove('hidden');
      return;
    }
    if (!jobs.foundBy) { b.classList.add('hidden'); return; }
    b.replaceChildren(
      el('span', {}, searching ? 'Searching for ' : 'Showing results for ', el('b', { text: '"' + jobs.foundBy + '"' }),
        searching ? '… (this can take a few minutes)' : ''),
      el('button', { class: 'btn small', text: 'Show all jobs', onclick: () => { jobs.foundBy = ''; showFoundBanner(); reloadJobs(); } }));
    b.classList.remove('hidden');
  }

  // ================================================================ the admin's "Find jobs": every source, now
  const findForm = $('#findForm');
  if (findForm) {
    findForm.addEventListener('submit', async e => {
      e.preventDefault();
      const term = $('#findTerm').value.trim();
      if (!term) return toast('Type a role or skill to search for');
      try {
        const r = await api('/api/explore', { method: 'POST', body: { terms: [term] } });
        if (!r.started) return toast('Another refresh is running — try again in a moment');
        jobs.foundBy = term.toLowerCase();
        jobs.companyFilter = null;
        showFoundBanner(true);
        toast('Searching every source for "' + term + '"… results appear as soon as it finishes');
        reloadJobs();
        pollSoon();
      } catch (err) { toast('Could not start the search: ' + err.message); }
    });
  }

  // ================================================================ "Match my skills" (a job seeker's own setting)
  const skillMode = $('#skillMode');
  if (skillMode) {
    skillMode.disabled = !!state.viewAs;               // a personal setting: read only during "View as"
    skillMode.addEventListener('change', async () => {
      const on = skillMode.checked;
      try {
        await api('/api/profile', { method: 'PUT', body: { skillMode: on } });
        jobs.skillMode = on;
        jobs.minScoreDefault = on ? DEFAULT_MIN_SCORE : 0;
        $('#minScore').value = defaultMinScore();
        $('#minScoreOut').textContent = $('#minScore').value;
        toast(on ? 'Showing jobs that match your skills' : 'General search: showing every job collected');
        reloadJobs();
      } catch (err) { toast('Could not switch: ' + err.message); skillMode.checked = !on; }
    });
  }

  // ================================================================ first steps: pick your skills
  // A new user has no skills yet, so no job can match him. This card offers common skills as chips (plus his own);
  // each one is saved with POST /api/skills and the jobs are matched again. The admin chooses the chips in
  // Admin → Settings → Suggestions for job seekers: GET /api/site/settings gives each skill's name and other names.
  const picker = $('#skillPicker');

  /** The admin's skill chips, [{ name, aliases }]; none when they cannot be read ("Add your own" still works). */
  async function suggestedSkills() {
    try {
      const site = await api('/api/site/settings');
      return Array.isArray(site && site.skills) ? site.skills : [];
    } catch { return []; }
  }

  async function showSkillPicker(show) {
    jobs.hasSkills = !show;
    if (!picker) return;
    // The admin's job list is not matched to skills: his words are search words (Search page), no card for him
    picker.classList.toggle('hidden', !show || isAdmin());
    if (show && !picker.dataset.filled) {
      picker.dataset.filled = 'yes';            // once: a second call while the list loads adds nothing
      const skills = await suggestedSkills();
      $('#pickChips').prepend(...skills.map(s => pickChip(s.name, s.name, s.aliases || '', false)));
    }
  }

  function pickChip(label, name, aliases, pressed) {
    const chip = el('button', { type: 'button', class: 'pick', text: label, 'aria-pressed': String(pressed), 'data-name': name, 'data-aliases': aliases });
    chip.addEventListener('click', () => chip.setAttribute('aria-pressed', String(chip.getAttribute('aria-pressed') !== 'true')));
    return chip;
  }

  /** Turns the text of "Add your own" into a picked chip. False when the box is empty. */
  function addOwnSkillChip() {
    const input = $('#ownSkillForm').elements.ownSkill;
    const name = input.value.trim();
    if (!name) return false;
    $('#pickChips').append(pickChip(name, name, '', true));
    input.value = '';
    return true;
  }

  if (picker) {
    $('#ownSkillForm').addEventListener('submit', e => {
      e.preventDefault();
      if (!addOwnSkillChip()) toast('Type a skill first, e.g. Kafka');
    });
    $('#pickSave').addEventListener('click', async () => {
      addOwnSkillChip();                      // a skill typed in the box but not added yet counts too
      const chosen = $$('#pickChips .pick[aria-pressed="true"]');
      if (!chosen.length) return toast('Pick at least one skill');
      const button = $('#pickSave');
      button.disabled = true;
      try {
        for (const chip of chosen) {          // one skill per request, one after the other
          await api('/api/skills', { method: 'POST', body: {
            name: chip.dataset.name, aliases: chip.dataset.aliases, weight: NEW_SKILL_POINTS, core: true, searchable: true } });
        }
        showSkillPicker(false);
        toast('Saved ' + chosen.length + ' skill' + (chosen.length === 1 ? '' : 's') + ': showing the jobs that match');
        reloadJobs();
        setTimeout(loadJobs, RECHECK_AFTER_MS);
      } catch (err) { toast('Could not save your skills: ' + err.message); }
      finally { button.disabled = false; }
    });
  }

  // ================================================================ desktop alerts (frame.js shows them)
  const notify = $('#notify');
  if (notify) {
    notify.checked = localStorage.getItem('notify') === '1';
    notify.addEventListener('change', async () => {
      localStorage.setItem('notify', notify.checked ? '1' : '0');
      if (notify.checked && 'Notification' in window && Notification.permission !== 'granted') await Notification.requestPermission();
    });
  }

  // ================================================================ the status (frame.js): sources, switch, refresh
  function fillSourceFilter(sources) {
    const sel = $('#source');
    if (sel.dataset.filled) return;
    sel.dataset.filled = 'yes';
    const chosen = sel.value;
    // Job.source values (what a job's "via" says), grouped in a useful order
    const names = ['greenhouse', 'lever', 'ashby', 'workday', 'smartrecruiters', 'oracle', 'eightfold', 'amazon', 'successfactors', 'keka',
      'workable', 'recruitee', 'email:linkedin', 'email:naukri', 'email:indeed', 'email:application', 'rss', 'telegram-bot', 'paste',
      ...sources.map(s => s.name).filter(n => !['company-feeds', 'email-alerts', 'rss-feeds'].includes(n))];
    const present = new Set([...sel.options].map(o => o.value));
    for (const n of [...new Set(names)]) if (!present.has(n)) sel.append(el('option', { value: n, text: n }));
    sel.value = chosen;
  }

  document.addEventListener('jh:status', e => {
    const s = e.detail || {};
    fillSourceFilter(s.sources || []);
    if (skillMode && typeof s.skillMode === 'boolean' && jobs.skillMode !== s.skillMode) {
      jobs.skillMode = s.skillMode;
      skillMode.checked = s.skillMode;
    }
  });
  document.addEventListener('jh:refreshed', () => {
    if (jobs.foundBy) showFoundBanner(false);
    loadJobs();
  });

  // ================================================================ "Search on other portals" (job seekers)
  async function loadPortals() {
    const box = $('#portals');
    if (!box) return;
    try {
      const links = await api('/api/portals');
      box.replaceChildren(...links.map(l => el('div', { class: 'portal' }, link(l.url, l.portal), el('div', { class: 'term', text: '“' + l.term + '”' }))));
    } catch (err) { toast(err.message); }
  }

  // ================================================================ start
  // 1. the profile and skills (they decide the default minimum score and the "Pick your skills" card) and the
  // regions of the Where switch, 2. the filters of the address, 3. the jobs
  (async () => {
    const regions = loadRegions();
    try {
      const [p, skills] = await Promise.all([api(viewAsUrl('/api/profile')), api(viewAsUrl('/api/skills'))]);
      jobs.skillMode = p.skillMode;
      if (skillMode) skillMode.checked = p.skillMode;
      // No minimum score without skill matching, and the admin's own list is never matched to skills
      jobs.minScoreDefault = (!p.skillMode || isAdminsOwnView()) ? 0 : DEFAULT_MIN_SCORE;
      if (!state.viewAs) showSkillPicker(skills.length === 0);
    } catch { /* the status poll reports a server that cannot be reached */ }
    await regions;
    if (leavingForLogin) return;
    readAddress();
    loadJobs();
    loadPortals();
  })();
})();
