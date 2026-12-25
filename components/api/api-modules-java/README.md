# api-modules-java

Java mirror of the `@aerokit/sdk` TypeScript/JavaScript SDK shipped from
`components/api/api-modules-javascript`. Every class under `org.eclipse.dirigible.sdk.*` delegates
to the same `components/api/api-*` Java facades the GraalJS bridge uses, so client `.java` sources
dropped under `/registry/public/<project>/...` and compiled by `components/engine/engine-java`
import the SDK the same way TS/JS code imports `@aerokit/sdk/*`:

```ts
import { Logging } from "@aerokit/sdk/log";
import { Files }   from "@aerokit/sdk/io";

const log = Logging.getLogger("demo");
log.info("file size: {}", Files.size("/users/admin/workspace/proj/foo.txt"));
```

```java
import org.eclipse.dirigible.sdk.log.Logging;
import org.eclipse.dirigible.sdk.io.Files;

var log = Logging.getLogger("demo");
log.info("file size: {}", Files.size("/users/admin/workspace/proj/foo.txt"));
```

## Module map

| TS path                              | Java class                                                     | Notes |
|--------------------------------------|----------------------------------------------------------------|-------|
| `bpm/deployer`                       | `sdk.bpm.Deployer`                                             |       |
| `bpm/process`                        | `sdk.bpm.Process`                                              | Exposes the raw Flowable `BpmProviderFlowable` via `getEngine()` for advanced cases. |
| _(none)_                             | `sdk.bpm.ProcessStamps`                                        | Java-only: reads and writes a trigger-target record's `ProcessIds` column (which processes it has started, and with which instance). No TS counterpart - the generated glue is Java. |
| `bpm/tasks`                          | `sdk.bpm.Tasks`                                                |       |
| `cache`                              | `sdk.cache.Cache`                                              |       |
| `cms/cmis`                           | `sdk.cms.Cmis`                                                 | Returns the raw Apache Chemistry `Session`. |
| `core/configurations`                | `sdk.core.Configurations`                                      | Delegates to `Configuration` (no JS facade existed). |
| `core/context`                       | `sdk.core.Context`                                             |       |
| `core/env`                           | `sdk.core.Env`                                                 |       |
| `core/globals`                       | `sdk.core.Globals`                                             |       |
| `db/database` + `db/sequence` + `db/query` + `db/insert` + `db/update` + `db/sql` + `db/procedure` | `sdk.db.Database` | One static facade with the full `DatabaseFacade` surface. The user and schema DDL on it is **Java-only** - `createUser`, `setUserPassword`, `dropUser`, `existsUser`, `createSchema`, `dropSchema`, `existsSchema`, dialect-translated like the sequence DDL beside it, with no TS counterpart. `existsUser` is implemented for PostgreSQL, H2 and MSSQL and throws `SQLFeatureNotSupportedException` elsewhere. |
| `db/store`                           | `sdk.db.Store`                                                 | Dynamic-entity Hibernate store. For typed `@Entity` CRUD on client classes, resolve `JavaEntityStore` via `BeanProvider`. |
| `etcd/client`                        | `sdk.etcd.Client`                                              | Returns the raw `io.etcd.jetcd.KV`. jetcd is the `api-etcd-client` add-on (`<type>pom</type>`); without it: `EtcdNotAvailableException`. |
| `extensions/extensions`              | `sdk.extensions.Extensions`                                    | Java callers should prefer `List<...>` collection injection or `Extensions.find(Class<T>)`; see "Extension points" below. |
| `git/client`                         | `sdk.git.Git`                                                  |       |
| `http/client`                        | `sdk.http.HttpClient`                                          | Options passed as JSON, same shape as TS. |
| `http/client-async`                  | `sdk.http.HttpAsyncClient`                                     | The `HttpClient` calls, each on a virtual thread of its own, returning a `CompletableFuture<String>` of the same response document instead of taking callback strings. The call sees the caller's configuration (proxy settings included); continuations carry neither the caller's tenant nor its user, so do tenant-scoped work after `join()`. `java.net.http.HttpClient.sendAsync` works too, without the platform's proxy settings. |
| `http/request`                       | `sdk.http.Request`                                             |       |
| `http/response`                      | `sdk.http.Response`                                            |       |
| `http/session`                       | `sdk.http.Session`                                             |       |
| `http/upload`                        | `sdk.http.Upload`                                              |       |
| `http/utils`                         | `sdk.http.HttpUtils`                                           |       |
| `indexing/searcher`                  | `sdk.indexing.Searcher`                                        |       |
| `indexing/writer`                    | `sdk.indexing.Writer`                                          |       |
| `integrations/integrations`          | `sdk.integrations.Integrations`                                | Empty placeholder — Camel `Processor` users work with `Exchange` directly. |
| `io/bytes`                           | `sdk.io.Bytes`                                                 |       |
| `io/files`                           | `sdk.io.Files`                                                 |       |
| `io/image`                           | `sdk.io.Image`                                                 |       |
| `io/streams`                         | `sdk.io.Streams`                                               |       |
| `io/zip`                             | `sdk.io.Zip`                                                   |       |
| `job/scheduler`                      | `sdk.job.Scheduler`                                            | `list`, `getJob` (JSON), `enable`, `disable`, `trigger` (with the parameters the job declares) and `log` / `error` / `warn` / `info` to a job's execution log. Job creation is annotation-driven; see "Decorators" below. A `.job` descriptor with `"engine": "java"` runs the bean method its `"handler": "<fqn>#<method>"` names; a method declaring a `Map<String, String>` receives the declared parameters. |
| `junit`                              | `sdk.junit.Assert`                                             | Plain `AssertionError`s; use real JUnit 5 in test sources. |
| `log/logging`                        | `sdk.log.Logging` + `sdk.log.Logger`                           |       |
| `mail/client`                        | `sdk.mail.Mail`                                                |       |
| _(none)_                             | `sdk.mcp.Tool`                                                 | Java-only: on a `@Get` method of a `@Controller`, offers the operation to AI assistants as a tool of the application at `/services/mcp/<project>`, and at `/services/mcp`, the endpoint of every application, as `<project>__<name>` (Model Context Protocol). The value is the description the model chooses the tool by; `name` defaults to `<ClassName>_<methodName>`; `title` is what a person reads for the tool and defaults to the name written as words (`find_customers` is "Find customers"), followed by the project at `/services/mcp`. The path and query parameters are the arguments, and a call runs as the signed-in user, held to the operation's `@Roles` and the project's access constraints as the REST call is. |
| `messaging/producer`                 | `sdk.messaging.Producer`                                       |       |
| `messaging/consumer`                 | `sdk.messaging.Consumer`                                       |       |
| `mongodb/client`                     | `sdk.mongodb.Client`                                           | Returns the raw `com.mongodb.client.MongoClient`. |
| `net/websockets`                     | `sdk.net.Websockets`                                           | The handler is a Java `sdk.net.WebsocketClientHandler` or the registry path of a handler script. |
| `net/soap`                           | `sdk.net.Soap`                                                 | Implemented directly against `jakarta.xml.soap`. |
| _(none)_                             | `sdk.pages.PageHandler` + `PageRequest` / `PageResult` / `SitemapContributor` | Java-only: a page rendered on the server with its data and served without a user at `/public/pages/<project><path>`, so a search engine can index it. See "Handler styles" below. |
| `pdf/pdf`                            | `sdk.pdf.Pdf`                                                  |       |
| `platform/command`                   | `sdk.platform.Command`                                         |       |
| `platform/engines`                   | `sdk.platform.Engine`                                          |       |
| `platform/lifecycle`                 | `sdk.platform.Lifecycle`                                       |       |
| `platform/os`                        | `sdk.platform.Os`                                              | Implemented against `Runtime` / system properties. |
| `platform/problems`                  | `sdk.platform.Problems`                                        |       |
| `platform/registry`                  | `sdk.platform.Registry`                                        |       |
| `platform/repository`                | `sdk.platform.Repository`                                      |       |
| `platform/workspace`                 | `sdk.platform.Workspace`                                       | Returns the platform `Workspace` / `File` domain objects directly. |
| `qldb`                               | `sdk.qldb.Qldb`                                                | `open(ledger, table)` returns the platform `QLDBRepository`. The driver is the `api-qldb-driver` add-on (`<type>pom</type>`); without it: `QldbNotAvailableException`. |
| `rabbitmq/producer`                  | `sdk.rabbitmq.Producer`                                        |       |
| `rabbitmq/consumer`                  | `sdk.rabbitmq.Consumer`                                        | The handler is a Java `sdk.rabbitmq.MessageHandler` or the registry path of a handler script. |
| `redis/client`                       | `sdk.redis.Client`                                             | Returns the raw `redis.clients.jedis.Jedis`. |
| `security/oauth`                     | `sdk.security.OAuthClient`                                     | `getToken()` returns the token endpoint's JSON response. The credentials are form-encoded once, as RFC 6749 specifies. |
| `security/tenants`                   | `sdk.security.Tenants`                                         | Returns the platform's `CrossTenantRunner.GrantedTenant` / `CrossTenantResult` records. Token-groups tenant resolution only; check `isAvailable()` first. |
| `security/user`                      | `sdk.security.User`                                            |       |
| `template/engines`                   | `sdk.template.TemplateEngines`                                 |       |
| `utils/alphanumeric`                 | `sdk.utils.Alphanumeric`                                       | `SecureRandom`-backed. |
| `utils/base64`                       | `sdk.utils.Base64`                                             | A `String` argument is text, encoded as UTF-8 bytes (as in the TS module). |
| `utils/converter`                    | `sdk.utils.Converter`                                          | Jackson-backed JSON helpers. |
| `utils/digest`                       | `sdk.utils.Digest`                                             | A `String` argument is text, encoded as UTF-8 bytes (as in the TS module). |
| `utils/escape`                       | `sdk.utils.Escape`                                             |       |
| `utils/hex`                          | `sdk.utils.Hex`                                                | A `String` argument is text, encoded as UTF-8 bytes (as in the TS module). |
| `utils/qrcode`                       | `sdk.utils.QrCode`                                             |       |
| `utils/url`                          | `sdk.utils.Url`                                                | Named `Url` to avoid clashing with `java.net.URL`. |
| `utils/utf8`                         | `sdk.utils.Utf8`                                               |       |
| `utils/uuid`                         | `sdk.utils.Uuid`                                               |       |
| `utils/xml`                          | `sdk.utils.Xml`                                                |       |

