## Project

Eclipse Dirigible — a high-productivity application platform (hpaPaaS). The runtime is a single Spring Boot fat jar that bundles an in-browser IDE plus execution engines (GraalJS, Flowable BPM, Camel, Quartz, Lucene, CMS, OData, etc.). It supports "In-System Programming": users develop and modify the running system through the browser. The shipped artifact is `build/application/target/dirigible-application-*-executable.jar`; the entry point is `org.eclipse.dirigible.DirigibleApplication` (`build/application/src/main/java/org/eclipse/dirigible/DirigibleApplication.java`).

## Prerequisites

- Java JDK 21 (project compiles to Java 21; CI builds/tests run on Corretto 25, the JDK the Docker images ship; bytecode target stays 21)
- Maven 3.9.x (3.9 is the minimum: `exec-maven-plugin` 3.7.0 refuses 3.8; the release workflow pins 3.9.16 because 3.10 breaks the Central publishing, #7813)
- Node.js 22.x with global installs of `typescript` and `esbuild` (frontend WebJars are transpiled/bundled at build time)
- `ttyd` (only required at runtime for the in-IDE terminal on port 9000, and for integration tests)

## Build

The whole project is a multi-module Maven build at the root. The Maven coordinates are `org.eclipse.dirigible:dirigible-parent` (currently `14.0.0-SNAPSHOT`).

| Goal                                | Command                                                            |
| ----------------------------------- | ------------------------------------------------------------------ |
| Full build with all unit tests      | `mvn clean install`                                                |
| Fast build (no tests/javadoc/license/format) | `mvn -T 1C clean install -P quick-build`                  |
| Unit tests only (no ITs)            | `mvn clean install -P unit-tests`                                  |
| Run unit + integration tests        | `mvn clean install -P tests`                                       |
| Integration tests only              | `mvn clean install -P integration-tests -D selenide.headless=true` |
| A specific IT (comma-separated)     | `mvn clean install -P integration-tests -Dit.test="CsvimIT,CreateNewProjectIT" -D selenide.headless=true` |
| A specific unit test (single module) | `mvn -pl <module-path> -am test -Dtest=ClassName#method`          |
| Format Java code                    | `mvn formatter:format` (or `-P format`)                            |
| Validate formatting (what CI runs)  | `mvn -T 1C formatter:validate`                                     |
| Static analysis                     | `mvn clean install -P spotbugs`                                    |
| Coverage report (JaCoCo)            | `mvn clean -B package -P coverage`                                 |
| Update license headers              | `mvn license:format -P license -DskipExistingHeaders=false`        |

The Java formatter profile is `dirigible-formatter.xml` at the repo root. CI fails the build on a formatter violation, so run `mvn formatter:format` before pushing, or rely on the IDE save action configured per `CONTRIBUTING.md`. The rule is in [`conventions.md`](conventions.md).

Tests follow Maven's surefire/failsafe split: `*Test` runs under surefire (unit) and `*IT` under failsafe (integration). The integration tests are Selenide-based UI tests in `tests/tests-integrations/src/main/java/.../tests/`. The `integration-tests` build profile disables surefire and runs only failsafe.

## Run

After a build:

```
java -jar build/application/target/dirigible-application-*-executable.jar
```

UI at `http://localhost:8080`, default credentials `admin`/`admin`. Useful URLs on the same port:

- `/` — redirects to the home page (default `services/web/home/`, configurable via `DIRIGIBLE_HOME_URL`)
- `/swagger-ui/index.html`, `/api-docs` — OpenAPI / Swagger UI for built-in REST endpoints
- `/actuator/health/readiness`, `/actuator/health/liveness` — health probes (also what the CI DAST job polls)
- `/services/...` — secured Spring-side endpoints (see `BaseEndpoint.PREFIX_ENDPOINT_*`)
- `/public/...` — unauthenticated counterpart
- `/services/js/<project>/<file>.{js,mjs,ts}` — execute a JS/TS file from the user repository (the same path under `/public/js/` is the unauthenticated variant)
- `/odata/v2/...` — OData services (CXF base path)
- `/websockets/...` — WebSocket endpoints

Defaults, and how to change them:

- **Database:** file-backed H2 at `jdbc:h2:file:./target/dirigible/h2/DefaultDB;LOCK_TIMEOUT=10000`, defined in `components/data/data-sources/src/main/resources/META-INF/dirigible/datasources/DefaultDB.datasource`. Switch by exporting `DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER/URL/USERNAME/PASSWORD`. `mvn clean` is required when switching databases: the old H2 files survive otherwise.
- **Server port:** 8080, overridable through `DIRIGIBLE_SERVER_PORT`.
- **Response compression:** a JSON answer of 2 KB or more is gzipped for a client that sends `Accept-Encoding: gzip` (#9484, `application-common.properties`); `DIRIGIBLE_SERVER_COMPRESSION=false` turns it off. An unpaged list of 10 900 generated entities is 10.5 MB plain and 1.1 MB gzipped, and the gzip costs the server about 80 ms of CPU on it: it pays on a link of a few hundred Mbit/s or less and costs on a faster one. `GeneratedListPagingIT` holds it, and that such a list is one statement whatever its size.
- **Terminal:** the in-IDE terminal launches `ttyd` on 9000.
- **JavaScript debugger:** port 8081 (`DIRIGIBLE_GRAALIUM_DEBUG_PORT`), which the default edition's Dockerfile also exposes. `DIRIGIBLE_JAVASCRIPT_GRAALVM_DEBUGGER_PORT` is catalogued but read by nothing. The debugger is switched by `DIRIGIBLE_GRAALIUM_ENABLE_DEBUG`: its catalogue default is `false`, but `dirigible-commons.properties` (`commons-resources`) sets it to `true`, so it is on unless overridden.
- **Repository ("registry"):** `./target/` relative to the working directory (`DIRIGIBLE_REPOSITORY_LOCAL_ROOT_FOLDER`). Inside it, the canonical layout is `/registry/public/<project>/...` for published artefacts and `/users/<user>/workspace/<project>/...` for in-IDE workspaces (see `IRepositoryStructure`).
- **Multi-tenancy:** on by default (`DIRIGIBLE_MULTI_TENANT_MODE=true`).

For remote debugging:

```
java -agentlib:jdwp=transport=dt_socket,server=y,suspend=n,address=8000 -jar build/application/target/dirigible-application-*-executable.jar
```

## Local dev-loop automation (`.claude/` commands + script)

The repo ships Claude Code slash commands (`/dirigible-start`, `/dirigible-stop`, `/dirigible-logs`, `/dirigible-test`, `/dirigible-pr` in `.claude/commands/`) wrapping one cross-platform Node.js driver (`.claude/scripts/dirigible.mjs`) for the local build/run/log/test/PR loop. Prefer these over hand-running `mvn`/`java`. **Maintainer reference (read before changing the commands or driver): [`.claude/scripts/README.md`](../scripts/README.md)** — driver subcommands, cross-platform mechanics, the background-task log-tail rationale, and the team-wide permission whitelist in `.claude/settings.json`. The user-facing guide is the "Claude Code Commands" section of the root `README.md`.
