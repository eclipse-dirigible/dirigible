---
description: Take a GitHub issue end to end — worktree off origin/master, implement + verify, commit, push, open the PR
---

Take the issue named in the arguments all the way to an open pull request, following
`.claude/docs/take-this-workflow.md` (imported into CLAUDE.md) exactly. This command IS the
standing authorization for every step below: do not stop to ask whether to branch, commit, push or
open the PR. Never merge.

Arguments: `$ARGUMENTS` — an issue URL or number (`https://github.com/eclipse-dirigible/dirigible/issues/NNNN`
or `#NNNN`). Refuse politely if it is neither.

**Keep the user informed at every step.** Before each command post a one-line note saying what you are
about to do; run each step as a separate, visible tool call; surface the key result lines.

1. **Read the issue.** `gh issue view NNNN --repo eclipse-dirigible/dirigible --comments`. Restate
   the defect and the acceptance criteria in two sentences. If the issue admits materially different
   designs, pick the one the issue's own text points at and say so — do not stop to ask unless the
   choices lead to different deliverables. **Write the acceptance as a list**: one testable line per
   "Done when" item. If the issue has none, post it as an issue comment now
   (`gh issue comment NNNN --body-file ...`) - it is what step 5 maps tests to and what decides `Fixes`
   against `Refs` in step 7.

