# Protected sign-in and sign-up: design

Status: **approved** by the user on 2026-12-24; being built the same day. It builds on what is being added today (account menu,
My account, change password, admin "Reset password" with a forced change, clearer login errors).

The user's goal, in his words: *"more functional and protected, not like anyone comes and logs in; it should be like a
real application. If an application does not feel secure, I will not visit it as a visitor."* So the design has to
deliver two things: **real protection** and **visible trust**.

Rules for every choice below:
- **Free only:** no paid service, no third-party script. Google reCAPTCHA and the like are out: they break the
  security policy, send visitor data away and fail offline.
- **Easy for honest people, hard for attackers.**
- **Readable code**, so it can be explained in an interview.

## 1. Who may create an account (Admin → Settings → Sign-up)

The admin picks one **sign-up mode**:

| Mode | What happens | When to use |
|---|---|---|
| **Admin approval** (default today) | Anyone can ask for an account. It stays *pending* until the admin approves it in Admin → Users. | Until e-mail sending is set up |
| **Open with e-mail check** | Anyone can sign up. The account works only after the 6-digit code sent to the e-mail address is entered. | When the Gmail sending password is set |
| **Invite only** | The admin creates a one-time invite link, valid 7 days, and sends it to a person. | A private beta |
| **Closed** | No new accounts. | Maintenance |

## 2. The sign-up form

- **Fields:** full name, e-mail (used to sign in, for the code and for recovery), password, and a tick box "I agree
  to the Terms and the Privacy notice". The user name is made from the e-mail (`priya.sharma`) and can be changed
  later. The other details (skills, experience, kind of job) are asked right after sign-up, in a short 3-step
  welcome: *who you are → skills → what job*.
- **Password:**
  - At least **12 characters**; long phrases are welcome ("monsoon tea at five"). There are no "one capital, one
    symbol" rules, as recommended by NIST SP 800-63B.
  - It is refused if it is on a list of the 10,000 most common passwords. That check is a local file, so it works
    offline.
  - The form has a show/hide eye and a strength meter that says *why* ("too common", "add a few words").
- **Bot protection with no outside service:**
  - The browser solves a small puzzle (proof of work, about 1 second, invisible to the person), and the server
    checks the answer.
  - A hidden "honeypot" field: bots fill it in, people don't.
  - A form sent faster than a human can type is refused.
  - At most 5 sign-ups per hour from one network address.
- **No account fishing:** "This e-mail is already registered" is never shown. The answer is always "Check your
  e-mail" (open mode) or "Your request was sent to the admin" (approval mode).

## 3. Signing in

- E-mail (or user name) and password, a show/hide eye, a Caps Lock warning and "Keep me signed in".
- **One error text for every failure:** "E-mail or password is not correct". It never says which one was wrong.
- **Throttling:**
  - **After 5 wrong passwords in 15 minutes:** the account is paused for 15 minutes. The message says so and
    offers "Reset your password". The real owner gets an e-mail when sending is set up.
  - **After 3 wrong passwords:** the bot puzzle is added.
  - **More than 20 failures from one network address in 15 minutes:** that address waits.
- **2-step verification** (free authenticator apps: Google Authenticator, Microsoft Authenticator and others; the
  TOTP standard, RFC 6238):
  - It is **required for the admin** and optional, but encouraged, for visitors.
  - Setup shows a QR code made by the app itself plus the key to type in, then 10 one-time recovery codes to keep.
  - At sign-in, after the password, the screen asks for the 6-digit code. "Trust this browser for 30 days" is
    optional.
- **Sessions:**
  - "Keep me signed in" uses tokens stored in the database. Each device can be signed out on its own, and a stolen
    token is detected.
  - Signing in issues a new session id.
  - Changing the password signs out every other device.

## 4. Account & security page (`/account/security`)

- Password: change it, and when it was last changed.
- 2-step verification: on/off, new recovery codes.
- **Devices:** browser, system, last active and address, with "Sign out" per device and "Sign out everywhere".
- **Sign-in history:** the last 20 sign-ins with time, device and success or failure. "Not you? Change your password
  now."
- Google: linked or not.
- Sensitive changes ask for the password again: e-mail, password, 2-step and Google link.

## 5. The admin's tools

