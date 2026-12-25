## Client Java code (`engine-java` + `data-store-java`)

Client `.java` under `/registry/public/<project>/...` is synchronized by `JavaSynchronizer` and compiled in-process: one `javac` batch and one fresh `ClientClassLoader` per generation, in `JavaLoader.rebuild()`. It runs through a Spring-Boot-style **bean container** (PR [#6051](https://github.com/eclipse-dirigible/dirigible/pull/6051)).

### The container

- **Beans.** `@Component` beans take constructor, field and collection injection. `@Repository`, `@Controller` and `@Websocket` are meta-`@Component`. Reach platform services through the client-facing `Beans` facade, not the platform-internal `BeanProvider`.
- **Two never-mixed handler styles** for jobs, listeners and websockets:
  - a self-describing interface: `JobHandler.cron()`, `MessageHandler.destination()`, `WebsocketHandler.endpoint()`;
  - or a method-level annotation: `@Scheduled` / `@Listener` on a `@Component` method, or a `@Websocket` class with `@OnX` methods.

  There is no reflective by-name fallback, and the hybrid is rejected.
- **A server-rendered page is a `@Component implements PageHandler`** (`sdk.pages`). `path()` names its route, and `render(PageRequest)` answers a `PageResult`: a `*.ssr.html` page file with its data, a 404 or a redirect. `engine-pages` serves it without a user at `/public/pages/<project><path>`, with the data in the HTML. Interface style only. See [`pages-engine.md`](pages-engine.md).
- **Extension points are plain interfaces** with `@Component` contributions, consumed by `List<…>` injection or by `Extensions.find`. There is no `@Extension` and no `@ExtensionPoint`.
- **The SDK package.** All client annotations and facades live in `org.eclipse.dirigible.sdk.*` (`api-modules-java`), not in the old `engine.java.annotations.*`.
- **Errors.** Compile errors and bean-wiring errors both surface in the IDE Problems view.
- **A BPMN `JavaDelegate` is injected too, and must not be a `@Component`** (#7058): Flowable creates it, so it is never a bean. [`components/engine/engine-java/CLAUDE.md`](../../components/engine/engine-java/CLAUDE.md), "`JavaDelegate` and BPMN listeners".

### Entities and writes

- **Manage entities only through their generated `<Entity>Repository`, never through the generic `Store` or `Database`.**
  - The repository carries the validations, the event publishing through the outbox, and the read-time translation: [`components/data/data-store-java/CLAUDE.md`](../../components/data/data-store-java/CLAUDE.md).
  - The name-keyed `org.eclipse.dirigible.sdk.db.Store` and raw `Database` SQL bypass all of that without a word, and must not touch a managed entity.
  - `updateWithoutEvent` is fine: it is a deliberate repository method that keeps validations and i18n and omits only the event, for workflow-driven system writes.
  - So a reusable delegate or service that must touch a specific entity lives in that entity's project and imports its repository. Only entity-agnostic helpers belong in a shared project.
- **Several writes that only make sense together are one transaction** (#7069): wrap them in `UnitOfWork.call(() -> { ... })`. **An event carries the user and the language of the write that raised it** (#8228, #8776). Both: [`components/data/data-store-java/CLAUDE.md`](../../components/data/data-store-java/CLAUDE.md).
- **`custom/test/**` is a project's unit tests, never part of its client codebase** (#7643): they run with `mvn test` through `tests/tests-sdk`. The engine-java guide, "Tests".

### Read before changing

**Detailed guide:** [`components/engine/engine-java/CLAUDE.md`](../../components/engine/engine-java/CLAUDE.md). Read it before changing anything under `engine-java`, `data-store-java`, the `sdk.*` annotations or the `*-java` templates. It covers:

- the container and the consumers;
- the two handler styles and the no-mixing rule;
- the `JavaHandler`-as-bean path;
- controller routing, OpenAPI and `@Roles`;
- error surfacing;
- the removed internals: `RepositoryRegistry`, `RepositoryClassConsumer`, `DependencyResolver`, the reflective fallback, `@Extension`;
- the sequencing across the three repositories: the platform, `dirigiblelabs/sample-java-*` and the docs.

`data-store-java` dynamic-map persistence is in [`components/data/data-store-java/CLAUDE.md`](../../components/data/data-store-java/CLAUDE.md).
