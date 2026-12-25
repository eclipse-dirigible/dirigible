<!-- Please review the following before submitting a PR:
Dirigible's Contributing Guide: https://github.com/eclipse-dirigible/dirigible/blob/master/CONTRIBUTING.md

The title is `<area>: <what changed, as a sentence> (#ISSUE)` - the issue number, not the PR's.
A section that does not apply says "n/a" and why; the pr-hygiene check refuses an empty body,
a placeholder left unfilled and a title whose issue the body does not close or refer to.
-->

### Cause
<!-- What was wrong or missing, and where. For a fix: the PR that introduced it, if known. -->


### Change
<!-- What this PR does. Where it differs from the issue's proposal, say so. -->


### Same shape elsewhere
<!-- The grep for what the changed code calls or reads (not the line you fixed), and what each hit got:
     fixed here / not affected, why / issue #N. For a changed default, contract or public method: its callers. -->


### Verified
<!-- Tests by name and on which database (H2 / PostgreSQL). For a fix: that the new test fails without the change.
     Each "Done when" line of the issue -> the test that proves it. -->


### Not verified
<!-- Every line ends in an issue number or "accepted: why". Includes any failure you called unrelated. -->


### Independent review
<!-- Required for authorization / tenant / anonymous endpoints, transactions / locks / jobs, schema or data migration,
     a new intent construct, a shared runtime script or template, or 500+ changed lines:
     who read the diff, each finding, and what became of it. Otherwise "n/a". -->


### Documentation
<!-- The matching PR in https://github.com/dirigible-io/dirigible-io.github.io for a new SDK type, endpoint,
     configuration key or intent construct (an intent change also has its specification and site PRs). -->


<!-- Depends-on: #NNNN   (uncomment when this PR must be merged after another one) -->

Fixes #
