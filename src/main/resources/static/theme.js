// The colour theme: System (follows the computer's light/dark setting), Light or Dark, chosen with one button and
// remembered in this browser. Loaded in every page's <head> WITHOUT defer, so the chosen theme is set before the page
// is drawn (no white flash on a dark page). The stylesheets (css/app.css, auth.css) read <html data-theme="light|dark">;
// no attribute means "System".
(function () {
  'use strict';
  const STORAGE_KEY = 'jobhunter.theme';
  const CHOICES = ['system', 'light', 'dark'];
  const LABELS = { system: 'System', light: 'Light', dark: 'Dark' };
  const ICONS = { system: '◐', light: '☀', dark: '☾' };

  function saved() {
    try {
      const value = localStorage.getItem(STORAGE_KEY);
      return CHOICES.includes(value) ? value : 'system';
    } catch (e) {
      return 'system';   // storage blocked (private window): System
    }
  }

  function apply(choice) {
    if (choice === 'system') document.documentElement.removeAttribute('data-theme');
    else document.documentElement.setAttribute('data-theme', choice);
  }

  function remember(choice) {
    try { localStorage.setItem(STORAGE_KEY, choice); } catch (e) { /* the page still changes, only not remembered */ }
  }

  function showOn(button, choice) {
    const next = CHOICES[(CHOICES.indexOf(choice) + 1) % CHOICES.length];
    button.textContent = ICONS[choice] + ' ' + LABELS[choice];
    button.title = 'Theme: ' + LABELS[choice] + '. Click for ' + LABELS[next];
    button.setAttribute('aria-label', 'Colour theme: ' + LABELS[choice] + '. Change to ' + LABELS[next]);
  }

  function makeButton() {
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'theme-toggle';
    showOn(button, saved());
    button.addEventListener('click', () => {
      const choice = CHOICES[(CHOICES.indexOf(saved()) + 1) % CHOICES.length];
      remember(choice);
      apply(choice);
      document.querySelectorAll('.theme-toggle').forEach(b => showOn(b, choice));
    });
    return button;
  }

  // A page puts the button where it has a [data-theme-slot]; a page without one (the sign-in pages) gets it in a corner
  function placeButton() {
    const slots = document.querySelectorAll('[data-theme-slot]');
    if (slots.length) {
      slots.forEach(slot => slot.appendChild(makeButton()));
    } else {
      const corner = makeButton();
      corner.classList.add('theme-corner');
      document.body.appendChild(corner);
    }
  }

  apply(saved());
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', placeButton);
  else placeButton();
})();
