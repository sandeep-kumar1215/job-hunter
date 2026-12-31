# Coding style for Job Hunter

This project is also a learning project: the code should be easy to read, easy to explain in an interview, and boring in a good way.

1. **Classic layers.** `web` (controllers: HTTP in and out only) → `service` (the rules) → `repo` (database). Entities live in `model/` or in their feature package. No business logic in controllers, no HTTP in services.
2. **Names say what things are.** `AppUserService.registerVisitor(...)`, not `doIt()`. Booleans read like questions: `isAdmin`, `hasSkills`.
3. **Small methods, one job each.** Aim for under ~30 lines. Return early instead of nesting `if`s.
4. **Plain loops are fine.** Prefer a simple `for` loop over a long stream chain when the loop is easier to read.
5. **Every class starts with a short comment**: what it is for and how it fits in. Comments explain *why*, not what the next line does.
6. **Named constants**, no magic numbers: `MAX_PAGE_SIZE = 100`.
7. **Records for request and response objects**, e.g. `record RegisterRequest(String username, String password) {}`.
8. **Errors** say what to do: `throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password must be at least 8 characters")`.
9. **Security lives in one place.** URL rules in `SecurityConfig`, data ownership through `CurrentUser`. Never copy-paste permission checks.
10. **Tests read like sentences.** `aVisitorCannotSeeAnotherVisitorsApplications()`, with Arrange / Act / Assert blocks. One test class per feature.
11. **No clever tricks.** No reflection, no custom annotations unless Spring needs them, no one-letter variable names outside tiny lambdas.
12. **Standard JPA only** (works on H2 and PostgreSQL): no database-specific SQL.
