# Job Hunter as a multi-page application: design

Status: **built** (2026-12-24, approved by the user the same day). The section "Build order" below is how it was built.

## Why change

Today the whole app is one page (`index.html`). `app.js` (about 1,000 lines) shows and hides 10 "views", and
`admin.js`, `contacts.js`, `research.js` and `preferences.js` add more views into the same page. It works, but:

- **No own address per screen.** You cannot bookmark "Applications", send someone a link to one job, or use the
  browser's Back button the way people expect.
- **The browser receives everything.** A visitor's browser gets the admin screens too (hidden with CSS, and refused
  by the server when used). A real platform never sends a page to someone who may not open it.
- **One big script.** Every screen is in one 1,000-line file, which is hard to read, test and explain.

A multi-page application fixes all three. **Every screen is its own page with its own address, and the server
decides who may open which page.**

## Technology (and why)

- **Spring MVC + Thymeleaf** renders the page frames on the server. This is the standard way Spring Boot builds
  multi-page sites, and easy to explain in an interview: a controller returns a template name, and Thymeleaf fills in
  the shared header, navigation and footer.
- **One shared layout** (`templates/layout.html`). Its fragments are the `<head>` (stylesheets), the header (logo,
  navigation for the role, account menu) and the footer (Privacy, Terms, Help). Every page includes them, so the
  header is written once.
- **The data still comes from the existing JSON APIs.** Each page has one small script (`/js/pages/jobs.js`,
  `/js/pages/applications.js`, ...) that reads its data from the API, as today. That keeps the page frames simple and
  the APIs unchanged.
- **Shared scripts:**
  - `/js/common/api.js`: `fetch` + the CSRF header + error handling.
  - `/js/common/ui.js`: small helpers such as `el()`, `toast()` and date formatting.
  - `/js/common/pager.js`: the existing pager.
- **The strict Content-Security-Policy stays.** There are no inline scripts; a page passes values to its script
  through `data-*` attributes.
- **Filters live in the address**, e.g. `/jobs?q=java&where=remote&page=2`. Back, refresh and bookmarks all work.
- **Page controllers contain no business logic.** They only pick the template and add the user's name and role.
  Grouped by area:

  | Controller | Pages |
  |---|---|
  | `web/pages/PublicPages` | `/`, `/privacy`, `/terms`, `/help` |
  | `SeekerPages` | the job seeker's pages |
  | `AdminPages` | `/admin/**` |
  | `AccountPages` | `/account`, `/account/security` |
- **The server guards every page** (`SecurityConfig` URL rules):

  | Who | What happens |
  |---|---|
  | A visitor opening `/admin/**` | gets the 403 page |
  | The admin opening a job-seeker page | is sent to `/admin`, because the admin does not apply |
  | Anyone | can open the public pages |

  Real error pages cover 403, 404 and 500.

## Page map

**Public:**
- `/` is the landing page. It explains what Job Hunter is, how it works and how your data is protected, with Sign
  in / Create account. Signed-in users go straight to their home.
- The account pages: `/login`, `/register`, `/forgot-password`, `/reset-password`, `/verify-email`, `/setup`
  (first admin only).
- `/privacy`, `/terms`, `/help`.

**Job seeker (VISITOR):**

| Page | What it shows |
|---|---|
| `/home` | New matches since the last visit, follow-ups due today, the application pipeline at a glance |
| `/jobs` | Search and filters (skills match, where: India / Remote / International, experience, job type, date) |
| `/jobs/{id}` | **The job's own page** (new): the full description, why it matches you (which of your skills), the company card (careers page, LinkedIn), the actions (Save, Mark applied, notes, linked HR contacts) and similar jobs |
| `/saved` | The saved jobs (independent of applying) |
| `/applications` | The application pipeline: Applied → Assessment → Interview → Offer / Rejected, with history |
| `/companies` | The company directory (1,000+ companies, careers and LinkedIn links, open jobs per company) |
| `/hr-directory` | The approved public HR contacts |
| `/contacts` | My own private contacts and follow-ups |
| `/profile` | Skills, "What jobs do you want?", experience, education |
| `/account` and `/account/security` | Name, e-mail, password, 2-step verification, devices, sign-in history |

**Admin (runs the platform, does not apply):**

| Page | What it shows |
|---|---|
| `/admin` | Overview |
| `/admin/users` | Approvals, invites, lock/unlock, reset password, View as |
| `/admin/jobs` | All jobs, closed jobs, removing a bad posting |
| `/admin/sources` | Mailboxes, Telegram bot, RSS channels, Paste, all sources and their health |
| `/admin/companies` | Workbook import and careers-page discovery progress |
| `/admin/hr-approvals` | Suggested contacts waiting for approval |
| `/admin/search` | The search backlog and the platform search words |
| `/admin/settings` | The refresh schedule and the sign-up mode |
| `/admin/security` | The sign-in log and locked accounts |
| `/account` and `/account/security` | As for a job seeker |

## Where today's views go

| Today (`data-view` in index.html) | New page |
|---|---|
| jobs | `/jobs` (+ the new `/jobs/{id}`), `/admin/jobs` for the admin |
| applications | `/applications` (+ `/saved`) |
| skills (+ preferences card) | `/profile` (job seeker), `/admin/search` "search words" (admin) |
| mail, channels, sources, paste | `/admin/sources` |
| companies (+ company lists) | `/companies`, `/admin/companies` |
| portals | `/jobs` ("Search on other portals" box) |
| help | `/help` |
| contacts tab, HR directory | `/contacts`, `/hr-directory`, `/admin/hr-approvals` |
| admin views (users, settings, backlog, overview) | `/admin/...` |

## Build order (one builder at a time, light on the laptop)

1. **Frame:**
   - Thymeleaf, the layout, the page controllers, the URL rules, the error pages, the landing page and the
     Privacy/Terms pages;
   - `/` redirects by role.
   - No feature changes yet: the old page stays reachable until step 3.
2. **Move the screens one at a time**, keeping their scripts but splitting `app.js` into page scripts:
   - Jobs and the new job page
   - Saved and Applications
   - Profile
   - Contacts and HR directory
   - Companies
   - The admin pages
   - Account
3. **Remove the old single page** once every screen has moved.
4. **Tests:**
   - a MockMvc page-access matrix (who may open which page, anonymous / visitor / admin);
   - the existing API tests;
   - one real-browser pass at the end.
