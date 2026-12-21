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

## Behaviour consumers (`JavaClassConsumer` SPI)

Consumers are pure **behaviour wirers** now — they fetch the already-built instance from the container
(`componentContainer.instanceOf(type)`) and register routes/schedules/subscriptions. They no longer
instantiate client classes.

- `EntityClassConsumer` (data-store-java) — `@Entity` → `JavaEntityManager` (Hibernate dynamic-map).
- `ControllerClassConsumer` — `@Controller` → `ControllerRouter` + OpenAPI via
  `JavaControllerOpenApiPublisher`. (A `@Controller` must not also implement `JavaHandler`.)
- `ScheduledClassConsumer` — jobs (see two styles below) → a real `Job` row per tenant on the platform's
  **shared Quartz scheduler** (#6375), under the synthetic `RUNTIME_LOCATION_PREFIX` location so the job
  synchronizer does not reap it as a registry orphan. So a client-Java job is listed, enable/disable-able,
  trigger-now-able and job-logged in the Jobs perspective like any `.job`, and fires **once cluster-wide**
  — not once per JVM, as the private `ThreadPoolTaskScheduler` this replaced did. At fire time the jobs
  engine dispatches back through the `JavaJobExecutor` SPI (engine `java`); both that path and the manual
  trigger go through `JobHandlerRunner`, which is the ONLY place the engine→runner dispatch lives —
  trigger-now was written out separately once and stayed JavaScript-only, so triggering a client-Java job
  ran its class name as a JS path and 500'd (#6305).
- `ListenerClassConsumer` — listeners → ActiveMQ; re-establishes the message's tenant context.
  **A topic subscription is DURABLE**, because this consumer tears every subscription down and
  re-registers it on each republish, and a plain topic subscriber receives only what is published
  while it is connected — so an event raised in that window was dropped, and a record created
  mid-republish silently never started its process or ran its glue. The broker therefore holds a
  topic's messages against a `clientId` + subscription name derived from the handler's label and the
  tenant-resolved destination; that id must stay **stable**, since a varying one would open an empty
  subscription on every reload and strand the messages held for the previous one. Queues are left as
  plain consumers — a queue already retains messages for an absent consumer. Two consequences: a
  topic's messages now accumulate in the broker's store (SystemDB) while a handler is down instead of
  being discarded, and a subscription nobody reconnects to is reclaimed only by the broker's
  `offlineDurableSubscriberTimeout` (7 days, set in `MessagingConfig`) — the consumer cannot
  unsubscribe on its own, because `onClassUnloaded` fires for a *replaced* class as well as a deleted
  one, and a class deleted while the server was down is never reported at all.
  **The shared client ids carry the deployment's identity** (#8655, `DIRIGIBLE_MESSAGING_CLIENT_ID_PREFIX`,
  else `DIRIGIBLE_APP_ID`): two applications on one broker no longer claim one `dirigible-java-tenant-default-tenant`;
  unset, the ids are unprefixed as before. `.claude/docs/messaging.md` has the reclaim and the refusal report.
  **The subscriptions of a scope share one connection** (#7875, `DIRIGIBLE_MESSAGING_LISTENER_CONNECTIONS`,
  default `shared`): one client-id connection per tenant plus one for the global destinations, every
  subscription a session on it, so an instance holds `tenants + 2` connections however many handlers
  the generation declares - a suite of 130 handlers used to need `130 x (tenants + 1)`, past a small
  broker's quota. The durable subscription name still derives from the handler and the physical
  destination; only the client id moved from the subscription to its scope. A refused shared
  connection is reported once per scope (not once per handler), a refused session closes the session
  and keeps the connection, and the loss of the connection is the loss of the whole scope, which the
  next reconciliation pass closes and subscribes again. `per-listener` restores a connection per
  subscription. The modes' durable identities differ, so once a scope is subscribed the reconciliation
  pass unsubscribes the other mode's identity of each of its durable subscriptions (#7890), retrying a
  client id still held by the previous instance of a rolling deploy. See `.claude/docs/messaging.md`.
