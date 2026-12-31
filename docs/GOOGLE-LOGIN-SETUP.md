# Google login ("Continue with Google"): setup, step by step

Once this is set up, the **login** and **sign-up** pages show a **Continue with Google** button. It is meant for
visitors:

- **Someone new** clicks it, picks their Google account, and is in. Job Hunter creates a **visitor** account for
  them: the user name comes from their e-mail and the display name from Google. They have no password to remember.
- **A visitor who signed up earlier with a password and the same e-mail address** lands in that same account. Google
  has confirmed the address, so Job Hunter links the two.
- **You, the admin, keep logging in with your user name and password.** Your admin account has no e-mail address
  saved, so "Continue with Google" with your Gmail would create a *separate visitor account*. It would not log you
  in as admin.

It is free (no billing, no credit card) and takes about 15 minutes. You need a Google account; your Gmail is fine.

**Before you start:** open Job Hunter as **http://localhost:8080** (that is what `start-job-hunter.bat` opens), not
as `127.0.0.1`. Google compares the address letter by letter.

## Step 1. Create a Google Cloud project

1. Open https://console.cloud.google.com and sign in with your Google account.
2. Click the project picker at the top, then **New project**. Name it **Job Hunter** and click **Create**.
3. Check that **Job Hunter** is now selected in the project picker.

## Step 2. Describe the app (Google Auth Platform)

1. In the search bar at the top, type **Google Auth Platform** and open it. (Its older name is *OAuth consent
   screen*; Google moved it in 2025.)
2. Click **Get started** and fill in the form:
   - **App information**: App name **Job Hunter**; User support e-mail: your Gmail.
   - **Audience**: **External**. That means any Google account, not only the accounts of one company.
   - **Contact information**: your Gmail.
   - Tick that you agree to the Google API Services User Data Policy, then click **Create**.

## Step 3. Choose who may sign in (Audience)

Open **Audience** in the left menu. The **publishing status** decides who can use the button:

- **Testing** is where you start. Only the Google accounts listed under **Test users** can sign in, up to 100 of
  them. That is right for tonight: click **Add users** and add your own Gmail and every account you test with.
- **In production** lets anyone with a Google account sign in, which real visitors need. Click **Publish app** when
  you are ready. Job Hunter asks Google only for the basic sign-in details (name, e-mail address, profile picture),
  and that normally needs no review by Google.

## Step 4. Create the login key (Clients)

1. Open **Clients** in the left menu and click **Create client**.
2. **Application type**: **Web application**. **Name**: **Job Hunter on this PC**.
3. **Authorized JavaScript origins**: leave this empty. The browser never talks to Google directly: the server does
   (see "How it works" below).
4. Under **Authorized redirect URIs**, click **Add URI** and type exactly:

   ```
   http://localhost:8080/login/oauth2/code/google
   ```

5. Click **Create**. A window shows two values:
   - the **Client ID**, which ends in `.apps.googleusercontent.com`;
   - the **Client secret**, which starts with `GOCSPX-`.

   Copy both now, or click **Download JSON**, because Google may not show the secret again. If you lose it, open the
   client and click **Add secret** to make a new one.

Treat the client secret like a password: never share it, put it in a screenshot or send it in a chat.

## Step 5. Put the key into Job Hunter

1. Close the Job Hunter window if it is open.
2. Open `local.yml` in your private folder, `C:\Users\<you>\.jobhunter\local.yml`, with Notepad or VS Code: never
   put the secret into the Job Hunter folder itself (README: "Your passwords and keys"). (On a PC that has no such
   file yet, copy `config\local.example.yml` from the Job Hunter folder to `C:\Users\<you>\.jobhunter\local.yml` and
   use the Google block in it. An older setup may still have `config\local.yml` in the Job Hunter folder: move it to
   the private folder first.)