2. **Check the shared checkout, then branch in a worktree.** `git status -sb` in the current checkout
   (if it is dirty, leave it alone — that is someone else's work). Then
   `git fetch origin && git worktree add ../wt-NNNN -b issue-NNNN-<slug> origin/master`, `cd` there,
   and confirm with `git status -sb` that HEAD is the new branch. All further work happens in the
   worktree.

3. **Isolate the Maven repository if anything else may build concurrently** (`pgrep -fl maven`,
   `git worktree list` showing other worktrees): clone `~/.m2/repository` to `~/.m2/repo-wt-NNNN` per
   the workflow doc and pass `-Dmaven.repo.local=$HOME/.m2/repo-wt-NNNN` to every Maven command.

4. **Implement.** Surgical changes traceable to the issue, under "Rules every change follows" of the
   workflow doc. The three that cost the most:
   - **Siblings.** Grep for what the changed code calls or reads (the method, the syntax, the key prefix),
     not for the line you fixed, and fix or account for every hit: sibling templates and the other branch
     of the same template, create / update / import, the power / my / partner / admin surfaces, the
     browser and the server reader of one format, rows written before the upgrade. Keep the grep and its
     hits for the PR body.
   - **Red first.** Write the test that reproduces the defect and watch it fail on the old code before
     the fix. Use awkward data (a `_` in a name, an apostrophe and a comma in a label, an empty optional
     text, a second language).
   - **Callers.** For a changed default, contract, shared read or public method, `git grep` every
     consumer and say what each one gets. Every text a
   person reads that the change adds is a catalog key in every shipped language - each `i18n/<locale>/` folder, today `en-US` and `bg-BG` - (`T(...)` in the UI,
   `CheckMessages` on the server), never an English literal - `conventions.md`, "Every new text a
   person reads is translatable".

5. **Verify.** In this order, each as its own visible step:
   - `mvn formatter:format` on the changed modules (`-pl <modules> -am`);
   - `find . -name formatter-maven-cache.properties -path '*/target/*' -delete` then
     `mvn -T 1C formatter:validate` — must be `BUILD SUCCESS`;
   - the changed modules' unit suites: `mvn -pl <modules> -am test -Dlicense.skip=true`;
   - the integration tests that cover the change, by name, after a
     `mvn -T 1C -P quick-build install -DskipTests -Dmaven.gitcommitid.skip=true` in the worktree
     (`rm -rf tests/tests-integrations/target/dirigible` first);
   - **what the PR gate will not run**: every IT the change adds or changes, and every IT that
     `git grep -nF '<old value>' -- tests/ '*/src/test/*'` finds for a text, key, selector or signature
     you changed, by name - browser ITs included - and once on PostgreSQL when the change touches SQL,
     DDL, locks or adds an IT (`keeping-master-green.md` has the recipe);
   - if the change added or changed Javadoc on a public SDK type, the release-profile javadoc build
     on the touched modules.
   If any step is red for a cause in your change, fix it and re-run. If it is red for a cause outside
   your change, say so with the output — that is a block, and the one legitimate reason to return
   without a PR.

5a. **Second reader, for a risk-class change** (authorization, tenant resolution, an anonymous endpoint,
   access grants; transactions, locks, jobs; schema, a data migration, tenant export / import; a new
   intent construct; a shared runtime script or template; more than 500 changed lines without generated
   files). Start a fresh reviewer agent with ONLY the issue text and `git diff origin/master` - never
   your own summary - and ask: which other code reads this syntax or contract, what an unauthorized or
   other-tenant caller gets, what state exists before the upgrade, what two concurrent calls and a retry
   do. Fix each finding or file it; keep the list for the PR body's "Independent review" section.

5b. **File the known gaps.** Every "not verified", "known limit", "follow-up" and "unrelated failure"
   you are about to write into the PR gets an issue now (`gh issue create`), or the words
   `accepted: <why>`. A bare line is not allowed.

6. **Stage explicitly and commit.** `git status --short`; if `modules/parsers/typescript/**` shows as
   modified, `git checkout -- modules/parsers/typescript` — it is build churn, never your change.
   `git add <the intended paths>`, then a plain `git commit` (identity from git config, never set by
   hand, never `--no-verify`) with subject `<area>: <what changed> (#NNNN)` and a body that states
   the cause, the change and what was verified.

7. **Push and open the PR.** `gh pr list --head issue-NNNN-<slug> --state all` (must be empty),
   `git push -u origin issue-NNNN-<slug>`, confirm `git rev-parse HEAD origin/issue-NNNN-<slug>`
   match. Write the body into a file of this PR's own, `"$TMPDIR/pr-NNNN-body.md"` (parallel sessions
   sharing one body file merged three PRs with another PR's description), with the sections of
   `.github/PULL_REQUEST_TEMPLATE.md`: Cause, Change, Same shape elsewhere (the grep and its hits),
   Verified (tests by name, the database, red before the change, each "Done when" line -> its test),
   Not verified (each line with its issue number), Independent review, Documentation, then
   `Fixes #NNNN` - or `Refs #NNNN` when a "Done when" line is not met, with the issue that carries the
   rest. Add `Depends-on: #MMMM` when another PR must be merged first. Then
   `gh pr create --base master --title "<commit subject>" --body-file "$TMPDIR/pr-NNNN-body.md"`, and
   read it back: `gh pr view --json title,body` - the `(#NNNN)` of the title is the number after
   `Fixes`, nothing is left unfilled, and the `pr-hygiene` check is green. After any later push, read
   the body against `git diff origin/master --stat` again and correct it.

7a. **Docs, when the change touches the intent DSL** (a key in `IntentParser` / an `*Intent` class, a
   refusal or default the generated application makes, `intent-dsl-features.md`, the assistant
   guide — whatever the issue was titled): open the spec proposal PR in `IntentFile/intent-specification`
   (`proposals/NNNN-<slug>.md`, never `versions/`; the body says `Refs <platform issue URL>` - never
   `Closes`/`Fixes` with it, which would close the platform issue when the proposal merges), the `IntentFile/intentfile.github.io`
   page and the `dirigible-io/dirigible-io.github.io` page, per `components/engine/engine-intent/CLAUDE.md`
   "Documentation sync", and add their URLs to the platform PR body. A spec issue alone is not this step.

8. **Report.** The PR URL, the doc PR URLs, the branch and worktree path, what was verified and what was not
   (with the issue numbers of step 5b), the second reader's findings, and the
   cleanup to run after the merge (`git worktree remove ../wt-NNNN`, `git branch -d`,
   `rm -rf ~/.m2/repo-wt-NNNN`).
