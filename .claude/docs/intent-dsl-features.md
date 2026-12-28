## Intent DSL features (on-demand reference)

Loaded on demand, not on every session: read the file of a construct before changing it in `engine-intent`, its generators or the templates it drives.

Each file opens with a contents list and has up to three parts:

- **Key semantics**: how the engine reads each key.
- **Feature notes**: what the construct does, why it exists and the trap it closes.
- **From the done log**: earlier notes on the same construct.

The engine itself (architecture, generators, the assistants, glue) is described in [`components/engine/engine-intent/CLAUDE.md`](../../components/engine/engine-intent/CLAUDE.md) and the files beside it. The permission gates a `can:` token becomes are in that guide's [`docs/generators.md`](../../components/engine/engine-intent/docs/generators.md).

| File | Constructs and keys |
| --- | --- |
| [`intent-dsl/models.md`](intent-dsl/models.md) | multi-model projects, `uses:` and `optional: true`, unknown-key validation, perspectives, `kind: setting`, `systemWritten:`, the intent's `name:` and table prefix, `.settings` |
| [`intent-dsl/keys.md`](intent-dsl/keys.md) | integer primary keys, `generated:`, `uuid`, entity-level (also over one to-one relation: one shop per company) and field-level `unique:`, `ignoreCase`, `single:` |
| [`intent-dsl/fields.md`](intent-dsl/fields.md) | `label:`, `countryLabels:`, boolean `labels:`, `format:` (`email`, `iban`, `url`), `pattern:`, `patternMessage:`, `normalize:`, `month` / `week`, `roundTo:`, `emptyText:`, `defaultValue:`, `fixedAfterCreate:` on a field |
| [`intent-dsl/relations.md`](intent-dsl/relations.md) | `composition:`, `manyToMany`, `subset`, `where:`, `pickable:`, `show:`, `init:` (a seed, `{ flag }`, `{ from, valueFrom }`), `tree:`, `hierarchy:` / `leafOnly:`, `related:`, `readOnly:` and `fixedAfterCreate:` on a relation, `fixedWhenReferenced:` |
| [`intent-dsl/deletes.md`](intent-dsl/deletes.md) | `whenMasterDeleted:`, `whenTargetDeleted:`, the refusal of a write that names a missing record |
| [`intent-dsl/derived-values.md`](intent-dsl/derived-values.md) | `resolves:`, `follows:`, `dependsOn:` (one trigger, or a list on a relation, #9619), calculated-field actions and entity `imports:` |
| [`intent-dsl/numbering.md`](intent-dsl/numbering.md) | `number:`, `per:`, the `.numbers` artefact, `transitions[].stamp: number` |
| [`intent-dsl/lifecycle.md`](intent-dsl/lifecycle.md) | `lifecycle:`, `transitions:`, `prompt:`, `personal:`, `stampOn:`, the status column a flow writes |
| [`intent-dsl/periods.md`](intent-dsl/periods.md) | `period:`, `immutableInPeriod:`, `immutableWhen:` / `immutable:` |
| [`intent-dsl/checks.md`](intent-dsl/checks.md) | `checks:` of kind `compare`, `exists`, `notExists` (and its `having:`), `agree`, `guard`; check messages with `{field}` |
| [`intent-dsl/checks-conditional.md`](intent-dsl/checks-conditional.md) | `requiredWhen`, `whenAnyItem:`, `forbidWhen`, `verbs:`, `visibleWhen:` |
| [`intent-dsl/warnings.md`](intent-dsl/warnings.md) | `severity: warn`, `duplicate`, `itemsCompare`, `except:`, `among:`, warning codes and `id:` |
| [`intent-dsl/rollups.md`](intent-dsl/rollups.md) | `rollups:`, `where:`, `guardAt`, `enforce:`, `capacity:` / `balance:`, targeted derived writes, re-parenting |
| [`intent-dsl/create-from.md`](intent-dsl/create-from.md) | `generates`, `items:` (`where:`, `refuse:`, `backLink:`, `fromReport:`), `fromStatus:`, `when:` / `whenMessage:`, `prompt:`, `link:`, `map:`, `sourceStatusOnRetire:`, the create-from dialog |
| [`intent-dsl/create-from-events.md`](intent-dsl/create-from-events.md) | `generates` with `event:`, `mode: append`, the run that names no source |
| [`intent-dsl/copies.md`](intent-dsl/copies.md) | `duplicable:`, `createItems:`, `reversals:` |
| [`intent-dsl/postings.md`](intent-dsl/postings.md) | `postings:`, a posting item's `when:`, amended and deleted sources, closed periods, settlements |
| [`intent-dsl/schedules.md`](intent-dsl/schedules.md) | `schedules:`, `generate.unique:`, `batch:`, `children[].where` / `onRefused`, `delegate:`, the cron expression |
| [`intent-dsl/process-steps.md`](intent-dsl/process-steps.md) | `decision`, `setField`, `clearField`, `setRelationField`, `set:`, `delegate`, `wait`, `parallel`, `kind: forEach`, `retry:` / `onError:`, resolvers |
| [`intent-dsl/process-triggers.md`](intent-dsl/process-triggers.md) | `trigger:`, the `ProcessId` stamp, `abortOn:`, `whenDeleted:`, the business key |
| [`intent-dsl/user-tasks.md`](intent-dsl/user-tasks.md) | `assignee:`, candidates, `onClaim` / `onUnclaim`, `stamp: { by, at }`, `forEach:` / `completeWhen:`, `timeout:` / `expire:`, `endOn:`, `forms[]`, `editable` |
| [`intent-dsl/notify.md`](intent-dsl/notify.md) | `notify:`, `attach:`, `outcome:` / `onNotifyFailed`, `cc:` / `bcc:`, `mailLayouts:`, links in a mail, the language of a mail |
| [`intent-dsl/events.md`](intent-dsl/events.md) | the glue event axis (`onStepReached`, `onStepCompleted`), `phases:` / `onPhase`, `webhooks:` |
| [`intent-dsl/reports.md`](intent-dsl/reports.md) | `reports[]`: `parameters`, `scope:` and `stage:`, `measures`, `drill`, `period`, `orderBy`, `having` / `notExists`, cross-model columns |
| [`intent-dsl/reports-accounting.md`](intent-dsl/reports-accounting.md) | `kind: balance`, `statement`, `ledger`, `cashAccounts:`, `aging`, `union` |
| [`intent-dsl/views.md`](intent-dsl/views.md) | `view:`, `list:`, `order:`, `orderBy:`, `placement:`, `subtitle:`, `banners:`, `refresh:`, `slots:`, `widget` / `widgets:`, branding |
| [`intent-dsl/permissions.md`](intent-dsl/permissions.md) | `permissions.can`, `visibleTo:`, `identity` / `personal` / `sensitive`, `members:`, `owner: true`, `systemProperties.processId.visibleTo` |
| [`intent-dsl/imports-exports.md`](intent-dsl/imports-exports.md) | `imports:`, `exports:`, `captures:` |
| [`intent-dsl/print.md`](intent-dsl/print.md) | `fileName:`, print templates, the one-hop reach of a print, the stored Snapshot, `audit: true` on a print |
| [`intent-dsl/actions.md`](intent-dsl/actions.md) | `call:`, `description:`, `submit:`, `multiselect`, `default:`, `destructive: true`, dialog inputs |
| [`intent-dsl/sharing.md`](intent-dsl/sharing.md) | `share:`, `{shareUrl}`, `expiry:`, `serves:` |
| [`intent-dsl/tools.md`](intent-dsl/tools.md) | `tools:`, `aggregate:`, `create:` / `update:` proposals |
| [`intent-dsl/translations.md`](intent-dsl/translations.md) | `multilingual: true`, `languages:`, `language:` on a seed, catalog messages, refusals from the catalog |
| [`intent-dsl/storage.md`](intent-dsl/storage.md) | `renamedFrom:` / `dropped:`, relation indexes, defaults on update, system-owned columns, `history: true` |

Add a new construct to the file of its family, and its opening to that file's contents list. A file stays under 60,000 characters, so that one read returns it whole: start a new family file when one grows past that. `intent-layer.md` and the engine guide stay overviews.