3. At the bottom of the file there are 7 lines that start with `#security:`, `#oauth2:` and so on. Delete **only the
   `#`** at the start of each of those 7 lines, keeping the spaces in front of it. Then paste your two values
   between the quotes. The file must end up like this, indented with spaces, never tabs:

   ```yaml
   spring:
     datasource:
       url: jdbc:postgresql://localhost:5432/jobhunter
       username: jobhunter
       password: "(your database password, already there)"
     security:
       oauth2:
         client:
           registration:
             google:
               client-id: "1234567890-abc123.apps.googleusercontent.com"
               client-secret: "GOCSPX-..."
   ```

   The file may have **only one `spring:` line**. `security:` belongs under the same `spring:` as `datasource:`, at
   the same depth (2 spaces). A second `spring:` line stops the app from starting.
4. Save the file, then double-click **start-job-hunter.bat**.

## Step 6. Try it as a visitor

1. Open an **Incognito / InPrivate window**, so that your admin login stays in your normal window, and go to
   http://localhost:8080.
2. The login page now shows **Continue with Google**. Click it, choose a Google account (while the app is in
   Testing, one that you added as a test user) and allow.
3. You are in as a **new visitor**: the Jobs tab asks you to pick your skills, and the menu at the top right shows
   the name and the role *Visitor*.
4. In your normal window, as admin, **Admin → Users** lists the new visitor.

The sign-up page (/register) has the same button. Signing up with Google and signing in with Google are the same
thing: the first time creates the account, every later time opens it.

## If something goes wrong

| What you see | Why | What to do |
|---|---|---|
| Google shows **Error 400: redirect_uri_mismatch** | The address saved in Google differs from the one the app sends | In step 4.4 it must be exactly `http://localhost:8080/login/oauth2/code/google`: http (not https), localhost, 8080, no `/` at the end. Also open the app as http://localhost:8080, not 127.0.0.1. |
| Google shows **Access blocked** or **access_denied** | The app is in Testing, and this Google account is not a test user | Add the account under Audience → Test users, or click **Publish app**. |
| Google shows **Error 401: invalid_client** | The Client ID is mistyped | Copy it again; check that there are no spaces inside the quotes. |
| No **Continue with Google** button | The 7 lines are still commented out, or the app was not restarted | Remove the `#` signs, save, and restart Job Hunter. |
| The Job Hunter window shows an error right after starting and stops | `local.yml` (in your private folder) is no longer valid: often a tab instead of spaces, or a second `spring:` line | Compare it with the example in step 5. The error message names the line. |
| Back on the login page with "Google sign-in did not work" | Google answered, but the app refused the sign-in. The usual causes: a wrong client secret, the e-mail address is already linked to another Google account, or the admin disabled this account | Copy the secret again (or make a new one with **Add secret**). The page does not show the exact reason. |

## Later: when Job Hunter is online

Open the same client (step 4) and add a second redirect URI with your online address, for example
`https://jobs.example.com/login/oauth2/code/google`. Until then, Google login works only on this PC, like the rest of
the app.

## How it works (for interviews)

- **The flow.** Spring Security's OAuth 2.0 client does the *authorization code* flow of OpenID Connect:
  1. The button sends the browser to Google.
  2. The person signs in there, and Google sends the browser back to `/login/oauth2/code/google` with a one-time
     code.
  3. The server swaps that code, together with the client secret, for a signed **ID token**. The token holds the
     person's Google id (`sub`), e-mail, an "e-mail verified" flag and name.
- **The secret stays on the server.** It never reaches the browser, which is why the client type is *Web
  application*.
- **From token to account.** `security/GoogleUserService` (an `OidcUserService`) turns the token into a Job Hunter
  account, through `AppUserService.signInWithGoogle`, in this order:
  1. by the Google id;
  2. otherwise by the **verified** e-mail address, which links the two accounts;
  3. otherwise it creates a new **VISITOR** account.

  An unverified e-mail address never opens someone else's account: see
  `GoogleSignInTest.anUnverifiedEmailNeverTakesOverAnAccount`.
- **Why the button can be hidden.** Spring creates the Google registration only when `client-id` is set. The login
  page asks `/api/auth/options`, and shows the button only when the answer says `google: true`.
