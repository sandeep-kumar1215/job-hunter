# Job Hunter user guide

A local job aggregator: collects openings from many legal sources, scores them against **your skills** with
plain rules (no AI, no paid service), removes duplicates, and tracks every application in one place.

Runs only on your PC (`http://localhost:8080`, reachable only from this machine). Your data stays in
`data/` (H2 database file), unless your `local.yml` points the app at a PostgreSQL database. Passwords and keys live
outside the app folder, in your private folder: see [Your passwords and keys](#your-passwords-and-keys). Built with
Java 21 + Spring Boot 4.

## Start it

Double-click **`start-job-hunter.bat`**. The first start builds the app (about a minute) and the browser
opens the dashboard. At start-up it fetches jobs at once whenever the last complete refresh is more than 4 hours
old or never finished: on the very first start, after a long break, or when the window was closed in the middle
of a refresh (company feeds take ~20 minutes in the background; the quick sources show up within a minute or
two). While it runs it refreshes every 4 hours by itself (change it in **Admin → Settings**, see
[Refresh schedule](#refresh-schedule)); press **Refresh all** any time. Close the black window
to stop it. (`jobhunter.first-run-refresh: false` turns the start-up fetch off.)

The batch file starts the PostgreSQL database first (`start-database.ps1`). When the database cannot start, it says
so, shows the last lines of PostgreSQL's log (`%USERPROFILE%\pgsql-log.txt`) and does **not** start the app; fix the
reason and double-click it again. The app itself waits up to 60 seconds for a database that is still starting
(`spring.datasource.hikari.initialization-fail-timeout` in `application.yml`) and writes "Cannot connect to the
database yet (...): waiting up to 60 s for it" to its log instead of stopping at once.

Or from a terminal: `mvnw.cmd spring-boot:run`, then open http://localhost:8080.

## Accounts: admin and visitors

Everybody logs in. There are two roles:

- **Admin** (you, the owner): manages the sources (Refresh all, Find jobs, Mailboxes, Channels, Companies, Paste,
  Company-list import / upload), the users, the refresh schedule and the search backlog (the **Admin** tab), approves
  contacts for the HR directory, and can see every user's data. The admin runs the platform and does **not** apply for
  jobs: Save, Apply, Hide, the application stages and the Applications tab are for visitors (the server answers the
  admin 403). To apply yourself, use a visitor account. The admin's Jobs list shows every job (no skill matching), and
  his Skills tab is called **Search words**: those words, plus the roles most visitors share, are what the scheduled
  refresh searches.
- **Visitor** (anyone who signs up): sees the jobs ranked by *his* skills and job preferences and keeps his own
  applications, saved jobs, notes, HR contacts and Company-list statuses. Other visitors never see them.

**First start.** While the app has no user at all, every page opens **/setup**: choose the admin's user name,
display name and password. Creating the admin also moves everything you had before
(job statuses and notes, skills, profile, applications, contacts, Company-list statuses) to the admin account, once.

**Passwords** (the same everywhere: setup, sign-up, My account, the admin's reset): at least **12 characters**, at
most 72; long phrases such as "monsoon tea at five" are welcome, and there are no "one capital, one symbol" rules.
A password from the list of the 10,000 most common ones (also with digits added, like `Password1234`), one that
repeats a few characters or a simple run like `123456789012` is refused. The pages show a strength meter that says
why. The rules apply when a password is set or changed: existing accounts keep signing in with their current password.

**Who may create an account** (the admin's **sign-up mode**, `PUT /api/admin/settings/sign-up-mode`):

| Mode | What happens |
|---|---|
| **Admin approval** (default) | Anybody may ask; the account waits until the admin approves it |
| **Open with e-mail check** | Works like approval until e-mail sending exists; "Continue with Google" is active at once |
| **Invite only** | Only with a one-time invite link from the admin (valid 7 days) |
| **Closed** | No new accounts |

**Sign-up.** Visitors open **/register** (link on the login page): full name, e-mail, a password typed twice and a
tick for the Terms and Privacy notice. The user name is made from the e-mail (`priya.sharma`). The answer is always
"Your request was sent to the admin", also for an e-mail that is already registered, so nobody can find out who has an
account; the **/pending** page explains the next steps, and signing in before the approval opens it again. The admin
approves or turns requests down (`GET /api/admin/users/pending`, `POST /api/admin/users/{id}/approve` or `/reject`),
and can lock and unlock accounts (`.../lock`, `.../unlock`). An **invite link** (`POST /api/admin/invites`, shown
once, list and revoke under `/api/admin/invites`) opens **/invite**: that account is active and signed in at once, and
the Jobs tab asks them to **pick their skills**. Bots are kept out without any outside service: a small puzzle the
browser solves in the background, a hidden field only bots fill in, a minimum time to fill in the form, and at most
5 sign-ups per hour from one network address.

**Login and logout.** **/login** with e-mail (or user name) and password; **Keep me signed in** remembers the
browser for 30 days. A failed login says *e-mail, user name or password is not correct* (never which), *this account
is disabled* (only after the right password, so strangers cannot test user names), or why "Continue with Google" did
not work. After **5 wrong passwords in 15 minutes** the account pauses for 15 minutes, even for the right password:
*"Too many attempts. Try again in 15 minutes, or ask the admin to reset your password."* After 3 wrong passwords the
browser's background puzzle is required, and 20 wrong passwords from one network address make it wait. The pages show
a Caps Lock warning, a show / hide button for the password, and links to Privacy and Terms. Your name at the top right
opens the **account menu**: My account, Job preferences (visitors), Admin (the admin), Setup & help and Log out
(keyboard: arrow keys, Escape).

**My account.** Change your display name, e-mail and password. Changing the password asks for the current one; an
account made with "Continue with Google" can set a first password there. After a password change your other devices
are signed out and their "Keep me signed in" stops working; the browser you use stays signed in.

**Forgot your password?** Job Hunter sends no e-mails, so the admin helps: **Admin → Users → Reset password** shows
a strong temporary password once (only its hash is stored). Pass it on yourself. The user is signed out everywhere,
logs in with it and must choose a new password first (**/change-password**); until then the app refuses everything
else. The admin changes his own password in My account.

**Google login ("Continue with Google").** It is meant for visitors:

- Someone new clicks it and Job Hunter creates a **visitor** account, with the user name taken from their e-mail
  address. Like a sign-up it follows the sign-up mode: it waits for the admin's approval (in "Open with e-mail check"
  it is active at once, because Google proved the address), and invite-only or closed mode creates none.
- A visitor who signed up earlier with a password and the same e-mail address lands in that same account, because
  Google has confirmed the address.
- An e-mail typed later in **My account** is never used for that: nobody checked it, and a typo would otherwise hand
  the account to a stranger's Google sign-in. If Google confirms that address for somebody else, that person gets an
  account of their own, and the address moves there.

The button appears on the login and sign-up pages once a Google login key (an OAuth client) is set in your
private `local.yml` ([Your passwords and keys](#your-passwords-and-keys)).
**Step-by-step setup: [docs/GOOGLE-LOGIN-SETUP.md](GOOGLE-LOGIN-SETUP.md)** (about 15 minutes, free).

The admin keeps logging in with user name and password. The admin account has no e-mail address saved, so Google
would create a separate visitor account.

**What a visitor can and cannot do**

| Visitors can | Only the admin can |
|---|---|
| See every job, ranked by their own skills; search the collected jobs (top box or the filter) | Refresh all, Find jobs (search every source on the internet), run a single source |
| Save / hide jobs, notes, mark applied; Applications with their own steps | Connect mailboxes (job alerts and application e-mails), Channels (RSS, Telegram bot), Paste |
| Their own skills, job preferences ("What jobs do you want?") and search profile, Portal searches | Add companies or switch their feeds on and off; All sources; export all jobs |
| Their own HR contacts; **Suggest for HR directory**; browse the **HR directory** and **Save to my contacts** | Approve or reject HR-directory suggestions |
| Company lists with their own "My status" | Re-import or upload the Company-list workbook; see and manage every user's data (**Admin** tab: users, **View as**, refresh schedule, search backlog) |

The buttons a visitor cannot use are hidden, and the server refuses those requests anyway (403): the rules live in
`SecurityConfig` (URLs) and `CurrentUser` (whose data a request may read).

## What the dashboard does

| Tab | What you do there |
|---|---|
| **Jobs** | Every job, best match first. **Find jobs** (top bar, admin) searches every keyword source for any role right now; for a visitor the top box searches the jobs already collected. The **Match my skills** switch: on = only jobs that fit your skills (score ≥ 40 by default); off = general search, everything collected. Filter by list, place (India / Remote / International), city (**Location**), score, source, age; Save / Hide / Notes; **Apply** opens the official posting and asks whether you applied. **The search box** finds every job that has all your words, each in the title, company, place or description, also by their other names (internship also finds Intern and Trainee: Admin → Settings → Search synonyms) and by a city's other names; short words like HR, QA or AI count only as whole words. A search shows every match, whatever Match my skills, the minimum score and "found within" say: your score only sorts them, title matches first ("Only jobs that match my skills" narrows it again); the place switch, Location, **Experience** (Internship, Fresher 0–1, 1–3, 3–5, 5–7 years) and **Job type** still apply. Saved, Hidden and the application stage are independent: saving or hiding an application keeps it in Applications. **Saved**, **Hidden**, **Applied** and **Interview** are your own lists: they show everything you put there, whatever the score, skill and date filters say (the search text still narrows them). |
| **Applications** | Everything you applied to, with a timeline (applied → test → interview → offer / rejected), reply rate and "follow up" hints after 10 days without a reply. Steps come from your mailboxes automatically or you add them yourself. Export to CSV. |
| **Contacts** | HR / recruiter contacts per job and company: name, role, LinkedIn profile link, phone, e-mail, notes, status (To contact → Contacted → Replied → Referral asked → Referred / Not useful) and the next follow-up date. One click to e-mail, call, WhatsApp, open LinkedIn, copy, or mark **Contacted now** (follow-up in 7 days). Search and filter by status, company or "Follow-up due"; the tab's badge counts follow-ups due. Export to CSV. **HR directory**: recruiter contacts that users suggested and the admin approved, open to everyone (name, role, company, e-mail, phone, LinkedIn only); **Save to my contacts** copies one. |
| **Skills** | **What jobs do you want?** at the top: your target roles (any field, e.g. "Data Analyst" or "Mechanical Engineer"), experience level, job types, education and words to avoid; saving re-scores your jobs in the background. Below it, your skills drive the score and the searches: add / remove skills, set points, mark **core** skills (strong title words) and **search** skills (search terms like "Java developer" while you have no target roles), add other spellings. **Explore** (admin) searches every source for one skill right now. Experience range and extra / general search terms live here too. |
| **Mailboxes** | Connect Gmail, Yahoo, Zoho, iCloud, Rediffmail Pro, Proton Mail (through Bridge) or any IMAP mailbox (read-only, app password). Job-alert e-mails from 50+ platforms become jobs; application e-mails (received, assessment, interview, rejection, offer) update the Applications tab. |
| **Channels** | RSS / Atom feeds (one-click suggestions) and your own **Telegram bot inbox**: forward job posts to it from Telegram channels, or copy a WhatsApp message and paste it into the bot chat. |
| **Companies** | ~370 companies from your research and today's additions; ~190 are read straight from their official careers system (the others are links: no public feed, or their robots.txt says no). A job seeker sees a plain **directory**: company, industry, **open jobs** (click the number to see them on the Jobs page), **Careers** and **LinkedIn** links; search by name or industry, sort by name or by most open jobs. The admin's **Admin → Companies** keeps the technical table (job system, pay and Java-fit estimates, last read, errors and notes, the Read switch). **Add company** (admin): paste any careers page, the app finds its job system and reads it from then on. |
| **Company lists** | The admin's lists, one tab each (Salesforce, SDE, or any list he makes on **Admin → Company lists**, e.g. "Blockchain developer"), with every column of its sheet, next to live data: open and matching jobs per company right now (matching = the title has one of the list's keywords; click a count to see them), pay ranges, skills, notes. Set **My status** per company (Interested, Applied, Referral asked, …). The admin uploads a newer sheet into a list, or **Re-import** / **Upload** the research workbook, any time. |
| **All sources** | Health of every source (last run, jobs found, errors), its **On/Off switch** and a Run button for each. See [Switching a source off](#switching-a-source-off). |
| **Paste (WhatsApp)** | Paste messages from WhatsApp groups / channels; every message with a link becomes a job. |
| **Portal searches** | One-click searches for your skills on LinkedIn, Naukri, Indeed, Foundit, Instahyre, Wellfound, Cutshort, Glassdoor, Hirist, Remote Rocketship, Built In, Levels.fyi, Hiring Cafe. |
| **Admin** (admin only) | Overview, users and **View as**, the refresh schedule, the search backlog and the HR-directory approvals: see [Admin tools](#admin-tools). |

Long lists (jobs, applications, contacts, the HR directory, companies, company lists, users, the search backlog) come
one page at a time: **‹ Previous · 1 2 3 … 14 · Next ›** under the list, with "Showing 31–60 of 412". A list keeps its
page while you visit other tabs; a new search or filter starts again on page 1.

## Admin tools

The **Admin** tab is only in the admin's menu (the server answers 403 to anybody else on `/api/admin/**`). It has
five parts:

- **Overview**: users and visitors, jobs (and new today), companies read, sources with errors, searches waiting in
  the backlog, HR-directory suggestions waiting, the last and the next refresh. A card with something to do opens the
  place where you do it.
- **Users**: every account, page by page. Change a role (visitor / admin) or untick **Enabled** to stop an account
  from logging in (its data is kept). The server refuses what would leave no enabled admin, and nobody can demote or
  disable himself. **View as** (a button on every user's row) shows that user's Jobs, Applications, Contacts, Company
  lists and Skills exactly as he sees them, with a
  yellow bar "Viewing as *name* · read only · **Stop**" at the top. The read requests carry `?userId=`, which the
  server accepts only from an admin (`CurrentUser.viewUserId`). Nothing can be changed meanwhile: every change would be
  saved as the admin's own, so the dashboard stops it and says so.
- **Settings**: the [refresh schedule](#refresh-schedule) and the [search backlog](#search-backlog) settings, and your
  **Contact details**: name, a short "about" line, e-mail, phone, WhatsApp, LinkedIn, Instagram, X, GitHub, YouTube and
  a website. The filled ones appear in the footer of every page (the sign-in and error pages too) and on the
  **Contact** page (`/contact`); an empty box is hidden. Links must start with `https://` and point to the right site
  (a LinkedIn link to linkedin.com); WhatsApp needs `+` and the country code so its `wa.me` link opens your chat.
  Three more cards make the site your own without a code change: **Site texts** (the app name and tagline in the
  header, the tab titles, the footer and the sign-in pages; the landing page's headline and sub-line),
  **Suggestions for job seekers** (the "Pick your skills" chips of the Jobs page and the target-role ideas of the
  Profile page, one per line; a skill may list its other names: `HR = human resources, recruiter`) and **Cities**
  (the [Location filter](#location-filter)). An emptied box goes back to the default; a wrong line is refused with its
  number, e.g. "Cities · Line 3: Pune is in the list twice". A list holds up to 2000 characters (about 60 cities).
  **Search synonyms**: words the Jobs page's search finds for each other, one group per line, e.g.
  `intern = internship, interns, trainee, apprentice` or `sde = software development engineer, software engineer`:
  a search for one name also finds the jobs with the others (so "java internship" finds "Java Developer Intern").
- **Search backlog**: the searches that found few jobs, page by page, with **Fetch now**, **Ignore** and **Restore**
  (see [Search backlog](#search-backlog)).
- **HR directory**: the contacts users suggested, page by page. **Approve** makes one public (name, role, company,
  e-mail, phone and LinkedIn link only, never notes or follow-ups); **Reject** keeps it private to its owner.

### Refresh schedule

Job Hunter reads every source by itself on a schedule: every 4 hours at minute 15 unless you change it
(`jobhunter.refresh-cron: "0 15 */4 * * *"` in `application.yml` is the default). In **Admin → Settings** pick
**Every 4 hours**, **Every 5 hours**, **Every 6 hours**, **Twice a day** (8:15 and 20:15) or **Off**, or type your own
schedule, then **Save settings**. The schedule is a Spring cron expression with six fields:

```
second minute hour day-of-month month day-of-week
0      15     */4  *            *     *            = every 4 hours at minute 15 (0:15, 4:15, 8:15, …)
0      0      9    *            *     MON-FRI      = 9:00 on weekdays
-                                                  = no scheduled refresh ("Refresh all" still works)
```

The page shows the schedule in plain English ("every 4 hours, at minute 15") and the next three runs. A change
applies at once, without a restart (the scheduler reads the saved schedule each time it plans the next run); an
invalid schedule is refused with a message saying what is wrong, and so is one that runs more than once an hour
(that would be too much for the job sites). `*/5` counts from midnight, so "every 5 hours" runs at 0:15, 5:15,
10:15, 15:15 and 20:15, then again at 0:15.

### Search backlog

When a search on the Jobs page (the filter above the list, or a visitor's search box at the top) finds only a few
jobs, the app remembers it: those are the jobs people want and the sources have not delivered yet. Only a search of
the whole job list counts: the Active, All or New list, with no source, company or **Find jobs** filter. A search
inside your own lists (Saved, Applied, …) says nothing about what the app lacks, so it never reaches the job sites.
Each search is
saved once (trimmed, lower case, at most 100 characters; the same user's same search within 10 minutes counts once,
at most 100 searches per user an hour count, and what the admin sees through **View as** never counts).
"Few jobs" is counted on the **stock**, not on what one person's page showed: the open jobs of the whole catalogue
that the Jobs page's search finds for it (every word, with its synonyms, as the page itself searches). Your own
filters (Match my skills, minimum score, "found within") only narrow your view, so "java" with a minimum score of 100
shows nothing but has plenty of stock and is not queued.
A search with less stock than the **backlog threshold** (default 5, 1 to 100; one job is "less" too) goes into the
backlog, with how often and by how many users it was searched.

Every scheduled refresh then searches every searchable source (Himalayas, 4dayweek, Remotive, Jobicy, the company job
systems that take a search word, and Adzuna / Jooble / Careerjet once their keys are set) for the most searched
waiting entries (**Backlog searches per refresh**, default 5, 0 to 10), the same way as **Find jobs**, and marks them
**Fetched**, but only when at least one source answered. When every source asked failed (an error, an HTTP error),
the search stays **Waiting** with one more failed attempt and the reason; after 3 failed attempts in a row it is
**Failed** and the refreshes leave it alone. A source that failed 3 times in a row rests for 6 hours and is left out;
when every source rests, the searches stay waiting for the next refresh (no attempt is counted). A fetched search that
people keep searching comes back after 7 days. In **Admin → Search backlog** you see every entry (filter Waiting /
Fetched / Failed / Ignored; a failed search shows why), **Fetch now** searches one right away (a search by hand, so it
asks a resting source too), **Retry** puts a failed one back on the waiting list with fresh attempts, **Ignore** keeps
one out of the refreshes (for example a search for something this app does not cover) and **Restore** puts it back on
the waiting list. The defaults live in `application.yml`
(`jobhunter.backlog.per-refresh`, `jobhunter.backlog.min-results`); the values saved in Settings win.

### Closed jobs

A posting that closed is worthless in the list, so the app closes jobs by itself (`service/ClosedJobService`). The
three numbers below (2 reads, 30 days, 30 days) are the defaults: the admin changes them in **Admin → Settings →
Closed jobs**, without a restart (see the end of this section).

- **Company boards read whole** (Greenhouse, Lever, Ashby, Workable, Recruitee, Breezy, BambooHR, Keka, Zoho Recruit,
  Freshteam, Personio, JazzHR, Pinpoint: one answer lists every open job) prove that a job is gone. After a
  successful refresh read, a stored open job of that board that the read did not list is **May be closed**; when
  **2 successful reads in a row** have left it out, it is **closed** ("no longer on the company's careers board"). A
  read that looks broken changes nothing, whatever the settings: an empty answer, a failed one, or one that leaves out
  more than 80 % of a board with 10 or more open jobs.
- **Everything else** can only show that a job is still there: the systems searched by word (Workday, Oracle HCM,
  Phenom, Taleo, SmartRecruiters, ...; a refresh only searches a few words), Teamtailor and Radancy (their readers stop
  at a page limit), the job APIs and remote boards (searches, or only the newest jobs), alert e-mails, Telegram, RSS
  and the paste box. A job that **no source has listed for 30 days** is closed ("not seen for 30 days", with the
  admin's number of days). This is checked after every refresh of all sources, so a month with the app closed closes
  nothing by itself.
- A closed job **disappears at once** from every job list (Active, New, All) and its searches, and no longer counts as
  backlog stock. Your own lists (Saved, Hidden, the application stages) keep showing it (the job's JSON says
  `"closed": true`).
- A job listed again is open again. Only a source at least as trustworthy as the job's own counts: a LinkedIn alert
  that still mentions a job the company's board closed does not reopen it.
- The nightly clean-up deletes a job **30 days after it closed**, with every user's score and status for it, unless
  somebody saved it, applied, wrote notes, has it in the application timeline or has an HR contact for it: then it
  stays, marked closed, so your history survives, whatever the settings.

**The admin's numbers** (**Admin → Settings → Closed jobs**, saved in the database; the card has its own **Save**):

| Setting | Default | Allowed | What it does |
|---|---|---|---|
| **Missed reads before a job is closed** | 2 | 1 to 10 | how many successful reads of a whole board in a row must leave a job out; with 1 it closes at the first read without it (the card warns: one hiccup of the company's board then closes a job) |
| **Days unseen before a job is closed** | 30 | 7 to 365 | how long no source may list a job of any other kind |
| **Days before a closed job is deleted** | 30 | 7 to 365, or **Never delete** | when the nightly clean-up deletes a closed job nobody keeps; with Never it keeps them all (its other steps, old jobs that fit nobody and jobs everybody hid, still run) |

A change counts from the next refresh and the next nightly clean-up; saving closes or deletes nothing by itself. The
API is `PUT /api/admin/settings/closed-jobs` (admin only, with the CSRF token) with
`{"closeAfterMissingReads": 2, "closeNotSeenDays": 30, "deleteClosedAfterDays": 30}` (0 = never delete; a field left out
keeps its value), and `GET /api/admin/settings` shows the three values. A number outside its range is refused with
400 and the reason, e.g. "Days unseen before a job is closed must be between 7 and 365", and nothing is saved.

### India, Remote and International

The Jobs list has a switch: **India** (the default), **Remote**, **International** and **All** (`GET /api/jobs?where=`).

- **India** is the list as it always was: jobs in India, remote jobs open to India or to anyone, and jobs whose place
  is unknown. **Remote** lists every remote job, whoever it is open to. **International** lists the jobs abroad, remote
  or not ("Berlin", "London (hybrid)", "Remote (US only)"). **All** lists everything. Your own lists (Saved, Hidden,
  the application stages) and the CSV download always show every place.
- When a job is stored, the matcher notes whether it is abroad (`Job.overseas`: true, false, or empty for an unknown
  place; the job's JSON says `"overseas"`). The page shows the badges **Remote** and **Abroad**.
- Which jobs abroad are kept (`IngestService.worthStoring`): every **remote** job (the remote boards' lists, a company's
  remote posts), and an office job abroad only when its title has every word of one of the platform's search words
  ("Senior Developer (Java)" for "java developer"). Other jobs abroad, such as a US company's sales and office jobs,
  are not stored, so the database stays small.
- A job abroad is **never "relevant"**: it never fills your matches, counts or alerts in the India list, and the
  nightly clean-up removes it after 30 days unless somebody saved it or applied. It is scored like any other job (an
  Indian place adds 10 points, see below), and with **Match my skills** on, the Remote, International and All lists
  show the jobs abroad that name one of your skills (your minimum score still applies).

### Location filter

Next to the switch, **Location** picks a city: Bengaluru, Hyderabad, Pune, Chennai, Mumbai, Delhi NCR, Kolkata,
Ahmedabad, Kochi, Thiruvananthapuram, Coimbatore, Jaipur, Chandigarh, Indore, Bhubaneswar, Noida, Gurugram, or
**Another city…** typed in a box. It stays in the address (`/jobs?loc=Pune`) and goes to `GET /api/jobs?location=`.

- A city is found by **every name job posts use for it** (`userdata/CityNames`): Bengaluru = Bangalore, Gurugram =
  Gurgaon, Mumbai = Bombay / Navi Mumbai / Thane, Chennai = Madras, Kolkata = Calcutta, Kochi = Cochin / Ernakulam,
  Thiruvananthapuram = Trivandrum, Hyderabad = Secunderabad, Pune = Pimpri / Chinchwad, Chandigarh = Mohali /
  Panchkula. **Delhi NCR** = Delhi, New Delhi, Gurugram, Gurgaon, Noida, Greater Noida, Ghaziabad, Faridabad. Typing
  one of these names ("bangalore") picks its city; "Gurgaon" alone means Gurugram, not the whole NCR.
- The admin edits the list in **Admin → Settings → Cities**, one city per line, the city first and then the other
  names job posts use for it: `Bengaluru = Bangalore, Bengalooru`. A region works the same way:
  `Delhi NCR = Delhi, New Delhi, Gurugram, Gurgaon, Noida, Greater Noida, Ghaziabad, Faridabad`; a name in two lines
  belongs to the smaller one. The Jobs page's list and the server's matching use the new list at once; an emptied box
  brings back the list above.
- Another city is searched as typed ("Mysuru"). A job matches when its place **contains** one of the names; a "%" or
  "_" typed is a plain character, and the names are query parameters, never part of the SQL text.
- Unlike the score, date and India/Remote filters, the Location filter also narrows **your own lists** (Saved, Hidden,
  the stages): like the search text, it is what you are looking for right now.
- The filters in use show as **chips** under the filters (Search, Location, Where, Source, Min score, Found); the × of
  a chip sets that filter back to its default.

## Sources

| Source | Needs | What it reads |
|---|---|---|
| Company careers feeds | nothing | Official job feeds of about 190 companies (366 in the list; the rest are careers links): Workday, Greenhouse, Lever, Ashby, SmartRecruiters, Oracle, Eightfold, SAP SuccessFactors, Keka, Amazon, Workable, Recruitee, Breezy, BambooHR, Phenom, Radancy, Avature, Taleo, Zoho Recruit, Freshteam, Jobvite, Personio, Teamtailor, JazzHR, Pinpoint. Includes Salesforce itself, Salesforce partners and ISVs (Conga, Zuora, Veeva, Kloudrac, Blue Flame Labs, Spaulding Ridge, …) and large employers in India (Cisco, Intuit, Optum, Amgen, …). |
| Himalayas, 4dayweek.io | nothing | Search APIs, one search per search word (the admin's words and the roles and skills most users share): jobs open to India, plus the newest remote jobs anywhere for the first 5 words (International) |
| RemoteJobs.org | nothing | Public remote-jobs API, one search per search word (at most 10 per refresh); each job shows the countries it is open to |
| Remotive, Remote OK, Jobicy, Working Nomads, Arbeitnow | nothing | Public remote-job APIs, every place (jobs not open to India go to International); Remotive is read at most 4 times a day, as its terms ask; Arbeitnow also reads its jobs with visa sponsorship (Germany) and says so in the text |
| Hacker News "Who is hiring?" | nothing | The monthly thread via the official HN API |
| RSS / Atom feeds | a feed address | WeWorkRemotely, Hasjob, NoDesk, Jobspresso, Himalayas, your Google Alerts, … (Channels tab) |
| Telegram bot inbox | a bot token from @BotFather | Posts you forward to your own bot from Telegram channels (each job links back to the post, `t.me/<channel>/<post>`), posts in your own channel where the bot is an administrator, and WhatsApp messages you paste into the bot chat |
| Job-alert e-mails | mailbox + app password | LinkedIn, Naukri, Indeed, Instahyre, Foundit, Glassdoor, Wellfound, Cutshort, Hirist, iimjobs, Remote Rocketship, Mason Frank, sForce Jobs, Salesforce Ben, Built In, Working Nomads, Workday / SuccessFactors alerts and many more |
| Adzuna, Jooble, Careerjet | free API keys | Official job-search APIs covering Indian job boards |
| Paste box | nothing | Anything you copy in |

### Switching a source off

Every source above (and the `company-discovery` step) has an **On/Off switch** in **Admin → Sources → All sources**;
all are on until the admin switches one off, and the change counts from the next run, without a restart. A
switched-off source is not read at all: not by the refresh, not by **Find jobs**, not by the search backlog or
**Fetch now**, and not by its own **Run** button (the Telegram bot is not checked either). The jobs it found before
stay on the site and close by the usual closed-job rules once they are no longer seen. A note under a source's name
says when its terms need attention: Remotive's terms forbid using its listings to collect sign-ups, so switch it off
before a public launch; Arbeitnow allows commercial use only by arrangement.

### What is deliberately not done

LinkedIn, Naukri, Indeed, Glassdoor and WhatsApp forbid automated reading in their terms, and accounts or
phone numbers that do it get blocked. So the app never scrapes them and never logs in anywhere for you. It covers
them legally through **their own job-alert e-mails**, the **portal search links**, the **paste box** and the
**Telegram bot inbox**. The same goes for Remote Rocketship and Hiring Cafe (they block scripts; their alerts and
links work), and for the Salesforce Trailblazer Community (its terms forbid scraping, and its forums went
read-only in October 2026). Company careers sites are read only where the company's own robots.txt allows the
feed the app uses; where it does not (for example Deloitte, Wipro, HCLTech and EY) the company stays a link, and
you can create a job alert on its careers site instead: the alert e-mails are read through Mailboxes. Public
job-board APIs that the vendors document (Greenhouse, Lever, Ashby, SmartRecruiters, Workable, …) are used as
documented. Careers sites behind bot protection (Darwinbox, Rippling, some others) are never forced: they stay
links. Telegram channels are not read automatically either: Telegram's
[Terms of Service for Content Licensing](https://telegram.org/tos/content-licensing) prohibit access to user content
"for any purpose other than ordinary, legitimate, and intended use of the Telegram platform as its user" (an app
reading the `t.me/s/<channel>` preview pages by itself, or through a "Telegram to RSS" converter, is not that), and
its [Bot Developer Terms](https://telegram.org/tos/bot-developers) (4.3, Data Scraping) let a bot collect only what
its service needs, naming "scraping public group or channel contents" among the always prohibited uses, while
"data submitted directly and voluntarily" to the bot by its users may be used. So forward the posts you want to
your own bot instead. The app never submits applications: **Apply** opens the official posting, and you mark it
applied.

## Set up the optional sources

1. **Mailboxes** (best coverage of LinkedIn / Naukri / Indeed):
   - On each portal, create job alerts (e.g. "Java developer", "Spring Boot", "Salesforce developer", India, 1–4 years).
     Salesforce-specific: Mason Frank, sForce Jobs, Salesforce Careers (careers.salesforce.com) alerts.
   - Gmail: turn on 2-Step Verification, then create an App password at https://myaccount.google.com/apppasswords.
   - Dashboard → **Mailboxes** → Gmail → your address + the 16-letter app password → **Connect & test**.
     Outlook.com / Hotmail / Microsoft 365 need OAuth sign-in, which this app does not support: forward your alerts
     to Gmail. Other providers: see the table below.
2. **Telegram bot inbox**: in Telegram open @BotFather → `/newbot` → copy the token → **Channels** → Connect bot →
   open your bot and press Start (the first chat that writes to the bot after you connect it becomes its owner;
   nobody else is listened to). Then:
   - Telegram channels: on a post tap **Forward** → your bot. A post without its own link is saved with a link
     back to the post. A channel that blocks forwarding and copying: send the post's link (**Copy Link**) instead.
   - Optional: once the bot is linked to you, make it an administrator of your own channel and forward or post
     jobs there.
   - WhatsApp: long-press a message → **Copy** → paste it into the bot chat (many messages: the **Paste** tab).
   - Telegram keeps unread messages for 24 hours, so run Job Hunter at least once a day.
3. **Adzuna / Jooble / Careerjet** (optional): copy `config/local.example.yml` to `local.yml` in your private folder
   (`C:\Users\<you>\.jobhunter\`, see [Your passwords and keys](#your-passwords-and-keys)), add the free keys from
   developer.adzuna.com, jooble.org/api/about, careerjet.com/partners, and restart.

### Which mailbox can I connect?

The app reads mail over IMAP with SSL/TLS and a password you type yourself. It is stored encrypted and never shown again. OAuth sign-in is not supported.

| Preset | Server | Password to use | Notes |
|---|---|---|---|
| Gmail | imap.gmail.com:993 | App password from https://myaccount.google.com/apppasswords (turn on 2-Step Verification first) | Tip: a Gmail filter that labels job alerts `JobAlerts` lets you enter `JobAlerts` as the folder |
| Google Workspace (work / college Gmail) | imap.gmail.com:993 | App password, only if your organisation's admin allows it | Better: keep job alerts in a personal mailbox |
| Yahoo Mail | imap.mail.yahoo.com:993 | App password: https://login.yahoo.com/account/security → "Create app password" | |
| Zoho Mail India (personal / free organisation) | imap.zoho.in:993 | Turn on "IMAP Access" in Zoho Mail settings; with two-factor or SAML sign-in use an application-specific password (https://accounts.zoho.in → Security → App Passwords) | Zoho: "For newly signed-up users (Free plan), the IMAP Access feature will not be available"; its pricing notes IMAP/POP/ActiveSync are not in the Free plan. zoho.com accounts: imap.zoho.com |
| Zoho Mail India (paid organisation) | imappro.zoho.in:993 | as above | zoho.com accounts: imappro.zoho.com |
| iCloud Mail | imap.mail.me.com:993 | App-specific password from https://account.apple.com (two-factor authentication required) | User name: the part of the address before the @ |
| Rediffmail Pro | imap.rediffmailpro.com:993 | Your normal mailbox password | Free @rediffmail.com has no IMAP: use Gmail or Yahoo for job alerts |
| Proton Mail (through Proton Mail Bridge) | 127.0.0.1:1143 | The Bridge password shown in Bridge (not your Proton password) | Paid Proton plan only. In Bridge's settings set the IMAP connection mode to SSL; Bridge must be running. Its certificate is accepted only for 127.0.0.1 / localhost |
| Outlook.com / Hotmail / Live | – | – | Does not work: Microsoft requires OAuth, which this app does not support. Forward your mail to Gmail (Outlook.com → Settings → Mail → Forwarding) and connect Gmail |
| Microsoft 365 (work / school) | – | – | Does not work (OAuth only). Keep job alerts in a personal mailbox |

### Reading every Gmail folder

Gmail's **Promotions**, **Social** and **Updates** tabs are only labels on messages in the inbox, but mail that a
filter skipped the inbox for, or that you archived, is not in INBOX at all. Every message is in **`[Gmail]/All Mail`**,
so a new Gmail or Google Workspace mailbox reads that folder by default: it finds every job alert and application
e-mail, wherever Gmail filed it. Best with a mailbox you use only for jobs (All Mail of a busy personal mailbox means
many more e-mails to look at). Tick **Also read Spam** to add `[Gmail]/Spam` as well (job alerts sometimes land there).
Mailboxes connected before keep their folders; type other folders, comma separated, to change that. Messages you
sent yourself are still ignored, and an e-mail found in two folders counts once (its Message-ID is remembered).
If the mailbox test says a folder does not exist, your account may use other folder names (for example
`[Google Mail]/…`, or names in the language of your Gmail settings): type the name your mail app shows.

## Your company lists (Admin → Company lists, Excel)

The company lists are the admin's, made and managed in the browser without changing any code: **Admin → Company
lists** makes a new list (for example "Blockchain developer"), renames and describes it, puts the lists in the order
of the tabs job seekers see, shows or hides a list, and deletes one (it first says how many companies and job
seekers' statuses go with it). Each list has **keywords** ("blockchain, solidity, web3"): a job counts as *matching*
when its title has one of them as a whole word (a list without keywords counts the jobs that match the job seeker's
skills). Fill a list by **uploading a sheet** (.xlsx or .csv; columns found by their header: Company, Rank, Careers
page, LinkedIn, Notes, …; every other column is kept as a text column of that list) or type companies by hand; edit
or remove them there too. An upload updates the companies already in the list (their statuses stay); tick "Also
remove the companies that are not in the file" to make the list exactly the file. Job seekers see the visible lists
as tabs on their Companies page, read only, each with its own "My status".

The two lists from before (Salesforce and SDE) became the first two lists when this version first started: the same
companies, the same statuses. The research workbook still fills them, `data/research/company-lists.xlsx` (copied from
`Downloads\Salesforce_Developer_Job_Market_200_Companies.xlsx` on the first start): both lists with every column and
both read-me sheets, joined with live job counts. Edit the workbook in Excel and press **Re-import**, or use
**Upload** to load another copy (the previous file is kept as `company-lists.previous.xlsx`). A **My status** you set
in the app survives re-imports unless you changed that cell in Excel since the last import; companies removed from
the workbook are removed from the tab; a list renamed in the app is still the one its sheet fills, and a deleted one is
made again only when you import the workbook yourself. Job cards show the company's pay range from these two lists (the
Salesforce estimate for Salesforce roles, the SDE estimate otherwise) and its rank, e.g. "Salesforce #12 · SDE #40",
while the list is visible.

## Importing companies and HR contacts (Admin → Companies)

**Admin → Companies → Import companies and HR contacts** reads an Excel workbook (.xlsx, such as
`India-Tech-Hiring.xlsx`) or a CSV file. Tables are found by their **headers**, whatever the sheets are called: a table
needs a company column (**Company**, Company name, Employer, Organisation) and its other columns say what it holds.
Companies: **Hiring page** (or Careers, Careers page, Careers URL, Jobs page), **Company LinkedIn** (or LinkedIn,
LinkedIn page, LinkedIn URL), **Industry** (or Sector, Domain), List source. HR contacts: **Recruiting inbox** (or HR
email, Recruiter email, Careers email, Email), Email source, **HR lead** (or HR name, Recruiter, Contact name),
**HR LinkedIn** (or Recruiter LinkedIn, Profile). One sheet (or one CSV file) may hold both. **Download template** gives
the headers with an example row (.xlsx with both sheets, or one .csv per table); a file that does not fit gets a message
that says which column is missing. The file is read on this PC and sent nowhere. You first see a preview (nothing
saved), then **Import**. The links behind labels such as "Careers" or "View profile" are kept; Google search shortcuts
("Search jobs", "Search profiles") are not. Importing again updates and never adds twice: a company is the same by name,
LinkedIn page, name without "Pvt Ltd"/"Technologies", or its own careers website; a known company keeps its name, job
system and feed. The HR contacts may be wrong, so they are the admin's and **wait for approval**: review them company by
company (approve the team inboxes or the people in one click, or reject) before anyone sees them in the HR directory.

The sheet keeps changing: upload the updated one whenever you like. The preview shows, per table, what is **new**,
**updated** (and which fields), **unchanged** and **missing from this file** (rows an earlier file brought), with the
first 50 names of each. For the missing rows you choose (the default keeps them): companies **keep** or **stop reading
their jobs** (switched off, never deleted: saved and applied jobs stay, and the Read switch turns a company back on);
HR contacts **keep**, **withdraw the ones not approved yet** (a contact you already worked with becomes your private
contact instead), or **also take the approved ones out of the HR directory** (they stay your private contacts).
Companies and contacts added by hand are never touched. An approved contact is never changed by a file: a change such
as "e-mail hr@old → careers@new" waits under **Approved contacts changed in the sheet** to **Accept** or **Ignore** (an
ignored change stays ignored); a contact still waiting for approval takes the sheet's new values at once. **Earlier
imports** lists the last 50 imports: date, file name, admin, counts and the choice (the file itself is not kept).

**The import folder** (`data/imports` in the app folder, e.g. `C:\Users\you\job-hunter\data\imports`; Admin →
Companies shows the full path and the files waiting there): put an .xlsx or .csv file into it and start (or restart)
Job Hunter. Each file is imported **once** at the start, exactly like an upload with every missing row kept: companies
added or completed, HR contacts waiting for the admin's approval (they belong to the first admin). Then the file is
renamed to `<name>.imported-<date>` (for example `India-Tech-Hiring.xlsx.imported-2026-12-28`), so it is never read
twice; a file that cannot be imported is renamed to `<name>.failed-<date>` and the reason is in the log and under
**Earlier imports** (admin "start-up import"). Rename it back after fixing it to try again. Excel's lock files
(`~$...`) and other files are left alone. `jobhunter.imports.folder` in your local.yml chooses another folder (empty:
off).

After that, every refresh looks for the job system of the next companies that have a careers page but no feed
(`company-discovery` in All sources, before the company feeds, so a system found there is read in the **same**
refresh): **Careers pages to check per run** on Admin → Companies (default 100, 10 to 500; **Check the next 100 now**
does one run at once). **Check all now** looks at every waiting company in the background, one after the other with
the polite pause, and shows checked / found readers / link only / failed / waiting while it runs; **Stop** ends it
after the company it is checking, and at the end **Read their jobs now** runs the company feeds at once instead of
waiting for the next refresh. Always one request per company, only where robots.txt allows it (also the feed itself:
a found system whose feed the robots.txt disallows stays a link), never around a bot check, never on Workday. A system
the app reads (Greenhouse, Lever, Zoho Recruit, Freshteam, ...) means that company's jobs come with every refresh;
otherwise it stays a careers link with the reason and is looked at again after 30 days. Companies whose job system is
"unknown", "none" or only a guess (written with a question mark, such as `successfactors?`: it is stored as "unknown",
with the guess in its note) are looked at like every company without a reader. A reader found this way is kept when
`data/companies-feeds.json` is loaded again at the next start. The line **Companies: N total · M with a job reader ·
K link only · W waiting** (on Admin → Companies and on the Overview) shows the real coverage. Everybody sees the
companies with their careers and LinkedIn links.

## HR contacts

The **Contacts** tab keeps the recruiters and HR people for your jobs and companies. Add them with **Add contact**,
or with the **Contacts** / **Add contact** button on any job card or application card (the panel lists that job's
contacts and has a quick form prefilled with the job and company). Names, e-mails, phone numbers and LinkedIn
profile links in job posts you paste or forward and in recruiter e-mails are saved automatically, linked to the job;
their source shows as "Job post" or "E-mail" (yours as "You"). Each contact has a status and a next follow-up date;
the tab's badge shows how many follow-ups are due, and with **Desktop alerts** on (Jobs tab) you get one reminder a
day. Job Hunter never looks people up online: it keeps only what you type, paste, forward or receive, on this PC.
A contact found again (same e-mail, phone or LinkedIn link) only fills the fields that are still empty: what you typed
is never overwritten. A shared mailbox or phone (hr@…, a switchboard) is not a person: when the names differ
("Priya" and "Rahul" both writing from hr@acme.com) they stay two contacts. The daily clean-up never removes a job
that has contacts.

## How jobs are scored (0–100, no AI)

Every user gets his own scores, from his skills and his job preferences (**What jobs do you want?** on the Skills tab).

- Job title fits: **+30**. With target roles, a title that has all the words of one of them, in any order
  ("Mechanical Engineer" fits "Engineer - Mechanical"); without them, a developer title (Software Engineer, SDE,
  Backend, …; Java or Salesforce only when it is one of your skills); a core skill in the title counts too. A weaker
  title word gives +12 ("Engineer" / "Developer", or the last word of a role, such as "analyst"), neither −15.
  "Senior" titles −10 below mid level; a title that names a technology you do not have −15.
- Your skills found (from the **Skills** tab, with their points): **up to +40**
- Experience asked fits your range (default 0–4 years): **+15** (one year more: −5; much more: −35; fewer years than
  your range, once you picked a level: −10)
- India or remote-from-anywhere: **+10 / +5**; posted in the last 3 days: **+5**
- What you asked for: an internship you want **+10**, a contract or part-time job you want **+5**, a degree you have
  **+5** (a missing degree never costs anything)

**Match my skills** leaves out jobs outside India (unless they are remote and open to India / APAC / anywhere, or the
place is unknown), internships unless you want one, and titles with words to avoid. Without target roles that is a
default list (lead, manager, architect, sales, support engineer, …; from mid level up the lead, manager and architect
posts stay in) plus your own words; with target roles, only your own words. A job also needs evidence: one of your
skills, or a title that fits you in a posting that names no technology you lack. Names of one technology count as one
(SFDC is Salesforce, Spring Boot is Java). Changing a skill or your preferences re-scores all your jobs in the
background, newest first.

## Your passwords and keys

Everything secret lives in your **private folder**, outside the app folder: `C:\Users\<you>\.jobhunter\`. Job Hunter
makes it at its first start and lets only your Windows account open it (Linux / macOS: `rwx------`). The environment
variable `JOBHUNTER_HOME` chooses another folder, e.g. on a server.

| File | What it holds |
|---|---|
| `secret.key` | The key that unlocks your saved mailbox app passwords, the Telegram bot token and 2-step secrets (AES-256-GCM): the database holds them only encrypted. A server can pass the key in `JOBHUNTER_SECRET_KEY` (base64) instead. |
| `local.yml` | Your settings with passwords and keys: the PostgreSQL password, Adzuna / Jooble keys, the Google client secret. Template: `config/local.example.yml`. |

**Why outside the app folder?** A copy of the app folder (zipped for a friend, given to an AI tool, pushed to GitHub)
must never take a secret along. Older versions kept the key in `data/secret.key` and the settings in
`config/local.yml`, inside the app folder:
- the key moves by itself at the next start: copied, read back, compared, and only then deleted in `data/`. A new key
  is never made while the old one exists, and if two different keys are found the app stops and says so (keep the one
  your passwords were saved with, move the other away);
- `config/local.yml` is still read, but every start warns about it until you move it: stop the app and move the file
  to `C:\Users\<you>\.jobhunter\local.yml`.

Nothing secret leaves the app or reaches a log: the pages only show that a password or token is saved, never the
value, and every address or error text that is logged or shown passes through one masking helper (`util/SecretMask`):
a bot token becomes `bot***`, the values of `code=`, `token=`, `key=`, `password=` and the like become `***`, in the
request log too.

**Sharing the app.** Double-click **`make-share-zip.bat`**. It makes `Downloads\job-hunter-share-<date>.zip` with the
source code, the docs, the scripts and the company lists, nothing else: never `data\*.db`, `data\logs`,
`data\research`, `config\local.yml`, a `secret.key`, `target\` or your private folder. Then it checks the zip once
more, file by file: if anything looks like a password or key (a Telegram token, a Google secret, a private key, a
`password:` with a value in a `.yml` file, a Gmail app password), it deletes the zip and names the files. Share that
zip, never the folder itself.

**Before a public release** (or when a copy of the folder went somewhere it should not), replace the credentials,
because old copies may still exist somewhere:
1. Telegram bot token: @BotFather → `/mybots` → your bot → API Token → **Revoke current token**, then connect the bot
   again in the Channels tab with the new token.
2. Gmail app password: https://myaccount.google.com/apppasswords → delete it, create a new one, enter it in the
   Mailboxes tab.
3. PostgreSQL password: in psql `ALTER USER jobhunter WITH PASSWORD '<new password>';`, then put it in your private
   `local.yml`. (A Google client secret too, if you set one: Google Cloud console → Clients → your client → add a new
   secret, delete the old one.)

## Privacy and safety

- Everything stays on this PC. Mailbox and bot passwords are encrypted (AES-256-GCM) with the key in your private
  folder ([Your passwords and keys](#your-passwords-and-keys)) and are never sent back to the browser or written to the log.
- Mailboxes are read-only: nothing is marked, moved or deleted.
- Your company-list workbook is read locally only (`data/research/`); nothing from it leaves the PC.
- Every page needs a login. Changes also need the CSRF token from the `XSRF-TOKEN` cookie, sent back in the
  `X-XSRF-TOKEN` header: other web pages cannot read that cookie, so they cannot send changes in your name.
- The log explains every refusal: each 400 / 403 / 404 / 409 the app answers writes one line to
  `data/logs/job-hunter.log`, "Refused POST /api/contacts (400): That phone number does not look right ...", with the
  method, the path (no query string) and the message only: never a request body, a password or a token. A refused
  login writes the user name typed and the reason (never the password), a refused Google sign-in its reason.

## Project layout

```
src/main/java/com/jobhunter/
  admin/                         Admin tab: settings (refresh schedule, backlog and closed-job numbers), overview, cron in plain English
  config/AppProperties.java      settings (application.yml + your private local.yml)
  config/PrivateFolderCheck.java start-up: private folder, moving an old secret key, warning about config/local.yml
  model/                         Job, Company, Skill, MailAccount, ApplicationEvent, FeedSource, … (JPA entities)
  repo/                          Spring Data repositories
  service/MatchService.java      rule-based scoring
  service/IngestService.java     de-duplication + saving
  service/RefreshService.java    runs the sources (admin's schedule + on demand + explore + search backlog)
  service/ProfileService.java    skills, search profile and job preferences ("What jobs do you want?")
  service/ApplicationTracker.java  application timeline from e-mails and your own steps
  service/CompanyService.java    loads data/companies-seed.json / companies-feeds.json
  source/ats/                    company careers feeds (one reader per job system) + job-system detection
  source/api/                    Adzuna, Jooble, Careerjet, remote boards, Himalayas, 4dayweek
  source/community/              Hacker News, Telegram bot inbox (+ Telegram link helpers), RSS, post parser (paste box)
  source/email/                  mailbox reader, alert parser, application-status rules
  research/                      company lists: dependency-free .xlsx reader, import, live job counts
  contacts/                      HR contacts, the HR directory and its approvals
  search/                        search log, search backlog, one page of a list (PageResult)
  security/                      accounts, login (password + Google), URL rules (SecurityConfig), CurrentUser
  userdata/                      each user's scores (JobMatch) and job states (UserJob), the Jobs page
  web/                           REST API + local request guard
src/main/resources/static/       dashboard (HTML/CSS/JS, no external downloads)
data/                            database, company lists (companies-seed.json, companies-feeds.json, research/), logs
make-share-zip.bat               a zip that is safe to share (no passwords, keys, database or logs)
C:\Users\<you>\.jobhunter\       your private folder, outside the app: secret.key, local.yml
```
