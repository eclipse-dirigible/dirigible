## Keeping master green

**Contents**

- Where the red came from (2026-10-20 to 2026-12-23, 25 "master green again" fixes)
- Before you push: run what the gate will not
- Running one IT on PostgreSQL locally
- Writing an IT that stays green
- Test conventions
- Fixing a red master
- Merging and releasing

A PR's gate is not master's build. The gate (`pull-request.yml`) runs on **H2 only**, and of the
integration tests only the untagged HTTP ITs plus the few `@Tag("smoke")` browser journeys. Master's push
build and the nightly run the **whole** suite - the `ui`, `slow` and `samples` shards too - on **H2 and
PostgreSQL** (`ci-overview.md`). Everything below is about the gap between the two: a PR can be green and still turn
master red, and every PR pushed after that inherits the red until someone fixes it.

### Where the red came from (2026-10-20 to 2026-12-23, 25 "master green again" fixes)

| Cause | Fixes | Examples | The check that would have caught it before merge |
| ----- | ----- | -------- | ------------------------------------------------ |
| PostgreSQL-only SQL, identifier or type | 6 | VARBINARY (#8292), quoted system table (#9433), unquoted model table (#8394), bare `CHAR` (#7975), H2 schema names in a guard (#9523) | run the new IT on PostgreSQL |
| A product change broke an IT in a shard the gate skips | 5 | changed sentence (#9308), aria-label (#9065), template class (#8681), async `trigger()` (#9512 -> IntentCallActionSampleIT) | grep the tests for the old value, run the hits by name |
| Two PRs that passed alone, failed together | 3 | #8913 + #8914, #8891 + #8898, #9641 + #9513 (check keys) | `gh pr update-branch` and rerun after the sibling merged |
| Async UI read, stale or ambiguous element | 4 | read before `x-show` revealed (#8396), two terminal elements (#9470), `.form` vs `.form.gen` (#8530) | poll for the final value; unique selector |
| Timing | 5 | scheduler minute tick (#9456), file-watcher sampling (#9470), dropped STOMP frame (#8272) | drive the job yourself; wait, never sample once |
| Random data in an assertion | 1 | `doesNotContain("12")` on a body with a random `requestId` UUID (McpOAuthIT) | assert on a key, never on a short literal |
| Click on an element that is still moving | 1 | a button in the record sheet, clicked during its 200 ms slide: the click landed on the cell beside it and nothing threw (RelatedRegisterSheetHarmoniaIT) | wait until `getAnimations()` of the moving element is empty |
| Text resolved before the catalogs loaded | 1 | a save refused too early kept its English message (RequiredByCheckHarmoniaIT) | in a test in another language, wait for `Alpine.store('i18n').ready` |
| Request counter that counts reads | 1 | `POST /search` and `POST /count` taken for writes (RequiredByCheckHarmoniaIT) | count by the exact path |
| Test passed because of the bug a PR fixed | 1 | the leave-request ITs typed `02/02/2002`, which the date picker refuses, and passed because the form then sent today and the e-mail check took any date (ApproveLeaveRequestBpmIT, #9659) | assert the value that was typed, not its shape; for a change to a form template, run the ITs that generate a form (`git grep -l generateForms -- tests/`) |
| Shard outgrew the 90-minute cap | 1 | the PostgreSQL `ui` job was cancelled four classes short of its end; now `ui-1` / `ui-2` | watch the shard times; split with `-Dit.partition` before one nears the cap |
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

### Test conventions

- **DB-specific behavior is covered by parametrized CI.** `build.yml` runs the integration suite twice — H2 (default) and PostgreSQL 16 — by varying the `DIRIGIBLE_DATASOURCE_DEFAULT_*` env vars. When touching SQL or schema-emission code, replicate this locally for the affected DB rather than assuming H2 behavior generalizes. MSSQL is **no longer in CI** (removed in #6150): the SQL Server dialect + driver still ship and work for opt-in customers, but they own the `IDENTITY`/`IDENTITY_INSERT` trade-off (MSSQL uniquely rejects explicit-ID inserts into `IDENTITY` columns, which conflicts with the generated Java entity's `@GeneratedValue(IDENTITY)` path — `TableCreateProcessor` emits a plain `INT` on MSSQL). Don't assume MSSQL is exercised by any test.
- **HTTP-driven integration tests are an option.** Most existing ITs extend `UserInterfaceIntegrationTest` and drive the IDE via Selenide — heavy and slow. For a feature you can exercise purely over HTTP, extend `IntegrationTest` instead, write fixture files directly through `IRepository.createResource(...)`, call `SynchronizationProcessor.forceProcessSynchronizers()` to trigger reconciliation synchronously, and assert via `RestAssuredExecutor.execute(callable, timeoutSeconds)` (the retry-on-AssertionError overload absorbs the small async gap between sync-return and dispatch). See `JavaEngineIT` for the pattern; it runs headless without Chrome. When the fixture is a whole project under `src/main/resources/<Name>/`, `ProjectDeployer` (tests-framework) is the shortcut: `deploy(folder)` copies it into the default user's workspace and calls the same publish endpoint the IDE's Publish button calls, `deployGeneratedFromModel(folder, "edm.model")` first calls the generation endpoint the entity modeler's Regenerate calls (reading the project's own `.gen` for the template and parameters, minus the six keys the modeler sends as request fields), and both then run the synchronizers to completion — the camel route ITs are the family that moved off Chrome this way. **Attach a `LogsAsserter` in `@BeforeEach`, never in a field initializer:** Spring re-initializes logback while it starts the application context — after the test instance is constructed — and that reset drops an appender attached any earlier, so the assertion times out against a message the log plainly shows. `forceProcessSynchronizers()` is reliable since the engine-intent PR: it used to silently no-op when the scheduled `SynchronizationJob` was mid-run (the root cause of `LocalNativeAppLifecycleIT`-style flakes); it now retries until a full pass has actually consumed the force flag (bounded at 5 minutes).
- **Windows CI fails any test that leaves a file handle open under a JUnit `@TempDir`.** POSIX deletes open files; Windows refuses, and JUnit's temp-dir cleanup turns that into "JUnit Failed to close extension context" — only on the `tests (windows)` leg, never locally on macOS/Linux. Two real burns, both in the dynamic-dependencies work: a test swapped a jar into `ModulesClassLoaderHolder` (holders deliberately never close loaders — the TEST must close the swapped `URLClassLoader` in `finally`), and a mocked `Instrumentation` captured the real `JarFile` passed to `appendToSystemClassLoaderSearch` (production keeps it open for the process lifetime by design — the test closes the captured instances in `@AfterEach` via Mockito `ArgumentCaptor`). Rule: whatever `JarFile`/`URLClassLoader`/stream a test causes to open on fixture files under `@TempDir`, the test itself must close, even when the production code's contract is to keep it open.
- **Sample-project tests live in `tests/ui/tests/sample/` and come in FAMILIES, not one class per sample.** `SampleProjectsIT` clones a *list* of `dirigiblelabs/*` repos through the IDE Git perspective, calls `Workbench.publishAll(true)` once, runs `forceProcessSynchronizers()` + `waitForStableSynchronization()`, and does all of that once under `@DirtiesContext(AFTER_CLASS)`; each subclass then verifies one sample per `@Test`. The clone-and-publish runs in a **`@BeforeEach` guarded by the family class**, deliberately not in a `@BeforeAll` on a `@TestInstance(PER_CLASS)` class — PER_CLASS autowires the test instance *before* `@BeforeAll`, so the platform boots before `IntegrationTest.cleanBeforeTestClassExecution()` deletes the Dirigible folder and the next sync pass reaps the platform's own registry (it surfaces as "`perspective-git` not found" on a blank page, nowhere near the cause). UI-based (Selenide → Chrome), slower than HTTP-only ITs — which is exactly why the boot, the browser and the publish cycle are shared. Three subclasses: `TypeScriptSampleProjectsIT` (the TS/JS decorator samples), `JavaSampleProjectsIT` (the client-Java samples) and `SampleLibraryLocalNativeAppIT` (alone, because it spawns a real OS process). **The family split is a runtime constraint, not taste:** `sample-entity-decorators` and `sample-java-entity-decorators` both own the `SAMPLE_COUNTRY` table and both CSVIM-seed it, so they cannot be published into the same instance. Before adding a sample to a family, check it against the family for a table/route/queue/websocket-endpoint/Java-FQN collision (the whole family shares one `javac` batch and one `ClientClassLoader`), and keep the verification order-independent — the methods run against one live instance. When adding a new sample, drop the project in its own `dirigiblelabs/*` repo first, then add its URL to a family's `getRepositoryUrls()`. Inventory of sample repos under `dirigiblelabs/*`: `sample-entity-decorators`, `sample-java-entity-decorators`, `sample-roles-decorator`, `sample-job-decorator`, `sample-listener-decorator`, `sample-extension-decorator`, `sample-component-decorator`, `sample-websocket-decorator`, `sample-store-api`, `sample-intent-model`. `IntentEditorLoadsIT` is not a `SampleProjectsIT` subclass (the intent generates in the workspace, not on publish) but uses the same clone-a-real-repo pattern: it clones `dirigiblelabs/sample-intent-model`, opens its `app.intent`, and drives the editor's Generate.

### Fixing a red master

1. `gh run list --branch master --workflow build.yml` and the nightly; per failed job,
   `gh api repos/eclipse-dirigible/dirigible/actions/jobs/<id>/logs > job.log` (`gh run view --log-failed`
   gives up on logs of this size), then `grep -aE '<<< (FAILURE|ERROR)!' job.log`.
2. Tell deterministic from flaky by comparing several master runs: the same test in every run after one
   merge is that merge's; once in many runs is a flake - read its server log lines for the stall.
3. Fix the test (or the product) on a branch, run the failing ITs by name on the failing database, and open
   one PR titled `tests: master CI green again - ...`, naming the PR that introduced each break.
4. Add the lesson to the table above when it is a new kind of cause.

### Merging and releasing

For whoever presses merge. From 2026-12-01 to 2026-12-24, 134 of 279 finished master builds were red, 108
of 265 PRs were merged while the latest finished build was red, and 181 were merged in bursts of five or
more (up to 22 in 9 minutes) against a build that takes 74 minutes (#9741). A PR's green gate is a median
of four merges old by the time it is merged.

1. **Master is red: merge its repair and nothing else.** A second break merged onto a red master is
   invisible until the first is fixed (#9342's failing test hid behind #9331's for three days; #9659's
   regression went in under a red `ui` shard). The repair goes first, not last (#9470 waited 17 hours
   behind 12 other merges).
2. **A burst is tested together.** Three times two PRs that were each green broke master as a pair
   (#9179 + #9093, #9532 + #9533, #9641 + #9513) - the first two did not compile. Until `master` has a
   merge queue or required up-to-date checks: merge at most five, wait for one finished `Build`, go on;
   and `gh pr update-branch` any PR whose gate ran before a merge in its area.
3. **A PR is merged on a finished gate of its current head.** Nine were merged before their gate ended,
   one 20 seconds after a 912-line push (#9287). A failed CodeQL check is answered on the PR before the
   merge, not after (#9064, #9416).
4. **`Depends-on: #N` is honoured, and a stacked PR is retargeted to `master` before the one below it is
   merged** - "Commit, push, PR" in `take-this-workflow.md`.
5. **A release is cut from a finished, green `Build` of its commit.** 17 of 20 releases were tagged before
   that build had finished, and it ended red for four (15.38.0, 15.40.0, 15.42.0, 15.50.0); 15.43.0's
   release run failed on a master that did not compile.
6. **A test that fails master twice has an issue and an owner that week.** Six tests were in 43 of 76
   sampled red runs; `DatabasePerspectiveIT` failed for three weeks and was hiding a product defect
   (#9654). "Unrelated failure" in a PR body carries that issue's number.

