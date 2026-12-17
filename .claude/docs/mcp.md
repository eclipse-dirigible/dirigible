## Model Context Protocol endpoint (`engine-mcp`)

An AI assistant reads an application's data on a person's behalf at `POST /services/mcp/<project>`
(#9348, the first issue of epic #9347), or the data of every application of the tenant through one
connection at `POST /services/mcp` (#9397). The tools are the applications' own controller
operations; nothing is generated and there is no per-application integration code.

- Module: `components/engine/engine-mcp`, package `org.eclipse.dirigible.components.engine.mcp`,
  registered in `group-engines`, so it is in every edition. It depends on `engine-java`,
  `engine-security` and `api-modules-java`, and on no script engine. Everything is package-private
  but `McpEndpoint`: the release profile's javadoc fails a module with no public class ("No public or
  protected classes found to document"), which only the release check shows.
- **The protocol is implemented here, not taken from an SDK.** The surface is three methods over one
  POST, and the MCP Java SDK would bring Reactor, a second JSON stack and an IP review into every
  edition. The SDK is a test dependency only (`mcp-sdk.version`, `tests-integrations`): `McpEndpointIT`
  drives the endpoint with the reference client, so the two are held to each other.
- **Two eras, no session.** Revision `2026-07-28` is stateless: `server/discover`, `tools/list`,
  `tools/call`, each request naming its revision and client capabilities in `_meta` and repeating the
  revision, the method and the tool name in headers (`MCP-Protocol-Version`, `Mcp-Method`,
  `Mcp-Name`); a disagreement is a 400 with `-32020`, an unknown revision a 400 with `-32022`. A client
  of `2025-06-18` / `2025-11-25` opens with `initialize` and is answered without a session id (the
  revisions allow that), its notifications with 202, `ping` with `{}`. The era is read from the
  message: `initialize`, or a request without the revision in `_meta` and without the modern header, is
  the earlier one. Answers are `application/json`; no stream is opened, GET is 405.
- **Opt-in is `@Tool` on a controller method** (`org.eclipse.dirigible.sdk.mcp.Tool`): the value is
  the description the model chooses by, `name` defaults to `<ClassName>_<methodName>` and is 1 to 64
  characters of letters, digits, `_` and `-` (narrower than the protocol, because assistants are).
  Only a `@Get` without a `@Body` is offered; arguments are the path parameters (required) and the
  query parameters. `ToolDeclarations` is the one rule: `ToolCatalogue` lists by it and
  `ToolClassConsumer` reports by it at publish, so a declaration that is not listed has a WARN and a
  Problems entry saying why.
  A name declared twice in a project is offered by neither declaration.
- **Nothing is registered.** `ToolCatalogue` reads `ControllerRouter.snapshot()` on every request, so
  the tools follow a publish the moment the controllers do and there is no second state to keep in
  step. A project without a tool has no endpoint (404).
- **A tool call is the REST call, made in process** (`ToolCaller`). It builds the operation's path
  from the arguments, asks `ControllerRouter.match` what that path names - it must be the tool's own
  operation, so an argument spelled like a sibling's literal path (`id = "count"`) cannot reach an
  operation that was not opted in - then asks `SecurityFilter.refusal` for the project's access
  constraints on that path, and hands the match to `ControllerInvoker.invoke` with a `ToolRequest`
  (a GET of that path with the arguments as query parameters, every other property the caller's own
  request) and a `ToolResponse` that captures the answer. So `@Roles`, parameter binding, the 400 of a
  value that does not parse and the refusal body are the invoker's, not restated. A status of 300 or
  more is a result with `isError: true` carrying the REST body; an unknown tool is `-32602`. For the
  length of the call the pair is also the thread's current request and response
  (`ThreadContextFacade`), because the SDK's `Request` / `Response` facades answer from there: without
  it an operation reading a parameter through the facade saw the JSON-RPC POST, and one writing
  through it wrote into the tool call's own answer.
- **The group's endpoint, `POST /services/mcp` (#9397), adds no tool of its own.** `McpServer`
  serves both endpoints from one path (`answer(serverName, tools, ...)`): the project's endpoint with
  `ToolCatalogue.of(project)` and the project's name, the group's with `ToolCatalogue.ofGroup()` and
  the request's host, so every rule of this guide - the two eras, the list filtered per caller, a call
  through `ToolCaller` unchanged, the typed schemas and `structuredContent` (#9349) - holds there as
  well, per application.
  - **The group is every published project that offers a tool**, filtered per caller like any list:
    a caller without a role in one application sees none of its tools and keeps the rest. It is not a
    declared set. The registry is shared by every tenant, so the group of a tenant is the
    instance's projects, served on the tenant's host and called in its context; two unrelated suites
    in one instance meet in one list, told apart by name and narrowed by roles and `.access` only.
  - **A tool is named after its project there** (`ToolDeclarations.groupNameOf`):
    `<project>__<name>`, every character of the project's name outside `[A-Za-z0-9_-]` replaced by
    `_`. A name past 64 characters keeps its first 55 and ends with `_` and eight hexadecimal digits
    of the SHA-256 of `<project>__<name>` as written, so it fits the name rule and is the same on
    every instance. A name two tools would carry (`my.shop` and `my_shop` both offering `third`) is
    offered by neither, the rule a project's own duplicate names follow, and `ToolClassConsumer`
    warns at the publish (in the log only: the collision belongs to two projects, no one file). The project's own endpoint keeps the declared names: an assistant
    connected there is unaffected.
  - **The group exists with no tool at all** (an empty list, never 404), so a connection made before
    the first application is published sees it on the next list. A list may be kept for its
    `ttlMs` (60 s); the server sends no `list_changed` notification, since it opens no stream.
  - The address and the naming are what connected assistants remember: change neither.
- **Cross-origin calls are the platform's existing rules**, not the endpoint's: a POST carrying a
  session or basic credentials from another origin is refused by `CrossSiteRequestFilter` (#7644), a
  bearer call from a browser needs its origin in `DIRIGIBLE_CORS_ALLOWED_ORIGINS`. That is the Origin
  check the protocol asks a server to make.
- **`.access` constraints are the security filter's, and a tool call does not pass the filter on the
  operation's address** - which is why `SecurityFilter.refusal(request, path, method)` exists as a
  public method the filter itself calls. Do not reach an operation from another entry point without
  it. `/services/mcp` is not one of the filter's secured prefixes: the endpoint needs a signed-in user
  (the security chain), and each tool is then held to its own address.
- **The list is the caller's.** `tools/list` leaves out a tool whose `@Roles` the caller lacks or whose
  address a constraint refuses (matched with the placeholders as declared), and answers
  `cacheScope: private`. `DEVELOPER` / `ADMINISTRATOR` pass every `@Roles` check, as on REST.
- **The schemas are the OpenAPI document's (#9349)**, on both endpoints alike (the group's lists a
  tool under `<project>__<name>` with the schemas of the project's own). `engine-java`'s
  `controller.schema` package is the one builder: `JsonSchemas.of(Type)` writes JSON Schema 2020-12 from the declared Java type
  (records, client entities, collections, maps, `Optional`, `java.time` in the wire format the invoker
  writes, enums), and `OperationSchemas` reads a route's parameters, body and result through it.
  `JavaControllerOpenApiPublisher` writes the same schema into its OpenAPI 3.0 fragment through
  `openApi30` (a type admitting `null` becomes `nullable: true`), which is the only difference
  between the two documents. Nullability and `required`: a record lists every component as required,
  a bean its `@Id` and `@Column(nullable = false)` members; only a primitive or the `@Id` is non-null,
  because a generated controller writes `null` over a value the caller's role may not read, even in a
  NOT NULL column. `@Documentation` (now also on a parameter) is the description on both sides.
  `outputSchema` is listed when the result is typed: for a `2026-07-28` client any schema (an array
  for a list), for an earlier one only an object-rooted schema, which is all those revisions allow; a
  successful call of such a tool carries the parsed answer as `structuredContent` beside the text. A
  `Map`, `Object`, `JsonNode`, `void` or text result has no schema and no `structuredContent`.
  `ToolClassConsumer` reports such an opted-in operation at publish (WARN, and a Problems entry
  through `JavaClassConsumer.warnings()`, which `JavaLoader` merges into the wiring warnings) - and
  every declaration it does not offer, which used to be log-only. A tool that lists an
  `outputSchema` owes structured content conforming to it (both revisions: "Servers MUST provide
  structured results that conform to this schema"), so a call whose operation answers no value of it
  - `null` (a 204), JSON `null`, a non-object to an earlier-revision client, text that is no JSON - is
  a tool error (`isError: true`) naming that, never a success without `structuredContent`.
- **An intent application declares its tools in the intent (`tools:`, #9351), and they are still
  controller operations.** A `read` / `search` tool is a `@Get` + `@Tool` + `@Roles` method the REST
  template writes into the entity's own generated controller (`/tools/<name>/{id}`, `/tools/<name>`),
  a `report` tool one in the report's controller, an `endpoint` tool a class under `custom/`
  scaffolded once. Each answers a record nested in that controller, so the catalogue lists an
  `outputSchema` and nothing here knows a tool was generated. The construct, its refusals and the
  `tools: false` field key are in [`intent-dsl-features.md`](intent-dsl-features.md); `IntentToolsIT`
  drives the result with the reference client as four users.
- Not here yet, each with its issue: OAuth sign-in for assistants
  (#9350; until then a bearer token or session the deployment already accepts), write tools (#9353),
  administration and audit (#9354). The audience of a token
  and the access switch per tenant have to cover the group's endpoint as well.
- Tests: `McpEndpointTest` (the endpoint over the real router, invoker and access decision),
  `McpGroupEndpointTest` (the group's, two applications offering a tool of the same name),
  `ToolCatalogueTest` (the group's names included), `ToolSchemasTest` and `ToolClassConsumerTest` (the
  schemas and the publish report), `McpStructuredResultTest` (a typed call's `structuredContent`, and
  the tool error for no value, on both endpoints), `McpTypedSchemasIT` (a generated application's
  tool: the OpenAPI response schema and the tool list's `outputSchema` compared, `structuredContent`
  validated, the same schemas and structured answer at the group's endpoint, the Problems entry), and `McpEndpointIT` / `McpGroupEndpointIT` (the MCP Java SDK's client of both eras
  with bearer tokens of the mock identity provider, each call compared with the REST call of the same
  user; the group's also removes and republishes an application under one open connection).
