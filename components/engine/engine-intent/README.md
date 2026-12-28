# Intent DSL - supported constructs

One `app.intent` YAML file per project is the source of truth one altitude above the model files.
The Intent Editor (double-click any `*.intent`) parses it live and its **Generate** button writes
the model files (`.edm`/`.model`, `.bpmn`, `.form`, `.report`, `.roles`, `.csvim`, `.glue`,
`.print`, `.test`) into the workspace project; model-to-code then produces the runnable app (Java
DAO/REST + Harmonia UI). The intent is an **authoring artifact** - no synchronizer, nothing touches
the registry until normal publish.

This README is the quick index: one line + one snippet per construct. The authoritative reference
(rules, edge cases, validation messages) is
[`src/main/resources/intent-assistant-guide.md`](src/main/resources/intent-assistant-guide.md);
contributor internals live in [`CLAUDE.md`](CLAUDE.md). Enforcement- and behaviour-bearing constructs
below are covered end to end (generated token + runtime behavior where the construct has a server-side
effect) by `IntentEmissionCoverageIT`; presentation-only constructs (calendar views, `where` option
filters) are covered at the generation layer by `IntentEngineIT` and the parser / EDM unit tests.

## Index

| Construct | What it gives you |
|---|---|
| [`entities`](#entities) | tables + CRUD UI + generated Java repository/REST |
| [field/relation attributes](#field--relation-attributes) | uniqueness, layout, read-only, dropdown filtering, cascades |
| [`function`](#function--presentation-role) | explicit presentation role (Document, Setting, ...) |
| [`checks`](#checks--declarative-validations) | cross-field / cross-line validations |
| [`immutableWhen` / `immutable`](#immutablewhen--immutable---user-write-immutability) | 409 on user writes in a status / append-only snapshots |
| [`period` / `immutableInPeriod`](#period--immutableinperiod---date-based-immutability) | 409 on user writes to a record dated in a closed fiscal period |
| [`lifecycle`](#lifecycle---the-legal-status-graph) | the whole legal status graph, enforced on every status write |
| [`phases`](#phases--the-enrichment-channel) | a named moment a listener's silent enrichment announces, which a consumer can bind |
| [`hierarchy` / `leafOnly`](#hierarchy--leafonly--tree-entities) | tree entities, leaf-only references |
| [`multilingual` / `languages`](#multilingual--translated-master-data) | `_LANG` tables + read-time translation overlay |
| [calculated fields](#calculated-fields--actions) | server+UI-evaluated expressions, date functions, Java call-outs |
| [`view`](#view--calendar-range-slots) | calendar / range / slot-booking pages |
| [`uses`](#uses--cross-model-references) | reuse entities owned by another intent model |
| [`processes`](#processes--workflows) | BPM workflows with user tasks, decisions, delegates |
| [`forms`](#forms--task-ui) | task data-entry pages |
| [`actions`](#actions--custom-buttons) | developer-defined buttons opening custom pages |
| [`generates`](#generates--create-from) | one-click document-from-document cloning |
| [`postings`](#postings--source-document-to-ledger) | declarative source-document -> balanced document posting |
| [`expansions`](#expansions--child-rows-from-a-date-span) | generated child rows per day/week/month |
| [`rollups`](#rollups--denormalised-parent-totals) | counts, sums, balance + status maintenance, transitive chains |
| [`settlements`](#settlements--payment-allocation) | auto-allocation of payments across open invoices |
| [`reports`](#reports--read-only-aggregations) | aggregations, charts, dashboard tiles, balance reports |
| [`widgets`](#widgets--custom-dashboard-tiles) | custom KPI / embedded-page dashboard tiles |
| [`seeds`](#seeds--initial-data) | initial data, CSV-backed sets, translations |
| [`notifications`](#notifications--email-on-change) | email on create/update/delete |
| [`schedules`](#schedules--cron) | cron: notify or generate records per matching row |
| [`integrations`](#integrations--outbound-http) | outbound HTTP on a data change |
| [`inbound`](#inbound--webhooks-queues-and-drop-folders) | an arrival that creates records, optionally gated and mapped |
| [`outbound`](#outbound--emit-on-a-queue-or-topic) | emit a record on a queue or topic on an event |
| [`permissions`](#permissions---roles-and-gates) | roles + access gates |
| [Planned](#planned--recognised-but-not-yet-implemented) | recognised, not yet implemented |

## entities

The data model - every entity becomes a table, a generated Java repository + REST controller, and a
Harmonia page. Integer PKs only; composition is opt-in.

```yaml
entities:
  - name: Member
    icon: user
    audit: true                # adds CreatedAt/CreatedBy/UpdatedAt/UpdatedBy
    group: master-data         # nav group in the shared application shell
    fields:
      - { name: id,   type: integer, primaryKey: true, generated: true }
      - { name: name, type: string,  required: true, length: 200 }
    relations:
      - { name: loans, kind: oneToMany, to: Loan }
  - name: Loan
    fields:
      - { name: id,    type: integer, primaryKey: true, generated: true }
      - { name: dueOn, type: date }
    relations:
      - { name: member, kind: manyToOne, to: Member, composition: true }  # detail of Member
```

## Field / relation attributes

```yaml
- { name: code,  type: string, unique: true, length: 30 }              # UNIQUE constraint
- { name: uuid,  type: uuid, major: false }                            # off the list table
- { name: total, type: decimal, precision: 18, scale: 2, readOnly: true }
- { name: number, type: string, function: DocumentTitle }              # the document title/number
- { name: Currency, kind: manyToOne, to: Currency, size: 4 }           # form width (12-col grid)
- { name: Payment, kind: manyToOne, to: Payment, show: [date, number] }  # extra read-only lookup columns
- { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }  # managed badge, seeded default
# Depends-On - cascade, narrow-to-referenced, auto-populate:
- { name: City,  kind: manyToOne, to: City, dependsOn: { relation: Country, filterBy: Country } }
- { name: UoM,   kind: manyToOne, to: UoM,  dependsOn: { relation: Product, valueFrom: UoM } }
- { name: price, type: decimal,             dependsOn: { relation: Product, valueFrom: price } }
# Static option filter - e.g. only stock-tracked products:
- { name: Product, kind: manyToOne, to: Product, where: { Type: 1 } }
# Picker rule - a customer failing it is shown disabled with the message (else: hide leaves it out):
- { name: Customer, kind: manyToOne, to: Customer, pickable: { when: [registrationNumber != null], message: Registration data incomplete } }
```

Entity-level extras: `order: [Id, Product, Quantity, ...]` sequences form controls/list columns;
`duplicable: true` adds a Duplicate button on a document (clones header + items through the normal
create path), and its object form says what the copy must NOT carry over - `duplicable: { defaults: {
date: now }, reset: [due, taxEventDate] }`, where `reset` hands a field back to the entity's own
create-time rule and `defaults` writes a constant (`now` is the current moment in the field's own shape); `imports: |` injects Java import lines into the generated repository (pairs with
calculated actions); `aggregate: true` on a document master's numeric field keeps it equal to the
sum of the items' same-named field (the totals footer).

## function - presentation role

Optional and authoritative when set; inferred from structure otherwise.

```yaml
- name: ProjectTimesheet
  function: Document           # header + line items + status pill + totals
- name: EmployeeTimesheet
  function: DocumentItem       # its line items (no "*Item" naming needed)
```

Values: `Document`, `DocumentItem`, `Master`, `Detail`, `List`, `Setting` (entity);
`DocumentTitle` (field); `EntityStatus` (relation).

## checks - declarative validations

Row-level `exactlyOne`, `compare` and `requiredWhen` on every user write; document-level `itemsMin` /
`itemsSumEqual` gated on a status transition (drafting stays unconstrained; the failing transition aborts with the authored
message). A document-level check counts the document's LINES: a child flagged
`function: DocumentItem`, else the `*Item`-named child, else the sole composition child, else the
first declared. Flag the lines child explicitly on a document that owns several composition children
(payment allocations, promotions, printed snapshots).

```yaml
- name: JournalEntry
  checks:
    - { kind: itemsMin,      count: 1, status: 2, message: "An entry needs at least one line" }
    - { kind: itemsSumEqual, over: [debit, credit], status: 2, message: "Debits must equal credits" }
- name: JournalEntryItem
  checks:
    - { kind: exactlyOne, fields: [debit, credit], message: "Exactly one of debit/credit" }
- name: SalesInvoice
  checks:
    - { kind: compare, field: due, op: ge, than: date, message: "Due cannot be before the invoice date" }
    - { kind: compare, field: discountPercent, op: le, value: 100, message: "A discount cannot exceed 100%" }
- name: VacationRequest
  checks:
    # ...and the same comparison gated: a zero-day draft is fine, submitting one is not
    - { kind: compare, field: days, op: gt, value: 0, status: SUBMITTED,
        message: "A request must cover at least one working day" }
```

`compare` relates a value of the row to a second one: `op:` is `ge` / `gt` / `le` / `lt` / `eq` /
`ne`, the left operand is the entity's own field, and the right one is either another of its own
fields (`than:`) or a literal (`value:`) - exactly one of the two, since a comparison has one
right-hand side. An absent operand is not a violation - requiredness is its own declaration.

The two operands must compare: both dates, both timestamps or both numbers. A `value:` is typed the
same way by the field it is compared with - a number for a numeric field, and for a temporal one
either a **moment** (`CURRENT_DATE` / `CURRENT_TIMESTAMP` / `NOW`, with at most one signed ISO-8601
offset - the same vocabulary a schedule's `where:` carries, resolved against the clock of the write)
or a quoted ISO-8601 date / instant. Quote a temporal literal: an unquoted `2026-01-01` is a date
object to the YAML loader long before the intent sees it.

A `compare` is row-level by default - enforced on every user write, in all three generated surfaces'
controllers, as a 400 with the authored message. The optional `status:` gate is the routing, exactly
as on `requiredWhen`: with one, the comparison is enforced by the repository when the record is
persisted CARRYING that status, so the rule holds at the transition and the draft still being filled
in is not refused. A gated comparison needs the entity's `function: EntityStatus` relation.

`requiredWhen` is a value that is required only under a condition - the rule `required` cannot
express, because the value is needed for one way of handling the record and meaningless for the
others. The value may be the record's own field or a one-hop `Relation.field` (the target may be
owned by another model), and the condition is one or more `<Property> ==|!= <literal>` comparisons
over the record's own properties, ANDed:

```yaml
- name: SalesInvoice
  checks:
    # holds on every user write
    - { kind: requiredWhen, field: reference, when: "kind == 'export'",
        message: "An export needs a reference" }
    # ...or only at the status the value is finally needed at, enforced by the repository, so the
    # transition that sends the document refuses with this message
    - { kind: requiredWhen, field: Customer.email, when: "sentMethod == 1", status: SENT,
        message: "Sent Method is E-mail but the customer has no e-mail address" }
```

A condition compares a `string`, an `integer`, a `long`, a `boolean` or a to-one's key - the types
an equality is exact on. A malformed condition, or a literal that is not a value of the property's
type, is a validation error rather than a rule that silently never (or always) holds.

### severity: warn - warn and confirm instead of refusing

Every kind above refuses the write. Some rules describe a write that is legitimate and must stay
possible, where the person saving only has to be told first - a second customer with the same name
(two companies can share a registered name), an unusually large discount, a document line at price
zero. Those are **warnings** (#7466):

```yaml
- name: Customer
  checks:
    - { kind: duplicate, fields: [name], message: "A customer with this name already exists" }
    - { kind: compare, field: discount, op: le, value: 50, severity: warn, message: "A discount above 50%" }
- name: SalesInvoice
  checks:
    # asked ONCE per document save, for all the lines that break it
    - { kind: itemsCompare, field: price, op: gt, value: 0, message: "{count} line(s) at price zero" }
```

- `severity: warn` softens an ungated row-level check (`compare`, `requiredWhen`, `forbidWhen`,
  `exactlyOne`, `agree`). A gated check runs inside a workflow transition, where nobody can answer a
  question, so the two are refused together - except at the status a create-from button writes, see
  "A warning a create-from button asks" below.
- `duplicate` - another record already carries the same `fields` (own fields or to-one relations).
  A `string`/`text` field is compared ignoring case and surrounding spaces, so "ACME Ltd" is asked
  about when "Acme Ltd " exists; `{match}` in the message is the existing record's label (its `name`,
  else its id). Ungated it is always a warning; the hard version is `unique:`. With a `status:` gate
  and `among:` it refuses the move into that status instead (#7750) - see below.
  `except: ['999999999999999']` (#9195) lists the values of the check's one `string`/`text` field
  that repeat nothing - a placeholder many records share: a record carrying one is skipped like one
  with the field unset, by the warning and by the gated refusal alike. Quoted text only, compared
  ignoring case and surrounding spaces; a `duplicate` takes no `when:`.
- `itemsCompare` - on the document: every item's `field` compared with `op` to the `value` literal.
  `{count}` in the message is the number of lines that break it. Always a warning; the hard version is
  a `compare` on the items entity.

The generated repository collects the warnings a write raises (`warnings(entity)`) and the three
generated controllers hand them to `org.eclipse.dirigible.sdk.http.Warnings.requireConfirmed` before
they persist. An unconfirmed warning is answered **`428 Precondition Required`**:

```json
{ "status": 428, "errorType": "ConfirmationRequired", "message": "A customer with this name already exists",
  "warnings": [ { "code": "Customer_duplicate_name", "message": "A customer with this name already exists" } ] }
```

The caller repeats the same request with `X-Confirm-Warnings: Customer_duplicate_name` (comma-separated
for several) and the write goes through. The code of a check without an `id:` is what the check is
about (#9492), here the fields of the `duplicate`; a check whose kind names no subject (`forbidWhen`),
or that shares its subject with another check of the entity, answers its position in the `checks:`
list (`<Entity>.<kind>.<index>`), which moves when a check is added, removed or reordered. A check
declaring `id:` answers `<Entity>_<id>` (`Customer_sameName`) wherever it stands, and is confirmed by
that code only - give a warning an `id:` when a client confirms it by code. Confirmation is per code, so a warning that appears only on
the repeat is asked about again. The generated UI does this for every form and line dialog through the
shared API service: one confirm dialog listing all the warnings, then the repeat. A write with no HTTP
caller (a process step, a job) is never stopped, and each confirmation is logged with the user who
gave it.

#### A warning a create-from button asks (`severity: warn` + `status:`, #9050)

A rule about the moment a `generates:` action runs - "this month has not ended yet, invoice it
anyway?" - is a `severity: warn` check **gated on the status that action writes**:

```yaml
- name: ProjectMonth
  checks:
    - { kind: compare, field: periodEnd, op: lt, value: CURRENT_DATE, status: INVOICED, severity: warn,
        message: "This month has not ended yet - invoice it anyway?" }
generates:
  - name: generate-invoice
    from: ProjectMonth
    to: Invoice
    sourceStatus: INVOICED      # the gate of the warning above
```

`<Action>Generate.run` evaluates those warnings on the source - under its row lock, after the
`fromStatus` / `when` guards, before anything is created - and answers the same **428** until the
request confirms their codes in `X-Confirm-Warnings`; the generated button shows the confirm dialog
a save shows and repeats the click. Nothing is created, flipped or numbered by an unconfirmed click.

- Kinds: `compare` (a literal or a field of the same record), `requiredWhen`, `forbidWhen`.
- The gate must be the `sourceStatus` of a `generates:` action **of the same model, from this
  entity, with a button**; a gated warning no such button writes the status of is a validation error.
- It is asked on that click only: a save is not asked (the warning is about the move, not the
  draft), and a transition, a process step or an event-driven run writing the same status has nobody
  to ask. A gated check NOT marked `warn` keeps refusing the move as before.

**A duplicate refused at a status gate (#7750).** Two draft bills from one supplier with the same
supplier invoice number may coexist (a recurring schedule drafts with a placeholder, a clerk re-keys a
bill), but the second may not be approved while the first is approved or paid. A `duplicate` with a
`status:` gate is that refusal:

```yaml
- name: Bill
  checks:
    - { kind: duplicate, fields: [Supplier, supplierNumber], message: "Already entered: {match}" }   # the warning, at drafting
    - { kind: duplicate, fields: [Supplier, supplierNumber], status: APPROVED, among: [APPROVED, PARTIAL, PAID],
        message: "This supplier invoice number is already approved for this supplier: {match}" }
```

The generated repository runs it with the other gated checks, when the record is persisted carrying
the gate status (a transition, a workflow setter, an update): it is refused with `400` and the message
while ANOTHER row with the same values (compared as the warning compares them) holds one of `among`.
`among` is required - every default would read a status nobody named - and a row in a status it leaves
out (a cancelled bill) never counts. Every write of such an entity runs in a unit of work, and the check
locks the oldest row carrying the values before it counts, so two approvals of twins at once take turns
and only one passes. A create directly in the gate status with no earlier row carrying the values has
nothing to lock (#8815).

### Translating check messages (#7611)

A check's `message:` (and a picker rule's) is one plain string, in the module's default language.
Every message is written into the model's en-US catalog (`i18n/en-US/<model>.model.json`) under
`<model prefix>.checks.<key>`, so a language catalog (`i18n/bg-BG/<model>.model.json`) translates it
like a label - the model never carries a per-language map:

```yaml
languages: [en, bg]
entities:
  - name: Invoice
    checks:
      - id: zeroLines        # the catalog key becomes Invoice_zeroLines (else Invoice_itemsCompare_price_gt)
        kind: itemsCompare
        field: price
        op: gt
        value: 0
        message: "{count} line(s) at price zero"
```

```json
// i18n/bg-BG/app.model.json
{ "app-model": { "checks": { "Invoice_zeroLines": "{{count}} ред(а) с нулева цена" } } }
```

The generated code (`org.eclipse.dirigible.sdk.db.CheckMessages`) resolves a message for the
request's `Accept-Language`: that language's catalog, else the default text - with `{count}` /
`{match}` filled in after translation. The 400 body of a refusal and every warning of a 428 carry
`messageKey` and `messageParams` next to the resolved `message`.

## immutableWhen / immutable - user-write immutability

```yaml
- name: JournalEntry
  immutableWhen: "Status == 2"   # while Status holds seed id 2 (POSTED), REST update/delete return 409
# or, unconditionally append-only from creation:
- name: SentSnapshot
  immutable: true                # every record is read-only to user writes the moment it is created
```

`immutableWhen` requires a `function: EntityStatus` relation and takes a boolean expression over its
seed ids (terms joined with `||`). `immutable: true` is the unconditional append-only variant, mutually
exclusive with `immutableWhen`. Workflow/system writes through the repository stay possible -
corrections are flow-generated reversals, never edits.

## period / immutableInPeriod - date-based immutability

```yaml
- name: AccountingPeriod
  period:
    start: startDate
    end: endDate                       # inclusive
    closedWhen: "Status == CLOSED"     # the immutableWhen grammar; seeded names or ids
  fields:
    - { name: id,        type: integer, primaryKey: true, generated: true }
    - { name: startDate, type: date }
    - { name: endDate,   type: date }
  relations:
    - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: OPEN }

- name: JournalEntry
  immutableInPeriod: { period: AccountingPeriod, date: entryDate }
```

`immutableWhen` freezes a record for what it IS; this freezes it for WHEN it falls. Once the period
covering the named date is closed, that record can no longer be created, edited or deleted through
the REST surface (409) - including a CREATE dated inside the closed window and an update that would
MOVE a record into one. A write that moves the date - a transition's prompted answer, a workflow
setter, a system write through the repository - may neither put the record into a closed period nor
take it out of one (#9971). Every other workflow / system write stays possible: a status move, a setter
of another field, a derived total - a March invoice is still paid in April, and a correction to a
closed period is a reversal booked in an open one.

The register is an ordinary entity, so closing a period is a plain status transition (a
`transitions:` button, a `lifecycle:` edge, a workflow step) - `period:` only names the two bounds
and what CLOSED means, once, where the period lives.

A date covered by **no** period is open (periods are opened as they are needed, and an undeclared
month must not freeze what is booked into it), and a record whose date is unset falls in none. The
lock reaches a composition CHILD of a guarded master, as the status lock does, since a line write
recomputes the document's totals.

The register is an entity of the SAME model, or - with `model:` - of another model that this one
cannot `uses:` (the ledger's model uses the source documents' modules to post them, so they cannot
use it back):

```yaml
- name: CashOrder
  immutableInPeriod: { period: FiscalPeriod, model: journal, date: date }
```

`model:` is the owner model's name (its generated folder, as for a cross-model relation). Nothing of
the register is read at generation time: the register's generated repository answers as a
`PeriodRegister` (`org.eclipse.dirigible.sdk.db`), and the lock asks it at runtime by model and
name, with the same semantics - 409 on user writes, the repository's refusal on system writes. While
the owner model is not deployed, the record is not locked. A POSTING into a record locked this way is
pre-checked the same way before it writes (#8755: it waits with a warning instead of failing into
its target's refusal), and re-run when the period reopens: the register's model relays every
reopening onto `PeriodRegisters.reopenedTopic(model, register)`, which the posting's sweep binds
without naming anything of that model but its name. A `posts:` row into a period-locked target
gets the same pre-check and sweep (#8772).

## lifecycle - the legal status graph

```yaml
- name: SalesInvoice
  lifecycle:
    edges:
      - { from: DRAFT,  to: [ISSUED, CANCELLED] }
      - { from: ISSUED, to: [PAID, VOIDED] }
  relations:
    - { name: status, kind: manyToOne, to: SalesInvoiceStatus, function: EntityStatus, init: DRAFT }
```

The whole set of legal status moves, declared once. One entry per SOURCE status; either side accepts
a seeded status name or its id. The graph is always over the entity's `function: EntityStatus`
relation (so it names no column), and the nomenclature must be seeded in this model.

Enforced in the generated **repository** - the one choke point every status write passes through - so
an unmodeled move is rejected with 400 wherever it came from: the REST update, the transition
controller's targeted write, a workflow `setRelationField`, a hand-written action. With `init:`
declared, a record must also be created in that status. At authoring time the graph is what
`transitions:`, a status-setting workflow step and a check's rejection are validated against, so the
buttons and the graph cannot disagree.

## stampOn - when the record entered a status

```yaml
- name: Order
  fields:
    - { name: submittedAt, type: timestamp, stampOn: { status: SUBMITTED } }
    - { name: approvedOn,  type: date,      stampOn: { status: APPROVED } }
  relations:
    - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: SUBMITTED }
```

A `timestamp` (`Instant.now()`) or `date` (`LocalDate.now()`) field records when the record ENTERED
the status, a seeded name or id of the entity's `function: EntityStatus` relation. The generated
**repository** writes it in the same statement as the move, whoever performs it: a workflow
`setRelationField`, a `transitions:` button, a REST update, a create that lands in the status
(`init:`). A write that leaves the status where it was does not re-stamp, re-entering it records the
latest arrival, and leaving it keeps the value. A refused move (lifecycle, check, guard) stamps
nothing. The field is read-only to callers. Refused at parse: any other field type, `required: true`,
a `defaultValue` / `number:` / calculation / `aggregate:` / `dependsOn` beside it, two fields stamping
the same status, and an entity without a status relation.

## single - a flag at most one row holds

```yaml
- { name: base, type: boolean, single: true }                                 # one base currency
- { name: base, type: boolean, single: { per: Company } }                     # one default account per company
- { name: base, type: boolean, single: { per: Company, onConflict: refuse } } # 409 instead of handing over
```

The "default / base" flag every nomenclature carries. A write that sets it - a create, a REST update,
a system `updateWithoutEvent` - demotes the row that held it in the same scope (fleet-wide, or the rows
with the same `per:` relation value), through a targeted write that publishes the holder's `-updated`,
in the same unit of work as the write itself. With `onConflict: refuse` the write is answered **409**
while another row of the scope holds the flag, with a message translated through the module's catalog
like a check's. The UI is the ordinary checkbox. Refused at parse: a non-boolean field, a `per:` that is
not a `manyToOne`/`oneToOne` of the entity, an `onConflict` other than `demote`/`refuse`. Not covered: a
targeted `updateProperty(ies)` write of the flag, and two concurrent writers that each find no holder.

## phases - the enrichment channel

An enrichment a listener computes on create - a costing pool, a snapshot column, an external lookup -
has to be written back **without** an event, or it would re-fire every onUpdate consumer of a change
the user never made. So it publishes nothing at all, and a declarative consumer of the enriched value
had no moment to bind: bound to `onCreate` it races the listener (the order of two listeners on one
event is undefined) and reads the un-enriched row - a plausible journal entry posted for a null
amount, with every pipeline step green.

A phase is that write's own channel. The entity declares the moments it announces:

```yaml
entities:
  - name: StockMovement
    phases: [costed]
    fields:
      - { name: id,        type: integer, primaryKey: true, generated: true }
      - { name: costValue, type: decimal, precision: 18, scale: 2 }
```

The generated repository gains one `announce<Phase>` method per declared phase. The enriching
listener writes **through it** - the values and the notice travel in ONE targeted write, so they
commit together and nobody can observe one without the other:

```java
new StockMovementRepository().announceCosted(movement.Id, java.util.Map.of("CostValue", cost));
```

Any glue consumer then binds the phase instead of the insert:

```yaml
postings:
  - name: cogsPosting
    event: { onPhase: StockMovement, phase: costed }
    creates: JournalEntry
    backReference: StockMovement
    rule: { entity: PostingRule, match: { documentType: "Goods Issue" } }
    items:
      - { Account: rule(costOfSalesAccount), debit: "CostValue" }
      - { Account: rule(inventoryAccount),   credit: "CostValue" }
```

`onPhase` is accepted by `postings:`, `notifications:`, `integrations:`, `outbound:` and an
event-driven `generates:`; the `when:` guard stays optional there, the phase already being one moment.
A phase name is a lower-camel identifier and may not be one of the platform's own channels
(`updated` / `deleted` / `transitioned` / `rekeyed`). A consumer binding a phase the entity does not
declare fails the parse - it would otherwise bind a topic nothing publishes to and simply never fire.
A cross-model source declares its phases in its own model, so the name cannot be checked from here
(the same limit a cross-model status nomenclature has).

## hierarchy / leafOnly - tree entities

```yaml
- name: Account
  hierarchy: Parent                                        # the tree edge (self-relation)
  relations:
    - { name: Parent, kind: manyToOne, to: Account }
# elsewhere - only leaf accounts are referenceable (server-enforced):
- { name: Account, kind: manyToOne, to: Account, model: accounts, leafOnly: true }
```

A node that leaf-only references already point at cannot gain a child (#7826): the child would turn
the referenced leaf into a group with the references still on it, so a create or re-parent under it
is refused with a 400 naming the referencing records (catalog key `checks.leafReferenced`). The
referencing side contributes the count, so a leaf-only relation of another model counts too.

The list renders as a tree-table - the list's own columns, the first one indented under an expand
chevron - and as the flat table while no record has a parent, for a search or a filter, or when the
user picks Table on the toolbar toggle. Each record's row menu and its sheet offer **Add child**,
which opens the create form with the parent preset and locked; the edit form's picker re-parents.
The server rejects cycles and leaf-only references to a node with children.

A self-reference that is a tree but wants no tree-table - a task's parent task - declares the edge
alone with `tree: true` (#7988):

```yaml
- name: ProjectTask
  relations:
    - { name: Parent, kind: manyToOne, to: ProjectTask, tree: true, treeMessage: "A task cannot sit under itself" }
```

The generated repository refuses (400) a create or update whose parent is the row itself or one of
its descendants, and locks every ancestor it walks until the write commits, so two concurrent moves
(A under B, B under A) cannot both pass. A cycle already in the data ends the walk instead of looping
it. `treeMessage:` replaces the generated refusal (catalog key `checks.<Entity>_tree_<Relation>`).
`tree:` is refused on anything but an optional, non-composition `manyToOne` onto its own entity; the
`hierarchy:` edge is a tree without it.

## label - the stored display name

```yaml
- name: SalesInvoice
  label: "{number} - {date|yyyy MMMM} - {Customer.name}"
```

Generates a stored, read-only `Name` property recomputed by the repository on **every write path**
(save / update / workflow writes), so lookups, dropdowns and lists show a meaningful display name
everywhere - dropdown label resolution prefers `Name` automatically, including cross-model. Tokens
are own fields or ONE-hop to-one relation properties, `|format` applies a date pattern to temporal
values. Compose across hops by referencing the related entity's own generated label
(`{ProjectTimesheet.Name}` - e.g. "2026 July - My Project - Ivan Georgiev"). Rejected when the
entity already declares a `name` field or a token references a sensitive field.

## identity / personal / sensitive - the personal (my) surface

```yaml
- name: Employee
  identity: email              # this entity maps the logged-in user (matched by this field)
# elsewhere - the owner relation of a personal record:
- name: VacationRequest
  fields:
    - { name: dailyRate, type: decimal, sensitive: true }  # never on the personal surface
  relations:
    - { name: Employee, kind: manyToOne, to: Employee, model: employees, personal: true }
```

A `personal` owner relation makes the entity get an ADDITIONAL generated REST controller
(`<Entity>MyController`) scoped to the logged-in user: reads are filtered to the user's mapped
identity record, writes force the owner FK server-side, foreign records are a 404, and
`sensitive` fields are stripped from responses and ignored on writes. Composition children
inherit the scope through their DIRECT parent (ancestor-ownership guard). The regular (power)
controller is unaffected. One `personal` relation per entity; the target must declare
`identity` (a string field, conventionally the unique e-mail/username). No identity row mapped
to the user = an empty personal surface, never an error.

## members - one identity record per tenant member

```yaml
- name: Employee
  identity: username                     # unique: true on the field - the record is keyed on it
  members:
    create: [signIn, snapshot]           # which platform signals make the record
    set: { email: "{email}", name: "{name|email}" }
    removed: { set: { active: false } }  # a member the users snapshot reports removed - never a delete
    forget: { set: { username: "{erased}", name: "{erased}", email: null } }   # the erasure
```

Where the tenant's users come from the provisioning API, the generated `<Entity>Members` handler
makes the record of a member who signs in (`signIn`) or whom the users snapshot reports present
(`snapshot`), with the member's lower-cased e-mail in the identity field and the `set:` values
(literals, `null`, or the member facts `{email}`, `{name}`, `{name|email}`). Exactly one record per
member: an existing one is adopted and never overwritten, and an insert that loses to a concurrent
first sign-in adopts the winner. `removed:` and `forget:` write only the fields they name; nothing
is deleted. Without the provisioning API the handler is never called.

## multilingual - translated master data

```yaml
languages: [en, bg]            # the languages this module PROVIDES translations for
entities:
  - name: UoM
    kind: setting
    multilingual: true         # sibling <TABLE>_LANG table; reads overlay per Accept-Language
```

Translations are seeds with a `language:` code (below). The platform's supported set is
`DIRIGIBLE_APPLICATION_LANGUAGES`.

## Calculated fields / actions

Neutral arithmetic expressions run on the server AND preview live in the UI; date functions
included. For logic beyond an expression, a hand-written `CalculatedField` component is called out.

```yaml
- { name: net, type: decimal, calculatedOnCreate: "Quantity * Price", calculatedOnUpdate: "Quantity * Price" }
- { name: days, type: decimal, readOnly: true,
    calculatedOnCreate: "businessDaysBetween(FromDate, ToDate)" }     # also daysBetween, monthsBetween
- { name: number, type: string, calculatedActionOnCreate: SalesInvoiceNumberAction }  # + entity imports:
```

A money amount rounds to the minor units of the currency the record is stated in with `roundTo:` - a
to-one path ending in the currency's integer digits column (#8307 / #8327). Typed, calculated (evaluated
straight to those digits) and document totals alike, never to more than the column's `scale`, and to the
`scale` when the record reaches no currency:

```yaml
- { name: net, type: decimal, scale: 4, roundTo: SalesInvoice.Currency.rounding,   # JPY 3 x 333.33 -> 1000
    calculatedOnCreate: "Quantity * Price", calculatedOnUpdate: "Quantity * Price" }
```

A date follows another date plus a number of days with `follows:` (#9210) - a due date that is the
document date plus the customer's payment days. The form recomputes it when the date or the customer
changes, until the user types a date of their own; the server fills it only where it arrives empty and
never replaces a value sent. An update that leaves the date out follows a changed input too (#9709),
unless the stored date is the user's own, i.e. differs from what the stored inputs give. Days that are
calculated on the write are computed after the date, which does not see them (#9800). The days are an
integer field of the record or of a to-one's target:

```yaml
- { name: due, type: date, follows: "addDays(date, Customer.dueDays)" }
```

A to-one follows a lookup by a typed value with `follows:` on the relation (#9326) - an account's
Parent is the account whose number is the longest proper prefix of its own Number, its Category the
category keyed by the number's first digit, its Settlement Class its Parent's. Typing the number
selects them in the form before save; a record the user picks stays, and the server fills only a
relation that arrives empty. No match (or, for `lookup`, several) leaves it empty. An update that
leaves the relation out follows a changed input too (#9634), unless the stored record is the user's
own, i.e. differs from what the stored input gives. Rows an earlier version left behind their input
are not repaired: they differ from it too, so they read as the user's own pick. An input that is
calculated on the write is computed after the lookup, which does not see it (#9800):

```yaml
relations:
  - { name: Parent,          kind: manyToOne, to: Account,         follows: "longestPrefix(number)" }
  - { name: Category,        kind: manyToOne, to: Category,        follows: "lookup(id, substring(number, 1, 1))" }
  - { name: SettlementClass, kind: manyToOne, to: SettlementClass, follows: "Parent.SettlementClass" }
```

The object form names the record taken when nothing matches (#9475), a seed row of the target by id
or by name - a class that is the parent's, else None - so the relation may be `required`. Beside
`readOnly: true` the relation is derived instead of picked: the form shows it disabled and previews
it as the number is typed, and the server computes it again on every create and every update, whoever
writes, never taking a caller's value. A required one that finds no record (and names no fallback)
refuses the save with a 400 about the field it follows:

```yaml
relations:
  - { name: SettlementClass, kind: manyToOne, to: SettlementClass, required: true,
      follows: { of: Parent.SettlementClass, otherwise: None } }
  - { name: Category, kind: manyToOne, to: Category, required: true, readOnly: true,
      follows: "lookup(id, substring(number, 1, 1))" }
```

## view - calendar, range, slots

```yaml
- name: EmployeeDayAllocation
  view: calendar                                   # month/week calendar of records
  calendar: { start: day, title: note }            # start (date/timestamp) required; end/title/color optional
- name: VacationRequest
  view: range                                      # from-to bars (leave calendar)
  calendar: { start: fromDate, end: toDate }
- name: Appointment
  view: slots                                      # slot-picker booking page
  slots: { start: startTime }
```

Every `view:` on a **top-level entity** adds a page **alongside** that entity's own layout - it never
replaces it. The view becomes the entity's landing browse page (`/<Entity>`), the layout's own browse
page moves to `/<Entity>/list`, and both carry a switch to the other; create / edit / preview stay the
layout's own, so a **document master browsed on a calendar (or booked on a slot picker) still edits on
its document page** (line items, Print, inline process tasks included). Same on the personal surface:
`/my/<Entity>` is the calendar, `/my/<Entity>/list` the list.

`view: calendar` on a **composition child** renders an **embedded calendar panel inside its master's
page** (and the master's edit form) instead of the detail table: the same master-filtered rows become
events, event-click edits the child, an empty-day click creates one with the master FK and the
clicked date preset. The child keeps everything a detail has (registry, filtered controller, form
pages) - the calendar is just how its panel renders. When that child is the document's **line-items**
entity, the document's items **pane** is the calendar (see below); `range` works the same way.

`view: slots` works the same way: the picker is how a booking is CREATED (pick a free slot → the
layout's create page, prefilled with the chosen datetime), and the list / document page is how it is
worked with afterwards - an author needs both, so the picker is additional too.

## generate children - collection-driven scheduled generation

```yaml
schedules:
  - name: monthly-project-timesheets
    cron: "0 0 2 1 * *"
    entity: Project
    generate:
      to: ProjectTimesheet
      children:
        - to: EmployeeTimesheet
          parent: ProjectTimesheet
          forEach: { entity: EmployeeProjectAssignment, match: { Project: id } }
          map: { Employee: Employee }
          children:
            - to: EmployeeDayAllocation
              parent: EmployeeTimesheet
              forEach: { days: workingDays }
              dayField: day
              defaults: { hours: 8 }
```

A scheduled generation may create CHILD rows under each generated record: one per matching row of
a LOCAL collection entity (`forEach: {entity, match}`) or one per working day (Mon-Fri) of the
month the job runs in (`forEach: {days: workingDays}` + `dayField`). `parent:` names the child's
to-one back to the generated record; children nest one more level (depth two). Numeric literal
defaults render as decimals. An `entity` child may narrow its rows with `where:` (the `schedules[].where`
triples, over the row's fields or one relation hop such as `Employee.active`), and `onRefused: skip`
leaves out a child the target refuses - with what it wrote beneath it - instead of rolling the whole
source row back.

## uses - cross-model references

Entities owned by another intent model are referenced read-only (a PROJECTION + FK + dropdown - no
local table/DAO). Generate leaf-first so the owner's model exists.

```yaml
uses:
  - { model: countries }
entities:
  - name: Supplier
    relations:
      - { name: Country, kind: manyToOne, to: Country, model: countries }
```

## manyToMany - the intermediate entity, materialized

An n:m is always an intermediate (link) entity - one row per link. `kind: manyToMany` writes that
entity for you:

```yaml
entities:
  - name: Order
    relations:
      - { name: products, kind: manyToMany, to: Product }        # through: OrderLine to name it
```

materializes, before validation and generation:

```yaml
  - name: OrderProduct                       # <Declaring><Target>, or the authored `through:`
    fields:
      - { name: id, type: integer, primaryKey: true, generated: true }
    relations:
      - { name: Order,   kind: manyToOne, to: Order, composition: true, required: true }
      - { name: Product, kind: manyToOne, to: Product, required: true }
```

so the link gets a real table, a detail grid under the declaring entity's page (dropdown for the
target), and can be seeded, reported on and referenced like any other entity. The target may be
cross-model (`model:`); the target-picker attributes (`where` / `show` / `major` / `size` /
`leafOnly`) travel onto the link's target relation.

**Author the intermediate entity yourself** (composition to one side + `manyToOne` to the other,
exactly as above) when the link carries **bridge fields** - a quantity, a partial `amount`, a
valid-from date - or a lifecycle of its own; then drop the `manyToMany`. Declare an n:m on **one**
side only, and note that a relation attribute describing a hand-authored to-one (`composition`,
`function`, `init`, `dependsOn`, a calculated action, `personal`, `partner`) is rejected on a
`manyToMany` rather than silently dropped.

## processes - workflows

```yaml
processes:
  - name: OrderApproval
    trigger: { onCreate: Order }
    steps:
      - { name: review,   kind: userTask, args: { assignee: manager, form: ApproveOrder } }
      - { name: decide,   kind: decision, args: { if: "action == 'approve'", then: activate, else: cancel } }
      - { name: activate, kind: serviceTask, args: { setRelationField: Status, value: 2, next: end } }
      - name: number
        kind: serviceTask
        args: { delegate: custom.orders.NumberDelegate, fields: { type: "Order" }, next: end }
      - { name: cancel,   kind: serviceTask, args: { setRelationField: Status, value: 3, next: end } }
      - { name: end,      kind: end }
```

Service-task shapes: `setField` / `clearField` / `setRelationField` (generated handlers), `call` (TS
handler, deprecated), `delegate` (a reusable hand-written client `JavaDelegate` with injected
`fields`). `clearField: <field>` is the erasure twin of `setField` - it names a `string`/`text` field
and takes no `value`, so a flow can take back a failure text it wrote earlier. `setField` on a
`timestamp` or `date` field takes only the whole value `"{now}"`, and records when the flow reached
the step (`Instant.now()` / `LocalDate.now()`): `{ setField: approvedAt, value: "{now}" }`. `{now}`
on a string field is refused, since it would store the text `{now}`.
Each of the three may name a member one hop away, through a `manyToOne`/`oneToOne` relation of the
trigger entity: `{ setRelationField: order.Status, value: APPROVED }` in an approval request's flow
moves the request's order. The write goes through the order's own repository, so its `lifecycle:`,
`stampOn` fields and history apply and its `-transitioned` event is published; the status name is a
seed of the order's nomenclature. One hop only, local targets only; a request without an order is a
logged no-op.
Decisions may test `relation.field` paths (`customer.creditLimit > 10000`) - resolvers are
generated. Tasks surface in the Inbox and inline on the record's page.

A `serviceTask` may instead SEND: `args: { notify: { to, subject, body, ... } }`. Its notify block also
takes `cc:` and `bcc:` (the forms `to:` takes) and, on every recipient key, `@var:<name>` - a process
variable an earlier step computed, declared under the process `vars:` and listed in the step's `uses:`.
A value may be a comma-separated list. The step sends when any of `to`/`cc`/`bcc` is non-blank, so it
may omit `to:`. `cc:`/`bcc:` work the same on every notify block - a transition, a schedule, a
`notifications[]` entry; `@var:` only on a process step, since nothing else runs inside an instance.

```yaml
    vars:
      - { name: approverEmails }
    steps:
      - { name: collect, kind: serviceTask, args: { delegate: custom.CollectApprovers, produces: [approverEmails], next: notify } }
      - name: notify
        kind: serviceTask
        args:
          notify: { to: "@var:approverEmails", cc: requestedBy, bcc: "@config:ARCHIVE_EMAIL", subject: "Closing {name}", body: "Done." }
          uses: [approverEmails]
          next: end
```

## forms - task UI

```yaml
forms:
  - name: ApproveOrder
    forEntity: Order
    fields: [orderDate, total, customer.name]     # fields or one-hop relation.field
    actions: [approve, reject]                    # complete the BPM task
```

## actions - custom buttons

```yaml
actions:
  - name: OpenPortal
    forEntity: Order
    scope: entity            # per-record; 'page' = whole-view toolbar
    page: /services/web/myapp/custom/portal.html
```

## generates - create-from

```yaml
generates:
  - name: invoice-from-timesheet
    from: ProjectTimesheet
    to: SalesInvoice
    uses: sales                       # model alias when the target is cross-model
    map: { Customer: Customer }
    defaults: { InvoiceDate: now }
    items: { from: ProjectTimesheetItem, to: SalesInvoiceItem, map: { Description: Description } }
    fromStatus: [2]                   # optional guard: the SOURCE statuses the action may run from
    when: "active == true"            # optional guard on the SOURCE's own values (forbidWhen grammar)
    whenMessage: "Activate the template first"   # the 409 a refused click receives
    sourceStatus: 3                   # optional completion hook: the SOURCE's EntityStatus after creation
    sourceStatusOnRetire: 2           # optional INVERSE: where the SOURCE returns when the target is retired or deleted
```

`items:` has two mutually-exclusive shapes. As an OBJECT (above) it MIRRORS each source child row
1:1. As a LIST (below, #6555) it builds COMPUTED synthetic lines whose cells are expressions over the
SOURCE record - the target's line-items child is resolved automatically:

```yaml
    items:                            # computed synthetic lines over the SOURCE record
      - name: "Services for {period}"   # string: {field} interpolation (or a source-field copy / literal)
        quantity: 1                     # numeric: a Calc arithmetic expression (PascalCase source idents)
        price: BillableAmount           #   rounded to the target field's scale (a literal is trivial)
        when: "BillableAmount != 0"     # optional guard: `<SourceField> ==|!= <number>` (Calc, null-safe)
```

A numeric cell is `Calc.eval(...)` (like posting item amounts); a to-one relation cell copies the raw
source FK (#6533 parity); a string cell interpolates / copies / literals.

Adds a button on the source view; the clone saves through the target's repository so numbering,
status init and calculated fields fire. `sourceStatus:` flips the SOURCE to the given EntityStatus
seed id once the target exists (proforma -> INVOICED) - a system write: no `-updated` re-fire, but
the source's `-transitioned` topic is published.

`fromStatus:` (#7068) guards the CLICK: the endpoint answers **409** and the button stops offering
itself unless the source stands in one of the listed statuses (seeded names or ids) - the `from:` of a
`transitions:` entry, spelled differently only because `from:` here already names the source ENTITY.
Declaring `sourceStatus:` and no `fromStatus:` IMPLIES the guard against exactly that status: a source
already standing where the completion hook put it has been generated from, and a second click used to
mint a second document (another invoice for an already-invoiced proforma, in the customer's hands). It
is refused where it cannot mean anything - a `page` scope, a source with no `function: EntityStatus`
relation, an event-only create-from (guard the moment with `event.when:`), and an allow-list that
contains the `sourceStatus` the action itself writes.

`when:` + `whenMessage:` (#7992) guard the CLICK on the source's own values where `fromStatus` reads a
status - `active == true` on an invoice template. The condition is the `forbidWhen` record-local
grammar (`==` / `!=`, an ANDed list, statuses by seeded name, `null` tests), read under the same row
lock before anything is created; a refusal is **409** with the message, and the button hides while
the condition fails on the record the page holds. Both may be declared (AND). Refused at parse
without its message (and the reverse), on a term that does not read, a `page` scope, an event-only
create-from, a cross-model source and a scheduled generation.

`event: { onTransition: <Source>, when: "Status == <status>" }` (or `onCreate`, or a process step)
mints the target with nobody clicking; the `map:` entry copying the source's key is then the
**at-most-once guard**, and a target retired into a `cancelled`/`void` `stage:` stops blocking, so the
source may be generated from again. `sourceStatusOnRetire:` is the INVERSE of the completion hook and
what makes that reissue automatic: retiring the target returns the source to the named status - one
targeted write carrying the source's `-transitioned` - so the ordinary trigger re-fires and mints the
replacement. Deleting the target returns it the same way, inside the delete's own transaction (#8977). It fires only while the source still stands at `sourceStatus` and no target of it still
counts, so a redelivered retirement is a no-op. Without it, a source flipped by `sourceStatus:` can never re-qualify and only a shared
`button: true` can reissue. It needs an `event:` to re-fire, `sourceStatus:` (a different
status), a target whose nomenclature classifies a retiring stage, `mode: once`, and - when the
source declares a `lifecycle:` - the edge back. A cross-model target (#7954) is classified in its
owner model, read off the `statusStages` its `.model` publishes: the reopen is generated in the
source's module and binds the owner project's `-transitioned` topic.

`prompt:` (#6685) declares a small input form shown before the target is created - the values the
source cannot derive (which payment, how much). Entries name fields / to-one relations of the
TARGET, so the dialog's controls are typed from the target's own definitions and its `dependsOn:`
cascades apply unchanged; required inputs are enforced in the dialog and again by the generated
controller (400). This is what makes a post-issue child (a manual payment allocation) reachable on
an **immutable** document - the panel is read-only by design, the action button is not:

```yaml
generates:
  - name: allocate-payment
    from: SalesInvoice
    to: SalesInvoiceCustomerPayment   # must be a composition child of forEntity (local, scope entity)
    map: { SalesInvoice: id, Customer: Customer }
    prompt:
      - { field: CustomerPayment, required: true }
      - { field: amount, required: true }
```

A prompted property may not also be mapped/defaulted (one writer); prompted values are set on the
target after `map`/`defaults`, and the create still goes through the target's repository, so the
ordinary `-created` event and rollups fire unchanged.

## postings - source-document to ledger

When a (usually cross-model) source document reaches a status, create ONE local document with
computed multi-line content. Idempotent via the back-reference; a missing rule/account skips (the
unposted worklist), never throws.

```yaml
postings:
  - name: salesInvoicePosting
    event: { onTransition: SalesInvoice, model: sales-invoices, when: "Status == 3" }   # or onCreate, or onPhase
    creates: JournalEntry
    backReference: SalesInvoice
    map: { entryDate: date, reason: "Sales invoice {number}" }
    rule: { entity: PostingRule, match: { documentType: "Sales Invoice" } }
    items:
      - { Account: rule(receivableAccount), debit: "Net + Vat" }
      - { Account: rule(revenueAccount),    credit: "Net" }
      - { Account: rule(vatAccount),        credit: "Vat", when: "Vat != 0" }
```

## expansions - child rows from a date span

```yaml
expansions:
  - name: installments
    from: Loan
    into: LoanInstallment
    unit: month                                     # day (default) | week | month
    between: { start: startDate, end: endDate }
    map: { dueDate: period }
    spread: { total: principal, into: amount, round: 2 }   # last row absorbs the remainder
    count: periods
```

A span change is reconciled as a diff - the missing periods are inserted, the ones that fell out of
the span are deleted, every other row is left alone; never mix hand-entered rows into an expanded
child.

## rollups - denormalised parent totals

```yaml
rollups:
  - { name: memberLoanCount, entity: Loan, via: member, field: loanCount }        # count
  - { name: invoicePaid, entity: Allocation, via: SalesInvoice, field: paid,      # sum + balance + status
      op: sum, of: amount, capacity: total, balance: balance,
      status: Status, statusWhenFull: 7, statusWhenPartial: 6 }
```

A status the roll-up sets, it also lets go of: the first move into `statusWhenFull` /
`statusWhenPartial` remembers the status it displaced in a hidden parent column (`Displaced<Status>`),
and a sum back at zero - the only allocation deleted, amended to 0 or re-parented away - restores
it, so a paid invoice returns to CONFIRMED (or to ISSUED, if it was paid straight from there) rather
than staying PAID with nothing paid. A parent that was already in `statusWhenPartial` when the sum
first moved (an asset whose default is ACTIVE) displaced nothing, so at a zero sum its `statusWhenFull`
falls back to `statusWhenPartial`: a full status never outlives the sum that produced it. A status the
roll-up did not set (a manual void of a partially paid document) is never touched.

Either seed may be left out: a roll-up naming only `statusWhenFull` (an asset fully depreciated) owns
only the full band, and one naming only `statusWhenPartial` only the partial one - a sum outside the
named band gives the status back exactly as a zero sum does. A `status:` naming neither seed is refused.

Roll-ups compose transitively across a multi-level composition (leaf edit -> mid total -> top
total); recomputation stops when values stop changing.

A `capacity:` installs an overdraw guard in the CHILD's repository, and an entity carries one guard
per capacity-bearing roll-up naming it. So a junction may be guarded on both its parents - the case
the guard exists for: an allocation may exceed neither the invoice's payable nor the payment's
amount - and both checks run on create and on update:

```yaml
rollups:
  - { name: invoicePaid, entity: SalesInvoiceCustomerPayment, via: SalesInvoice, field: paid,
      op: sum, of: amount, capacity: total, balance: balance }
  - { name: paymentAllocated, entity: SalesInvoiceCustomerPayment, via: CustomerPayment,
      field: allocated, op: sum, of: amount, capacity: amount, balance: unapplied }
```

Either end may be owned by another model. A cross-model PARENT is named by the `via` relation's own
`model:` alias (the child is local and owns the event). A cross-model CHILD is named by the roll-up's
`model:` plus a `parent:` naming the local entity the total lands on - the n:m allocation direction,
where the link rows live with one side of the pairing and the other side's total belongs here:

```yaml
rollups:
  - { name: paymentAllocated, entity: SalesInvoiceCustomerPayment, model: sales-invoices,
      parent: CustomerPayment, via: CustomerPayment, field: allocated, op: sum, of: amount }
```

`capacity`/`balance`/`status` are refused for a cross-model PARENT (they read its own fields and
seeds) but work for a cross-model CHILD, where they are writes on the local parent - except the
overdraw guard, which belongs to the child's own DAO and is reported as not installed. The vacated
side of a re-parented FOREIGN child is repaired only when the owner model marks that relation as a
grouping key.

## settlements - payment allocation

```yaml
settlements:
  - name: autoAllocate
    junction: SalesInvoiceCustomerPayment
    invoice: SalesInvoice
    payment: CustomerPayment
    amount: amount
    total: total
    paid: paid
    pot: amount
    order: date                       # oldest first; or a list: [date, number]
    match: [Customer, Currency]
    status: Status
    payableStatuses: [3, 4, 6]
```

Generates the on-payment spread handler and an on-invoice pull delegate; pair with a `rollups` sum
entry that maintains `paid`/`balance`/status. The spread handler is bound to the payment's create
AND its update event, and is a recompute of the payment's unallocated balance rather than an append:
a payment corrected after it was booked - or created incomplete and completed later - is re-allocated
for the amount it actually carries, and an amount corrected downwards releases the excess allocation
(newest first). Oldest first is a total order: after the `order` fields, each side is sorted by its
own primary key, so same-day documents settle in creation order. What an invoice can still take is
re-summed from its allocation rows (narrowed by the paid roll-up's `where:`), not read off `paid`,
which the roll-up updates asynchronously.

## reports - read-only aggregations

```yaml
reports:
  - name: OrdersByMonth
    source: Order
    dimensions: ["month(orderDate)"]          # month()/year() bucket dates; relation.field joins
    measures: ["count(*)", "sum(total)"]
    filter: "total > 0"
    chart: bar                                # render as a chart page
    widget: { value: "sum(total)", at: { "month(orderDate)": now }, label: Revenue (this month), section: Sales }
  - name: TrialBalance
    kind: balance                             # opening / period / closing debit+credit per dimension
    source: JournalEntryItem
    date: journalEntry.entryDate              # runtime From/To pickers
    debit: debit
    credit: credit
    dimensions: [account.code, account.name]
    filter: "journalEntry.status == 2"
  - name: GeneralLedger
    kind: balance
    source: JournalEntryItem
    date: journalEntry.entryDate              # its first hop is the document the lines share
    debit: debit
    credit: credit
    dimensions: [account.code, account.name]
    correspondence: account.code              # turnovers per corresponding account, allocated
```

In `filter:`, reference relations via `relation.field` (translated to a JOIN); a bare relation
name passes into the SQL untranslated.

## widgets - custom dashboard tiles

```yaml
widgets:
  - { name: SystemHealth, kind: kpi,  url: /services/js/myapp/custom/health.js, icon: activity, section: Operations }
  - { name: SalesFunnel,  kind: page, url: /services/web/myapp/custom/funnel/index.html, section: Operations, size: wide }
```

A widget (this one or a report's `widget:`) is shown only inside its `section:` (a dashboard tab);
`order:` and `size:` (`narrow | wide | full`) place it within the tab.

## seeds - initial data

```yaml
seeds:
  - name: statuses
    entity: OrderStatus
    rows:
      - { id: 1, name: DRAFT }
      - { id: 2, name: POSTED }
  - name: cities
    entity: City
    rows:
      - { id: 1, name: Sofia, Country: 34 }   # FK by the relation's authored name (case-sensitive)
  - name: countries
    entity: Country
    file: data/countries.csv                  # large sets: developer-owned CSV in a subfolder
  - name: uoms-bg
    entity: UoM
    language: bg                              # translations for a multilingual entity (_LANG)
    rows:
      - { id: 1, name: "Килограм" }
```

Row keys must match a field or relation name exactly (case-sensitive).

## notifications - email on change

```yaml
notifications:
  - name: welcomeMember
    event: { onCreate: Member }               # exactly one of onCreate/onUpdate/onDelete
    to: email                                 # a field, one-hop relation.field, or a literal
    cc: support@example.com                   # optional cc / bcc, the same forms
    subject: "Welcome"
    body: "Your membership is active."
```

## schedules - cron

Per matching row, exactly one of `notify` or `generate`:

```yaml
schedules:
  - name: monthlyTimesheets
    cron: "0 0 1 1 * ?"
    entity: Employee                          # the schedule's SOURCE must be local
    where:
      - { field: status, op: eq, value: ACTIVE }
    generate:
      to: EmployeeTimesheet                   # cross-model target via `uses:` alias
      unique: [Employee, Period]              # the natural key - a re-run of the job is a no-op
      map: { Employee: id }
      defaults: { Period: now }
```

`cron` is a Quartz expression (seconds first, six or seven fields), which is what the generated job
hands the platform scheduler. Quartz cannot constrain day-of-month and day-of-week at once, so the
Spring-style form - a `*` in the day field that carries no schedule (`"0 0 1 1 * *"`, `"0 0 8 * * MON"`,
`"0 0 8 * * *"`) - is accepted and emitted with that field as `?`. A cron Quartz still cannot run
(both day fields constrained, a five-field Unix cron, a mistyped token) is a parse error naming the
schedule, not a job that is listed as enabled and never fires. A polled inbound folder's `cron` is held
to the same rule.

`unique:` names the TARGET properties that identify ONE tick's output. The generated job looks the
target up by exactly those values - rendered from this same block's `map` / `defaults`, so what is
looked up and what is written cannot drift - and skips the source row, `children` included, when it
already exists. Declare it on every scheduled generation: without it a replayed tick (a failed deploy,
a Quartz misfire recovery, an admin pressing Run) creates a duplicate document with duplicate children.
Every entry must be assigned by this block's `map`/`defaults`; an on-demand `generates` action refuses
it, its cardinality being its event `mode`.

An entry may instead be **the period of the run** - `{ run: month }` - for a target that has no period
column to name at all, which is the whole recurring-template family (a monthly rent bill, a quarterly
retainer invoice: a plain document with a `date`):

```yaml
schedules:
  - name: monthly-recurring-bills
    cron: "0 0 5 1 * ?"
    entity: BillTemplate
    generate:
      to: PurchaseInvoice
      unique: [Supplier, supplierNumber, { run: month }]   # one bill per template per calendar month
      map: { Supplier: Supplier }
      defaults: { date: now, supplierNumber: "RECURRING - awaiting invoice" }
```

`run:` stores nothing: the document's own date already carries the period, so the guard **ranges over
that date** (`between(first of the month, last of the month)`) and a re-run on any day of the month
finds what the 1st created - which is what makes Monitoring's *Run now* safe on any day. Periods are
`day`, `week`, `month`, `quarter`, `year`. The date it ranges over is the one this block assigns from
`now`; `of: <property>` names it when the block assigns more than one, and a block that assigns none
is refused (there would be nothing to compare). A run term never stands alone either - a key that is
only a period identifies one target per period for the whole schedule, so the first matching row would
generate and every other row be skipped as if it had already run.

A `where` value is a literal or a **moment**: `CURRENT_DATE` / `CURRENT_TIMESTAMP` (`NOW`), optionally
offset by a single signed ISO-8601 duration resolved against the clock of the run that fires - which is
what makes a staleness sweep expressible:

```yaml
    where:
      - { field: provisioningStatus, op: eq, value: Provisioning }
      - { field: changedAt,          op: lt, value: "CURRENT_TIMESTAMP-PT30M" }   # stuck for 30 minutes
      - { field: sentOn,             op: lt, value: "CURRENT_DATE-P7D" }          # unanswered for a week
```

Exactly one offset on one token - a moment vocabulary, not an expression language. The comparison
happens in the queried field's own shape, so a `date` field takes `CURRENT_DATE` and a date-only amount
(`P7D`/`P1M`/`P1Y`) while a `timestamp` field takes `CURRENT_TIMESTAMP` and any amount; a mismatched
token, a time offset on a date, a second offset, or a moment on a non-temporal field is an authoring
error rather than a query that silently never matches. That shape is the Java one the generated column
carries - `java.time.LocalDate` for a `date`, `java.time.Instant` for a `timestamp`, the `audit: true`
`CreatedAt`/`UpdatedAt` columns a sweep usually reads included.

## integrations - outbound HTTP

```yaml
integrations:
  - { name: pushNewMember, event: { onCreate: Member }, method: POST, url: "https://api.example.com/members" }
```

## inbound - webhooks, queues and drop folders

```yaml
inbound:
  - { name: leadHook, path: /webhooks/lead, create: Lead }
```

An arrival may declare how its payload is READ, on any of the three shapes - what the payload looks
like has nothing to do with what it travelled on. Without these keys the payload deserializes straight
into the entity, which works only when the sender's JSON already **is** the entity, field for field:

```yaml
inbound:
  - name: userAssignments
    source: { queue: "global:codbex.user-assignment-requests" }
    accept: { type: user.assignment.requested, version: 1 }   # anything else: warn and ignore
    create: TenantUserAssignment
    map:
      messageId: messageId                                     # entity field <- envelope key
      tenant:    { lookup: Tenant, by: tenantId, from: tenantId }   # business key -> relation FK
```

`accept:` gates on the envelope keys it names; a message that does not match is **acknowledged and
ignored** with a warning (202 on a webhook, a skipped record in a drop file), never failed into
redelivery - a sender rolling out a new version must not fill the receiver's error queue. `map:`
projects the envelope onto the record, and a `lookup:` resolves a **business key to a relation**: `by:`
must be a **unique** field of the target (or its primary key), since a lookup that could match several
rows would silently pick one, and one that matches nothing **rejects** the arrival rather than storing a
null relation. Everything still saves through the entity's own repository. v1 lookups are same-model.

## outbound - emit on a queue or topic

The mirror of `inbound`: when an event fires, emit a message. `to:` names exactly one of
`queue`/`topic`; without a `payload:` the body is the record's own JSON.

```yaml
outbound:
  - name: publishOrder
    event: { onCreate: Order }
    to: { queue: "codbex.orders" }
  - name: announceActivation
    event: { onStepCompleted: { process: OrderApproval, step: activate }, when: "channel != internal" }
    to: { topic: "codbex.order-activations" }
    payload:                                  # the declared envelope, as on integrations
      type: "order.activated"
      messageId: "{uuid}"
      reference: number
```

The message is published after the write that raised the event is persisted and is **not**
transactional with it - a failed publish is logged and the write stands. No outbox, no exactly-once,
no ordering. A destination name is application-owned and therefore tenant-scoped; mark it `global:`
when the queue or topic is a contract with a system outside this deployment (the platform marker from
[#6766](https://github.com/eclipse-dirigible/dirigible/issues/6766) - the name is passed through
verbatim, so nothing in the intent layer resolves it).

## permissions - roles and gates

```yaml
permissions:
  - { role: Librarian, can: [Member:read, Member:write, Loan:approve] }
  - { role: Member,    can: [Book:read] }
```

Each entry declares a role - emitted into `<intent>.roles` - and the resources it may act on. The
`can: [Resource:action]` tokens are **what the generated application enforces**: an entity (or
report) a token names is gated by the roles the author declared, instead of the convention-derived
`<project>.<perspective>.<Entity>ReadOnly` / `FullAccess` names, and a composition child inherits the
grants of the master it is managed under. An entity no token names keeps the convention gates, which
stay declared and grantable.

| action | gate |
|---|---|
| `read`, `view`, `list` | read |
| `write`, `create`, `update`, `edit`, `delete`, `manage` | write, **and read with it** |
| `*`, `all` | both |
| anything else (`approve`, `start`, ...) | none - reported as a generation advisory |

A grant is an allow-list: if no role may write a covered entity, nothing may - the write gate names a
role that is never declared. A token naming a resource the intent does not declare is a generation
issue (it would gate nothing); a token that is not a `Resource:action` pair is refused at parse.

Turning on `{"access": {"generate": true}}` in the project's `.settings` additionally emits
`<intent>.access` - the URL constraints over the controller subtrees, generated pages and report
pages the templates publish, from the same tokens. A **hand-authored `.access` at the project root is
deleted by the next Generate** (`.access` is an intent-owned extension); hand-written constraints
belong under `custom/`.

## Print, tests and the shell (generated automatically)

Every document (header-items) master also gets a standard `<Entity>.print` template (the Print
button renders PDF via the document-template engine, per-language via CMS folders), a `<name>.test`
UI-test manifest, and its perspective in the generated Harmonia SPA + the shared application shell
(dashboard, Inbox, Documents, Reports, Settings incl. Region & Language).

## Planned - recognised but not yet implemented

- **Reserved `function:` roles** - `Board`, `Gantt`, `Timeline`; rejected with a clear "not yet
  available" message. (`function: Calendar` is now first-class - the role alias for
  `view: calendar`.)
- **Bridge fields on a generated `manyToMany` link** - the materialized link entity carries only its
  key and the two FKs; a link with its own data is authored as an explicit intermediate entity.
- **Declarative glue actions beyond the current set** (see CLAUDE.md "Planned: declarative glue"):
  `generateDocument` (PDF), `assign`. Today's implemented glue: triggers, decision/form resolvers,
  notifications, schedules, integrations, inbound arrivals (webhook / queue-topic / drop folder),
  outbound departures, rollups, settlements, expansions, generates, postings.
- **Cross-model schedule SOURCE** - a schedule's `entity` must be local (the generate target may
  be cross-model).
- ~~`generates` completion hook~~ - LANDED (#6237): `sourceStatus` flips the source's
  EntityStatus after the target is created.
- **Embedded calendar panel for a DEPENDENT composition child** inside its master page - calendar
  views require a PRIMARY entity today.
- **Pipeline hardening follow-ups** (tracked on the emission-coverage IT): seed-row key
  validation at generate time, surfaced + retried CSVIM import failures, `checks:` violations
  mapped to 4xx, generator-version stamping of generated output.
