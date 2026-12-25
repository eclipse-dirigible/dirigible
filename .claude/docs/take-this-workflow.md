## "Take this issue" means ship the PR

**Trigger.** Any of these, from anyone, is a standing authorization for the WHOLE chain below, end to
end, without asking at any step: `take this: <issue url>`, `take this issue`, `take #NNNN`,
`implement #NNNN`, `fix #NNNN`, `fix this`, `do it`, or the `/dirigible-take <issue url>` command.
Never stop after implementing to ask whether to branch, commit, push or open the PR - the asking is the
thing being complained about. The only reason to come back without a PR URL is a genuine block: tests
red for a cause outside the change, or a design fork whose branches lead to materially different work.
Then say what blocks, what you did instead, and where the branch is.

**Never merge.** This repository is PR-only: the chain ends at the PR URL. Merging is a human decision.

### The chain

```
1. read the issue          gh issue view NNNN --repo eclipse-dirigible/dirigible
1a. name inherited limits  tell the user, before building, every limit the issue or the code it extends
                           imposes, each with the issue/PR that set it (see "Inherited scope is named")
1b. "Done when" is a list  one testable line per acceptance item; an issue without one gets it as an issue
                           comment before the first line of code (see "Rules every change follows")
2. worktree off origin     git fetch origin && git worktree add ../wt-NNNN -b issue-NNNN-<slug> origin/master
3. isolate .m2 (if shared) see "Maven repository isolation"
4. implement + test        module unit suite green, the relevant ITs green (see "Verification bar")
4a. the change rules       siblings, red first, callers, known gaps filed (see "Rules every change follows")
4b. second reader          a risk-class change is read by someone who did not write it, before the push
                           (see "A risk-class change gets a second reader")
5. format                  mvn formatter:format (changed modules), then validate with the cache wiped
6. commit                  plain `git commit` - identity from git config, never set by hand
7. push                    git push -u origin issue-NNNN-<slug>
8. PR                      gh pr create --body-file <a file of this PR's own>, the template's sections filled,
                           `Fixes #NNNN` = the issue in the title (see "Commit, push, PR")
8a. docs (DSL change)      a change to the intent DSL also opens the spec PROPOSAL PR, the site PR and the
                           dirigible.io PR (see "A DSL change carries its three doc PRs"); the platform PR body links them
