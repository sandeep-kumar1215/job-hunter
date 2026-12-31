# Files for the account protection (security/protection)

## common-passwords.txt

The 10,000 most common passwords, one per line. `PasswordPolicy` refuses a new password that is on this list
(also with digits or symbols around it, such as `Password1234!`). The check is a local file, so it works offline
and no password ever leaves the app.

- Source: SecLists by Daniel Miessler, `Passwords/Common-Credentials/10k-most-common.txt`
  (https://github.com/danielmiessler/SecLists), downloaded on 2026-12-24, not changed.
- Licence: MIT, Copyright (c) 2018 Daniel Miessler. The full licence text is in `common-passwords-LICENSE.txt`
  next to this file, as the MIT licence asks.
