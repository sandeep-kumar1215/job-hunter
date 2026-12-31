# How Job Hunter works

A guided tour of the code, written for the project's owner. Read it once from top to bottom; after that, use it as a
map. Every class, method, setting and test named here exists in the code (checked on 23 December 2026), except where
the marker below says otherwise:

- **(planned)**: a later step. Not in the code yet.

The multi-user version is built: accounts and roles, per-user data, job preferences for any field, the Admin tab
(overview, users and "View as", the refresh schedule, the search backlog, HR-directory approvals) and paging for every
list.

The links open the files from this `docs/` folder. The coding rules the code follows are in
[CODING-STYLE.md](CODING-STYLE.md). How to use the app is in
[USER-GUIDE.md](USER-GUIDE.md).

**Contents**

1. [The big picture](#1-the-big-picture)
2. [The life of a request: opening the Jobs list](#2-the-life-of-a-request-opening-the-jobs-list)
3. [The life of a job: from a careers feed to your screen](#3-the-life-of-a-job-from-a-careers-feed-to-your-screen)
4. [The packages](#4-the-packages)
5. [Security](#5-security)
6. [Background work](#6-background-work)
7. [Data model](#7-data-model)
8. [Testing](#8-testing)
9. [Where to start reading](#9-where-to-start-reading)

---

## 1. The big picture

1. Job Hunter is **one Spring Boot application** (Java 21, Spring Boot 4.2.1). It serves a JSON API and a
   multi-page website on `http://localhost:8080`: every screen is its own page (Thymeleaf templates), and each
   page has one small script that reads its data from the API (see "Pages" below).
2. It collects job openings from **legal sources only**: companies' own careers systems (Greenhouse, Lever, Workday,
   Phenom and 21 more), public job APIs, RSS feeds, job-alert e-mails, your own Telegram bot, and text you paste.
3. Every source turns what it reads into the same small record, `RawJob`.
4. `IngestService` cleans each link, finds duplicates and stores every job **once**, in a shared catalogue (table `job`).
5. `MatchService` scores each job from 0 to 100 **for each user** with plain rules (title, skills, experience, place,
   freshness, and the job preferences he set: target roles, level, words to avoid, ...). There is no AI.
6. Each user's score lives in `job_match`; his own application stage, his saved / hidden flags and his notes live in
   `user_job`. The `job` table stays shared.
7. A **cron schedule** refreshes every source (`RefreshService`): every 4 hours by default, and the admin can change it
   in Admin → Settings without a restart. At start-up the app catches up when the data is old. Searches of the whole
   Jobs list that found few jobs wait in a **search backlog**, and every scheduled refresh also searches the job sites
   for the most wanted of them.
8. **Application e-mails** (received, test, interview, rejection, offer) move the user's applications forward
   (`StatusClassifier`, then `ApplicationTracker`).
9. Two roles: the **ADMIN** manages sources and users and can see everybody's data; a **VISITOR** sees jobs ranked by
   his own skills and keeps his own applications, notes and contacts. The admin runs the platform and does not apply
   for jobs: saving, hiding, application stages, notes on jobs and application steps answer him 403
   (`web.ApplicantOnly`); to apply he uses a visitor account.
10. Data lives in **H2** (a file in `data/`, zero setup) or **PostgreSQL** (on this PC, set in your private `local.yml`).
    The code uses standard JPA only, so both work.

### The parts and how they talk

```mermaid
flowchart TB
    subgraph Requests["1. Requests: a user clicks something"]
        direction LR
        UI["Browser pages<br/>Thymeleaf templates + js/pages/*.js"] -->|"JSON over HTTP<br/>session cookie + CSRF header"| WEB["REST controllers<br/>web, security, contacts, research, admin, search"]
        WEB --> SVC["Services<br/>UserJobService, ProfileService, ContactService ..."]
        SVC --> REPO["Spring Data repositories<br/>JobRepository, JobMatchRepository ..."]
    end
    subgraph Collect["2. Collecting jobs: on the admin's schedule (every 4 hours by default)"]
        direction LR
        SCHED["RefreshService<br/>cron schedule"] --> SOURCES["JobSource beans<br/>company feeds, job APIs, RSS, Telegram bot ..."]
        SOURCES -->|"list of RawJob"| INGEST["IngestService<br/>clean link, find duplicate, store"]
        INGEST --> MATCH["JobMatchService + MatchService<br/>score for every user"]
    end
    subgraph Mail["3. Mailboxes: part of every refresh"]
        direction LR
        IMAP["EmailAlertSource<br/>read-only IMAP"] --> ALERT["AlertEmailParser<br/>job-alert mails"]
        IMAP --> STATUS["StatusClassifier<br/>application mails"]
        STATUS --> TRACK["ApplicationTracker<br/>status + timeline"]
    end
    REPO --> DB[("Database<br/>H2 or PostgreSQL")]
    INGEST -->|"job rows"| DB
    MATCH -->|"job_match rows"| DB
    ALERT -->|"list of RawJob"| INGEST
    TRACK -->|"user_job + application_event rows"| DB
```

The same in words, in case your viewer does not draw diagrams:

- **Requests:** browser → `LocalGuardFilter` → Spring Security → a `@RestController` → a service → a repository →
  database, and JSON back.
- **Collecting:** `RefreshService` (cron) → every `JobSource` → `IngestService` → `JobMatchService` / `MatchService` →
  `job` and `job_match` tables.
- **Mail:** `EmailAlertSource` (itself one of the job sources) → `AlertEmailParser` turns alert mails into jobs, and
  `StatusClassifier` → `ApplicationTracker` turns status mails into application steps.

### Pages

Every screen is its own page with its own address, and the server decides who may open which page
(design: `docs/MULTI-PAGE-DESIGN.md`).

- **Page controllers only name a template** (`web/pages`): `PublicPages` (`/`, `/privacy`, `/terms`, `/help`, `/contact`),
  `SeekerPages` (`/home`, `/jobs`, `/jobs/{id}`, `/saved`, `/applications`, `/companies`, `/hr-directory`, `/contacts`, `/profile`),
  `AdminPages` (`/admin`, `/admin/users`, `/admin/jobs`, `/admin/sources`, `/admin/companies`, `/admin/hr-approvals`, `/admin/search`, `/admin/settings`,
  and "View as": `/admin/view-as/{userId}/jobs` and the other job seeker pages, read only) and `AccountPages` (`/account`).
  `PageModel` (a `@ControllerAdvice` for these controllers only) adds who is signed in: name, initials, role.
- **One shared layout,** `templates/layout.html`: the fragments `head(title)`, `page(page, content, scripts)` (the navigation
  for the role, the account menu, the page, the footer and the shared scripts), `publicPage(content)`, `plainPage(content)`
  (error pages) and `siteFooter`. A job seeker's browser never receives the admin's links (`th:if`, not CSS).
- **The data still comes from the JSON APIs.** Every signed-in page loads `js/common/ui.js` (`el()`, `toast()`, dates),
  `api.js` (`api()` with the CSRF header; the role and user id come from `<body data-role data-user-id>`),
  `pager.js` and `frame.js` (navigation badges: the active applications, applied, test, interview or offer, the very
  count of the Applications page's "active" from `UserJobService.countActiveApplications`, and the follow-ups due; the
  admin's refresh state), then its own script in `js/pages/` and the
  parts it needs from `js/parts/` (job cards, contacts, company lists, preferences). The strict Content-Security-Policy
  stays: no inline scripts; a page passes values to its script in `data-*` attributes.
- **Filters live in the address:** `/jobs?q=java&where=europe&loc=Pune&exp=0-1&type=internship&list=APPLIED&page=2`
  (the Where buttons come from `GET /api/site/regions`, India first). `jobs.js` writes the address with
  `history.pushState` and reads it again on Back (`popstate`), so Back, refresh and bookmarks work. The filters in use
  show as chips under the filter row; a chip's × sets its filter back to the default.
- **One page, two audiences:** a job seeker's `/companies` (`seeker/companies.html`, `js/pages/company-directory.js`)
  is a plain directory; the admin's `/admin/companies` (`admin/companies.html`, `js/pages/companies.js`) keeps the
  technical table. The server decides what each gets, not the page: `GET /api/companies` answers a job seeker (and
  "View as") with `companies/DirectoryCompany` records only (name, industry, open jobs, careers and LinkedIn pages),
  built by `companies/CompanyDirectory` from ONE grouped count of the open jobs (`OpenJobCountRepository`), so the
  job system, read errors, notes and estimates never reach a visitor's browser (`CompanyDirectoryTest`).
- **Who may open what** (`SecurityConfig`): the public pages for everybody; a job seeker's page needs `VISITOR` and sends the
  admin to `/admin` (`SeekerPageDenied`: he runs the platform and does not apply); `/admin/**` needs `ADMIN` (a visitor
  gets the 403 page); signed out, every other page goes to `/login`. After a password reset `PasswordChangeFilter` sends every
  page to `/change-password`. `PageAccessTest` checks the whole table: nobody, a job seeker and the admin on every page.
- **Error pages:** `templates/error/403.html`, `404.html`, `500.html`, and `templates/error.html` for any other status. Spring
  Boot's error controller renders them; they show nothing about the user and no technical details.
- **The contact details in every footer** (Admin → Settings → Contact details): name, a short "about" line, e-mail, phone,
  WhatsApp, LinkedIn, Instagram, X, GitHub, YouTube and a website. `admin/SiteContactService` checks each value (e-mail
  and phone shapes, length limits, links `https://` only and on their own website: a LinkedIn link must be on
  linkedin.com) and saves it as an `AppSetting` (`site.contact.email`, ...); an empty box is removed and shown nowhere.
  The admin's form uses `GET`/`PUT /api/admin/site-contact` (admin only, CSRF like every change). The footer fragment
  `siteFooter` renders the filled ones on the server: `PageModel` adds `siteContact` to every page, `ErrorPageModel` to the
  error pages (it never fails: an error page must show even when the database is down). The view is kept in memory for a
  minute and replaced at once by a save. The sign-in pages are plain files, so `auth.js` and `two-step.js` read the same
  view from `GET /api/site/contact` (public, only the filled fields). The links are only ever `mailto:`, `tel:`, a
  WhatsApp chat (`https://wa.me/...`) or a checked `https://` address; web links open in a new tab with
  `rel="noopener noreferrer"`. The icons are one same-origin file, `/img/contact-icons.svg` (`<use href="...#linkedin">`),
  so the strict Content-Security-Policy stays. `/contact` shows the same details larger. Tests: `SiteContactTest`.
- **The site's own words and lists** (Admin → Settings → Site texts, Suggestions for job seekers, Cities):
  `admin/SiteSettingsService` saves them as `AppSetting` rows (`site.app-name`, `site.tagline`, `site.headline`,
  `site.subline`, `site.skills`, `site.roles`, `site.cities`); an empty box, or one that says just what the default says,
  saves nothing, so the default applies. The lists are one item per line, `name = other name, other name`;
  `util/NameLines` checks them and names the wrong line; a list holds at most 2000 characters, the size of one
  `AppSetting` value. `PageModel` and `ErrorPageModel` add `site` (the header's name
  and tagline, the `<title>`, the footer, the landing page's headline and sub-line) and `jobCities` (the Jobs page's
  Location `<select>`). The cities go to `userdata/CityNames`, which the Location filter reads from memory (a name in
  two cities belongs to the one with fewer names). The sign-in pages (`auth.js`, `two-step.js`: elements marked
  `data-site-text`), the "Pick your skills" chips (`jobs.js`) and the role ideas (`preferences.js`) read
  `GET /api/site/settings` (public: only these texts and lists). The admin's cards (`js/pages/admin-site-settings.js`)
  use `GET /api/admin/site-settings` and one `PUT` each (`/texts`, `/suggestions`, `/cities`; admin only, CSRF). Read
  again at most once a minute, replaced at once by a save. Tests: `SiteSettingsTest`, `AdminCitiesLocationFilterTest`,
  `NameLinesTest`.
- **A job's own page** `/jobs/{id}` reads `GET /api/jobs/{id}` (`web/JobDetailsController`): the job as the job list shows it,
  plus the full description, the company's careers and LinkedIn pages and the user's own timeline for it.

---

## 2. The life of a request: opening the Jobs list

This is everything that happens between "the Jobs tab opens" and "the job cards are on the screen".

### Step 1: the browser calls the API

[app.js](../src/main/resources/static/app.js) builds the query string from the filters and the current page
(`jobQuery()`) and calls `loadJobs()`:

```js
async function loadJobs() {
  const myReq = ++state.req;            // a newer request always wins (no stale results)
  try {
    const data = await api(viewAsUrl('/api/jobs?' + jobQuery()));
    if (myReq !== state.req) return;
```

The `myReq` counter matters when you type in the search box: an older, slower answer must never replace a newer one.
(Typing is also debounced: the list follows the search box once typing pauses for `SEARCH_PAUSE_MS = 400` ms, and only
a finished search, Enter, the Search button or `FINISHED_PAUSE_MS = 2500` ms without typing, is sent with `record=1`,
which logs it for the search backlog: `searchTyped()` and `finishSearch()` in `js/pages/jobs.js`.) `viewAsUrl` adds
`userId=` only while the admin is looking at another user's data ("View as", see section 5).

`api()` is a small wrapper around `fetch`:

```js
async function api(path, opts = {}) {
  const method = opts.method || 'GET';
  const headers = {};
  let body;
  // ... (while the admin's "View as" is on, a change to personal data stops here)
  if (method !== 'GET') headers['X-XSRF-TOKEN'] = await csrfToken();
  if (opts.file !== undefined) { body = opts.file; headers['Content-Type'] = 'application/octet-stream'; }
  else if (opts.body !== undefined) { body = JSON.stringify(opts.body); headers['Content-Type'] = 'application/json'; }
  const r = await fetch(path, { method, headers, body });
  if (isLoggedOut(r)) { goToLogin(); throw new Error('Please log in again'); }
```

Every change (not a GET) carries the CSRF token; a 401 sends the browser to `/login`; a 403 shows a visitor "Only the
admin can do that"; any other error throws the server's own `error` message, which the page shows in a toast.

The browser sends the session cookie by itself. That cookie is `HttpOnly` (page scripts cannot read it) and
`SameSite=Lax` (the browser leaves it out when another website's page sends a request to this app; only a plain link
you click carries it); see `server.servlet.session` in
[application.yml](../src/main/resources/application.yml).

### Step 2: the first gate, `LocalGuardFilter`

[LocalGuardFilter.java](../src/main/java/com/jobhunter/web/LocalGuardFilter.java) runs before everything else
(`@Order(Ordered.HIGHEST_PRECEDENCE)`). It answers only requests addressed to the app's own names, refuses changes
that a page of another site sent, and adds safety headers to every response:

```java
        String host = req.getHeader("Host");
        if (host == null || !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "Open the dashboard at http://localhost:" + port);
            return;
        }
        if (!READ_ONLY_METHODS.contains(req.getMethod()) && !isSentByThisApp(req.getHeader("Origin"))) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "Request refused: it was not sent by a page of this app");
            return;
        }
        res.setHeader("Referrer-Policy", REFERRER_POLICY);
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
```

`localhost`, `127.0.0.1` and `[::1]` with the server port always work; an online deployment adds its domain to
`jobhunter.allowed-hosts`. Our GET passes the Origin check without looking (it changes nothing). Section 5 explains
why both checks exist (DNS rebinding, and a backup for the CSRF token).

### Step 3: Spring Security

All rules are in [SecurityConfig.java](../src/main/java/com/jobhunter/security/SecurityConfig.java). For this GET
request the filters do, in order (the two filters of our own are placed with `addFilterAfter(..., CsrfFilter.class)`
and `addFilterBefore(..., AnonymousAuthenticationFilter.class)`):

1. **Who is this?** At login Spring saved the user's login in the HTTP session; it is loaded back now.
2. **CSRF:** a GET changes nothing, so it needs no token. The token is loaded anyway, so the `XSRF-TOKEN` cookie is
   always there for the next change (a POST, PATCH or DELETE).
3. **`FirstStartFilter`:** the admin exists already, so nothing happens. (Before the first admin exists, every page is
   sent to `/setup`.)
4. **"Keep me signed in":** only when the session has ended but the remember-me cookie is there, the user is logged
   in again from that cookie.
5. **`AccountCheckFilter`:** reads the account again. If the admin disabled it or changed its role, the session ends
   here and the request goes on as "not logged in".
6. **The URL rule:** `/api/jobs` is not admin-only, so `anyRequest().authenticated()` applies: any logged-in user.

If nobody is logged in, `JsonSecurityErrors` answers `401 {"error":"Please log in"}` and `api()` sends the browser to
`/login`.

### Step 4: the controller

[ApiController.java](../src/main/java/com/jobhunter/web/ApiController.java) only translates HTTP into a method call
and back:

```java
    @GetMapping("/jobs")
    public Map<String, Object> jobs(@RequestParam(defaultValue = "ACTIVE") String status,
                                    @RequestParam(defaultValue = "0") int minScore,
                                    // ... mode, source, foundBy, days, q, company, sort ...
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "50") int size,
                                    @RequestParam(required = false) Long userId) {
        Long viewer = currentUser.viewUserId(userId);
        // No control characters (PostgreSQL refuses a NUL); SearchWords makes each word's LIKE pattern safe itself
        String typed = SearchText.withoutControlCharacters(q);
        boolean relevantOnly = matchSkills(viewer, mode, JobFilter.isSearch(typed));
        JobFilter filter = JobFilter.of(status, minScore, relevantOnly, source, foundBy, days, typed, company, sort, where)
                .withLocation(location).withExperience(exp).withJobType(type);
        // A page number too large for the database query is the last one it can reach (an empty page, not an error)
        int pageNumber = PageResult.safePage(page, UserJobService.MAX_PAGE_SIZE);
        Page<JobRow> p = userJobs.page(viewer, filter, pageNumber, size);
        Optional<SearchLogService.SearchStatus> searchStatus = logSearch(viewer, q, filter, committed);
```

The search text becomes words (see "The search box" below); each word's LIKE pattern is escaped, so a search for
"50%" or "c_sharp" finds exactly that (`JobsSearchWildcardTest.percentAndUnderscoreInTheSearchAreLiteral`). A search
follows "Match my skills" only when the page asks for it (`mode=skills`): it shows every job that has its words
(`ApiController.matchSkills`). After the page is read, `logSearch` passes a
search of the whole job list that the user committed (`record=1`: Enter, the Search button or a pause in typing) to
the search log, which feeds the search backlog, and the answer gets the search's `searchStatus` when it is queued
there (section 6).

`currentUser.viewUserId(userId)` decides **whose** jobs page this is. A visitor always gets his own; only an admin
may pass `?userId=` to look at another user's data ("view as"). From
[CurrentUser.java](../src/main/java/com/jobhunter/security/CurrentUser.java):

```java
    public Long viewUserId(Long requestedUserId) {
        if (requestedUserId != null && isAdmin()) return requestedUserId;
        return id();
    }
```

[JobFilter.java](../src/main/java/com/jobhunter/userdata/JobFilter.java) turns the raw parameters into clean values:
the list (`ACTIVE` hides jobs you hid or were rejected for), "only jobs that fit my skills", the minimum score, the
words of the search box (`SearchWords.Term`s), and so on. The user's own lists (Saved, Hidden and every application
stage) show everything he put there: for them `JobFilter.of` switches "Match my skills", the minimum score and
"found within" off, because those filters are for finding new jobs (`JobsPageFiltersTest.theUsersOwnListsIgnoreTheSkillScoreAndDateFiltersButNotTheSearch`).
A search switches the minimum score and "found within" off too: it shows every open job that has its words. The search
text, the place switch, Location, Experience, Type, the source and the company filters still apply. The admin's own
list is never matched to skills (`ApiController.matchSkills`): he runs the platform and does not apply.

### Step 5: one query for the whole page

[UserJobService.page](../src/main/java/com/jobhunter/userdata/UserJobService.java) caps the page size
(`MAX_PAGE_SIZE = 200`) and calls `JobRepository.pageForUser`. Spring Data does not write that method: it comes from
[JobPageQueryImpl.java](../src/main/java/com/jobhunter/repo/JobPageQueryImpl.java), a small class of our own that
Spring Data adds to the repository (it finds the class by its name: the interface `JobPageQuery` plus `Impl`). The
class builds the JPQL from the filters the user switched on: the same `from` part every time, then one condition per
filter in use and nothing for the others:

```java
    private static final String FROM = """
             from Job j
             left join JobMatch m on m.jobId = j.id and m.userId = :userId
             left join UserJob u on u.jobId = j.id and u.userId = :userId
            """;
    private static final String SELECT_ROWS = "select new com.jobhunter.userdata.JobRow(j, m, u)";
```

```java
        // A job made from somebody's application e-mail ("Application at Acme") is listed only for that person
        c.add("(j.source <> 'email:application' or u.id is not null)");
        if (f.status() != null) addListCondition(c, f.status());   // u.saved = true, u.hidden = true or u.status = :status
        // ... activeOnly, relevantOnly ...
        if (f.minScore() > 0) c.add("m.score >= :minScore", "minScore", f.minScore());
        // ... source, foundBy, companies, since, the search box ...
```

How to read it:

- `job` is the shared catalogue. `JobMatch` (this user's score) and `UserJob` (this user's stage, saved and hidden
  flags, notes) are **left** joined: a job the user never touched has no `UserJob` row, and that simply means stage
  NEW, not saved, not hidden. A job not scored yet has no `JobMatch` row: score 0. That is what the `coalesce(...)`
  calls are for.
- Saved, Hidden and the stage are independent: an application the user saves or hides stays in Applied (and in
  Applications); Saved is `u.saved = true` whatever the stage (`savedHiddenAndTheStageAreIndependentListsOfTheSameJob`).
- The joins name the user (`m.userId = :userId`), so another user's rows can never appear.
- `select new com.jobhunter.userdata.JobRow(j, m, u)` builds one small record per row:
  [JobRow](../src/main/java/com/jobhunter/userdata/JobRow.java) holds the job, the match and the state, and answers
  `score()`, `status()`, `notes()` with the defaults above.
- Why build the text in Java instead of one fixed `@Query` with `(:x is null or ...)` for every filter? PostgreSQL
  keeps the plan of a statement that runs often and, after five runs, switches to one plan for any value. With a
  dozen optional conditions that plan guessed badly (measured: about twice as slow with 5,000 jobs). A query with
  only the filters in use is planned well by H2 and PostgreSQL alike. The values are still bound parameters
  (`:status`, `:minScore`); the small class `Conditions` keeps each condition together with its value
  (`JobsPageFiltersTest.theQueryContainsOnlyTheConditionsOfTheFiltersInUse`).
- The **Location** filter is one condition with one parameter per name of the city (`addLocationCondition`):
  `(lower(j.location) like :location0 escape '\' or lower(j.location) like :location1 escape '\')` with `%bengaluru%`
  and `%bangalore%`. `userdata/CityNames` knows the names (Delhi NCR = its eight towns); `JobFilter.withLocation`
  escapes `%`, `_` and `\` like the search box. Only the number of names shapes the query text, never what was typed
  (`JobsLocationFilterTest`, `CityNamesTest`).
- There is **one query for the rows of this page and one for the total**. The rows query gets the paging as offset and
  limit (`setFirstResult`, `setMaxResults`). The count goes through Spring's `PageableExecutionUtils.getPage`, which
  skips it when the page comes back with fewer rows than asked for: then it is the last page and the total is known
  (`JobsPageQueryTest.theJobsPageIsOneQueryPlusItsCountWithFiveThousandJobsAndThreeUsers`).

The SQL that Hibernate sends looks roughly like this (simplified; "Match my skills" with its minimum score of 40):

```sql
select j.*, m.*, u.*
from job j
left join job_match m on m.job_id = j.id and m.user_id = ?
left join user_job  u on u.job_id = j.id and u.user_id = ?
where (j.source <> 'email:application' or u.id is not null)
  and m.score >= ?
  -- ... one line for each other filter in use ...
order by m.score desc, j.first_seen desc, j.id desc
-- plus the database's LIMIT / OFFSET for the page
```

With a score filter every row has a score, so the plain `m.score` is used: the database can then read the best scores
straight from the (user, score) index and stop after one page. Without one, a job without a score row counts as 0
(`order by coalesce(m.score, 0) desc, ...`). The "Newest" sort puts `j.firstSeen desc` first.

The indexes that keep this fast are on the per-user tables: `ux_job_match (userId, jobId)` and
`ix_job_match_score (userId, score)` on `JobMatch`, `ux_user_job (userId, jobId)` on `UserJob`.
[JobsQuerySpeedTest](../src/test/java/com/jobhunter/userdata/JobsQuerySpeedTest.java) checks the page on 3,000 jobs.

### The search box: every word, its other names, every match

What a user types in the search box is not one text to find but words
([SearchWords](../src/main/java/com/jobhunter/userdata/SearchWords.java)); `JobPageQueryImpl.addSearchCondition`
turns them into one condition per word:

- **Every word must be found, each anywhere.** "java internship" lists the jobs that have *java* and *internship*, each
  in the title, the company, the place, the description or the user's matched skills. The whole text as one phrase
  found nothing although 109 open titles said "Java Developer Intern": that is why the search works this way.
- **Other names.** A word also finds its synonym group, edited in **Admin → Settings → Search synonyms**, one group per
  line: `intern = internship, interns, trainee, apprentice`
  ([SearchSynonyms](../src/main/java/com/jobhunter/userdata/SearchSynonyms.java), kept in memory like the cities;
  `admin/SearchSynonymsService` checks and saves the list). A plural also finds its singular ("developers" finds
  developer). Words that together are a name of a group count as one word ("machine learning" also finds ML). A word
  that names a city finds every name of the city (`CityNames`), in the place, title or company only: descriptions
  often list a company's other offices. A name that contains another one is left out ("intern" already finds
  "internship"), which saves tests.
- **Short words stand alone.** A word of 2 or 3 characters (ai, hr, qa, ml, c#, sql, aws) must be a whole word of the
  title, company, place or matched skills: inside other words it would find "maintain", "through", "html", "laws" or
  "Mumbai". The query turns the separating signs into spaces with `translate()` (the same in H2 and PostgreSQL) and
  looks for `% ai %`.
- **Signs and filler words do not count**: "java; spring!!" is java and spring; one-letter words and "in", "for",
  "jobs" ... are left out; c++, c#, .net, node.js and 50% keep their signs. Every name is a bound, LIKE-escaped
  parameter (`word0a0`, `word1w0`, ...): only the number of words and names shapes the query text, never what was
  typed.
- **A search shows every match.** With words in the box, the minimum score and "found within" do not apply
  (`JobFilter.of`), nor does "Match my skills" unless the page asks for it (`ApiController.matchSkills`): a student who
  searches "java internship" must see every Java internship. His score only sorts them, after the title: the more of
  the words a title has, the higher the job (`Conditions.titleRank`, `order by (case when ... then 1 else 0 end + ...)
  desc, score desc, ...`). The page says "Showing every job for "java internship"; your skills only sort them", with
  "Only jobs that match my skills" (`mode=skills`). The answer's `searchTerms` tell which other names each word found.
- **The backlog counts the same way.** Only a finished search is logged (`record=1`, see Step 1), and its stock is
  `JobPageQuery.countOpenForSearch`: the same words over every open job of every place.
- **Speed on PostgreSQL.** PostgreSQL keeps a long description compressed, so reading every description is what a
  search costs: about 2 s for 60,000 jobs (titles, companies and places: 20-90 ms). At the start,
  [JobTextIndexes](../src/main/java/com/jobhunter/repo/JobTextIndexes.java) makes a trigram index on
  `lower(description)` (the `pg_trgm` extension, PostgreSQL only, in the background, once); when it is ready each
  word's description tests go into a subquery the index answers, `j.id in (select t0.id from Job t0 where
  lower(t0.description) like ...)`: a rare word then takes about 0.1 s on 60,000 jobs, a word found in nearly every
  description about 1 s. Without the extension (it needs the database's owner) the log says so and the search reads the
  descriptions as before (`JobTextIndexesTest`).

Tests: `SearchWordsTest` (the words), `JobsSearchTest` (the query on the database, title first, every match),
`SearchSynonymsTest` (the admin's card, ADMIN only), `SearchLogTest.theStockCountsWhatThePageFinds...`.

### Step 6: the JSON answer

Back in the controller, `views()` turns each `JobRow` into a `JobView` record (the JSON shape of a job card):

```java
    List<JobView> views(Long userId, List<JobRow> rows) {
        Map<Long, Integer> counts = contactCounts(userId, rows);
        List<JobView> out = new ArrayList<>();
        for (JobRow row : rows) out.add(view(row, counts));
        return out;
    }
```

- The number of HR contacts per job comes from **one grouped query** for the whole page
  (`ContactService.countByJobIds`), not one query per card.
- The pay range and research rank shown on a card come from in-memory indexes (`CompanyService.lookup`,
  `ResearchService.forJob`), so they cost no query at all.

`PageResult.of(p).withItems(...)` turns the page into a `search.PageResult` (`items`, `total`, `page`, `size`,
`pages`: the shape most paged endpoints share), `toMap()` makes it a map, the controller adds `skillMode`, and Jackson
writes the map as JSON:

```json
{ "items": [ { "id": 981, "title": "Software Engineer - Java", "company": "Acme", "score": 94,
               "status": "NEW", "saved": false, "hidden": false, "skills": "java, spring boot", "contacts": 0,
               "...": "..." } ],
  "total": 412, "page": 0, "size": 30, "pages": 14, "skillMode": true }
```

(The numbers are an example.)

### Step 7: drawing the cards with `el()`

`jobCard(j)` in app.js builds each card with a tiny helper, `el(tag, attrs, ...kids)`:

```js
function el(tag, attrs = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v == null || v === false) continue;
    if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else if (k.startsWith('on') && typeof v === 'function') e.addEventListener(k.slice(2), v);
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const kid of kids.flat()) if (kid != null && kid !== false) e.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
  return e;
}
```

Text from job sources is only ever set with `textContent` (never `innerHTML`), so a job title like
`<img src=x onerror=...>` shows up as plain text. Links go through `safeHref`, which accepts only `http(s)://` and
`mailto:`. Under the list, a pager from [pager.js](../src/main/resources/static/pager.js) draws numbered pages
("Showing 31–60 of 412 jobs ‹ Previous 1 2 3 … 14 Next ›") and asks for the page you click. The other lists that can
grow (Applications, Contacts, HR directory, Companies, Company lists, and the Admin tab's users, search backlog and
HR-directory suggestions) use the same pager, and the server sends each of them one page at a time. The jobs, the HR
directory, the suggestions and the search backlog are paged by the database query; the smaller lists are read whole
and cut into pages on the server (`PageResult.ofList`), so the browser still gets only one page.

### How many queries was that?

A fixed handful, whatever the page size: the account check (`AccountCheckFilter`), the user's "Match my skills"
switch (only when the page did not send `mode`), the rows of the page, the total (when needed), and the contact
counts. A search typed in the box can add a few small ones for the search log, in a transaction of their own
(section 6). A list of 30 jobs never turns into 30 extra queries. (This is what
"no N+1 queries" means.)

---

## 3. The life of a job: from a careers feed to your screen

Let us follow one opening, "Software Engineer - Java" at a company whose careers site runs on Greenhouse.

### Step 1: the schedule starts a refresh

[RefreshService.java](../src/main/java/com/jobhunter/service/RefreshService.java) plans `scheduled()` on Spring's
`TaskScheduler` with the admin's cron (section 6 shows how):

```java
    public void scheduled() {
        boolean started = inBackground(() -> {
            runAll(null);
            exploreBacklog(backlog.dueForExplore(settings.backlogPerRefresh()), false);
        });
        if (!started) log.info("Scheduled refresh skipped: one is already running");
    }
```

`inBackground()` hands the work to a single background thread and returns at once. An `AtomicBoolean`
(`running.compareAndSet(false, true)`) makes sure two runs never happen at the same time: "Refresh all", "Find jobs"
and "Fetch now" go through the same gate. The sources run one after another; the quick ones first, the long
company-feed pass last. Then the scheduled refresh searches for the most wanted searches of the search backlog
(section 6).

### Step 2: the company feeds are read

[CompanyFeedSource.java](../src/main/java/com/jobhunter/source/ats/CompanyFeedSource.java) is the source named
`company-feeds`. It takes every enabled company with a supported job system and reads **four companies at the same
time** (`PARALLEL = 4`; each is a different website, and each website still gets one request at a time). For each
company `readOne()`:

1. asks `AtsFeeds.robotsCheck(c)` whether robots.txt allows the feed (only for job systems whose feed is not a
   documented public API; see section 5),
2. calls `feeds.fetch(c, known, terms)`, where `known` tells the reader which links are already stored (their detail
   pages are not fetched again),
3. saves the company's last read, count and error (shown on the Companies tab),
4. pauses `jobhunter.polite-delay-ms` (800 ms).

### Step 3: one reader per job system

[AtsFeeds.java](../src/main/java/com/jobhunter/source/ats/AtsFeeds.java) switches on the company's `atsType`
(`greenhouse`, `workday`, `phenom`, ...: 25 systems in `AtsFeeds.SUPPORTED`). The Greenhouse reader is the simplest
one, a good first read:

```java
    private List<RawJob> greenhouse(Company c, String token) throws Exception {
        require(token);
        JsonNode r = Http.getJson("https://boards-api.greenhouse.io/v1/boards/" + Http.enc(token) + "/jobs?content=true");
        List<RawJob> out = new ArrayList<>();
        for (JsonNode j : Json.list(r, "jobs")) {
            out.add(base("greenhouse", c)
                    .title(Json.str(j, "title"))
                    .location(Json.str(j, "location", "name"))
                    .url(Json.str(j, "absolute_url"))
                    .description(Json.str(j, "content"))
                    .posted(Text.parseDate(Json.firstStr(j, "first_published", "updated_at")))
                    .build());
        }
        return out;
    }
```

The `token` is the company's board name, stored as JSON in `Company.atsParams` (for example `{"token":"groww"}` for
Groww). Every reader ends with the same `RawJob` (built with `RawJob.of(source)...build()`), so nothing after this
point cares where a job came from. The newer readers live in their own small classes (`PhenomFeed`, `TaleoFeed`, `AvatureFeed`,
...), with fetching and parsing apart so the parsing can be tested offline against saved pages in
`src/test/resources/ats/`.

### Step 4: `IngestService`: allowed? clean link, duplicate?, store

All jobs of a source go to `IngestService.ingest(...)` in one call (one transaction). The main loop of
[IngestService.java](../src/main/java/com/jobhunter/service/IngestService.java):

```java
        for (RawJob r : raws) {
            if (r == null || Text.blank(r.title()) || Text.blank(r.url())) continue;
            if (!safeUrl(r.url())) continue;
            MatchService.Match m = matcher.evaluateFor(adminId, r);
            if (!worthStoring(r, m, searchWords)) continue;
            if (m.keep()) matched++;
            String url = cleanUrl(r.url());
            Sighting seen = lookUp(r, url);
            if (seen.stored() != null) {
                if (updateSeenAgain(seen.stored(), r, url, now)) changed.add(seen.stored());
                captureContacts(seen.stored(), r);
                continue;
            }
            Job saved = jobs.save(newJob(r, m, seen.key(), url, now));
            added.add(saved);
            captureContacts(saved, r);
        }
```

**Is it worth storing?** `safeUrl` keeps only `http(s)://` and `mailto:` links (a `javascript:` link can never reach
the dashboard). `worthStoring` decides by the place, the same for everybody (it does not depend on anyone's skills):
`allowed()` keeps every job in India, remote-from-anywhere, or with an unknown place, as always; a job **abroad**
(`Match.overseas()` is true) is kept when it is remote, or when its title has every word of one of the platform's
search words (`ProfileService.searchTerms()`, read once per batch: "Senior Developer (Java)" for "java developer"),
or every word of the search that found it (`RawJob.searchTerm`: a search backlog, Find jobs or Explore search, so
"Senior Python Developer" in Berlin stays for a backlog search "python developer").
In one of the admin's **regions** abroad (Europe, USA, Middle East, Japan, ...: see "Regions and job kinds" in step 6)
it also keeps every internship and every entry-level job (at most 1 year asked, `JobKind.forBeginners`): students are
the main users, and "Software Engineering Intern - Tokyo" names nobody's search words. Other jobs abroad are dropped,
so a US company's sales and office jobs never fill the database. A job that is **stored already** is never refused:
`keepStoredAmong` looks the left-out jobs up by their link (one query per batch) and treats them as seen again, so a
board that still lists a job can never make it look closed after the regions or search words changed. `newJob`
stores the flag as `Job.overseas` and the job's kind (`JobKind`: region, years asked, type).

**Clean the link.** `cleanUrl` drops tracking parameters (`utm_*`, `fbclid`, `gclid`, ... and, on job portals only,
`trk`, `refid` and friends), so the same job from two alert e-mails gets the same link.

**Is it a duplicate?** `lookUp` tries two things:

1. The very same posting link (`findFirstByUrl`), but only for links that point at one job (`jobSpecificLink`): a
   bare careers page or a `bit.ly` link is shared by many posts.
2. The **dedupe key**: the same company, title and place means the same job, whichever site listed it:

```java
    static String dedupeKey(String company, String title, String location, String url) {
        String c = companyKey(company);
        // No company (community posts): the link plus the title, so two posts sharing one generic link stay apart
        if (c.isBlank()) return Text.cut("url|" + url + "|" + Text.norm(title), 400);
```

For our example, "Acme Technologies Pvt Ltd" + "Software Engineer - Java" + "Bengaluru, Karnataka, India" becomes
`acme|software engineer java|bengaluru karnataka`: `companyKey` drops legal words like "Pvt", "Ltd", "Technologies";
`Text.norm` lower-cases and keeps letters, digits, `+` and `#`; the place keeps its first two real words, with
"India", "Remote" and similar filler removed. The column has a unique index (`ix_job_dedupe`).

One exception: two postings from the **same trusted source** (a company's job system or a job API, trust 2 or more
below) with **different links** stay two jobs (two Amazon "SDE" openings with the same title are two openings). The
key then gets a short hash of the link appended.

**Seen again: what is updated.** `updateSeenAgain` refreshes `lastSeen`, notes the other source in `alsoSeenIn`, keeps
the longer description, and lets the more trustworthy link win. A sighting at least as trustworthy as the job's own
source also reopens it (`Job.listedAgain()`: no longer "May be closed", no longer closed); a lower one (an alert copy
of a job the company's board closed) does not. `ingest` returns the ids of the stored jobs the answer named
(`Result.listedJobIds`), which the closed-jobs rule for whole boards uses (section 6, Maintenance and closed jobs).

```java
    static int trust(String source) {
        if (source == null) return 0;
        if (AtsFeeds.supports(source)) return 3;     // the company's own job system: every system the feeds can read
        if (API_BOARDS.contains(source)) return 2;
        return 1;                                    // e-mail alerts, RSS, Telegram, paste, bot
    }
```

`AtsFeeds.SUPPORTED` is the same list the feed readers use, so a new job system is trusted without a change here
(test `IngestAndTrackerTest.everyCompanyJobSystemIsTrusted`). `API_BOARDS` names the public job
APIs (Adzuna, Remotive, Himalayas, ...). So when a LinkedIn alert e-mail and the company's Greenhouse board list the
same job, the job keeps the Greenhouse link. A list view without a real place ("", "3 Locations") never overwrites a
stored place.

New jobs are saved with `newJob(...)`: title, company, place, cleaned link, description (cut to 8,000 characters),
the years of experience found in the text (`expMin`, `expMax`), `firstSeen` and `lastSeen`.

### Step 5: scored for every user

At the end of `ingest`, still in the same transaction:

```java
            jobMatches.scoreNewJobs(added);
            jobMatches.rescoreChangedJobs(new ArrayList<>(changed));
```

[JobMatchService.java](../src/main/java/com/jobhunter/userdata/JobMatchService.java) scores the jobs for every
enabled user, 500 jobs per database round trip (`BATCH_SIZE`). For each batch it loads that user's existing rows with
**one** `findByUserIdAndJobIdIn` query, and it writes only the rows that are new or changed:

```java
            } else if (row.getScore() == result.score() && row.isRelevant() == result.keep()
                    && Objects.equals(row.getMatchedSkills(), skills)) {
                continue;   // unchanged: no write
            }
```

The score itself comes from [MatchService.java](../src/main/java/com/jobhunter/service/MatchService.java)
(`evaluateFor(userId, rawJob)`), with rules built from **that user's** skills, experience range and job preferences,
cached per user:

| Part | Points |
|---|---|
| Title fits: one of your target roles; while you have none, a developer title of `application.yml` ("software engineer", "backend"; a technology word like "java" only when it is your skill); or one of your core skills | +30 (a weaker title word: +12; neither: −15) |
| "Senior" title, below mid level (or with no level chosen) | −10 |
| Title names another stack and none of your core skills ("Software Engineer (C++)") | −15 |
| Your skills found (each skill's points; 1.5× when it is in the title) | up to +40 (at most 8 without a core skill) |
| Found by a keyword search, with a title that fits (or a weaker title word) but none of your skills in the text | +5 |
| Experience asked fits your range | +15 (one year over: −5; more: −35; fewer than your range, once you chose a level: −10) |
| India / remote-from-anywhere | +10 / +5 |
| Posted in the last 3 days | +5 |
| Your wishes: an internship you want / a contract or part-time job you want / a degree you have | +10 / +5 / +5 |

The weaker title words are `application.yml`'s `title-generic` ("engineer", "developer", "programmer") while you have
no target roles, and the main word of each role once you have some ("analyst" of "Data Analyst"). The total is kept
between 0 and 100. A worked example for a user without target roles whose only skills are Java (15 points, core) and
Spring Boot (12): title "Software Engineer - Java" +30; Java in the title 15 + 7, Spring Boot in the text 12, so +34;
"2-4 years of experience" fits 0–4 +15; Bengaluru +10; posted two days ago +5. Total **94**.

`keep` (shown as "relevant", what "Match my skills" filters on) is always true for a job the admin added by hand
(paste, his bot, an application e-mail). Otherwise it is false for an excluded title, an internship you do not want,
or a place outside the rules. Then it needs **evidence**: one of your skills, or a title that fits you in a posting
that names no stack you lack. So "Software Engineer - Java" is not relevant for a Python developer, although the
title fits (`MatchingForEveryoneTest.aJavaJobIsNotRelevantForAPythonOnlyUserEvenWithASoftwareEngineerTitle`). Last,
the score must reach `jobhunter.profile.store-min-score` (20).

**Job preferences: matching for any field.** On the Skills tab, the card "What jobs do you want?" (`preferences.js`)
saves the user's target roles, experience level, job types, education and words to avoid
(`PUT /api/profile/preferences`: `PreferencesController` → `ProfileService.updatePreferences`). They change the rules
above:

- A **target role** fits a title that has all its words, in any order: "Mechanical Engineer" fits "Graduate Engineer
  Trainee - Mechanical", and "HR Executive" fits "Executive - HR & Admin". `MatchService.allWordsOf` builds one
  lookahead per word, roughly `^(?=.*mechanical)(?=.*engineer)`. "Senior" or "Junior" in front of a role is dropped:
  the experience level decides how senior.
- The **main word** of a role is its last real word ("analyst"). An internship word is never the main word, so the role
  "Software Engineer Intern" gives no points to every "Marketing Intern". Internships have their own rule: they count
  only for a user who wants them (as his level or as a job type).
- **Words to avoid** are added to the default list, never used in its place. While you have no target roles,
  `application.yml`'s `title-exclude` list applies (lead, manager, sales, support engineer, ...), without the internship
  words, without the senior posts from mid level up (a senior developer wants "Lead Java Developer"), and without your
  own skills. Your words come on top, so a developer who avoids "night shift" still does not get "Sales Engineer"
  posts. With your own roles, only your own words leave titles out: you chose your field, and the developer list would
  hide a recruiter's "Technical Recruiter" (`MatchService.exclusions`).
- **One technology, many names** (`MatchService.SAME_STACK`): Salesforce / SFDC / Apex / LWC / SOQL, Java / Spring /
  Spring Boot, Node / Node.js, .NET / C# / ASP.NET. A user who has one of them has them all, so "SFDC Consultant" names
  no other stack for a user who wrote "Salesforce", nor "Java Developer" for one who wrote "Spring Boot"
  (`RealisticVisitorsTest.anotherNameOfHisOwnTechnologyIsNoOtherStack`).
- Choosing a **level** sets the experience range to its years (Fresher 0–1, Junior 1–3, Mid 3–6, ...), which the
  Search profile can still fine-tune. A degree from **education** that a posting asks for adds 5 points; a missing one
  never costs any.

Saving publishes `ProfileChangedEvent`, so the user's jobs are re-scored in the background (section 6). The card
refuses to save until the saved preferences have loaded (`prefs.loaded` in `preferences.js`): saving an empty card
would wipe them. The roles reach the collecting side too: the refresh searches with the admin's own words plus up to 15
roles and skills that most users share (`ProfileService.searchTerms`), and the company feeds read the detail pages of
titles that any user's role fits (`MatchService.titleLooksRelevant`).

### Step 6: on the Jobs page

The job is now one `job` row plus one `job_match` row per enabled user. The next time any user opens the Jobs tab, the
left join of section 2 picks it up with **his** score. He has no `user_job` row for it yet, so it shows as NEW; the
first time he saves, hides or applies, `UserJobService.update(...)` creates his row.

**Jobs abroad: the India / Remote / International switch.** `MatchService.place` decides where a job is, from its
place text (and the remote flag): `overseas` is **true** for a real place that names no Indian place and is not open to
anyone ("Berlin", "London (hybrid)", "Remote (US only)"), **false** in India or for a remote job open to India or
anywhere ("Bengaluru", "Remote - India", "Remote (worldwide)"), and **null** when the place is unknown ("", "Remote",
"3 Locations"). Jobs stored before the column existed are null too: the old rule stored only India, remote-anywhere
and unknown places. The page sends `where` (`JobFilter.Where`), and `JobPageQueryImpl.addPlaceCondition` adds one
condition, without parameters:

| where | condition | lists |
|---|---|---|
| `india` (default) | `j.overseas is null or j.overseas = false` | the list as it was before jobs abroad were kept |
| `remote` | `j.remote = true` | every remote job, whoever it is open to |
| `international` | `j.overseas = true` | jobs abroad, remote or not |
| `all` | none | everything |

A job abroad is never relevant (`MatchService.relevant`: "outside India / not remote-anywhere"), so it never fills
anybody's matches, counts or alerts, and the nightly clean-up removes it once it is no longer open (unless somebody kept it). Its
score is computed as usual (only the India points are missing). With "Match my skills" on, the lists that show jobs
abroad use `m.relevant = true or (j.overseas = true and m.matchedSkills <> '')`: a job abroad counts when it names one
of the user's skills, and his minimum score still applies. The user's own lists (Saved, Hidden, the stages) and the
CSV download (`UserJobService.allRows`) show every place. Tests: `PlaceRulesTest`, `JobFilterWhereTest`,
`JobsPlaceSwitchTest`, and `RemoteBoardsTest` for the remote boards, which now also ask for the newest jobs anywhere
(each reader takes a `BoardHttp`, a fake with saved answers in the tests, and cites its board's terms).

**Regions and job kinds.** India stays everybody's main list: its places are application.yml's `india-places` plus
the cities of the Location filter (Admin → Settings → Cities, so the admin who adds "Kanpur" there makes Kanpur's jobs
Indian; a city that is also a region's place, like "Dubai", stays in its region). Abroad, the admin's **regions**
(Admin → Settings → Regions, one per line: "Japan = Tokyo, Osaka, Yokohama"; defaults Europe, USA, Middle East, Japan)
each get a list of their own. `service.Regions` keeps the list in use in memory (like `CityNames`);
`admin.RegionSettingsService` saves it as the `site.regions` setting; `RegionClassifier` finds the region a place
names first, by whole words, accents ignored ("Zürich" is Zurich). Every job gets its **kind** (`service.JobKind`,
columns `region`, `exp_min_years`, `exp_max_years`, `job_type`):

| part | rule | examples |
|---|---|---|
| region | only for a job abroad (`overseas` true): the admin's region its place names first, or null | "Berlin, Germany" → europe, "Remote US" → usa, "Toronto" → null |
| type (`JobTypeClassifier`) | the title first, then a label in the text ("Employment type: Internship"), then phrases only such posts use ("on a contract basis") | intern / internship / trainee / apprentice / co-op → INTERNSHIP ("Graduate Engineer Trainee" stays FULL_TIME); contract / freelance / temporary → CONTRACT; part-time → PART_TIME; else FULL_TIME |
| years (`ExperienceClassifier`) | internship 0-0; years in the title; years MatchService read in the text; else the title's level | "SDE-1 (0-2 years)" → 0-2, "3+ years" → 3 and up, fresher / entry level / graduate / new grad / campus → 0-1, junior / "Engineer I" → 0-2, senior → 4+, lead → 6+, principal → 10+ |

The Jobs page sends `where` = india, remote, a region's key (`GET /api/site/regions` lists India, Remote, the regions
in the admin's order, All), international (every job abroad) or all; `exp` = intern, 0-1, 1-3, 3-5, 5-7 or any (a job
fits a band when somebody inside it may apply: its fewest years are below the band's top and its most reach the
band's bottom; internships only under intern; a job that does not say its years only under any); `type` = internship,
full_time, contract, part_time or any. Each is one condition in `JobPageQueryImpl`, and every job in the JSON carries
`region`, `expMinYears`, `expMaxYears` and `jobType`. A job abroad is relevant only for a user who picked its region
under "Where I want to work" (Profile page; India is always included); scores never change. The jobs stored before
kinds existed get theirs at the next start (`JobKindBackfill`, 500 a transaction, only the ones without a kind,
counts in the log); after the admin changes the regions, the jobs abroad get their region again in the background
and the users who want a region are scored again. Tests: `JobKindTest` (48 postings), `StoringJobsAbroadTest`,
`WorkRegionsMatchingTest`, `RegionSettingsTest`, `JobsRegionAndKindFiltersTest`, `JobKindBackfillTest`,
`WorkRegionsPreferencesTest`.

---

## 4. The packages

All code is under `src/main/java/com/jobhunter/`. The layers follow [CODING-STYLE.md](CODING-STYLE.md): `web`
(HTTP in and out) → `service` (the rules) → `repo` (the database).

**`config`.** [AppProperties.java](../src/main/java/com/jobhunter/config/AppProperties.java) binds everything under
`jobhunter:` in `application.yml` into typed Java objects (`Profile`, `Keys`, `Email`). Your `local.yml` with keys and
passwords, in the private folder outside the app folder, is layered on top through `spring.config.import` (see
[Secrets](#secrets)).
`@ConfigurationPropertiesScan` on [JobHunterApplication.java](../src/main/java/com/jobhunter/JobHunterApplication.java)
registers it. Three settings are read elsewhere: `jobhunter.allowed-hosts` (by `LocalGuardFilter`),
`jobhunter.research.*` (by `ResearchService`) and `jobhunter.backlog.*` (by `AdminSettings`, as defaults).

**`model`.** The older JPA entities. Shared: `Job` (the catalogue), `Company`, `MailAccount`, `FeedSource`,
`SourceRun` (one run of one source), `ProcessedEmail` (mails already handled) and `AppSetting` (small key/value
settings). Personal, with a user id since the multi-user step: `Skill`, `ProfileSetting` and `ApplicationEvent`.
`JobStatus` is the application stage (NEW = not applied yet, APPLIED ... REJECTED), with `stage()` giving each its
rank; its SAVED and HIDDEN values are only read from old data (saved and hidden are flags on `UserJob`). The status and role enums are stored as
plain `varchar(20)` (no generated check list), so adding a value never breaks an existing database.

**`repo`.** Spring Data interfaces. Most queries come from method names (`SkillRepository.findByUserIdAndKeyName`),
some are JPQL in `@Query` (`JobRepository.findWithLegacyState`), and bulk changes use `@Modifying`
(`JobRepository.closeNotSeenSince`, `ApplicationEventRepository.assignOwnerless`). The Jobs page query is built in Java from
the filters in use (`JobPageQuery`, `JobPageQueryImpl`; section 2).

**`service`.** The rules. `IngestService` (store once), `MatchService` (score), `RefreshService` (run the sources, plan
the schedule, explore the search backlog), `RescoreService` (re-score a user in the background), `MaintenanceService`
(daily clean-up), `ApplicationTracker` (applications from e-mails and from what you mark), `ProfileService` (skills,
search profile and job preferences, and the refresh's search words), `CompanyService`
(loads `data/companies-seed.json` and `data/companies-feeds.json`), `CompanyOnboarding` ("Add company"),
`MailAccountService` (mailboxes), `PasteService` (text you paste, such as a WhatsApp message), `PortalSearchService`
(one-click search links for portals that cannot be read) and `SettingsStore` (key/value settings, some encrypted).

**`source`.** [JobSource.java](../src/main/java/com/jobhunter/source/JobSource.java) is the interface every source
implements (`name()`, `fetch()`, optional `search(terms)`), and [RawJob.java](../src/main/java/com/jobhunter/source/RawJob.java)
is the record they all return, with a small builder. Every `JobSource` is a Spring bean, and `RefreshService` receives
them all as a `List<JobSource>`: adding a source means adding one `@Component` class.

**`source/ats`.** Companies' own careers systems. `AtsFeeds` holds the readers (one method or one small class per
system), `CompanyFeedSource` runs them for every company, `AtsDetector` recognises a company's system from its careers
URL or page (used by "Add company"), `FeedContext` is one company's read (known links, title and place rules, a small
budget of detail pages), `FeedSupport` has shared helpers (dates, XML/HTML, `searchEach`, and `host()`, which refuses
IP addresses and `localhost`), and `JobPostingLd` reads the schema.org JobPosting data that many job pages embed.

**`source/api`.** Public job APIs. `RemoteBoardSources` holds the remote boards (`Remotive`, `RemoteOk`, `Himalayas`,
`Jobicy`, `FourDayWeek`, `WorkingNomads`, `Arbeitnow`), each a nested `@Component`. `SearchApiSources` holds the
keyword APIs with free keys (`Adzuna`, `Jooble`, `Careerjet`); each is skipped until its key is in your `local.yml`.

**`source/community`.** `TelegramBotSource` (your own bot as an inbox, through the official Bot API), `RssSource`,
`HnHiringSource` (the monthly Hacker News "Who is hiring?" thread), `PostParser` (pulls a title, company, place and
links out of a free-text post) and `TelegramSource`, which is only link helpers now: the old channel reader was
removed on purpose because Telegram's terms forbid it.

**`source/email`.** `EmailAlertSource` reads the mailboxes (read-only IMAP) and is itself a `JobSource`
(`email-alerts`). `AlertEmailParser` turns job-alert mails from 50+ platforms into jobs. `StatusClassifier` recognises
application-status mails (applied, viewed, assessment, interview, rejected, offer) without AI; precision comes first,
so anything unclear gives no status.

**`admin`.** The server side of the Admin tab. `AdminSettings` (the refresh schedule, the two numbers of the search
backlog and the three closed-job numbers, saved as `app_setting` rows; until the admin saves them, `application.yml`'s
defaults apply, and for closed jobs the constants of `ClosedJobService` and `MaintenanceService`),
`AdminSettingsController` (`/api/admin/settings`), `CronText` (a cron in plain English: "every 4 hours, at minute
15"), `AdminOverviewService` and `AdminOverviewController` (`/api/admin/overview`, the numbers of the Overview), and
`AdminErrorHandler` (JSON errors for the settings and the search backlog).

**`contacts`.** HR and recruiter contacts. `Contact` (with `ownerUserId` and `visibility`: `PRIVATE`, `SUGGESTED`,
`PUBLIC`), `ContactService` (one owner's contacts), `ContactCapture` and `ContactExtractor` (contacts found in posts and
recruiter mails; plain rules, no look-ups), `ContactFormat` (normalises phones, e-mails, LinkedIn links),
`HrDirectoryService` (the shared HR directory of approved contacts), and the controllers `ContactsController`,
`HrDirectoryController`, `AdminContactsController`.

**`research`.** The "Company lists" tab: company lists the admin makes and manages in the browser (Admin → Company
lists), no list name in the code. `CompanyList` is one list (name, description, keywords, visible to job seekers,
order; `workbookSheet` marks the two lists the research workbook fills), `CompanyListService` / `CompanyListController`
(`/api/admin/company-lists`, ADMIN only) make, rename, order, hide and delete lists, upload a sheet into one (`.xlsx`
through `XlsxReader`, `.csv` through `CsvReader`, columns found by their header) and edit its companies.
`ResearchService` imports the workbook into its two lists and joins every list with live job counts: open jobs per
company, and "matching" ones whose title has one of the list's keywords as a whole word (`ListJobCounts` asks the
database for the titles that contain a keyword). `ResearchRow` is one company of a list (by `listId`; the old
`list_type` column stays readable), `ResearchStatus` is one user's "My status" for one row, `ResearchText` holds the
read-me sheets. `CompanyListMigration` (once, at start-up) turned the two fixed lists Salesforce and SDE into the first
two `CompanyList` rows: every row got its list, the row ids and so every status stayed, and a default list the admin
deleted is not made again.

**`search`.** The search log and the search backlog (section 6). `SearchLog` (one search of one user) and
`SearchLogService` (logs a committed search of the Jobs page, merges a search typed on or corrected into the one before
it, counts the ones that found few jobs in the backlog, and tells the visitor about a queued search: `searchStatus`),
`SearchRefinement` (is a search the previous one typed on, cut back or corrected?), `SearchBacklog` with
`BacklogStatus` (WAITING, FETCHED, FAILED, IGNORED), `SearchBacklogService` (the admin's list, and which searches the
backlog searches and the scheduled refresh explore), `SearchBacklogController` (`/api/admin/search-backlog`),
`SearchText` (the typed search text, cleaned for the log and the backlog, and made safe for the LIKE pattern of the
jobs query), `SearchCleanupMigration` (the start-up clean-up of the keystroke-by-keystroke searches), and `PageResult`,
one page of a list (`items`, `total`, `page`, `size`, `pages`), which most paged endpoints answer with.

**`security`.** Accounts and login. `AppUser` and `UserRole` (ADMIN, VISITOR), `AppUserService` (setup, sign-up,
Google sign-in, admin changes), `SecurityConfig` (all URL rules), `CurrentUser` (who is asking), `FirstStartFilter`,
`AccountCheckFilter`, `AppUserDetails` / `AppUserDetailsService` (password login), `GoogleUserService` /
`GoogleAppUser` ("Continue with Google"), `SessionLogin` (log in right after sign-up), `AuthController` (`/api/me`,
`/api/register`, `/api/setup`, `/api/auth/options`), `AdminUsersController` (`/api/admin/users`), `JsonSecurityErrors`
and `SecurityErrorHandler` (JSON error answers).

**`userdata`.** The per-user side of the shared jobs. `UserJob` (application stage, saved and hidden flags, notes,
dates), `JobMatch` (score), `JobMatchService` (writes the scores), `UserJobService` (a user's Jobs page, his changes,
applications), `JobChange` (one change: stage, saved, hidden, notes), `JobFilter` and `JobRow` (the page query's input
and output), `ProfileChangedEvent`, `JobsMigration` (the one-time move of the single-user data to the first admin) and
`SavedHiddenMigration` (moves the old SAVED / HIDDEN statuses to the flags at start-up).

**`util`.** Shared tools with no Spring in them: `Http` (the one HTTP client, with the outgoing-request guard),
`RobotsTxt` (robots.txt rules, RFC 9309), `SecretBox` (AES-256-GCM encryption of saved passwords) with
`SecretKeyFile` (its key) and `PrivateFolder` (where secrets live), `SecretMask` (hides secrets in logged text), `Text` (clean-up,
`norm`, `cut`, dates) and `Json` (forgiving helpers over Jackson 3 trees).

**`web`.** The rest of the REST API: `ApiController` (jobs, skills, profile, status, companies, refresh, explore,
paste), `PreferencesController` (`/api/profile/preferences`, "What jobs do you want?"), `ApplicationsController`,
`MailController`, `ChannelsController`, `ExportController` (CSV downloads), `LocalGuardFilter`, and `ApplicantOnly`
with `AdminDoesNotApplyException` / `ApplicantOnlyErrors` (the admin does not apply: 403 on every change to a
personal job pipeline, in one place).

**The dashboard** is plain HTML, CSS and JavaScript in `src/main/resources/static/`: `index.html` + `app.js` (one page
for both roles), `pager.js` (numbered pages for every list), `contacts.js`, `research.js`, `preferences.js` (the "What
jobs do you want?" card on the Skills tab), `admin.js` (the Admin tab: overview, users with **View as**, settings,
search backlog, HR-directory approvals), and the account pages `login.html`, `register.html`, `setup.html` with
`auth.js`. No framework and nothing downloaded from the internet.

---

## 5. Security

The rule from [CODING-STYLE.md](CODING-STYLE.md): **security lives in one place**. URL rules are in `SecurityConfig`,
data ownership goes through `CurrentUser`. Hiding a button in the dashboard is only for comfort; the server checks
every request itself.

### Logging in

- **Password login** is Spring Security's form login (`POST /login`). `AppUserDetailsService` loads the account by
  username **or** e-mail. Passwords are stored as **BCrypt** hashes (`SecurityConfig.passwordEncoder()`).
  The password rules live in one place, `protection/PasswordPolicy`, for sign-up, setup, My account and the admin's
  temporary passwords: at least **12 characters**, at most **72 bytes** (BCrypt only reads the first 72 bytes; a longer
  password would be cut silently), no "one capital, one symbol" rules (NIST SP 800-63B), and refused when it is on
  the list of the **10,000 most common passwords** (`resources/security/common-passwords.txt`, SecLists, MIT licence,
  see the README next to it), also with digits or symbols around it (`Password1234!`), when it repeats a few
  characters (`qwertyqwerty`) or is a simple run (`123456789012`). The list is a local file: it works offline.
- **Sessions:** the login lives in a server-side HTTP session, which ends after 8 hours without a request
  (`server.servlet.session.timeout`). At every login the session id changes (`sessionFixation(... changeSessionId())`),
  so an attacker cannot plant a session id he already knows.
- **"Keep me signed in"** keeps a device signed in for 30 days (`REMEMBER_ME_SECONDS`, `HttpOnly` and
  `SameSite=Lax`) with Spring's persistent tokens, revocable device by device, and ended by every password change
  (My account, the admin's reset, or "Continue with Google" taking over an account and removing its password): see
  "2-step verification, devices and the security log" below. The key Spring checks remember-me logins with is random,
  made once and saved encrypted (`SettingsStore.setSecret`) in `app_setting` (`security.remember-me-key`), so it
  survives restarts.
- **Login messages:** `SecurityConfig.passwordLogins` is the app's own `DaoAuthenticationProvider`. Spring's default
  checks "disabled" *before* the password, which would tell a stranger that a user name exists; this one checks the
  account status only after the right password. `LoginFailureHandler` then sends the browser to `/login?error`
  (wrong username or password: one message for both), `?error=disabled`, `?error=google` (cancelled or failed at
  Google), `?error=google-refused` / `?error=google-closed` (our own refusals), `?error=paused`, `?error=wait` and
  `?error=check` (see "Protection against guessing and bots" below), or to the **waiting page** `/pending` for a
  sign-up request the admin has not approved yet (`AccountPendingException`, also only after the right password);
  `auth.js` turns these fixed codes into texts. Its log line names only an existing account ("unknown user name"
  otherwise), because people sometimes type their password into the user-name box.
  `AppUserDetailsService` is deliberately not a bean, so Spring builds no second, default password login next to it.
- **My account** (`AccountController`: `GET`/`PUT /api/account`, `POST /api/account/password`): name, e-mail and
  password of the logged-in user, never anybody else's. `AppUserService.changeOwnPassword` asks for the current
  password (an account made with Google may set a first one). Every password change goes through `replacePassword`,
  which raises `AppUser.passwordVersion`. Each login remembers the version it began with (`AppUserPrincipal`), and
  `AccountCheckFilter` ends logins with an older number: **a password change signs out every other device**, while
  `SessionLogin.renewLogin` keeps the browser that made the change signed in.
- **Forgot password, without e-mail:** `POST /api/admin/users/{id}/reset-password` (`AppUserService.resetPassword`)
  makes a random temporary password (16 of 31 unmistakable characters, about 79 bits), stores only its hash, returns
  it once, raises the version (the user is signed out everywhere) and sets `mustChangePassword`. Until the user has
  chosen his own password, `PasswordChangeFilter` sends the dashboard to `/change-password` and answers every other
  API call with 403 and a message that says why. An admin cannot reset his own password this way.
- **First start:** while no account exists, `FirstStartFilter` sends every page to `/setup`.
  `AppUserService.createFirstAdmin` works only while there is no account at all. It lets one setup in at a time (a
  `synchronized` lock held until its `TransactionTemplate` has committed), so two setup requests at the same moment
  never make two admins (`SetupRaceTest`). It then publishes `FirstAdminCreatedEvent`; listeners (`JobsMigration`,
  `ContactsMigration`, `ResearchMigration`) move the old single-user data to the new admin **inside the same
  transaction**, so a failed move also undoes the admin.
- **Sign-up** (`POST /api/register`, `protection/SignUpService`) follows the admin's **sign-up mode**
  (`SignUpMode`, saved as `signup.mode`, `PUT /api/admin/settings/sign-up-mode`):

  | Mode | What happens |
  |---|---|
  | `APPROVAL` (default) | Anybody may ask; the account is `PENDING` until the admin approves it |
  | `OPEN_WITH_EMAIL` | Like `APPROVAL` while the app sends no e-mail; "Continue with Google" with an e-mail Google proved is active at once |
  | `INVITE_ONLY` | Only with a one-time invite link from the admin |
  | `CLOSED` | No new accounts, invites included |

  The form asks for the full name, the e-mail, the password and a tick for the Terms and Privacy notice; the user
  name is made from the e-mail (`priya.sharma`, `priya.sharma2` when taken). `AppUser.status` is `PENDING`, `ACTIVE`
  or `DISABLED`; the older `enabled` flag is kept in step with it (true exactly when `ACTIVE`), so every existing check
  (`AccountCheckFilter`, Google, "Keep me signed in") refuses a pending account too. `AccountStatusMigration` marks
  accounts that were disabled before the column existed. **No account fishing:** a known e-mail gets exactly the
  same answer as a new one ("Your request was sent to the admin") and changes nothing; the password is hashed in
  both cases, so the time is the same too. The admin decides in `AdminAccountsController`
  (`GET /api/admin/users/pending`, `POST .../{id}/approve`, `.../reject`, `.../lock`, `.../unlock`,
  `GET /api/admin/users/paused`). **Invites** (`InviteService`, `AdminInvitesController`: `POST /api/admin/invites`,
  `GET /api/admin/invites`, `POST /api/admin/invites/{id}/revoke`) are links `/invite#<32 random bytes>`: the part
  after `#` never reaches the server's logs, only its SHA-256 hash is stored, and they work once, for 7 days. One
  `UPDATE ... where usedAt is null` claims an invite, so two sign-ups with the same link at the same moment cannot
  both get in. An invited account is `ACTIVE` and signed in at once (`SessionLogin.logIn`).
- **"Continue with Google"** is switched on only when your `local.yml` holds a Google client id and secret
  (`GoogleUserService.isConfigured()`). Spring does the OAuth2 / OpenID Connect exchange with Google;
  `GoogleUserService.loadUser` then maps Google's user to our account with `AppUserService.signInWithGoogle`: by
  Google's id (`sub`), else by e-mail **only when Google says it is verified** (otherwise someone could take over an
  account with a fake address), else a new VISITOR as the sign-up mode allows (`PENDING` in `APPROVAL` mode, `ACTIVE`
  in `OPEN_WITH_EMAIL` when Google proved the e-mail, none when `INVITE_ONLY` or `CLOSED`: `?error=google-closed`; a
  pending account opens `/pending`). When it links an existing account by e-mail, it also removes that
  account's password: nobody checked the e-mail typed at sign-up, so a person who signed up with your address before
  you must not keep a way in. An e-mail typed later in My account (`AppUser.emailChangedByHand`) never links: a typo
  (or somebody else's address) would let a stranger's Google sign-in land in that account, with its data and role.
  When Google confirms such an address for another person, `dropUnprovenEmail` removes the unproven claim and that
  person gets an account of his own (tests: `GoogleSignInTest`).
- Both kinds of login end in a principal that implements `AppUserPrincipal` (`appUserId()`, `passwordVersion()`), so
  the rest of the app never cares how somebody signed in.

### Protection against guessing and bots (`security/protection`)

No outside service, no third-party script: everything runs in the app and in the page's own `auth.js`.

- **Password guessing** (`LoginThrottle`, kept in memory): `SignInGuardFilter` runs just before Spring checks a
  password from the login form. After **3** wrong passwords for an account the bot puzzle is needed (`?error=check`
  without it); after **5** within 15 minutes the account is **paused for 15 minutes**, and then even the right
  password is refused (`?error=paused`: "Too many attempts. Try again in 15 minutes, or ask the admin to reset your
  password."). **20** wrong passwords from one network address within 15 minutes make that address wait
  (`?error=wait`). The typed user name and e-mail of one account count together; a name without an account is counted
  the same way, so a pause tells nothing about which accounts exist. The right password forgets the account's
  mistakes (`SignInSuccessListener`); the admin's "Unlock" ends a pause. `AttemptCounter` is the small sliding-window
  counter behind all limits (bounded in memory).
- **The bot puzzle** (`PuzzleService`, a "proof of work"): `GET /api/auth/puzzle` hands out a challenge
  `v1.<time>.<bits>.<random>.<HMAC signature>`. The page tries 0, 1, 2, ... until SHA-256 of `challenge:number` starts
  with 15 zero bits (about 33,000 tries, around a second, in the background while the person types) and sends the
  number with the form. The server needs one hash to check it. The signature (a secret made at start-up) means
  nobody can make his own challenges; a challenge expires after an hour and works once.
- **Sign-up against bots** (`SignUpGuard`): at most **5 sign-ups per hour** from one network address (HTTP 429), a
  hidden **honeypot** field (`website`: people never see it, form-filling bots fill it in), the puzzle, and the form
  must have been open for **3 seconds** (the puzzle's time is when the page opened). Mistakes in the fields are
  checked before the puzzle, so a typo never uses it up and never counts as a sign-up.
- **Behind a proxy:** the limits use `request.getRemoteAddr()`. Online behind a reverse proxy, turn on
  `server.forward-headers-strategy` so this is the visitor's address, not the proxy's.
- **Existing accounts are not touched:** the password rules apply only when a password is set or changed, so an old
  8-character password still signs in; the new `status` column starts as `ACTIVE` for every existing account
  (`ExistingAccountsTest`).
- Tests: `SignInThrottleTest`, `SignUpBotProtectionTest`, `SignUpModesTest`, `SignUpTest`, `PasswordPolicyTest`,
  `SecurityHeadersTest`, `ExistingAccountsTest`.

### 2-step verification, devices and the security log (`security/twostep`, `security/sessions`)

- **2-step verification** is TOTP (RFC 6238), the standard of the free authenticator apps (Google Authenticator,
  Microsoft Authenticator, ...): no SMS, no outside service. `Totp` is the app's own small implementation: HMAC-SHA1
  of the number of 30-second steps since 1970, "dynamic truncation", 6 digits (`TotpTest` checks the RFC's test
  values). The secret key is 20 random bytes, shown as Base32 text and as a QR code the app draws itself (`QrCodes`,
  the free ZXing library: an online QR service would see the key, and the Content-Security-Policy allows pictures
  from this server only; the picture is sent with `Cache-Control: no-store`). It is saved, encrypted with `SecretBox`
  (`app_user.totp_secret_enc`), only when a first code proves that the phone has it. Then `TwoStepService` makes
  **10 one-time recovery codes** (`k7qm2-xv9pd`, about 50 bits each), shown once and stored as BCrypt hashes
  (`recovery_code`). A code counts in its own step and one step before or after (the phone's clock may be a little
  off), and **only once**: `app_user.totp_last_step` remembers the last step used, so an old or a repeated code
  never works, and one check runs at a time, so two requests with the same code cannot both pass. Turning it off and
  new recovery codes need the password and a code; an admin cannot turn it off.
- **Signing in with 2-step** (`SignInSteps`, the success handler of the password form and of Google): after the right
  password the login is taken out of the session again and waits there as a `PendingSignIn` for 10 minutes:
  **nobody is signed in** until `/login/two-step` (`static/two-step.html`, `TwoStepSignInController`,
  `/api/sign-in/two-step`) gets the right code or a recovery code. Then that login becomes the session's login, with
  a new session id. 5 wrong codes send the person back to the password, and 10 wrong codes for one account within
  15 minutes (over several password sign-ins) pause the code step, so guessing 6 digits is hopeless.
  "Trust this browser for 30 days" (`TrustedBrowsers`) sets an `HttpOnly` cookie with a random token whose SHA-256
  hash is kept in `trusted_browser`, so the trust can be taken back.
- **The admin must use 2-step verification.** An admin without it is not signed in after the password either: the
  same page first sets it up (QR code, key, first code, recovery codes) and only then finishes the sign-in; his
  "Keep me signed in" cookies are refused until then. Only the first start's setup signs the new admin in at once
  (`SessionLogin`); that session is marked, and `TwoStepSetupFilter` (like `PasswordChangeFilter`, on the same page
  lists `SEEKER_PAGES` and `ADMIN_PAGES`) sends every page to Account & security and answers every other API call
  with 403 until 2-step verification is on.
- **"Keep me signed in", revocable** (`RevocableRememberMe`: Spring's `PersistentTokenBasedRememberMeServices`, table
  `persistent_logins` through JPA, `JpaRememberMeTokens`): the cookie holds a series (one per device) and a token
  that changes at every use. A token is made only when the whole sign-in is complete, after the 2-step code. Each
  token remembers the account's password version, so **a password change ends the tokens of every other device**,
  as `AccountCheckFilter` ends their sessions. A copied cookie gives itself away: when the real browser comes back
  with the old token, Spring sees the theft and deletes every token of the account; the app also signs out every
  session of it and writes `REMEMBER_ME_THEFT` to the security log. Signing out ends this browser's token only.
- **Devices** (Account & security, `/account/security`, `DeviceService`): the signed-in sessions (`SignedInDevices`:
  Spring's `SessionRegistry` plus browser and address; `HttpSessionEventPublisher` tells it about ended sessions;
  `DeviceSessionFilter` notes each session in memory and ends the ones signed out from elsewhere), the
  "Keep me signed in" devices and the trusted browsers. "Sign out" per device (a session's own "Keep me signed in"
  token ends with it), "Sign out everywhere else", and the admin's `POST /api/admin/users/{id}/sign-out-everywhere`.
  The page only gets public ids, never a session id or a token.
- **Sign-in history** (`SignInHistory`, table `sign_in_event`): every sign-in and failed attempt with the time, the
  address and "Chrome on Windows" (`ClientInfo`, from the User-Agent): signed in, Google, kept signed in, recovery
  code, wrong password (`FailedSignInListener`, from Spring Security's failure events), wrong 2-step code, paused,
  disabled. Account & security shows the last 20 ("Not you? Change your password now"); `GET
  /api/account/last-sign-in` gives the header "Last sign-in: <time> on <device>" once per session.
- **The admin's security log** (`SecurityEvents`, table `security_event`, page `/admin/security`,
  `GET /api/admin/security-log?type=&user=&from=&to=&page=`): failed sign-ins, 2-step changes and wrong codes,
  recovery codes used, password changes and the admin's resets, role changes, approved and refused sign-up requests,
  locks and unlocks (`AdminUsersController`, `protection/AdminAccountsController`), devices signed out,
  "sign out everywhere", copied cookies, with who, when and from where.
  Other code adds its own events, e.g. `securityEvents.record(SecurityEventType.ACCOUNT_PAUSED, userId, "...")`.
- **One account lookup per request:** `AccountCheckFilter` and `PasswordChangeFilter` share the account they read
  (`SignedInAccount`, kept in a request attribute), so an API call costs one `select` from `app_user`
  (`JobsPageQueryTest` counts the statements). The 2-step rules are checked at sign-in and `DeviceSessionFilter`
  works in memory, so they add no query per request.
- Tests: `TotpTest`, `TwoStepSignInTest`, `DevicesAndSignInHistoryTest`.

### Roles: who may call what

The URL rules, from [SecurityConfig.java](../src/main/java/com/jobhunter/security/SecurityConfig.java):

```java
            .authorizeHttpRequests(rules -> rules
                .requestMatchers(PUBLIC_PAGES).permitAll()
                .requestMatchers(HttpMethod.POST, "/api/register", "/api/setup").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/auth/options").permitAll()
                // Only the admin manages users, sources and fetching
                .requestMatchers("/api/admin/**", "/api/mail/**", "/api/channels/**", "/api/export/jobs.csv").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/refresh", "/api/explore", "/api/paste",
                        "/api/research/import", "/api/research/upload", "/api/companies/**").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PATCH, "/api/companies/**").hasRole("ADMIN")
                .anyRequest().authenticated())
```

`hasRole("ADMIN")` checks the authority `ROLE_ADMIN` (`UserRole.authority()`). API calls that fail get JSON from
`JsonSecurityErrors`: 401 "Please log in", or 403 "You are not allowed to do this" (or the CSRF message). Pages that
fail are sent to `/login`.

A session remembers the role it started with. `AccountCheckFilter` re-reads the account on every `/api/**` call, so
when the admin disables a user or changes his role (`PATCH /api/admin/users/{id}`), it counts at the next click, not
when the session ends. `AppUserService.updateUser` also refuses to let an admin demote or disable himself, and always
keeps at least one enabled admin.

### Data isolation: whose rows

The URL rules say **what** a user may call; data isolation decides **whose rows** he gets:

- Every per-user table has the user's id: `user_job.userId`, `job_match.userId`, `skill.userId`,
  `profile_setting.id` (= the user's id), `application_event.userId`, `contact.ownerUserId`,
  `research_status.userId`, `search_log.userId`.
- Every per-user query takes that id, and the id always comes from `CurrentUser` (never from the request body).
- A record id in the URL is looked up **together with the owner**: `ContactRepository.findByIdAndOwnerUserId`,
  `SkillRepository.findByIdAndUserId`. Another user's contact or skill is simply "not found" (404), so a visitor cannot
  even learn that the id exists. This is the defence against IDOR (insecure direct object reference).
- Reads may take `?userId=` for the admin's "view as"; `CurrentUser.viewUserId` ignores it for visitors. Changes
  use `currentUser.id()`, with one exception: the admin may also set another user's job preferences
  (`PUT /api/profile/preferences?userId=`, `PreferencesApiTest.theAdminMayReadAndSetAnotherUsersPreferences`). A
  user id nobody has gets 404 there (`theAdminAskingForAUserNobodyHasGetsNotFound`).
- In the dashboard, the Admin tab's Users page has a **View as** button on every other user's row. While it is on, a
  yellow bar says "Viewing as *name* · read only" with a **Stop** button, the read requests carry `?userId=`
  (`viewAsUrl` in app.js), and `api()` refuses every change to personal data (`PERSONAL_CHANGE`): the server would
  save it as the admin's own.

[UserDataIsolationTest](../src/test/java/com/jobhunter/userdata/UserDataIsolationTest.java) and
[ContactIsolationTest](../src/test/java/com/jobhunter/contacts/ContactIsolationTest.java) prove these rules with two
visitors and an admin.

### CSRF

The danger: you are logged in, you open a bad website, and its page sends a POST to `localhost:8080` (your browser
adds your session cookie). The defence:

- `CookieCsrfTokenRepository.withHttpOnlyFalse()` puts a random token in the `XSRF-TOKEN` cookie, readable by our own
  pages' JavaScript.
- Every change (POST, PUT, PATCH, DELETE) must send the same value in the `X-XSRF-TOKEN` header (`api()` in app.js
  does it; the login form sends it as the `_csrf` field).
- Another website can make the browser *send* our cookies, but it cannot *read* them, so it cannot put the token in
  the header. `SameSite=Lax` on the session, CSRF and remember-me cookies blocks most cross-site sends anyway.
- A backup in `LocalGuardFilter`: cookies are shared by every port of a host, so a page of another program on this PC
  (say `localhost:3000`) could read the `XSRF-TOKEN` cookie. But the browser names the sending page in the `Origin`
  header, and a page cannot change it, so a change whose `Origin` is not one of the app's own addresses is refused
  (`isSentByThisApp`). With no `Origin` at all (not a browser page), the CSRF token alone decides.

`SecurityConfig.plainCsrfHandler()` uses `CsrfTokenRequestAttributeHandler`, which accepts the cookie's value as it
is (what a page that copies the cookie sends) and loads the token on every request, so the cookie is always there.
[CsrfCookieTest](../src/test/java/com/jobhunter/security/CsrfCookieTest.java) checks this the way a browser meets it:
right token accepted, missing token refused, guessed token refused.

### Host check and safety headers

`LocalGuardFilter` (section 2) refuses requests whose `Host` header is not one of the app's own names. This blocks
**DNS rebinding**: a bad website makes its own domain point at `127.0.0.1`, so the browser thinks
`http://evil.example:8080` is "the same site" and lets the page talk to your local app. The request then carries
`Host: evil.example:8080`, which is refused. The filter also sets a strict Content-Security-Policy (scripts and styles
only from this app, images from this app or `data:` addresses, no inline script or style, and `frame-ancestors
'none'`, so no other website can show the app inside a frame), `X-Frame-Options: DENY`, `nosniff` and
`Referrer-Policy: same-origin` (other websites get no address at all, which is stricter than the common
`strict-origin-when-cross-origin`). `SecurityConfig` adds `Permissions-Policy: camera=(), microphone=(), geolocation=()`:
no page of the app may use them, whatever script might get onto it (`SecurityHeadersTest`).

### Outgoing requests: SSRF guard, robots.txt, politeness

The app makes many requests to addresses that come from outside (a careers URL you paste, a redirect, a link in a
feed). [Http.java](../src/main/java/com/jobhunter/util/Http.java) is the only HTTP client, and every request passes
`requirePublic`:

- only `http` and `https`;
- the host name is looked up, and **every** address it resolves to must be public: never this PC (`127.0.0.1`,
  `::1`), the local network (`10.x`, `192.168.x`, ...), link-local, carrier-grade NAT, multicast or reserved ranges,
  also when they are written as IPv6 (`refusedAddress`);
- redirects are followed by the code itself (`followRedirects(HttpClient.Redirect.NEVER)`), at most 5, and every hop
  is checked again;
- answers are capped (`MAX_BODY_BYTES` = 20 MB), and each call has a hard total time limit (45 seconds for a normal
  call) covering all hops, the look-ups and the download.

This stops **SSRF** (server-side request forgery): nobody can make the app fetch `http://192.168.1.1/admin` or a cloud
metadata address for them. `HttpGuardTest` covers it with a fake DNS resolver.

**robots.txt:** job systems read through endpoints that are not a documented public API (`AtsFeeds.ROBOTS_GUARDED`:
Workday, Phenom, Oracle, Taleo, ...) are read only where the host's robots.txt allows the path.
[RobotsTxt.java](../src/main/java/com/jobhunter/util/RobotsTxt.java) follows RFC 9309: the most specific group for the
app's name (`JobHunterLocal`, the token at the end of the User-Agent) or `*`, the longest matching rule wins, Allow wins
a tie, answers cached 24 hours per host. A disallowed company stays a careers link and the Companies tab says why.
Documented public job-board APIs (Greenhouse, Lever, Ashby, SmartRecruiters, ...) are published for exactly this use
and are read as documented.

**Politeness:** a pause between requests (`jobhunter.polite-delay-ms`), only a few detail pages per company
(`FeedContext`), all Workday sites one call at a time and 2 seconds apart, with no Workday call at all for 20 minutes
after an HTTP 429 (`AtsFeeds.workdayCall`), and a source that failed three times in a row rests for 6 hours
(`RefreshService.resting`, one rule for every run: a refresh of all sources and the scheduled backlog searches leave it
alone; a run by hand, such as **Find jobs** or **Fetch now**, still asks it; see section 6).

**Never done:** logging in anywhere, reading LinkedIn / Naukri / Indeed / Glassdoor / WhatsApp / Telegram channels
automatically (their terms forbid it; they are covered through their own alert e-mails, portal links, the paste box
and the bot inbox), forcing past bot protection, or applying for you.

### Untrusted input

Everything that comes in from outside is treated as hostile:

- **E-mails.** Only the real sender address counts, never the display name. A forged From address is caught by the
  receiving servers' **DMARC** result, which `EmailAlertSource.handle` reads from the `Authentication-Results` header:
  a failed check makes the mail an unknown sender. Mail bodies are cut (`MAX_BODY_CHARS`), and only the newest 800
  mails per folder are read (`MAX_MESSAGES_PER_FOLDER`). Folders are opened `READ_ONLY`.
- **Regular expressions.** Patterns that run on outside text use bounded repetition (`\s{0,3}`, `{1,20}`) and run on
  short pieces (one link, one line, the matcher cuts a description to 12,000 characters), so a hostile 1 MB mail
  cannot make them backtrack for minutes. `AlertLinksSafetyTest` runs every alert pattern on 1 MB of hostile text
  under a time limit.
- **Excel files** (`XlsxReader`): only real zip files; every part, and all parts together, are capped once unpacked
  (`MAX_PART`, `MAX_TOTAL`, `MAX_XML_PART`), so a **zip bomb** cannot fill the memory; the XML is read by jsoup, which
  never loads DTDs or external entities (**XXE**). See `XlsxReaderTest.stopsAZipBomb` and
  `XlsxReaderTest.neverLoadsExternalEntities`.
- **In the browser:** text is set with `textContent` only, links must be `http(s)` or `mailto` (on both sides:
  `IngestService.safeUrl` and `safeHref` in app.js), and the CSP forbids inline script.
- **CSV downloads:** `ExportController.cell` puts an apostrophe before a cell starting with `=`, `+`, `-` or `@`, so a
  job title can never run as a spreadsheet formula (CSV injection).
- **Job preferences** (`ProfileService.cleanList`): control characters become spaces (PostgreSQL refuses a NUL byte
  in a text column), and an item without a letter or digit ("+", "!!") is dropped, because it would match parts of
  other words. A text over 2,000 characters is refused before it is read, and so is an item that is too long (60
  characters for a role, 40 for a word to avoid) or one item too many (10 roles, 15 words): a 400 answer with a
  message that says what to change (`PreferencesApiTest.controlCharactersAndItemsWithoutLettersAreCleanedAway`,
  `aHugeListIsRefusedBeforeItIsRead`).
- **SQL:** every query uses bound parameters (`:userId`, `:q`); outside text is never pasted into the query text. (The
  Jobs page query is put together in Java, but only from fixed pieces of text; the user's values are parameters.)

### Secrets

Mailbox app passwords, the Telegram bot token and 2-step secrets are encrypted with **AES-256-GCM** by
[SecretBox.java](../src/main/java/com/jobhunter/util/SecretBox.java): a random 12-byte IV per value, the result stored
as `v1:<base64>`. The database alone does not reveal them. `SettingsStore.setSecret` / `getSecret` use it for
settings; `MailAccountService.password` decrypts a mailbox's password only to connect.

**Nothing secret in the app folder.** Whoever has a copy of the app folder must not get a single secret, so they all
live in the **private folder** outside it: `-Djobhunter.home`, else the environment variable `JOBHUNTER_HOME`, else
`.jobhunter` in the user folder (`C:\Users\<you>\.jobhunter`). [PrivateFolder](../src/main/java/com/jobhunter/util/PrivateFolder.java) is the
only class that knows the paths, and it lets only the owner open the folder and its files (Windows: a single
`AclFileAttributeView` rule for the owner, which new files inherit; elsewhere `rwx------` / `rw-------`).

- **The key:** `secret.key` in the private folder, or `JOBHUNTER_SECRET_KEY` (base64) on a server
  ([SecretKeyFile](../src/main/java/com/jobhunter/util/SecretKeyFile.java)). Older versions kept it in
  `data/secret.key`. At start-up [PrivateFolderCheck](../src/main/java/com/jobhunter/config/PrivateFolderCheck.java)
  moves it once: copy, read back, compare, then delete the old file. It never makes a new key while an old one exists
  (a new key could not decrypt the saved passwords), and two different keys stop the start with a message naming both
  files. `JobHunterApplication.main` adds this listener, so only the real start moves files, never a test.
- **The settings:** `spring.config.import` lists `./config/local.yml` first and
  `${jobhunter.home:${user.home}/.jobhunter}/local.yml` last; the later import wins, and `jobhunter.home` also matches
  the environment variable `JOBHUNTER_HOME` (Spring's relaxed names). An old `config/local.yml` that still holds a
  password, secret, token or key gets one WARN line per start, naming the settings, never their values.
- **Never out of the server, never into a log:** API answers say *saved* (`hasPassword`, `configured`), never the
  value. Every address and error text that is logged, saved as an error or shown goes through one helper,
  [SecretMask](../src/main/java/com/jobhunter/util/SecretMask.java): `/bot<token>/` becomes `/bot***/`, the values of
  `key`, `app_key`, `api_key`, `token`, `secret`, `password`, `code`, `client_secret` (and OAuth tokens) become `***`,
  as does `user:password@` in an address. `Http` builds its error messages with it (also for a malformed address, whose
  JDK message would repeat the whole URL), and so do `RefusalLog`, the Telegram, RSS and mailbox readers and
  [MaskedRequestLog](../src/main/java/com/jobhunter/config/MaskedRequestLog.java), which swaps Tomcat's access-log valve
  for one that masks each request line (the Google login's `?code=...` included).
- **Sharing:** `make-share-zip.bat` / `.ps1` zips only the source, docs, scripts and company lists, then reads the zip
  back and deletes it if any name or text looks like a secret (Telegram token, `GOCSPX-` secret, `AIza` key, a PEM
  block, a `password:` with a value in a `.yml`, a Gmail app password).

---

## 6. Background work

`@EnableScheduling` on `JobHunterApplication` switches Spring's scheduler on, and Spring Boot supplies the
`TaskScheduler` that `RefreshService` plans the refresh on. The refresh is only *started* on the scheduler's thread;
the long work runs on its own thread. (The Telegram poll and the nightly clean-up are `@Scheduled` methods; they are
short and run on the scheduler's thread itself. Spring Boot gives the scheduler one thread by default, so these jobs
never overlap.)

| Trigger | Where | What |
|---|---|---|
| the admin's cron, planned with `TaskScheduler` and `CronTrigger` (`RefreshService.reschedule()`) | `RefreshService.scheduled()` | starts a full refresh, then the backlog searches |
| every N minutes (`AdminSettings.backlogEveryMinutes`, default 30), `TaskScheduler.scheduleAtFixedRate`, planned by `reschedule()` while the cron is on | `RefreshService.scheduledBacklogSearch()` | the light backlog search: the next few backlog searches on the same worker (skips when a run is going on; a scheduled refresh coming meanwhile waits for it) |
| one worker thread, "refresh" | `RefreshService` | runs the sources one after another; also "Find jobs" and "Fetch now" |
| a pool of 4, made for one pass and shut down after it | `CompanyFeedSource.run` | reads four companies at the same time |
| one worker thread, "rescore" | `RescoreService` | re-scores one user's jobs after he changed his skills or preferences |
| the JVM's common pool (a parallel stream) | `MatchService.evaluateAllFor` | scores a batch of jobs on every processor core |
| small "http-dns" threads | `Http.requirePublic` | look a host name up with a time limit |
| `@Scheduled(fixedDelay = 120_000, initialDelay = 30_000)` | `TelegramBotSource.poll()` | asks Telegram for new bot messages |
| `@Scheduled(cron = "0 30 3 * * *")` | `MaintenanceService.run()` | daily clean-up at 03:30 |

### The refresh (cron)

`jobhunter.refresh-cron` is `"0 15 */4 * * *"` in `application.yml`: the default schedule. Spring cron has **six**
fields, seconds first: second 0, minute 15, every hour divisible by 4. So the refresh starts at 00:15, 04:15, 08:15,
12:15, 16:15 and 20:15. To refresh every 5 hours you would write `"0 15 */5 * * *"`, but note that `*/5` means "hours
0, 5, 10, 15, 20", so the last gap of the day (20:15 to 00:15) is only 4 hours.

The admin changes the schedule in **Admin → Settings** (`admin.js`): presets "Every 4 hours", "Every 5 hours", "Every
6 hours", "Twice a day" and "Off", or a cron of his own. `PUT /api/admin/settings` (`AdminSettingsController`) saves it
with `AdminSettings.change`, which checks it first (`checkedCron`): `-` for off, or a valid Spring cron
(`CronExpression.parse`) that runs at most once an hour (it looks at the next 48 runs, `MIN_TIME_BETWEEN_REFRESHES`).
Anything else is refused with a 400 message that says what to fix, and nothing is saved. The saved value is an
`app_setting` row (`refresh.cron`), which wins over `application.yml`. Then the controller calls
`RefreshService.reschedule()`:

```java
    public synchronized void reschedule() {
        if (plannedRefresh != null) plannedRefresh.cancel(false);
        plannedRefresh = null;
        String cron = settings.refreshCron();
        if (AdminSettings.isOff(cron)) {
            log.info("The scheduled refresh is off");
            return;
        }
        try {
            // CronTrigger works out each next start from the cron, in this computer's time zone
            plannedRefresh = scheduler.schedule(this::scheduled, new CronTrigger(cron));
```

The old plan is cancelled and the new one made inside one `synchronized` method, so there is never more than one plan
(`AdminSettingsTest.manyChangesLeaveExactlyOnePlanAndTheDashStopsIt`), and a change counts at once, without a restart
(`changingTheScheduleMovesThePlannedRefreshAtOnce`). The page shows the schedule in words (`CronText.describe`: "every 4
hours, at minute 15") and its next three runs (`AdminSettings.nextRefreshes`). The value `-` (Spring's
`Scheduled.CRON_DISABLED`) switches the schedule off; the tests use it (`jobhunter.refresh-cron=-`).

What one refresh does (`RefreshService.runAll`):

- a source the admin has **switched off** (Admin → Sources → All sources) is left out, without a run row, so the
  table keeps its last real run. Each switch is an `app_setting` row `source.<name>.enabled` ("true" or "false";
  no row means on), read and written by `service/SourceSwitches` and changed with
  `PUT /api/admin/sources/{name}/enabled` (`admin/AdminSourcesController`, ADMIN only, CSRF token). The check sits
  in one place, `RefreshService.switchedOnSources()`: the refresh, its **Run** buttons, **Find jobs**, the backlog
  searches and **Fetch now** all loop over that list only, so an off source is never asked, not even by hand (the
  Overview's "sources with errors" counts only these too). The Telegram bot's own 2-minute poll checks the same
  switch (`TelegramBotSource.poll`). The jobs the source found stay; they
  close by the closed-job rules once they are no longer seen. A source can carry a short `termsNote()` that the page
  shows under its name (Remotive: switch it off before a public launch). Tests: `SourceSwitchesTest`;
- a source that is not set up (`configured()` is false, for example a missing API key) is recorded as "skipped";
- a source whose last three runs all failed **rests** for 6 hours after the newest of them started
  (`RefreshService.resting`). That is one rule for every run that is not started by hand: a refresh of all sources
  (the schedule, the start-up catch-up, **Refresh all**) skips the source, and so do the backlog searches of the
  scheduled refresh. Runs by hand still ask it: the source's own **Run** button (and **Check all now** for the
  mailboxes), **Find jobs** and **Fetch now**;
- otherwise `fetch()`, then `ingest.ingest(raws)`, and one `SourceRun` row with the counts (fetched, matched, added)
  or the error. One failing source never stops the others.

"Find jobs" (admin only, `POST /api/explore`) uses the same worker: `RefreshService.explore(terms)` asks every source
that can search by keyword (`searchable()`) for up to 5 words right now (`MAX_TERMS`; a word over 60 characters is not
sent). Visitors search the jobs already collected (the `q` filter of the Jobs page).

### The search backlog

A search on the Jobs page that finds few jobs tells the admin what the catalogue lacks. The search backlog (package
`search`) takes those searches to the job sites:

1. The Jobs page asks `GET /api/jobs` while the user types, but only a search the user **committed** counts: the page
   adds `record=1` on Enter, the Search button or a pause of 2.5 seconds in typing; without it nothing is logged
   (`SearchLogTest.withoutRecordNothingIsLogged`, `theKeystrokesBeforeTheCommitAreNotLoggedOnlyTheCommittedSearch`).
   Before, every keystroke was logged, so the backlog filled with "java i", "java in" ... and "b;", and the explores
   sent them to the job sites. After the Jobs page is read, `ApiController.logSearch` passes a committed search to
   `SearchLogService.record`, but only a search of the whole job list: status ACTIVE, ALL or NEW, and no source, company
   or "Find jobs" (`foundBy`) filter. A search inside one's own lists (Saved, Applied, ...) or of one source says
   nothing about what the catalogue lacks, so it never reaches the job sites
   (`SearchLogTest.aSearchInsideTheUsersOwnListsOrOfOneSourceOrCompanyIsNotLogged`). What the admin sees through
   **View as** is not a search of his own, so it is not logged either.
2. The text is cleaned first (`SearchText.forBacklog`): lower case, single spaces, punctuation noise out (letters,
   digits, spaces and the `+ # . -` of c++, c#, .net, node.js stay: "Java/Spring, Boot!" is "java spring boot"). It is
   not logged at all when it has fewer than 3 letters, no word of 2 letters that is not a stop word ("b;", "jo",
   "jobs in"), or looks like contact details (`SearchTextTest`).
3. A search that types the same user's previous search on, cuts it back or corrects it within 2 minutes
   (`SearchLogService.REFINE_WINDOW`, `SearchRefinement`: one text starts with the other, or both have the same words
   with a typo or two each; short words must match more closely, so "java" and "jira" stay two searches) **replaces**
   that log row: "python dev", then "python developer", is one search (`SearchLogTest.aSearchTypedOnStepByStepWithinTwoMinutesIsOneSearch`).
   A WAITING backlog row that only the replaced search put there becomes the finished search, or goes when the
   finished one has enough stock; a row other people searched, or one already explored, stays with one search less
   (`aWaitingBacklogSearchOfOnlyThisUserBecomesTheFinishedSearch`, `aBacklogSearchSomebodyElseMadeStaysWhenOneUserTypesOn`).
   Different searches, and the searches of different users, stay apart (`SearchRefinementTest`).
4. `SearchLogService` writes a `search_log` row with the search's **stock**: the open jobs of the whole catalogue that
   the Jobs page's search finds for the text, with the very same words, synonyms and texts as the page
   (`JobPageQuery.countOpenForSearch`, closed jobs and application-mail jobs left out), so a search the page answers
   well is never queued as "found few", and one it cannot answer is
   (`SearchLogTest.theStockCountsWhatThePageFindsForTheWordsAndTheirSynonymsNotTheWholePhrase`). It is counted only
   for a search that is really logged (not a repeat), so paging costs no extra query.
   The person's own filters (skill mode, minimum score, days) do not count: "java" with a minimum score of 100 shows
   nothing, yet has stock (`SearchLogTest.theStockIsCountedInTheWholeCatalogueNotThroughThePersonsOwnFilters`). A
   search with less stock than the backlog threshold (`AdminSettings.backlogMinResults`, default 5, so 1 job too) is
   counted in `search_backlog`, where a new search starts as WAITING.
5. The **light backlog search** (`RefreshService.scheduledBacklogSearch`) runs every `AdminSettings.backlogEveryMinutes`
   (default 30, 15 to 240) and explores the next `backlogPerRun` searches of the queue (default 2, 1 to 10), so a search
   is fetched within the hour, not at the next 4-hourly refresh. `reschedule` plans it with the refresh
   (`planBacklogSearches`), only while the scheduled refresh is on ("-" stops both). It runs on the refresh worker, so
   never during another run: it skips that time. A scheduled refresh that comes while it runs waits and starts right
   after it (`refreshWaiting`), so the 4-hourly refresh is never lost
   (`SearchBacklogTest.aScheduledRefreshThatComesDuringALightBacklogSearchRunsRightAfterIt`). Like the scheduled
   refresh it asks only switched-on sources and leaves a resting one alone; robots.txt and the Workday limiter are the
   sources' own, as for every explore. The admin sets both numbers on the Search backlog card of Admin → Settings,
   which also shows the next one.
6. After the sources, the scheduled refresh runs
   `exploreBacklog(backlog.dueForExplore(settings.backlogPerRefresh()), false)`: the most searched WAITING searches
   (most users first, then most searches; 5 per refresh by default), and FETCHED ones fetched more than 7 days ago that
   somebody searched again since. They are searched 5 at a time, each batch like one "Find jobs". `exploreRun` returns
   an `ExploreResult` (sources asked, sources that answered, what the failed ones said): the batch is marked FETCHED
   only when at least one source answered (`markFetched`, which also resets the failed attempts). When every source
   asked failed, `markFailed` counts one failed attempt and keeps the reason (`failedAttempts`, `lastError`); after
   `MAX_FAILED_ATTEMPTS` (3) in a row the search is FAILED and `dueForExplore` no longer picks it. A batch that no
   source was asked for (for example because every searchable source rests) stays as it is for the next refresh.
   `CompanyFeedSource` counts as failed when not one company answered (it throws), not as "answered with nothing".
   The jobs an explore finds are stored by `IngestService` with `Job.foundBy` = the backlog's text, so the Jobs page
   finds them by the search and by the "found by" filter
   (`SearchBacklogTest.aBacklogSearchStoresTheJobsItFoundWithTheSearchAsFoundBySoTheJobsPageFindsThem`).
7. **The visitor is told.** For a search of the whole list that is in the backlog (WAITING, FETCHED or FAILED, never
   IGNORED), `GET /api/jobs` adds `searchStatus` (`SearchLogService.statusOf`), with or without `record=1`:
   `{"queued": true, "query": "python developer", "status": "WAITING", "nextExploreAt": "2026-12-28T10:30:00Z",
   "lastFetchedAt": null}`. `nextExploreAt` is about when the job sites are searched for it: the light backlog search
   that has its turn (its place in the queue, `backlogPerRun` per run, every `backlogEveryMinutes`), null when none is
   planned (FAILED, a FETCHED search not due again, or the schedule off). The page shows "We are searching more job
   sites for ..." (`SearchLogTest.theJobsAnswerTellsTheVisitorThatTheSearchIsQueued`).
8. **Admin → Search backlog** lists the searches page by page. **Fetch now** (`POST /api/admin/search-backlog/{id}/fetch`)
   explores one at once, as a run by hand, so it also asks a resting source
   (`SearchBacklogTest.aSourceRestingAfterThreeFailuresIsLeftAloneByTheScheduleButNotByFetchNow`). **Ignore** and
   **Restore** (`PATCH`) set IGNORED or WAITING; the schedule never explores an IGNORED search
   (`anIgnoredSearchIsNeverExplored`). A FAILED search shows its reason, and **Retry** is the same `PATCH` to WAITING,
   which starts its failed attempts from zero (`theAdminSeesWhyASearchFailedAndRetriesItWithFreshAttempts`). FETCHED
   and FAILED cannot be set by hand. `SearchBacklogMigration` removes the old check list of the status column
   (`search_backlog_status_check`) from a database made before FAILED existed.
9. `SearchCleanupMigration` (start-up, order 6, one transaction, safe at every start) applies these rules to the rows
   the keystroke logging left: a log row `forBacklog` refuses goes, an old text with punctuation is written cleaned,
   and a log row the same user's next search typed on or corrected within 2 minutes goes (of "java i" ...
   "java internship" only "java internship" stays). A backlog search goes when its text is refused, or was only such a
   half-typed search (no log row has it any more; one another user searched on its own stays); two rows of one search
   become one. The jobs those explores found stay (real postings; the closed-job rules age them out), but their
   `Job.foundBy` is cleared, so they no longer say "Found by 'b;'". It writes one log line with the counts and the
   removed backlog texts; a problem is only written to the log, and the app starts as usual
   (`SearchCleanupMigrationTest`).

### The companies workbook and the company discovery

Package `companies` turns a list of 1,000 companies into job feeds, slowly and politely:

1. **Import** (`POST /api/admin/companies/import`, admin only; `?preview=true` first; `fileName`, `missingCompanies`
   = KEEP | STOP_READING, `missingContacts` = KEEP | WITHDRAW_SUGGESTED | WITHDRAW_ALL). `CompanyWorkbook` reads an .xlsx
   (with `research/XlsxReader`) or a CSV file (`CsvFile`: comma, semicolon or tab; UTF-8, UTF-16 or Windows-1252).
   Tables are recognised by their headers (`CompanyWorkbook.Column`: every column with the headers it accepts; the sheets
   "Companies" and "HR contacts" keep their role); a table with an HR column holds contacts, any other one companies,
   and an HR table gives the companies too when the file has no companies table (one sheet with everything). A file
   with no usable table is refused with what is missing; `CompanyTemplate` makes the template (`GET .../template.xlsx`,
   `.../template/companies.csv`, `.../template/hr-contacts.csv`; `GET .../columns` lists the headers), and its example
   row is never imported. The addresses are taken from the cells' hyperlinks, Google search shortcuts left out.
   `CompanyMatcher` finds the known company of each row (same name, same LinkedIn page, same name without "Pvt
   Ltd"/"Technologies", same own careers website; a job platform such as Freshteam or a website two rows share
   identifies nobody), so a re-import changes nothing (`CompanyImportTest.importingTheSameFileAgainChangesNothing`).
   A known company keeps its name, `atsType` and feed. A preview is the same import in a transaction that is rolled
   back; it groups each table's rows into new, updated (with the fields), unchanged and missing
   (`CompanyImportService.Groups`, the first 50 names each). Missing companies are the ones an import added (`lists`
   has "workbook") that no row matched, and only when the file has companies at all; STOP_READING only sets
   `enabled = false`. A job system that shows in the careers address itself (jobs.lever.co/acme) is taken at once,
   without a request. Every import is noted in `company_import` (`CompanyImportRecord`: date, file name, admin, counts,
   choices; the last 50 are kept; `GET /api/admin/companies/imports`). Tests: `CompanyFileFormatsTest`,
   `CompanyReimportTest`.
2. **HR contacts** go to `contacts/WorkbookContactImport`: owned by the admin, SUGGESTED, source "workbook", checked by
   `ContactFormat` like typed contacts (a bad e-mail or profile is counted as "not usable"). The same contact is the
   same e-mail address or LinkedIn profile, or a company's only earlier inbox (person of the same name) whose address
   (profile) the file no longer has. A SUGGESTED workbook contact takes the file's values; a PUBLIC one keeps them and
   gets one `contact_sheet_change` row per changed field (`ContactSheetChange`), which `SuggestionReview` lists
   (`GET /api/admin/contacts/review/changes`) to accept or ignore (`POST .../changes/{id}/accept` or `/ignore`; an
   ignored change stays ignored while the file brings the same value); hand-added and rejected contacts only get empty
   fields filled in. Withdrawing missing contacts deletes SUGGESTED workbook contacts (or makes them PRIVATE when the
   admin worked with them: a status, follow-up or job) and, with WITHDRAW_ALL, makes PUBLIC ones PRIVATE through
   `HrDirectoryService.setVisibility`. `SuggestionReview` (`/api/admin/contacts/review`) lists the waiting ones company
   by company, and one decision approves a company's team inboxes or people through `HrDirectoryService.setVisibility`,
   the same rule as a single Approve.
3. **Discovery.** `CompanyDiscoveryStep` is a `JobSource` that adds no jobs: RefreshService runs it in every refresh
   before the company feeds (non-`CompanyFeedSource` sources first), so a reader it finds is read by the same refresh
   (`CompanyImportTest.theAdminSeesTheProgressAndTheDiscoveryRunsWithEveryRefreshBeforeTheCompanyFeeds`), and "Check
   the next ... now" starts only it. `CompanyDiscovery` takes the next `DiscoverySettings.perRun()` companies (the
   admin's "careers pages to check per run", an AppSetting `discovery.per-run`, default 100, 10..500;
   `PUT /api/admin/companies/discovery/settings {"perRun":200}`) with a careers page and no reader (never checked
   first), and for each makes at most one request: robots.txt must allow the careers page (`util/RobotsTxt`;
   unreadable = WAITING, tried next time), then `util/Http` reads it and `AtsDetector.detectPage` looks for a job
   system. Found and readable: DETECTED, the company gets `atsType`/`atsParams`, but a feed read through the company's
   own site (`AtsFeeds.ROBOTS_GUARDED`, Workday excepted) only when its robots.txt allows the feed's addresses too.
   Otherwise LINK_ONLY (no system, robots.txt says no, Cloudflare check, HTTP 401/403) or FAILED (gone, error), checked
   again after 30 days; a DETECTED company without a reader now is checked at once. **Check all now**
   (`POST .../discovery/check-all`, `.../check-all/stop`) runs the same checks over every due company on its own
   thread (`CompanyDiscovery.startCheckAll`; an `AtomicBoolean` keeps it and a refresh's run from checking at the same
   time, without blocking the refresh), with `CheckAllProgress` (checked, found readers, link only, failed, waiting)
   in `GET .../discovery`; `POST .../discovery/read-new` then runs the company feeds. Workday pages are never requested
   here, so Workday's shared limit stays with the refresh's Workday limiter. Tests use a fake page reader and fake
   robots.txt answers (`CompanyDiscoveryTest`, `DiscoveryAdminTest`), never the network.
4. **Job system types** (`AtsTypes`): a reader (`AtsFeeds.SUPPORTED`), a system the app only recognises (darwinbox,
   custom, ...), undecided (nothing, "unknown", "none") or a guess with a question mark ("successfactors?", written by
   the research file and by `CompanyFeedSource` when a reader's parameters are missing). A guess cannot be read, so it
   is stored as "unknown" (`CompanyDiscovery.normaliseStoredTypes` at start-up, with the guess in the note; and
   `CompanyService` when it loads `data/companies-feeds.json`), and an entry of that file without a reader never
   replaces a reader found since (`AtsTypes.keepsStoredReader`). `CompanyCoverage` puts every company in one group
   (with a job reader, link only, waiting, without a careers page, switched off) for Admin → Companies and the Overview.
5. **Import folder** (`ImportFolder`, `jobhunter.imports.folder`, default `data/imports`, empty = off): at start-up
   (ApplicationReadyEvent, order 5: after the company files, before the start-up refresh at 10) every .xlsx / .csv
   there goes through `CompanyImportService.importFile` for the first admin (KEEP_ALL), and is renamed
   `<name>.imported-<date>`, or `<name>.failed-<date>` with `CompanyImportRecord.failure` in the history
   (`ImportFolderTest`). `src/test/resources/config/application.properties` switches the folder off for every other
   test, so no test ever touches the real one.

### The start-up catch-up rule

```java
    @EventListener(ApplicationReadyEvent.class)
    @Order(10)
    public void onStartup() {
        reschedule();
        // Refresh at once when the data is stale: the very first start, or the last complete refresh is older than
        // the 4-hour schedule (for example the app was closed in the middle of one). The schedule takes over after.
        if (props.isRefreshOnStartup() || (props.isFirstRunRefresh() && stale())) start(null);
    }
```

`reschedule()` plans the first scheduled refresh (the admin's saved schedule, or the default). `stale()` looks at the
newest run of the company feeds. They always run last and a run is saved only when its source finishes, so their
newest **finished** run marks the last complete refresh. Never finished, or finished more than 4 hours ago (`STALE_AFTER`, the default
schedule's gap, whatever schedule the admin chose): refresh now. `jobhunter.first-run-refresh: false` turns this off.

### Mailbox sync

There is no separate mail job: `EmailAlertSource` is the source `email-alerts`, so every refresh reads the mailboxes.
The admin's **Check all now** button on the Mailboxes tab (`POST /api/mail/check`) runs a refresh of that one source.
For each enabled mailbox (`EmailAlertSource.sync`):

- it connects with IMAP over TLS, with full certificate checks (`MailAccountService.session`; the one exception is a
  mail server on this PC, such as Proton Mail Bridge, with its own certificate), and opens each configured folder
  (`MailAccount.folders`, comma separated) read-only;
- it reads the mails received since the last check minus 2 days (the first check looks back `firstSyncDays`, 30 by
  default), newest first, at most 800 per folder;
- each mail is remembered in `processed_email` by its Message-ID, so a mail found again (in another folder, or under a
  Gmail label) is handled once;
- job-alert mails become `RawJob`s; status mails go to `ApplicationTracker.record(owner, statusMail)`, where the owner
  is the mailbox's `ownerUserId` (the admin by default).

`ApplicationTracker.advance` only moves an application forward (applied → assessment → interview → offer); a rejection
ends it unless there is an offer, and an older mail never undoes a newer step. It changes the stage only: the user's
saved and hidden flags stay as they are. New Gmail and Google Workspace
mailboxes read the folder `[Gmail]/All Mail` by default (`MailAccountService.GMAIL_ALL_MAIL`, the preset's folder), so
job mails that you archived or that a filter kept out of the inbox are read too; **Also read Spam** adds
`[Gmail]/Spam`. Mailboxes connected before keep their folders. (Promotions, Social and Updates are only labels on inbox
mail, so INBOX already has those.)

### Telegram bot

`TelegramBotSource.poll()` asks the official Bot API for new messages every 2 minutes (one small request). The first
private chat that writes to the bot after you connect it becomes its owner. Besides that chat, the bot reads only
channels where the owner made it an administrator; everyone else is ignored.

### Re-scoring after a skill or preference change

When a user adds, changes or deletes a skill, changes his experience range, or saves his job preferences,
`ProfileService` publishes `ProfileChangedEvent`.
[RescoreService.java](../src/main/java/com/jobhunter/service/RescoreService.java) listens:

```java
    /** Runs only after the change was committed, so the new rules are read from the database. */
    @TransactionalEventListener(fallbackExecution = true)
    public void onProfileChanged(ProfileChangedEvent event) {
        matcher.forgetUser(event.userId());
        rescoreInBackground(event.userId());
    }
```

- `forgetUser` drops the user's cached rules in `MatchService`; they are built again from the database on next use.
- `rescoreInBackground` queues one re-score on the "rescore" thread and returns at once, so the Skills tab answers
  immediately. Five quick edits queue one re-score, not five (the `queued` set).
- `rescoreUser` walks the whole catalogue in batches of 500, **newest jobs first**
  (`findTop500ByIdLessThanOrderByIdDesc`), each batch in its own short transaction (`TransactionTemplate`). The newest
  jobs are what the user looks at first, and each batch shows up as soon as it is saved.

### Closed jobs

`ClosedJobService` decides when a stored job is closed (`Job.closedAt`, `closedReason`). Its two numbers are the
admin's (**Admin → Settings → Closed jobs**, `AdminSettings.closeAfterMissingReads()` and `closeNotSeenDays()`, read
at every refresh); until he saves his own, the defaults are the named constants `DEFAULT_MISSING_READS` (2) and
`DEFAULT_NOT_SEEN_DAYS` (30). The guards of rule 1 stay fixed constants:

1. **Rule 1, boards read whole.** `CompanyFeedSource.WHOLE_BOARD_SYSTEMS` lists the job systems whose reader gets a
   company's complete board in one answer, without search words or caps (Greenhouse, Lever, Ashby, Workable,
   Recruitee, Breezy, BambooHR, Keka, Zoho Recruit, Freshteam, Personio, JazzHR, Pinpoint). A refresh notes each such
   board it read without an error (`completeReads()`, a `BoardRead`), and after the ingest `RefreshService` calls
   `afterCompleteRead(board, result.listedJobIds())`: an open job of that board (source = the system, source detail =
   the company) that the answer did not name gets one more missed read (`Job.markMissing`: `missingReads` counts the
   complete reads in a row without it, and the first one sets `missingSince`: "May be closed" on the card,
   `Job.isStale()`). When the count reaches `closeAfterMissingReads` (default 2, allowed 1 to 10) it is closed,
   `OFF_THE_BOARD`; with 1 that is the first read without it. A job that was "May be closed" before the count existed
   (`missingSince` without `missingReads`) counts as one missed read (`Job.missedReads()`), so with the default it
   closes at its next missed read, as before. `isBelievable` skips a read that looks broken (it neither counts nor
   resets): an empty answer, or more than `MAX_SHARE_MISSING` (80 %) of a board with at least
   `MIN_JOBS_FOR_SHARE_CHECK` (10) open jobs left out. A failed read is never a `BoardRead`.
2. **Rule 2, everything else.** Systems searched by word (`AtsFeeds.searchCapable`), Teamtailor and Radancy (page
   limits), SmartRecruiters (India postings, at most 100), the job APIs and remote boards (searches, the newest jobs
   only, or a first page), alert e-mails, Telegram, RSS and paste cannot prove that a job is gone. After every refresh
   of **all** sources `closeJobsNoLongerSeen()` closes the open jobs whose `lastSeen` is older than `closeNotSeenDays`
   (default 30, allowed 7 to 365), with the reason `notSeenFor(days)` ("not seen for 30 days"; `NOT_SEEN` is the
   default one). It runs right after the reads, so a job still listed anywhere has just been seen, and a month with the
   app closed closes nothing by itself. A job made from someone's application e-mail is never closed.
3. **Lists.** `JobPageQueryImpl` adds `j.closedAt is null` to every job list (Active, New, All: `JobFilter.openJobsOnly`)
   and so to the CSV download, so a closed job leaves them (and their searches) at once; the user's own lists (Saved,
   Hidden, the stages) keep it, and `JobView.closed` tells the page.
4. **Reopening.** `IngestService.updateSeenAgain` calls `Job.listedAgain()` for a sighting at least as trustworthy as
   the job's own source (it also starts the count of missed reads over).
5. **The admin's numbers.** `AdminSettings` keeps them as `app_setting` rows (`closed-jobs.close-after-missing-reads`,
   `closed-jobs.close-not-seen-days`, `closed-jobs.delete-closed-after-days`; the third is the clean-up's, see
   Maintenance). `PUT /api/admin/settings/closed-jobs` (`AdminSettingsController`; ADMIN only through `/api/admin/**`,
   with the CSRF token) takes `closeAfterMissingReads` (1 to 10), `closeNotSeenDays` (7 to 365) and
   `deleteClosedAfterDays` (7 to 365, or 0 = never), answers with the whole `SettingsView` (also
   `GET /api/admin/settings`), and keeps a field that is left out. `changeClosedJobs` checks every value before it
   saves any, so one wrong number refuses the whole change with 400 and the reason (`AdminErrorHandler`), e.g. "Days
   unseen before a job is closed must be between 7 and 365". A value edited by hand in the database is kept within
   those limits when it is read (a number of days to delete below 0 means never: keeping is the safe side). The card
   in `admin.js` (`buildClosedJobs`) has its own Save, a "Never delete" tick box, a warning when the reads are 1, and
   the fixed rule in words: jobs someone saved or applied for are never deleted.

Tests: `ClosedJobsTest` (a fake company board behind the real `CompanyFeedSource` and `RefreshService`: the defaults,
an older "May be closed" job, 1 and 3 missed reads, 7 days unseen, deleting after 7 days and never) and
`AdminSettingsTest` (the defaults, saving, the 400 answers, the limits for values edited in the database, ADMIN only
and the CSRF token).

### Maintenance

`MaintenanceService.run()` runs every night at 03:30 and once at start-up. The catalogue is shared, so a job is removed
only when nobody needs it:

- jobs closed more than `AdminSettings.deleteClosedAfterDays()` days ago (the admin's number, 7 to 365; the default
  is `DELETE_CLOSED_AFTER_DAYS`, 30) are removed, unless somebody keeps them: a user saved it, applied (a stage after
  NEW), wrote notes, has an application event or an HR contact for it. Those stay, marked closed, whatever the number,
  so personal history survives (`ClosedJobsTest.aJobClosedForOver30DaysIsDeletedWithItsRowsUnlessSomebodyKeepsIt`).
  With **Never delete** (0, `AdminSettings.NEVER_DELETE`) this step is skipped: no closed job is removed for being
  closed (the next two steps do not look at that setting);
- jobs older than 30 days that were scored but fit nobody, and that no user touched, are removed once they are no
  longer open (closed, or not seen by any source for the admin's `closeNotSeenDays`): an open job always stays, even
  one that fits nobody today (an internship nobody has the skills for yet is still a real opening, and a search shows
  it; `NightlyCleanUpTest`); a job in somebody's application timeline stays too;
- jobs that everybody who touched them hid more than 60 days ago, and that fit nobody else, are removed once they
  are no longer open (as above);
- a job that has HR contacts is never removed.

The removal deletes the users' `job_match` and `user_job` rows for those jobs first, 500 ids at a time (plain JPQL
`delete ... where jobId in :ids`, the same on H2 and PostgreSQL).

### Start-up waits for the database

`spring.datasource.hikari.initialization-fail-timeout: 60000` makes the connection pool try for up to 60 s (once a
second) before the app gives up, instead of stopping at once when PostgreSQL is still starting. The pool waits
silently, so `config/DatabaseStartupWait` (a `BeanPostProcessor`: Spring hands it the pool before anything uses it)
tries one plain JDBC connection first and, when that fails, writes "Cannot connect to the database yet (reason):
waiting up to 60 s for it". `start-job-hunter.bat` checks the exit code of `start-database.ps1`: 1 means the database
did not start, and then the app is not started (the script shows the last lines of PostgreSQL's log).

### The log explains refusals

`util/RefusalLog.write(request, status, message)` writes "Refused METHOD /path (status): message" at INFO. Every error
handler calls it just before it answers: `AdminErrorHandler`, `ContactsErrorHandler`, `SecurityErrorHandler`, the
`@ExceptionHandler` methods of `ApiController`, `ChannelsController`, `MailController`, `PreferencesController` and
`ResearchController`, `JsonSecurityErrors` (403; a 401 is the normal answer after a session ends and is not written)
and `LocalGuardFilter`. Only the answer's own message is written (for a body that is not JSON a fixed text, because
the parser's message may quote the body), never a request body, password or token; line breaks are removed so a
message cannot fake a log line. `LoginFailureHandler` writes a refused login (the user name typed, never the
password) and a refused Google sign-in with its reason. Test: `RefusalLogTest`.

### Start-up order

Before any bean exists, while the settings are read (`ApplicationEnvironmentPreparedEvent`), `PrivateFolderCheck`
prepares the private folder and moves an old secret key into it, or stops the start when two different keys exist
(see [Secrets](#secrets)). Then several beans do something when the app is ready
(`@EventListener(ApplicationReadyEvent.class)`), in this `@Order`:

| Order | Method | What |
|---|---|---|
| 0 | `CompanyService.loadSeed` | loads the company files into the `company` table and builds the in-memory index |
| 1 | `SavedHiddenMigration.moveOldStatusesToFlags` | an old SAVED / HIDDEN status becomes the saved / hidden flag, stage NEW (changes nothing once done) |
| 1 | `RegionSettingsService.useSavedRegions` | the admin's regions (Admin → Settings → Regions) replace the default list in `service.Regions` |
| 2 | `MailAccountService.migrateFromConfig` | moves an old mailbox from `local.yml` (`jobhunter.email`) into the database, once |
| 4 | `CompanyListMigration.onStartup` | gives the company rows from before managed lists their list (the first time: makes the Salesforce and SDE lists); changes nothing once done |
| 5 | `ResearchService.onStartup` | imports the Company-lists workbook when it changed (into its two lists) |
| 6 | `SearchCleanupMigration.onStartup` | removes the keystroke-by-keystroke searches and scraps from the search log and the backlog, clears their "Found by" on the jobs (changes nothing once done) |
| 10 | `RefreshService.onStartup` | plans the schedule (`reschedule`), then the catch-up rule above |
| 20 | `MaintenanceService.onStartup` | the clean-up above |
| last | `JobKindBackfill.onStartup` | gives the jobs without a kind theirs (region, years, type; 500 a transaction, counts in the log), and the jobs abroad their region again when the regions changed since the last start |

`JobsMigration.dropOldSkillRule` also runs at start-up (no order): it drops a unique rule on skill names from the
single-user version, which would stop two users from having the same skill.

---

## 7. Data model

```mermaid
erDiagram
    app_user ||--o{ user_job : "own status and notes"
    app_user ||--o{ job_match : "own scores"
    job ||--o{ user_job : "tracked by"
    job ||--o{ job_match : "scored for"
    app_user ||--o{ skill : "has"
    app_user ||--o| profile_setting : "has"
    app_user ||--o{ application_event : "timeline"
    job |o--o{ application_event : "about"
    app_user ||--o{ contact : "owns"
    job |o--o{ contact : "for"
    app_user ||--o{ research_status : "sets"
    company_list ||--o{ research_row : "companies"
    research_row ||--o{ research_status : "status per user"
    app_user ||--o{ mail_account : "owns"
    mail_account ||--o{ processed_email : "remembers"
    app_user ||--o{ search_log : "searched"
```

| Table (entity) | What one row is | Key columns |
|---|---|---|
| `job` (`Job`) | one opening in the shared catalogue | unique `dedupeKey`; `source`, `title`, `company`, `location`, `url`, `firstSeen`, `lastSeen`, `expMin`/`expMax`, `remote`, `overseas` (abroad: true / false / null = unknown place), its kind (`region`: the admin's region abroad or null; `expMinYears`/`expMaxYears`: the years asked; `jobType`: INTERNSHIP / FULL_TIME / CONTRACT / PART_TIME, see "Regions and job kinds"), `missingSince`, `missingReads` (complete board reads in a row without it; null while listed), `closedAt`, `closedReason` (the old `stale` column is no longer read) |
| `job_match` (`JobMatch`) | one user's score for one job | unique (`userId`, `jobId`); `score`, `relevant`, `matchedSkills`; index (`userId`, `score`) |
| `user_job` (`UserJob`) | one user's own state for one job | unique (`userId`, `jobId`); `status` (the application stage), `saved`, `hidden`, `notes`, `appliedAt`, `statusChangedAt`. No row = NEW, not saved, not hidden |
| `app_user` (`AppUser`) | one account | unique `username`, `email`, `googleSubject`; `passwordHash`, `role`, `enabled` |
| `skill` (`Skill`) | one skill of one user | unique (`userId`, `keyName`); `weight` 1–25, `core`, `searchable`, `aliases` |
| `profile_setting` (`ProfileSetting`) | one user's search profile and job preferences | the id is the user's id; experience range, search terms, `skillMode`, `targetRoles`, `experienceLevel`, `education`, `avoidWords`, `jobTypes`, `wantedRegions` ("Where I want to work": region keys besides India) |
| `application_event` (`ApplicationEvent`) | one step of one user's timeline | `userId`, `jobId` (empty for a mail that matched no job), `kind`, `origin` (email / manual) |
| `contact` (`Contact`) | one HR / recruiter contact | `ownerUserId`, `visibility`, `jobId`, `companyKey`, `email`, `phone`, `linkedinUrl` |
| `company` (`Company`) | one company whose careers system is read | unique `name`; `atsType`, `atsParams` (JSON), `careersUrl`, last read and error |
| `company_import` (`CompanyImportRecord`) | one import of a companies file (the last 50 are kept) | `importedAt`, `fileName` (the name only, never the contents), `adminName`, the counts, `missingCompaniesChoice`, `missingContactsChoice` |
| `contact_sheet_change` (`ContactSheetChange`) | a change a companies file brings for an approved contact, waiting for the admin | `contactId`, `field` (plain varchar), `oldValue`, `newValue`, `ignored` |
| `company_list` | the company lists the admin manages: name, description, keywords, visible, order, the workbook sheet that fills it | |
| `research_row` / `research_status` / `research_text` | the companies of each list (`list_id`), each user's "My status" (unique (`userId`, `rowId`)), the read-me sheets | |
| `mail_account` (`MailAccount`) / `processed_email` (`ProcessedEmail`) | a mailbox (password encrypted), and the mails already handled (unique (`accountId`, `messageKey`)) | |
| `search_log` (`SearchLog`) | one search the user committed on the Jobs page (`record=1`); a search typed on or corrected within 2 minutes replaces the row | `userId`, `query` (cleaned, `SearchText.forBacklog`), `results`, `createdAt`; indexes (`userId`, `createdAt`) and (`query`) |
| `search_backlog` (`SearchBacklog`) | one search that found few jobs | unique `query`; `searches`, `users`, `lastResults`, `lastSearchedAt`, `lastFetchedAt`, `status` (WAITING / FETCHED / FAILED / IGNORED, plain varchar), `failedAttempts`, `lastError` |
| `source_run` (`SourceRun`), `feed_source` (`FeedSource`), `app_setting` (`AppSetting`) | one run of one source; an RSS feed you added; a small key/value setting (also the admin's settings: `refresh.cron`, `backlog.per-refresh`, `backlog.min-results`, `backlog.every-minutes`, `backlog.per-run`, `closed-jobs.close-after-missing-reads`, `closed-jobs.close-not-seen-days`, `closed-jobs.delete-closed-after-days`) | |

Things to notice:

- **No JPA relationships.** The entities link through plain id columns (`userId`, `jobId`, `ownerUserId`); there is
  no `@ManyToOne` or `@OneToMany` anywhere. Joins are written in JPQL when they are needed (section 2). This keeps
  every query visible, avoids lazy loading surprises, and lets housekeeping delete rows in bulk. The cost: the database
  has no foreign keys, so the code must keep the links valid (for example `MaintenanceService` deletes the
  `job_match` and `user_job` rows of a job before the job). Accounts are never deleted, only disabled, so a user id
  always stays valid.
- **The catalogue is shared, everything personal is per user.** That is the heart of the multi-user design: a job
  found once is stored once, however many users there are.
- `Company` and `ResearchRow` meet jobs through a **company key** (`IngestService.companyKey`: "Visa Inc." → `visa`),
  not an id, because jobs arrive with free-text company names. A `Contact` has both: the `jobId` it was found with,
  and a `companyKey` that links it to the company's other jobs.
- `Job` still maps its old single-user columns as `legacyStatus`, `legacyNotes`, `legacyScore`, ... They are read only
  by `JobsMigration` (marked with the flag `migration.multiuser.jobs.done` in `app_setting`) and can go once every
  old database has been migrated.
- The schema is created and updated by Hibernate (`spring.jpa.hibernate.ddl-auto: update`). Names avoid reserved
  words (`AppSetting` stores its value in `setting_value`, because `value` is reserved in H2), so the same entities work
  on H2 and PostgreSQL.

---

## 8. Testing

About 630 test methods under `src/test/java` (and growing; about 420 of them need no Spring at all). Run them all
with `mvnw.cmd test`, one class with `mvnw.cmd -Dtest=MatchServiceTest test`. Tests are written to stay offline
(saved pages, fake DNS, fake robots.txt fetchers) and never touch your real key or `local.yml`: `pom.xml` gives them a
private folder of their own (`-Djobhunter.home=target/test-private-folder`). (`spring.config.import=` in a test's
properties does not switch off the imports that `application.yml` itself lists: `PrivateConfigImportTest` shows it.
So a `config/local.yml` left in the app folder would still be read when the tests run there: one more reason to move it.)

**1. Plain unit tests: no Spring, milliseconds each.** Most tests are like this: the matcher, the parsers, the URL
cleaning, the robots.txt rules. From [MatchServiceTest](../src/test/java/com/jobhunter/service/MatchServiceTest.java):

```java
    private final MatchService m = new MatchService(TestProps.load());

    @Test
    void javascriptIsNotJava() {
        assertThat(eval("Frontend Developer", "Pune", "JavaScript and React").skills()).doesNotContain("java");
    }
```

`TestProps.load()` reads the real `application.yml`, so the test uses the same rules as the app. The feed readers are
tested the same way against saved pages in `src/test/resources/ats/` (for example `PhenomFeedTest`). The matching tests
for every kind of visitor (`MatchingForEveryoneTest`, `RealisticVisitorsTest`: a data analyst, a recruiter, a
mechanical engineer, an intern, a senior developer) need no database either: Mockito mocks of `SkillRepository` and
`ProfileSettingRepository` hand the matcher each user's skills and preferences.

**2. Unit tests with a mock.** [IngestRescoreTest](../src/test/java/com/jobhunter/service/IngestRescoreTest.java)
replaces the database with a Mockito mock, so it can say exactly what is already stored:

```java
        JobRepository repo = mock(JobRepository.class);
        when(repo.findFirstByUrl(anyString())).thenReturn(Optional.of(job));
        when(repo.findByDedupeKey(anyString())).thenReturn(Optional.of(job));
        new IngestService(repo, matcher).ingest(List.of(sighting(listLocation)));
```

**3. MockMvc + Spring Security.** The whole app starts on an in-memory database and requests go through the real
security filters, without a real server. From [SecurityRulesTest](../src/test/java/com/jobhunter/security/SecurityRulesTest.java),
one test method checks 25 admin-only endpoints:

```java
    @ParameterizedTest(name = "{0} {1}")
    @CsvSource({
            "GET,    /api/admin/users",
            "PATCH,  /api/admin/users/1",
            "POST,   /api/refresh",
            // ... 22 more ...
    })
    void aVisitorGets403OnEveryAdminOnlyEndpoint(String method, String url) throws Exception {
        AppUser visitor = newAccount(UserRole.VISITOR);

        mvc.perform(request(HttpMethod.valueOf(method), url).with(loggedInAs(visitor)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(JsonSecurityErrors.NOT_ALLOWED));
    }
```

**4. Spring with an in-memory H2 database.** `@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:...")`
gives each test class a throw-away database; `jobhunter.refresh-cron=-` and `jobhunter.first-run-refresh=false` keep
the scheduler quiet. [UserDataIsolationTest](../src/test/java/com/jobhunter/userdata/UserDataIsolationTest.java)
reads like a story:

```java
    @Test
    void aVisitorSeesOnlyHisOwnApplicationsEvenWhenHeAsksForAnotherUsers() throws Exception {
        bilalAppliesWithNotes();

        mvc.perform(get("/api/applications").with(as(asha)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/applications").param("userId", String.valueOf(bilal.getId())).with(as(asha)))
                .andExpect(jsonPath("$.total").value(0));          // ?userId= is ignored for a visitor
```

The same kind covers the migration (`JobsMigrationTest`, `FirstAdminMigrationTest`), per-user scoring
(`PerUserScoringTest`), the Admin tab (`AdminSettingsTest`, `SearchLogTest`, `SearchBacklogTest`, `SearchRefinementTest`, `SearchCleanupMigrationTest`) and speed
(`JobsQuerySpeedTest`: one page out of 3,000 jobs, times printed, generous limits).

**5. Safety tests with hostile input.** `AlertLinksSafetyTest` (1 MB of hostile text against every alert pattern,
under `assertTimeoutPreemptively`), `XlsxReaderTest` (zip bomb, external entities), `HttpGuardTest` (local addresses,
redirect hops, size caps; with a fake DNS resolver), `MailReaderTrustTest` (forged senders and DMARC).

**6. Browser checks.** There are no automated browser tests in `src/test` yet. The dashboard is checked by hand (or by
an assistant driving a real browser) against the running app. One example: log in as a visitor, open the browser's
developer tools on the Network tab, press **Save** on a job: `PATCH /api/jobs/{id}` carries the `X-XSRF-TOKEN` header
and answers 200; the admin-only buttons are not on the page; and `api('/api/refresh', {method: 'POST'})` typed in the
console (the page's own helper, so the CSRF header is there) answers 403 "You are not allowed to do this". (A bare
`fetch` without the header would get 403 for the missing CSRF token instead, even for the admin, so it would prove
nothing about roles.) A full browser pass of both roles on PostgreSQL is **(planned)**.

---

## 9. Where to start reading

In this order; each step builds on the one before.

1. [USER-GUIDE.md](USER-GUIDE.md): what the app does for its user, the sources, and what is deliberately not done.
2. [JobHunterApplication.java](../src/main/java/com/jobhunter/JobHunterApplication.java) and
   [application.yml](../src/main/resources/application.yml): how the app starts and every setting.
3. [JobSource.java](../src/main/java/com/jobhunter/source/JobSource.java) and
   [RawJob.java](../src/main/java/com/jobhunter/source/RawJob.java): the one contract every source follows.
4. [AtsFeeds.java](../src/main/java/com/jobhunter/source/ats/AtsFeeds.java), only `fetch(...)` and `greenhouse(...)`:
   what a reader looks like.
5. [IngestService.java](../src/main/java/com/jobhunter/service/IngestService.java): de-duplication and the trust order.
6. [MatchService.java](../src/main/java/com/jobhunter/service/MatchService.java): start at `evaluate(Rules, RawJob)`,
   then `buildRules`, `titleRules` and `exclusions` (how a user's preferences become his rules).
7. [JobMatchService.java](../src/main/java/com/jobhunter/userdata/JobMatchService.java),
   [UserJobService.java](../src/main/java/com/jobhunter/userdata/UserJobService.java) and
   [JobPageQueryImpl.java](../src/main/java/com/jobhunter/repo/JobPageQueryImpl.java): per-user scores and the one page
   query.
8. [ApiController.java](../src/main/java/com/jobhunter/web/ApiController.java) (`jobs(...)`) and
   [app.js](../src/main/resources/static/app.js) (`api`, `el`, `loadJobs`, `jobCard`): the request from both ends.
9. [SecurityConfig.java](../src/main/java/com/jobhunter/security/SecurityConfig.java) and
   [CurrentUser.java](../src/main/java/com/jobhunter/security/CurrentUser.java): who may call what, and whose data.
10. [RefreshService.java](../src/main/java/com/jobhunter/service/RefreshService.java) and
    [UserDataIsolationTest.java](../src/test/java/com/jobhunter/userdata/UserDataIsolationTest.java): the background
    work, and a test that tells the multi-user story end to end.
