## How a feature reaches the running system (the synchronizer model)

Dirigible does not "deploy" projects. Files in the repository (`/registry/public/...`) are continuously reconciled into runtime state by **synchronizers**. This is the most important architectural pattern to understand before changing an engine or adding an artefact type.

Each artefact type has three collaborating pieces:

1. An **Artefact** JPA entity (`extends Artefact`, from `components/core/core-base`): the persisted projection of a file.
2. A **Synchronizer** (`extends BaseSynchronizer<A, ID>` or `MultitenantBaseSynchronizer`), registered as a Spring bean. It scans the repository for a file extension or pattern, parses the file, upserts the artefact, and reacts to the lifecycle phases `CREATE`, `UPDATE`, `DELETE`, `START` and `STOP`. The order across synchronizer types is fixed in `SynchronizersOrder`.
3. Optionally an **engine, service or endpoint** that consumes the live artefact: the Quartz scheduler for jobs, Flowable for `.bpmn`, Camel for routes, Spring MVC endpoints for `expose` declarations.

What follows from it:

- **The supported artefact types are the existing synchronizers.** Grep `extends BaseSynchronizer` and `extends MultitenantBaseSynchronizer` for the complete inventory. Among them: `Job`, `Bpmn`, `Camel`, `Listener`, `Csvim`, `DataSource`, `Table`, `View`, `Access` (security), `Expose` (URL routing), `ExtensionPoint` / `Extension`, `Proxy`, `PrintTemplate` (`.print`, which seeds the CMS) and `Migration` (`.migration`, a data migration applied once per tenant schema and recorded in that schema's `DIRIGIBLE_MIGRATIONS`). `Markdown` and `Confluence` live in `engine-wiki`, an add-on outside the default bundle.
- **A new artefact type** is a new synchronizer, an entity and usually a service, registered in the relevant `group-*` aggregator.
- **JS/TS user code is not synchronized.** `engine-javascript` loads it on demand (`JavascriptEndpoint` at `/services/js/...` and `/public/js/...`) through `DirigibleJavascriptCodeRunner`, backed by Graalium / GraalVM polyglot. The `api-*` Java modules under `components/api/` register the JS-callable APIs (`@dirigible/db`, `@dirigible/http`, and so on) in the GraalJS context. The pre-built TS/JS bundles of those APIs live in `components/api/api-modules-javascript/src/main/resources/META-INF/dirigible/modules/`.

More rules follow from the model. Each is in the file it links to: read that file before changing a synchronizer or the alter path of a table.

- **A pass runs only when something says the registry changed.** `LocalRegistryWatcher` watches `/registry/public` recursively (#7303), and a component that writes the registry outside the publisher pipeline still brackets the write with `RegistryMutationTracker`: [`synchronizers.md`](synchronizers.md).
- **A failed start records `FAILED` and is retried; `FATAL` is not a synchronizer's answer to a collaborator's failure (#7248).** In the same file: a `PARSED` definition without rows (#8873), an effect kept only in process memory (#9262), a missing script engine (#8174), and a `.bpmn` delete that never cascades (#7597).
- **A table publish never drops a column on its own (#7635), a relation column is indexed (#9488), and a wider type is applied in place while a narrower one is refused (#9274), around the views that read the column (#9875):** [`tables-and-schemas.md`](tables-and-schemas.md).
