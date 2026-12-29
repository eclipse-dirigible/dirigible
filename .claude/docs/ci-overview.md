## CI overview

What CI runs, and what the PR gate leaves out. The rest is in [`ci.md`](ci.md): the job budget, the shared test JVM, timeouts and diagnostics, the tagging convention, the PostgreSQL legs and the release workflow. Read it before touching a workflow, a test tag or the test framework.

### Push to master: `.github/workflows/build.yml`

`build.yml` is the source of truth for "does this build pass" on a push to master:

- `code-style`: `mvn -T 1C formatter:validate`
- `tests` (ubuntu + windows matrix): `mvn clean install -P unit-tests`
- `integration-tests-h2` / `-postgresql`: the full Selenide IT suite, `mvn clean install -P integration-tests` with the matching `DIRIGIBLE_DATASOURCE_DEFAULT_*` env vars. MSSQL is no longer a CI leg (removed in #6150).
- `build-deploy`: `mvn clean install -P quick-build`, then a Docker buildx multi-arch image push to `dirigiblelabs/dirigible`.

Each database leg is sharded into four parallel matrix jobs, selected by tag expression. The wall clock of a run is therefore its slowest shard, not the whole ~2h30 suite:

- `api`: `!ui & !slow & !upgrade & !perf`, itself run as three hash partitions, `api-1` / `api-2` / `api-3`
- `ui`: `ui & !slow & !sample & !camel`, likewise run as `ui-1` / `ui-2`
- `samples`: `ui & !slow & (sample | camel)`
- `slow`: `slow`

The shards partition the suite: keep them disjoint and complete when adding a tag. Measured on nightly run 34428729298 (h2 / postgresql): `api` 57 / 62 min, `slow` 42, `ui` 36 / 36 (58-83 by December 2026, cancelled once at the cap, hence its split), `samples` 13 / 13, against a `timeout-minutes: 90` per job.

### PR gate vs full suite (smoke / nightly split)

The full Selenide UI suite takes ~1.5h per database, so it does not run on every PR.

**`pull-request.yml`** (every PR) runs `code-style`, the unit `tests`, `docker-build` and the **`smoke-tests`** gate on H2:

`mvn clean install -P integration-tests -Dit.groups="(!ui | smoke) & !upgrade & !perf"`

- The tag expression selects the HTTP-level ITs (untagged, so `!ui`) plus the few UI journeys explicitly marked `@Tag("smoke")`. One of them is a full clone, generate and validate app lifecycle: `IntentEditorLoadsIT`, the intent Generate flow.
- That is ~437 classes and ~171 min of test time (December 2026). Each IT class boots its own Spring context, in one shared JVM since #7868.
- The set runs as five `smoke-tests (k/5)` jobs, each adding `-Dit.partition=k/5`, with `timeout-minutes: 60` per partition. It is the same `ClassPartitionFilter` hash partition as the `api` shard: disjoint and complete by construction. As four jobs, the slowest reached the cap on a slow runner.
- A `smoke-tests` job that fails unless all five passed is the gate's single check.
- When a partition nears its cap, add partitions rather than shrinking the smoke set. The hash decides the balance, so simulate the new count on the class times of a recent run first: six would have been no better than five. Keep the smoke-tagged UI set small all the same.

The gate also runs **`changed-its`**: the `*IT` classes the PR adds or changes (and the IT a changed fixture folder is named after), by name and whatever their tag, once on H2 and once on PostgreSQL (#9742). So a PR's own new browser IT or PostgreSQL-sensitive IT no longer runs for the first time on master. A class that never boots the application (no `IntegrationTest` in its superclass chain, such as `I18nKeyCoverageIT`) runs on H2 only: the PostgreSQL leg asserts that rows were written, which only a booted application does, so a leg left with no class says so and skips its steps (#10012, `.github/scripts/changed-its.mjs`). No changed IT, no run; `upgrade` and `perf` classes stay with their own jobs. It does not find the ITs a change reaches without touching them - those are still yours to run by name.

**`pr-hygiene.yml`** (every PR, and again when its description is edited) checks the description mechanically with `.github/scripts/pr-hygiene.mjs`: a non-empty body, no placeholder left unfilled, the issue of the title closed or referred to by the body, a `Depends-on: #N` that is merged (#9741).

**`nightly.yml`** (cron `0 2 * * *` + `workflow_dispatch`) and **push to master** (`build.yml`) run the full suite on H2 and PostgreSQL.

**Apart from the ITs the PR itself touches, a green PR gate says nothing about the `ui` / `slow` / `samples` shards or about PostgreSQL.** Before pushing, run by name the ITs your change can reach there. What to run, the local PostgreSQL recipe and the rules for writing an IT that stays green are in [`keeping-master-green.md`](keeping-master-green.md).
