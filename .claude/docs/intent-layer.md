## Intent layer (`engine-intent` + `editor-intent`)

A single `app.intent` YAML file at a project root is the source of truth, one altitude above the model files. It was developed on PR [#6017](https://github.com/eclipse-dirigible/dirigible/pull/6017).

### What it is

- **The intent is an authoring artifact, not a runtime artifact.** Like the `.edm`, it has an editor and an explicit Generate, and it has no synchronizer.
- **The editor.** Double-clicking any `*.intent` file opens the Intent Editor (`components/ui/editor-intent`): editable YAML on the left, a live read-only diagram on the right, validation inline. The diagram is mxGraph, the engine the EDM, schema and mapping modelers use: an ER diagram plus one flowchart per process, in a fixed brand-colour palette that reads on both themes. It replaced Mermaid, whose light/dark theming bugs could not be fixed. Read the module guide's "Intent Editor diagram = mxGraph" section before touching `editor-intent/js/editor.js`.
- **Generate.** The button runs six generators. They write `.edm`/`.model`, `.bpmn`, `.form`, `.report`, `.roles` and `.csvim`/`.csv` into the developer's workspace project, at the project root, which is the layout of real-world Dirigible application projects. Nothing touches the registry until a normal publish. After it, the synchronizer of each artefact brings the runtime live, as for any project.
- **Services.** `POST /services/ide/intent/parse` and `POST /services/ide/intent/generate`.
- **Test.** `IntentEngineIT` is the HTTP-only end-to-end test: about one minute, no sync cycles.

### The two assistants

Both go through one shared layer, `...intent.ai`: one API key, one HTTP client, one bounded repair loop.

- **The intent agent** (`POST /services/ide/intent/agent`) is the editor's third pane. It proposes the complete updated `app.intent` through the Anthropic API. The key stays on the server, in `DirigibleConfig.INTENT_AI_*`, and is never sent to the browser. The editor shows a Monaco diff, and Accept merges it into the buffer. The agent never writes to disk, never runs Generate and never emits Java.
- **The Java assistant** (`POST /services/ide/intent/assist`, issue [#6724](https://github.com/eclipse-dirigible/dirigible/issues/6724)) continues past the DSL's boundary, in the Workbench. It is the right-region Assistant view (`components/ui/view-assistant`), which tracks the open editor over the layout hub. It helps write the Java the model deliberately does not express, such as a `CalculatedField` action or a `JavaDelegate`. It proposes a complete `custom/*.java`. The proposal is really compiled, batched with the project's other sources as the runtime compiles it, before the developer sees the diff, and it is written on an explicit Accept. The assistant reads the editor's live buffer (`editor.content.request`, answered by `editor-monaco`), not the file on disk. Its conversation persists under the `workbench` surface. It never touches `gen/`.
- **The hand-off between them is explicit.** The intent agent's proposal carries a structured `boundaries` list (issues [#6713](https://github.com/eclipse-dirigible/dirigible/issues/6713) / [#6721](https://github.com/eclipse-dirigible/dirigible/issues/6721)): every requirement the DSL cannot express, why, and which extension point carries it. The Intent Editor and the Builder render it as a bubble of its own. A named `calculatedAction*` gets a generate-once `custom/` stub, so the boundary is a file to open.
- **The conversation is persisted; the intent document is not.** The conversation is the one thing this module keeps in the database: a tenant-aware, append-only pair of system tables keyed by `(tenant, project, surface, path)`. It is read and written through `GET /services/ide/intent/conversations` and `POST .../conversations/messages` (issue [#6668](https://github.com/eclipse-dirigible/dirigible/issues/6668)). Opening an app on any machine restores the same dialogue, and support can reconstruct which proposal produced which change. The intent document still has no table and no synchronizer. The module guide's "Conversation store" section explains the distinction and the `note`-vs-`assistant` role rule.

### Process triggers

`trigger: { onCreate: <Entity> }` is wired end to end:

- The EDM adds a `ProcessId` field, its per-process `ProcessIds` stamps sibling, and a `triggers` collection in the `.model`.
- The `template-application-events-java` template generates `gen/events/<module>/<Process>Trigger.java`, a listener that starts the process on create. The package is module-scoped (`gen.events.<module>`), and generated beans and entities carry module-qualified names, so two modules that author same-named reactions do not collide.
- The generated entity views consume the persisted `ProcessId`. The `processTasks` store of the shared Harmonia runtime (`components/resources/application-core/.../application-core/shell/js/stores/processTasks.js`) shows the record's actionable BPM user tasks inline, by `entity.ProcessId === task.processInstanceId`. It is wired into every generated view behind a `hasProcess` flag. The task form completes through the permission-checked `/services/inbox/tasks/{id}` and closes itself (#6074).

### The platform line this enshrines

Authoring artifacts (`.edm`, `.model`, `.form`, `.report`, `.intent`) get workspace editors and an explicit Generate. Only runtime artifacts (`.roles`, `.bpmn`, `.csvim`, `.table`, jobs, listeners, …) get synchronizers.

A synchronizer on an authoring artifact generates into the registry, where no modeler, Projects view or template can use it. That mistake was made once and reverted. The inventory of synchronizers (grep `extends BaseSynchronizer`) contains no authoring format, on purpose.

### Read before changing

- **Anything under the module:** [`components/engine/engine-intent/CLAUDE.md`](../../components/engine/engine-intent/CLAUDE.md). It covers the editor-first architecture and the altitude contract (model files only, never code); the `writeModelFile`-only write surface with the stale-output scrub; the YAML shape; and the wrong turns already made: the wrong altitude, template-output paths, registry-relative against repository-absolute paths, the `JsonHelper` Gson pitfall, and the synchronizer-based first incarnation, which must not be reintroduced. Its follow-up list holds what is still open, such as chaining model-to-code through `.gen` descriptors and the `/custom/` escape hatch.
- **A DSL construct:** [`intent-dsl-features.md`](intent-dsl-features.md), the index of the construct files (multi-model, numbering, `resolves:`, `lifecycle:`, checks, schedules, notify, postings, permissions, cascade delete, ...). It is deliberately not imported into every session. A new construct goes into its family's file there.
- **Schema semantics worth knowing before any model change:** integer-only primary keys; `composition: true` on a to-one makes a DEPENDENT master-detail, while `required` alone is only a NOT NULL FK; PascalCase property names with UPPER_SNAKE columns; a decision's `then` / `else`; intent-prefixed table names through `IntentNaming`.
