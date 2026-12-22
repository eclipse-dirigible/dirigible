# engine-intent: follow-ups and the done log

Part of the [`engine-intent` guide](../CLAUDE.md). A done-log entry about one construct was moved to that construct's file, under "From the done log": see [`.claude/docs/intent-dsl-features.md`](../../../../.claude/docs/intent-dsl-features.md).

## Follow-ups

- ~~`.access` rules from intent~~ **DONE** ([#6760](https://github.com/eclipse-dirigible/dirigible/issues/6760)): the `can:` tokens bind the entity / report gates, and `<intent>.access` covers the published paths when `.settings` asks. What is still open is a **custom-action** vocabulary - an `Order:approve` has no generated URL, so it is reported as an advisory and enforced by hand under `custom/`.
- Lower-priority model-layer generators: DSM / schema / table / view / csvim / csv. The EDM-only entry already covers the same surface implicitly, so these are optional refinements rather than gaps.
- ~~Chain the model-to-code templates from the editor's Generate button~~ **DONE** (2026-08-13): `IntentGenerationService` runs the `.settings` recipes in-process right after writing the model files, so Generate produces the whole app in one call. The `.gen` descriptor note below still stands as the mechanism a *classic* (non-intent) project uses. **The hook is the `.gen` descriptor** that real-world Dirigible application projects keep next to each model file (`<model>.model.gen` beside `<model>.model`, one `<form>.form.gen` per form - named after the model file's whole name since #7057, the legacy base-name form still read): it records `templateId`, `filePath`, `genFolderName`, `tablePrefix`, `dataSource` and the perspective layout - exactly the parameters the IDE generation service replays. A future `GenDescriptorIntentGenerator` could emit these with `"tablePrefix": ""` baked in (the prefix already lives in the intent-prefixed `dataName`), making the editor's Generate chain straight into `GenerateService.generateFromModel(...)` - the exact mechanism the form-builder's Regenerate button already uses (see `editor-form-builder/js/editor.js`).
- Reference layout: production Dirigible application projects are the canonical real-world shape this engine generates towards - model files (`<app>.edm`/`.model`, `<process>.bpmn`, `*.form`, `*.report`) at the project root, template output under `gen/`, hand-written BPMN service-task handlers under `tasks/` (our `custom/` concept), generated translation skeletons under `i18n/`. Their `.form` files match the FormIntentGenerator output shape key-for-key (`metadata`/`feeds`/`scripts`/`code`/`form`).
- Translation skeletons (`i18n/<locale>/<form>.form.json`, `<model>.model.json`) as an additional intent generator, mirroring the production project layout.
- Mark intent-generated model files as not-for-hand-editing in the IDE (decoration in the Projects view or a banner in the modelers).
- `/custom/` escape-hatch directory + per-slice hook points in the generators (the generators must learn to preserve `/custom/` files alongside their gen output).
- `reverse-engineer intent` command for migrating classic projects.
- `onSchedule` triggers (only entity-lifecycle triggers are wired today) are folded into the **"Planned: declarative glue"** section above. (A configurable business key + a `timestamp` generation strategy are now **done** — see the trigger semantics bullet and the Done list.) Note: **no TypeScript counterpart** - TS is being deprecated; all glue targets annotated client-Java (`@Scheduled` etc.).

**Done:**

- **AI assistant (Claude chat + patch preview), third pane of the Intent Editor.** See the "AI assistant" section below. Server-side Anthropic bridge (`agent/IntentAgentService` + `IntentAgentEndpoint`, `POST /services/ide/intent/agent`); the key lives server-side in `DirigibleConfig` and never reaches the browser. The assistant proposes **anchored edits** via a `propose_intent` tool (whole-document `yaml` as the fallback, #6958) and the server splices them into the buffer, so the editor still renders a Monaco diff of the complete document and Accept replaces the buffer (still unsaved) - the agent never writes disk or runs the generators. "Edit shape, not file shape" is now the wire contract, not only prompt discipline. `IntentEngineIT.agent_reports_when_not_configured` covers the network-free 412 path.

- **Platform-links injection moved to request time** (engine-web, commit `c9969c0517`): `HtmlPlatformLinksInjector` is now a Spring bean injected into `WebService.sendResource`, which replaces `<meta name="platform-links">` when serving registry HTML; the racy in-place file watcher (`HtmlPublicLinksLocalRegistryWatcherHandler`) was deleted. This fixed the long-standing "tag not replaced on first publish" bug (the watcher read files mid-copy and lost the event). Note: the `WEB_CACHE` ETag cache caches tags, not bodies, and is never invalidated - a browser may need a hard refresh once after this change.

- Editor-first architecture: `editor-intent` (split text + live diagram, Save, Generate) registered for `*.intent`; `POST /parse` + workspace-targeted `POST /generate`; no synchronizer, no JPA artefact, nothing in the registry until publish.

- Structural validation on parse: duplicate names, dangling relation / form / report / seed targets, unknown field / relation / step kinds, decision then/else target checks, multi-PK and empty-seed checks. Surfaced via `IntentValidationException` with the complete list of issues in one error message; the editor shows them inline.

- All six v1 model-layer generators: `EdmIntentGenerator` (entities -> .edm + .model), `BpmnIntentGenerator` (processes -> .bpmn), `FormIntentGenerator` (forms -> .form), `ReportIntentGenerator` (reports -> .report), `PermissionIntentGenerator` (permissions -> .roles), `CsvimIntentGenerator` (seeds -> .csvim + .csv).

- Integration test [`IntentEngineIT`](../../../../tests/tests-integrations/src/main/java/org/eclipse/dirigible/integration/tests/api/IntentEngineIT.java): parse (full model + all-issues-at-once validation), generate into the workspace project with content assertions on every artefact, the stale-output scrub, and 422 on invalid intents. HTTP-only, no Selenide, no synchronization cycles - the whole class runs in under a minute.

- Stale-output scrub on regeneration (the project-root ownership contract above).

- Reliable `forceProcessSynchronizers` (bounded wait instead of silent skip) in `core-initializers` - kept even though intent no longer uses it; it fixes a whole class of IT flakes.

- Diagram pane rendered with mxGraph 4.2.2 (replacing Mermaid) using a fixed brand-colour palette that reads on both themes - this resolved the dark-mode invisible-lines and theme-switch "Syntax error" defects by construction.

- Source pane is an embedded Monaco editor with YAML highlighting (replacing the plain textarea), theme-synced to the IDE via `ThemingHub`, reusing the `/webjars/monaco-editor/...` webjar `editor-monaco` already ships.

- EDM output aligned to the Dirigible conventions: PascalCase property names (columns stay UPPER_SNAKE), `auditType="NONE"` and `isRequiredProperty` on every property, and **full relationship metadata on every FK property** (`relationshipType`/`Cardinality`/`Name` + `relationshipEntityName`/`relationshipEntityPerspectiveName`/`relationshipEntityPerspectiveLabel`) - the last two are what the generated UI uses to build the FK dropdown's data-service URL; without them the dropdown loaded `api/undefined/undefinedController.ts` and failed.

- REST template fix (`template-application-rest-v2`): the max-length validation is now guarded by `$property.dataLength`, so a CLOB/text property (no length) no longer leaks a literal `${property.dataLength}` into the generated controller. The Java REST template already had the guard.

- CLOB on ALTER TABLE fix (`modules/database/database-sql` `DataTypeUtils`): a `text` field maps to a CLOB column, and while CREATE TABLE accepted the literal `CLOB`, the second sync's `TableAlterProcessor` failed with `Type [2005] not supported` - `getDatabaseTypeName` maps a JDBC type code back through `DATABASE_TYPE_TO_DATA_TYPE`, which was missing `Types.CLOB` (2005) and `Types.NCLOB` (2011) even though `STRING_TO_DATABASE_TYPE` parsed `"CLOB"` the other way. Both are now mapped to `DataType.CLOB`/`NCLOB`; covered by `DataTypeUtilsTest`. (Platform fix, not intent-specific - any CLOB column hit this on ALTER.)

- Cross-artefact PascalCase: the `.form` control `model`/`id` bind to the PascalCase EDM property name; a bare to-one relation report dimension auto-joins and shows the target's `name`-like field instead of the raw FK id.

- **Process glue externalized to `<intent>.glue`** (the precedent: `.report`/`.form` were lifted out of the EDM). The `triggers` + `resolvers` collections live in `.glue` (`GlueIntentGenerator`), NOT the `.model` - the EDM describes entities, the BPMN describes flow, neither owns "who starts a process / how its context is populated". The Glue-Code template binds to `extension: "glue"`; the generation pipeline has `triggers` + `resolvers` collection cases. (Supersedes the older "triggers in the .model" wiring.)

- **Declarative-glue catalog (notifications, schedules, integrations, inbound arrivals, outbound departures, rollups)** generated as annotated client-Java off the shared `EventBinding`/`NotificationSupport`/`ScheduleSupport`/`Criteria` core, plus `<intent>.glue` collections + `template-application-events-java` templates + the the pipeline's collection cases. The canonical showcase is `IntentEngineIT`'s `INTENT_YAML`; mirrored into `dirigiblelabs/sample-intent-model`. See "Status of the catalog".

- **BPMN readable names.** Unified lower-camelCase element ids (resolver task id is the lower-camel handler) + humanized task/gateway/process `name`s via `IntentNaming.humanize`/`camelCase`; the process id stays compact. Asserted by `IntentEngineIT.assertBpmn` + `IntentEditorLoadsIT` (canvas shows "Librarian Review").

- **Editor renders the glue + outputs.** New `renderGlue()` "Glue & Outputs" mxGraph section with SAP-icon-badged cards edged to their entities (see the diagram section). `IntentEditorLoadsIT` asserts the `loanUpdated` card renders.

- **Parser hardening.** A wrong-typed scalar (e.g. an unquoted brace recipient `to: {member.email}`, which YAML parses as an object) now surfaces as a clean `IntentValidationException` issue with a helpful message instead of a raw 500 Gson error that wedged the editor. `IntentParserTest` covers it.

- **Externalized AI system prompt.** Moved from an inline string to `intent-assistant-guide.md` (classpath resource, fail-fast load), corrected to the full current schema incl. the glue catalog + `businessKey`/`businessKeyStrategy`, and restored the propose-the-whole-file tool contract the draft had dropped.

- **CI runs on Corretto 25** (compile target stays 21); the integration-test fork gets `-Xmx6g`. (Root-level change; recorded here because it landed alongside the intent work.)

**Cross-artefact field naming:** the `.form` control `model` (and control `id`) bind to the entity property, so they use `IntentNaming.pascalCase` to match the EDM property names (`loanedOn` -> `LoanedOn`). The `.report` references physical UPPER_SNAKE columns and humanized display aliases (no camelCase property identifiers), so it needs no PascalCasing.