9. report                  the PR URL, the doc PR URLs, what was verified, what was not, the inherited limits
10. clean up               after the PR merges: git worktree remove, delete the .m2 clone
```

### Inherited scope is named, never assumed in silence

A limit set by an earlier issue or PR is not a design decision of the session that builds on it. When
the work extends a feature whose scope someone else fixed (served only under `/public/...`, one tenant,
one database, one resolution strategy), say so to the user before building on it: what the limit is,
which issue or PR set it, and what it rules out. Ask when it shapes the result. Repeat it in the report
and in the PR body as a "Scope inherited from #NNNN" line. Never describe such a limit as "on purpose"
or "by design" without naming whose decision it was. #9265 built public-host tenant resolution on the
pages engine's public-only scope from #9261 without saying so, which hid that signed-in pages were not
served at all (fixed by #9270).

### Worktree, not branch switch

The primary checkout may be shared by several concurrent sessions (several Claude sessions, or a
colleague's IDE). Switching its branch, stashing in it, or `git add -A` in it silently destroys someone
else's uncommitted work - this has happened. So:

- **Always work in a dedicated worktree**: `git worktree add ../wt-NNNN -b issue-NNNN-<slug> origin/master`
  from the primary checkout. Branch off **`origin/master`** after a `git fetch`, never off the local
  `master`, which is routinely days stale.
- **Never `git stash`, `git checkout <branch>`, `git reset` or `git add -A` in the primary checkout.**
  If you already edited files there, create the worktree first, `cp` your changed files into it, then
  `git checkout -- <file>` them in the primary. Check `git status` in the primary before touching
  anything - if it is dirty, assume the dirt is someone else's.
- Verify the branch right before every mutating step (`git status -sb`, `git rev-parse --abbrev-ref HEAD`):
  `git checkout -b` has printed "Switched to a new branch" while HEAD stayed put, and a commit then
  landed on master.
- A second running Dirigible instance needs its own ports: `DIRIGIBLE_SERVER_PORT` alone is not enough,
  SFTP and FTP both default to 8022 (`DIRIGIBLE_SFTP_PORT`, `DIRIGIBLE_FTP_PORT`). Start long-running
  servers with `nohup ... & disown` in a normal shell call, kill by PID or `lsof -ti :<port>`, never
  `pkill -f dirigible` (it kills the other sessions' instances too).

### Maven repository isolation

Worktrees share `~/.m2`, so an `install` from one worktree replaces the SNAPSHOT jars another
worktree's integration tests are resolving - the classic symptoms are a `NoClassDefFoundError` for a
class that exists only on another branch, an IT failing at an assertion CI does not fail at, or a
generated file that "misses" your feature although `target/classes` has it. When more than one
worktree or session may build at the same time, give each worktree a private repository:

```
# macOS APFS (copy-on-write, seconds):   cp -Rc ~/.m2/repository ~/.m2/repo-wt-NNNN
# Linux (reflink where supported):         cp -r --reflink=auto ~/.m2/repository ~/.m2/repo-wt-NNNN
# anywhere (hard links also work):         cp -Rl ~/.m2/repository ~/.m2/repo-wt-NNNN
rm -rf ~/.m2/repo-wt-NNNN/org/eclipse/dirigible
```

then pass `-Dmaven.repo.local=$HOME/.m2/repo-wt-NNNN` to EVERY Maven command in that worktree (the
path is the `repository`-shaped directory itself, not its parent). Third-party artifacts are immutable
releases, so the clone stays valid; only the dirigible SNAPSHOTs are rebuilt. Alternative that installs
nothing: run the IT through the reactor, `mvn -pl tests/tests-integrations -am -P integration-tests
-Dit.test=<Name> ... verify`, which resolves sibling modules from the worktree's `target/`.

Never `mvn install` while an IT run is in progress in any worktree (`pgrep -fl maven` first).

### Building and testing in a worktree - the known traps

- **The full reactor fails at `dirigible-application`** with `Could not get HEAD Ref` from the
  git-commit-id plugin, which cannot follow a worktree's `.git` file. Environment noise, not your bug:
  add `-Dmaven.gitcommitid.skip=true` to every worktree build. A warm `mvn -T 1C -P quick-build install
  -DskipTests -Dmaven.gitcommitid.skip=true` of the whole reactor takes about a minute.
- **Generated files are committed, and the build rewrites them.** Three generators write into tracked
  paths; since #8754 a build of an unchanged tree leaves all three byte-identical. If one shows up in
  `git status` anyway it is not your change - `git checkout --` it, and stage intended paths explicitly
  (this has reached CI as a `code-style` failure on an unrelated PR more than once):
  - `modules/parsers/typescript/src/main/java/**` - antlr4 regenerates the parser whenever the grammar is
    not older than its output (any fresh checkout). The module runs the formatter in every profile, so
    the output matches the committed (formatted) copy, and the six generated files are excluded from the
    license header, which antlr4 would strip again. After editing a `.g4`, commit the regenerated files.
  - `components/engine/engine-camel/src/generated/**` - `camel-component-maven-plugin` writes the
    project version into `dirigible-java.json` / `dirigible-java-script.json`, so they go stale on every
    version bump (`versions:set` commits only poms). Commit the two regenerated files when you see them
    after a version change; the Java files there change only with a Camel upgrade.
  - `components/ui/editor-monaco/.../js/java-lsp-client.js` - the esbuild bundle of `js/lsp/` (`npm install
    && node build.js` in `generate-sources`). `package.json` pins esbuild and every bundled package
    exactly (there is no lockfile); a floating range is what made the bundle change on its own. Bump a
    pin and commit the rebuilt bundle together.
  - The integrations editor's component catalogue, `designer/components/components.json` +
    `components.properties` in `components/ui/editor-integrations` and in
    `components/resources/resources-karavan-libs` (#9403). Not rewritten by a build: it is the Camel
    components the runtime ships, and `CamelComponentCatalogueTest` (engine-camel) fails on every Camel
    version bump or added Camel dependency until it is regenerated with
    `mvn -pl components/engine/engine-camel test -Dtest=CamelComponentCatalogueTest -Dcamel.catalogue.regenerate=true`
    - commit the four rewritten files. The designer bundle next to them carries hand patches, see
    `components/ui/editor-integrations/PATCHES.md`.

  A build WITHOUT `-P quick-build` (license plugin active) also adds a second license header to the
  database and monitoring shell `index.html` (#8763) - same rule, not your change.
- **Stale H2 breaks IT runs after a killed JVM**: `rm -rf tests/tests-integrations/target/dirigible`
  before re-running locally.
- **Run one IT**: `mvn -o -P integration-tests -pl tests/tests-integrations verify -Dit.test=<Name>
  -Dselenide.headless=true` (after an install), adding `-Dit.groups= -Dit.excludedGroups=` when the
  class carries a `@Tag`. A local run may wedge in Spring context teardown AFTER the tests passed (a
  macOS file-watcher deadlock) and never write a report; read the assertion results out of the log
  before calling it a failure.
- `mvn test` in a worktree may need `-Dlicense.skip=true`; the javadoc release check is
  `mvn -P release -Dgpg.skip=true -DskipTests -Dlicense.skip=true -Dformatter.skip=true install -pl <modules> -am`.

### Verification bar (what "green" means before pushing)

1. `mvn formatter:format` on the changed modules, then **wipe the formatter cache and validate with
   CI's exact command**: `find . -name formatter-maven-cache.properties -path '*/target/*' -delete`,
   then `mvn -T 1C formatter:validate`. The cache can report success on files CI will reject.
   Run them without a profile, exactly as CI does. Since #8746 the profiles that set
   `skip.code.formatting` (`quick-build`, `tests`, `unit-tests`, `integration-tests`) skip only the
   formatting bound to the build lifecycle, so a directly invoked `formatter:format` /
   `formatter:validate` works under them too; before that fix they printed `Formatting is skipped`
   and BUILD SUCCESS without looking at a single file. If a formatter goal prints that line, your
   branch predates the fix - drop the profile.
2. The changed modules' unit suites green (`mvn -pl <module> -am test`).
3. The integration tests that cover the change green, by name - and for a template or generator change,
   an IT that COMPILES and RUNS the generated output (`IntentEmissionCoverageIT`, `IntentEngineIT`, a
   `*TemplateIT`), not only one that asserts rendered source text. A test that greps the template for
   the sentence you just wrote proves nothing.
4. Read exit codes correctly: `$?` after a pipe is the last command's, so grep the Maven output for
   `BUILD SUCCESS|BUILD FAILURE` or capture `mvn ...; MVN_EXIT=$?` directly.
5. For a template fix, grep the sibling templates and the other branch of the same Velocity template for
   the same code shape (`EntityController` vs `EntityMyController` vs `EntityPartnerController`;
   `Generate` vs `Job` vs `Posting`; the generate vs notify branch of `Job.java.template`; the power vs
   my/partner/admin views). A fix that reaches one of them is not done. The same holds outside the
   templates - "Rules every change follows", rule 1.
6. No new English text a person reads (`conventions.md`, "Every new text a person reads is
   translatable"). `git diff origin/master -U0 | grep -E '^\+.*([^:@.A-Za-z-](aria-label|title|placeholder|alt)="[A-Za-z]{2}|ValidationException\("[A-Za-z])'`
   comes back empty (a lower-case literal counts: #9135 added `aria-label="error"` past the capitalised-only
   form of this grep), the added JS builds no sentence by concatenation, and every key the change adds is
   in every shipped language's catalog (each `i18n/<locale>/` folder; today `en-US` and `bg-BG`). An issue whose fix adds a message names its key in
   "Done when".
7. **The ITs the PR gate will NOT run for you, run by name** - the gate is H2 and runs only the untagged
   HTTP ITs plus `@Tag("smoke")`; the `ui`, `slow` and `samples` shards and every PostgreSQL leg run first
   on master, where a break costs everyone's next push. So, before pushing:
   - **a changed text, aria-label, i18n key, CSS class, selector, store field or JS function signature**:
     `git grep -nF '<old value>' -- tests/ '*/src/test/*'` and run every IT it hits;
   - **a sync-to-async change** in a shared runtime script (`application-core/shell/js/**`, a store,
     `customActions.js`) or a literal turned into `T(...)`: every IT that reads that state right after the
     action (#9512 made `customActions.trigger()` wait for the catalog; `IntentCallActionSampleIT` read
     `confirmAction` synchronously and master went red on both databases);
   - **a new or changed IT, or any change to SQL, DDL, a column type, the JDBC catalog, locks or
     concurrency**: run it once on **PostgreSQL** too (recipe in `keeping-master-green.md`) - six of the
     22 master-green fixes since October were tests that had only ever run on H2.
   The rules for WRITING an IT that stays green (no substring checks over random ids, poll for the final
   value, unique selectors, a stub HTTP server reads its request body, no scheduler minute boundaries)
   are in [`keeping-master-green.md`](keeping-master-green.md) - read it before adding or changing an IT.
8. **When a PR in the same area merges before yours, `gh pr update-branch` and rerun your new tests.** A
   re-run of a failed check builds the OLD merge snapshot. Two PRs that each passed alone and failed
   together (#8913 + #8914, #8891 + #8898) are the cheapest red master to prevent.
9. Say plainly in the PR what was verified and what was not - name the ITs run, and on which database.
   Never describe a check you did not run.

### Rules every change follows

What the retrospective of the 265 PRs merged in December 2026 found repeated (#9741). The descriptions and
the tests were good; these are the places where a good PR still left a defect behind. Each rule names what
the PR body shows for it - a rule nobody can see applied is not applied.

1. **A fix covers the class, not the reported case** (46 PRs). Find every place with the same shape by
   grepping for **what the code calls or reads** - the method, the placeholder syntax, the catalog key
   prefix - never for the line you fixed: #9607 grepped `eqNormalized`, so `Import.java.template` kept the
   defect the repository template lost. The usual siblings: create vs update vs import; the
   power / my / partner / admin surfaces; browser reader vs server reader of one file format; H2 vs
   PostgreSQL; a new tenant vs rows written before the upgrade (#9264 -> #9296); a listed path prefix vs the
   rule behind the list (#9268 -> #9293). The PR body carries `Same shape elsewhere:` with the grep and
   what each hit got (fixed / not affected, why / issue #N).
2. **A bug fix's test was seen red.** Run the new test against the old code once and say so. "Not run
   against the old code" is not a state to merge in: #9339's test asserted the opposite of the issue's
   acceptance, #9586's asserted the wrong label as correct. Deleting or loosening a test names the
   behaviour it guarded (#9412 dropped three tests and the day-first date reading with them).
3. **Every "Done when" line has its test.** The PR body maps each acceptance line of the issue to the test
   that proves it, or to `not done -> #N`. An issue is closed by `Fixes` only when every line is met;
   otherwise the PR says `Refs` and the remainder has an issue (#9122, #9350, #9352 were closed short).
4. **A known gap has an issue number before the push.** Every "Not verified", "Known limit", "Follow-up"
   and "unrelated failure" line ends in `#NNNN` or in `accepted: <why>` (34 PRs left them bare, and they
   named where the next defects were: #9532 -> #9688, #9187 -> #9624). A flaky test you met is such a line.
5. **A changed contract lists its callers.** A default, an SPI, a shared read, a store field, a JSON
   shape, a public method removed or renamed: `git grep` every consumer and say what each got. #9426
   changed the zip upload default and the Documents page, which sends no `overwrite`, lost replace-by-zip.
6. **What stops running when this fails?** For every new refusal or early return, read the steps after it:
   #9109 stopped a CSV import at a refused record and skipped the identity-counter restart. State whether
   a retry is safe.
7. **Writing a table directly means dropping its owner's cache.** A service that caches what it reads
   (`CmsAccessService`, `TenantConfigurationCache`) is the only writer of its table, or the direct write
   invalidates it (the tenant import of #9538 did neither). The seam is `TenantDataReplacedListener`
   (core-base): the cache implements it, and the writer calls every listener bean after each step that
   writes, a failed one included - `TenantImportRunner.tablesWritten` is the example.
8. **A bounded read says so.** A `LIMIT` that feeds a filter, a count or a picker has a stable order,
   tells its caller there is more, and never yields a total (#9289: the first 100 matching labels, then
   rows and totals silently short).
9. **Two lists that must agree have a test that compares them** (`STRUCTURED_ATTRIBUTES` vs the parser's
   keys, #9311; `COPIED_WITH_THE_TENANT` vs the `TenantSchemaTable` beans, #9593). Better: derive one.
10. **A concurrency or performance claim is measured.** "Cannot race" is a test with two writers or an
   issue; "faster" is a statement count before and after (#9328 is the model).
11. **Test data is awkward on purpose.** A name with `_`, a label with an apostrophe and a comma, an
   optional text left empty, a key above 2^31, a second language, a table the platform created earlier,
   a date whose day and month differ: each of these found a December defect after the merge.

### A risk-class change gets a second reader

98% of the December merges carry no comment from a second person, and the PRs of 500+ lines were repaired
later in 20% of the cases against 4% for the smaller ones. Not every PR needs a review; these do, **before
the push**:

- authorization, roles, tenant resolution, an anonymous (`/public/**`) endpoint, access grants;
- transactions, locks, jobs and schedules, anything that retries;
- schema or DDL emission, a data migration, tenant export / import;
- a new intent construct, or a new reader of an existing syntax;
- a shared runtime script or template every generated application loads;
- more than 500 changed lines (generated and catalog files not counted).

The reader has not seen the implementation: a colleague, or a fresh agent given only the issue and
`git diff origin/master` (never the author's summary - a reviewer handed the conclusion returns it
confirmed). It answers four questions: which other code reads this syntax or contract; what an
unauthorized or other-tenant caller gets; what state exists before the upgrade; what happens on two
concurrent calls and on a retry. Every finding is fixed in the PR or filed, and the PR body carries
`Independent review:` with who read it, each finding and what became of it. A review comment that is
neither answered by a commit nor filed is lost at merge - three points on #9263 were.

### Commit, push, PR

- **Identity comes from git config.** Commit with plain `git commit`. Never pass `-c user.email=...`,
  never set `GIT_AUTHOR_EMAIL`/`GIT_COMMITTER_EMAIL`, never take an address from a tool's session
  context, a profile or a signature. Every contributor's commit email must be the one they signed the
  Eclipse Contributor Agreement with; any other address fails the `eclipsefdn/eca` check on the PR and is
  repaired only by rewriting history on every affected branch. Do not bypass the repository's git hooks
  with `--no-verify` - if a hook refuses the commit, the identity is wrong, not the hook.
- Commit subject in the repo's style: `<area>: <what changed, as a sentence> (#NNNN)`.
- Before any push: `gh pr list --head <branch> --state all` (never push new work onto a branch whose PR
  is merged), `git status -sb`, `git log --oneline -3`. After the push, `git rev-parse HEAD origin/<branch>`
  must match.
- `gh pr create` against `master` with the sections of `.github/PULL_REQUEST_TEMPLATE.md` filled in -
  cause, change, same shape elsewhere, verified, not verified, done when - ending with `Fixes #NNNN`.
  Report the PR URL.
- **The body is a file of this PR's own**, `--body-file "$TMPDIR/pr-NNNN-body.md"` with the issue number
  in the name, written in this session. Three December PRs were merged with another PR's description
  (#9423, #9429, #9667): a body file shared by parallel sessions, and the issues they really fixed stayed
  open. After the last push, read the body once more against `git diff origin/master --stat`: a body that
  describes the first cut (#9082, #9381, #9577) is a wrong body. `gh pr view --json title,body` after
  creating it: the `(#NNNN)` of the title is the number after `Fixes`, and no placeholder is left.
- **Merge order is a line, not a sentence**: `Depends-on: #NNNN` in the body of the PR that must wait.
  "Merge after #N" in prose was merged in the wrong order twice (#9101, #9421). The `pr-hygiene` check
  holds the PR red until the named PR is merged.
- **A stacked PR does not close its issue**: GitHub closes an issue only from a merge into `master`. Either
  open every PR against `master` (`gh pr update-branch` after the one below merges), or the PR that
  reaches `master` carries the `Fixes #NNNN` of every PR folded into it and its body is rewritten for the
  whole (#9280 and #8358 stayed open; #9095 merged with zero files).
- The `pr-hygiene` check (`.github/workflows/pr-hygiene.yml`) refuses an empty body, an unfilled
  placeholder, a title whose issue the body neither closes nor refers to, and an unmerged `Depends-on`.

### A DSL change carries its three doc PRs

A change is a DSL change by what it touches, not by how its issue is titled: a key added to or changed
in `IntentParser` / an `*Intent` class, a refusal or a default the generated application now makes, an
edit to `.claude/docs/intent-dsl-features.md` or to the assistant guide. Such a change is not done at
the platform PR: `components/engine/engine-intent/CLAUDE.md` ("Documentation sync") names the three
repositories, and the first of them is **proposal-first** — a `proposals/NNNN-<slug>.md` PR in
`IntentFile/intent-specification` with `Closes #<issue>`, never an edit to `versions/`, and never only
an issue. **A doc PR refers to the platform issue, it never closes it:** write `Refs
https://github.com/eclipse-dirigible/dirigible/issues/NNNN`, not `Closes`/`Fixes` with that URL -
GitHub closes a cross-repository issue when the doc PR merges, and the spec PRs merge first: #8775 read
CLOSED while its platform PR #8850 was still open. `Closes #<n>` is only for an issue of the doc
repository itself; the platform PR's `Fixes #NNNN` is the one that closes. The chain's step 8a is where they are opened, in the same session, and the platform PR body
lists their URLs. The 2026-11-04 audit (intent-specification #138-#166) is what a month of skipping
this step costs.

### Cleanup

After the PR is merged (not before - CI may need a follow-up on the branch):

```
cd <primary checkout>
git worktree remove ../wt-NNNN            # add --force only if you are sure nothing there is unpushed
git branch -d issue-NNNN-<slug>
rm -rf ~/.m2/repo-wt-NNNN                 # the clones are the big consumers: orphaned ones filled a disk once
git fetch --prune
```

`git worktree list` and `ls ~/.m2 | grep repo-wt-` show what is left over; a worktree whose branch's PR is
merged can go.
