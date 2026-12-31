// Numbered pages for every list that can grow: Jobs, Applications, Contacts, HR directory, Companies, Company lists,
// and the admin's Users and Search backlog. The server sends one page at a time, always in the same shape:
//   { items: [...], total: 412, page: 1, size: 30, pages: 14 }        (page 0 is the first page)
// A pager remembers the page of its list (so the page is kept when you switch tabs) and draws
//   Showing 31–60 of 412 jobs                 ‹ Previous  1  2  3  …  14  Next ›
// Each list loads its own data; the pager only says which page to ask for:
//   const pager = JHPager.create({ size: 30, noun: 'jobs', onPage: loadJobs, scrollTo: list });
//   list.after(pager.element);
//   const data = await api('/api/jobs?page=' + pager.page + '&size=' + pager.size);   ...   pager.show(data);
//   a filter changed: pager.reset(), then load again (a new filter starts on the first page)
// Loaded on every signed-in page (templates/layout.html). A list whose page is in the address (/jobs?page=3) starts
// there with create({ page: 2, ... }) (0-based). Safety: text only through textContent, no inline handlers or styles (the strict
// Content-Security-Policy allows neither).
(() => {
  'use strict';

  const GAP = -1;              // in a page list: pages left out, drawn as "…"
  const NEIGHBOURS = 1;        // page numbers shown on each side of the current page

  /**
   * The page numbers (0-based) to draw: always the first and the last page, the current one and its neighbours,
   * and GAP where pages are left out. pageList(5, 14) → [0, GAP, 4, 5, 6, GAP, 13], drawn as "1 … 5 6 7 … 14".
   */
  function pageList(current, pages) {
    const out = [];
    let last = -1;                                   // the last page number added so far
    for (let number = 0; number < pages; number++) {
      const keep = number === 0 || number === pages - 1 || Math.abs(number - current) <= NEIGHBOURS;
      if (!keep) continue;
      if (number - last === 2) out.push(number - 1); // only one page left out: show its number instead of "…"
      else if (number - last > 2) out.push(GAP);
      out.push(number);
      last = number;
    }
    return out;
  }

  function make(tag, className, text) {
    const element = document.createElement(tag);
    if (className) element.className = className;
    if (text != null) element.textContent = text;
    return element;
  }

  /**
   * A pager for one list.
   * size: items per page (the list asks the server for that many); noun: what the list shows ("jobs");
   * onPage(page): load that page; scrollTo: the list, brought back into view after a page change;
   * page: the page to start on (0-based, e.g. from the address).
   */
  function create({ size = 30, noun = 'items', onPage, scrollTo = null, page: startPage = 0 }) {
    let page = Math.max(0, Number(startPage) || 0);
    let pages = 0;
    const info = make('span', 'pager-info');
    const buttons = make('div', 'pager-pages');
    const nav = make('nav', 'pager hidden');
    nav.setAttribute('aria-label', 'Pages of ' + noun);
    nav.append(info, buttons);
    if (scrollTo) scrollTo.classList.add('pager-top');

    function go(target) {
      if (target === page || target < 0 || target >= pages) return;
      page = target;
      // the user is at the bottom of the list: show the new page from its first row
      if (scrollTo && scrollTo.getBoundingClientRect().top < 0) scrollTo.scrollIntoView({ block: 'start' });
      onPage(page);
    }

    function button(text, target, label) {
      const pageButton = make('button', 'pager-btn', text);
      pageButton.type = 'button';
      pageButton.setAttribute('aria-label', label);
      pageButton.addEventListener('click', () => go(target));
      return pageButton;
    }

    function draw(total, pageSize, shown) {
      nav.classList.toggle('hidden', pages <= 1);        // one page: nothing to choose
      const from = page * pageSize + 1;
      const range = shown > 1 ? from + '–' + (from + shown - 1) : String(from);     // "31–60", or "31" for one item
      info.replaceChildren('Showing ', make('b', null, range), ' of ', make('b', null, String(total)), ' ' + noun);
      const previous = button('‹ Previous', page - 1, 'Previous page');
      previous.disabled = page === 0;
      const next = button('Next ›', page + 1, 'Next page');
      next.disabled = page >= pages - 1;
      const numbers = pageList(page, pages).map(number => {
        if (number === GAP) return make('span', 'pager-gap', '…');
        const numberButton = button(String(number + 1), number, 'Page ' + (number + 1));
        if (number === page) numberButton.setAttribute('aria-current', 'page');   // the page on screen
        return numberButton;
      });
      buttons.replaceChildren(previous, ...numbers, next);
    }

    /** Draws the pager for the page the server just sent (data = { items, total, page, size, pages }). */
    function show(data) {
      const total = Number(data && data.total) || 0;
      const pageSize = Number(data && data.size) || size;     // the server may have capped the size
      const shown = Array.isArray(data && data.items) ? data.items.length : 0;
      pages = Number(data && data.pages) || 0;
      page = Math.max(0, Number(data && data.page) || 0);     // the server's page number counts
      if (page > 0 && page >= pages) {                         // that page is gone (items were removed): show the last one
        page = Math.max(0, pages - 1);
        onPage(page);
        return;
      }
      draw(total, pageSize, shown);
    }

    return {
      element: nav,
      size,
      get page() { return page; },
      /** Back to the first page: call it when a filter or search changes. */
      reset() { page = 0; },
      show,
    };
  }

  window.JHPager = Object.freeze({ create, pageList, GAP });
})();