## Annotations

The annotations that used to live in `org.eclipse.dirigible.engine.java.annotations.*` now ship
from this module so the SDK surface — facades **and** decorators — has a single root
(`org.eclipse.dirigible.sdk.*`). The mapping:

| TS decorator                              | Java annotation                                                                  |
|-------------------------------------------|----------------------------------------------------------------------------------|
| `http/decorators#Controller`              | `org.eclipse.dirigible.sdk.http.Controller`                                      |
| `http/decorators#Get / Post / Put / Patch / Delete` | `org.eclipse.dirigible.sdk.http.{Get, Post, Put, Patch, Delete}`       |
| `http/decorators#Body / PathParam / QueryParam / Context` | `org.eclipse.dirigible.sdk.http.{Body, PathParam, QueryParam, Context}` |
| `security/decorators#Roles`               | `org.eclipse.dirigible.sdk.security.Roles`                                       |
| `db/decorators#Entity / Table / Column / Id` | `org.eclipse.dirigible.sdk.db.{Entity, Table, Column, Id}`                    |
| `db/decorators#Generated / GenerationType` | `org.eclipse.dirigible.sdk.db.{GeneratedValue, GenerationType}`                 |
| `db/decorators#CreatedAt / UpdatedAt / CreatedBy / UpdatedBy / Transient` | `org.eclipse.dirigible.sdk.db.{CreatedAt, UpdatedAt, CreatedBy, UpdatedBy, Transient}` |
| `Documentation` (cross-cutting)            | `org.eclipse.dirigible.sdk.platform.Documentation`                              |
| `component/decorators#Component / Inject / Repository` | `org.eclipse.dirigible.sdk.component.{Component, Inject, Repository}`  |
| `job/decorators#Scheduled`                 | `org.eclipse.dirigible.sdk.job.Scheduled`                                       |
| `net/decorators#Websocket`                 | `org.eclipse.dirigible.sdk.net.Websocket`                                       |
| `extensions/decorators#Extension`          | _(none — a contribution is a `@Component` implementing the extension-point interface; see "Extension points")_ |
| Message listeners                          | `org.eclipse.dirigible.sdk.messaging.{Listener, ListenerKind}`                  |

