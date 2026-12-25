## Model Context Protocol endpoint (`engine-mcp`)

**Contents**

- Tools that change data: proposals a person confirms (`proposal` package, #9353)
- OAuth sign-in for assistants (`authorization` package, #9350)
- Administration and audit of assistant access (`administration` package, #9354)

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
  A `@Get` without a `@Body` reads; its arguments are the path parameters (required) and the query
  parameters. A `@Post` or a `@Put` **proposes** (#9353, "Tools that change data" below) and is never
  run by a tool call; a `@Delete`, and any other verb, is never a tool. `ToolDeclarations` is the
  one rule: `ToolCatalogue` lists by it and `ToolClassConsumer` reports by it at publish, so a
  declaration that is not listed has a WARN and a Problems entry saying why.
  A name declared twice in a project is offered by neither declaration.
- **Every tool is listed with a title for the person (#9838)**, both as the tool's `title` and as
  `annotations.title`, where older clients look for it; assistants' public directories refuse a tool
  without one. `ToolDeclarations.titleOf` is the rule: `@Tool(title = ...)`, else the name as words
  (`find_customers` is "Find customers", `readHTTPLogs` is "Read HTTP logs"). At the group's endpoint
  the title always ends with the project in parentheses, so it does not change when another application
  offers a tool of the same title.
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
- **An `aggregate` tool (#9352) is one more such operation** - counts, sums and averages of an
  entity's records grouped by what the call chooses among the declared dimensions, computed in the
  database through `JavaRepository.groups(GroupedQuery)`. Nothing here knows about it either: its
  `groupBy` / `thenBy` / `period` / `measure` arguments are enums nested in the controller (listed as
  `enum` in the `inputSchema`), `from` / `to` are `LocalDate` query parameters (`TypeCoercer` reads
  the ISO form, `JsonSchemas.ofParameter` describes it), and the answer is a record. Two settings
  bound what any aggregate answers: `DIRIGIBLE_MCP_AGGREGATE_MIN_GROUP_SIZE` (5; a group of fewer
  records is not answered, a tool's `minGroup:` overrides it) and `DIRIGIBLE_MCP_AGGREGATE_MAX_GROUPS`
  (500 groups per answer at most). The construct is in
  [`intent-dsl-features.md`](intent-dsl-features.md); `IntentAggregateToolIT` drives it with the
  reference client as four users.
- **A tool that changes data stores a proposal (#9353)** - see "Tools that change data" below.
- Tests: `McpEndpointTest` (the endpoint over the real router, invoker and access decision),
  `McpGroupEndpointTest` (the group's, two applications offering a tool of the same name),
  `ToolCatalogueTest` (the group's names included), `ToolSchemasTest` and `ToolClassConsumerTest` (the
  schemas and the publish report), `McpStructuredResultTest` (a typed call's `structuredContent`, and
  the tool error for no value, on both endpoints), `McpTypedSchemasIT` (a generated application's
  tool: the OpenAPI response schema and the tool list's `outputSchema` compared, `structuredContent`
  validated, the same schemas and structured answer at the group's endpoint, the Problems entry), and `McpEndpointIT` / `McpGroupEndpointIT` (the MCP Java SDK's client of both eras
  with bearer tokens of the mock identity provider, each call compared with the REST call of the same
  user; the group's also removes and republishes an application under one open connection).
- **The sample of the help pages is `sample-intent-assistant`** (`tests-integrations` resources, #9355):
  an intent help desk with the four generated tool kinds, a hand-written `@Tool` class under `custom/`,
  seeds and `tools: false` fields. `IntentAssistantSampleIT` generates and publishes it, turns access on
  through `PUT /services/security/mcp/access` and calls every tool at both addresses. The dirigible.io
  pages `/help/develop/assistant-tools` and `/help/operate/assistants` quote it: a change to the sample's
  tools, role or answers updates them too.

### Tools that change data: proposals a person confirms (`proposal` package, #9353)

Text a model reads may carry somebody else's instructions, so **nothing in a tool call commits**. A
tool over an operation that writes stores a proposal; its person confirms it in the application, and
that confirmation - an ordinary signed-in request - makes the REST call.

- **The verb decides, and there is no flag to get wrong.** `ToolDeclarations.proposes(route)` is
  "not a GET": `@Tool` on a `@Post` / `@Put` proposes, `@Delete` and the rest are refused with a
  Problems entry. A proposing operation takes path parameters and one `@Body`, no `@QueryParam` -
  everything it would write is a field its person reviews. `McpServer` lists it with
  `readOnlyHint: false`, `ToolProposer.NOTICE` in front of its description ("Proposes a change and
  does not make it...") and a fixed `outputSchema` (`proposalId`, `status`, `expiresAt`,
  `reviewUrl`, `message`), and routes its call to `ToolProposer.propose` instead of `ToolCaller.call`.
- **The arguments are the path parameters and the properties of the body's type, and nothing else**
  (`ToolSchemas.inputOf`, `additionalProperties: false`). `ProposalArguments` refuses an argument the
  tool does not declare, a value of the wrong shape and a nested object, so nothing unreviewed rides
  along. A body property whose schema admits `null` is optional (records are "required + nullable"
  in `JsonSchemas`; a proposal carries what it changes), and an argument given as `null` is neither
  sent to the operation nor shown in the review: what the review shows is what the operation
  receives.
- **At the call** (`ToolProposer.propose`): the arguments conform, the caller holds the operation's
  `@Roles` now, the path it names resolves to the tool's own operation, the project's `.access`
  constraints admit the caller there, the proposal fits `DIRIGIBLE_MCP_PROPOSAL_MAX_BYTES` (64 KiB),
  the person has fewer than `DIRIGIBLE_MCP_PROPOSALS_MAX_PENDING_PER_PERSON` (20) waiting, and - where
  the application describes its proposals - it can describe this one (a record that does not exist
  is refused here, not at the review). Then the arguments are stored **exactly as given** and the
  operation is not run. The call still passes `ToolCallGuard` (the tenant's switch, the limits) and
  is recorded with the outcome `PROPOSED`.
- **The store** is `DIRIGIBLE_MCP_PROPOSALS` (SystemDB, Liquibase): tenant, person, application,
  tool (its declared name, also for a call at the group's endpoint), the arguments, how the
  assistant signed in and its connection, created, expires, and when its confirmation was started
  (null while it waits). It holds **waiting rows only**, and the ones whose confirmation did not end: a
  confirmed or dismissed proposal is deleted, and so is one that expired
  (`DIRIGIBLE_MCP_PROPOSAL_EXPIRY_HOURS`, 72, hourly, recorded `EXPIRED`), one whose connection
  ended (`McpConnectionEndParticipant`), every one of a tenant whose assistant access is turned off
  or which is deprovisioned, and every one of a forgotten person (`McpProposalsEnd`). What happened
  is in the record of calls, which gained `MCPCALL_PROPOSAL_ID` and the outcomes `PROPOSED`,
  `CONFIRMED`, `DISMISSED`, `REFUSED`, `EXPIRED`, `INTERRUPTED` - still without arguments or results.
- **The review** is `GET /services/security/mcp/proposals` (the signed-in person's own, in the
  request's tenant) and `/{id}`: the application, the tool and its description as offered now, the
  assistant, the times, and the fields - name, label, current value, proposed value, `changed`.
  Where the tool's controller has a `@Get` at the tool's path followed by `/review` answering a
  `ProposalReview` (`sdk.mcp`; the generated tools have one), the labels and the current values come
  from it, read as the person; every other field the proposal carries follows under its own name, so
  nothing the operation would receive is left out. The page is `application-core/shell`
  (`stores/proposals.js`, `views/_proposals.html`, `#/proposals[/:id]`, keys `shell.proposals.*`),
  in the generated shell and the platform's Application shell (where `reviewUrl` points); values
  are bound with `x-text` only, and a proposal cannot be edited - it is confirmed as stored or
  dismissed.
- **The confirmation** is `POST /services/security/mcp/proposals/{id}/confirm`
  (`ToolProposer.confirm`). It re-checks that assistants are still admitted for the
  person, that the application still offers the tool as a proposing one and that the stored
  arguments are still ones it takes, commits that the confirmation is started
  (`McpProposals.startConfirmation`), then makes the tool's REST call in process
  (`ToolCaller.serve` with a `ProposedRequest`: the stored body, the person's own request for
  everything else, so `X-Confirm-Warnings` passes through) under `AssistantOrigin.bind()`. A 2xx
  deletes the proposal (`CONFIRMED`) and is answered as the operation answered; a refusal (4xx) - a
  403 of a role the person no longer holds, a 409 of a record that moved on, a 400 of a validation -
  is handed back as the application gave it (`REFUSED`) and the proposal is put back to waiting
  until it expires; a 428 (warnings to confirm) waits again too and is not recorded.
  `POST .../dismiss` deletes it (`DISMISSED`, 204).
- **An interrupted confirmation is never run again (#9729).** The application commits in its own
  database and the proposal is in the SystemDB, so the two cannot commit together. That is why the start is
  committed **before** the call, and why only a 4xx takes it back. Whatever else happens after it - the
  instance stops, the SystemDB is lost before the delete, the operation answers a 5xx or throws -
  leaves the proposal with `MCPPROPOSAL_CONFIRMATION_STARTED_AT` set and the change possibly made:
  - a confirmation of it is a 409 (`refusals.mcp.proposalStarted`) and does not reach the
    application; the list and the review answer `confirmationStartedAt`, and the page says that the change
    may have been made, takes Confirm away and leaves Dismiss, which answers 200 with
    `mayHaveChanged: true` instead of 204;
  - **a confirmation that still runs, here or on another instance, reads the same**, and the texts are
    written to be true for both. No timeout or heartbeat guesses which it is: a wrong guess is the second
    record. Dismissing it while it runs is safe, the change goes on and is recorded as it ends;
  - it is kept for a whole lifetime **from the start**, not until its first expiry, so its person learns of
    it; then it is removed. Dismissed or removed then, it is recorded `INTERRUPTED` ("Outcome not
    known"), as is a 5xx. A `CONFIRMED` before it says the change was made and only the removal
    failed;
  - it is still removed with its connection, the tenant's assistant access and its person, and like
    the waiting ones without a record;
  - the page never says "not changed" of a decision whose answer it did not get: a lost connection and a 5xx
    read the proposal again (`showStarted`), a 404 says it ended meanwhile, and a failed read has a sentence of its own.
  All of it holds once **every instance on the SystemDB** runs a version with the column: an older one does
  not read it, would confirm again, and cannot read an `INTERRUPTED` row of the call record.
  Each step is one conditional statement whose count decides (`startConfirmation`, `deleteUnstarted`),
  never a read followed by a write, and no SystemDB connection is held while the application works.
- **The origin is kept**: while `AssistantOrigin` is bound, `sdk.db.History` writes `Source = ASSIST`
  whatever source the writer passes, with `ChangedBy` the person. The generated history panel shows
  an "Assistant" badge for it. Events, validations, numbering and the outbox are the ordinary write's.
- **Every way to confirm without the person's own action in the application is closed - keep it so:**
  - no tool reads, changes, confirms or withdraws a proposal, and the endpoints above are not under
    `/services/mcp/`;
  - an assistant's OAuth token is read only under `/services/mcp/` (`McpTokenFilter`), so at the
    proposals endpoints it is a stranger's token; `ToolProposer.person()` additionally answers
    nobody for an `AssistantAuthentication`, whatever address it reached (404);
  - only `POST` confirms (a `GET` of `.../confirm` is 405), and a cross-site POST carrying the
    person's session is refused by `CrossSiteRequestFilter` (#7644);
  - another person's proposal, another tenant's and an unknown id are the same 404, for the
    administrators too - nobody confirms for somebody else;
  - two confirmations at once: one starts, the other is answered 409, or 404 once the first has ended;
  - the stored arguments are immutable and the confirmation takes no body: what was reviewed is what
    is written, or nothing;
  - the roles are the person's at the confirmation, never the ones held at the call;
  - turning assistants off, ending the connection or losing the admitting role removes or refuses
    what waits.
  **Out of scope, by design of what a credential is:** a person who hands an assistant their own
  password or the deployment's bearer token has given it everything they may do, the REST API
  included - only the platform's OAuth sign-in (#9350) confines an assistant to tools. Also out:
  unattended writes, deletes, several records in one proposal, and any step that needs a signature
  or a second factor.
- Tests: `ProposingToolsTest` (the verb rule, the schema, the arguments), `McpProposalsTest` (the
  store: the lifetime, the limit, the hourly removal recorded `EXPIRED` or `INTERRUPTED`),
  `ProposalConfirmationTest` (the confirmation on a real H2 whose commits can be made to fail: interrupted, refused,
  failed, two at once, dismissed while it runs), `McpTokenFilterTest`
  (a token is not read at the confirmation), `McpOAuthIT` (an assistant's real token is answered 401
  at the list, the confirmation and the dismissal), and `IntentProposalsIT` - the SDK's client against a
  generated application and a hand-written `@Put` tool: nothing changes until the person confirms,
  the other person / cross-site / second confirmation, a validation, a moved-on record, a lost role,
  expiry, an interrupted confirmation, two at once, the record of calls.

### OAuth sign-in for assistants (`authorization` package, #9350)

Off unless `DIRIGIBLE_MCP_OAUTH_ENABLED=true`; the switch is read per request, so every class below is
always wired and each endpoint answers 404 while it is off. On, an assistant connects by the endpoint's
address alone, and a session or a bearer token of the deployment's own login is accepted as before.

- **The platform is its own authorization server, for this one purpose.** Spring Authorization Server
  is on the classpath and unused: it has no Client ID Metadata Documents, no `resource` binding and
  no `iss` in the authorization response, which are what the MCP authorization revision `2026-07-28`
  asks for. The whole server is `McpResourceMetadataFilter` (RFC 9728 metadata at
  `/.well-known/oauth-protected-resource/services/mcp[/<project>]` - a chain filter and no controller,
  because Spring Security's resource server answers every path under that address from a filter of
  its own, with a document that names no authorization server), `McpDiscoveryEndpoint` (RFC 8414 at
  `/.well-known/oauth-authorization-server`), `McpAuthorizationEndpoint`
  (`/services/security/mcp/authorize` and the consent page's two calls), `McpTokenEndpoint`
  (`.../token`, `.../revoke`) and `McpConnectionsEndpoint` (a person's own connections). The issuer and
  every resource address are built from the request (`McpUrls`), so behind a TLS proxy they are right
  only with `server.forward-headers-strategy` set - the same condition as CORS and STOMP.
- **It never signs anybody in.** `/authorize` is an ordinary protected address: whatever login profile
  the deployment runs sends the browser through its own sign-in and back. The tenant picker is the one
  gap: after a selection it goes to `/home`, so a person with several tenants and none selected loses
  the request and starts again from the assistant. **Nothing is redirected to the assistant's address
  before the person has decided**: a request the server does not take ends on the consent page
  (`?problem=`), because an assistant is whoever publishes a metadata document and a refusal sent to
  its address would make `/authorize` lead anywhere.
- **A client is the address of its metadata document** (`ClientMetadataDocuments`): fetched through
  `OutboundUrlGuard` (core-base, the webhook guard's rules, which `WebhookUrlGuard` now delegates to),
  without redirects, 64 KB at most and ten seconds for the whole exchange, kept by `Cache-Control`
  within a day; an address that published nothing usable is not asked again for a minute. Public clients only
  (`token_endpoint_auth_method` absent or `none`), PKCE `S256` always, redirect addresses https or
  loopback http (any port of a declared loopback address, RFC 8252). The name a document gives is
  shown beside the host it was read from, and a loopback redirect gets a warning on the page.
  `DIRIGIBLE_MCP_OAUTH_ALLOW_LOOPBACK_CLIENTS_FOR_TESTS` lets a test serve a document over loopback
  http; never set it on a deployment.
- **Tokens are opaque and looked up on every call** (`McpConnections`, tables
  `DIRIGIBLE_MCP_CONNECTIONS` / `DIRIGIBLE_MCP_TOKENS` in the SystemDB, only SHA-256 hashes stored).
  That is what makes "ended" apply to the next call. A connection is one person, one tenant, one
  client and one resource address; a code or a refresh token presented twice ends it, as does a
  revocation (RFC 7009) by either token and the person's own `DELETE .../connections/{id}`.
  **Everything that decides about a connection locks the connection first, then its token**
  (`lockedWithItsConnection`), and the per-call "last used" note is a targeted update that leaves an
  ended connection alone: a write of the whole row from a stale read once brought an ended connection
  back. Dead rows (ended 30 days ago, or without a token still valid) are deleted at the next consent.
- **The audience check is an equality of addresses.** `McpTokenFilter` accepts a token only under
  `/services/mcp/` and only when the request's own address equals the connection's resource and the
  request's tenant is the connection's; anything else is the same 401 as for a token nobody issued.
  The filter sits in every chain (`McpSecurityConfigurator`, a `CustomSecurityConfigurator`) and is not
  a bean, so the servlet container does not register it a second time. Because no other address looks
  at the token, the REST API answers it as a stranger's, and the login profile's own bearer handling
  never sees it (the request is passed on without the header). **The group's
  endpoint (`/services/mcp`, #9397) is a resource of its own** (`McpUrls.isResource` /
  `isEveryApplication`): its token opens no single application's endpoint and a single application's
  token does not open it, by the same equality, and the consent page asks about every application
  (`questionEvery`) since the request names none. An application's name is accepted in one spelling only (`[A-Za-z0-9._~-]+`): the request path is
  compared as sent while Spring decodes the path variable, so `%73hop` would be a second address of
  `shop`. A project whose name needs escaping gets no sign-in this way.
- **Roles are the person's at the call, never the token's** (`PersonRoles`). Where the deployment
  keeps its users (a `UserDetailsService`: the basic profile, Snowflake) they are loaded per call. On
  an OIDC profile nothing can be asked without the person, so `RolesObserver` records the roles each
  time the person uses the platform and a call uses that record while it is younger than
  `DIRIGIBLE_MCP_OAUTH_ROLES_MAX_AGE_HOURS` (24); older, the call is refused and a renewal ends the
  connection, so the assistant asks for a new sign-in. `ADMINISTRATOR`, `DEVELOPER` and `OPERATOR` are
  removed from every call: an assistant's token never carries a platform role.
- **Tenants.** With subdomains the resource address is the tenant's own. Under `TOKEN_GROUPS` one
  address serves every tenant, so the connection's tenant is the one the person had selected at the
  consent, the filter runs the call in it, and `X-Tenant-Id` is not read for such a token.
  `McpConnectionsTenantTeardown` deletes a deprovisioned tenant's connections.
- The consent page is `static/mcp-consent.html` (Harmonia, keys under
  `application-core:shell.assistantConsent.*`), scanned by `HarmoniaContractIT`,
  `HarmoniaTemplateLiteralsIT` and `I18nKeyCoverageIT` like the tenant picker.
- Not here: scopes, confidential clients, custom-scheme redirects. A person's connections, the
  per-tenant switch, the administrator's list and the audit are #9354's, below.
- Tests: `McpConnectionsTest`, `McpTokenFilterTest`, `ClientMetadataDocumentsTest`, `PersonRolesTest`,
  `McpUrlsTest`, and `McpOAuthIT` - the SDK's client given only the endpoint's address, with the test
  playing the browser through the hosted login of the `keycloak` profile and the consent page's calls.

### Administration and audit of assistant access (`administration` package, #9354)

- **Off until a tenant turns it on.** `DIRIGIBLE_MCP_TENANT_ACCESS` (SystemDB, one row per tenant,
  Liquibase) holds the switch and the optional roles one of which a person must hold;
  `McpTenantAccessService` reads it through a 10 s cache that `set` evicts. A tenant without a row is
  off. **This changed the behaviour of 15.51.0**, where every signed-in person reached the endpoints:
  after an upgrade an owner, administrator or operator turns assistants on in Settings > Assistants
  (`GET`/`PUT /services/security/mcp/access`). Tests that use an endpoint turn it on in their
  `@BeforeEach` (`assistantAccess.set(...)`). **A `PUT` that names no `roles` keeps the roles the
  tenant is limited to** (`McpTenantAccessService.set(..., null, ...)` reads and writes them in one
  transaction); only an explicit list changes them, and `[]` is what lifts the limit. A client that
  sends only `{"enabled": ...}` must never widen who is admitted.
- **"Off" is everywhere.** `ToolCallGuard.refusal` answers 404 on both endpoints (the application's
  and the group's) for whatever sign-in reached them - session, the deployment's bearer token, the
  platform's own OAuth token. `McpDiscoveryGate` keeps the discovery from answering for such a tenant:
  the protected resource metadata (404), the `resource_metadata` challenge, the authorization server
  metadata, and `McpTokenFilter` leaves a token alone there (the login profile then answers 401 with
  no pointer to a sign-in). `/authorize` sends the browser to the consent page with `problem=off`, or
  `problem=role` for a person without the chosen roles, and the consent's decision re-checks. Under
  `TOKEN_GROUPS` one address serves every tenant, so its discovery answers while any tenant is on;
  the tenant is decided at the call. The filter that describes the resource runs before the tenant
  is initialized, so the gate resolves it through `RequestTenantResolver` (core-base SPI, implemented
  in core-tenants over `TenantExtractor`).
- **Turning it off ends every connection of the tenant** (`McpAccessEndParticipant`, the connections'
  implementation `McpConnectionsAccessEnd`): the next call of a connection made before is a 401, and
  turning it on again does not bring a connection back. A person without the roles is answered 403
  with a JSON-RPC error (code -32001, the `roleRequired` refusal) an assistant can explain.
- **The record of every tool call** (`DIRIGIBLE_MCP_CALLS`, `McpCallRecord`, written in its own
  transaction): tenant, person, how they signed in (`OAUTH`, `BEARER`, `BASIC`, `SESSION`), the
  connection and assistant for an OAuth call, which endpoint, the application and the tool, the
  outcome (`OK`, `ERROR`, `RATE_LIMITED`, `TOO_LARGE`, `UNKNOWN_TOOL`), the result's size and the
  duration. **Never the arguments or the result.** A call that cannot be recorded has its result
  withheld (`notRecorded`). Kept `DIRIGIBLE_MCP_CALL_RECORD_RETENTION_DAYS` (90) days, purged hourly;
  deleted with a deprovisioned tenant (order 356) and with a forgotten person
  (`McpCallRecordForgetParticipant`). Read by the administrators at
  `GET /services/security/mcp/administration/calls?person&application&before&limit`.
- **Limits** (`McpCallLimits`, in memory per instance, a sliding minute):
  `DIRIGIBLE_MCP_CALLS_PER_PERSON_PER_MINUTE` (60), `DIRIGIBLE_MCP_CALLS_PER_TENANT_PER_MINUTE`
  (600) and `DIRIGIBLE_MCP_MAX_RESULT_BYTES` (256 KiB, the UTF-8 size of the result text); 0 or less
  is no limit. A refused call is a tool result with `isError` and a translated sentence
  (`refusals.mcp.*`) that tells the person what to do, in the request's language. Behind a load
  balancer each instance counts its own calls. **A call naming no tool the endpoint offers counts
  against the same limits** (`ToolCallGuard.unknown` admits it before it records `UNKNOWN_TOOL`, and
  over the limit it is answered the rate-limit result, not `-32602`). **Refused calls do not grow the
  record:** a refused call is not counted, so nothing bounds how many a caller sends, and the record
  takes one `RATE_LIMITED` row of a person a minute (`McpCallLimits.recordsRefusal`), not one per
  call. The same holds for a confirmation: a refused proposal keeps waiting, so the record takes one
  `REFUSED` row of a proposal a minute (`recordsRefusedConfirmation`), however often its person tries.
- **Who administers:** the tenant's `Owner`, `ADMINISTRATOR`, `OPERATOR` (`McpAdministration`).
  They list and end any connection of the tenant
  (`GET`/`DELETE /services/security/mcp/administration/connections`); a person still ends their own
  at `/services/security/mcp/connections`.
- **The screen** is Settings > Assistants in every Harmonia shell and the generated application's
  settings: `application-core/shell/js/stores/assistants.js` + `views/_assistants.html`, keys under
  `shell.assistants.*`. It shows a person their own connections; the administrators also see the
  switch, the roles, the limits, everybody's connections and the record of calls.
- Tests: `ToolCallGuardTest`, `McpCallLimitsTest`, `McpTenantAccessServiceTest`,
  `McpResourceMetadataFilterTest`, `McpTokenFilterTest`; `McpAdministrationIT` (two tenants, one never
  turned on: both addresses, the switch, the roles, the record, the limits) and the administration
  tests of `McpOAuthIT` (an administrator ends a connection; switching off stops the discovery, the
  sign-in and the connections).
