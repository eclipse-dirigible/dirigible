# Client Java code (`engine-java` + `data-store-java`)

Deep guide to the **client-Java development model** — the `.java` files a user drops under
`/registry/public/<project>/...`, compiled and run in-process. The model deliberately follows
**Spring Boot idioms**: a managed bean container, constructor injection, and annotation/interface
component shapes. Read this before changing anything under `engine-java`, `data-store-java`, the
`org.eclipse.dirigible.sdk.*` annotations in `api-modules-java`, or the `*-java` templates.

> The big realignment (PR [#6051](https://github.com/eclipse-dirigible/dirigible/pull/6051)) replaced
> the old service-locator model. **Removed: `RepositoryRegistry`, `RepositoryClassConsumer`, the
> `DependencyResolver` SPI, the reflective by-name handler fallback, the annotation+interface hybrid,
> and the `@Extension`/`@ExtensionPoint` annotations.** If you see those names anywhere, the doc/code
> is stale.

## Compile + load lifecycle (`JavaSynchronizer` → `JavaLoader`)

- `.java` sources ARE synchronized. `JavaSynchronizer.parseImpl` only parses + persists the `JavaFile`
  artefact (and enforces global FQN uniqueness); `finishing()` does the real work via
  `JavaLoader.rebuild()`: one `javac` task over **all** client sources, one fresh `ClientClassLoader`
  (parent = platform CL, so user code sees the SDK, Spring, Hibernate), then the bean container, then
  the behaviour consumers. The previous generation's CL becomes unreachable on swap → GC reclaims its
  Metaspace.
- A compile or wiring failure is settled in `finishing()`, outside the per-artefact phases whose
  errors the orchestrator collects, so `finishing()` reports every still-`FAILED` source through
  `callback.addError` on each pass (rebuilt or not) - that is what degrades readiness to
  `READY_DEGRADED` - and `SynchronizationProcessor` takes the artefact census for the `artefacts`
  health component from a fresh read AFTER `finishing()`. Before #8239 both said READY / 0 failed
  while the source was listed `FAILED`.
- `JavaLoader.rebuild()` order each generation: compile → load classes → unload-notify consumers for
  removed/replaced FQNs → swap the loader → **`componentContainer.rebuild(...)`** → load-notify
  consumers. So when a consumer runs, every bean is already built and injected. The unload pass runs
  the consumers in **reverse** `@Order` (websockets, listeners, jobs, controllers, entities), the load
  pass in order: unloaded in load order, the entities left a second before the jobs were unscheduled,
  and an every-minute job firing in between failed with "is not a registered @Entity" (#8703).
- The `Compiled batch: [N] units, [M] class file(s), ...` line is the LAST step of that install
  (`JavaLoader.logBatch`, after every consumer's `endGeneration()` - the entity consumer's is the
  Hibernate `SessionFactory` rebuild). Tooling waits for it as "the new code is serving", so keep it
  there: printed straight after `javac` (as before #8497), it came seconds before the ORM model
  caught up and a client starting on it got "Could not interpret path expression".
- Platform classpath for `javac` comes from `ClassPathIndex` — it extracts `BOOT-INF/lib/*.jar` once
  to disk; **never** introspect nested fat-jar entries in-process (closes pooled `NestedJarFile`
  handles → cascading `NoClassDefFoundError`). It also appends the drop-in module jars (next section).

## AOT compiled modules + the `/modules` drop-in directory

A module can ship **already compiled** instead of as registry sources — no runtime `javac` at all
(PR [#6400](https://github.com/eclipse-dirigible/dirigible/pull/6400)). Such a module jar carries:

- its compiled classes (`gen.*` / `custom.*` packages),
- a marker at `META-INF/dirigible/<project>/.compiled` — a UTF-8 list of the module's top-level class
  binary names, one per line (`#` comments allowed),
- the module's declarative registry payload under the same `META-INF/dirigible/<project>/` folder.

On `ApplicationReadyEvent`, `CompiledModuleClassProvider` scans `classpath*:META-INF/dirigible/*/.compiled`,
`Class.forName`s every listed class through the **application** classloader and installs them via
`JavaLoader.installCompiledModules(...)` — the same install path a registry rebuild uses, so the standard
consumers register the controllers / entities / handlers (`Registered [N] class(es) from AOT compiled
module(s) on the classpath`). The installed generation is the **union** of the registry-compiled and the
classpath-compiled sub-generations: a later registry rebuild does not unload compiled modules. In
parallel, the existing `ClasspathExpander` lays the payload into `registry/public/<project>/`, so one jar
delivers both halves of the module.

**Getting such a jar onto the classpath of the shipped image (issue [#6592](https://github.com/eclipse-dirigible/dirigible/issues/6592)):**
`build/application/Dockerfile` launches through Spring Boot's **`PropertiesLauncher`** with
`-Dloader.path=/modules,...`, and creates an empty `/modules`. Since #6779 the launch is a plain
`java -jar` — the executable jar's **ZIP layout** makes `PropertiesLauncher` the manifest
`Main-Class` (so `loader.path` keeps working), and `-jar` is what makes the JVM honor the
`Launcher-Agent-Class` entry that powers `scope: "platform"` dependencies. A downstream image
`COPY`s module jars there, or they are volume-mounted at run time — **the platform jar
is consumed verbatim**; never explode the fat jar to add jars to `BOOT-INF/lib` (the launcher-agent
classes at the jar ROOT are injected by the build itself, with the nested jars kept STORED — see
`build/application/pom.xml`'s `inject-launcher-agent` execution and `LauncherAgentDeliveryIT`).

- **Empty or missing `/modules` is a no-op** — `PropertiesLauncher` reads `Start-Class` from the jar's
  manifest, so boot is identical to the pre-ZIP-layout launch (verified: same startup lines, same
  startup time).
- `loader.path` entries are **prepended** to `BOOT-INF/classes` + `BOOT-INF/lib`, so in principle a
  drop-in jar could shadow a platform class. In practice it cannot happen by accident: module packages
  are `gen.*` / `custom.*`, which the platform does not use.
- **`LOADER_PATH`** (env var, comma-separated) is the override for non-default locations — Spring Boot
  honors it natively, so there is no `DIRIGIBLE_*` property for this.
- `ClassPathIndex` appends the same `loader.path` / `LOADER_PATH` jars to the **compile** classpath, so
  registry sources can still be compiled against a drop-in module's classes.
- **Never put the resolved-modules directory (`DIRIGIBLE_DEPENDENCIES_DIR`) on `loader.path`.** Those
  jars are served by the swappable `ModulesClassLoader`, which is parent-first: with the same jars also
  on the application classloader, an upgrade or a removal resolves to the launch-classpath copy and the
  swap silently changes nothing. The pipeline detects the case and reports such an artifact as
  `shadowed` rather than `active`, but the only fix is to keep the directory off the launch classpath
  (the shipped `Dockerfile` does).

## The bean container (`ComponentContainer`, `engine-java`)

One Spring-singleton container, rebuilt per `ClientClassLoader` generation.

- A bean is any class (meta-)annotated `org.eclipse.dirigible.sdk.component.Component`. `@Repository`,
  `@Controller` and `@Websocket` are meta-`@Component` (beans without extra annotation). `@Scheduled`
  and `@Listener` are **method-level only** and are **not** meta-`@Component` — their host class must
  be a `@Component`.
- Bean name = `@Component("value")` or the decapitalized simple class name (Spring convention).
- Injection (resolved by type, order-independent, within the generation): **constructor** (preferred;
  single ctor auto-selected, else the `@Inject` one), **field** `@Inject`, and **collection** — a
  `List<T>`/`Set<T>`/`Collection<T>` injection point gets every bean assignable to `T`.
- Eager singletons; `@PostConstruct`/`@PreDestroy` (`jakarta.annotation`) run on build/teardown;
  construction cycles are detected and reported.
- `instanceOf(Class)` is an O(1) type-indexed lookup the consumers use to fetch the ready bean.
- Published to `ClientBeansHolder` (a `core-java` bean, package `org.eclipse.dirigible.engine.java.runtime`,
  alongside `ClientClassLoader`) so the SDK facade reaches client beans without a module cycle
  (`engine-java` → `api-modules-java` → `core-java`).
- **`Beans` facade** (`sdk.component.Beans`: `get(Class)`, `get(name, Class)`, `getAll(Class)`) is the
  client-facing lookup — resolves client beans first, then platform beans. Client code must **not**
  use the platform-internal `BeanProvider` (that's core-only; `JavaRepository.store()` uses it because
  it is platform code).
- **`createUnmanaged(Class)` wires a client class the container does NOT own** — two families: a
  client class **Flowable** instantiates itself and which therefore never becomes a bean — a
  `JavaDelegate` (#7058) and a `flowable:class` execution / task listener (#7222) — and a Camel
  `Processor` a `dirigible-java` route step builds for every exchange (`DirigibleJavaInvokerImpl`,
  #8017; it used to be built by its no-arg constructor only). Same rules as a `@Component` (constructor / field `@Inject` / collection, by type
  with the parameter or field name disambiguating, `@PostConstruct`), resolved against the **live**
  singletons — it constructs no bean, so a cycle is impossible on this path — and the instance is
  **not registered** (it never appears in `get` / `getAll` / `instanceOf`, and a failure here is not a
  `wiringErrors()` entry: it belongs to the step being executed, not to the generation).
  `@PreDestroy` is never invoked (nothing owns the instance) and the container logs one WARN if one is
  declared. It answers **`Optional.empty()` when the class declares no injection point at all** (no
  constructor parameters, no `@Inject` field, no `@PostConstruct`), which is what keeps every delegate
  written before this byte-identical: the caller then stays on its own plain instantiation. The seam is
  **`ClientBeanFactory extends ClientBeanResolver`** in `core-java`, deliberately not a fourth method on
  the read view the SDK `Beans` facade wraps — handing client code a factory for instances nobody owns
  would invite lifecycles the container cannot manage. It has to live in `core-java` because the one
  consumer, `engine-bpm-flowable`, must not depend on `engine-java` (that closes a module cycle).
  Ambiguity **refuses** rather than guessing, which is stricter than `Beans.get(SomeInterface.class)`
  (that answers empty and falls through to the platform context, surfacing as "no such bean").
  Unit coverage: `ComponentContainerUnmanagedTest`; end-to-end: `JavaDelegateInjectionIT`.
- **"A `JavaDelegate` must NOT be a `@Component`" is checked at publish, not per execution** (#7291).
  `rebuild` flags a bean that implements `org.flowable.engine.delegate.JavaDelegate` — matched by
  interface **name**, since `engine-java` cannot see the Flowable type — as a `wiringWarnings()` entry,
  which `JavaSynchronizer` projects onto the Problems view while leaving the artefact `CREATED` (the
  bean works; the annotation is the mistake). `createUnmanaged` still WARNs, because a delegate can
  reach it from an AOT module the synchronizer never saw, but **once per class per generation and then
  at DEBUG**: the `${JavaTask}` path wires a fresh delegate for every execution, so an unconditional
  WARN restated the same fact on every tick of a step that runs all day. The suppression set is cleared
  by `rebuild`, so a republish says it again. Its message says "instantiated outside the container"
  rather than "is a JavaDelegate", because the check there is `isBean` on whatever class the caller
  asked to wire — it must not claim more than it looked at. Coverage:
  `ComponentContainerDelegateRuleTest` (with a name-only `org.flowable.engine.delegate.JavaDelegate`
  stand-in under `src/test/java`, which is how the by-name match is testable without the dependency).

## Behaviour consumers

The `JavaClassConsumer` SPI and every consumer built on it are described in [`docs/behaviour-consumers.md`](docs/behaviour-consumers.md). Read it before changing a consumer or adding one.

## Two handler styles — never mixed (jobs, listeners, websockets)

A `@Component` class uses **exactly one** style; the engine rejects (error-logs + skips) a class that
mixes them. There is **no** reflective by-name fallback.

| Component | Self-describing interface (no class annotation) | Method-level annotation |
|---|---|---|
| Job | `@Component implements JobHandler` → `String cron()` + `void run()` (like `org.quartz.Job`) | `@Scheduled(expression=…)` on a `@Component` method |
| Listener | `@Component implements MessageHandler` → `String destination()`, default `ListenerKind kind()`, `onMessage(String)`, default `onError` (like `jakarta.jms.MessageListener`) | `@Listener(name=…, kind=…)` on a `@Component` `void m(String)` method |
| WebSocket | `@Component implements WebsocketHandler` → `String endpoint()` + default lifecycle callbacks (like `TextWebSocketHandler`) | `@Websocket(endpoint=…)` class + `@OnOpen`/`@OnMessage`/`@OnError`/`@OnClose` methods (like Jakarta `@ServerEndpoint`; the endpoint has no method-level home) |

**Throwing means different things in a job and in a listener — the idiom is identical, the outcome is
not.** A `JobHandler` that throws is caught by `JobExecutionService`, recorded as a **FAILED job-log
row** and rethrown to Quartz, so the failure is a first-class operational record: it shows up in the
Jobs perspective and in the Monitoring shell's failed-jobs tile, and the run can be triggered again.
A `MessageHandler` that throws is **logged with its stack trace** by `ListenerClassConsumer.dispatch`,
which then **rethrows so the failure reaches the broker**: the delivery is not acknowledged, and the
bounded redelivery policy the subscription configures (1s initial, 5s, exponential, 3 attempts — the
same budget the JavaScript listener path uses) retries it before the broker dead-letters it. So the
work is retried, but there is still **no job-log row and nothing to trigger by hand** — the log and
the dead-letter queue are the whole operational record. (Before that log line existed, a throwing
listener produced no output at all — the handler's own `onError` defaults to a no-op — and before the
rethrow, the message was acknowledged and the event lost for good.) **A lock-conflict victim is run
again in process first** (#8745, `DeadlockVictimRetry`): a failure whose cause chain carries SQLSTATE
`40001`/`40P01` (deadlock, serialization) or `HYT00`/`55P03` (lock-wait timeout, H2/PostgreSQL) is
retried up to 5 runs with a randomised doubling pause (under 1.5 s in all) before it reaches the
broker, so contention does not spend the redelivery budget. Safe because the dispatch is no
transaction - every repository write and `UnitOfWork` commits or rolls back on its own before the
failure reaches the dispatch - so a repeat asks of the handler only what a redelivery already does.

Two consequences worth internalizing before writing either kind of handler:

- **A listener throw is retried, not escalated.** The generated templates use the same
  `throw new RuntimeException(…)` idiom in `Job.java.template` and in
  `Notification`/`Integration.java.template`; in the job it becomes a re-runnable failed row, in the
  listener it becomes up to three more attempts and then a dead letter nobody is paged about. Neither
  one is a substitute for noticing.
- **A handler must therefore be safe to run twice.** Redelivery means the same message can arrive
  again after a partial write, so an event-sourced write in generated glue is written to be
  replayable — keyed on something durable, like the posting glue's back-reference — rather than
  transactional. Work that must not be lost still wants a reconciliation job that finds records left
  in a pre-handler state, because the dead-letter queue is where a poisonous message stops.

## Outbound clients with Java handlers (`sdk.net.Websockets`, `sdk.rabbitmq.Consumer`)

The SDK's outbound websocket client and RabbitMQ consumer take a Java handler as well as the registry
path of a handler script (#8017) - no script engine is involved on the Java path:

- `Websockets.createWebsocket(uri, WebsocketClientHandler[, connectHeaders])` — the handler names the
  `destinations()` the client subscribes to once connected (default `/user/queue/reply`, as the scripting
  client) and gets `onOpen(StompSession)`, `onMessage(message, destination)` with the frame body as text
  whatever its content type, `onError(String)` and `onClose()` (whichever side closed, only for a client
  that opened). The platform types are `api-net`'s `WebsocketClientListener` (which the SDK interface
  extends), `ListenerStompSessionHandler`, `RawPayloadMessageConverter` and
  `CloseNotifyingWebSocketClient`; the scripting client is untouched. Covered by `ExternalFrontendIT`
  (a bearer STOMP session against the platform's own broker).
- `Consumer.startListening(queue, MessageHandler)` / `stopListening(queue, MessageHandler)` — a handler
  is told apart by its identity, so a component starting one in `@PostConstruct` stops the same instance
  in `@PreDestroy` (the new generation's `@PostConstruct` runs before the old one's `@PreDestroy`, which a
  key by class name would have turned into a skipped start). `RabbitMQReceiverRunner` serves both
  handler kinds and registers ONE consumer: it used to register a new one in a loop until stopped.
  Covered by `RabbitMQFacadeTest` (container tests) and `JavaRabbitMQConsumerIT`.

## `JavaHandler` (low-level REST)

`JavaEndpoint` (`/services/java/{project}/{*classPath}` + `/public/...`) tries `ControllerRouter` first,
then `JavaClassRegistry` + `JavaHandler.handle`. A `JavaHandler` that is also `@Component` is dispatched
as the container-built (injected) singleton; a plain `JavaHandler` (no `@Component`) is instantiated per
request via its no-arg constructor.

## `JavaDelegate` and BPMN listeners — injected, but never a bean

A client `JavaDelegate` is created by **Flowable**, not by the container, so it is not a `@Component`
and must not be annotated as one: that would build a fully-injected singleton the engine never runs,
next to the un-injected instance it does — silently, with the fields reading `null` at runtime while
the container looked correctly wired (#7058). Since the intent DSL's `processes:` makes `delegate:`
steps the standard place for application logic, both paths now wire the instance the engine builds,
through `ClientBeanFactory.createUnmanaged` (see the container section):

- **`flowable:class`** — `ResilientClassDelegate.instantiateDelegate` (`engine-bpm-flowable`). Flowable
  **caches** this instance on the parsed activity (`ClassDelegate.activityBehaviorInstance`), so it is
  per activity and shared across executions, as it always was; `FlowableClientClassLoaderRefresher`
  evicts the process-definition cache on every client rebuild, which is what re-wires it against the
  new generation.
- **`${JavaTask}` + a `handler` field** — `DirigibleJavaCallDelegate`, fresh per execution.

**The same is true of a `flowable:class` execution or task listener, and it takes a SECOND engine
registration (#7222).** A listener is not created by the activity-behaviour factory: Flowable's
`ProcessEngineConfigurationImpl.initListenerFactory` builds its own `DefaultListenerFactory` carrying a
stock `DefaultClassDelegateFactory`, and `createClassDelegateExecutionListener` /
`createClassDelegateTaskListener` call **that**. So configuring only
`setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(new ResilientClassDelegateFactory()))`
left the listener path on plain reflection — a constructor collaborator failed to instantiate and an
`@Inject` field silently read `null`, the #7058 symptom one artefact type over. `BpmFlowableConfig`
therefore also does `setListenerFactory(new DefaultListenerFactory(classDelegateFactory))` with the
**same** factory instance (the engine keeps a pre-set listener factory and only injects the expression
manager into it), so both listener kinds come out as `ResilientClassDelegate`s and share
`instantiateDelegate`. What a listener does **not** get is the intent step resilience: `execute` is the
service-task entry point and Flowable's `notify` paths never reach it, so a listener failure keeps the
stock behaviour — a listener is not a step, and nothing in the DSL emits one. Pinned by
`ResilientListenerFactoryTest` (both listener kinds, plus the defect case) and
`JavaDelegateInjectionIT.both_listener_kinds_wire_their_collaborators`.

A delegate annotated `@Component` is reported at **publish** as a Problems entry on its source
(`ComponentContainer.wiringWarnings()`), not as a WARN per step execution — see the container section.

Three properties worth keeping: a delegate stays **lazy** (nothing is built at publish, so an
unsatisfiable dependency is a *step* failure routed by the step's `retry:` / `onError:`, never a
publish-time wiring error); a class declaring **no injection point is built exactly as before**; and
`<flowable:field>` declarations are applied **last**, so a BPMN-declared literal still wins for its own
field — a `fields:` name and an injected member must therefore not collide. `Beans.get(...)` inside
`execute` keeps working and remains the escape hatch for a lazy or deliberately ambiguous lookup.

- **A BPMN `JavaDelegate` is injected too, and must NOT be a `@Component`** (#7058). Flowable creates it, so it never becomes a bean — annotating it made the container build a fully-injected singleton the engine never runs, beside the un-injected instance it does, with the fields reading `null` at runtime while everything looked wired. Both delegate paths (`flowable:class`, i.e. what the intent `delegate:` step emits, and `${JavaTask}` + `handler`) now wire the instance the engine builds, through the container's own rules (`ClientBeanFactory.createUnmanaged`), so a delegate can be unit-tested with doubles instead of only end to end. A delegate declaring no injection point is built exactly as before; the failure of an unsatisfiable one stays on the **step** (routed by its `retry:` / `onError:`), never at publish; and `Beans.get(...)` inside `execute` keeps working as the lazy escape hatch.

## Extension points (no annotation)

An extension point is a **plain Java interface**; a contribution is a `@Component` implementing it (its
`@Component` name is the contribution name). Consume via `List<Interface>` collection injection
(preferred) or `Extensions.find(Class)` (`sdk.extensions.Extensions`, which resolves the same beans).
`Extensions.getExtensions(String)` stays for cross-runtime TypeScript/JavaScript contributions.

## SDK annotations (`api-modules-java`, `org.eclipse.dirigible.sdk.*`)

All client annotations/facades live here (NOT the old `engine.java.annotations.*`): `component.{Component,
Inject, Repository, Beans}`, `http.{Controller, Get, Post, Put, Patch, Delete, Body, PathParam,
QueryParam, Context}`, `db.{Entity, Table, Id, GeneratedValue, GenerationType, Column, Lob, Transient,
CreatedAt/UpdatedAt/CreatedBy/UpdatedBy}`, `job.{Scheduled, JobHandler}`, `messaging.{Listener,
ListenerKind, MessageHandler}`, `net.{Websocket, WebsocketHandler, OnOpen, OnMessage, OnError, OnClose}`,
`extensions.Extensions`, `security.{Roles, User}`, `platform.Documentation`, `mcp.Tool`,
`pages.{PageHandler, PageRequest, PageResult, SitemapContributor, SitemapEntry}`. `engine-java` has
`api-modules-java` on the compile classpath so client `.java` resolves them. The mirror of the TS
`@aerokit/sdk` surface is documented in `api-modules-java/README.md`.

## data-store-java

This section moved to [`components/data/data-store-java/CLAUDE.md`](../../data/data-store-java/CLAUDE.md), which loads by itself when a file of that module is read: dynamic-map persistence, the transactional outbox, `UnitOfWork` and the repository-only rule.

## Errors are surfaced to developers

Both **compile errors** (per line/column) and **bean-wiring errors** (unsatisfied/ambiguous dependency,
construction cycle, duplicate bean name, throwing constructor) are projected onto the IDE **Problems**
view and mark the `JavaFile` artefact `FAILED` (see `JavaSynchronizer.recordCompilationProblems` and
`ComponentContainer.wiringErrors()` carried on `RebuildResult`). Don't regress this — it's how a
browser-IDE developer sees what's wrong without reading the server log.

**Bean-wiring warnings** (`ComponentContainer.wiringWarnings()`, also on `RebuildResult`) take the same
route to the Problems view but leave the artefact `CREATED`: the class compiled and wired, it just
breaks a container rule. Today there is one — a bean that is also a `JavaDelegate` (#7291). Reach for a
warning rather than an error whenever the code still runs correctly enough that failing the artefact
would be a lie; reach for the Problems view rather than a log line whenever the audience is the
developer who wrote the line, not the operator who happened to run the process.

## Conventions / gotchas

- `@Roles` mirrors `UserFacade.isInRole` without pulling `api-security` (which would drag
  `engine-javascript`). Short-circuits on anonymous mode + `DEVELOPER`/`ADMINISTRATOR` super-roles.
- Controller routing: base path = class FQN with slashes; longest base path wins, literal beats
  `{placeholder}`; `TypeCoercer` → `400` on parse failure; `@Body` via Spring's primary `ObjectMapper`;
  return `void`/`String`/other → write-yourself / `text/plain` / JSON.
- `ControllerInvoker` renders its own compact `{status, error, message}` body, so a generated
  controller's validation reason reaches the caller verbatim. The platform-wide error body carries the
  reason too since #6994; the ITs here still assert status codes only.
- A controller answers dates as ISO-8601 (#8083): an `Instant` as `"2026-10-23T10:34:10.343660Z"`, a
  `LocalDate` as `"2026-11-02"`. `ControllerInvoker` sets `WRITE_DATES_AS_TIMESTAMPS` itself, not from
  the shared mapper; `DIRIGIBLE_JAVA_CONTROLLER_DATES_AS_TIMESTAMPS=true` restores the Jackson timestamps
  of earlier releases (decimal epoch seconds, `[y, m, d]` arrays). `@Body` binds both shapes either way.
  An IT reads a date with `Instant.parse` / `LocalDate.parse`, never as a number.

## Tests

- Unit (`engine-java/src/test`): `ComponentContainerTest`, `ComponentContainerUnmanagedTest`,
  `ControllerClassConsumer*Test`,
  `ControllerInvoker*Test`, `ControllerRouterTest`, `JavaLoaderTest`; (`data-store-java`)
  `JavaEntityToHbmMapperTest`, `EntityBeanMapperTest`, `CriteriaTest`.
- HTTP ITs (extend `IntegrationTest`, no Selenide): `JavaEngineIT` (handler lifecycle),
  `JavaListenerSubscriptionRetryIT` (a refused subscription reaches its handler once the timer retries
  it - the refusal injected as the `IllegalStateException` the connection factory really throws, scoped
  to that one listener's durable id), `JavaComponentIT`
  (constructor + collection injection, and a `@Component` `JavaHandler`), `JavaDelegateInjectionIT`
  (both BPMN delegate paths injected, the unsatisfiable one failing the step and not the deployment,
  and a recompiled collaborator reaching the cached delegate), `JavaNoMixingIT` (the
  no-mixing rejection), `JavaTemplateIT` (generated DAO/REST shape), `IntentEngineIT` (intent glue).
- **`custom/test/**` is a project's unit tests, never part of its client codebase** (#7643). `JavaSynchronizer.isAccepted` skips it (one rule, `ClientTestSources.isTestSource`, shared with the slice), because those tests import JUnit and the slice, which the platform does not ship. They run in-process with `mvn test` through `tests/tests-sdk` (`dirigible-sdk-test`, `@IntentSlice`): the module compiles the project folder as a TEST source root, so `gen/`, `custom/` and `custom/test/` share one `Class` per type, and the slice loads those classes from the test classpath instead of compiling them - a slice compiling into its own `ClientClassLoader` would hand the test a different `InvoiceLineEntity` than the one it imports. The slice is a hand-filled context behind `BeanProvider` (entity store, numbering, tenant, client bean container) on a private H2, reset before each test; the platform services with package-private constructors are built by same-package helpers in its jar (`IntentSlice*` under `data.store.java.manager`/`outbox`, `engine.numbering`, `api.messaging`), so a signature change breaks its compile rather than a downstream run. `sample-intent-money` (its `gen/` checked in) is its reference and test suite; `IntentSliceSampleIT` publishes it. See `tests/tests-sdk/README.md` for what it does not cover.

## Cross-repo effort (three repos)

- Platform: this repo, PR #6051.
- Samples: `dirigiblelabs/sample-java-{entity,listener,job,websocket,extension}-decorator` — each shows the
  styles above; the entity sample is the kitchen-sink. `JavaSampleProjectsIT` clones all five repos'
  HEAD into one workspace and publishes them together, so **merge order is load-bearing**: the
  platform PR merges first; that IT is temporarily `@Disabled` until the sample PRs land (the samples'
  old API doesn't compile against the new engine). Re-enable it after.
- Docs: `dirigible-io/dirigible-io.github.io` — `/help/develop` (incl. a "Coming from Spring Boot"
  guide) and `/sdk`.
- **The client-Java effort is split across three repositories.** The platform code (engine-java, data-store-java, IT) ships in this repo via PR [#5923](https://github.com/eclipse-dirigible/dirigible/pull/5923). The sample project that `JavaSampleProjectsIT` clones lives in [`dirigiblelabs/sample-java-entity-decorators`](https://github.com/dirigiblelabs/sample-java-entity-decorators) (initial content from PR [#1](https://github.com/dirigiblelabs/sample-java-entity-decorators/pull/1)). The announcement blog "Return of the Java – Decorators Awaken in Eclipse Dirigible" (sister piece to the December 2025 TS decorators post) goes through the docs portal in PR [`dirigible-io/dirigible-io.github.io#123`](https://github.com/dirigible-io/dirigible-io.github.io/pull/123). Follow-up Java-runtime features generally touch the same three places.