- **A subscription (or a job registration) that could not be established is retried on a JVM-local
  timer.** `JavaConsumersReconciler` calls `JavaClassConsumer.reconcile()` on every consumer every
  `DIRIGIBLE_JAVA_RECONCILE_INTERVAL_SECONDS` (30), and `ListenerClassConsumer` /
  `ScheduledClassConsumer` implement it by re-attempting what is still not open. Before that, a
  subscription that lost the boot race against the embedded broker's `vm://localhost` transport was
  never retried at all and the handler stayed silent for the life of the process — a topic discards
  what it delivers to nobody, so an intent app's `onCreate` trigger wrote the row and started nothing
  while every controller answered 200 (#7217). Neither of the two triggers the consumers relied on
  ever arrives on a steady instance: a generation is rebuilt only on publish, and the
  `TenantPostProvisioningStep` runs only when `TenantsProvisioner` actually provisioned a tenant
  (`if (!tenants.isEmpty())` over `findByStatus(INITIAL)`). Three things about the shape:
  **it is a timer of its own, not Quartz and not Spring's `@Scheduled`** — a `SystemJob` fires once
  cluster-wide (`isClustered=true`) and this state is per-JVM, while Spring's scheduling pool is a
  single thread shared with `AccessVerifier` and `TscWatcherService` that an unreachable `failover:`
  broker would block indefinitely; **`subscribe` catches `RuntimeException` as well as `JMSException`**,
  because `ActiveMQConnectionArtifactsFactory` reports a broker that is not accepting by wrapping the
  `JMSException` in an `IllegalStateException` — uncaught, it escaped the per-tenant fan-out, skipped
  every tenant behind the failing one and leaked whatever had already opened; and **a pass re-checks
  registration identity** (`registrations.get(fqn) != registration`) before subscribing, because a
  republish can swap the registration mid-pass and connections opened for the superseded one could
  never be closed. Log volume is bounded on purpose: WARN on a subscription's first failure, DEBUG on
  the repeats, plus one WARN summary per incomplete pass — a permanently refused subscription (every
  node of a deployment derives the same durable id, so the second one to attach is turned away for
  good) would otherwise emit a line per tenant per tick forever.
- **A retry pass touches only what is still missing, on both sides.** Each consumer records the
  `(declaration, tenant)` pairs that landed — `Registration.isSubscribed` / `isRegistered` — and a
  pass skips them. The bound matters most on the scheduled side, because a registration there is a
  *write*: `ScheduledClassConsumer` used to re-run `jobService.save` (`saveAndFlush`) +
  `jobsManager.scheduleJob` + an INFO line for every job of every loaded class in every tenant on
  every tick while any ONE job's registration was failing, so N x T row writes and reschedules every
  30 s from every node of the cluster onto the same shared `DIRIGIBLE_JOBS` rows, burying the single
  WARN that was the actual fault (#7265). A class **reload** still re-registers everything the class
  declares: a fresh `Registration` records nothing as landed, which is what lets a changed cron reach
  the row. The per-tenant work also sits in a `try` **inside** the `executeForEachTenant` body, since
  that helper propagates the first throw — without it one tenant's refusal leaves every tenant behind
  it untouched and forces the ones in front of it to be redone by the retry.
- `WebsocketClassConsumer` + `JavaWebsocketRegistry` — websockets; `WebsocketProcessor`
  (`engine-websockets`) calls `JavaWebsocketRegistry.dispatch(...)` reflectively (keeps that module free
  of an `engine-java` dependency).
- `HandlerClassConsumer` — `JavaHandler` (see below).
- `ToolClassConsumer` (`engine-mcp`, `@Order(310)`) — registers nothing: it reports, once per publish, every `@Tool`
  declaration that is not offered (a verb that neither reads nor proposes - only `@Get`, `@Post` and `@Put` are tools, #9353 -, a `@Body` on a `@Get`, a `@QueryParam` on a proposing one, a blank description, a name outside the rule, a name declared
  twice, a name in the group of every application that two projects' tools would carry) and every offered one whose answer
  has no schema. The tools themselves are read from `ControllerRouter` on every request. See `.claude/docs/mcp.md`.
- **A consumer can put a warning in the Problems view** (#9349): `JavaClassConsumer.warnings()` (default empty, read after
  `endGeneration()`, keyed by FQN) is merged by `JavaLoader` into `RebuildResult.wiringWarnings`, which `JavaSynchronizer`
  projects like the container's own warnings - the artefact stays `CREATED`.
- **Operation schemas come from one builder** (`controller.schema`: `JsonSchemas`, `OperationSchemas`, #9349): the OpenAPI
  fragment and the MCP tool list both read it, so do not describe a parameter, body or result type anywhere else.
- `PageClassConsumer` (`engine-pages`, `@Order(350)`) — `PageHandler` → the routes of the project's server-rendered site. It is
  a class consumer because only `LoadedClass` names the project a handler belongs to, and its `endGeneration()` drops the
  compiled page files and the expression context, which hold on to the classes of the generation they were built against.
  See `.claude/docs/pages-engine.md`.

**A `.job` artefact can run a client-Java bean method, and the method receives the parameters the
artefact declares (#8017).** `"engine": "java"` with `"handler": "<fqn>#<method>"` names a method of a
`@Component`; `JavaJobExecutorImpl` passes it a `Map<String, String>` when it declares one (the no-arg
variant runs as before, and the `Map` variant wins when both exist). `JobExecutionService` resolves the
values for a Java run only - the rule a script applies through `job.getParameter`: the configuration
value of the same name (where `JobService.trigger` puts the values it was given, thread-scoped), else
the declared default. Before that, the parameters reached nothing at all: `Job.parameters` and the
`JobParameter` fields carried no `@Expose`, so the `.job` parser (Gson, exposed fields only) dropped every
declaration - on both engines - and a trigger refused every value. A declaration removed from the
artefact is removed with it (`orphanRemoval`). Covered by `JavaJobParametersIT`.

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

Hibernate **dynamic-map mode** — `session.save(entityName, Map<String,Object>)`, never the user's
`Class<?>` (sidesteps cross-classloader issues). `JavaEntityStore` is the typed CRUD API; `@Repository
extends JavaRepository<T>` is the recommended client pattern (`super(Entity.class)`; resolves the store
lazily). `EntityBeanMapper` does bean↔map; `JavaEntityToHbmMapper` reflects annotations → HBM XML
(shares `HbmXmlDescriptor` with `data-store` — audit both if you change either). SessionFactory roots at
the default user-data datasource, not SystemDB.

**An absent id reads back as `null`, it does not throw.** `findById(id)` answers `null` when there is no such row, and `findOne(id)` is its `Optional` sibling — both are ordinary lookups, and the caller owns what absence means: a `404` at a controller boundary, a skip in an event handler. It used to throw `IllegalArgumentException` while its javadoc promised `null`, which made every documented `findById` + null-guard dead code — a controller looking a record up by a path parameter answered `500` for an unknown id, and a handler meant to skip a dangling FK failed its whole run instead (issue #6420; the generated glue and DAO templates were all written against the documented contract). Do NOT reintroduce a throwing lookup: a caller who needs "must exist" writes `findOne(id).orElseThrow(...)` and chooses its own failure. `JavaRepositoryFindByIdIT` covers it end-to-end.

**A large-text column needs `@Lob` — the mapping resizes the column to whatever it claims.** Entity registration runs Hibernate's `hbm2ddl.auto = update`, which does not only create missing tables: it ALTERS an existing column to match the mapping. A plain `String` property claims `@Column(length = ...)`, whose default is **255**, so a `CLOB` / `TEXT` column declared by the project's `.table` silently became a `VARCHAR(255)` on every deploy (issue #6346's recurring "Incompatible change ... VARCHAR to be changed to CLOB" was the schema layer noticing). Annotate the property `@Lob` and it is mapped past the dialect's maximum `VARCHAR`, which resolves to the database's own large-text type (`CLOB` on H2, `TEXT` on PostgreSQL) and leaves the column alone. Do NOT try to pin the type with `@Column(columnDefinition = ...)` — the mapper ignores it, and a raw SQL type name is not portable across dialects anyway. Generated entities don't need `@Lob`: an intent `type: text` field is a `VARCHAR(4000)` whose length the generated `@Column` declares. `JavaEntityLobColumnIT` covers the contract end-to-end.

**A write and the event announcing it commit together — the transactional outbox.** A repository that publishes an entity event does not commit the row and then call the broker: it hands the topic to the write itself (`save(entity, topic)`, `update(entity, topic[, extraEvents])`, `updateProperties(id, values, topic)`, `delete(entity, topic)`, `deleteById(id, topic)`), which records the event in the tenant's `DIRIGIBLE_EVENT_OUTBOX` **on the write's own connection, inside its transaction**, and only then — after the commit — hands it to the broker in-process. Two failures die with this: an event lost for good because the broker was briefly down while its row committed anyway (nothing retried it), and a `500` raised to a REST caller whose write had actually succeeded, inviting a retry that duplicated the record (issue #6816). What the in-process dispatch cannot deliver simply stays in the table, and `EventOutboxRelayJob` retries it per tenant every `DIRIGIBLE_EVENT_OUTBOX_RELAY_INTERVAL_SECONDS` (30) for entries idle longer than `DIRIGIBLE_EVENT_OUTBOX_RELAY_GRACE_SECONDS` (60). Consequences to keep in mind:

- **Where that in-process hand-off runs is the deployment's choice: `DIRIGIBLE_EVENT_OUTBOX_DISPATCH` (#8923).** `caller` (the default) hands the event to the broker on the writing thread, so a write returns only once the broker has answered for each of its events - a `PERSISTENT` send, one round trip per event. With the embedded broker that is in-process and does not show; with an external one (`DIRIGIBLE_MESSAGING_BROKER_URL`) a broker that stalls for some seconds stalls every write of every caller for those seconds, silently: the write succeeded, the request is just slow, and a caller with a deadline fails although its row committed in milliseconds. `background` returns the write after its commit and sends from one thread of the outbox (`BackgroundDispatcher`): one thread so the order of hand-off holds, inside the tenant of the write that handed over, with the user and the language of the entry as always. Nothing it holds is anywhere but in the outbox table too, so what it does not send - its queue was full (10 000 entries), an entry waited past its grace period, the instance stopped - is the relay's, and nothing is drained at shutdown. What changes for the application: a listener sees the event after the write has returned, not before. Any other value stops the start. In both modes a hand-off the broker took a second or more to accept is a `WARN` naming the topic and the time (`The broker took [N] ms to accept outbox entry ...`) - it is the only trace a slow broker leaves. `BackgroundDispatcherTest` and `EventOutboxDispatchModeTest` cover it; a static mock of `MessagingFacade` answers only on the thread that made it, so a test that sends from another thread puts a producer behind the real facade (`TestMessaging`).
- **Delivery is at-least-once, not exactly-once.** "Sent" is only known once the entry is gone, so an entry published just before the node died is published again. Handlers must tolerate a repeat — which the generated glue already does, since it recomputes from the store rather than accumulating.
- **`Producer.sendToTopic` in hand-written client code is still a bare publish** with none of this. It is the raw messaging API; the outbox is reached only by giving a *write* its topic. Announce an entity change through its repository, not by publishing next to it. For an announcement that is deliberately DECOUPLED from any single write - deferred past a workflow chain's commit, or ordered after several transactions - use **`Producer.sendToTopicDurable`**: the message is recorded in the outbox in its own short transaction and the relay retries whatever the broker refuses, so an outage delays it instead of losing it (at-least-once; the generated deferred publishes - setField, Writer, Numbering, step events, the create-from completion announce - all use it).
- **The event's payload is the row as the transaction left it** — read back on the write's own connection for the targeted path, never a re-read afterwards that a concurrent write could have moved on. On a `multilingual: true` entity that means the untranslated row: an event carries canonical data, not the writer's `Accept-Language`.
- **A repository that overrides targeted writes must override the event-carrying form.** `updateProperties(id, values, topic)` is where a generated repository hangs its declarative checks, stored label and document resum; the plain two-argument form delegates to it. The base two-argument form deliberately does NOT re-dispatch, because `recalculate` reaches it through `super` precisely to bypass those semantics.
- **No outbox, no write.** If the entry cannot be recorded the transaction fails, which is the whole contract: a row whose event was never recorded is exactly the state this replaces. `JavaEventOutboxIT` covers both halves — an ordinary create reaching its listener, and an entry only the relay can deliver.

**Several writes that only make sense together are ONE transaction — `UnitOfWork.call(...)`.** Every store call is otherwise its own transaction, which is right for a single write and wrong for an operation built out of several: an intent create-from writes the target header, then its lines, then flips the source's status, and a line the target refused used to leave the first two behind — a document that exists, is marked as the period's billing, and is missing exactly what it was for, answering `500` while doing it (issue #7069). `org.eclipse.dirigible.components.data.store.java.repository.UnitOfWork.call(() -> { ... })` (and its `run` sibling) runs the block on ONE session and ONE transaction: it commits when the block returns and rolls back whole when it throws. It is thread-bound, so every repository the block reaches joins it without being told; blocks nest, and the outermost owns the commit. Reads inside the block go through the same session, so a guard that re-reads the row it just wrote sees it. **The session holds no row between two store calls (#9478):** every call made inside a unit ends by flushing what it left pending and clearing the session (`JavaEntityStore.release`), so a later read is answered by the database - which has every write of the unit - and never by an instance an earlier call left in memory. A session that kept the unit's rows made every flush (the explicit one before a read by id, a lock or a targeted write, and the one Hibernate runs before ANY query) dirty-check all of them: a scheduled generation of one parent, 600 children and 23 lines under each took over three times as long per row as one of 100, with four fifths of the job thread's samples inside `flushEntities`. It replaces the eviction of the one row a targeted write touched (#7135), and it cured an `update` refused as a concurrent write when the same unit had inserted the row (an entity without audit properties: nothing re-read the row before the `merge`). Do not hold a managed instance across store calls, and do not add a session-level cache to a unit; `JavaEntityStoreUnitOfWorkSessionTest` counts the rows the flushes compare. The events the writes record ride that transaction as always and reach the broker only once the WHOLE unit committed — which is why an announcement about the unit's outcome (the create-from's `-transitioned`) is RECORDED INSIDE the block, on the write it is about: the unit's commit is what makes it true, and only what committed is ever handed out, so a transition a rolled-back unit undid is never announced while a crash after the commit no longer loses the event (issue #7160). A bare publish after the block was the one event of that flow outside the outbox, and `EventOutboxRelayJob` cannot recover what was never recorded. Deliberately outside the unit, each on its own connection: the `History` trail and the outbox table's DDL — a rolled-back unit can leave a history row, a record of an attempt rather than business state. A document number drawn inside the unit joins it (#8113) and comes back with a rollback. Read-your-own-writes covers by-id reads and targeted mutations too, and this needs help from the store rather than falling out of the shared session: inside a unit a `findById` resolves through a flushed HQL query, not `session.find` — a just-persisted `IDENTITY` dynamic-map entity, once any later write in the block has flushed the session, is NOT returned by a subsequent `session.find` on its id (it comes back `null`), and a targeted `updateProperty`/`updateProperties` flushes the block's pending inserts before its `update … where id` runs. Without both, a generated document's synchronous total recompute (reload the header, sum the lines by FK, write the totals through the targeted mutation) run inside a create-from's unit reloaded its own just-created header as `null` and gave up before summing a line, committing the zeros the header was inserted with while the identical line recomputed correctly when POSTed on its own connection (issue #7096). `JavaUnitOfWorkIT` covers the rollback, the control case without the block, and both halves of the read-your-own-writes contract (a guard re-reading its own write, and the write-then-query-then-targeted-update recompute); `IntentGeneratesItemsIT` proves the header total equals the sum of the lines end-to-end through a published create-from with `items:`.

**Manage entities ONLY through their generated `<Entity>Repository` — NEVER the generic `Store`/`Database` for entity CRUD.** The generated repository (`@Repository extends JavaRepository<T>`) is the *only* sanctioned way to load/save/update/delete a managed entity, because it carries validations, **event publishing** (the create/`-updated`/`-deleted` topics that intent triggers/reactions/rollups/notifications listen on, recorded through the transactional outbox above), the multilingual read (a `@Multilingual` entity's finds translate its `@Translatable` properties in the query, through a read-only mapping of its `<TABLE>_LANG` table that `JavaRepository` joins for the caller's language, so ordering, paging and conditions apply to the translation, #9165), and other per-entity behaviour. The generic `org.eclipse.dirigible.sdk.db.Store` (name-keyed dynamic map) and raw `Database` SQL **bypass all of that silently** and MUST NOT be used to read or mutate a managed entity. (`updateWithoutEvent` is fine — it's a deliberate repository method that keeps `super.update`'s validations/i18n and only omits the event, for workflow-driven system writes: intent SetField/Writer/trigger delegates.) The **targeted** writes are the write-back primitives a workflow should reach for instead of a full-row merge: `updateProperty`/`updateProperties` persist only the named columns (still gated by the entity's `checks:`, still refreshing a `label:`), `updateDerived` adds back the `-updated` event for recomputed totals. A generated repository routes those through its own bookkeeping (the `history:` trail as SYSTEM, the stored `label:` Name) and its declarative gates — except that `checks:` is skipped for a write touching only platform-owned columns (`ProcessId`), because recording WHICH process handles a record must not be refusable by a business gate, and for the recomputed columns of an `updateDerived` (#8443) - whose status column is not held to the entity's `lifecycle:` either (#8750) - because that write follows a child change that already committed. Consequence for a *reusable* delegate/service: it can't statically import a foreign `<Entity>Entity`, so the code that touches a specific entity must live **in that entity's project** (where it imports that project's repository); keep only entity-agnostic helpers (e.g. a number generator over its own `NumberRepository`) in a shared project. Don't make code "general" by reaching into arbitrary entities through `Store`. **A full-row `update()` never writes the system-owned columns at all** — it reloads the stored row and takes the `readOnly:`/roll-up/aggregate values from THERE, so a partial payload cannot erase them (#6689) — and since #6937 it **WARNs** when the payload carried a value of its own that is not the stored one, naming the entity, the columns and the discarded values. That warning is a *contract violation being reported*, not a hiccup: a writer that computes such a column belongs on a targeted primitive. Silence there is how a hand-written listener maintaining a costing pool through `update()` kept answering 200 for weeks while the column never moved — every step green, the derived data frozen at its created value. A payload that carries the stored value back (every ordinary form round-trip) stays silent, and a date is never reported: the form's own round-trip truncates it, so a difference there says nothing about who wrote it. **A `delete` announces the row it removed, not the caller's argument**, for the same reason and read the same way: the row is still there to be read until the removal, so the store reads it inside the deleting transaction and publishes THAT (#7146). Published the caller's way, a partial snapshot's unset columns arrived null and every reaction reading one no-oped in silence — the `abortOn` listener reads `ProcessIds` off the delete payload, so a process outlived its record on exactly the path the cascade relies on.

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

## Cross-repo effort (three repos)

- Platform: this repo, PR #6051.
- Samples: `dirigiblelabs/sample-java-{entity,listener,job,websocket,extension}-decorator` — each shows the
  styles above; the entity sample is the kitchen-sink. `JavaSampleProjectsIT` clones all five repos'
  HEAD into one workspace and publishes them together, so **merge order is load-bearing**: the
  platform PR merges first; that IT is temporarily `@Disabled` until the sample PRs land (the samples'
  old API doesn't compile against the new engine). Re-enable it after.
- Docs: `dirigible-io/dirigible-io.github.io` — `/help/develop` (incl. a "Coming from Spring Boot"
  guide) and `/sdk`.