Existing import statements that used the old `org.eclipse.dirigible.engine.java.annotations.*`
paths have been migrated across the codebase (engine-java consumers, data-store-java consumers,
IT fixtures, IDE snippets, `EntityController.java.template` and the DAO templates).

## Dependency injection & beans

Client Java runs in a small IoC container, one generation per `ClientClassLoader` rebuild (see
`engine-java`'s `ComponentContainer`). Any class (meta-)annotated with
`org.eclipse.dirigible.sdk.component.Component` is a singleton bean — `@Repository`, `@Controller`
and `@Websocket` are meta-annotated with `@Component`, so they are beans too. Beans are named by
Spring's convention (decapitalized simple class name, or `@Component("name")`).

Beans are wired by:

* **constructor injection** (preferred, testable) — declare collaborators as constructor parameters;
  with several constructors annotate one with `@Inject`;
* **field injection** — `@Inject` on a field (backward compatible);
* **collection injection** — a `List<T>` / `Collection<T>` / `Set<T>` injection point receives every
  bean assignable to `T`. This is the Spring-style way to consume all implementations of an
  interface (see "Extension points" below).

`@PostConstruct` / `@PreDestroy` (`jakarta.annotation`) run on bean creation / generation teardown.
To reach a *platform* service from client code use `org.eclipse.dirigible.sdk.component.Beans`
(`get(Class)`, `get(name, Class)`, `getAll(Class)`) — the client-facing counterpart to the
platform-internal `BeanProvider`, which client code should not use directly.

## Handler styles — strong interface OR method-level annotation

The runtime-callback components — jobs, listeners, websockets — offer exactly **two** styles, like
Spring. A given `@Component` class uses one or the other, **never both** (the engine rejects a class
that mixes them). There is no reflective by-name fallback.

**1. Self-describing interface** — a `@Component` bean implements the typed interface, which carries
both the callback shape *and* the binding (so no `@Scheduled`/`@Listener`/`@Websocket` annotation).
This is like implementing `org.quartz.Job` / `jakarta.jms.MessageListener` / `TextWebSocketHandler`:

| Interface | Binding method(s) | Callback(s) |
|---|---|---|
| `org.eclipse.dirigible.sdk.job.JobHandler` | `String cron()` | `void run()` |
| `org.eclipse.dirigible.sdk.pages.PageHandler` | `String path()` | `PageResult render(PageRequest)` |
| `org.eclipse.dirigible.sdk.messaging.MessageHandler` | `String destination()`, `default ListenerKind kind()` | `void onMessage(String)`, `default void onError(String)` |
| `org.eclipse.dirigible.sdk.net.WebsocketHandler` | `String endpoint()` | 4 lifecycle methods, all `default` no-op |

```java
@Component
public class ChatHandler implements WebsocketHandler {
    public String endpoint() { return "java-chat"; }
    @Override public void onMessage(String text, String from) { ... }
}
```

**2. Method-level annotation** — Spring `@Scheduled` / `@JmsListener` style:
- `@Scheduled(expression = …)` on a public no-arg method of a `@Component`;
- `@Listener(name = …, kind = …)` on a public `void m(String)` method of a `@Component`;
- websockets keep a `@Websocket(endpoint = …)` class (the endpoint has no method-level home, like
  Jakarta `@ServerEndpoint`) with `@OnOpen`/`@OnMessage`/`@OnError`/`@OnClose` methods.

```java
@Component
public class Orders {
    @Listener(name = "orders-new", kind = ListenerKind.QUEUE)
    public void onOrder(String message) { ... }
}
```

The `dirigiblelabs/sample-java-{job,listener,websocket}-decorator` samples each demonstrate both
styles end-to-end.

A server-rendered page has the interface style only. A `PageHandler` names the route of a page of its
project's site and answers each request with a `PageResult` - a `*.ssr.html` page file and the data it
is filled with on the server, or a 404, a 410 or a redirect - and the page is served without a user at
`/public/pages/<project><path>`, complete, so a search engine can index it:

```java
@Component
public class ProductPage implements PageHandler {
    private final Catalog catalog;
    public ProductPage(Catalog catalog) { this.catalog = catalog; }

    public String path() { return "/product/{slug}"; }

    public PageResult render(PageRequest request) {
        return catalog.findBySlug(request.pathParam("slug"))
                      .map(product -> PageResult.view("pages/product.ssr.html").with("product", product))
                      .orElseGet(PageResult::notFound);
    }
}
```

A handler that also implements `SitemapContributor` decides its own entries of the site's
`sitemap.xml`. The page files, their tags and helpers, and the configuration of a site's public address
are described in `.claude/docs/pages-engine.md`.

## Extension points

There is no dedicated extension annotation. An extension point is just an interface; a contribution
is a `@Component` bean that implements it (its `@Component` name is the contribution name):

```java
public interface OrderProcessor {
    void process(Order order);
}

@Component("fast")
public class FastOrderProcessor implements OrderProcessor {
    public void process(Order order) { ... }
}
```

Consume them with **collection injection** — the Spring-style way to get all implementations:

```java
@Component
public class Orders {
    private final List<OrderProcessor> processors;
    public Orders(List<OrderProcessor> processors) { this.processors = processors; }
}
```

Outside an injection point, `Extensions.find(OrderProcessor.class)` returns the same beans:

```java
for (OrderProcessor processor : Extensions.find(OrderProcessor.class)) {
    processor.process(order);
}
```

Cross-runtime extension points (where TS / JS modules contribute to the same logical point) are not
expressible as a Java interface — a JS module cannot satisfy a Java contract. Use the TypeScript
`@Extension` decorator for those; the legacy string-keyed `Extensions.getExtensions(String)` lookup
remains available to enumerate JS contributions.

## DAO / ORM / Repository builders

The TS modules `db/dao`, `db/orm`, `db/repository`, `db/translator`, `mongodb/dao` are pure-TS
sugar over decorators. The Java equivalent is `@Repository` on a client class plus
`JavaEntityStore` (see `components/data/data-store-java/README` and the
`dirigiblelabs/sample-java-entity-decorators` sample project). The Dirigible client-Java
convention is `@Inject CountryRepository` inside a `@Controller`.

## What is intentionally not mirrored

* `http/rs/resource` — the JAX-RS-like builder is replaced by `@Controller` + `@Get/@Post/...`
  routing in `engine-java`.
* `bpm/tracer`, `bpm/values` — `Tracer` is sugar over `Logger`; in Java just use
  `sdk.log.Logging` directly. `Values` is a JSON encoder for variable passing — `Converter` and
  `Bpm.set/getVariable` cover the same ground.
* `component/decorators` — see the decorators table above.
* `utils/jsonpath` — bring in `com.jayway.jsonpath:json-path` directly when needed (the dirigible
  fat jar already exposes it).

## Module wiring

Pulled into the runnable jar transitively from `components/group/group-api` (so any deployment
that uses the standard API group gets the Java SDK without extra configuration). `engine-java`
declares an explicit compile dependency so the SDK classes — both facades and annotations — are
on the classpath that `javac` sees when synchronizing client `.java` files. See
`JavaSynchronizer#finishing` and `ClassPathIndex` for how the platform classpath is wired into
the in-process compiler.

### Why `components/core/core-java` exists

The SDK module depends on `api-bpm` (so `sdk.bpm.*` calls `BpmFacade` directly), and `api-bpm`
depends on `engine-bpm-flowable`. If `engine-bpm-flowable` also depended on the full
`engine-java`, the graph would close into a cycle the moment `engine-java` started using SDK
annotations: `engine-java → api-modules-java → api-bpm → engine-bpm-flowable → engine-java`.

The fix is to extract the only pieces `engine-bpm-flowable` actually needs from
`engine-java`'s runtime package — `ClientClassLoader` and `ClientClassLoaderHolder` — into a
small leaf module, `components/core/core-java`. `engine-bpm-flowable` now depends on that
module instead of the full engine. `engine-java` also depends on `core-java`, but the two
no longer share a dependency cycle.
