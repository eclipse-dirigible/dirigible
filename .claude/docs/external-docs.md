## External documentation

### The help portal

The user-facing help portal at <https://www.dirigible.io/help/> documents:

- the IDE perspectives: Workbench, Database, Git, Operations, Documents;
- artefact authoring: Jobs, CSVIM, Entity model, OData, Listeners, Camel routes, BPMN;
- the JS/TS API reference (`/api/`);
- the deployment guides: Docker, Kubernetes, Cloud Foundry.

It is useful when reading an integration-test fixture under `tests/tests-integrations/src/main/resources/<TestName>/`, or when asking what a given artefact extension is supposed to do.

- **The portal is a separate repository:** <https://github.com/dirigible-io/dirigible-io.github.io>, a VitePress 1.5 + Vue site. That repository's own `CLAUDE.md` is the authority on its layout and rules.
- **A doc fix goes there as a PR, not into this repository.** A merge to its `master` deploys straight to www.dirigible.io through GitHub Actions.
- **Guidance that mentions `docs-help/`, `mkdocs.yml` or `blogs.json` is wrong.** It predates the migration from Jekyll and six MkDocs instances in June 2026.
- **The current shape:**
  - Help pages are under `docs/help/**`, in 11 top-level sections. A new page also needs its sidebar entry in `docs/.vitepress/config.mts`.
  - A blog post is a single file, `docs/blogs/YYYY/MM/DD/<slug>.md`, with frontmatter: `title`, `description`, `author`, `author_gh_user`, `author_avatar`, `read_time`, `publish_date`. `docs/data/blogs.data.ts` generates the listing, so a post needs no nav or index edit.
  - Post images are under `docs/images/<post-slug>/` and are referenced relatively: `../../../../images/<post-slug>/…` from a post.
- **House rules that bite:**
  - no em or en dashes anywhere in source, plain hyphens only;
  - VitePress admonitions (`::: tip`), not MkDocs ones (`!!!`);
  - frontmatter on every page;
  - absolute cross-links (`/help/...`);
  - `ignoreDeadLinks: true` masks broken links at build time, so validate with `npm run docs:build` before pushing.

### The sample repositories

The companion sample repositories under `dirigiblelabs/*` are separate too. An end-to-end test that clones one (a `SampleProjectsIT` subclass) clones that repository's HEAD, so the merge order follows the dependency direction, both ways:

- A dirigible-side IT that expects new sample content needs the sample-side PR merged first. Otherwise it clones an empty `master`.
- A sample-side change that uses a new platform API needs the platform PR merged first. Merged early, the sample breaks every PR's CI and master until the platform lands. This happened with the typed-handler interfaces: the sample PR merged a day before platform PR [#6010](https://github.com/eclipse-dirigible/dirigible/pull/6010), and the Java entity-decorators verification failed across the board until #6010 merged.
- Re-running a failed PR check does not pick up a newer master: a re-run builds the original merge snapshot. Use `gh pr update-branch`, or push, to get a fresh merge.

### Environment variables and URLs: the code is the source of truth

- **Names and defaults of environment variables.** Trust `modules/commons/commons-config/src/main/java/org/eclipse/dirigible/commons/config/DirigibleConfig.java` (the enum) and `Configuration.java` (the allow-list), not the portal: its env-vars page lags the code by months.
- **OAuth.** The in-repo flow is Spring's `spring.security.oauth2.client.registration.github.*`, activated by the `github` profile and configured through `DIRIGIBLE_GITHUB_CLIENT_ID` / `_CLIENT_SECRET` / `_SCOPE` (`build/application/src/main/resources/application-github.properties`). It is not the generic `DIRIGIBLE_OAUTH_*` entries that some doc pages still describe.
- **URLs.** The current servlet mappings are rooted at `/services/...` and `/public/...`, per `BaseEndpoint`. Any `/services/v4/...` URL in a doc snippet is legacy.
