# engine-intent: module layout

Part of the [`engine-intent` guide](../CLAUDE.md).

## Module layout

```
components/engine/engine-intent/                   # backend: parser + generators + REST services
├── pom.xml                                # depends on core-base, core-database, core-repository, ide-workspace, engine-java
├── about.html
├── CLAUDE.md                              # this file
└── src/main/java/org/eclipse/dirigible/components/intent/
    ├── model/                             # POJOs for the intent document (plain-Gson-mapped after YAML → Map → JSON round-trip)
    │   ├── IntentModel.java               # root: name / entities / processes / forms / reports / permissions / seeds
    │   ├── EntityIntent.java / FieldIntent.java / RelationIntent.java
    │   ├── ProcessIntent.java / StepIntent.java
    │   └── FormIntent.java / ReportIntent.java / PermissionIntent.java / SeedIntent.java
    ├── parser/
    │   ├── IntentParser.java              # YAML → Map (SnakeYAML SafeConstructor) → JSON → IntentModel (plain Gson) + structural validation
    │   └── IntentValidationException.java # collects every structural issue in one shot
    ├── generator/
    │   ├── IntentTargetGenerator.java     # SPI - one per slice (entities, processes, forms, ...)
    │   ├── IntentGenerationContext.java   # parsed model + target project paths; the only write surface (writeModelFile / writeModelFileIfAbsent / keepExistingModelFile)
    │   ├── IntentNaming.java              # shared naming: baseName, upperSnake, tableName (<INTENT>_<ENTITY>)
    │   ├── IntentGenerationService.java   # runs the SPI beans in @Order, scrubs stale output, returns written/scrubbed
    │   ├── edm/EdmIntentGenerator.java                # @Order(200); <intent>.edm (XML) + <intent>.model (JSON)
    │   ├── bpmn/BpmnIntentGenerator.java              # @Order(300); <process>.bpmn per process
    │   ├── form/FormIntentGenerator.java              # @Order(400); <form>.form per form
    │   ├── report/ReportIntentGenerator.java          # @Order(500); <report>.report per report
    │   ├── permission/PermissionIntentGenerator.java  # @Order(600); <intent>.roles
    │   └── csvim/CsvimIntentGenerator.java            # @Order(700); <seed>.csvim + <seed>.csv per seed
    ├── ai/                                # shared AI layer - one bridge, one loop, for every assistant surface
    │   ├── ModelClient.java               # the ONLY Anthropic bridge: config keys, timeouts, tool parsing, 412/502 errors
    │   ├── ProposalRepairLoop.java        # the bounded validate-and-repair skeleton (MAX_REPAIR_ROUNDS = 4)
    │   ├── TextPatch.java                 # applies a model's anchored edits as text splices, all-or-nothing (#6958)
    │   ├── AssistantGuide.java            # fail-fast classpath load of a system prompt
    │   └── ChatTurn.java / Assistant*Exception   # the transcript DTO both endpoints accept + the two errors
    ├── agent/                             # the Intent Editor's YAML assistant
    │   ├── IntentAgentService.java        # propose_intent tool; validates a proposal with the real IntentParser
    │   ├── IntentAgentEndpoint.java       # POST /services/ide/intent/agent → {reply, proposedYaml}
    │   └── AgentRequest / AgentReply / AgentStatus   # package-private DTO records
    ├── assist/                            # the Workbench's Java assistant (#6724)
    │   ├── JavaAssistService.java         # propose_java tool; validates by really compiling with the project's sources
    │   ├── JavaAssistEndpoint.java        # POST /services/ide/intent/assist → {reply, proposedSource, diagnostics}
    │   ├── WorkspaceJavaSources.java      # walks the workspace project for its .java files and its .intent
    │   └── AssistRequest / AssistReply / AssistContext / ProjectSource / AssistDiagnostic
    ├── conversation/                      # the persisted dialogue behind both surfaces (tenant-aware, append-only)
    │   ├── IntentConversation.java / IntentConversationMessage.java        # JPA entities (+ Liquibase changesets)
    │   ├── ConversationSurface.java / ConversationRole.java                # the two closed vocabularies
    │   ├── ConversationTranscript.java    # stored roles -> the alternating history the model API accepts
    │   ├── IntentConversation*Repository.java                              # Spring Data JPA
    │   ├── IntentConversationService.java # the ONLY place tenant scoping lives; append + find
    │   └── IntentConversationEndpoint.java # GET /conversations + POST /conversations/messages
    └── endpoint/IntentEndpoint.java       # POST /services/ide/intent/parse + /generate (workspace-targeted)
```

The editor lives in one sibling UI module:

- `components/ui/editor-intent` - registered for content type `application/yaml+intent` (the `intent` extension is mapped in `ContentTypeHelper`) via the `platform-editors` extension point, like every other specialized editor. Split layout: an embedded Monaco editor (YAML highlighting, theme-synced to the IDE via `ThemingHub`, loaded from the `/webjars/monaco-editor/...` webjar that `editor-monaco` already ships) left (Save, ctrl+s, dirty tracking via `LayoutHub`; `$scope.text` stays the single source the parse/save/diagram code reads, kept in sync from Monaco's change event), live diagram right (an mxGraph ER-style diagram for the entities + one top-down mxGraph flowchart per process + forms/reports/roles/seeds summaries), validation issues as an inline strip fed by `POST /parse` on a 600ms debounce. A togglable third pane (toolbar discussion icon) is the **AI assistant** - see the "AI assistant" section; it proposes a complete `app.intent` rendered as a Monaco diff that Accept merges into the buffer. The Generate button calls `POST /generate` and refreshes the project tree via the `projects.tree.refresh` dialog-hub topic (the same mechanism the form-builder uses). The diagram uses **mxGraph 4.2.2** (the same engine the EDM / schema / mapping modelers use), depended on as `dirigible-components-resources-mxgraph` and loaded from `/services/web/resources/mxgraph/4.2.2/src/js/mxClient.js` with `mxBasePath` set in the editor HTML.
