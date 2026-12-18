## Keeping master green

A PR's gate is not master's build. The gate (`pull-request.yml`) runs on **H2 only**, and of the
integration tests only the untagged HTTP ITs plus the few `@Tag("smoke")` browser journeys. Master's push
build and the nightly run the **whole** suite - the `ui`, `slow` and `samples` shards too - on **H2 and
PostgreSQL** (`ci.md`). Everything below is about the gap between the two: a PR can be green and still turn
master red, and every PR pushed after that inherits the red until someone fixes it.

### Where the red came from (2026-10-20 to 2026-12-18, 22 "master green again" fixes)

| Cause | Fixes | Examples | The check that would have caught it before merge |
| ----- | ----- | -------- | ------------------------------------------------ |
| PostgreSQL-only SQL, identifier or type | 6 | VARBINARY (#8292), quoted system table (#9433), unquoted model table (#8394), bare `CHAR` (#7975), H2 schema names in a guard (#9523) | run the new IT on PostgreSQL |
| A product change broke an IT in a shard the gate skips | 5 | changed sentence (#9308), aria-label (#9065), template class (#8681), async `trigger()` (#9512 -> IntentCallActionSampleIT) | grep the tests for the old value, run the hits by name |
| Two PRs that passed alone, failed together | 2 | #8913 + #8914, #8891 + #8898 | `gh pr update-branch` and rerun after the sibling merged |
| Async UI read, stale or ambiguous element | 4 | read before `x-show` revealed (#8396), two terminal elements (#9470), `.form` vs `.form.gen` (#8530) | poll for the final value; unique selector |
| Timing | 5 | scheduler minute tick (#9456), file-watcher sampling (#9470), dropped STOMP frame (#8272) | drive the job yourself; wait, never sample once |
| Random data in an assertion | 1 | `doesNotContain("12")` on a body with a random `requestId` UUID (McpOAuthIT) | assert on a key, never on a short literal |
| Stub server stalls on a large request | 1 | the fake AI server answered a ~480 KB request unread (BuilderShellLanguageIT) | the stub reads the body |

### Before you push: run what the gate will not

1. **Know your IT's shard.** Untagged `extends IntegrationTest` = `api` (in the gate, H2 only). Anything
   `extends UserInterfaceIntegrationTest` = `ui` / `samples` / `slow` (NOT in the gate unless
   `@Tag("smoke")`). To see what an expression selects without running it:
   `-Djunit.platform.execution.dryRun.enabled=true -Dit.groups="ui & !slow & !sample & !camel"`.
2. **You changed something an IT may pin** - visible text, an aria-label, an i18n key or its plural form, a
   CSS class, a selector, a store field, a JS function's signature or timing, a JSON shape, a default:
   ```
   git grep -nF '<old value>' -- tests/ '*/src/test/*'
   ```
   and run every hit by name. For a shared runtime script (`application-core/shell/js/**`) or a Harmonia
   template, also grep for the function / store name you changed.
3. **A new or changed IT, or a change to SQL, DDL, a column type, the JDBC catalog, locks or concurrency:
   run it on PostgreSQL once** (recipe below) besides H2.
4. **A sibling PR in the same area merged while yours was open:** `gh pr update-branch`, then rerun your
   new tests. A "Re-run failed jobs" builds the old merge snapshot and proves nothing about the new master.
5. Name in the PR body which ITs you ran and on which database.

### Running one IT on PostgreSQL locally

The values are CI's (`build.yml`, the PostgreSQL legs). Docker must forward the port to the host; with
colima, check the forward (`nc -z localhost 5432`) before blaming the test. When 5432 is taken
(`lsof -ti :5432`), map another host port (`-p 55432:5432`) and use it in both URLs; give the container
a name of its own, so a parallel session's container is never the one you remove.

```
docker run -d --name pg-it -p 5432:5432 -e POSTGRES_DB=testdb -e POSTGRES_USER=testuser \
  -e POSTGRES_PASSWORD=testpass postgres:16
docker exec pg-it psql -U testuser -d testdb -c 'CREATE DATABASE systemdb'

export DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER=org.postgresql.Driver \
  DIRIGIBLE_DATASOURCE_DEFAULT_URL=jdbc:postgresql://localhost:5432/testdb \
  DIRIGIBLE_DATASOURCE_DEFAULT_USERNAME=testuser DIRIGIBLE_DATASOURCE_DEFAULT_PASSWORD=testpass \
  DIRIGIBLE_DATABASE_SYSTEM_DRIVER=org.postgresql.Driver \
  DIRIGIBLE_DATABASE_SYSTEM_URL=jdbc:postgresql://localhost:5432/systemdb \
  DIRIGIBLE_DATABASE_SYSTEM_USERNAME=testuser DIRIGIBLE_DATABASE_SYSTEM_PASSWORD=testpass

rm -rf tests/tests-integrations/target/dirigible
mvn -P integration-tests -pl tests/tests-integrations verify -Dit.test=<Name> \
  -Dit.groups= -Dit.excludedGroups= -Dselenide.headless=true -Dmaven.gitcommitid.skip=true

docker rm -f pg-it        # a fresh container per run: DirigibleCleaner drops schemas, not databases
```

Run it in the same shell that exported the variables, and confirm from the log that the run used
PostgreSQL (`jdbc:postgresql` in the data-source lines) - an IT that silently fell back to H2 proves
nothing (#7249).

PostgreSQL facts that broke ITs: system tables (`DIRIGIBLE_*`) are created **unquoted**, so PostgreSQL
folds them to lower case and a query must not quote them; model tables are created **quoted** upper case,
so a query must quote them; there is no `VARBINARY` (use `BYTEA` / the dialect), a bare `CHAR` is
`character(1)`; the catalog (`getIndexInfo`, `getTables`) is case-exact; rows come back in no particular
order without `ORDER BY`; lock and deadlock-victim choice differ from H2.

### Writing an IT that stays green

- **Assert on a key or a whole value, never on a short literal inside a body that carries random data.**
  Every error body has a random `requestId`; `doesNotContain("12")` fails whenever the UUID holds "12".
- **Poll for the final value, never read once after an action.** A store action may load a catalog first
  (`customActions.trigger()` since #9512), Alpine reveals `x-show` on a `setTimeout`, and pages render the
  English fallback before the catalog arrives. Use Selenide `shouldHave(...)` or
  `await().pollInSameThread().until(() -> executeJavaScript(...), expected::equals)` - not
  `executeJavaScript` followed by `assertEquals`. `pollInSameThread()` is required: Awaitility polls on
  its own thread by default, and Selenide's driver is bound to the test thread ("No webdriver is bound
  to current thread").
- **A selector matches exactly one element.** Prefer exact text or a `data-*` hook; `contains` matches
  `name.form.gen` when you meant `name.form`.
- **A stub HTTP server (`com.sun.net.httpserver.HttpServer`) reads the request body before answering and
  has an executor** (`setExecutor(Executors.newCachedThreadPool())`). Answered unread, a large request
  (the assistant guide is ~480 KB) has its connection closed under a client still uploading, and that
  request can hang for longer than the test waits.
- **A test that drives a scheduled job takes it off the scheduler and fires it itself** - a result that
  depends on where the wall-clock minute falls is a bug (#9456).
- **A concurrency scenario asserts the outcome, not the path.** Lock modes and the deadlock victim differ
  between H2 and PostgreSQL; a scenario tuned with `Thread.sleep` to one database's locking is a flake on
  the other.
- **A negative assertion ("no request", "no message") is shown to fail once** - against the unfixed code -
  or it may be an assertion that can never fail (#8771).
- **A new browser IT that is not `smoke` gets its first CI run on master.** Run it locally on both
  databases, and say so in the PR body.

### Fixing a red master

1. `gh run list --branch master --workflow build.yml` and the nightly; per failed job,
   `gh api repos/eclipse-dirigible/dirigible/actions/jobs/<id>/logs > job.log` (`gh run view --log-failed`
   gives up on logs of this size), then `grep -aE '<<< (FAILURE|ERROR)!' job.log`.
2. Tell deterministic from flaky by comparing several master runs: the same test in every run after one
   merge is that merge's; once in many runs is a flake - read its server log lines for the stall.
3. Fix the test (or the product) on a branch, run the failing ITs by name on the failing database, and open
   one PR titled `tests: master CI green again - ...`, naming the PR that introduced each break.
4. Add the lesson to the table above when it is a new kind of cause.