- **Admin → Users:**
  - the pending approvals (approve / reject with a note)
  - invites (create, copy link, revoke)
  - lock / unlock
  - reset password
  - sign the user out everywhere
- **Admin → Security:** a security log of failed sign-ins, pauses, password resets, 2-step changes, role changes and
  approvals, with who, when and from where.

## 6. E-mail (optional, free)

E-mail sending uses the user's own Gmail address (the dedicated job mailbox) with a Gmail **app password**, through
the same mail library the app already uses to read mail. The app password is kept in the private settings outside
the app folder.

With sending set up:
- the 6-digit e-mail code at sign-up (10 minutes, 5 tries);
- **Forgot password** by e-mail: a single-use link valid for 30 minutes, with the same answer whether or not the
  address exists;
- an e-mail when a new device signs in.

Without it: Admin approval mode, and "Forgot password? Ask the admin to reset it".

## 7. What makes it *feel* safe (visible trust)

- **A real landing page** with one clear sentence of what the product does, and a short "How your data is protected"
  box: passwords are hashed with BCrypt, saved app passwords and tokens are encrypted, your applications are visible
  only to you and the admin, and nothing is sold or shared.
- **On the sign-in and sign-up pages:**
  - a lock line, "Secure sign-in";
  - "2-step verification available";
  - links to **Privacy** and **Terms** pages, written in plain words;
  - the strength meter, and helpful, calm error texts;
  - a professional look that matches the app, on a phone too.
- **After signing in:**
  - "Last sign-in: yesterday 22:54 on Chrome, Windows";
  - a 2-step badge in the account menu.
- **When online:**
  - HTTPS with a free Let's Encrypt certificate (the browser's lock icon);
  - HSTS and Secure cookies;
  - security headers (already: CSP; added: frame-ancestors none, Referrer-Policy, Permissions-Policy, nosniff).

## 8. Data (new tables and columns)

- `app_user`:
  - account state: `status` (PENDING / ACTIVE / DISABLED), `email_verified`, `must_change_password`;
  - throttling: `failed_sign_ins`, `paused_until`, `password_changed_at`;
  - 2-step: `totp_secret_enc` (encrypted), `totp_enabled`.
- `recovery_code`: only hashes are stored, each used once.
- `persistent_logins`: Spring Security's table for "keep me signed in".
- `sign_in_event`: user, time, address, browser, result.
- `email_token`: purpose, hash, expiry, used.
- `invite`: token hash, created by, expiry, used by.
- The `signup.mode` setting.

## 9. Now and later

**Now:**
- the sign-up modes (approval as the default), invites, the password rules with the blocklist and meter, the bot
  puzzle, honeypot and timing checks;
- throttling and pauses, the generic errors, 2-step verification (required for the admin) with recovery codes;
- revocable "keep me signed in", devices and sign out everywhere, sign-in history, the admin security log;
- the security headers, the landing, Privacy and Terms pages, and the trust texts.

**When the user sets the Gmail app password:** e-mail codes at sign-up, e-mail password reset, new-device e-mails.

**When online:** HTTPS, HSTS, Secure and `__Host-` cookies, and optionally the free "Have I Been Pwned" password check.

## 10. Tests that must pass (security test list)

1. **Brute force:** 5 wrong passwords pause the account; the 6th attempt, even with the right password, is refused
   until the pause ends.
2. **Bot sign-up:** no puzzle answer, a filled honeypot or a 2-second form → refused. 6 sign-ups in an hour from one
   address → the 6th is refused.
3. **2-step bypass:** after the password the session is not signed in until the code is right. An old code, a reused
   code and a code from another account all fail. Each recovery code works once.
4. **Reset link:** it works once, expires after 30 minutes, and gives the same answer for an unknown e-mail.
5. **Enumeration:** sign-up, sign-in and forgot-password answers and timings do not reveal whether an e-mail
   exists.
6. **CSRF:** every form and every change needs the token.
7. **Sessions:** "Sign out everywhere" and a password change end every other session and "keep me signed in"
   token. A stolen remember-me token used twice signs the owner out everywhere.
8. **Approval mode:** a pending account cannot sign in; after approval it can.
9. **The admin:** cannot finish signing in without the 2-step code once it is required.
