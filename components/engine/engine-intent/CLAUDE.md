# engine-intent

A single `.intent` YAML file at a project root becomes the source of truth for every other authoring artefact in that project. The intent layer is **one altitude above** the existing model files: where Dirigible used to have hand-authored `.edm` / `.bpmn` / `.form` / `.report` / `.roles` / `.access` / `.csvim` and code-gen them to TS / HTML / Java / SQL on demand, the intent layer authors the **`.edm` / `.bpmn` / ... model files themselves** from one YAML.

The whole feature lives in `org.eclipse.dirigible.components.intent.*`.

## Where the rest of this guide lives

This file is loaded whenever a file of this module is read, so it holds only what every change here needs and stays under 40,000 characters. Read the file named below before working on its subject.

| File | Subject |
| --- | --- |
| [`docs/module-layout.md`](docs/module-layout.md) | "Module layout": the package tree and the `editor-intent` module |
| [`docs/editor-diagram.md`](docs/editor-diagram.md) | "Intent Editor diagram = mxGraph": the diagram pane, its fixed palette and the stale-jar trap. Read before touching `editor-intent/js/editor.js` |
| [`docs/generators.md`](docs/generators.md) | the six generators and what each writes, the report query rules, and the permission gates (`can:` tokens, `<intent>.access`, `extraRoles`, `additive`, `exclusive`) |
| [`docs/ai-assistant.md`](docs/ai-assistant.md) | "AI assistant", "The shared AI layer" with the Workbench Java assistant, and "Conversation store" |
| [`docs/glue.md`](docs/glue.md) | declarative glue: the catalog, the guardrails, the event axis and its status |
| [`docs/follow-ups.md`](docs/follow-ups.md) | "Follow-ups": what is still open, and the done log of engine work |
| [`.claude/docs/intent-dsl-features.md`](../../../.claude/docs/intent-dsl-features.md) | the semantics of every YAML key, one file per construct family |

## Editor-first architecture - **read this first**

**The intent is an authoring artifact, not a runtime artifact.** The platform draws this line
sharply and it dictates the whole design: authoring artifacts (`.edm`, `.model`, `.form`,
`.report`) get **editors in the workspace plus an explicit Generate step**; only runtime artifacts
(`.roles`, `.bpmn`, `.csvim`, `.table`, jobs, listeners, ...) are reconciled from the registry by
synchronizers. The `.edm` is the precedent: it has NO synchronizer - and neither does the intent.

The developer workflow (the only flow):

```
1. create a project in your workspace
2. create app.intent (any *.intent) at the project root, authored by hand / Claude / structured panel
3. double-click → the Intent Editor opens: editable YAML text left, live read-only diagram right
   (ER + one flowchart per process + forms/reports/roles/seeds summaries), validation issues inline
4. click Generate → the six generators write the derived model files NEXT TO app.intent,
   IN YOUR WORKSPACE PROJECT (nothing is published):
       <intent>.edm + <intent>.model     ← entities + relations + UI metadata
       <process>.bpmn                    ← processes
       <form>.form                       ← forms
       <report>.report (+ <report>Lines.view / <report>Correspondence.view) ← reports
       <intent>.roles                    ← permissions
       <seed>.csvim + <seed>.csv         ← seed data
5. (follow-up: Generate also chains the model-to-code templates via .gen descriptors)
6. publish → the registry receives intent + models + generated code together;
   the per-artefact synchronizers bring the runtime live as for any other project
```

