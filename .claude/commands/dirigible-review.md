---
description: The regular look back over merged PRs — weekly follow-through, or a themed audit of one area
---

Look back over what was merged and report what needs an owner. Arguments: `$ARGUMENTS` - `week`
(default: the last 7 days), `since YYYY-MM-DD`, or `area <name>` (a themed audit: `document access`,
`notify`, `tenant import`, `report SQL`, `shells`, ...). Read-only on the repository; issues are filed
for what is found, nothing is merged, closed or commented on. Rules behind it: `take-this-workflow.md`
("Rules every change follows") and `keeping-master-green.md` ("Merging and releasing"); the first run
and its numbers are in #9741.

A weekly review does not re-read every diff - at 60-70 merges a week that is neither possible nor where
the defects were. It closes what was left open. Work through the six lists, each as its own visible step,
and file an issue for every item that has none (security-sensitive findings are reported to the
maintainer, not filed publicly):

1. **Red master and nightly runs.** `gh run list --branch master --workflow build.yml --created '>=<date>'
   --json conclusion,databaseId,headSha,createdAt` and the same for `nightly.yml`. For the failed runs,
   the failing tests (`keeping-master-green.md`, "Fixing a red master"). Output: every test that failed
   twice, with its issue number - file the missing ones - and the share of red builds against last time.
2. **Issues left open after their fix, PRs with the wrong body.** For each PR merged in the window: the
   `(#NNNN)` of its title against the state of that issue (`gh issue view NNNN --json state`); a merged
   PR whose title issue is still open is either a wrong `Fixes`, a stacked merge or an unmet "Done when" -
   say which. `node .github/scripts/pr-hygiene.mjs` over the merged bodies finds the wrong ones.
3. **"Not verified" lines.** Extract the "Not verified" / "Known limit" / "Follow-up" sections of the
   window's PR bodies. Every line without an issue number or `accepted:` gets a verdict: verify it now
   when that is cheap, else file it. In December these lines named where the next defects were.
4. **The week's repairs.** PRs that fix something merged in the last four weeks (titles and bodies naming
   a regression, "master green again", "introduced by #N"). For each: the cause PR, the delay in days,
   and the rule or check that would have stopped it - add the lesson to `keeping-master-green.md` or to
   "Rules every change follows" when it is a new kind.
5. **Risk-class merges without a second reader.** PRs of the window that touch authorization, tenant
   resolution, anonymous endpoints, access grants, transactions, locks, jobs, schema, tenant export /
   import, a new intent construct or a shared runtime script, or change 500+ lines, and whose body has
   no "Independent review" with findings. Read those diffs now, one fresh reviewer agent per PR given
   only the issue and the diff, with the four questions of "A risk-class change gets a second reader".
6. **Open defects by age.** Open issues labelled or titled as defects, older than 14 days, highest
   severity first; and open PRs older than 14 days, outside contributions first.

**A themed audit** (`area <name>`) replaces lists 3-5 with one question asked across the whole area,
whenever it was merged: every reader of one syntax, every writer of one table, every copy of one
template or script, every caller of one access check - on realistic data, end to end, on both databases.
It is how the translations audit of 2026-12-22 found what CI had not (#9595-#9598). Pick the area from
list 4: where repairs cluster.

Report: the six lists as short tables, the issues filed, what was verified and how, and the three numbers
to compare with next time - the repair rate (repairs / merges), the share of red master builds, and the
age of the oldest test still failing master.
