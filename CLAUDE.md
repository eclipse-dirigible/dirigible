# CLAUDE.md

Provides behavioral guidelines to reduce common LLM coding mistakes and guidance to Claude Code (claude.ai/code) when working with code in this repository.

**Tradeoff:** These guidelines bias toward caution over speed. For trivial tasks, use judgment.

The guidance is split by topic into `.claude/docs/` (each file carries its own headings). Edit the topic files, not this index.

## Always loaded

Guidance that applies to almost every change. Keep this set small: everything imported here is paid for on every turn of every session, and the harness warns once one file passes 40,000 characters or the imported total passes 150k characters.

@.claude/docs/behavioral-guidelines.md
@.claude/docs/take-this-workflow.md
@.claude/docs/project-build-run.md
@.claude/docs/repository-layout.md
@.claude/docs/synchronizer-model.md
@.claude/docs/client-java.md
@.claude/docs/intent-layer.md
@.claude/docs/conventions.md
@.claude/docs/ci-overview.md
@.claude/docs/external-docs.md

## Read on demand

Area-specific guidance. **Read the file before changing anything in the area it names** - these carry the traps that already cost someone a day. A rule in `.claude/rules/` names the same file when a matching path is read. A module with its own `CLAUDE.md` (`engine-intent`, `engine-java`, `data-store-java`, `engine-document`, `engine-native-apps`, `core-liquibase`) loads that file by itself.

| Topic | Read before touching |
| ----- | -------------------- |
| [`intent-dsl-features.md`](.claude/docs/intent-dsl-features.md) | any intent DSL construct: `engine-intent`, its generators, the templates it drives. This file is the index of the construct files in `.claude/docs/intent-dsl/` |
| [`harmonia-ui.md`](.claude/docs/harmonia-ui.md) | `template-application-ui-harmonia-java`, `template-form-builder-harmonia`, `application-core/shell/`, any `x-h-*` markup, a `harmonia.version` bump, or a suspected Harmonia bug (it is fixed upstream, never here) |
| [`shells.md`](.claude/docs/shells.md) | `resources-application`, `resources-builder`, `resources-monitoring`, perspective groups |
| [`blimpkit.md`](.claude/docs/blimpkit.md) | AngularJS IDE views/perspectives (`components/ui/*`, `bk-*` markup, `platform-links`) |
| [`tenants.md`](.claude/docs/tenants.md) | `core-tenants`, tenant resolution/selection, `security-oauth2`, tenant configuration |
| [`document-templates.md`](.claude/docs/document-templates.md) | `parsers/document`, `engine-document`, `.print` templates, PDF rendering |
| [`messaging.md`](.claude/docs/messaging.md) | `engine-listeners` broker config, `ide-messaging-monitoring`, messaging perspective |
| [`process-engine.md`](.claude/docs/process-engine.md) | `engine-bpm-flowable`: how a running process handles errors, timers and messages, a correction of the engine's behaviour |
| [`java-debugger.md`](.claude/docs/java-debugger.md) | `ide-java-debug`, `view-java-debug`, debug glyphs in `editor-monaco` |
| [`native-apps.md`](.claude/docs/native-apps.md) | `engine-native-apps` |
| [`keeping-master-green.md`](.claude/docs/keeping-master-green.md) | adding or changing any `*IT` / `*Test`, running an IT on PostgreSQL locally, or fixing a red master / nightly |
| [`mcp.md`](.claude/docs/mcp.md) | `engine-mcp`, the `sdk.mcp.Tool` annotation, the `/services/mcp` and `/services/mcp/<project>` endpoints |
| [`pages-engine.md`](.claude/docs/pages-engine.md) | `engine-pages`, a `*.ssr.html` page file, the `sdk.pages` types, `DIRIGIBLE_PAGES_SITES` |
| [`refusals-and-translations.md`](.claude/docs/refusals-and-translations.md) | a 400/409 refusal or any error body, a red `RefusalSourcesTest`, a logback pattern or appender, code that reads a language (`AppLanguage`, `EffectiveLanguage`), a red i18n guard (`I18nKeyCoverageIT`, `HarmoniaTemplateLiteralsIT`, `PseudoLocaleHarmoniaIT`) |
| [`module-boundaries.md`](.claude/docs/module-boundaries.md) | a module's `pom.xml` dependencies, a hand-over to a script engine, a use of an `ide-*` module outside `components/ide`, the server-side script deprecation signals, a foreign key to another module's entity |
| [`browser-security.md`](.claude/docs/browser-security.md) | CORS, CSRF, the `/stomp` endpoint, the security response headers, the session cookie, a `CustomSecurityConfigurator` |
| [`ci.md`](.claude/docs/ci.md) | a workflow under `.github/workflows/`, a test tag or a shard, the test framework (`IntegrationTest`, the shared test JVM, timeouts), a release that stopped half-way |
| [`model-generation.md`](.claude/docs/model-generation.md) | `ide-template`, a template descriptor, the `.gen` descriptor, `POST /services/ide/generate/model` |
| [`synchronizers.md`](.claude/docs/synchronizers.md) | a synchronizer, `SynchronizationProcessor`, the registry watchers, `FAILED` / `FATAL` handling, what a `.bpmn` delete does |
| [`tables-and-schemas.md`](.claude/docs/tables-and-schemas.md) | `TableAlterProcessor`, `SchemasSynchronizer`, a column drop, rename or type change, an index on a `.table` or `.schema` |

Add a rule to the file of its area, and its opening to that file's contents list. A new area is a new file in `.claude/docs/`, a row in this table and a rule in `.claude/rules/` that lists its paths; it gets an import line only if it applies to nearly every change. A nested `CLAUDE.md` and a rule file stay under 40,000 characters, because a longer one is cut off when it loads: move the detail into a file beside it and link to that file.
