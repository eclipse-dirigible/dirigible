# engine-java: behaviour consumers

Part of the [`engine-java` guide](../CLAUDE.md).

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