**Why the project root and not `gen/`:** the model-to-code templates ("Generate from EDM") treat
`gen/` as their exclusive output folder and **wipe it on every regeneration** - intent output placed
there would be destroyed the first time the user generates the application code. The project root is
where every real-world Dirigible application keeps its model files. The folders layer as: `app.intent`
(authored) + root model files (intent-owned, scrubbed by this engine's Generate) → `gen/`
(template-owned, wiped by the template engine) → `custom/` (hand-written escape hatch, touched by
nobody).

The published `app.intent` in the registry is an inert source file (exactly like a published
`.edm`). Consequence to document, not fix: an intent-only project deployed headlessly (git →
registry) does not self-materialize - the generated models are committed/published artifacts,
produced in the workspace.

Intent generators stop at the **model file**. They never emit `Entity.ts`, `Controller.ts`, `Repository.ts`, HTML, Java, or SQL directly - those come from the IDE's existing "Generate from EDM / Schema / BPMN" templates, fed by the model files this engine wrote. That contract is non-negotiable; see "Wrong turns we already made" below.

## Design context (what we agreed)

Distilled from the chat that produced the initial scaffold. Read this BEFORE designing additional pieces - half of these decisions are not obvious from the code.

### Why this exists

Dirigible is already model-driven (the synchronizer model = "declarations on disk → running app"). Adding an intent layer above EDM/BPMN/form/DSM is the natural next abstraction. The second half of the pipeline (intent → standard models → generated app) reuses what already exists: project templates, decorator-driven scaffolding, the TS/Java SDKs. No new runtime concept - just a new authoring layer above the existing ones.

The dream is "no code, no modelling - just prompt": user describes what they want in natural language to Claude (or any LLM); Claude proposes a patch to `.intent`; the user accepts in the Intent Editor; Generate refreshes the model files at the project root, and the template engine turns them into the app under `gen/`; the editor's diagram pane renders the intent for a quick read-only visual at every step.

### Three things any non-trivial change here must reckon with

1. **Expressiveness ceiling - the thing that kills MDE projects.** Every EDM attribute, every BPMN gateway condition, every form validator, every report aggregation, every permission rule has to be representable in `.intent`, because the developer can NOT escape to `gen/`. Real apps always have one weird bit. We chose the **escape-hatch directory** approach over union-of-everything: a `/custom/` sibling to `/gen/` will hold hand-written code preserved across regenerations, intent declares hook points, custom files supply implementations. Pure MDE has been tried for thirty years and the escape hatch always wins. The `/custom/` folder is NOT yet wired (out of scope for this skeleton) but every generator must be written assuming it exists - never emit into `gen/` something that should have been overridable.

2. **LLM determinism - edit shape, not file shape.** "Add a `country` field to `Customer`" must produce a one-line diff to `app.intent`, not a re-emitted file with entities reordered. Claude's job is **proposing a patch** to the intent (structured operations / unified diff), not regenerating it. The UI should show patch + Mermaid preview + accept/reject before applying. The structured-edit panel in the IDE is the power-user fallback when Claude misunderstands. The intent JSON is therefore arranged so diffs are minimal and stable: entities/processes/forms/reports/permissions are arrays (preserved order), nested fields use object literals, and the parser does not normalize field order. Do not introduce auto-sorting or reformatting on save.

3. **Intent is structured, not free text.** The LLM converts NL → structured YAML; transforms from intent to EDM/BPMN/form are pure deterministic functions; Mermaid renders from the same model. Three distinct stages. The LLM is replaceable / optional - the intent format must be authorable by a human in a structured editor too.

### Concrete agreements

- **Intent generators target the model layer ONLY.** Output extensions are restricted to `.edm` / `.model` / `.bpmn` / `.form` / `.report` / `.roles` / `.access` / `.dsm` / `.schema` / `.table` / `.view` / `.csvim` / `.csv`. Anything code-shaped (`Entity.ts`, `Controller.ts`, `Repository.ts`, `*.java`, `*.html`, `*.sql`) is the **template engine's** output and must not appear in any intent generator. If you find yourself emitting code, you are at the wrong altitude.
- **YAML, not JSON.** Optimised for human authoring (comments, multi-line strings, no quote noise, friendlier LLM diffs). Parsed via SnakeYAML's `SafeConstructor` (already on the classpath transitively via Spring Boot) then round-tripped through a **plain Gson** instance to land in the typed POJOs. NOT through the platform's `JsonHelper`/`GsonHelper`: those are configured with `excludeFieldsWithoutExposeAnnotation()`, which silently maps every un-annotated POJO field to null - the parse "succeeds" with an empty model and every generator quietly skips (this bug shipped once; the IT only caught it because it asserts file existence). The parser's Gson also sets `ToNumberPolicy.LONG_OR_DOUBLE` so YAML integers in seed rows stay integral (`id: 1` -> CSV `1`, not `1.0`). `JsonHelper` remains fine for the generators' Map-shaped output (maps are not field-reflected).
- **Safe YAML loading is non-negotiable.** `IntentParser` constructs SnakeYAML with `SafeConstructor`, which blocks `!!type` / `!!new` tags. Intents arrive from LLM output and human paste; YAML deserialisation must never become a code-execution surface. Do not swap to `Constructor` for "ergonomics". The one change to it: an unquoted date stays the text the author wrote (#9559) - typed as a `java.util.Date`, Gson turned it into `Nov 2, 2026, 12:00:00 AM` in the server's time zone wherever the intent held one.
- **One `.intent` file per project**, at the project root. There is no plan to support multiple intents per project - the whole model lives in one place so the LLM has the whole picture to diff against. (Re-evaluate if intents grow past ~2000 lines in practice; until then, one file.)
- **In an intent project, model-layer files at the project root are owned by the regeneration pass; `/gen/` stays the template engine's.** Developers must not hand-edit the generated `.edm`/`.bpmn`/`.form`/... - anything hand-edited is overwritten, and files no longer backed by the intent are scrubbed on the next regeneration (so adding `app.intent` to a classic project hands ownership of its root-level model files to the intent engine - migrate them into the intent first). `gen/` keeps its existing platform meaning: the model-to-code templates' output folder, wiped by them on every regeneration. **Two artifacts are the deliberate exception - written ONCE and developer-owned afterwards: the `.print` document template and the `<name>.test` app-test manifest.** Both are scaffolds a human is expected to adapt: `writeModelFileIfAbsent` / `keepExistingModelFile` create them only when absent and claim them either way, so the scrub (which owns both extensions) keeps them. For the `.test` this is load-bearing rather than a convenience - a behavioural test re-derived from the intent by the same toolchain that generates the code inherits the generator's blind spots and passes precisely when the generator is consistently wrong, so it is worth something only when a human can state independently what the module must do (#6755). If a refresh is ever wanted it must be an explicit action, never the default of every Generate.
- **The `.test` manifest states what the generated app REFUSES, not only what it offers (#7663 / #7664 / #7667).** `AppTestIntentGenerator` described a relation as "pick any row of the target" and a list as "a header per non-`major: false` field", so the generic flows of the app-test SDK built samples the app then rejected: a picker narrowed by `pickable:` never offered the first target row (the record never saved), a list curated with `list:` was asserted to render a column it deliberately hides (and only on the first instance that held a row, since an empty list passes), and a child guarded by a `forbidWhen` over its parent's status had its REST create answered 400 by a rule nothing in the manifest mentioned. Three keys close it, each carrying the manifest's own vocabulary rather than a second one: a relation's **`pickable`** (`{when: [{by, op, value}], hide}`, from `PickableSupport.parse` - the same terms the generated picker evaluates), a relation's **`forbiddenTarget`** (the entity's own `forbidWhen` terms that reach one hop through THAT relation, with the check's message - the REST half, which never sees a picker), and the entity's **`list`** (the `.model`'s `listOrder`, in order). All three are emitted only when authored, so an uncurated module's manifest is byte-identical. Covered by `AppTestIntentGeneratorTest`.
- **Existing projects without an intent stay "classic"** (hand-edit EDM/BPMN/form as before). An "intent project" is detected by the presence of `app.intent` at project root. A future `reverse-engineer intent` command can scan EDM/BPMN/form and propose an intent file to migrate; out of scope for now.
- **Mermaid renders the intent for visualisation**, read-only. We do NOT build a Mermaid round-trip editor (it is a poor authoring surface). Editing is via the LLM prompt + structured panel; the existing modelers are NOT re-used for intent projects (they would let developers edit gen/ in disguise).
- **Run-once-fix-it via Claude.** When something can't be expressed, the answer is to extend `.intent` (add a field to the schema, add a generator that consumes it), not to leak into gen/.

### Wrong turns we already made

These mistakes have been made and reverted. They are documented here so they are not made again.

1. **EntityIntentGenerator that wrote `gen/<Entity>Entity.ts` directly.** This was at the wrong altitude - it tried to emit the `@Entity()` / `@Table()` / `@Column()` decorator-driven TS file that the platform's `EntitySynchronizer` (extension `Entity.ts`) consumes. That artefact is itself the output of "Generate from EDM" in the IDE; intent should emit the `.edm` instead and let the existing pipeline produce the TS. The generator was committed once (commit `9570405aa9`) and later deleted - do not bring it back. The replacement is [`EdmIntentGenerator`](src/main/java/org/eclipse/dirigible/components/intent/generator/edm/EdmIntentGenerator.java) at `@Order(200)`.
2. **PermissionIntentGenerator that wrote `.access` constraints with URLs targeting the (also-wrong) generated `Controller.ts` paths.** Same mistake one altitude up: the access URLs were `/services/ts/<project>/gen/<Entity>Controller.ts/*`, which assumed the missing TS controllers existed. The right output for permissions is the same `.roles` + `.access` artefacts but with paths reflecting whatever the EDM template emits, OR (preferred) lean on the `.edm` entity's own `generateDefaultRoles="true"` flag and let the template produce roles + access in lockstep with the generated UI. Not yet implemented; see the follow-up list.
3. **Generators that wrote `IRepository` paths without the `/registry/public` prefix.** Synchronizer artefact locations are *registry-relative* (`/orders/app.intent` - see `SynchronizationWalker.walk`, which strips the registry folder), but `IRepository` paths are *repository-absolute*. The first regeneration implementation derived the project root straight from the location and wrote `gen/` output to `/orders/gen/...` - i.e. **outside** the registry, where no IT assertion, no Registry view, and crucially no downstream synchronizer would ever see it. The whole two-stage pipeline was dead and the IT could not pass (it was committed red). `IntentRegenerationService.resolveProjectRoot` now prepends `IRepositoryStructure.PATH_REGISTRY_PUBLIC`; the same convention is visible in `SynchronizationProcessor`'s cleanup pass and `CsvimProcessor.getCsvResource`. When in doubt: locations are registry-relative, repository paths are not.

4. **An IntentSynchronizer + JPA artefact for the intent itself.** The first incarnation treated the intent as a runtime artifact: a `BaseSynchronizer` parsed published `.intent` files into a `DIRIGIBLE_INTENTS` table and regenerated the models **in the registry** during reconciliation. Two unfixable consequences: generation happened only after publish (invisible in the Projects view, unusable by the modelers and by "Generate from EDM", which all work on the workspace), and the UI could only be a registry-reading perspective instead of an editor. The platform's own line is: **authoring artifacts (`.edm`, `.form`, `.report`, `.intent`) get editors + an explicit Generate in the workspace; only runtime artifacts get synchronizers** - note the `.edm` has no synchronizer either. The synchronizer, the JPA artefact, and the Mermaid perspective were all removed in favour of `editor-intent` + the parse/generate endpoints. Do not reintroduce them; this separation is hard-won low-code-platform experience.

The general rule the first two violated: **intent generators must never reference paths or routes that belong to the template engine's output**, because the intent layer should be agnostic about which template is selected.

## Rules for every change here

**The emission + runtime testing contract (every DSL keyword).** A DSL feature's test must
assert the OUTERMOST observable layer, never only the parsed model: the pipeline degrades
silently (Velocity skips undefined variables; an unknown seed-row key is dropped and a NOT NULL
FK then makes CSVIM skip every row; a stale registry template generates feature-less code) -
with every step returning success. `IntentEmissionCoverageIT` is the enforcement: one
self-contained fixture intent exercising the enforcement-bearing keywords (`immutableWhen`/`immutable`,
`checks`, `hierarchy`/`leafOnly`, `multilingual`, relation-carrying seed rows, `aggregate`, the notify
block's `attach: print`),
asserting first the generated TOKENS (requireMutable, the authored check messages, `_LANG` +
Translator, the seed CSV's FK column, the print-feeder-backed mail attachment) and then the PUBLISHED
app's behavior over REST (409 on
writes/deletes of an immutable-status record, 4xx on check violations, the Accept-Language
overlay, the imported seed ROW COUNT, a notify-carrying transition still 200 when the mail cannot be
delivered). **When adding a DSL keyword whose promise lives in
generated code, extend this fixture + both assertion layers in the same PR** - a test that stops
at the `.model` attributes proves parsing, not the promise (that is exactly how a template-side
regression ships green).

**Generated code logs through the SDK logger, never `System.out` / `System.err`.** Every template
under `template-application-*` that needs to report something emits
`private static final Logger LOG = Logging.getLogger("gen.events.<module>.<Class>")` from
`org.eclipse.dirigible.sdk.log` and calls it with SLF4J-style `{}` placeholders, passing the
throwable last on failures. A print bypasses levels, appenders and the Logs view, and - worse -
a generated class is read as the house style by every application developer, so it teaches the
anti-pattern downstream. The same applies to the `custom/` stubs `ServiceTaskHandlerGenerator`
scaffolds. This leaked once (the #6356 send templates shipped `System.err.println` in review); the
platform-wide rule and the single documented exception live in the root `CLAUDE.md`.

**Platform-side log lines scrub every authored value through `LoggedValue.of(...)`.** Almost every
string a generator or the parser logs is developer-authored - an entity, report or process name, a
file path, the workspace/project/path segments of the request - and since `POST /validate` all of it
can also arrive straight in a request body, so CodeQL rightly treats each such log argument as a
remote-taint sink (`java/log-injection`, issue #7003). The one shared helper
(`org.eclipse.dirigible.components.intent.LoggedValue`) collapses line breaks (`\R`) and nothing
else; route every model- or request-derived log argument through it, including a pre-built warning
string that is logged whole, and never reintroduce a per-class `sanitizeForLog` copy - the previous
private copies used a character class CodeQL does not recognise as a sanitizer, so they silenced
nothing. Counters, constants and the trailing throwable stay unwrapped. Two more scanner findings
worth knowing before you name things here: a method whose name contains `auth` (`authoredId`,
`authored()`) is read as an authentication step and every tainted condition around it becomes a
`java/user-controlled-bypass` alert, and a variable called `token` is read as a credential
(`java/sensitive-log`) - the renames to `parseSeedId`, `ResolvedDimension.declared` and
`threshold` are why those alerts are gone, not suppressions.

**Documentation sync (normative).** A DSL change is not done until its human documentation lands,
in the same effort — never offered as an optional follow-up. **Three** repositories, because the
specification and its website split in mid-2026:

1. **`IntentFile/intent-specification`** — THE normative spec, **proposal-first** since
   2026-08-17: a new construct, a changed meaning or a behaviour the generator now decides is a new
   `proposals/NNNN-<slug>.md` (next free number — check for a duplicate, the folder has had them)
   carrying the `Specification text`, its `Anchor` and the `DSL index` row, on a branch
   `proposal/NNNN-<slug>`, PR body `Closes #<issue>` for an issue of the spec repository, and `Refs
   https://github.com/eclipse-dirigible/dirigible/issues/NNNN` (never `Closes`/`Fixes`) for the platform
   issue - a cross-repository `Closes` shuts the platform issue when the proposal merges, before the
   platform PR does (#8775). **Never edit `versions/`** — a release folds the
   accepted proposals into the next version document. A `[proposal]` *issue* there is a bookmark,
   not the deliverable: in October 2026 seven issues (#131-#137) sat as "done" for two weeks, and
   six site pages shipped with no proposal at all, until an audit filed #138-#166 for a month of
   changes. Mark rules a conforming file/generator must follow as **Normative**.
2. **`IntentFile/intentfile.github.io`** — the rendered site (`intentfile.org`). Mirror the change
   into `docs/spec/<chapter>.md` + `docs/reference.md`. The site's chapters sit one heading level
   shallower than the spec's and use `::: info Normative` containers instead of blockquotes.
3. **`dirigible-io/dirigible-io.github.io`** — the platform-branded docs under `/help/intent/`
   (chiefly `dsl-reference.md`).

Author two wordings — neutral for both IntentFile repos (NO vendor/platform names, and never a
`CLAUDE.md` / `MEMORY.md` or any AI/meta file there), branded for `dirigible.io`. Open a PR to each.
**Merge the `dirigible.io` PR; leave both IntentFile PRs OPEN** for the maintainer to review/merge.
This module (`engine-intent`) is the spec's reference implementation, so the PR bodies should link
the platform PR that proves the construct out — and the platform PR body names its three doc PRs.
**A change is a DSL change by what it touches, not by how its issue is titled:** a fix that adds or
changes a key read by `IntentParser` / an `*Intent` class, that changes a refusal or a default the
generated application makes, or that edits `intent-dsl-features.md` or the assistant guide, carries
the three doc PRs even when it came in as a bug. The `.claude/docs/take-this-workflow.md` chain has
this as its own step.

Both sites are VitePress: symlink the sibling checkout's `node_modules` into your worktree and run
`npm run docs:build` — then **grep the built HTML for your new anchors** rather than trusting the
heading, because VitePress collapses an em dash to ONE hyphen (`#stage-what-a-status-means…`) while
GitHub's markdown keeps TWO (`#stage--what-a-status-means…`), so the same heading needs a different
link in each repo.

`IntentEditorLoadsIT` **clones [`dirigiblelabs/sample-intent-model`](https://github.com/dirigiblelabs/sample-intent-model)** (the library intent sample - same clone-a-real-repo pattern as the `SampleProjectsIT` subclasses; it replaced the old local `IntentEditorIT` fixture so the published sample stays the single source of truth), opens its `app.intent`, then asserts the mxGraph diagram renders (`.intent-diagram svg` is visible) **and** that the parsed `Book` entity's label appears inside `.intent-diagram` - so it fails on an empty or broken diagram, unlike the old "any `<svg>` exists" check that a Mermaid error bomb satisfied. It does not separately exercise a theme switch because the fixed-colour palette renders identically in both themes. Editing the sample's entities/process means the sample repo must change too (the IT clones its HEAD). `IntentEngineIT` stays self-contained (inline YAML) for fast, network-free coverage.

### General build/serve gotcha (applies to all UI modules)

Web resources under `components/ui/*` and `components/.../resources` are bundled into the `build/application` fat jar. After editing them: `mvn -P quick-build install -pl <module>` then `mvn -P quick-build package -pl build/application`, and restart the running jar. A locally running instance does NOT hot-reload changed module resources. Integration tests repackage `tests-integrations` and are unaffected - so a passing IT never proves the user's running jar is current.

The generators themselves, and the permission gates they emit: [`docs/generators.md`](docs/generators.md).

## Wiring

- **No artefact type, no synchronizer, and no table for the intent DOCUMENT.** The `.intent` file in the workspace is its single source of truth; nothing about the model, the generation or the scrub reads or writes the database. The one thing this module does persist is the **conversation** that produced the document — see "Conversation store" below. Keep the line sharp: the document is a file, the dialogue about it is a record.
- **Content type `application/yaml+intent`** mapped from the `intent` extension in `ContentTypeHelper` (`modules/commons/commons-helpers`) - this is what routes a double-click to the Intent Editor.
- **Module registered in:** `components/pom.xml` (both `engine/engine-intent` and `ui/editor-intent`), `components/group/group-engines/pom.xml` (engine), `components/group/group-ide/pom.xml` (editor).

## Services flow

1. `POST /services/ide/intent/parse` (body: raw YAML) - `IntentParser.parse` → `IntentModel` JSON, or `422 {"issues": [...]}` with every structural problem at once. The editor calls this on a debounce to refresh the diagram and the validation strip; nothing is persisted.
2. `POST /services/ide/intent/generate?workspace=&project=&path=` - resolves the current user's workspace project via `WorkspaceService` (so it is inherently user-scoped), reads the intent file, runs every registered `IntentTargetGenerator` (failures per generator are logged and isolated), then scrubs stale intent-owned files. Returns `{"written": [...], "scrubbed": [...]}`.
3. **Stale-output scrub.** Model-layer files at the project root that the pass did not re-emit are deleted. The extension filter keeps the scrub away from the `.intent` file itself, code files, and subfolders (`gen/`, `custom/` - only direct child resources are considered). Removing a process / form / seed from the intent removes its model file on the next Generate.
4. **A refused pass writes NOTHING (#7227).** An `IntentValidationException` out of any generator is the developer's authoring error, so it is rethrown to the caller as a 422 - and before it leaves, `IntentGenerationContext.rollbackWrittenFiles()` undoes every change this pass made at the project root (a file it created is removed, one it overwrote gets its previous content back; the scaffolded `.settings` included, since that too goes through `writeModelFile`). The generators run in `@Order`, so without that a check placed in a late generator left the earlier ones' output in the workspace, past the scrub, which the loop never reaches: the reported case is the cross-model `relation.field` refusal at `@Order(350)` whose whole justification is that skipping the resolver would leave a `.bpmn` with a `Resolve<...>` service task nothing generated a handler for - which is exactly what the 422 itself left behind, `BpmnIntentGenerator` (300) emitting that task from the lookup-free convention regardless. Refusing at generation must cost the developer no more than refusing at parse. A restore that itself fails is logged and the rest still run - the caller is on its way to reporting the authoring error, and one unrestorable file must not hide it. The write journal records only what actually CHANGED (a byte-identical write has nothing to undo), so a rollback is as diff-stable as the pass it undoes. Note what is deliberately NOT rolled back: the model-to-code recipes, which run after the generators and report their own per-entry outcome - by then the model files are on disk and a partial result is the caller's to see.
5. **Generation is idempotent and diff-stable** - identical input produces byte-identical output, and byte-identical content is not rewritten.
6. **Consumed-attributes audit (#6543).** After the model-to-code recipes run, every `.model` this pass wrote is audited against the template that just consumed it: `ModelGenerationService.auditConsumedAttributes(...)` → `ConsumedAttributesAudit`. An attribute the model *sets* (a null, blank, `false` or zero value asks for nothing and is skipped) is **claimed** when its name appears as a token in one of the sources the template descriptor lists, or when it is in one of the two declared sets — `PIPELINE_CLAIMED` (read by the Java stages in `...ide.template.service.model`, which derive something else from it, so no template ever names it) or `EDITOR_OWNED` (the entity editor's own authoring attributes, which generation is not expected to read). Anything else is reported as an **advisory**, one line per attribute name (first occurrence + count). This closes the silent-degradation class: an authored attribute nobody reads ships with every step green — the intent parses, the `.model` carries it, generation succeeds, and the promised behaviour is simply absent. The template half is scanned per generation, against the template **actually published in this registry**, which is what makes a *stale* template visible; producer/consumer drift in the attribute name (`numberStampOn` emitted, `numberStampOnCreate` read — the first thing this audit found, now fixed in `EdmIntentGenerator`) is the other shape. It is an advisory and not an issue because the fix is almost always in the template or the generator, so the assistant's repair loop must not spend a round rewriting the document over it. The template sources being unreadable reports **nothing** — a template nobody can load is not evidence that anything is unconsumed — and only `.model` entries are audited (glue / form / report model files have an entirely different shape).

## Intent YAML shape (v1 draft)

The shape the model POJOs serialize to / deserialize from. Keep field names stable - this is the schema the LLM is prompted against. Every collection defaults to empty so partial intents (e.g. entities only) parse cleanly. Field names are camelCase to match the POJOs after the SnakeYAML → Map → Gson → POJO round-trip (Gson does not do snake_case-to-camelCase rewriting by default).

```yaml
name: orders
description: Order management with approval workflow
version: 1

entities:
  - name: Customer
    description: Buyer account
    fields:
      - { name: id,      type: integer, primaryKey: true, generated: true }
      - { name: name,    type: string,  required: true, length: 200 }
      - { name: country, type: string,  length: 2 }
    relations:
      - { name: orders, kind: oneToMany, to: Order }

processes:
  - name: OrderApproval
    trigger: { onCreate: Order }
    steps:
      - name: managerReview
        kind: userTask
        args: { assignee: manager, form: ApproveOrder }
      - name: bigOrder
        kind: decision
        args: { if: "amount > 10000", then: cfoReview, else: end }
      - name: cfoReview
        kind: userTask
        args: { assignee: cfo, form: ApproveOrder }

forms:
  - name: ApproveOrder
    forEntity: Order
    fields: [items, total]
    actions: [approve, reject]

reports:
  - name: OrdersByCountry
    source: Order
    dimensions: [customer.country]
    measures: ["count(*)", "sum(total)"]

permissions:
  - { role: Sales,   can: [Customer:read, Customer:write, Order:create] }
  - { role: Manager, can: [Order:approve] }

seeds:
  - name: countries
    entity: Country
    rows:
      - { id: 1, name: Afghanistan, code2: AF, code3: AFG, numeric: "004" }
      - { id: 2, name: Albania,     code2: AL, code3: ALB, numeric: "008" }
```

Logical field types (`FieldIntent.type`) are: `string`, `text`, `integer`, `int`, `long`, `decimal`, `double`, `boolean`, `date`, `timestamp`, `uuid`, `month`, `week`. Generators map them to JDBC + EDM types. `month` (`YYYY-MM`) and `week` (`YYYY-Www`) are stored as VARCHAR strings and get the `MONTH`/`WEEK` widget types (the Harmonia month/week pickers, `x-h-month-picker`/`x-h-week-picker`); their widget is chosen from the logical type, not the JDBC dataType, since both are VARCHAR. **Primary keys must be an integer type (`integer`/`int`/`long`)** - the Dirigible model convention is integer auto-increment identifiers, and a non-integer auto-increment column is invalid SQL (a `uuid`/`VARCHAR` PK produced `AUTO_INCREMENT` on a `VARCHAR(36)` column, which H2 rejects); the parser enforces this and the EDM generator only emits `dataAutoIncrement` for integer columns. `uuid` remains valid for non-PK fields (maps to `VARCHAR(36)`). Relation kinds: `oneToMany`, `manyToOne`, `oneToOne`, `manyToMany`. Step kinds: `userTask`, `serviceTask`, `decision`, `script`, `wait`, `end`.

The semantics of each key are in the construct files. Start from the index: [`.claude/docs/intent-dsl-features.md`](../../../.claude/docs/intent-dsl-features.md).

### YAML authoring rules

- **Comments are allowed and encouraged.** Lines starting with `#` survive a SnakeYAML load → JSON round-trip only as dropped content, so they are NOT preserved across regeneration of the intent itself - but since the intent is the only authored artefact and no tool ever rewrites it, comments authored by a developer stay put. The LLM patch path must respect the surrounding comments.
- **No anchors / aliases (`&foo` / `*foo`)** at v1. They cut copy-paste corners for the author but make the file far harder for the LLM to diff. If duplication becomes painful, introduce a top-level `defaults:` block rather than YAML's structural aliasing.
- **No multi-document YAML (`---`).** One intent file, one YAML document.
- **Tags forbidden.** Already enforced by `SafeConstructor`; mentioned here so a future reader does not "fix" it.

## Things to not do

- **Don't emit code-shaped files from any intent generator.** No `*.ts`, `*.java`, `*.html`, `*.sql`, `*.css`. Output extensions are restricted to the model layer (`.edm` / `.model` / `.bpmn` / `.form` / `.report` / `.roles` / `.access` / `.dsm` / `.schema` / `.table` / `.view` / `.csvim` / `.csv`). The existing template engine produces code; the intent layer produces models.
- **Don't make the intent DOCUMENT multi-tenant.** Authoring a `.intent` is single-tenant work on a workspace file, and the generated artefacts handle their own tenancy. The stored **conversation** is the deliberate exception - it is business data in a shared system table, so it is tenant-scoped on every read and write ("Conversation store" below). Do not generalise that into tenant-awareness for the parser or the generators.
- **Don't let intent rewrite or sort itself.** Diff stability matters - the LLM has to produce minimal patches, which only works if the on-disk shape is stable. No auto-formatting, no field reordering.
- **Write only via `IntentGenerationContext.writeModelFile` (project root).** The post-pass scrub deletes model files that were not re-emitted through `writeModelFile` - a generator that writes through `IRepository` directly would see its output deleted right after producing it. Never write into `gen/`: the model-to-code templates wipe that folder wholesale on every regeneration.
- **Don't reference template-engine output paths *speculatively*.** The first incarnation's `.access` named `gen/<Entity>Controller.ts` paths - controllers that did not exist, from a template nobody had run. Where a generator does name a published path (the `.access` constraints, the transition / generates endpoints, the AppTest manifest's `restBase`) it must derive it the way the template does, from the shared naming helpers (`IntentNaming.javaModule` / `javaIdentifier` mirror `NamingHelper.sanitizeJavaIdentifier`), and the gate itself belongs on the EDM entity (`roleRead` / `roleWrite`) so the controller enforces it wherever it is published.
- **Don't add a Mermaid round-trip authoring editor.** Mermaid is read-only visualisation (it lives in the right pane of the Intent Editor). Authoring is the YAML text pane + prompt + structured panel.
- **Diagram editors render only from their layout blocks - always emit them.** The EDM editor decodes `mxGraphModel`, the BPMN modeler decodes `bpmndi:BPMNDiagram`; both open to an empty canvas if the block is missing (this shipped once - the generators wrongly assumed the editors auto-lay-out on open). Any generator whose target opens in a visual modeler must emit a deterministic layout, not just the logical model.
- **Don't reuse the existing modelers for intent projects.** That would re-expose `gen/` as an authoring surface and undo the whole point.
- **Don't read env vars or system properties directly** - go through `DirigibleConfig` per the platform-wide rule.
