# Job Hunter

Job Hunter collects job openings from many legal sources, removes the duplicates, and scores each job from 0 to 100 against your skills. The score comes from plain rules, so you can see why a job is on top. It also keeps track of your applications.

**Java 21 · Spring Boot 4 · Spring Security · JPA · PostgreSQL or H2 · Thymeleaf · plain JavaScript · Docker**

![Jobs ranked by how well they fit your skills](docs/images/jobs.png)

## What it does

- **Reads the source, not the copy.** It uses the public job feeds of about 200 companies, open job-board APIs, RSS feeds and your own job-alert e-mails. It follows each site's terms and `robots.txt`.
- **Shows each job once**, even when five sites list it.
- **Explains its score.** Title, skills, experience, place and age of the posting each add or remove points.
- **Tracks applications.** It reads application e-mails (read only) and moves each application to its next stage.
- **Keeps people apart.** Every job seeker has their own skills, scores, saved jobs, notes and contacts.

## Two roles

| | Job seeker | Admin |
|---|---|---|
| Ranked jobs, saved jobs, applications, contacts | Yes | No, the admin runs the site |
| Company lists | Can read the visible ones | Can make, change and hide them |
| Mailboxes, sources, users, settings, security log | No | Yes |

The server checks the role on every request, so hiding a button is never the only protection. An admin must use two-step login, and a new account waits until the admin approves it.

<p>
  <img src="docs/images/home.png" width="49%" alt="A job seeker's home page">
  <img src="docs/images/admin.png" width="49%" alt="The admin's overview">
</p>

## How it works

```mermaid
flowchart LR
  A[Company feeds] --> D[Collect]
  B[Job-board APIs and RSS] --> D
  C[Job-alert e-mails] --> D
  D --> E[Remove duplicates]
  E --> F[(Database)]
  F --> G[Score for each user]
  G --> H[Jobs page]
```

## Run it

You need JDK 21. The app starts with its own small database, so there is nothing else to install.

```bash
./mvnw spring-boot:run
```

On Windows use `mvnw.cmd spring-boot:run`. Then open http://localhost:8080 and create the admin account. The first round of company feeds takes about 20 minutes in the background; the first jobs show up within a minute or two.

To run the tests:

```bash
./mvnw test
```

To put it online with Docker, PostgreSQL and HTTPS, see [DEPLOY-ORACLE.md](deploy/oracle/DEPLOY-ORACLE.md).

## Company lists

[`data/company-lists`](data/company-lists) has lists you can load:

| File | What is in it | Where to load it |
|---|---|---|
| `company-lists.xlsx` | 200 companies for Salesforce roles and 200 for software engineers in India, with pay estimates | Copy it to `data/research/`, then start the app |
| `Gulf-companies.csv`, `Japan-companies.csv` | Companies with their careers pages | **Admin → Companies** |

The pay figures are estimates made in December 2026, not offers. The sources are named in the workbook.

## Your passwords and keys

No password or key is kept in this repository. Yours go into `local.yml` in a private folder outside the app (`C:\Users\<you>\.jobhunter\`). Start from [`config/local.example.yml`](config/local.example.yml). Mailbox passwords are encrypted before they are saved. The details are in the [user guide](docs/USER-GUIDE.md#your-passwords-and-keys).

## Read more

- [User guide](docs/USER-GUIDE.md): every feature and setting
- [How it works](docs/HOW-IT-WORKS.md): a tour of the code
- [Accounts and security](docs/SECURE-ACCOUNTS-DESIGN.md): the design of login and roles
- [Coding style](docs/CODING-STYLE.md)
