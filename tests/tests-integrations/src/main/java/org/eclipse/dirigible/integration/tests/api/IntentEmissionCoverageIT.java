/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import io.restassured.path.json.JsonPath;
import io.restassured.response.Response;


import org.awaitility.Awaitility;
import org.eclipse.dirigible.components.api.messaging.MessagingFacade;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.database.sql.DataTypeUtils;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.graalvm.polyglot.Context;
import org.hamcrest.CustomMatcher;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import ch.qos.logback.classic.Level;

/**
 * DSL emission + runtime coverage: for the intent features whose enforcement lives in GENERATED
 * code, assert (1) the generated artifacts CONTAIN the enforcement, and (2) the published app
 * ENFORCES it over REST.
 *
 * <p>
 * This test exists because the generation pipeline degrades silently: Velocity skips undefined
 * variables, an unknown seed-row key is dropped (and a NOT NULL FK then makes CSVIM skip every
 * row), and a stale registry template generates feature-less code - all with every pipeline step
 * returning success. A feature's test must therefore assert the OUTERMOST observable layer (the
 * generated token at minimum, the runtime behavior where reachable), never only the parsed model.
 * Covered here: {@code immutableWhen} / {@code immutable} (409 on write/delete, and the lock
 * inherited by a composition child - a line of a locked document is refused while a child that
 * declared {@code locksWithMaster: false} keeps its writes), {@code immutableInPeriod} (the same
 * 409 keyed on a period register's status instead - a record booked into an open period stops being
 * writable when the period around it closes, a create into or a move into a closed one is refused,
 * and a date no period covers stays writable), {@code checks} (exactlyOne / requiredWhen / itemsMin
 * / itemsSumEqual - including that a document gate counts the document's LINES and not a sibling
 * composition child such as its printed copy, and that a requiredWhen reaches its value through a
 * relation and lands in the repository or in every controller depending on whether it names a gate
 * status), {@code hierarchy}/{@code leafOnly}, {@code multilingual} (the read-time overlay on an
 * entity read, and its SQL counterpart on a report grouping by that nomenclature - the two must
 * agree on the same value in the same language), seed rows carrying a RELATION column, aggregate
 * totals, first-class {@code number:} stamping from an authored {@code .numbers} series
 * declaration, {@code transitions} (the guarded on-demand status flip: allowed-status 200,
 * wrong-status/guard 409), {@code lifecycle} (the declarative state machine: the graph walked
 * through its transitions, an unmodeled flip and a create filed mid-lifecycle both refused through
 * the plain REST surface no transition guard covers), {@code stampOn} (a field recording when its
 * record entered a status: stamped by a transition button, a full update, a create and a workflow
 * setter in the same write as the move, kept by a write that stays in the status or leaves it,
 * never taken from a caller, re-stamped on re-entry, and left empty by a move the lifecycle
 * refuses), {@code postings} with {@code reverses} (post on a transition; red-storno reversal on
 * void - negated amounts, storno link, fail-soft), the {@code notify} block with
 * {@code attach: print} (send the document itself by e-mail - on a transition and on a process
 * step; the fail-soft contract), {@code calculatedActionOnCreate} on a to-one RELATION (the FK
 * resolved server-side by a hand-written {@code custom/} action: assigned in the repository, and at
 * runtime both defaulted when omitted and left alone when the caller supplied one), the
 * event-driven {@code generates} (posting the source mints the whole document with nobody clicking,
 * and a click afterwards returns that same document - the at-most-once back-reference guard), and
 * the personal (my) surface ({@code identity}/{@code personal}/{@code sensitive}: scoped reads,
 * forced owner, stripped fields), and {@code share:} (the share subject, the three link endpoints
 * behind the declared roles, the links section of the page - and none of it without the block).
 */
@Tag("slow")
class IntentEmissionCoverageIT extends IntegrationTest {

    private static final String PROJECT = "emission-test";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String GENERATE_URL =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String API = "/services/java/" + PROJECT + "/gen/emission/api";
    /** A standalone report owns its own gen folder, named after the report file. */
    private static final String REPORT_API = "/services/java/" + PROJECT + "/gen/claimsbyunit/api/reports";

    /** The statement report's gen folder - same convention, its own folder. */
    private static final String STATEMENT_API = "/services/java/" + PROJECT + "/gen/entrysheet/api/reports";
    /** What a {@code type: text} field's column is sized to (EdmIntentGenerator's TEXT_LENGTH). */
    private static final int TEXT_COLUMN_LENGTH = 4000;
    /** An HTML comment in a generated view - its prose may name a flag the markup does not use. */
    private static final Pattern HTML_COMMENT = Pattern.compile("(?s)<!--.*?-->");
    /** A live reference to the page's {@code mutable} flag (not the word inside "immutable"). */
    private static final Pattern MUTABLE_REFERENCE = Pattern.compile("\\bmutable\\b");

    private static final String INTENT_YAML_ENTITIES = """
            name: emission
            description: DSL emission coverage fixture - every feature here has an enforcement assert
            languages: [en, bg]

            entities:
              - name: EntryStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              # multilingual: the schema gains EMISSION_UNIT_LANG and every read overlays the
              # Accept-Language translation (asserted at runtime with the bg seed below).
              - name: Unit
                kind: setting
                multilingual: true
                # list: the list's own columns and order (#7614) - UnitPrice first, PackPrice off the
                # list - while the form keeps the declaration order.
                list: [unitPrice, name]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
                  - { name: packPrice, type: decimal }
                  - { name: unitPrice, type: decimal }

              # hierarchy: the self-relation forms the tree; leafOnly references below must reject
              # a parent node server-side.
              - name: Account
                hierarchy: Parent
                # related: the reverse of an incoming to-one association. Account is the TARGET of
                # Entry.Account, so its own record page lists the entries booked against it -
                # read-only, because an Entry has its own lifecycle, its own page and its own
                # process. Declared HERE, on the referenced side, which is the only side that can
                # know: a referencing model may be generated later and never sees this one.
                related:
                  - entity: Entry
                    label: Journal Entries
                    show: [date, debit, credit, Status]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
                  # The hop the Entry's gated requiredWhen reads - deliberately OPTIONAL, so that a
                  # runtime refusal is reachable at all: a rule over a REQUIRED column of the related
                  # row can never fire, which is how that check stayed source-text-only (#7238).
                  - { name: taxCode, type: string, length: 20 }
                relations:
                  - { name: Parent, kind: manyToOne, to: Account }

              # calculatedActionOnCreate on a to-one RELATION: the FK is resolved SERVER-SIDE at
              # insert by a hand-written action, for the "default read off ANOTHER record" case no
              # other hook covers (init: is a literal seed id; dependsOn is a UI-only cascade that
              # never fires on a server-side create). Tariff carries a `base` flag the action looks
              # the default up by - deliberately NOT the first row, so the assertion below cannot
              # pass on an accidental default landing in the column.
              - name: Tariff
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }
                  - { name: base, type: boolean }

              - name: Quote
                imports: |
                  import custom.QuoteTariffAction;
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Tariff, kind: manyToOne, to: Tariff, calculatedActionOnCreate: QuoteTariffAction }

              # Date-based immutability (immutableInPeriod:). The register declares its own two
              # bounds and what CLOSED means; a record dated inside a closed window is frozen for
              # user writes whatever status it carries - and unlike immutableWhen, a CREATE into a
              # closed period is refused too, which is what closing one means.
              - name: PeriodStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              - name: AccountingPeriod
                period: { start: startDate, end: endDate, closedWhen: "Status == CLOSED" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: name,      type: string, length: 100 }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
                relations:
                  - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }

              - name: LedgerBooking
                immutableInPeriod: { period: AccountingPeriod, date: bookedOn }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: bookedOn, type: date, required: true }
                  - { name: amount,   type: decimal }

              # Append-only (immutable: true): e.g. the snapshot stored when a document is sent -
              # user writes and deletes are rejected from the moment a record is created.
              - name: Snapshot
                immutable: true
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: payload, type: string, length: 500 }

              # The document master: immutable once POSTED (status 2), post gated by document checks.
              # history: the trail has to separate what a person did (the create, the status hop)
              # from what the application did (the totals recomputed when a line was added).
              - name: Entry
                history: true
                immutableWhen: "Status == 2"
                checks:
                  - { kind: itemsMin, count: 1, status: 2, message: 'An entry needs at least one "line"' }
                  - { kind: itemsSumEqual, over: [debit, credit], status: 2, message: "Debits must equal credits" }
                  # requiredWhen (#7094), gated + over a relation hop: the value lives on the related
                  # account, so the generated repository loads it by FK before it can read it, and the
                  # rule only applies at the status the value is finally needed at.
                  - { kind: requiredWhen, field: Account.taxCode, when: "note == 'audited'", status: 2,
                      message: "An audited entry must be booked against an account carrying a tax code" }
                  # ...and a second gated check over the SAME hop (#7526): the two share one load of
                  # the account per write instead of each fetching it again.
                  - { kind: requiredWhen, field: Account.name, when: "note == 'audited'", status: 2,
                      message: "An audited entry must be booked against a named account" }
                  # ...and UNGATED with the CONDITION one hop away (#7495): which values a document
                  # needs depends on the record it points at (a business customer needs a registration
                  # number, an individual does not). One term per terminal kind - a field of the account
                  # and a to-one of it, the latter compared by value - read through the SAME load the
                  # gated check above uses, and enforced by the controller on every write.
                  - { kind: requiredWhen, field: note, when: ["Account.taxCode == 'EXEMPT'", "Account.Parent != 0"],
                      message: "An entry against a tax-exempt account must say why in its note" }
                  # ...and required when ANY LINE satisfies a condition (#7560): the legal ground a
                  # zero-rated line calls for (ЗДДС чл. 114). Gated, since the lines are read where the
                  # document is persisted; the rate is a decimal, compared by value.
                  - { kind: requiredWhen, field: vatGround, whenAnyItem: "vatRate == 0", status: 2,
                      message: "A zero-rated line needs its legal ground (VAT Act art. 114)" }
                  # Two values of the SAME row, related (#7095) - one temporal pair and one numeric,
                  # the two comparison families the generated code emits differently.
                  - { kind: compare, field: due,  op: ge, than: date,  message: 'A "due" date is never before the entry date' }
                  - { kind: compare, field: paid, op: le, than: debit, message: "Paid cannot exceed the debit total" }
                  # ...and the same comparison against a LITERAL (#7338) - the commonest validation of
                  # all, which had no declaration at all before and was hand-edited into the generated
                  # controller (where the next regeneration silently dropped it).
                  - { kind: compare, field: paid, op: ge, value: 0, message: "A paid amount cannot be negative" }
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: date,   type: date, required: true }
                  - { name: due,    type: date }
                  - { name: debit,  type: decimal, aggregate: true }
                  - { name: credit, type: decimal, aggregate: true }
                  # visibleWhen (#7502) on a FIELD: the form leaves the input out until the entry is
                  # POSTED - a status name, resolved against the entry's own nomenclature.
                  - { name: paid,   type: decimal, visibleWhen: "Status == POSTED" }
                  - { name: note,   type: string, length: 200 }
                  - { name: vatGround, type: string, length: 200 }
                relations:
                  - { name: Account, kind: manyToOne, to: Account, leafOnly: true }
                  - { name: Status,  kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  # postings back-reference + the reversal's storno self-link (reverses fixture).
                  - { name: Doc,     kind: manyToOne, to: Doc }
                  - { name: Storno,  kind: manyToOne, to: Entry }
                  # the onCreate posting's back-reference (a lifecycle-less source).
                  - { name: Payment, kind: manyToOne, to: Payment }

              # postings source: PostDoc flips it POSTED (posting fires), VoidDoc flips it
              # CANCELLED (the reverses posting fires - red storno).
              #
              # lifecycle: the WHOLE legal status graph, enforced by the repository on every status
              # write - the two transitions above are exactly its two edges, and anything else (a
              # REST write jumping DRAFT straight to CANCELLED, a create filed as POSTED) is refused
              # whoever attempts it.
              - name: Doc
                lifecycle:
                  edges:
                    - { from: DRAFT,  to: [POSTED] }
                    - { from: POSTED, to: [CANCELLED] }
                checks:
                  # requiredWhen (#7094), UNGATED: no status is named, so the rule holds on every user
                  # write and every generated controller enforces it (the entity, personal and partner
                  # surfaces). The condition names a seeded status by name, like every other guard.
                  - { kind: requiredWhen, field: Party.name, when: "Status == POSTED",
                      message: "A posted document must name its counterparty" }
                  # compare against a literal, GATED (#7338): the amount must be positive by the time
                  # the document is posted - not while it is still a draft being filled in. The gate is
                  # the routing, exactly as on requiredWhen: with one, the rule is the repository's.
                  - { kind: compare, field: amount, op: gt, value: 0, status: POSTED,
                      message: "A posted document must carry a positive amount" }
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: date,   type: date, required: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  # postings source-FK copy (#6533): this counterparty FK is copied onto the posted
                  # line, so an auto-posted Entry line carries the subledger dimension.
                  - { name: Party,  kind: manyToOne, to: Party }

              # postings onCreate source (#6421): a booked payment has NO status lifecycle -
              # its INSERT is the posting event.
              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  # #7603: a plain record's date defaults to today too - the manage form's prefill.
                  - { name: date,   type: date, required: true, defaultValue: now }
                  - { name: amount, type: decimal }

              # postings source-FK-copy counterparty (#6533): a plain nomenclature copied by FK id.
              - name: Party
                orderBy: [name]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              # entity-level unique (#6763): the business key spanning more than one column. The
              # schema gains the composite constraint over (PARTY, CODE) and a colliding write is
              # answered with the authored message rather than a server error.
              - name: PartyCode
                # entity-level orderBy (#7727): the list reads newest code first instead of in
                # insertion order, and the Party picker below keeps ITS target's declared order.
                orderBy: [{ field: code, dir: desc }]
                unique:
                  - { fields: [party, code], message: 'This "code" is already registered for the party' }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 50 }
                relations:
                  - { name: party, kind: manyToOne, to: Party, required: true }

              # first-class numbering, stampOn: create - the generated DAO allocates the real number
              # at insert from the tenant series that the module's AUTHORED .numbers artefact
              # provisions at publish. The intent references the series by NAME only; the shape
              # (prefix + total width) lives in .numbers and the per-tenant settings.
              - name: Receipt
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 100, number: { series: Emission Receipt, stampOn: create } }
                  - { name: note,   type: string, length: 200 }

              # checks: agree (#7409) - the two records a JUNCTION row links must point at the same
              # third thing. No check kind could say it (compare relates two values of ONE row, the
              # parent-child kinds a child to its own parent), so every module carrying the shape - a
              # payment allocated against an invoice of another customer, in another currency - closed
              # it with a hand-written Java guard class. Both readings of an unset side are emitted:
              # the default skips (requiredness is the relation's own declaration), refuse rejects.
              - name: EntryLink
                checks:
                  - { kind: agree, relations: [doc, entry], onProperty: Status,
                      message: "The document and the entry are not in the same state" }
                  - { kind: agree, relations: [entry, storno], onProperty: Status, whenNull: refuse,
                      message: "An entry and its storno must be in the same state" }
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: doc,    kind: manyToOne, to: Doc }
                  - { name: entry,  kind: manyToOne, to: Entry }
                  - { name: storno, kind: manyToOne, to: Entry }

              # ...and the agree check guards the PARENTS too (#7589): a junction's check runs when the
              # junction row is written, so re-pointing a parent's agreed property afterwards would
              # leave the row standing in the very pairing the check refuses. Each parent's repository
              # refuses that change while a junction row references it, with the check's own message.
              - name: Wallet
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                relations:
                  - { name: party, kind: manyToOne, to: Party }
              - name: Coupon
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: party, kind: manyToOne, to: Party }
              - name: WalletCoupon
                checks:
                  - { kind: agree, relations: [wallet, coupon], onProperty: party,
                      message: "A coupon is redeemed only against a wallet of its own party" }
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: wallet, kind: manyToOne, to: Wallet }
                  - { name: coupon, kind: manyToOne, to: Coupon }

              # ...one side may be the record's OWN to-one (#7631), on a self-reference too: a sub-task's
              # parent is in the same venture. The own side relies on no property of Venture, so it
              # guards nothing there - a guard keyed on the agreed property read VentureEntity.Venture,
              # which does not exist, and the whole module failed to compile (#7989). The parent side
              # keeps its guard, on the task's own repository.
              - name: Venture
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: VentureTask
                checks:
                  - { kind: agree, relations: [Parent, Venture], onProperty: Venture,
                      message: "The parent task belongs to a different venture" }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                relations:
                  - { name: Venture, kind: manyToOne, to: Venture, composition: true, required: true }
                  - { name: Parent,  kind: manyToOne, to: VentureTask }

              - name: EntryLine
                checks:
                  - { kind: exactlyOne, fields: [debit, credit], message: "Exactly one of debit/credit" }
                  # forbidWhen (#7275), UNGATED + one hop to the PARENT: a line may not be added to a
                  # posted entry. The generated controller loads the parent Entry by FK and compares its
                  # status; the EntryLine.detail.js panel hides Add/edit/delete when Entry.Status == POSTED.
                  - { kind: forbidWhen, when: "Entry.Status == POSTED", message: "Cannot add a line to a posted entry" }
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal }
                  - { name: credit, type: decimal }
                  # A DEFAULTED column a posting row assigns (#7131): the stored row reads the default
                  # back where a row assigned nothing, so the amend comparison must apply it too - which
                  # is what makes the generated handler call the default-aware comparison helper, and so
                  # what makes it emit that helper's method at all (#7177).
                  - { name: weight, type: decimal, defaultValue: 0 }
                  - { name: vatRate, type: decimal }
                  # #6336 on a document ITEM: the pattern must reach the item-dialog column metadata.
                  - { name: reference, type: string, length: 20, pattern: '^[A-Z]{3}-[0-9]{4}$' }
                  # conditional dependsOn (#6358): the copied Unit property is picked by the open
                  # document header's account name (a header-started classifier path).
                  - name: price
                    type: decimal
                    dependsOn:
                      relation: Unit
                      valueFrom:
                        by: Entry.Account.name
                        cases: { Assets: packPrice, Cash: unitPrice }
                        default: unitPrice
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true }
                  - { name: Unit,  kind: manyToOne, to: Unit }
                  # copied from Doc.Party by docPosting, and carried UNCHANGED onto the storno line (#6533).
                  - { name: Party, kind: manyToOne, to: Party }

              # A SECOND composition child of the same document (#7027): the entry's printed copy is
              # not its lines. The document gate must count EntryLine - the child declared first -
              # however this entity's name happens to hash, which is what used to decide it.
              - name: EntryCopy
                # visibleWhen (#7502) on a composition CHILD: the entry's page shows the copies panel
                # only once the ENTRY is no longer a draft - written in the master's terms, resolved
                # against the master's nomenclature, evaluated against the record the page holds.
                visibleWhen: "Status != DRAFT"
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  # #7100: the printed copies of an entry are NOT swept away with it - the master's
                  # delete is refused while any exists, while its sibling EntryLine cascades.
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true, whenMasterDeleted: refuse }

              # A master-detail (MANAGE_MASTER) entity carrying an EntityStatus: the master
              # layout must resolve the status FK to a label lookup and render it as a badge in
              # the table column and the detail pane, exactly like the list layout does.
              - name: Campaign
                immutableWhen: "Status == 2"
                # related over a source that carries a SUBSET column: the register's cell is a key
                # list, so its lookup must resolve EACH key (the `multi` flag) - without it the
                # register is the one surface that shows the raw "1,3" (#6896).
                related:
                  - entity: Bulletin
                    label: Bulletins
                    show: [title, channels]
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  # subset (#6878): a VALUE set over a small lookup - one csv column ("1,3"),
                  # never a link entity, never an FK. Campaign carries the unseeded REST round-trip
                  # (it is POSTed by the lock tests, so seeding it would collide with the identity
                  # sequence); the seeded carrier is Bulletin below.
                  # where: narrows the chooser to the active channels, which is also what makes a
                  # STORED key that later fell outside the filter unresolvable - the form must splice
                  # each such key back in for label resolution (#6896).
                  - { name: channels, kind: subset, to: Channel, where: { active: true } }

              # The subset relation's lookup: a plain settings nomenclature the widget offers.
              - name: Channel
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 60 }
                  - { name: active, type: boolean }

              # The SEEDED subset carrier, never POSTed: proves the seed's relation key lands as
              # the quoted csv column and CSVIM imports it (the silent-zero failure this IT exists for).
              - name: Bulletin
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, required: true, length: 100 }
                relations:
                  - { name: channels, kind: subset, to: Channel }
                  # The incoming association Campaign's register filters by (optional, so the seeded
                  # rows stay valid without naming a campaign).
                  - { name: campaign, kind: manyToOne, to: Campaign }

              # locksWithMaster: false - the deliberate post-lock collection (#6700). It is the
              # negative control for the inherited lock below: notes keep their writes after the
              # campaign froze, while EntryLine (which says nothing) inherits the lock.
              - name: CampaignNote
                locksWithMaster: false
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Campaign, kind: manyToOne, to: Campaign, composition: true, required: true }

              # forbidWhen's DELETE half (#7372), on the one collection whose refusals can ONLY come
              # from the check: `locksWithMaster: false` keeps the inherited 409 out of the way, so a
              # 400 here is the authored rule and nothing else. EntryLine carries the same construct
              # but sits behind its master's lock, which answers first on every verb - which is
              # exactly how the delete gap stayed invisible: the UI hid the entry, the lock covered
              # the locked documents, and an unlocked guarded child walked straight through.
              - name: CampaignTask
                locksWithMaster: false
                checks:
                  - { kind: forbidWhen, when: "Campaign.Status == 2", message: "A closed campaign's tasks are frozen" }
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 200 }
                relations:
                  - { name: Campaign, kind: manyToOne, to: Campaign, composition: true, required: true }

              # The lock reaches down the whole composition chain (#7550): a stage declares no lock of
              # its own, yet its steps freeze with the campaign above both - the payroll run / payslip /
              # payslip line shape, where the lines stayed writable after the run was posted.
              - name: CampaignStage
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 100 }
                relations:
                  - { name: Campaign, kind: manyToOne, to: Campaign, composition: true, required: true }
              - name: CampaignStageStep
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 100 }
                relations:
                  - { name: CampaignStage, kind: manyToOne, to: CampaignStage, composition: true, required: true }

              # A calendar SCOPED by a MASTER (#6546). The scope target's record surfaces must link
              # into the filtered calendar - for a master that surface is the detail PANE of the
              # selected row, which is a different template from the form Person covers below. The
              # relation is a plain to-one, not a composition: a composition child's calendar renders
              # as the master's embedded panel and has no page of its own to open.
              - name: CampaignEvent
                view: calendar
                calendar: { start: day, title: name, scope: Campaign }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                  - { name: day,  type: date, required: true }
                relations:
                  - { name: Campaign, kind: manyToOne, to: Campaign, required: true }

              # identity/personal/sensitive: Person maps the logged-in user (the IT runs as
              # admin - the seed below maps it); Claim is the personal entity with a sensitive
              # field; ClaimLine inherits the personal scope through its composition parent.
              - name: Person
                identity: email
                # related over an `audit: true` source (#8062): when and by whom each claim was
                # opened are its audit columns, which the register may show like any field.
                related:
                  - entity: Claim
                    show: [note, CreatedAt, CreatedBy]
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, required: true, length: 200 }
                  - { name: email, type: string, required: true, unique: true, length: 320 }
                  # The language this person's documents are rendered in (drives the notify languageFrom).
                  - { name: locale, type: string, length: 5 }
                  # #6336: an input-format regex must survive Generate and be enforced server-side.
                  # Deliberately NOT on `email` - that is the identity and holds the USERNAME (`admin`).
                  - { name: contactEmail, type: string, length: 320, pattern: '^[^@]+@[^@]+\\.[a-z]{2,}$' }
                  # #7726 normalize: a pasted phone loses its separators BEFORE the strict pattern reads it,
                  # and an IBAN is trimmed, de-spaced and upper-cased (the order of the list is not the
                  # order of the transforms: trim, strip, case). #8302 format: iban then checks the
                  # normalized value's check digits, not only its shape.
                  - { name: phone, type: string, length: 20, normalize: [strip: " -()"], pattern: '^\\+[1-9][0-9]{6,14}$' }
                  - { name: iban, type: string, length: 34, normalize: [upper, strip: " ", trim], format: iban }
                  # #9249 format: url - an absolute http(s) address, refused otherwise, shown as a link.
                  - { name: website, type: string, length: 500, format: url }

              # period is a month field: YYYY-MM string storage, month-picker widget on EVERY
              # writable surface (power + my), a |format label token rendering "2026 July", and
              # the schedule's `Period: now` below emitting the string shape (not LocalDate).
              # audit: the act-as assertions below prove a delegated write carries the ACTING
              # owner while CreatedBy keeps the REAL user.
              # history: the shadow EMISSION_CLAIM_HISTORY trail. Claim carries BOTH interactions the
              # keyword has to get right - it is audited (the audit columns must stay OUT of the
              # tracked property list, they say what the history row already says) and it owns a
              # sensitive field (so the personal surface must expose no history endpoint at all).
              - name: Claim
                audit: true
                history: true
                # The label's literal segments carry a quote, as authored prose does. Every one of
                # them is written into the generated computeName() as a Java literal, so an
                # unescaped one ends that literal and fails the compile of the whole module (#7295).
                label: "the \\"{note}\\" ({Person.name}) {period|yyyy MMMM}"
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  # description: reaches the generated entity as an @Documentation argument - a Java
                  # string literal, so the quote here is the #7295 assertion.
                  - { name: note, type: string, length: 200, description: 'The claim''s "short" note' }
                  # a boolean: a real checkbox on the power form AND on the personal one (#7103)
                  - { name: urgent, type: boolean }
                  - { name: period, type: month }
                  # a plain date the monthly schedule stamps with `now` - the property its
                  # `unique: [Person, { run: month }]` key ranges the guard over (#7229/#7106).
                  # Deliberately alongside `period` (a month field, `now` -> YYYY-MM string): the
                  # run key must pick THIS field, not the string one, and the guard it compiles into
                  # is what the publish step below actually javac's.
                  - { name: filed, type: date }
                  # #7392: a timestamp property is a java.time.Instant on the generated entity, so
                  # the `now` default below has to render Instant.now(); the LocalDate.now() the
                  # fall-through emitted failed the javac of the WHOLE client-Java batch. Alongside
                  # `filed` (a date) and `period` (a month) so all three shapes compile in one pass.
                  - { name: recordedAt, type: timestamp }
                  - { name: rate, type: decimal, sensitive: true }
                  - { name: totalCost, type: decimal }
                  # visibleTo: role-scoped on EVERY surface - stripped from the responses and
                  # ignored on the writes of the power controller AND of the personal one (owning
                  # the record is not a role), kept out of the change trail, and left off the
                  # generated pages. Deliberately on the entity that also carries `sensitive:` and
                  # `history:`, where the three could collide.
                  - { name: bonus, type: decimal, visibleTo: [Payroll] }
                  # #7522: read-only fields render in the Details card as VALUES - a date through the
                  # instance format, a checkbox as its translated state - and a role-scoped one only
                  # for a caller the server serves it to, on the power and the personal form alike.
                  - { name: reviewedOn, type: date, readOnly: true, visibleTo: [Payroll] }
                  - { name: approved, type: boolean, readOnly: true }
                  # #7718: a `true` default opens checked on the power AND the personal create form.
                  - { name: billable, type: boolean, defaultValue: true }
                  # #8302: the personal controller checks an IBAN's check digits as the power one does.
                  - { name: payoutIban, type: string, length: 34, format: iban }
                  # #9249: the personal pages show a URL field as a link too.
                  - { name: receiptUrl, type: string, length: 500, format: url }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true }
                  # a plain dropdown relation: the personal LIST must resolve it to a label (the
                  # my-list FK-lookup emission), while the owner relation gets no lookup at all. Its
                  # pickable: rule (#7496) reaches the power form AND the personal one.
                  - { name: Unit, kind: manyToOne, to: Unit, pickable: { when: [unitPrice != null], message: No unit price } }

              - name: ClaimLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                  - { name: cost,   type: decimal, sensitive: true }
                  - { name: day,    type: date }
                relations:
                  - { name: Claim, kind: manyToOne, to: Claim, composition: true }

              # systemWritten (#8503): a child only the application writes. It inherits Claim's personal
              # scope, so the power AND the my controller both compile their refusal and answer 405.
              - name: ClaimReceipt
                systemWritten: true
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Claim, kind: manyToOne, to: Claim, composition: true, required: true }

              # personalReadOnly: a see-only personal surface - the owner reads their own Balance
              # rows but the my controller's writes 403 (a record the back office grants, the
              # person must never author - the self-grant guard).
              - name: Balance
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: days, type: decimal }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true, personalReadOnly: true }

              # A composition child of the see-only personal root: the child inherits the read-only
              # scope, so the parent's my FORM renders its panel for reading but must offer no Add -
              # an affordance whose every use the child's own my controller refuses.
              - name: BalanceEntry
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Balance, kind: manyToOne, to: Balance, composition: true, required: true }

              # The see-only personal surface in its DOCUMENT shape (a payslip the employee may read
              # and never author): the same personalReadOnly flag must strip the item Add/Delete, the
              # item dialog's Save and the Save/Delete footer from the my-document view too.
              - name: Payslip
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, function: DocumentTitle }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true, personalReadOnly: true }
              - name: PayslipLine
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Payslip, kind: manyToOne, to: Payslip, composition: true, required: true }

              # #7340: the CHILD opts the inherited personal surface out of writes while the master it
              # inherits the scope from stays writable - a header the person authors whose lines only an
              # engine writes. The items panel and the note panel of the my DOCUMENT must offer no Add
              # (their own my controllers refuse every use of it with 403) while the header keeps
              # Save/Delete, which is exactly the pairing the master-level flag cannot express.
              - name: Timesheet
                function: Document
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20, function: DocumentTitle }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true }
              - name: TimesheetLine
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: hours,  type: decimal }
                relations:
                  - { name: Timesheet, kind: manyToOne, to: Timesheet, composition: true, required: true, personalReadOnly: true }
              # A NON-item composition child of the same writable master: its panel is the one the
              # per-child readOnly flag gates, since the panel list is built at runtime.
              - name: TimesheetNote
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string, length: 200 }
                relations:
                  - { name: Timesheet, kind: manyToOne, to: Timesheet, composition: true, required: true, personalReadOnly: true }

              # The dead-Create family (found live 2026-07-29): a USER-ENTERED document title
              # (function: DocumentTitle without a number series) must render as an editable input
              # on the create page, and a required relation with init: (a DB-level default) must
              # not be demanded by create validation on any layer - the database guarantees the
              # value and the create echo must carry it.
              - name: Voucher
                function: Document
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: refNumber, type: string, required: true, length: 50, function: DocumentTitle }
                  - { name: date,      type: date, required: true }
                  # The one-hop map SNAPSHOT: the name of the status the Slip was in when this voucher
                  # was minted. A relation to the Slip's status would read today's value instead.
                  - { name: slipStatusName, type: string, length: 100 }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1, required: true }
                  # The event-driven create-from's back-reference (#6711): what makes minting the
                  # voucher at-most-once, and the only way the generated code recognizes its own output.
                  - { name: Slip, kind: manyToOne, to: Slip }
              - name: VoucherLine
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: note,   type: string }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Voucher, kind: manyToOne, to: Voucher, composition: true, required: true }

              # Source of the computed create-from below (#6555): a Voucher is generated from a Slip
              # with ONE synthetic line whose cells are expressions over the Slip (not a 1:1 mirror).
              # It carries a status lifecycle so the SAME create-from can also be fired by a
              # transition of the Slip instead of a click (#6711).
              - name: Slip
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: label, type: string }
                  - { name: total, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }

              # documentItemsLayout: chat - the document master's line-items child renders as a
              # conversation thread (x-h-bubble messages + a composer) instead of the editable table;
              # the body maps to the messageBody field, author/timestamp to the child's audit columns.
              # The personal owner makes it a personal root too: the PERSONAL document must render
              # the SAME chat thread (never the generic items table), through the personal items
              # controller.
              - name: Ticket
                function: Document
                documentItemsLayout: chat
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 200 }
                relations:
                  - { name: Agent, kind: manyToOne, to: Person, personal: true }
              - name: TicketMessage
                function: DocumentItem
                audit: true
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: body,     type: text, messageBody: true }
                  - { name: internal, type: boolean, messageInternal: true }
                relations:
                  - { name: Ticket, kind: manyToOne, to: Ticket, composition: true, required: true }

              # view: calendar on a NON-ITEM composition child of a personal DOCUMENT master - the
              # document surface renders it as an embedded calendar panel (power secondary panel +
              # my-document children), and the relation title resolves through a label lookup.
              - name: TicketVisit
                view: calendar
                calendar: { start: visitDate, title: Person }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: visitDate, type: date, required: true }
                relations:
                  - { name: Ticket, kind: manyToOne, to: Ticket, composition: true, required: true }
                  - { name: Person, kind: manyToOne, to: Person }

              # view: range + a personal owner - the PERSONAL surface must render the range calendar
              # (scoped to the MyController, U3 parity). Since #6547 the calendar is an ADDITIONAL page
              # on BOTH shells: the entity keeps its own layout + form and browses at <Entity>/list,
              # while the calendar owns the landing route.
              - name: Leave
                view: range
                # scope: the calendar filters to one Person - and the Person's own record surfaces
                # (master pane + form) must LINK into it (#6546), or the filter is a hand-typed URL.
                calendar: { start: fromDate, end: toDate, title: Person, scope: Person }
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: fromDate, type: date, required: true }
                  - { name: toDate, type: date, required: true }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, personal: true }

              # view: slots on a DOCUMENT master (#6547) - the picker is an additional page: the document
              # layout survives it (slot-click creates a document), and the document list stays reachable
              # at /<Entity>/list.
              - name: Visit
                function: Document
                view: slots
                slots: { start: startsAt, open: "09:00", close: "17:00", step: 15 }
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: startsAt, type: timestamp, required: true }
              - name: VisitItem
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
                relations:
                  - { name: Visit, kind: manyToOne, to: Visit, composition: true, required: true }

              # view: calendar on the document's LINE-ITEMS child (#6482) - the document's items PANE
              # renders as the calendar (a day-grained line belongs on one), instead of the calendar
              # markup being emitted and then filtered out of the secondary panels. The document layout
              # itself (header, totals, Print) is untouched. The personal owner makes it a personal root
              # too, so the PERSONAL document surface is covered by the same fixture.
              - name: Roster
                function: Document
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: reference, type: string, length: 40 }
                  - { name: hours,     type: decimal, precision: 18, scale: 2, aggregate: true }
                relations:
                  - { name: Owner, kind: manyToOne, to: Person, personal: true }
              - name: RosterItem
                function: DocumentItem
                view: calendar
                calendar: { start: day, title: Person, initialView: month }
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: day,   type: date, required: true }
                  - { name: hours, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Roster, kind: manyToOne, to: Roster, composition: true, required: true }
                  - { name: Person, kind: manyToOne, to: Person }

              # #7358: the Duplicate cloned the header verbatim, so a copy kept the source's dates. The
              # object form of `duplicable` is what the generated document page has to render - one
              # delete per reset, one assignment per default, and `now` in the field's own shape.
              - name: Reorder
                function: Document
                duplicable:
                  defaults: { orderedOn: now, period: now, recordedAt: now, comment: "Copy" }
                  reset: [note]
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: reference,  type: string, length: 40, function: DocumentTitle }
                  # #7603: and a NEW one is dated today - `defaultValue: now`, in each field's own shape,
                  # prefilled by the page and filled by the server on a create that omits it.
                  - { name: orderedOn,  type: date, required: true, defaultValue: now }
                  - { name: period,     type: month, defaultValue: now }
                  - { name: recordedAt, type: timestamp, defaultValue: now }
                  - { name: note,       type: string, length: 100 }
                  - { name: comment,    type: string, length: 100 }
                  # #7718: every other authored default - text, a `true` checkbox, a number, a relation's
                  # `init:` - opens the create page already holding the value the server would fill.
                  - { name: channel,    type: string, length: 20, defaultValue: web }
                  - { name: rush,       type: boolean, defaultValue: true }
                  - { name: copies,     type: integer, defaultValue: 2 }
                relations:
                  - { name: Unit, kind: manyToOne, to: Unit, init: 1 }
              - name: ReorderItem
                function: DocumentItem
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: quantity,  type: decimal }
                  - { name: deliverOn, type: date, defaultValue: now }
                relations:
                  - { name: Reorder, kind: manyToOne, to: Reorder, composition: true, required: true }

              # partner: the EXTERNAL-partner mirror of personal - PartnerTicket is owned by a Person
              # (reusing identity: email; the admin seed maps the IT user), with a sensitive field.
              - name: PartnerTicket
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 200 }
                  - { name: secret,  type: decimal, sensitive: true }
                  # #7718: the partner create form shows the default too.
                  - { name: priority, type: integer, defaultValue: 3 }
                  # #8302: the partner controller checks an IBAN's check digits too.
                  - { name: refundIban, type: string, length: 34, format: iban }
                  # #9249: the partner pages show a URL field as a link too.
                  - { name: trackingUrl, type: string, length: 500, format: url }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, partner: true }
                  # #7496: the partner form builds its options apart from the others, so it carries a rule too.
                  - { name: Unit, kind: manyToOne, to: Unit, pickable: { when: [unitPrice != null] } }

              # systemWritten (#8503) on the partner surface: the partner controller refuses with 405 too.
              - name: PartnerTicketStamp
                systemWritten: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100 }
                relations:
                  - { name: PartnerTicket, kind: manyToOne, to: PartnerTicket, composition: true, required: true }

              # BPM events wave 1 (wait + boundary timers): an RFQ whose flow escalates a stale
              # review (timeout), expires past its validity date (expire), and after review parks
              # until a NON-internal reply arrives (wait via the child's back-reference).
              - name: Rfq
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: title,      type: string, length: 200 }
                  - { name: state,      type: string, length: 20 }
                  - { name: validUntil, type: date }
                  # #7369: where the step-bound notification below records what its delivery did. A
                  # literal recipient never resolves to blank, so the runtime never hits the skip
                  # branch - it is here so the Notification template's `skipped` stamp is COMPILED at
                  # publish, the same proof the other three notify templates get from their outcomes.
                  - { name: notifyOutcome, type: string, length: 128, readOnly: true }
                relations:
                  - { name: replies, kind: oneToMany, to: RfqReply }
              - name: RfqReply
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: text,     type: string, length: 200 }
                  - { name: internal, type: boolean }
                relations:
                  - { name: Rfq, kind: manyToOne, to: Rfq, composition: true, required: true }

              # #9984: the expire runtime scenario on a task with no other boundary timer. On the Rfq a
              # past validUntil and the PT2S timeout are both due at once, and the job executor may run
              # either first.
              - name: Bid
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: title,      type: string, length: 200 }
                  - { name: state,      type: string, length: 20 }
                  - { name: validUntil, type: date }

              # #8106: an event that arrives after the user task completed but before the wait
              # subscribed is kept and resumes the wait once armed; one that arrived while the task was
              # still open is not an answer to the wait after it.
              - name: Inquiry
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 200 }
                  - { name: state, type: string, length: 20 }
                relations:
                  - { name: replies, kind: oneToMany, to: InquiryReply }
              - name: InquiryReply
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string, length: 200 }
                relations:
                  - { name: Inquiry, kind: manyToOne, to: Inquiry, composition: true, required: true }

              # Step resilience (#6762): the tenant-provisioning shape - a flaky remote call retried
              # on a declared cycle, a produced secret consumed downstream and cleared, an exhausted
              # failure routed to a recorded {error} message.
              - name: Provision
                fields:
                  - { name: id,             type: integer, primaryKey: true, generated: true }
                  - { name: title,          type: string, length: 200 }
                  - { name: generatedKey,   type: string, length: 100 }
                  - { name: failureMessage, type: string, length: 500 }
                  - { name: sendFailure,    type: string, length: 500 }

              # An expected wait is a loop, not a retry (#8040): the poll below checks a state it
              # expects to change and pauses on a timed wait between checks.
              - name: Rendition
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 200 }
                  - { name: state, type: string, length: 20 }

              # The non-HTTP inbound arrivals (#6537) ingest into an entity of their own: an ingested
              # record must not start a process, or the queue/file scenarios would seed extra Inbox
              # tasks the RFQ scenarios pick up by name.
              - name: Signal
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  # Filled by the mapped arrival below from the e-mail its envelope carries - never
                  # posted as an id. Optional, so the three unmapped arrivals keep working unchanged.
                  - { name: raisedBy, kind: manyToOne, to: Person }

              # expansions: the generated child set is OWNED by the expansion, so the master's DELETE
              # has to take it with it (#6821). Nothing else would - a foreign key never becomes a
              # database constraint on this platform - so the rows would otherwise outlive the record
              # and keep counting. Asserted at runtime, both halves: the rows appear on create and are
              # gone once the master is deleted.
              - name: Retainer
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: note,      type: string, length: 200 }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
                  - { name: fee,       type: decimal, required: true }
                  - { name: periods,   type: integer, readOnly: true }

              - name: RetainerPeriod
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: dueDate, type: date }
                  - { name: amount,  type: decimal }
                relations:
                  - { name: Retainer, kind: manyToOne, to: Retainer, composition: true, required: true }

              # BPM events wave 2 (abortOn): an approval whose confirm task is cancelled the moment
              # the record is voided via the CancelApproval transition (reusing the EntryStatus seeds:
              # DRAFT 1 / CANCELLED 3). Closes the orphaned-Inbox-task hole.
              - name: Approval
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }

              # document totals: a MANAGE_DOCUMENT master whose aggregate field is also carried by its
              # line-items child gets the SYNCHRONOUS recompute in the generated DAO (not an async
              # roll-up). The recompute is triggered by a LINE change, so it must persist ONLY the total
              # columns - a full-row merge reverts a concurrent edit to any other master column.
              #
              # Bill doubles as the send-document fixture: it is a printable document (header +
              # DocumentItem child), it has a counterparty to mail one hop away (Person.email) and an
              # EntityStatus for the SendBill transition to flip - so a notify block with
              # `attach: print` is authored on a transition AND on a process step (below).
              #
              # number + history: what a REFUSED create-from must leave untouched (#7224). Bill is the
              # target of both rule-carrying create-froms below, and its repository records the
              # History create entry outside the unit of work (the document number too, before #8113) -
              # so a rule that refused AFTER the header's save burned a number of the gap-free series
              # and left a trail row for a document that never existed, once per click.
              - name: Bill
                function: Document
                history: true
                # SENT (status 2) freezes the document: the assertions below add the line write that
                # would otherwise rewrite the totals the sent PDF was rendered from (#6695).
                immutableWhen: "Status == 2"
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string,  length: 100, number: { series: Emission Bill, stampOn: create } }
                  - { name: note,   type: string,  length: 200 }
                  - { name: amount, type: decimal, aggregate: true }
                  # expression-calculated from the aggregate: the document-totals recompute must
                  # refresh it on every line change, or it stays stale/null until a header save
                  # (the unpaid-invoice Balance printed empty).
                  - { name: balanceDue, type: decimal, calculatedOnCreate: "Amount", calculatedOnUpdate: "Amount" }
                  # #7023: where the SendBill notify block records what its delivery did. A notify block
                  # is fail-soft, so without this the mail that never left was a log line and nothing
                  # else - and this instance has no SMTP, which is exactly the case being asserted.
                  - { name: sendOutcome, type: string, length: 128, readOnly: true }
                  # #7276: the date the dunning ladder below counts days from.
                  - { name: dueOn, type: date }
                relations:
                  - { name: Person, kind: manyToOne, to: Person }
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
              - name: BillLine
                function: DocumentItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                  # an item-level to-one: the print feeder must feed it per row so an items-table
                  # column can render {{Unit}} (the label, translated) or {{Unit.Name}}. Its
                  # pickable: rule (#7496) travels in the line dialog's column metadata.
                  - { name: Unit, kind: manyToOne, to: Unit, pickable: { when: [unitPrice != null], else: hide } }
              # the RECIPIENT LIST of a bill: rows that are nobody's document - they only say who
              # gets the bill's own PDF (attach: recordPrint, one document to many recipients).
              - name: BillRecipient
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: Bill,   kind: manyToOne, to: Bill, required: true }
                  - { name: Person, kind: manyToOne, to: Person }

              # #7276 dunning: the escalation LADDER (a settings table of levels and their
              # days-past-due thresholds) and the HISTORY the scheduled run writes - what was
              # actually sent, and at which level.
              - name: ReminderLevel
                function: Setting
                fields:
                  - { name: id,           type: integer, primaryKey: true, generated: true }
                  - { name: name,         type: string }
                  - { name: daysAfterDue, type: integer }
                  - { name: wording,      type: string, length: 500 }
              - name: BillReminder
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: sentOn, type: date }
                relations:
                  - { name: Bill,  kind: manyToOne, to: Bill, required: true }
                  - { name: Level, kind: manyToOne, to: ReminderLevel }

              # keyed cross-entity aggregate: a signed ledger summed per (Person, Unit) into a
              # materialised total row keyed by the same two FKs. Ledger.amount is SENSITIVE and
              # LedgerTotal is personal-rooted, so the parser must also auto-scrub LedgerTotal.total
              # (the rollup leak class, one entity further out - `total` is NOT authored sensitive).
              - name: Ledger
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, sensitive: true }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true }
                  - { name: Unit,   kind: manyToOne, to: Unit }
                checks:
                  # guard, outcome block (the default): the write FAILS when the recomputed keyed sum
                  # would fall below the minimum, and only while the config key says "true".
                  - kind: guard
                    aggregate: ledgerTotal
                    minimum: 0
                    message: 'Insufficient "balance"'
                    enabledBy: EMISSION_BLOCK_NEGATIVE_LEDGER
              - name: LedgerTotal
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true, personal: true }
                  - { name: Unit,   kind: manyToOne, to: Unit }

              # the two NON-BLOCKING guard outcomes on one source: the write is persisted either way,
              # `task` stamps the boolean marker a process decision branches on (park it on a hold
              # step), `reject` files the record with the rejected status (EntryStatus seed 3).
              - name: Booking
                fields:
                  - { name: id,              type: integer, primaryKey: true, generated: true }
                  - { name: days,            type: decimal }
                  - { name: withinAllowance, type: boolean }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true }
                  - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                checks:
                  - kind: guard
                    aggregate: bookingAllowance
                    minimum: 0
                    outcome: task
                    marker: withinAllowance
                    message: Over the allowance
                  - kind: guard
                    aggregate: bookingAllowance
                    minimum: 0
                    outcome: reject
                    setStatus: 3
                    message: No allowance left
              - name: BookingAllowance
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: remaining, type: decimal }
                relations:
                  - { name: Person, kind: manyToOne, to: Person, required: true }

              # manyToMany: materialised into the intermediate entity CourseTag - a real link table
              # with both foreign keys, edited as a detail grid of the course. The keyword used to
              # parse and generate NOTHING, which is why the link table + a round-tripping link row
              # are asserted here and not only in the parser's unit test.
              - name: Course
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
                relations:
                  - { name: tags, kind: manyToMany, to: Tag }
              - name: Tag
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              # resolves: (#6712) the effective-dated register lookup and, crucially, what happens
              # AFTER it succeeds. Zone is the match key, Inspector is what gets resolved, Duty is the
              # register whose validity period decides which Inspector was on duty on the patrol's date.
              - name: Zone
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Inspector
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              # The register: exactly ONE to-one to Inspector (what `set:` resolves), the match key,
              # and the period. Two rows for one Zone with non-overlapping windows, so only the row
              # covering the patrol's date can match - a lookup that ignored the period would pick the
              # wrong Inspector rather than none, which is the failure worth catching.
              - name: Duty
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: validFrom, type: date }
                  - { name: validTo,   type: date }
                relations:
                  - { name: Zone,      kind: manyToOne, to: Zone }
                  - { name: Inspector, kind: manyToOne, to: Inspector }
              # The record the lookup fills in. Its status is routed by the outcome, and that status
              # write is the transition the generates below is bound to.
              - name: Patrol
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: visitedAt, type: date }
                  - { name: outcome,   type: string, length: 20 }
                relations:
                  - { name: Zone,      kind: manyToOne, to: Zone }
                  - { name: Inspector, kind: manyToOne, to: Inspector }
                  - { name: Status,    kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
              # The downstream proof: this exists only if the automatic resolution published
              # "-transitioned". The back-reference to Patrol is also the at-most-once guard.
              - name: PatrolReport
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 100 }
                relations:
                  - { name: Patrol, kind: manyToOne, to: Patrol }

              # generates step axis + mode: append (#6800): a shipment whose flow is observed at two
              # moments, a log the observations are APPENDED to (several rows per source - the
              # cardinality the at-most-once create-from could not express), and a summary minted
              # ONCE for the same source on the same axis.
              - name: Shipment
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
              - name: ShipmentLog
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: step, type: string, length: 100 }
                relations:
                  - { name: Shipment, kind: manyToOne, to: Shipment }
              - name: ShipmentSummary
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Shipment, kind: manyToOne, to: Shipment }

              # expansions: the stay's from-to span generates one night row per day and spreads the
              # total across them. Asserted at RUNTIME because what the reconciliation promises is a
              # property of the rows, not of the source: an edited span keeps the rows whose day
              # survives it (dirigible #6817).
              - name: Stay
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: fromDate, type: date }
                  - { name: toDate,   type: date }
                  - { name: total,    type: decimal }
                  - { name: nights,   type: integer, readOnly: true }
              - name: StayNight
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: day,    type: date }
                  - { name: amount, type: decimal }
                relations:
                  - { name: Stay, kind: manyToOne, to: Stay, composition: true, required: true }

              # A capacity roll-up with a status (#7016): Pledge.paid = sum of its payments against
              # Pledge.total, Status -> SETTLED / PARTIAL as they arrive - and BACK to what the payment
              # found when they go away again, through the hidden DisplacedStatus column.
              - name: PledgeStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 50 }
              - name: Pledge
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: total,   type: decimal, precision: 18, scale: 2 }
                  - { name: paid,    type: decimal, precision: 18, scale: 2 }
                  - { name: balance, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Status, kind: manyToOne, to: PledgeStatus }
              # A junction guarded on BOTH its parents (#7448): a payment is a composition child of its
              # pledge AND draws on a fund's budget. Two capacity roll-ups name PledgePayment, so its
              # repository must carry TWO overdraw checks - only the first used to be emitted, and the
              # second roll-up generated its sum, balance and handlers with nothing behind them.
              - name: PledgeFund
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: budget,      type: decimal, precision: 18, scale: 2 }
                  - { name: allocated,   type: decimal, precision: 18, scale: 2 }
                  - { name: unallocated, type: decimal, precision: 18, scale: 2 }
              - name: PledgePaymentStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 50 }
              - name: PledgePayment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                relations:
                  - { name: Pledge, kind: manyToOne, to: Pledge, composition: true, required: true }
                  - { name: Fund,   kind: manyToOne, to: PledgeFund }
                  - { name: Status, kind: manyToOne, to: PledgePaymentStatus, function: EntityStatus, init: ACTIVE }
            """;

    // Still the entities list, in a constant of its own for the same 65535-byte reason as the glue
    // below. The two FILE families (#7623): #7568 put a drop of every system-owned column at the top
    // of the generated save(), which is the create path of the attachment upload and the snapshot
    // mint - both assign exactly those columns - and this IT stayed green through it, having
    // declared neither. Its own readOnly columns are written through updateProperties by jobs,
    // notifications and task write-backs, which never reach save().
    private static final String INTENT_YAML_FILES = """
              # share: (#8613) - the issued copy may be handed out through a link while the condition
              # holds, by the one role the fixture declares; a link serves the newest copy (#9566).
              - name: Archive
                function: Document
                share: { when: "title != Draft", copy: ArchiveCopy, serves: latest, roles: [Payroll] }
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 60, required: true, function: DocumentTitle }
              - name: ArchiveLine
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Archive, kind: manyToOne, to: Archive, composition: true, required: true }
              # function: Attachment - the upload stores the file and a row describing it. Caption is
              # the one ordinary column, so a forged create can show an authored value kept while the
              # five system-owned ones are dropped.
              - name: ArchiveFile
                function: Attachment
                fields:
                  - { name: caption, type: string, length: 60 }
                relations:
                  - { name: Archive, kind: manyToOne, to: Archive, composition: true, required: true }
              # function: Snapshot - the immutable, versioned copy minted from the document's own
              # print feeder. Nobody uploads one: the delegate assigns the same five columns plus
              # Version and saves it.
              - name: ArchiveCopy
                function: Snapshot
                relations:
                  - { name: Archive, kind: manyToOne, to: Archive, composition: true, required: true }
            """;

    // The rest of the same fixture. It is a SECOND constant only because a Java string constant
    // caps at 65535 UTF-8 bytes and the entities above reach it; `concat` keeps the joined value out
    // of the constant pool, which a `+` would not (the compiler folds it back into one over-long
    // constant). Nothing about the model is split - the two halves are one document.
    private static final String INTENT_YAML_GLUE =
            """
                    aggregates:
                      - name: ledgerTotal
                        of: Ledger
                        op: sum
                        sum: amount
                        by: [Person, Unit]
                        into: LedgerTotal
                        field: total
                      - name: bookingAllowance
                        of: Booking
                        op: sum
                        sum: days
                        by: [Person]
                        into: BookingAllowance
                        field: remaining

                    # auto-sensitive derivation: totalCost sums the SENSITIVE ClaimLine.cost into the
                    # personal-rooted Claim - the parser must mark the target sensitive automatically
                    # (the leak class where the leaf is scrubbed but its total travels the my wire).
                    # totalCost is NOT authored sensitive on purpose.
                    rollups:
                      - { name: claimCost, entity: ClaimLine, via: Claim, field: totalCost, op: sum, of: cost }
                      - { name: pledgePaid, entity: PledgePayment, via: Pledge, field: paid, op: sum, of: amount,
                          capacity: total, balance: balance, status: Status, statusWhenFull: 3, statusWhenPartial: 2 }
                      # WHICH rows a capacity roll-up counts (#7542): a cancelled allocation must stop consuming
                      # the fund's budget, or the fund stays exhausted for ever and the replacement allocation
                      # can never be made. The same clauses narrow the asynchronous recompute AND the
                      # synchronous overdraw guard, so the stored balance and the enforced ceiling agree.
                      - name: fundAllocated
                        entity: PledgePayment
                        via: Fund
                        field: allocated
                        op: sum
                        of: amount
                        capacity: budget
                        balance: unallocated
                        where:
                          - { field: Status, op: ne, value: CANCELLED }
                        message: "This fund has only {remaining} left of {capacity}; this allocation asks {requested}."

                    expansions:
                      - name: retainer-periods
                        from: Retainer
                        into: RetainerPeriod
                        unit: month
                        between: { start: startDate, end: endDate }
                        map: { dueDate: period }
                        spread: { total: fee, into: amount, round: 2 }
                        count: periods
                      - name: nights
                        from: Stay
                        into: StayNight
                        between: { start: fromDate, end: toDate }
                        map: { day: period }
                        spread: { total: total, into: amount, round: 2 }
                        count: nights

                    # collection-driven generation: the monthly job creates one Claim per Person and,
                    # under each, one ClaimLine per working day of the month (amount defaulted).
                    schedules:
                      - name: monthly-claims
                        cron: "0 0 4 1 * *"
                        entity: Person
                        generate:
                          to: Claim
                          # run: month natural key (#7106) - a re-run in the same month finds the Claim the
                          # first tick filed instead of minting a duplicate. The guard ranges over `filed`
                          # (the sole date-typed `now` default), NOT the month-typed `Period` (#7229); the
                          # emitted .between(...) over a LocalDate column is compiled by the publish below.
                          unique: [Person, { run: month }]
                          map: { Person: id }
                          defaults: { note: monthly, Period: now, filed: now, recordedAt: now }
                          children:
                            - to: ClaimLine
                              parent: Claim
                              forEach: { days: workingDays }
                              dayField: day
                              defaults: { amount: 8 }

                      # the dunning run: a notify fan-out whose per-row relation loads (the recipient, the
                      # render language) and attachment render sit INSIDE the fail-soft try (#7233). It never
                      # fires here (the 1st at 05:00); it is in this fixture to be COMPILED at publish - the
                      # engine IT pins the ordering over emitted text, this one proves the moved block builds.
                      - name: overdue-bills
                        cron: "0 0 5 1 * *"
                        entity: Bill
                        notify:
                          to: Person.email
                          subject: "Reminder: bill {note}"
                          body: "Dear {Person.name}, your bill is still open: {recordUrl}"
                          # #7488: the marked-up alternative - compiled here, the escaped values included.
                          html: '<p>Dear {Person.name}, your bill is <a href="{recordUrl}">still open</a>.</p>'
                          attach: print
                          languageFrom: Person.locale
                          outcome: sendOutcome

                      # #7276: a tick that BOTH records and mails, escalating by how overdue the bill is. It
                      # never fires here (the 1st of January at 07:00); it is in this fixture so the combined
                      # job - the ladder lookup, the level written into the natural key, the guard that gates
                      # the send - is COMPILED by the publish below, which is the only proof it builds.
                      - name: bill-dunning
                        cron: "0 0 7 1 1 *"
                        entity: Bill
                        where:
                          - { field: dueOn, op: lt, value: CURRENT_DATE }
                        escalate:
                          ladder: ReminderLevel
                          after: daysAfterDue
                          since: dueOn
                          into: Level
                        generate:
                          to: BillReminder
                          unique: [Bill, Level]
                          map: { Bill: id }
                          defaults: { sentOn: now }
                        notify:
                          to: Person.email
                          subject: "Bill {note} - {escalation.name}"
                          body: "{escalation.wording}"

                      # #7385: the operations mailbox a sweep reports to differs per environment, so the
                      # address is a configuration KEY read at send time rather than a literal. It never fires
                      # here (the 1st of January at 06:00); it is in this fixture so the Configurations.get
                      # recipient is COMPILED by the publish below - a String expression where the templates
                      # used to paste a quoted literal.
                      - name: stuck-bills
                        cron: "0 0 6 1 1 *"
                        entity: Bill
                        where:
                          - { field: dueOn, op: lt, value: CURRENT_DATE }
                        notify:
                          to: "@config:BILLING_OPS_EMAIL"
                          subject: "Bill {note} has not moved"
                          body: "It may need an operator."

                      # #7384: the staleness sweep - the flagship use of a relative moment (#6764) - reads the
                      # `audit: true` CreatedAt column, which generates as a java.time.Instant. Emitted as a
                      # LocalDateTime, Hibernate refused to bind it and the tick threw before reading a single
                      # row, so this one is TRIGGERED below rather than only compiled: the bind is what the run
                      # proves, and it happens whether or not the query matches. Both renderings of a timestamp
                      # moment are on the same tick - the time amount (an Instant offset by a Duration) and the
                      # calendar one (a month, which has no fixed length in seconds and is applied on the
                      # calendar of the run's own zone). The cron is the 1st of January at 06:00, so nothing
                      # else ever fires it, and nothing is a month old inside a test run, so it mails nobody.
                      - name: stale-claims
                        cron: "0 0 6 1 1 ?"
                        entity: Claim
                        where:
                          - { field: CreatedAt, op: lt, value: "CURRENT_TIMESTAMP-PT30M" }
                          - { field: UpdatedAt, op: ge, value: "CURRENT_TIMESTAMP-P1M" }
                        notify:
                          to: Person.email
                          subject: "Claim {note} has not moved"
                          body: "Still open: {recordUrl}"

                    processes:
                      # Two mints in ONE run (#7623): the copy's Version increments while the document it
                      # copies keeps its identity, and both mints go through the repository's save() with the
                      # five file columns and Version assigned by the delegate.
                      - name: ArchiveMint
                        trigger: { onCreate: Archive }
                        steps:
                          - { name: mintFirst,  kind: serviceTask, args: { delegate: gen.events.ArchiveSnapshotGenerator, next: mintSecond } }
                          - { name: mintSecond, kind: serviceTask, args: { delegate: gen.events.ArchiveSnapshotGenerator, next: minted } }
                          - { name: minted, kind: end }

                      # assignee: personal - the confirm task lands in exactly the owner's Inbox (the IT
                      # runs as admin, mapped by the Person seed below).
                      - name: ClaimConfirm
                        trigger: { onCreate: Claim }
                        steps:
                          - { name: confirm, kind: userTask, args: { assignee: personal } }
                          - { name: end, kind: end }

                      # wait + boundary timers: review escalates after 2s (non-cancelling - the task stays),
                      # expires when validUntil passes (cancelling - the task is withdrawn), and once
                      # reviewed the flow parks until a non-internal reply resumes it.
                      - name: RfqFlow
                        trigger: { onCreate: Rfq }
                        steps:
                          - name: review
                            kind: userTask
                            args:
                              assignee: reviewer
                              timeout: { after: PT2S, then: escalate }
                              expire: { until: validUntil, then: markExpired }
                              next: awaitReply
                          - { name: escalate,    kind: serviceTask, args: { setField: state, value: ESCALATED, next: end } }
                          - { name: markExpired, kind: serviceTask, args: { setField: state, value: EXPIRED, next: end } }
                          - { name: awaitReply,  kind: wait, args: { onCreate: RfqReply, via: Rfq, when: "internal == false", next: markReplied } }
                          - { name: markReplied, kind: serviceTask, args: { setField: state, value: REPLIED, next: end } }
                          - { name: end, kind: end }

                      # #9984: expire as the only boundary timer of its task, so a past validUntil has one
                      # outcome.
                      - name: BidFlow
                        trigger: { onCreate: Bid }
                        steps:
                          - name: vet
                            kind: userTask
                            args:
                              assignee: reviewer
                              expire: { until: validUntil, then: markExpired }
                              next: end
                          - { name: markExpired, kind: serviceTask, args: { setField: state, value: EXPIRED, next: end } }
                          - { name: end, kind: end }

                      # #8106: the PT3S pause is the window between the user task and the wait - an
                      # event inside it used to be dropped, parking the instance forever.
                      - name: InquiryFlow
                        trigger: { onCreate: Inquiry }
                        steps:
                          - { name: answer,      kind: userTask, args: { assignee: reviewer, next: settle } }
                          - { name: settle,      kind: wait, args: { after: PT3S, next: awaitReply } }
                          - { name: awaitReply,  kind: wait, args: { onCreate: InquiryReply, via: Inquiry, next: markReplied } }
                          - { name: markReplied, kind: serviceTask, args: { setField: state, value: REPLIED, next: end } }
                          - { name: end, kind: end }

                      # generates step axis (#6800): every step is a serviceTask, so both observed moments -
                      # dispatch REACHED and settle COMPLETED - fire without any inbox interaction. The two
                      # appending create-froms and the one at-most-once create-from below bind to them.
                      - name: ShipmentFlow
                        trigger: { onCreate: Shipment }
                        steps:
                          # The written value is authored prose and is emitted as a Java string literal, so
                          # the quote in it is the #7295 assertion on the setter delegate.
                          - { name: dispatch, kind: serviceTask, args: { setField: note, value: 'DISPATCHED "in full"', next: settle } }
                          - { name: settle,   kind: serviceTask, args: { setField: note, value: SETTLED, next: end } }
                          - { name: end, kind: end }

                      # stampOn (#7874): the setter is the whole step - the repository stamps ApprovedAt with it.
                      - name: PermitApproval
                        trigger: { onCreate: Permit }
                        steps:
                          - { name: markApproved, kind: serviceTask, args: { setRelationField: Status, value: APPROVED, next: end } }
                          - { name: end, kind: end }

                      # abortOn: voiding the approval (CancelApproval -> status 3) cancels the confirm task.
                      - name: ApprovalFlow
                        trigger: { onCreate: Approval }
                        abortOn: { status: [3] }
                        steps:
                          - { name: confirm, kind: userTask, args: { assignee: approver } }
                          - { name: end, kind: end }

                      # TWO flows on ONE record (#6862): ApprovalFlow above starts on create and stamps the
                      # record; this one starts when that record is voided. While the at-most-once guard read
                      # the single ProcessId, this second flow never started for any record the first had
                      # already stamped - silently, with no log line and no visible symptom.
                      - name: VoidedFollowUp
                        trigger: { onTransition: Approval, when: "Status == CANCELLED" }
                        steps:
                          - { name: filed, kind: end }

                      # step resilience (#6762): the flaky call succeeds on its LAST declared attempt (the
                      # delegate counts invocations, so GeneratedKey == KEY-3 pins the R<count+1> cycle),
                      # the produced secret flows through `uses` into the writer and is cleared once it
                      # completes, and the doomed call after the hold exhausts its single retry and routes
                      # its FINAL attempt's message into the record via {error}. The writer is bound with a
                      # `call:` naming its Java source (#8009): it runs on the delegate path, not as a
                      # JavaScript task, so the KEY-3 on the record is also proof that the call ran.
                      - name: ProvisionFlow
                        trigger: { onCreate: Provision }
                        vars:
                          - { name: apiKey, clearAfter: storeKey }
                        steps:
                          - name: flakyCall
                            kind: serviceTask
                            args:
                              delegate: custom.FlakyProvisioner
                              produces: [apiKey]
                              retry: { count: 2, every: PT2S }
                              onError: recordFailure
                              next: storeKey
                          - name: storeKey
                            kind: serviceTask
                            args: { call: custom/ProvisionKeyWriter.java, uses: [apiKey], next: notifyOwner }
                          # a SEND declaring its own resilience (#7056): this instance has no SMTP, so the
                          # delivery cannot succeed - which is the case being asserted. The exhausted retry
                          # routes the FINAL attempt's message onto the record and the flow CARRIES ON to the
                          # hold, instead of the send dead-lettering and stopping the process where it stands.
                          - name: notifyOwner
                            kind: serviceTask
                            args:
                              notify: { to: owner@example.com, subject: "Provisioned {title}", body: "Ready." }
                              retry: { count: 1, every: PT1S }
                              onError: recordSendFailure
                              next: hold
                          - name: recordSendFailure
                            kind: serviceTask
                            args: { setField: sendFailure, value: "{error}", next: hold }
                          - name: hold
                            kind: userTask
                            args: { assignee: operator, next: doomedCall }
                          - name: doomedCall
                            kind: serviceTask
                            args:
                              delegate: custom.DoomedProvisioner
                              retry: { count: 1, every: PT2S }
                              onError: recordFailure
                              next: end
                          - name: recordFailure
                            kind: serviceTask
                            args: { setField: failureMessage, value: "{error}", next: end }
                          - { name: end, kind: end }

                      # timed wait (#8040): the check answers RUNNING twice, and each answer pauses the
                      # instance on a timer - never a failed job - before the third check answers DONE.
                      - name: RenditionPoll
                        trigger: { onCreate: Rendition }
                        vars:
                          - { name: renditionState }
                        steps:
                          - { name: checkRendition, kind: serviceTask, args: { delegate: custom.RenditionChecker, produces: [renditionState], next: renditionDone } }
                          - { name: renditionDone,  kind: decision,    args: { if: "renditionState == 'DONE'", then: markRendered, else: pause } }
                          - { name: pause,          kind: wait,        args: { after: PT1S, next: checkRendition } }
                          - { name: markRendered,   kind: serviceTask, args: { setField: state, value: DONE, next: end } }
                          - { name: end, kind: end }

                      # a SENDING step: the serviceTask's whole work is the mail about the trigger record.
                      # It attaches a REPORT rather than the record's own document (the transition below
                      # covers that one), and the Bills this test creates carry no Person - so at runtime the
                      # delegate takes its no-recipient no-op path BEFORE any render, which is exactly what
                      # must not stall a flow.
                      - name: BillFlow
                        trigger: { onCreate: Bill }
                        steps:
                          - name: mailBill
                            kind: serviceTask
                            args:
                              notify:
                                to: Person.email
                                subject: "Bill {note}"
                                body: "Dear {Person.name}, your bill totals {amount}."
                                html: "<p>Dear <b>{Person.name}</b>, your bill totals {amount}.</p>"
                                # attach a parameterized REPORT (#6931): the report runs scoped to THIS
                                # record's values and the rendered PDF rides along. `minTotal` declares an
                                # `initial`, so binding it is REQUIRED - left unbound it would stay at that
                                # one fixed slice and every recipient would be mailed the same rows.
                                attach:
                                  report: ClaimsByUnit
                                  bind: { minTotal: amount, note: note }
                              next: shareBill
                          # the MIRROR of the per-row fan-out: the rows are only the recipient list, and the
                          # document is the BILL's - rendered once (and not at all when nobody is invited,
                          # which is the path this test's Bills take) and attached to every message.
                          - name: shareBill
                            kind: serviceTask
                            args:
                              notify:
                                forEach: BillRecipient
                                to: Person.email
                                subject: "Bill {record.note}"
                                # {recordUrl} in a fan-out links the ROW - what THIS message is about -
                                # while {record.note} above reads the anchor. Two different scopes, both
                                # explicit.
                                body: "Dear {Person.name}, the bill is attached. Your copy: {recordUrl}"
                                html: "<p>Dear {Person.name}, bill <b>{record.note}</b> is attached.</p>"
                                attach: recordPrint
                              next: end
                          - { name: end, kind: end }

                    # The glue EVENT AXIS (#6537): a notification and an integration bound to a process STEP
                    # rather than to an entity lifecycle event. The emitter inserted at the step boundary
                    # publishes the RFQ on the step topic, and these ordinary listeners consume it - so the
                    # emitter sits in the middle of the RfqFlow scenarios below: were it broken, the review
                    # task would never appear and the timeout/expire/wait assertions would fail. The recipient
                    # is a LITERAL so the send is really attempted and cannot succeed (no SMTP on this
                    # instance) - the flow must run through the step regardless. The integration's URL comes
                    # from a configuration key that is not set here, which is the listener's documented no-op.
                    notifications:
                      - name: rfqReviewPending
                        event: { onStepReached: { process: RfqFlow, step: review } }
                        to: ops@example.com
                        subject: "RFQ {title} awaits review"
                        body: "A reviewer must handle it."
                        html: "<p>RFQ <b>{title}</b> awaits a reviewer.</p>"
                        outcome: notifyOutcome

                    integrations:
                      - name: pushRfqReplied
                        event: { onStepCompleted: { process: RfqFlow, step: markReplied } }
                        method: POST
                        url: "@config:EMISSION_RFQ_WEBHOOK"

                    # The non-HTTP inbound arrivals (#6537): the same JSON record, saved through the same
                    # repository, arriving on a queue or dropped as a file into a polled folder.
                    inbound:
                      - { name: signalHook,  path: /signal, create: Signal }
                      - { name: signalQueue, source: { queue: emission-signals }, create: Signal }
                      - { name: signalDrop,  source: { folder: target/inbox-emission, cron: "0/2 * * * * ?" }, create: Signal }
                      # Mapping on arrival (#6769): the payload is an ENVELOPE, so a gate decides whether this
                      # app understands it and a map projects it onto the record - including the business key
                      # (an e-mail) that becomes the raisedBy relation. The three arrivals above declare
                      # neither key, which is what keeps them proving the unmapped path at the same time.
                      - name: signalEnvelope
                        source: { queue: emission-signal-envelopes }
                        accept: { type: signal.raised, version: 1 }
                        create: Signal
                        map:
                          note:     message
                          raisedBy: { lookup: Person, by: email, from: raisedBy }

                    # The departure half (#6767): the same record leaving on a queue, as a DECLARED envelope
                    # rather than the row as stored. The guard keeps an internal note off the wire, which is
                    # the assertion that the `when` of the event axis reaches a publisher at all. It is the
                    # LIST form - the implicit AND (#6957) - which this axis used to stringify into its scalar
                    # pattern and render as `true`, so a two-term guard let EVERY record depart (#7289).
                    outbound:
                      - name: publishSignal
                        event: { onCreate: Signal, when: ["note != internal", "note != secret"] }
                        to: { queue: emission-signals-out }
                        payload:
                          type: "signal.raised"
                          version: 1
                          messageId: "{uuid}"
                          tenantId: "{tenant}"
                          note: note

                    # transitions: the guarded on-demand status flip - Cancel is allowed only on a DRAFT
                    # entry with nothing paid (Calc semantics: a null field reads as 0, so a never-paid
                    # entry passes).
                    transitions:
                      - { name: RetryDeliveryAttempt, forEntity: DeliveryAttempt, from: [3], setStatus: 1, label: Retry }
                      - name: CancelEntry
                        forEntity: Entry
                        from: [1]
                        setStatus: 3
                        when: "Paid == 0"
                        label: Cancel
                        icon: ban
                      - name: PostDoc
                        forEntity: Doc
                        from: [1]
                        setStatus: 2
                        label: Post
                        icon: check
                      - name: VoidDoc
                        forEntity: Doc
                        from: [2]
                        setStatus: 3
                        label: Void
                        icon: ban
                      - name: CancelApproval
                        forEntity: Approval
                        from: [1]
                        setStatus: 3
                        label: Cancel
                        icon: ban
                      # stampOn (#7874): the button only flips the status - the repository stamps ApprovedAt.
                      - name: ApproveClearance
                        forEntity: Clearance
                        from: [OPEN, REOPENED]
                        setStatus: APPROVED
                        label: Approve
                        icon: check
                      # The transition the event-driven create-from below listens for (#6711): posting the slip
                      # is what mints the voucher - the test never calls the create-from to get one.
                      - name: PostSlip
                        forEntity: Slip
                        from: [DRAFT]
                        setStatus: POSTED
                        label: Post
                        icon: check
                      # Voiding the GENERATED document is what releases the slip's one-shot slot (#6814): the
                      # create-from's at-most-once guard steps over a voucher whose status stage is `cancelled`,
                      # so the slip can be generated from again. Nothing about the create-from declares this -
                      # the seeds' `stage:` classification is what says the voided voucher no longer counts.
                      - name: VoidVoucher
                        forEntity: Voucher
                        from: [DRAFT]
                        setStatus: CANCELLED
                        label: Void
                        icon: ban
                      # send-document: the transition mails AFTER the flip commits, with the bill's own print
                      # rendered to PDF and attached. The recipient is a LITERAL so the runtime always gets past
                      # the recipient check and actually attempts the attachment - which cannot succeed on this
                      # instance (no print template in the CMS, no SMTP configured). That is the point: the flip
                      # must still return 200 with the status written. Fail-soft is the contract.
                      - name: SendBill
                        forEntity: Bill
                        from: [1]
                        setStatus: 2
                        label: Send
                        icon: mail
                        notify:
                          to: ops@example.com
                          subject: "Bill {note}"
                          body: "Please find the bill attached. Open it here: {recordUrl}"
                          html: '<p>Please find the bill attached. <a href="{recordUrl}">Open it here</a>.</p>'
                          attach: print
                          # #7023: stamp what the delivery did on the record, and publish -notifyFailed when it
                          # did not leave - the trace the notification below binds.
                          outcome: sendOutcome
                          # languageFrom: the counterparty decides the language the attached print renders in.
                          languageFrom: Person.locale
                          # fileName (#6899): a self-describing name instead of the bare document number. The
                          # {A|B} fallback covers the optional note (blank on most bills, and then the
                          # counterparty names the file), and the hop adds a relation the message text - a
                          # LITERAL recipient - never mentions, so the pattern's own load must be declared.
                          fileName: "BILL_{note|Person.name}"

                    # postings + reverses (red storno): a POSTED Doc posts one balanced Entry (debit +
                    # credit); a VOIDED Doc posts the reversal - the SAME lines negated on the SAME sides,
                    # linked to the original through Entry.Storno, fail-soft when nothing was posted.
                    postings:
                      # #7703: the target carries immutableInPeriod, so this posting asks the register before
                      # it writes and says which document it left unposted - and its reopen sweeps re-run it.
                      - name: freightPosting
                        event: { onCreate: Consignment }
                        creates: FreightEntry
                        backReference: Consignment
                        map: { entryDate: shippedOn }
                        items:
                          - { amount: "Value" }
                      - name: docPosting
                        event: { onTransition: Doc, when: "Status == 2" }
                        creates: Entry
                        backReference: Doc
                        map: { date: date }
                        items:
                          # Party: source-FK copy (#6533) - the debit line carries Doc.Party as its dimension.
                          - { debit: "Amount", Party: Party, weight: "Amount" }
                          - { credit: "Amount" }
                      - name: docStorno
                        event: { onTransition: Doc, when: "Status == 3" }
                        reverses: docPosting
                        storno: Storno
                      # onCreate (#6421): the lifecycle-less Payment posts on its INSERT - no status guard.
                      - name: paymentPosting
                        event: { onCreate: Payment }
                        creates: Entry
                        backReference: Payment
                        map: { date: date }
                        items:
                          - { debit: "Amount" }
                          - { credit: "Amount" }

                    # Computed create-from item lines (#6555): the list form of generates.items builds a fixed
                    # synthetic line from EXPRESSIONS over the source Slip - a Calc amount, a {} interpolated
                    # string, and a when guard - instead of mirroring a source child 1:1. The target items child
                    # (VoucherLine) is resolved automatically. Enforcement lives in the generated Generate.java.
                    #
                    # It is ALSO event-driven (#6711): posting a Slip mints the Voucher with nobody clicking,
                    # while `button: true` keeps the click as the second trigger - so both halves must share one
                    # at-most-once guard (the Voucher.Slip back-reference the map writes). The status is named,
                    # not numbered.
                    generates:
                      # A SYSTEM write dated inside a period (#7590): the create-from copies the period's own
                      # start date onto the booking and writes through the repository - never a controller -
                      # so only a repository-side period lock can refuse it.
                      - name: booking-from-period
                        from: AccountingPeriod
                        to: LedgerBooking
                        map:
                          bookedOn: startDate
                        defaults:
                          amount: 5.00
                      - name: voucher-from-slip
                        from: Slip
                        to: Voucher
                        event: { onTransition: Slip, when: "Status == POSTED" }
                        button: true
                        map:
                          Slip: id
                          # A one-hop relation.field source: the create-from loads the Slip's EntryStatus row by
                          # its foreign key and copies the NAME off it - the snapshot an audit trail needs, which
                          # `map:` could not express while a source had to be a property of the row itself.
                          slipStatusName: Status.name
                        defaults:
                          refNumber: "AUTO"
                          date: now
                        items:
                          - note: "Slip {label}"
                            amount: "Total * 2"
                            when: "Total != 0"
                      # generates on the step axis with mode: append (#6800). TWO appending rules share the
                      # target AND the back-reference on purpose: that is legal under append (each row records
                      # a different moment), where mode: once would make the second one a permanent no-op.
                      # `button: true` on the second keeps the click, which appends as well - append is the
                      # ABSENCE of a guard, not a state-aware one.
                      - name: log-dispatch
                        from: Shipment
                        to: ShipmentLog
                        event: { onStepReached: { process: ShipmentFlow, step: dispatch }, mode: append }
                        map:
                          Shipment: id
                        defaults:
                          step: "dispatch"
                      - name: log-settle
                        from: Shipment
                        to: ShipmentLog
                        event: { onStepCompleted: { process: ShipmentFlow, step: settle }, mode: append }
                        button: true
                        map:
                          Shipment: id
                        defaults:
                          step: "settle"
                      # the DEFAULT cardinality on the very same axis: one summary per shipment, and a click
                      # after the event hands back the one that exists instead of minting a second.
                      - name: summary-from-shipment
                        from: Shipment
                        to: ShipmentSummary
                        event: { onStepCompleted: { process: ShipmentFlow, step: settle } }
                        button: true
                        map:
                          Shipment: id
                        defaults:
                          note: "summary"
                      # Prompted create-from (#6685): a per-record action that collects the input the source
                      # cannot derive (here: a manual line's note + amount) before creating a composition
                      # child. The prompted values are posted with the source id and set on the target after
                      # map/defaults; a missing required input answers 400 before anything is written.
                      - name: add-voucher-line
                        from: Voucher
                        to: VoucherLine
                        label: Add Manual Line
                        map:
                          Voucher: id
                        prompt:
                          - { field: note }
                          - { field: amount, required: true }
                      # The automatic half of the same axis: the create-from below is triggered by a status
                      # the REGISTER LOOKUP wrote, not by a button and not by a workflow step. The lookup
                      # persists that status with a targeted write, which publishes no event of its own, so
                      # this entry only ever fires if the lookup announces the transition itself.
                      - name: report-from-patrol
                        from: Patrol
                        to: PatrolReport
                        event: { onTransition: Patrol, when: "Status == POSTED" }
                        map:
                          Patrol: id
                        defaults:
                          note: "AUTO"
                      # The MIRROR items form with a source-row rule (#7091): the stay's nights become the
                      # bill's lines, but only the ones the rule qualifies. Before this, `items:` cloned every
                      # row - an unapproved or empty one was billed at the same footing as a good one, and since
                      # the target refuses a line missing a required value, ONE bad row could stop the whole
                      # document from being generated at all with nothing the intent could say about it.
                      #
                      # Skipping is the default. The rule reads a moment (CURRENT_DATE), so what qualifies moves
                      # with the clock of the run - the point of reusing the `where` a schedule's query carries.
                      - name: bill-from-stay
                        from: Stay
                        to: Bill
                        label: Bill the nights so far
                        items:
                          from: StayNight
                          to: BillLine
                          where:
                            - { field: day, op: le, value: CURRENT_DATE }
                          map:
                            Amount: amount
                        defaults:
                          note: "from stay"
                      # The other reading of the same rule (`refuse:`): an unqualified row stops the whole
                      # create-from, naming the rows. Dropping a rejected line silently and billing it silently
                      # are both wrong, for different months - which one a document means is the author's call.
                      - name: checked-bill-from-stay
                        from: Stay
                        to: Bill
                        label: Bill the whole stay
                        items:
                          from: StayNight
                          to: BillLine
                          where:
                            - { field: amount, op: gt, value: 0 }
                          refuse: 'Stay night carries no "amount"'
                          map:
                            Amount: amount
                        defaults:
                          note: "from stay, checked"

                    # resolves: (#6712) fill Patrol.Inspector from the Duty row whose validity period covers
                    # the patrol's date, stamp the outcome, and route the record by status. The status write is
                    # the point of the coverage: it is a transition like any other, and the generates entry
                    # above is bound to it - so this asserts the AUTOMATIC path reaches the same consumers the
                    # manual one does, which is exactly what silently did not happen.
                    resolves:
                      - name: assign-inspector
                        event: { onCreate: Patrol }
                        set: Inspector
                        from: Duty
                        match: { Zone: Zone }
                        between: { start: validFrom, end: validTo, value: visitedAt }
                        outcome: outcome
                        found: { setStatus: POSTED }

                    # The roles the model issues - and the ones a `visibleTo:` field may name.
                    permissions:
                      - { role: Payroll, description: May see what people are paid }

                    reports:
                      # A report grouping by a MULTILINGUAL nomenclature: its label column must be translated
                      # for the caller's Accept-Language exactly as the entity list page next to it is, or the
                      # two disagree on the same value (dirigible #6544).
                      - name: ClaimsByUnit
                        source: Claim
                        dimensions: [Unit]
                        measures: ["count(*)"]
                        # User-set parameters: rendered above the report and bound into its WHERE. Both
                        # targets are NULLABLE and unset on the seeded claims, so the unparameterized call
                        # below is the assertion that a declared parameter does not narrow the report before
                        # anyone touches it - a plain `>= :minTotal` would drop both rows on a NULL total.
                        parameters:
                          - { name: minTotal, target: totalCost, op: ge, initial: "0" }
                          - { name: note, target: note, op: like }
                      # A report parameter's `initial:` is authored prose bound on every call, and the
                      # generated repository writes it into a Java string literal - a quote in it used to
                      # end that literal and fail the compile of the whole module (#7295). Its own report,
                      # because the fallback narrows every unparameterized call by construction.
                      - name: ClaimNotes
                        source: Claim
                        dimensions: [note]
                        measures: ["count(*)"]
                        parameters:
                          - { name: search, target: note, op: like, initial: 'O''Neil "the" note' }
                      # A to-one dimension shows the party's name but groups by its key too: two parties
                      # sharing a name are two rows, never one crediting each with the other's coupons (#8102).
                      - name: CouponsByParty
                        source: Coupon
                        dimensions: [party]
                        measures: ["count(*)"]
                      # aging (#7888): the open amount (debit - credit) of every live entry, bucketed by days
                      # past its date as of the report's own asOf parameter - which defaults to the day the
                      # report is run, resolved per request by the generated repository.
                      - name: EntryAging
                        source: Entry
                        dimensions: [Account.name]
                        aging: { due: date, amount: "debit - credit", buckets: [30, 60, 90] }
                      # union (#7946): the same open amounts read as TWO members - each entry's debit, and its
                      # credit negated - so the union view, each member's own filter and lifecycle scope, and
                      # the aging over it are published, synchronized and run like any report.
                      - name: EntryAgingUnion
                        union:
                          - { source: Entry, counterparty: Account, date: date, due: date, amount: debit, filter: "debit <> 0" }
                          - { source: Entry, counterparty: Account, date: date, due: date, amount: "-credit", filter: "credit <> 0" }
                        dimensions: [counterparty]
                        aging: { buckets: [30, 60, 90] }
                      # kind: statement (#6938): the line classification is emitted as a generated
                      # <REPORT>_LINES .view artifact - published with the project and provisioned by the
                      # ViewsSynchronizer AFTER the tables - and the .report keeps a thin windowed join over
                      # it, so the generated repository never carries the statement's structure as one giant
                      # Java literal (the #6936 class). MISS matches no account on purpose: a declared line
                      # renders (with 0) even when nothing selects into it; TOTAL is flattened arithmetic.
                      - name: EntrySheet
                        kind: statement
                        source: Entry
                        date: date
                        debit: debit
                        credit: credit
                        account: Account.name
                        lines:
                          - { code: CASH,  label: Vault cash, accounts: "Vault*",   measure: closingNetDebit }
                          - { code: MISS,  label: Missing,    accounts: "Nothing*", measure: closingNetDebit }
                          - { code: TOTAL, label: Total,      sum: [CASH, MISS] }
                      # kind: statement on the CASH BASIS (#7857) - the direct-method cash-flow statement.
                      # The lines read the cash each counter-account's postings carried in entries touching
                      # 50*, and the per-entry cash totals are a second generated .view beside the _LINES one.
                      - name: CashFlow
                        kind: statement
                        source: CashVoucherLine
                        date: CashVoucher.bookedOn
                        debit: debit
                        credit: credit
                        account: LedgerAccount.code
                        cashAccounts: "50*"
                        lines:
                          - { code: OP.IN,    label: Receipts from customers, accounts: "41*", measure: periodCredit }
                          - { code: OP.SALES, label: Cash sales,              accounts: "70*", measure: periodCredit }
                          - { code: OP.OUT,   label: Payments to suppliers,   accounts: "40*", measure: periodDebit }
                          - { code: OP,       label: Operating,               sum: [OP.IN, OP.SALES], less: [OP.OUT] }
                          - { code: INV,      label: Investing,               less: [INV.OUT] }
                          - { code: INV.OUT,  label: Equipment bought,        accounts: "20*", measure: periodDebit }
                          - { code: FIN,      label: Financing,               accounts: "15*", measure: periodCredit }
                          - { code: NET,      label: Net cash flow,           sum: [OP, INV, FIN] }
                      # kind: ledger (#7887) - the account card over the same voucher ledger. LedgerAccount is
                      # a tree, and the group 50 holds the desk 5010 and the bank 5030: its card lists both
                      # accounts' lines, with the running balance carried across them and across pages.
                      - name: CashCard
                        kind: ledger
                        source: CashVoucherLine
                        date: CashVoucher.bookedOn
                        debit: debit
                        credit: credit
                        account: LedgerAccount
                        columns: [LedgerAccount.code]
                        correspondence: LedgerAccount.code
                      # orderBy + a relative-period filter (#8435): the debit turnover per account, largest
                      # first, over a window spelt in moments - the seeded vouchers (2026-02) fall inside
                      # it on any run date, so the figures are fixed while the moment SQL really runs.
                      - name: DebitByAccount
                        source: CashVoucherLine
                        dimensions: [LedgerAccount.code]
                        measures: ["sum(debit)"]
                        filter: "debit > 0 and CashVoucher.bookedOn >= START_OF_YEAR-P100Y and CashVoucher.bookedOn < CURRENT_DATE+P1D"
                        orderBy: [{ field: "sum(debit)", dir: desc }]
                      # Relative moments as parameter initials (#8506): the window moves with the calendar
                      # without a regen, and a request value still wins. The seeded vouchers (2026-02) lie
                      # inside [START_OF_YEAR-P100Y, START_OF_MONTH+P1M-P1D] on any run date, and none lies
                      # on or after CURRENT_DATE+P1D - so the second report is empty only if the moment
                      # really resolves to a date at run time.
                      - name: DebitInWindow
                        source: CashVoucherLine
                        dimensions: [LedgerAccount.code]
                        measures: ["sum(debit)"]
                        filter: "debit > 0"
                        orderBy: [{ field: "sum(debit)", dir: desc }]
                        parameters:
                          - { name: fromDay, target: CashVoucher.bookedOn, op: ge, initial: START_OF_YEAR-P100Y }
                          - { name: toDay, target: CashVoucher.bookedOn, op: le, initial: "START_OF_MONTH + P1M - P1D" }
                      - name: DebitFromTomorrow
                        source: CashVoucherLine
                        dimensions: [LedgerAccount.code]
                        measures: ["sum(debit)"]
                        filter: "debit > 0"
                        parameters:
                          - { name: fromDay, target: CashVoucher.bookedOn, op: ge, initial: CURRENT_DATE+P1D }
                      # period: (#8506) - the from/to pair of the default preset's moments, plus the presets
                      # the report page offers. The seeded vouchers (2026-02) lie outside the last 30 days on
                      # any run date after 2026-03, so the default window is empty and an explicit one is not.
                      - name: DebitInPeriod
                        source: CashVoucherLine
                        dimensions: [LedgerAccount.code]
                        measures: ["sum(debit)"]
                        filter: "debit > 0"
                        orderBy: [{ field: "sum(debit)", dir: desc }]
                        period: { target: CashVoucher.bookedOn, default: last30Days, presets: [last30Days, previousMonth, yearToDate] }

                    seeds:
                      - name: people
                        entity: Person
                        rows:
                          - { id: 1, name: Admin, email: admin }
                          - { id: 2, name: Other, email: other@example.com }
                      # The base tariff is row 2, NOT row 1: a calculated FK that resolved to 1 could be a
                      # coincidence (a first row, a stray default), one that resolves to 2 can only be the
                      # action having run and matched on `base`.
                      - name: period-statuses
                        entity: PeriodStatus
                        rows:
                          - { id: 1, name: OPEN }
                          - { id: 2, name: CLOSED }
                      - name: tariffs
                        entity: Tariff
                        rows:
                          - { id: 1, name: Promotional, base: false }
                          - { id: 2, name: Standard,    base: true }
                      - name: claims
                        entity: Claim
                        rows:
                          - { id: 1, note: mine,    rate: 50, Person: 1, Unit: 1 }
                          - { id: 2, note: foreign, rate: 70, Person: 2, Unit: 1 }
                      - name: parties
                        entity: Party
                        rows:
                          - { id: 1, name: Acme }
                      # stage: what each status MEANS to the lifecycle (#6645) - metadata, never a column of
                      # the seeded table. Consumed by a report's `scope:` and by the event-driven create-from's
                      # at-most-once guard, which steps over a target retired into `cancelled`/`void` (#6814).
                      # variant: the badge colour a row declares, over its stage (#8373) - metadata too.
                      - name: entry-statuses
                        entity: EntryStatus
                        rows:
                          - { id: 1, name: DRAFT,     stage: draft }
                          - { id: 2, name: POSTED,    stage: live }
                          - { id: 3, name: CANCELLED, stage: cancelled, variant: warning }
                      - name: pledge-statuses
                        entity: PledgeStatus
                        rows:
                          - { id: 1, name: OPEN }
                          - { id: 2, name: PARTIAL }
                          - { id: 3, name: SETTLED }
                      - name: clearance-statuses
                        entity: ClearanceStatus
                        rows:
                          - { id: 1, name: OPEN }
                          - { id: 2, name: APPROVED }
                          - { id: 3, name: REOPENED }
                          - { id: 4, name: CLOSED }
                      - name: permit-statuses
                        entity: PermitStatus
                        rows:
                          - { id: 1, name: SUBMITTED }
                          - { id: 2, name: APPROVED }
                      - name: pledge-payment-statuses
                        entity: PledgePaymentStatus
                        rows:
                          - { id: 1, name: ACTIVE,    stage: live }
                          - { id: 2, name: CANCELLED, stage: cancelled }
                      - name: channels
                        entity: Channel
                        rows:
                          - { id: 1, name: Email,  active: true }
                          - { id: 2, name: Social, active: true }
                          - { id: 3, name: Print,  active: true }
                      # The subset value is seeded by the relation's authored name and lands in the normative
                      # shape - a quoted csv cell ("1,3"); the second row proves an omitted set stays null.
                      # Authored out of order and with a repeat on purpose: a seed reaches the table through
                      # neither the form nor the repository (CSVIM inserts straight into the database), so the
                      # ordering and de-duplication have to happen when the CSV is written (#6897).
                      - name: bulletins
                        entity: Bulletin
                        rows:
                          - { id: 1, title: Welcome, channels: "3,1,3" }
                          - { id: 2, title: Plain }
                      - name: zones
                        entity: Zone
                        rows:
                          - { id: 1, name: North }
                      - name: inspectors
                        entity: Inspector
                        rows:
                          - { id: 1, name: Early }
                          - { id: 2, name: Late }
                      # Two duties for one zone, windows that do not overlap: the visit's date falls inside
                      # the SECOND, so resolving to inspector 2 can only mean the period was honoured - a
                      # lookup that matched on the zone alone would answer 1 (or refuse as ambiguous).
                      - name: duties
                        entity: Duty
                        rows:
                          - { id: 1, Zone: 1, Inspector: 1, validFrom: "2020-01-01", validTo: "2020-12-31" }
                          - { id: 2, Zone: 1, Inspector: 2, validFrom: "2021-01-01", validTo: "2021-12-31" }
                      - name: units
                        entity: Unit
                        rows:
                          - { id: 1, name: Piece }
                      - name: units-bg
                        entity: Unit
                        language: bg
                        rows:
                          - { id: 1, name: "Брой" }
                      # A seed row carrying a RELATION column (Parent) - the regression for the silent
                      # unknown-key drop: the emitted CSV must contain the FK column and BOTH rows must
                      # import (a dropped NOT-NULL-relevant column makes CSVIM skip rows silently).
                      - name: accounts
                        entity: Account
                        rows:
                          - { id: 1, name: Assets }
                          - { id: 2, name: Cash, Parent: 1 }
                          # Vault exists for the EntrySheet statement report: only the seeded ledger rows
                          # below reference it, so no runtime-created Entry can drift its figures.
                          - { id: 3, name: Vault, Parent: 1 }
                      # The little ledger the EntrySheet statement reads: 100 debit against 40 credit on the
                      # same account - closingNetDebit must net the two BEFORE the line sums (= 60), which is
                      # the arithmetic a string assertion cannot vouch for.
                      - name: ledger-entries
                        entity: Entry
                        rows:
                          - { id: 901, date: "2026-01-10", debit: 100, Account: 3, Status: 2 }
                          - { id: 902, date: "2026-01-11", credit: 40, Account: 3, Status: 2 }
                      # The CashFlow ledger: the cash accounts (50*) move by +300 -120 -200 +1000 +0 +100 =
                      # 1080 - which the three sections must add up to. Voucher 5 is a desk-to-bank transfer
                      # (no cash flow), voucher 6 spreads 100 cash over 75 receivable and 25 sales by amount.
                      - name: ledger-accounts
                        entity: LedgerAccount
                        rows:
                          - { id: 8, code: "50" }
                          - { id: 1, code: "5010", Parent: 8 }
                          - { id: 2, code: "5030", Parent: 8 }
                          - { id: 3, code: "4110" }
                          - { id: 4, code: "4010" }
                          - { id: 5, code: "2040" }
                          - { id: 6, code: "1510" }
                          - { id: 7, code: "7010" }
                      - name: cash-vouchers
                        entity: CashVoucher
                        rows:
                          - { id: 1, bookedOn: "2026-02-01" }
                          - { id: 2, bookedOn: "2026-02-05" }
                          - { id: 3, bookedOn: "2026-02-10" }
                          - { id: 4, bookedOn: "2026-02-12" }
                          - { id: 5, bookedOn: "2026-02-15" }
                          - { id: 6, bookedOn: "2026-02-20" }
                      - name: cash-voucher-lines
                        entity: CashVoucherLine
                        rows:
                          - { id: 11, debit: 300,   CashVoucher: 1, LedgerAccount: 1 }
                          - { id: 12, credit: 300,  CashVoucher: 1, LedgerAccount: 3 }
                          - { id: 21, debit: 120,   CashVoucher: 2, LedgerAccount: 4 }
                          - { id: 22, credit: 120,  CashVoucher: 2, LedgerAccount: 2 }
                          - { id: 31, debit: 200,   CashVoucher: 3, LedgerAccount: 5 }
                          - { id: 32, credit: 200,  CashVoucher: 3, LedgerAccount: 1 }
                          - { id: 41, debit: 1000,  CashVoucher: 4, LedgerAccount: 2 }
                          - { id: 42, credit: 1000, CashVoucher: 4, LedgerAccount: 6 }
                          - { id: 51, debit: 50,    CashVoucher: 5, LedgerAccount: 2 }
                          - { id: 52, credit: 50,   CashVoucher: 5, LedgerAccount: 1 }
                          - { id: 61, debit: 100,   CashVoucher: 6, LedgerAccount: 1 }
                          - { id: 62, credit: 75,   CashVoucher: 6, LedgerAccount: 3 }
                          - { id: 63, credit: 25,   CashVoucher: 6, LedgerAccount: 7 }
                    """;

    /** The whole fixture, as the two halves above spell it. */
    // Still the entities list, for the same 65535-byte reason. A posting whose TARGET is locked by a
    // fiscal period (#7703): the lock is enforced in the target's repository (#7590), but the posting
    // runs on a listener after its source committed - so a closed period dropped the post where
    // nobody was listening, and reopening the period published nothing the posting binds.
    private static final String INTENT_YAML_PERIOD_POSTING = """
              - name: Consignment
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: shippedOn, type: date, required: true }
                  - { name: value,    type: decimal }
              # The posting's target, locked by the very register LedgerBooking is locked by.
              - name: FreightEntry
                immutableInPeriod: { period: AccountingPeriod, date: entryDate }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: entryDate, type: date, required: true }
                relations:
                  - { name: Consignment, kind: manyToOne, to: Consignment }
              - name: FreightEntryLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: FreightEntry, kind: manyToOne, to: FreightEntry, composition: true, required: true }
              # The voucher ledger the CashFlow statement reads (#7857) - its own entities, so no
              # other fixture's postings can drift the cash-flow figures.
              - name: CashVoucher
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: bookedOn, type: date, required: true }
              # A tree (#7887): the CashCard ledger of a group account lists its leaves' lines.
              - name: LedgerAccount
                hierarchy: Parent
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
                relations:
                  - { name: Parent, kind: manyToOne, to: LedgerAccount }
              - name: CashVoucherLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: CashVoucher,   kind: manyToOne, to: CashVoucher, composition: true, required: true }
                  - { name: LedgerAccount, kind: manyToOne, to: LedgerAccount, required: true }
            """;

    // Still the entities list, for the same 65535-byte reason. stampOn (#7874): a field records when
    // its
    // record ENTERED a status, written by the repository in the same statement as the move. Clearance
    // is moved by a button (into APPROVED) and by the plain REST surface (into REOPENED and CLOSED);
    // its lifecycle leads back into APPROVED, so a re-entry re-stamps, and has no edge from OPEN to
    // CLOSED, so a refused move can be shown to stamp nothing. Permit is the workflow half: a create
    // lands in SUBMITTED and the flow's setter moves it to APPROVED, each arrival stamped with no step
    // of its own.
    private static final String INTENT_YAML_STATUS_STAMPS = """
              - name: ClearanceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 50 }
              - name: Clearance
                lifecycle:
                  edges:
                    - { from: OPEN,     to: [APPROVED] }
                    - { from: APPROVED, to: [REOPENED, CLOSED] }
                    - { from: REOPENED, to: [APPROVED] }
                fields:
                  - { name: id,         type: integer, primaryKey: true, generated: true }
                  - { name: note,       type: string, length: 60 }
                  - { name: approvedAt, type: timestamp, stampOn: { status: APPROVED } }
                  - { name: closedOn,   type: date, stampOn: { status: CLOSED } }
                relations:
                  - { name: Status, kind: manyToOne, to: ClearanceStatus, function: EntityStatus, init: OPEN }
              - name: PermitStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 50 }
              - name: Permit
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: note,        type: string, length: 60 }
                  - { name: submittedAt, type: timestamp, stampOn: { status: SUBMITTED } }
                  - { name: approvedAt,  type: timestamp, stampOn: { status: APPROVED } }
                relations:
                  - { name: Status, kind: manyToOne, to: PermitStatus, function: EntityStatus, init: SUBMITTED }
            """;

    // Still the entities list. single: (#8101): a Tender's base flag is fleet-wide and changes hands
    // on a create or an update; a Purse's base flag changes hands within its tender only, and its
    // preferred flag refuses a second holder in the tender with 409. A Denomination's and a Till's base
    // flags are required (#8700): fleet-wide and per denomination, the holder never gives them up. A
    // Coin defaults to the Mint holding the base flag (init: { flag: }, #8683).
    private static final String INTENT_YAML_SINGLE_FLAGS = """
              - name: Tender
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 10 }
                  - { name: base, type: boolean, single: true }
              - name: Purse
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: label,     type: string, length: 30 }
                  - { name: base,      type: boolean, single: { per: Tender } }
                  - { name: preferred, type: boolean, single: { per: Tender, onConflict: refuse } }
                relations:
                  - { name: Tender, kind: manyToOne, to: Tender }
              - name: Denomination
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, length: 10 }
                  - { name: base, type: boolean, single: { required: true } }
              - name: Till
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: label, type: string, length: 30 }
                  - { name: base,  type: boolean, single: { per: Denomination, required: true } }
                relations:
                  - { name: Denomination, kind: manyToOne, to: Denomination }
              - name: Mint
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 30 }
                  - { name: base, type: boolean, single: true }
              - name: Coin
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: face, type: string, length: 10 }
                relations:
                  - { name: Mint, kind: manyToOne, to: Mint, init: { flag: base } }
            """;

    // Still the entities list. init: { from, valueFrom } (#9305): a Docket starts in the status its
    // Routing names - a seeded ClearanceStatus, data on the Routing row - and its lifecycle takes that
    // status as its start. A Routing that names none, or no Routing, gives none, and the required
    // Status is then refused.
    private static final String INTENT_YAML_INIT_FROM = """
              - name: Routing
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 30 }
                relations:
                  - { name: StartStatus, kind: manyToOne, to: ClearanceStatus }
              - name: Docket
                lifecycle:
                  edges:
                    - { from: OPEN,     to: [APPROVED] }
                    - { from: REOPENED, to: [APPROVED] }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Routing, kind: manyToOne, to: Routing }
                  - { name: Status, kind: manyToOne, to: ClearanceStatus, function: EntityStatus, required: true,
                      init: { from: Routing, valueFrom: StartStatus } }
            """;

    // Still the entities list. unique: { ignoreCase: true } (#8095): a login and an e-mail address are
    // one key in any letter case, stored as typed.
    private static final String INTENT_YAML_UNIQUE_IGNORE_CASE = """
              - name: Login
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: username, type: string, length: 50, unique: { ignoreCase: true } }
                  - { name: email,    type: string, length: 200, format: email, unique: { ignoreCase: true } }
            """;

    // Still the entities list. normalize: emptyToNull (#8492): an optional unique VAT number stores a
    // blank as NULL, so any number of records without one never collide on ''. normalize: phone
    // (#8920): a national or 00-prefixed mobile is stored in its international form.
    private static final String INTENT_YAML_EMPTY_TO_NULL =
            """
                      - name: Registrant
                        fields:
                          - { name: id,        type: integer, primaryKey: true, generated: true }
                          - { name: vatNumber, type: string, length: 20, unique: true, normalize: [trim, emptyToNull], pattern: '^[A-Z]{2}[0-9]{8,10}$' }
                          - { name: mobile,    type: string, length: 20, normalize: [strip: " -.()", { phone: { default: "+359" } }], pattern: '^\\+[1-9][0-9]{6,14}$', patternMessage: "Enter the mobile number with its country code" }
                    """;

    // Still the entities list. A list column may show a record's child rows (#8295): a team member's
    // list shows the skills it was granted - a to-one's display text and a field's value - as the
    // texts of its TeamMemberSkill rows.
    private static final String INTENT_YAML_COLLECTION_COLUMNS = """
              - name: Skill
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Team
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: members, kind: oneToMany, to: TeamMember }
              - name: TeamMember
                list: [email, skills.skill, skills.grantedBy, joinedOn]
                fields:
                  - { name: id,       type: integer, primaryKey: true, generated: true }
                  - { name: email,    type: string }
                  - { name: joinedOn, type: date }
                relations:
                  - { name: Team,   kind: manyToOne, to: Team, composition: true }
                  - { name: skills, kind: oneToMany, to: TeamMemberSkill }
              - name: TeamMemberSkill
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: grantedBy, type: string }
                relations:
                  - { name: TeamMember, kind: manyToOne, to: TeamMember, composition: true }
                  - { name: skill,      kind: manyToOne, to: Skill }
              # Where a field sits on the record page (#8369): a long read-only digest in the main
              # column rather than the narrow rail, and a technical token on no generated page at all.
              - name: TeamNote
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: title,     type: string, length: 100 }
                  - { name: digest,    type: text, readOnly: true, placement: main }
                  - { name: syncToken, type: string, length: 64, readOnly: true, placement: hidden }
                  # What an empty value reads as (#8605): the rail shows "Not scheduled", not a hidden row.
                  - { name: reviewBy,  type: date, readOnly: true, emptyText: Not scheduled }
                relations:
                  - { name: Team, kind: manyToOne, to: Team, composition: true }
              # The record page is titled with the record's label and declares the line under it
              # (#8370): the due date and the team, nothing the model did not name.
              - name: TeamOrder
                label: "{team.name} / {number}"
                subtitle: [dueDate, team]
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: number,  type: string, length: 20 }
                  - { name: dueDate, type: date }
                  - { name: notes,   type: text }
                relations:
                  - { name: team, kind: manyToOne, to: Team }
              # Banners on the record page (#8371): one read off the latest row of a related register,
              # with the transition that fixes it, and one on the record's own status.
              - name: DeliveryStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }
              - name: Delivery
                label: "{number}"
                related:
                  - { entity: DeliveryAttempt }
                banners:
                  - text: "The last attempt failed: {failure}"
                    variant: negative
                    related: { entity: DeliveryAttempt, row: latest, when: "status == 3" }
                    action: RetryDeliveryAttempt
                  - text: "This delivery is on hold."
                    variant: warning
                    when: "status == 2"
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }
                relations:
                  - { name: status, kind: manyToOne, to: DeliveryStatus, function: EntityStatus }
              - name: DeliveryAttempt
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: failure, type: string, length: 500, readOnly: true }
                relations:
                  - { name: delivery, kind: manyToOne, to: Delivery }
                  - { name: status,   kind: manyToOne, to: DeliveryStatus, function: EntityStatus }
            """;

    private static final String INTENT_YAML = INTENT_YAML_ENTITIES.concat(INTENT_YAML_FILES)
                                                                  .concat(INTENT_YAML_PERIOD_POSTING)
                                                                  .concat(INTENT_YAML_STATUS_STAMPS)
                                                                  .concat(INTENT_YAML_SINGLE_FLAGS)
                                                                  .concat(INTENT_YAML_INIT_FROM)
                                                                  .concat(INTENT_YAML_UNIQUE_IGNORE_CASE)
                                                                  .concat(INTENT_YAML_EMPTY_TO_NULL)
                                                                  .concat(INTENT_YAML_COLLECTION_COLUMNS)
                                                                  .concat(INTENT_YAML_GLUE);

    @Autowired
    private IRepository repository;
    @Autowired
    private RestAssuredExecutor restAssuredExecutor;
    @Autowired
    private SynchronizationProcessor synchronizationProcessor;
    @Autowired
    private DataSourcesManager dataSourcesManager;

    /** The Bill series' prefix - the series a refused create-from must not advance (#7224). */
    private static final String BILL_NUMBER_PREFIX = "EB-";

    /**
     * The module's series declaration - AUTHORED next to app.intent (like .roles), never generated; the
     * .numbers synchronizer provisions it per tenant at publish. Prefix ER- in a total width of 8 →
     * {@code ER-00001}; the Bill series is shaped the same way, {@code EB-00001}.
     */
    private static final String NUMBERS_JSON = "{\"series\": [{\"name\": \"Emission Receipt\", \"prefix\": \"ER-\", \"size\": 8},"
            + " {\"name\": \"Emission Bill\", \"prefix\": \"" + BILL_NUMBER_PREFIX + "\", \"size\": 8}]}";

    /**
     * The hand-written half of a calculated action: the contract is that the developer authors the
     * class under {@code custom/} (never {@code gen/}, which is wiped on regeneration) and the
     * generated repository calls it. Written here as the fixture's own source so the IT exercises the
     * REAL arrangement - an action resolved as a Spring bean that reads another table - rather than
     * asserting a call to a class that does not exist. A generated repository referencing a missing
     * class would fail the whole client-Java batch and with it every REST assertion in this gate.
     *
     * <p>
     * Returning an already-set value unchanged is part of the documented contract, not defensive
     * coding: the action runs on EVERY create, so without it a caller's explicit pick would be
     * overwritten. Both directions are asserted at runtime.
     */
    private static final String TARIFF_ACTION_JAVA = """
            package custom;

            import java.util.List;

            import org.eclipse.dirigible.components.data.store.java.repository.Criteria;
            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.db.CalculatedField;

            import gen.emission.data.quote.QuoteEntity;
            import gen.emission.data.tariff.TariffEntity;
            import gen.emission.data.tariff.TariffRepository;

            @Component
            public class QuoteTariffAction implements CalculatedField<Object, Integer> {

                @Override
                public Integer calculate(Object entity) {
                    QuoteEntity quote = (QuoteEntity) entity;
                    if (quote.Tariff != null) {
                        return quote.Tariff;
                    }
                    List<TariffEntity> base = new TariffRepository().findAll(Criteria.create()
                                                                                    .eq("Base", true));
                    return base.isEmpty() ? null : base.get(0).Id;
                }
            }
            """;

    /**
     * The flaky remote call of the resilience scenario: fails on its first two invocations and succeeds
     * on the third, producing the declared {@code apiKey} step data with the attempt count baked in -
     * so the record asserting {@code KEY-3} pins the declared retry cycle to exactly one initial
     * attempt plus {@code count: 2} further ones.
     */
    private static final String FLAKY_PROVISIONER_JAVA = """
            package custom;

            import java.util.concurrent.atomic.AtomicInteger;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            public class FlakyProvisioner implements JavaDelegate {

                private static final AtomicInteger ATTEMPTS = new AtomicInteger();

                @Override
                public void execute(DelegateExecution execution) {
                    int attempt = ATTEMPTS.incrementAndGet();
                    if (attempt < 3) {
                        throw new IllegalStateException("schema provisioning failed (attempt " + attempt + ")");
                    }
                    execution.setVariable("apiKey", "KEY-" + attempt);
                }
            }
            """;

    /**
     * The consumer of the produced step data: writes the {@code apiKey} process variable onto the
     * record through the generated repository's targeted write (the sanctioned system-column path).
     */
    private static final String PROVISION_KEY_WRITER_JAVA = """
            package custom;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            import gen.emission.data.provision.ProvisionRepository;

            public class ProvisionKeyWriter implements JavaDelegate {

                @Override
                public void execute(DelegateExecution execution) {
                    Object key = execution.getVariable("Id");
                    Object apiKey = execution.getVariable("apiKey");
                    if (!(key instanceof Number id) || apiKey == null) {
                        return;
                    }
                    new ProvisionRepository().updateProperty(id.intValue(), "GeneratedKey", apiKey.toString());
                }
            }
            """;

    /**
     * The always-failing call: its declared {@code retry: { count: 1 }} allows exactly two attempts, so
     * the {@code {error}} message the record ends with must be the SECOND attempt's - proving the
     * conversion fires precisely on the exhausted attempt, not the first.
     */
    private static final String DOOMED_PROVISIONER_JAVA = """
            package custom;

            import java.util.concurrent.atomic.AtomicInteger;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            public class DoomedProvisioner implements JavaDelegate {

                private static final AtomicInteger ATTEMPTS = new AtomicInteger();

                @Override
                public void execute(DelegateExecution execution) {
                    throw new IllegalStateException("partner registration refused (attempt " + ATTEMPTS.incrementAndGet() + ")");
                }
            }
            """;

    /**
     * The check of the timed-wait poll (#8040): reads the state once per call, RUNNING on the first two
     * checks of an instance and DONE on the third, counting in the instance's own {@code checks}
     * variable so the history pins how often the loop ran.
     */
    private static final String RENDITION_CHECKER_JAVA = """
            package custom;

            import org.flowable.engine.delegate.DelegateExecution;
            import org.flowable.engine.delegate.JavaDelegate;

            public class RenditionChecker implements JavaDelegate {

                @Override
                public void execute(DelegateExecution execution) {
                    Object previous = execution.getVariable("checks");
                    int checks = previous instanceof Number number ? number.intValue() + 1 : 1;
                    execution.setVariable("checks", checks);
                    execution.setVariable("renditionState", checks < 3 ? "RUNNING" : "DONE");
                }
            }
            """;

    @Test
    void generated_code_contains_every_feature_enforcement_and_the_published_app_enforces_it() {
        writeIntent(INTENT_YAML);
        writeProjectFile("emission.numbers", NUMBERS_JSON);
        writeProjectFile("custom/QuoteTariffAction.java", TARIFF_ACTION_JAVA);
        writeProjectFile("custom/FlakyProvisioner.java", FLAKY_PROVISIONER_JAVA);
        writeProjectFile("custom/ProvisionKeyWriter.java", PROVISION_KEY_WRITER_JAVA);
        writeProjectFile("custom/DoomedProvisioner.java", DOOMED_PROVISIONER_JAVA);
        writeProjectFile("custom/RenditionChecker.java", RENDITION_CHECKER_JAVA);
        // Generate: the models AND the code from them, in one call - the production path. The engine
        // runs each recipe with the template and parameters the project's .settings declare, so a
        // parameter-gated producer (javaRuntime gates the leafOnly repository class, say) is exercised
        // exactly as it is for a developer.
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE_URL)
                                                          .then()
                                                          .statusCode(200)
                                                          // Every attribute the model sets is read by a template or claimed by a stage
                                                          // (#9123).
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        // The intent engine runs the model-to-code recipes itself, in the same call: assert each one
        // succeeded instead of replaying them from here.
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }

        assertEmission();
        assertInitFlagEmission();
        assertInitFromEmission();
        assertFieldPlacementEmission();
        assertFieldEmptyTextEmission();
        assertRecordHeaderEmission();
        assertBannerEmission();
        assertShareEmission();

        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        assertTextColumnKeepsItsDeclaredWidth();
        assertRuntimeEnforcement();
        assertNowDefaultRuntime();
        assertAgreeGuardsTheParentsRuntime();
        assertOwnSideAgreeOnASelfReferenceRuntime();
        assertRelationDimensionGroupsByKeyRuntime();
        assertSystemWrittenRefusedOnEverySurface();
        assertStatusStampsRuntime();
        assertSingleFlagsRuntime();
        assertRequiredSingleFlagsRuntime();
        assertInitFlagRuntime();
        assertInitFromRuntime();
        assertUniqueIgnoringCaseRuntime();
        assertEmptyToNullRuntime();
        assertPhonePrefixRuntime();
        assertTimedWaitRuntime();
        assertEarlyWaitEventRuntime();
        assertCollectionColumnsRuntime();
        assertFieldPlacementRuntime();
        assertFieldEmptyTextRuntime();
        assertRecordHeaderRuntime();
    }

    /**
     * The record page's title and subtitle (#8370): titled with the stored label, captioned with the
     * entity name, and the line under it exactly the declared {@code subtitle:} values - an entity
     * without one has no line.
     */
    private void assertRecordHeaderEmission() {
        String page = contentOf("gen/emission/js/components/pages/TeamOrder/TeamOrderFormPage.js");
        assertTrue(page.contains("const label = record ? record.Name : null;"),
                "the record page must title itself with the stored label: " + page);
        String subtitle = page.substring(page.indexOf("subtitleParts() {"), page.indexOf("summaryLine() {"));
        assertTrue(subtitle.contains("this.loadedRecord.DueDate, 'DATE'") && subtitle.contains("this.loadedRecord.Team, 'DROPDOWN'"),
                "the subtitle must print the declared values: " + subtitle);
        assertTrue(subtitle.indexOf("DueDate") < subtitle.indexOf("this.loadedRecord.Team"),
                "the subtitle keeps the declared order: " + subtitle);
        assertFalse(subtitle.contains("Number") || subtitle.contains("Notes") || subtitle.contains("Name,"),
                "the subtitle must print nothing the model did not declare: " + subtitle);
        String view = contentOf("gen/emission/views/TeamOrder/TeamOrder-form.html");
        assertTrue(view.contains("data-record-caption") && view.contains("data-record-subtitle") && view.contains(":title=\"part.title\""),
                "the record page must render the caption and the subtitle parts with their tooltips: " + view);
        String plain = contentOf("gen/emission/js/components/pages/Team/TeamFormPage.js");
        String plainSubtitle = plain.substring(plain.indexOf("subtitleParts() {"), plain.indexOf("summaryLine() {"));
        assertFalse(plainSubtitle.contains("this.loadedRecord."), "an entity without subtitle: has no subtitle line: " + plainSubtitle);
    }

    /**
     * {@code share:} (#8613): the repository answers whether a record is still shareable with the
     * declared condition, the controller carries the three link endpoints behind the declared roles and
     * serves the stored copy only, the document page mounts the links section - and an entity that does
     * not declare it gets none of it.
     */
    private void assertShareEmission() {
        String repositoryCode = contentOf("gen/emission/data/archive/ArchiveRepository.java");
        assertTrue(
                repositoryCode.contains("org.eclipse.dirigible.components.engine.share.ShareSubject")
                        && repositoryCode.contains("public static final String SHARE_SUBJECT = \"")
                        && repositoryCode.contains("return entity != null && !java.util.Objects.equals(entity.Title, \"Draft\");")
                        && repositoryCode.contains("ArchiveCopyRepository().findAll("),
                "the repository must contribute the share subject with the declared condition, and read the issued copy: "
                        + repositoryCode);
        // serves: latest (#9566): an Archive's link serves the record's newest stored copy.
        assertTrue(
                repositoryCode.contains("servedFile(String recordId,")
                        && repositoryCode.contains("var issued = issuedCopy(Integer.valueOf(recordId));"),
                "a serves: latest entity must answer its newest stored copy for a link: " + repositoryCode);
        String controller = contentOf("gen/emission/api/archive/ArchiveController.java");
        assertTrue(controller.contains("@Get(\"/{id}/share-links\")") && controller.contains("@Post(\"/{id}/share-links\")")
                && controller.contains("@Delete(\"/{id}/share-links/{linkId}\")") && controller.contains("if (!isInAnyRole(\"Payroll\")) {")
                && controller.contains("ArchiveRepository.issuedCopy(id)") && controller.contains("issued.StoragePath, issued.FileName,"),
                "the controller must gate the link endpoints by the declared role and serve the stored copy: " + controller);
        String page = contentOf("gen/emission/js/components/pages/Archive/ArchiveDocumentPage.js");
        assertTrue(page.contains("shareWhen: [{ property: 'Title', equal: false, value: 'Draft' }],"),
                "the page must carry the condition the Create link button shows by: " + page);
        String view = contentOf("gen/emission/views/Archive/Archive-document.html");
        assertTrue(view.contains("x-data=\"shareLinksPanel(apiPath, id)\""), "the document page must mount the links section: " + view);
        assertTrue(contentOf("gen/emission/index.html").contains("/shell/js/components/shareLinksPanel.js"),
                "the shell must load the links panel");
        String plainController = contentOf("gen/emission/api/team/TeamController.java");
        assertFalse(plainController.contains("share-links"), "an entity without share: has no link route: " + plainController);
        assertFalse(contentOf("gen/emission/data/team/TeamRepository.java").contains("ShareSubject"),
                "an entity without share: contributes no share subject");
    }

    /**
     * Banners on the record page (#8371): the page carries both banners - the related one pointed at
     * the register's controller and the transition's descriptor, the own-field one at the record's
     * status - evaluates them where the record loads, and renders each that holds as an alert; the
     * catalog seeds their texts.
     */
    private void assertBannerEmission() {
        String page = contentOf("gen/emission/js/components/pages/Delivery/DeliveryFormPage.js");
        assertTrue(
                page.contains("{ key: 'Delivery1', text: 'The last attempt failed: {Failure}', variant: 'negative', when: [],")
                        && page.contains("row: 'latest', when: [{ property: 'Status', equal: true, value: '3' }] }")
                        && page.contains("subject: 'DeliveryAttempt', dates: [], actionId: '" + PROJECT
                                + "-DeliveryAttempt-RetryDeliveryAttempt' }"),
                "the related banner must carry its register, its condition and its action: " + page);
        assertTrue(page.contains(
                "{ key: 'Delivery2', text: 'This delivery is on hold.', variant: 'warning', when: [{ property: 'Status', equal: true, value: '2' }],"),
                "the own-field banner must carry the record's condition: " + page);
        assertTrue(page.contains("/DeliveryAttemptController', fkProperty: 'Delivery', primaryKey: 'Id'"),
                "the related banner reads the register's controller by its foreign key: " + page);
        assertTrue(page.contains("this.evaluateBanners();"), "the banners must be evaluated where the record loads: " + page);
        String view = contentOf("gen/emission/views/Delivery/Delivery-form.html");
        assertTrue(
                view.contains("x-for=\"banner in activeBanners\"") && view.contains("<div x-h-alert :data-variant=\"banner.variant\"")
                        && view.contains("x-h-alert-actions"),
                "the record page must render each banner as an alert with its action: " + view);
        String plain = contentOf("gen/emission/js/components/pages/Team/TeamFormPage.js");
        assertTrue(plain.contains("    banners: [],"), "an entity without banners carries none: " + plain);
        ICollection catalogs = repository.getCollection(PROJECT_PATH + "/i18n/en-US");
        assertTrue(catalogs.exists() && catalogs.getResources()
                                                .stream()
                                                .map(r -> new String(r.getContent(), StandardCharsets.UTF_8))
                                                .anyMatch(c -> c.contains("\"banners\"") && c.contains("\"Delivery1\"")
                                                        && c.contains("The last attempt failed: {Failure}")),
                "the model catalog seeds the banner texts under banners.<Entity><n>");
    }

    /** The labelled record is served with the label its title shows. */
    private void assertRecordHeaderRuntime() {
        int team = createRecord("/team/TeamController", "{\"Name\":\"Acme Ltd\"}");
        int order = createRecord("/teamorder/TeamOrderController",
                "{\"Team\":" + team + ",\"Number\":\"2026-001\",\"DueDate\":\"2026-11-30\"}");
        assertEquals("Acme Ltd / 2026-001", readRecord("/teamorder/TeamOrderController", order).get("Name"),
                "the record page's title is the stored label");
    }

    /**
     * {@code placement:} (#8369) in the generated pages: a {@code main} read-only field renders in the
     * main column as a value, not in the Details rail, and a {@code hidden} one is in no generated view
     * or page script at all.
     */
    private void assertFieldPlacementEmission() {
        List<String> views = new ArrayList<>();
        collectGenerated(PROJECT_PATH + "/gen/emission", views);
        assertFalse(views.isEmpty(), "the generated views and page scripts must be found");
        // The Administration surface is the exception by design: one level above the database, it
        // shows every column of every entity.
        List<String> showing = views.stream()
                                    .filter(v -> !v.startsWith("gen/emission/admin/"))
                                    .filter(v -> contentOf(v).contains("SyncToken"))
                                    .toList();
        assertEquals(List.of(), showing, "a placement: hidden field must be in no generated page");
        String noteForm = views.stream()
                               .filter(v -> v.endsWith("/TeamNote-form.html"))
                               .findFirst()
                               .map(this::contentOf)
                               .orElseThrow(() -> new AssertionError("no TeamNote record page among " + views));
        // The main-column field stays out of the Details rail (the rail itself holds the emptyText field).
        int rail = noteForm.indexOf(".defaults.details', 'Details')");
        String main = rail > 0 ? noteForm.substring(0, rail) : noteForm;
        assertTrue(
                main.contains("data-placement=\"main\"") && main.contains("loadedRecord?.Digest")
                        && main.contains("whitespace-pre-wrap wrap-anywhere") && main.contains("md:col-span-12"),
                "a placement: main read-only field must render as a full-width value in the main column: " + main);
        assertFalse(rail > 0 && noteForm.substring(rail)
                                        .contains("Digest"),
                "a placement: main field must leave the Details rail: " + noteForm);
    }

    /**
     * {@code emptyText:} (#8605) in the generated pages: the record page prints the field's text in
     * place of an empty value and always shows its rail row, its other surfaces name the same catalog
     * key, the en-US catalog seeds it, and no page of a field without the key carries any of it.
     */
    private void assertFieldEmptyTextEmission() {
        List<String> views = new ArrayList<>();
        collectGenerated(PROJECT_PATH + "/gen/emission", views);
        String noteForm = views.stream()
                               .filter(v -> v.endsWith("/TeamNote-form.html"))
                               .findFirst()
                               .map(this::contentOf)
                               .orElseThrow(() -> new AssertionError("no TeamNote record page among " + views));
        String key = ".t.TEAM_NOTE_REVIEW_BY_empty', 'Not scheduled'";
        assertTrue(noteForm.contains("orEmptyText(loadedRecord?.ReviewBy, fieldText(loadedRecord?.ReviewBy, ") && noteForm.contains(key),
                "the record page must print the emptyText in place of an empty ReviewBy: " + noteForm);
        assertFalse(noteForm.contains("fieldDisplay(form.ReviewBy"),
                "a field declaring emptyText keeps its rail row - no emptiness gate: " + noteForm);
        List<String> elsewhere = views.stream()
                                      .filter(v -> !v.endsWith("/TeamNote-form.html"))
                                      .filter(v -> contentOf(v).contains("TEAM_NOTE_REVIEW_BY_empty"))
                                      .toList();
        assertFalse(elsewhere.isEmpty(), "the list / panel surfaces must name the emptyText key too");
        // Absent, nothing changes: every page carrying emptyText code is one that shows ReviewBy.
        List<String> stray = views.stream()
                                  .filter(v -> {
                                      String content = contentOf(v);
                                      return (content.contains("orEmptyText(") || content.contains("_empty'"))
                                              && !content.contains("ReviewBy") && !content.contains("REVIEW_BY");
                                  })
                                  .toList();
        assertEquals(List.of(), stray, "a page with no emptyText field must carry no emptyText code");
        ICollection catalogs = repository.getCollection(PROJECT_PATH + "/i18n/en-US");
        assertTrue(catalogs.exists() && catalogs.getResources()
                                                .stream()
                                                .map(r -> new String(r.getContent(), StandardCharsets.UTF_8))
                                                .anyMatch(
                                                        c -> c.matches("(?s).*\"TEAM_NOTE_REVIEW_BY_empty\"\\s*:\\s*\"Not scheduled\".*")),
                "the model catalog seeds the emptyText under t.<DATA_NAME>_empty");
    }

    /**
     * {@code emptyText:} (#8605) changes no data: a record created without the field reads it back as
     * null.
     */
    private void assertFieldEmptyTextRuntime() {
        int team = createRecord("/team/TeamController", "{\"Name\":\"EmptyText\"}");
        int note = createRecord("/team/TeamNoteController", "{\"Team\":" + team + ",\"Title\":\"Unscheduled\"}");
        assertNull(readRecord("/team/TeamNoteController", note).get("ReviewBy"), "the emptyText is never stored");
    }

    /**
     * Every generated page script and view under a collection, by repository path relative to the
     * project.
     */
    private void collectGenerated(String path, List<String> into) {
        ICollection collection = repository.getCollection(path);
        if (!collection.exists()) {
            return;
        }
        for (IResource resource : collection.getResources()) {
            String name = resource.getName();
            if (name.endsWith(".html") || name.endsWith(".js")) {
                into.add(resource.getPath()
                                 .substring(PROJECT_PATH.length() + 1));
            }
        }
        for (ICollection child : collection.getCollections()) {
            collectGenerated(child.getPath(), into);
        }
    }

    /**
     * {@code placement: hidden} (#8369) at runtime: the field is in no page, but every read still
     * serves it, and a REST write never changes it - it is read-only, so a create drops it and an
     * update keeps the stored value.
     */
    private void assertFieldPlacementRuntime() {
        int team = createRecord("/team/TeamController", "{\"Name\":\"Placement\"}");
        int note = createRecord("/team/TeamNoteController", "{\"Team\":" + team + ",\"Title\":\"Weekly\",\"SyncToken\":\"client\"}");
        assertNull(readRecord("/team/TeamNoteController", note).get("SyncToken"), "a REST create must not write a hidden, read-only field");
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement update = connection.prepareStatement(
                        "UPDATE \"EMISSION_TEAM_NOTE\" SET \"TEAM_NOTE_SYNC_TOKEN\" = ?, \"TEAM_NOTE_DIGEST\" = ? WHERE \"TEAM_NOTE_ID\" = ?")) {
            update.setString(1, "tok-8369");
            update.setString(2, "line one\nline two");
            update.setInt(3, note);
            assertEquals(1, update.executeUpdate(), "the note must exist");
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to store the note's system-owned values", ex);
        }
        assertEquals("tok-8369", readRecord("/team/TeamNoteController", note).get("SyncToken"),
                "GET /{id} must still serve a hidden field");
        updateRecord("/team/TeamNoteController", note, "{\"Team\":" + team + ",\"Title\":\"Weekly 2\",\"SyncToken\":\"client\"}", 200);
        Map<String, Object> updated = readRecord("/team/TeamNoteController", note);
        assertEquals("tok-8369", updated.get("SyncToken"), "a REST update must keep the stored value of a hidden field");
        assertEquals("line one\nline two", updated.get("Digest"), "a REST update must keep a read-only main-column field");
    }

    /**
     * A list column may show a record's child rows (#8295), generated, published and running: the list,
     * {@code POST /search} and {@code GET /{id}} answer each collection column as the texts of the
     * record's child rows in the child's order - a to-one as its target's display text, a field as its
     * value - and an empty array for a record without any; a write carrying the column changes nothing.
     */
    private void assertCollectionColumnsRuntime() {
        String members = "/team/TeamMemberController";
        int java = createRecord("/settings/SkillController", "{\"Name\":\"Java\"}");
        int sql = createRecord("/settings/SkillController", "{\"Name\":\"SQL\"}");
        int team = createRecord("/team/TeamController", "{\"Name\":\"Core\"}");
        String annBody = "{\"Team\":" + team + ",\"Email\":\"ann@example.com\",\"JoinedOn\":\"2026-01-05\"";
        int ann = createRecord(members, annBody + "}");
        int bob = createRecord(members, "{\"Team\":" + team + ",\"Email\":\"bob@example.com\",\"JoinedOn\":\"2026-02-01\"}");
        createRecord("/team/TeamMemberSkillController", "{\"TeamMember\":" + ann + ",\"Skill\":" + java + ",\"GrantedBy\":\"lead\"}");
        createRecord("/team/TeamMemberSkillController", "{\"TeamMember\":" + ann + ",\"Skill\":" + sql + ",\"GrantedBy\":\"cto\"}");

        String annRow = "find { it.Id == " + ann + " }.";
        String bobRow = "find { it.Id == " + bob + " }.";
        // a master's lines (the detail panel's read) and a plain page (the power list's)
        for (String list : List.of(API + members + "?Team=" + team, API + members + "?$limit=100")) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(list)
                                                     .then()
                                                     .statusCode(200)
                                                     .body(annRow + "SkillsSkill", contains("Java", "SQL"))
                                                     .body(annRow + "SkillsGrantedBy", contains("lead", "cto"))
                                                     .body(bobRow + "SkillsSkill", hasSize(0)));
        }
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"propertyName\":\"Email\",\"operator\":\"EQ\","
                                                         + "\"value\":\"ann@example.com\"}]}")
                                                 .when()
                                                 .post(API + members + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("[0].SkillsSkill", contains("Java", "SQL")));
        assertEquals(List.of("Java", "SQL"), readRecord(members, ann).get("SkillsSkill"));
        assertEquals(List.of(), readRecord(members, bob).get("SkillsSkill"));

        updateRecord(members, ann, annBody + ",\"SkillsSkill\":[\"COBOL\"]}", 200);
        assertEquals(List.of("Java", "SQL"), readRecord(members, ann).get("SkillsSkill"), "a write must ignore the collection column");
    }

    /**
     * {@code single:} (#8101), generated, published and running: a write that takes a single flag
     * demotes the row that held it - fleet-wide, or within its scope only - and a refusing flag answers
     * 409 with its message while another row of the scope holds it, writing nothing.
     */
    private void assertSingleFlagsRuntime() {
        String tenders = "/tender/TenderController";
        int euro = createRecord(tenders, "{\"Code\":\"EUR\",\"Base\":true}");
        int lev = createRecord(tenders, "{\"Code\":\"BGN\",\"Base\":true}");
        assertEquals(Boolean.FALSE, readRecord(tenders, euro).get("Base"), "a create taking the flag must demote its holder");
        assertEquals(Boolean.TRUE, readRecord(tenders, lev).get("Base"));
        updateRecord(tenders, euro, "{\"Id\":" + euro + ",\"Code\":\"EUR\",\"Base\":true}", 200);
        assertEquals(Boolean.FALSE, readRecord(tenders, lev).get("Base"), "an update taking the flag must demote its holder");
        assertEquals(Boolean.TRUE, readRecord(tenders, euro).get("Base"));

        String purses = "/purse/PurseController";
        int first = createRecord(purses, "{\"Label\":\"first\",\"Tender\":" + euro + ",\"Base\":true,\"Preferred\":true}");
        int second = createRecord(purses, "{\"Label\":\"second\",\"Tender\":" + euro + ",\"Base\":true}");
        int other = createRecord(purses, "{\"Label\":\"other\",\"Tender\":" + lev + ",\"Base\":true,\"Preferred\":true}");
        assertEquals(Boolean.FALSE, readRecord(purses, first).get("Base"), "the holder in the same scope is demoted");
        assertEquals(Boolean.TRUE, readRecord(purses, second).get("Base"));
        Map<String, Object> otherScope = readRecord(purses, other);
        assertEquals(Boolean.TRUE, otherScope.get("Base"), "a holder in another scope keeps its flag: " + otherScope);
        assertEquals(Boolean.TRUE, otherScope.get("Preferred"), "a refusing flag is single per scope, not fleet-wide: " + otherScope);

        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + second + ",\"Label\":\"second\",\"Tender\":" + euro
                                                         + ",\"Base\":true,\"Preferred\":true}")
                                                 .when()
                                                 .put(API + purses + "/" + second)
                                                 .then()
                                                 .statusCode(409)
                                                 .body("message", containsString("Another Purse is already 'Preferred' for this Tender"))
                                                 .body("messageKey", endsWith(".checks.fieldSingleTakenInScope"))
                                                 .body("field", equalTo("Preferred")));
        assertEquals(Boolean.TRUE, readRecord(purses, first).get("Preferred"), "a refused write leaves the holder alone");
        assertNotEquals(Boolean.TRUE, readRecord(purses, second).get("Preferred"), "a refused write is not written");
    }

    /**
     * {@code single: { required: true }} (#8700), generated, published and running: the holder of the
     * flag can neither un-flag itself nor be deleted while no other row of its scope holds it (400,
     * naming the flag); setting the flag on another row moves it, after which the old holder goes. The
     * first row of a scope is created without the flag, and the last row of a scope may be deleted.
     */
    private void assertRequiredSingleFlagsRuntime() {
        String denominations = "/denomination/DenominationController";
        int unflagged = createRecord(denominations, "{\"Code\":\"USD\",\"Base\":false}");
        int euro = createRecord(denominations, "{\"Code\":\"EUR\",\"Base\":true}");
        assertBaseFlagRefused(() -> given().contentType("application/json")
                                           .body("{\"Id\":" + euro + ",\"Code\":\"EUR\",\"Base\":false}")
                                           .when()
                                           .put(API + denominations + "/" + euro));
        assertEquals(Boolean.TRUE, readRecord(denominations, euro).get("Base"), "a refused un-flag is not written");
        assertBaseFlagRefused(() -> given().when()
                                           .delete(API + denominations + "/" + euro));
        updateRecord(denominations, unflagged, "{\"Id\":" + unflagged + ",\"Code\":\"USD\",\"Base\":true}", 200);
        assertEquals(Boolean.FALSE, readRecord(denominations, euro).get("Base"), "taking the flag still demotes its holder");
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + denominations + "/" + euro)
                                                 .then()
                                                 .statusCode(200));

        String tills = "/till/TillController";
        int front = createRecord(tills, "{\"Label\":\"front\",\"Denomination\":" + unflagged + ",\"Base\":true}");
        int back = createRecord(tills, "{\"Label\":\"back\",\"Denomination\":" + unflagged + ",\"Base\":false}");
        assertBaseFlagRefused(() -> given().contentType("application/json")
                                           .body("{\"Id\":" + front + ",\"Label\":\"front\",\"Denomination\":" + unflagged
                                                   + ",\"Base\":false}")
                                           .when()
                                           .put(API + tills + "/" + front));
        assertBaseFlagRefused(() -> given().when()
                                           .delete(API + tills + "/" + front));
        int other = createRecord(denominations, "{\"Code\":\"BGN\",\"Base\":false}");
        int lone = createRecord(tills, "{\"Label\":\"lone\",\"Denomination\":" + other + ",\"Base\":true}");
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + tills + "/" + back)
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + tills + "/" + lone)
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + tills + "/" + front)
                                                 .then()
                                                 .statusCode(200));
    }

    /**
     * Asserts a write is refused 400 with the shared, translatable {@code fieldSingleRequired}
     * sentence, naming the {@code Base} field.
     */
    private void assertBaseFlagRefused(Supplier<Response> write) {
        restAssuredExecutor.execute(() -> write.get()
                                               .then()
                                               .statusCode(400)
                                               .body("message", containsString("must stay 'Base'"))
                                               .body("messageKey", endsWith(".checks.fieldSingleRequired"))
                                               .body("field", equalTo("Base")));
    }

    /**
     * {@code init: { flag: base }} (#8683), generated: the create form asks the target for the row
     * holding the flag instead of seeding a fixed id, and the FK column carries no DEFAULT.
     */
    private void assertInitFlagEmission() {
        String page = contentOf("gen/emission/js/components/pages/Coin/CoinFormPage.js");
        assertTrue(page.contains("{ equals: { Base: true } }") && page.contains("this.form.Mint = String(holdersMint[0].Id)"),
                "the create form must preselect the Mint holding the base flag, got: " + page);
        String repository = contentOf("gen/emission/data/coin/CoinRepository.java");
        assertTrue(repository.contains("new gen.emission.data.mint.MintRepository()") && repository.contains(".eq(\"Base\", true)"),
                "the repository must default Mint to the holder of the base flag, got: " + repository);
    }

    /**
     * {@code init: { flag: base }} (#8683), published and running: a create that leaves the relation
     * out takes the target row holding the flag at that moment - none while no row holds it, the new
     * holder once the flag moves - an explicit pick wins, and an update that leaves it out keeps it.
     */
    private void assertInitFlagRuntime() {
        String mints = "/mint/MintController";
        String coins = "/coin/CoinController";
        int unminted = createRecord(coins, "{\"Face\":\"1\"}");
        assertNull(readRecord(coins, unminted).get("Mint"), "with no holder the relation must stay empty, not a fixed id");

        int royal = createRecord(mints, "{\"Name\":\"Royal\",\"Base\":true}");
        int local = createRecord(mints, "{\"Name\":\"Local\",\"Base\":false}");
        int first = createRecord(coins, "{\"Face\":\"2\"}");
        assertEquals(royal, readRecord(coins, first).get("Mint"), "a create must default to the holder of the flag");

        updateRecord(mints, local, "{\"Id\":" + local + ",\"Name\":\"Local\",\"Base\":true}", 200);
        int second = createRecord(coins, "{\"Face\":\"5\"}");
        assertEquals(local, readRecord(coins, second).get("Mint"), "moving the flag must move the default");
        assertEquals(royal, readRecord(coins, first).get("Mint"), "moving the flag must not touch an existing record");

        int picked = createRecord(coins, "{\"Face\":\"10\",\"Mint\":" + royal + "}");
        assertEquals(royal, readRecord(coins, picked).get("Mint"), "an explicit pick must win over the default");
        updateRecord(coins, picked, "{\"Id\":" + picked + ",\"Face\":\"20\"}", 200);
        assertEquals(royal, readRecord(coins, picked).get("Mint"), "an update that leaves the relation out must keep it");

        updateRecord(mints, local, "{\"Id\":" + local + ",\"Name\":\"Local\",\"Base\":false}", 200);
        int orphan = createRecord(coins, "{\"Face\":\"50\"}");
        assertNull(readRecord(coins, orphan).get("Mint"), "once no row holds the flag the relation must stay empty");
    }

    /**
     * {@code init: { from: Routing, valueFrom: StartStatus }} (#9305), generated: the repository reads
     * the Docket's start off its Routing and holds its lifecycle to it, and the create form asks for no
     * status it has no input for.
     */
    private void assertInitFromEmission() {
        String repository = contentOf("gen/emission/data/docket/DocketRepository.java");
        assertTrue(
                repository.contains("new gen.emission.data.routing.RoutingRepository().findById(entity.Routing)")
                        && repository.contains("source.StartStatus") && repository.contains("entity.Status = initFromStatus(entity);")
                        && repository.contains("enforceLifecycleStart(entity.Status, initFromStatus(entity));"),
                "the repository must start a Docket in its Routing's StartStatus, got: " + repository);
        String page = contentOf("gen/emission/js/components/pages/Docket/DocketFormPage.js");
        assertFalse(page.contains("Status: [{ rule: 'required'"), "the form must not require a status it has no input for, got: " + page);
    }

    /**
     * {@code init: { from: Routing, valueFrom: StartStatus }} (#9305), published and running: a Docket
     * created with one Routing starts in that Routing's StartStatus, with another in that one's. The
     * lifecycle takes that status as the start - sent explicitly it saves, any other is refused. A
     * Routing that names no status declares no start: the Docket then starts where the caller puts it,
     * and with no status at all - as with no Routing - the required Status is refused by name. An
     * update that leaves the Status out keeps it.
     */
    private void assertInitFromRuntime() {
        String routings = "/routing/RoutingController";
        String dockets = "/docket/DocketController";
        int card = createRecord(routings, "{\"Name\":\"Card\",\"StartStatus\":1}");
        int cash = createRecord(routings, "{\"Name\":\"Cash\",\"StartStatus\":3}");
        int voucher = createRecord(routings, "{\"Name\":\"Voucher\"}");

        int carded = createRecord(dockets, "{\"Note\":\"card\",\"Routing\":" + card + "}");
        assertEquals(1, statusOf(dockets, carded), "a Docket paid by card starts in OPEN, its Routing's StartStatus");
        int cashed = createRecord(dockets, "{\"Note\":\"cash\",\"Routing\":" + cash + "}");
        assertEquals(3, statusOf(dockets, cashed), "a Docket paid in cash starts in REOPENED, its Routing's StartStatus");

        int named = createRecord(dockets, "{\"Note\":\"named\",\"Routing\":" + cash + ",\"Status\":3}");
        assertEquals(3, statusOf(dockets, named), "the start its Routing names may be sent explicitly");
        assertDocketRefused(dockets, "{\"Note\":\"jump\",\"Routing\":" + card + ",\"Status\":2}", ".checks.lifecycleStart");

        int placed = createRecord(dockets, "{\"Note\":\"voucher\",\"Routing\":" + voucher + ",\"Status\":2}");
        assertEquals(2, statusOf(dockets, placed), "a Routing that names no start declares none");
        assertDocketRefused(dockets, "{\"Note\":\"voucher\",\"Routing\":" + voucher + "}", ".checks.fieldRequired");
        assertDocketRefused(dockets, "{\"Note\":\"no routing\"}", ".checks.fieldRequired");

        updateRecord(dockets, carded, "{\"Id\":" + carded + ",\"Note\":\"edited\",\"Routing\":" + cash + "}", 200);
        assertEquals(1, statusOf(dockets, carded), "an update that leaves the Status out keeps it, whatever the Routing");
    }

    private int statusOf(String controller, int id) {
        return ((Number) readRecord(controller, id).get("Status")).intValue();
    }

    /** Asserts a Docket create is refused 400 with the given catalog key, naming the Status. */
    private void assertDocketRefused(String dockets, String body, String messageKey) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .post(API + dockets)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", endsWith(messageKey))
                                                 .body("field", equalTo("Status")));
    }

    /**
     * {@code unique: { ignoreCase: true }} (#8095), generated, published and running: a value that
     * differs from another record's only in letter case is refused 409 with the field's unique message,
     * on a create and on an update, as an exact repeat is, writing nothing; a distinct value saves, and
     * a record may change the case of its own value.
     */
    private void assertUniqueIgnoringCaseRuntime() {
        String logins = "/login/LoginController";
        String usernameTaken = "Login with this 'Username' already exists";
        int first = createRecord(logins, "{\"Username\":\"qalt1\",\"Email\":\"qalt1@example.com\"}");

        assertConflict(logins, null, "{\"Username\":\"QALT1\",\"Email\":\"qalt2@example.com\"}", usernameTaken);
        assertConflict(logins, null, "{\"Username\":\"qalt2\",\"Email\":\"QALT1@EXAMPLE.COM\"}", "Login with this 'Email' already exists");
        assertConflict(logins, null, "{\"Username\":\"qalt1\",\"Email\":\"qalt2@example.com\"}", usernameTaken);

        int second = createRecord(logins, "{\"Username\":\"QAlt2\",\"Email\":\"qalt2@example.com\"}");
        assertConflict(logins, second, "{\"Id\":" + second + ",\"Username\":\"Qalt1\",\"Email\":\"qalt2@example.com\"}", usernameTaken);
        assertEquals("QAlt2", readRecord(logins, second).get("Username"), "a refused update must not be written");
        updateRecord(logins, second, "{\"Id\":" + second + ",\"Username\":\"qalt2\",\"Email\":\"qalt2@example.com\"}", 200);
        assertEquals("qalt2", readRecord(logins, second).get("Username"), "a record may change the case of its own value");
        assertEquals("qalt1", readRecord(logins, first).get("Username"));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + logins)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("size()", equalTo(2)));
    }

    /**
     * {@code normalize: [trim, emptyToNull]} (#8492), generated, published and running: an optional
     * {@code unique} field posted empty or as spaces is stored as NULL, so every such record saves (the
     * second {@code ''} used to collide with 409); an update to a blank stores NULL too; two equal real
     * values still collide, and the {@code pattern:} still refuses a real value that does not match.
     */
    private void assertEmptyToNullRuntime() {
        String registrants = "/registrant/RegistrantController";
        for (String blank : new String[] {"", "", "   ", "   "}) {
            int id = createRecord(registrants, "{\"VatNumber\":\"" + blank + "\"}");
            assertNull(readRecord(registrants, id).get("VatNumber"), "a blank must be stored as NULL, posted as [" + blank + "]");
        }
        int real = createRecord(registrants, "{\"VatNumber\":\" BG123456789 \"}");
        assertEquals("BG123456789", readRecord(registrants, real).get("VatNumber"));
        // The installation's default language reads the field by its label (#9162), as a person does.
        assertConflict(registrants, null, "{\"VatNumber\":\"BG123456789\"}", "Registrant with this 'Vat Number' already exists");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"VatNumber\":\"not a vat\"}")
                                                 .when()
                                                 .post(API + registrants)
                                                 .then()
                                                 .statusCode(400));
        updateRecord(registrants, real, "{\"Id\":" + real + ",\"VatNumber\":\" \"}", 200);
        assertNull(readRecord(registrants, real).get("VatNumber"), "an update to a blank must store NULL");
    }

    /**
     * {@code normalize: [strip: " -.()", {phone: {default: "+359"}}]} (#8920), generated, published and
     * running: the national, the {@code 00} and the international spelling of one number are all stored
     * as {@code +359898123456}, on create and on update, before the {@code pattern:} reads them;
     * another country's number keeps its code; a value no rule matches ({@code 12345}) is left as typed
     * and refused by the pattern with its {@code patternMessage}. The form applies the same rewrite on
     * blur.
     */
    private void assertPhonePrefixRuntime() {
        assertTrue(
                contentOf("gen/emission/data/registrant/RegistrantRepository.java").contains(
                        "org.eclipse.dirigible.sdk.db.Normalize.apply(entity.Mobile, false, \" -.()\", null, false, \"+359\")"),
                "a phone normalize must pass its dial prefix to the repository's normalize step");
        assertTrue(
                contentOf("gen/emission/views/Registrant/Registrant-form.html").contains(
                        "@blur=\"form.Mobile = ((v) => typeof v === 'string' ? v.split('').filter((c) => !' -.()'.includes(c)).join('')"
                                + ".replace(/^00/, '+').replace(/^0/, '+359') : v)(form.Mobile)\""),
                "a phone normalize must reach the form input as a blur handler");
        String registrants = "/registrant/RegistrantController";
        for (String typed : List.of("0898123456", "00359898123456", "+359898123456", "0898 123 456", "0898 123-456")) {
            int id = createRecord(registrants, "{\"Mobile\":\"" + typed + "\"}");
            assertEquals("+359898123456", readRecord(registrants, id).get("Mobile"), "posted as [" + typed + "]");
        }
        int foreign = createRecord(registrants, "{\"Mobile\":\"+49 30 1234567\"}");
        assertEquals("+49301234567", readRecord(registrants, foreign).get("Mobile"));
        updateRecord(registrants, foreign, "{\"Id\":" + foreign + ",\"Mobile\":\"(0898) 123.456\"}", 200);
        assertEquals("+359898123456", readRecord(registrants, foreign).get("Mobile"), "an update must be normalized too");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Mobile\":\"12345\"}")
                                                 .when()
                                                 .post(API + registrants)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo("Mobile"))
                                                 .body("message", equalTo("Enter the mobile number with its country code")));
    }

    /** POSTs a record (no id) or PUTs it (an id) and expects a 409 carrying the given message. */
    private void assertConflict(String controller, Integer id, String body, String message) {
        restAssuredExecutor.execute(() -> {
            io.restassured.specification.RequestSpecification request = given().contentType("application/json")
                                                                               .body(body)
                                                                               .when();
            (id == null ? request.post(API + controller) : request.put(API + controller + "/" + id)).then()
                                                                                                    .statusCode(409)
                                                                                                    .body("message", equalTo(message));
        });
    }

    /**
     * A timed {@code wait} (#8040), generated, published and running: it is a timer catch event with no
     * message and no wait listener, and the poll it paces completes once the check answers DONE - after
     * exactly three checks, so each RUNNING paused once on the timer and none failed a job.
     */
    private void assertTimedWaitRuntime() {
        String bpmn = contentOf("RenditionPoll.bpmn");
        assertTrue(bpmn.contains("<timerEventDefinition><timeDuration>PT1S</timeDuration></timerEventDefinition>"),
                "a timed wait must render as a timer catch event, got: " + bpmn);
        assertFalse(bpmn.contains("<message "), "a timed wait must declare no message, got: " + bpmn);
        assertFalse(exists("gen/events/emission/RenditionPollPauseWait.java"), "a timed wait must generate no wait listener");

        String renditionApi = API + "/rendition/RenditionController";
        AtomicInteger rendition = new AtomicInteger();
        restAssuredExecutor.execute(() -> rendition.set(given().contentType("application/json")
                                                               .body("{\"Title\":\"annual report\"}")
                                                               .when()
                                                               .post(renditionApi)
                                                               .then()
                                                               .statusCode(200)
                                                               .extract()
                                                               .path("Id")));
        AtomicReference<String> processId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> processId.set(given().when()
                                                               .get(renditionApi + "/" + rendition.get())
                                                               .then()
                                                               .statusCode(200)
                                                               .body("State", equalTo("DONE"))
                                                               .extract()
                                                               .path("ProcessId")),
                60);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/historic-instances/" + processId.get() + "/variables")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.variableName == 'checks' }.value", equalTo(3)),
                30);
    }

    /**
     * A wait whose event arrives before the process reaches it (#8106), compiled and running. The reply
     * posted right after the person completed the task lands in the PT3S pause before the wait, when
     * the wait has not subscribed yet: it is kept, and the wait continues on it once armed. A reply
     * posted while the task is still open is discarded when it completes, so that instance parks on the
     * wait until a reply after the task arrives.
     */
    private void assertEarlyWaitEventRuntime() {
        String inquiryApi = API + "/inquiry/InquiryController";
        String replyApi = API + "/inquiry/InquiryReplyController";

        int early = createInquiry(inquiryApi, "early reply");
        completeAnswerTask(processIdOf(inquiryApi, early));
        postInquiryReply(replyApi, early, "sent the moment the task completed");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(inquiryApi + "/" + early)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("REPLIED")),
                180);

        int stale = createInquiry(inquiryApi, "stale reply");
        String staleProcess = processIdOf(inquiryApi, stale);
        postInquiryReply(replyApi, stale, "sent while the task was still open");
        completeAnswerTask(staleProcess);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/bpm/bpm-processes/instance/" + staleProcess + "/active")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasKey("awaitReply")),
                180);
        sleep(3000);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(inquiryApi + "/" + stale)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", nullValue()));
        postInquiryReply(replyApi, stale, "sent after the task");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(inquiryApi + "/" + stale)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("REPLIED")),
                60);
    }

    private int createInquiry(String inquiryApi, String title) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body("{\"Title\":\"" + title + "\"}")
                                                        .when()
                                                        .post(inquiryApi)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
    }

    private String processIdOf(String inquiryApi, int inquiry) {
        AtomicReference<String> processId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> processId.set(given().when()
                                                               .get(inquiryApi + "/" + inquiry)
                                                               .then()
                                                               .statusCode(200)
                                                               .body("ProcessId", notNullValue())
                                                               .extract()
                                                               .path("ProcessId")),
                60);
        return processId.get();
    }

    private void completeAnswerTask(String processId) {
        AtomicReference<String> taskId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> taskId.set(given().when()
                                                            .get("/services/bpm/bpm-processes/instance/" + processId + "/tasks?type=groups")
                                                            .then()
                                                            .statusCode(200)
                                                            .body("size()", equalTo(1))
                                                            .extract()
                                                            .path("[0].id")),
                60);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\"}")
                                                 .when()
                                                 .post("/services/inbox/tasks/" + taskId.get())
                                                 .then()
                                                 .statusCode(200));
    }

    private void postInquiryReply(String replyApi, int inquiry, String text) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Text\":\"" + text + "\",\"Inquiry\":" + inquiry + "}")
                                                 .when()
                                                 .post(replyApi)
                                                 .then()
                                                 .statusCode(200));
    }

    /**
     * {@code stampOn} (#7874), compiled and running: a field records when its record ENTERED a status,
     * whoever moved it there - a transition button, the plain REST surface, a create, a workflow setter
     * - and only then: a write that stays in the status, a move out of it and a refused move into it
     * leave the field alone, and no caller writes it.
     */
    private void assertStatusStampsRuntime() {
        String clearances = "/clearance/ClearanceController";
        String approve = "/services/java/" + PROJECT + "/gen/events/emission/ApproveClearanceTransition/run";

        // A move the lifecycle refuses (OPEN has no edge to CLOSED) is never written, so it stamps nothing.
        int refused = createRecord(clearances, "{\"Note\":\"refused\"}");
        updateRecord(clearances, refused, "{\"Id\":" + refused + ",\"Note\":\"refused\",\"Status\":4}", 400);
        // ...refused from the catalog, naming the status it is about (#8775).
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + refused + ",\"Note\":\"refused\",\"Status\":4}")
                                                 .when()
                                                 .put(API + clearances + "/" + refused)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", endsWith(".checks.lifecycleMove"))
                                                 .body("field", equalTo("Status")));
        Map<String, Object> unmoved = readRecord(clearances, refused);
        assertEquals(1, ((Number) unmoved.get("Status")).intValue(), "a refused move leaves the status where it was: " + unmoved);
        assertNull(unmoved.get("ClosedOn"), "a refused move into a stamped status must stamp nothing: " + unmoved);

        // The button moves the record into APPROVED; the repository stamps the arrival in the same write.
        int clearance = createRecord(clearances, "{\"Note\":\"walked\"}");
        assertNull(readRecord(clearances, clearance).get("ApprovedAt"), "a create into OPEN enters no stamped status");
        Instant beforeApproval = Instant.now()
                                        .truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        runTransition(approve, clearance);
        Instant firstApproval = instantOf(readRecord(clearances, clearance).get("ApprovedAt"));
        assertFalse(firstApproval.isBefore(beforeApproval),
                "the button's move must stamp the moment it ran: " + firstApproval + " < " + beforeApproval);

        // The field is the move's alone: a plain PUT carrying a value for it keeps the stored one...
        updateRecord(clearances, clearance, "{\"Id\":" + clearance + ",\"Note\":\"edited\",\"ApprovedAt\":946684800}", 200);
        Map<String, Object> edited = readRecord(clearances, clearance);
        assertEquals("edited", edited.get("Note"));
        assertEquals(firstApproval, instantOf(edited.get("ApprovedAt")), "a caller must not write a stamped field: " + edited);

        // ...a move OUT of the status keeps it - it is a fact about the past...
        updateRecord(clearances, clearance, "{\"Id\":" + clearance + ",\"Note\":\"edited\",\"Status\":3}", 200);
        assertEquals(firstApproval, instantOf(readRecord(clearances, clearance).get("ApprovedAt")), "leaving a status keeps its stamp");

        // ...and coming back records the latest arrival.
        runTransition(approve, clearance);
        Instant secondApproval = instantOf(readRecord(clearances, clearance).get("ApprovedAt"));
        assertTrue(secondApproval.isAfter(firstApproval),
                "re-entering a status must re-stamp it: " + secondApproval + " <= " + firstApproval);

        // A plain REST move into CLOSED is a full update, and it stamps too - a date, in its own shape.
        java.time.LocalDate dayBefore = java.time.LocalDate.now();
        updateRecord(clearances, clearance, "{\"Id\":" + clearance + ",\"Note\":\"edited\",\"Status\":4}", 200);
        Map<String, Object> closed = readRecord(clearances, clearance);
        java.time.LocalDate dayAfter = java.time.LocalDate.now();
        java.time.LocalDate closedOn = dateOf(closed.get("ClosedOn"));
        assertTrue(closedOn.equals(dayBefore) || closedOn.equals(dayAfter), "a full update into CLOSED must stamp today: " + closed);
        assertEquals(secondApproval, instantOf(closed.get("ApprovedAt")), "another status's arrival leaves this stamp alone");

        // The workflow half. A create landing in its init: status ENTERS it, so SUBMITTED is stamped on
        // insert; the flow's setter then moves the permit to APPROVED, and no step of its own stamps it.
        Instant beforeCreate = Instant.now()
                                      .truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        int permit = createRecord("/permit/PermitController", "{\"Note\":\"flowed\"}");
        AtomicReference<Map<String, Object>> approved = new AtomicReference<>();
        restAssuredExecutor.execute(() -> approved.set(given().when()
                                                              .get(API + "/permit/PermitController/" + permit)
                                                              .then()
                                                              .statusCode(200)
                                                              .body("Status", equalTo(2))
                                                              .body("ApprovedAt", notNullValue())
                                                              .extract()
                                                              .jsonPath()
                                                              .getMap("")),
                60);
        Instant submittedAt = instantOf(approved.get()
                                                .get("SubmittedAt"));
        Instant approvedAt = instantOf(approved.get()
                                               .get("ApprovedAt"));
        assertFalse(submittedAt.isBefore(beforeCreate), "a create into SUBMITTED must stamp it: " + submittedAt + " < " + beforeCreate);
        assertFalse(approvedAt.isBefore(submittedAt), "the flow's setter must stamp its own, later arrival: " + approved.get());
    }

    /** PUTs a record to a generated controller and expects the given status. */
    private void updateRecord(String controller, int id, String body, int expectedStatus) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(body)
                                                 .when()
                                                 .put(API + controller + "/" + id)
                                                 .then()
                                                 .statusCode(expectedStatus));
    }

    /** GETs a record from a generated controller. */
    private Map<String, Object> readRecord(String controller, int id) {
        AtomicReference<Map<String, Object>> record = new AtomicReference<>();
        restAssuredExecutor.execute(() -> record.set(given().when()
                                                            .get(API + controller + "/" + id)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getMap("")));
        return record.get();
    }

    /** Runs a generated {@code transitions:} button on a record. */
    private void runTransition(String transition, int id) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + id + "}")
                                                 .when()
                                                 .post(transition)
                                                 .then()
                                                 .statusCode(200));
    }

    /** An Instant is answered as ISO-8601 in UTC (#8083). */
    private static Instant instantOf(Object value) {
        assertNotNull(value, "expected an instant");
        return Instant.parse((String) value);
    }

    /** A LocalDate is answered as its ISO date (#8083). */
    private static java.time.LocalDate dateOf(Object value) {
        assertNotNull(value, "expected a date");
        return java.time.LocalDate.parse((String) value);
    }

    /**
     * {@code defaultValue: now} on the server (#7603): a REST create that leaves the moment fields
     * empty gets today in each one's own shape - REST, a create-from and a schedule all create
     * documents without the form - while a value the caller supplies wins.
     */
    private void assertNowDefaultRuntime() {
        java.time.LocalDate today = java.time.LocalDate.now();
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Reference\":\"R-now\"}")
                                                 .when()
                                                 .post(API + "/reorder/ReorderController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("OrderedOn", equalTo(today.toString()))
                                                 .body("Period", equalTo(java.time.YearMonth.from(today)
                                                                                            .toString()))
                                                 .body("RecordedAt", notNullValue())
                                                 // #7718: the very values the create page now opens with.
                                                 .body("Channel", equalTo("web"))
                                                 .body("Rush", equalTo(true))
                                                 .body("Copies", equalTo(2))
                                                 .body("Unit", equalTo(1)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Reference\":\"R-given\",\"OrderedOn\":\"2020-01-15\",\"Period\":\"2020-01\"}")
                                                 .when()
                                                 .post(API + "/reorder/ReorderController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("OrderedOn", equalTo("2020-01-15"))
                                                 .body("Period", equalTo("2020-01")));
    }

    /**
     * The parent side of {@code checks: agree} (#7589), compiled and running: once a junction row links
     * a wallet and a coupon of one party, neither may be re-pointed to another party - the check's own
     * message, a 400 - while an edit that leaves the party alone, and a re-point of a coupon no
     * junction row references, go through.
     */
    private void assertAgreeGuardsTheParentsRuntime() {
        int party = createRecord("/party/PartyController", "{\"Name\":\"Agree Party A\"}");
        int otherParty = createRecord("/party/PartyController", "{\"Name\":\"Agree Party B\"}");
        int wallet = createRecord("/wallet/WalletController", "{\"Name\":\"W\",\"Party\":" + party + "}");
        int coupon = createRecord("/coupon/CouponController", "{\"Party\":" + party + "}");
        int looseCoupon = createRecord("/coupon/CouponController", "{\"Party\":" + party + "}");
        createRecord("/walletcoupon/WalletCouponController", "{\"Wallet\":" + wallet + ",\"Coupon\":" + coupon + "}");

        String refusal = "A coupon is redeemed only against a wallet of its own party";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + wallet + ",\"Name\":\"W\",\"Party\":" + otherParty + "}")
                                                 .when()
                                                 .put(API + "/wallet/WalletController/" + wallet)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(refusal)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + coupon + ",\"Party\":" + otherParty + "}")
                                                 .when()
                                                 .put(API + "/coupon/CouponController/" + coupon)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(refusal)));
        // An edit that keeps the party is no re-point...
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + wallet + ",\"Name\":\"W2\",\"Party\":" + party + "}")
                                                 .when()
                                                 .put(API + "/wallet/WalletController/" + wallet)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo("W2")));
        // ...and a coupon nothing redeems is free to move.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + looseCoupon + ",\"Party\":" + otherParty + "}")
                                                 .when()
                                                 .put(API + "/coupon/CouponController/" + looseCoupon)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Party", equalTo(otherParty)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/wallet/WalletController/" + wallet)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Party", equalTo(party)));
    }

    /**
     * An own-side {@code agree} on a self-reference (#7989), compiled and running: a sub-task whose
     * parent is in another venture is refused with the check's message - on create, and on an update
     * re-pointing its parent - while one in its parent's venture is stored. That it runs at all is the
     * point: the reverse guard used to be emitted into the venture's repository as
     * {@code VentureEntity.Venture}, and the module did not compile. The parent side keeps its guard,
     * in the task's own repository.
     */
    private void assertOwnSideAgreeOnASelfReferenceRuntime() {
        assertFalse(contentOf("gen/emission/data/venture/VentureRepository.java").contains("agreedValues"),
                "the own side of the agree relies on no property of Venture, so its repository guards nothing");
        assertTrue(contentOf("gen/emission/data/venture/VentureTaskRepository.java").contains("agreedValues"),
                "the parent side guards the parent task's venture in the task's own repository");
        int venture = createRecord("/venture/VentureController", "{\"Name\":\"Venture A\"}");
        int otherVenture = createRecord("/venture/VentureController", "{\"Name\":\"Venture B\"}");
        int root = createRecord("/venture/VentureTaskController", "{\"Name\":\"Root\",\"Venture\":" + venture + "}");
        int otherRoot = createRecord("/venture/VentureTaskController", "{\"Name\":\"Other root\",\"Venture\":" + otherVenture + "}");
        int sub = createRecord("/venture/VentureTaskController", "{\"Name\":\"Sub\",\"Venture\":" + venture + ",\"Parent\":" + root + "}");

        String refusal = "The parent task belongs to a different venture";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"Stray\",\"Venture\":" + otherVenture + ",\"Parent\":" + root + "}")
                                                 .when()
                                                 .post(API + "/venture/VentureTaskController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(refusal)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + sub + ",\"Name\":\"Sub\",\"Venture\":" + venture + ",\"Parent\":"
                                                         + otherRoot + "}")
                                                 .when()
                                                 .put(API + "/venture/VentureTaskController/" + sub)
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString(refusal)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/venture/VentureTaskController/" + sub)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Venture", equalTo(venture))
                                                 .body("Parent", equalTo(root)));
    }

    /**
     * A report dimension on a to-one relation, compiled and running (#8102): two parties sharing a name
     * are two rows of one coupon each, where grouping by the name alone merged them into one row of
     * two. The party's key is grouped by but never selected, so a row still carries exactly the name
     * and the count, and the search, count and total over the rows agree with the new grouping.
     */
    private void assertRelationDimensionGroupsByKeyRuntime() {
        String twin = "Twin Party 8102";
        for (int i = 0; i < 2; i++) {
            int party = createRecord("/party/PartyController", "{\"Name\":\"" + twin + "\"}");
            createRecord("/coupon/CouponController", "{\"Party\":" + party + "}");
        }
        String report = "/services/java/" + PROJECT + "/gen/couponsbyparty/api/reports/CouponsByPartyController";
        String twins = "{\"conditions\":[{\"column\":\"Party\",\"operator\":\"EQ\",\"value\":\"" + twin + "\"}]";
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(twins + "}")
                                                 .when()
                                                 .post(report + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(2))
                                                 .body("Party", everyItem(equalTo(twin)))
                                                 .body("Count", everyItem(equalTo(1)))
                                                 .body("[0].size()", equalTo(2)),
                30);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(twins + "}")
                                                 .when()
                                                 .post(report + "/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(2)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(twins + ",\"column\":\"Count\"}")
                                                 .when()
                                                 .post(report + "/sum")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("sum", equalTo(2)));
        // The key is no column of the rows, so it is no filter either.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"column\":\"Party Id\",\"operator\":\"EQ\",\"value\":1}]}")
                                                 .when()
                                                 .post(report + "/search")
                                                 .then()
                                                 .statusCode(400));
    }

    /**
     * A JSON number of the value at any scale. A report serves a number as its database answers it
     * (#8487), and a sum of nothing but {@code ELSE 0} is 0.00 on H2 but 0 on PostgreSQL.
     */
    private static Matcher<Object> numberOf(String value) {
        return new CustomMatcher<>("a number equal to " + value) {
            @Override
            public boolean matches(Object actual) {
                return actual instanceof Number number && new BigDecimal(number.toString()).compareTo(new BigDecimal(value)) == 0;
            }
        };
    }

    /** POSTs a record to a generated controller and answers its generated id. */
    private int createRecord(String controller, String body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
    }

    /**
     * A {@code type: text} field is a wide VARCHAR, and it has to still be one after the generated
     * entity registers against the table. The entity layer's Hibernate mapping creates or alters
     * columns from its own annotations, so it silently narrowed a text column to the mapping's default
     * (255) until the generated entity started declaring the same length as the table.
     */
    private void assertTextColumnKeepsItsDeclaredWidth() {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                ResultSet columns = connection.getMetaData()
                                              .getColumns(null, connection.getSchema(), "EMISSION_TICKET_MESSAGE", "TICKET_MESSAGE_BODY")) {
            assertTrue(columns.next(), "the text column of the generated document-item table must exist");
            String typeName = columns.getString("TYPE_NAME");
            int size = columns.getInt("COLUMN_SIZE");
            assertTrue(DataTypeUtils.isCharacterType(typeName), "a text column must be a character one, was " + typeName);
            assertEquals(TEXT_COLUMN_LENGTH, size, "a text column must keep its declared width, was " + typeName + "(" + size + ")");
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to read the text column's metadata", ex);
        }
    }

    /** Layer 1: the enforcement TOKENS are present in the generated sources. */
    private void assertEmission() {
        String entryController = contentOf("gen/emission/api/entry/EntryController.java");
        assertTrue(entryController.contains("requireMutable"),
                "immutableWhen must emit the requireMutable gate in the entity's REST controller");
        // checks: compare - a rule about two values of ONE row, which could not be declared at all
        // before #7095, so a document was saved and issued with a due date behind its own date. The
        // two families are emitted differently on purpose: temporals through their own compareTo (a
        // LocalDate does not compare to an Instant, which is why the parser holds both fields to one
        // family), numbers by value through BigDecimal so a decimal against a long stays exact. The
        // null guard is part of the rule: a comparison is about two values that exist.
        assertTrue(
                entryController.contains("if (entity.Due != null && entity.Date != null")
                        && entryController.contains("!(entity.Due.compareTo(entity.Date) >= 0)")
                        && entryController.contains("A \\\"due\\\" date is never before the entry date"),
                "checks: compare over two dates must emit a compareTo comparison in the REST controller, got: " + entryController);
        assertTrue(entryController.contains(
                "!(new java.math.BigDecimal(entity.Paid.toString()).compareTo(new java.math.BigDecimal(entity.Debit.toString())) <= 0)"),
                "checks: compare over two numbers must compare by value through BigDecimal, got: " + entryController);
        // ...and a comparison against a LITERAL (#7338) renders the right-hand side as a Java
        // expression in the column's own shape - one operand to null-guard, not two.
        assertTrue(
                entryController.contains("if (entity.Paid != null\n") && entryController.contains(
                        "!(new java.math.BigDecimal(entity.Paid.toString()).compareTo(new java.math.BigDecimal(\"0\")) >= 0)"),
                "checks: compare against a numeric literal must compare by value through BigDecimal, got: " + entryController);
        String snapshotController = contentOf("gen/emission/api/snapshot/SnapshotController.java");
        assertTrue(snapshotController.contains("requireMutable") && snapshotController.contains("RecordRefusals.appendOnly("),
                "immutable: true must emit the unconditional append-only gate in the REST controller");
        // The immutability UI pre-check (GET /{id}/mutable): the controller exposes it and the
        // generated pages gate their Edit affordances on it - the form/document pages ask the
        // endpoint (so a directly typed /edit URL opens read-only), while the browse tables use
        // the baked status check per row (no per-row API call). The PUT/DELETE 409 stays the
        // authoritative guard.
        assertTrue(entryController.contains("/{id}/mutable") && entryController.contains("isMutable("),
                "immutableWhen must emit the GET /{id}/mutable pre-check endpoint in the REST controller");
        assertTrue(snapshotController.contains("/{id}/mutable"),
                "immutable: true must emit the GET /{id}/mutable pre-check endpoint in the REST controller");
        String entryFormPage = contentOf("gen/emission/js/components/pages/Entry/EntryFormPage.js");
        assertTrue(entryFormPage.contains("/mutable"),
                "the edit form page must ask the mutable pre-check so a direct /edit URL opens read-only");
        // The Read-only badge is neutral and says why (#8368): it explains the missing Edit and reports
        // nothing wrong, and its tooltip key is chosen at generation time from the lock the entity
        // declares - so a catalog entry never stands in for another case.
        String snapshotForm = contentOf("gen/emission/views/Snapshot/Snapshot-form.html");
        assertTrue(
                snapshotForm.contains("data-variant=\"outline\" x-show=\"!mutable\"") && snapshotForm.contains("messages.immutableAlways"),
                "an append-only record carries the outline badge with the 'cannot be changed once created' text: " + snapshotForm);
        assertFalse(snapshotForm.contains("messages.immutable'"),
                "an append-only record must not say 'in its current status': " + snapshotForm);
        String entryView = contentOf("gen/emission/views/Entry/Entry-form.html");
        assertTrue(entryView.contains("data-variant=\"outline\" x-show=\"!mutable\"") && entryView.contains("messages.immutable'"),
                "a status-locked record keeps the status text, in the outline variant: " + entryView);
        String ledgerBookingForm = contentOf("gen/emission/views/LedgerBooking/LedgerBooking-form.html");
        assertTrue(ledgerBookingForm.contains("messages.immutablePeriod"),
                "a period-locked record carries the period text: " + ledgerBookingForm);
        assertFalse(ledgerBookingForm.contains("messages.immutable'"),
                "a period-locked record must not fall back to the status text: " + ledgerBookingForm);
        for (String view : List.of(snapshotForm, entryView, ledgerBookingForm)) {
            assertFalse(view.contains("data-variant=\"warning\" x-show=\"!mutable\""),
                    "the Read-only badge must not be a warning: " + view);
        }
        String entryListPage = contentOf("gen/emission/js/components/pages/Entry/EntryManageListPage.js");
        assertTrue(entryListPage.contains("isRowImmutable"),
                "the browse page must gate row Edit/Delete on the baked per-row immutability check");
        // ...and the sheet's "..." is not offered when it would open empty (#8436): on a POSTED entry
        // Preview is the primary button and Edit/Delete are withheld, so with no task and no action
        // that applies there is nothing left for the overflow. The generated page decides it; the
        // trigger renders only on its answer.
        assertEquals("draft true | posted false | posted+action true | posted+destructive true | read-only false",
                pageSheetMenu(entryListPage, "EntryManageListPage"),
                "the sheet's overflow must be offered exactly when it carries something");
        String entryListView = contentOf("gen/emission/views/Entry/Entry-manage-list.html");
        assertTrue(entryListView.contains("x-h-menu-trigger.dropdown x-show=\"menuHasAnything\""),
                "the sheet's \"...\" trigger must render only when its menu carries something: " + entryListView);
        // Date-based immutability: the guard queries the register the intent named, and the same
        // pre-check endpoint the status lock exposes now answers for it too.
        // ...and the REPOSITORY carries the same lock (#7590): a posting, a create-from or a schedule
        // writes through it and never meets the controller's 409.
        String ledgerBookingRepository = contentOf("gen/emission/data/ledgerbooking/LedgerBookingRepository.java");
        assertEquals(3, countOf(ledgerBookingRepository, "requirePeriodOpen(entity.BookedOn);"),
                "immutableInPeriod must be enforced on save, update and updateWithoutEvent in the repository, got: "
                        + ledgerBookingRepository);
        assertTrue(ledgerBookingRepository.contains("throw org.eclipse.dirigible.sdk.db.RecordRefusals.periodClosed("),
                "the repository refuses with the period sentence, from the catalog (#8775), got: " + ledgerBookingRepository);
        String ledgerBookingController = contentOf("gen/emission/api/ledgerbooking/LedgerBookingController.java");
        assertTrue(ledgerBookingController.contains("requirePeriodOpen(") && ledgerBookingController.contains("AccountingPeriodRepository"),
                "immutableInPeriod must emit the period guard querying the declared register");
        assertTrue(ledgerBookingController.contains("/{id}/mutable"),
                "immutableInPeriod must emit the GET /{id}/mutable pre-check endpoint in the REST controller");
        assertTrue(entryController.contains("org.eclipse.dirigible.sdk.db.FieldRefusals.leafOnly("),
                "leafOnly must emit the server-side children check in the REST controller");

        // related: the read-only register of the records REFERENCING Account. The registration is
        // emitted for the REFERENCED entity (the referencing one may be generated separately, in
        // another project), and it carries the resolved coordinates the panel calls: the source's
        // controller, the foreign key it filters by, and the lookup that turns its Status FK into a
        // label. The URL is built by the generation parameters, not by the intent generator - which
        // is exactly why the .model entry carries facts and this file carries paths.
        String accountRegister = contentOf("gen/emission/js/components/pages/Account/Account.related.js");
        assertTrue(accountRegister.contains("App.registerRelated('Account'"),
                "a related declaration must register under the REFERENCED entity, got: " + accountRegister);
        assertTrue(accountRegister.contains("entity: 'Entry'") && accountRegister.contains("label: 'Journal Entries'"),
                "the register must name its source entity and its authored heading, got: " + accountRegister);
        assertTrue(accountRegister.contains("fkProperty: 'Account'"),
                "the register must filter by the source's foreign key back to this entity, got: " + accountRegister);
        assertTrue(accountRegister.contains("apiPath: '" + API + "/entry/EntryController'"),
                "the register's controller URL must resolve to the source's own controller, got: " + accountRegister);
        assertTrue(accountRegister.contains("lookup: { url: '" + API + "/settings/EntryStatusController'"),
                "a relation column must carry the lookup its label resolves through, got: " + accountRegister);
        // show: picks the columns and their order - the generated identifier and the foreign key back
        // here are not among them.
        assertTrue(
                accountRegister.indexOf("name: 'Date'") < accountRegister.indexOf("name: 'Status'")
                        && !accountRegister.contains("name: 'Id'"),
                "the register's columns must be the authored ones, got: " + accountRegister);
        // An audit source's CreatedAt / CreatedBy are shown like any column (#8062): the timestamp as a
        // date-time, from its type, and the user name as plain text.
        String personRegister = contentOf("gen/emission/js/components/pages/Person/Person.related.js");
        String createdAtColumn = registerColumn(personRegister, "CreatedAt");
        String createdByColumn = registerColumn(personRegister, "CreatedBy");
        assertTrue(createdAtColumn.contains("date: true"), "an audit timestamp column must render as a date, got: " + createdAtColumn);
        assertFalse(
                createdByColumn.contains("date: true") || createdByColumn.contains("number: true") || createdByColumn.contains("lookup:"),
                "an audit user column must render as plain text, got: " + createdByColumn);
        // ... and the referenced entity's own page renders them.
        String accountFormPage = contentOf("gen/emission/js/components/pages/Account/AccountFormPage.js");
        assertTrue(accountFormPage.contains("App.relatedFor('Account')"),
                "the referenced entity's form page must read its registers from the runtime registry");
        // Relation dropdown options are sorted by their displayed label (locale-aware), not left in the
        // database's heap order (issue #7464): the plain form-page picker wraps its loaded options in
        // the shared sortOptions helper.
        assertTrue(accountFormPage.contains("this.sortOptions((rows"),
                "a form relation dropdown must sort its options by label (issue #7464)");
        String accountForm = contentOf("gen/emission/views/Account/Account-form.html");
        assertTrue(accountForm.contains("relatedPanel(r, id)") && accountForm.contains("openRow(row)"),
                "the referenced entity's form must render one related panel per register, whose only row action opens the source record");
        // ... and so does its list's details sheet (#8651), below the selected record's properties,
        // keyed by the selected id so another row re-reads the register.
        String accountListPage = contentOf("gen/emission/js/components/pages/Account/AccountManageListPage.js");
        assertTrue(accountListPage.contains("App.relatedFor('Account')"),
                "the referenced entity's list page must read its registers from the runtime registry");
        String accountListView = contentOf("gen/emission/views/Account/Account-manage-list.html");
        int accountSheet = accountListView.indexOf("x-h-sheet-overlay=\"detailsOpen\"");
        int accountSheetPanel = accountListView.indexOf("x-data=\"relatedPanel(r, selectedId)\"");
        assertTrue(accountSheet >= 0 && accountSheetPanel > accountSheet,
                "the referenced entity's list must render one related panel per register inside its details sheet: " + accountListView);
        assertTrue(accountListView.contains(":key=\"r.entity + ':' + selectedId\"") && accountListView.contains("openRow(row)"),
                "the sheet's register must be keyed by the selected record and open the source record");
        String entryManageListView = contentOf("gen/emission/views/Entry/Entry-manage-list.html");
        assertFalse(entryListPage.contains("relatedFor") || entryManageListView.contains("relatedPanel"),
                "a list whose entity declares no related: must render exactly as before");

        // #6336 pattern: the server-side regex check and the client-side HTML pattern attribute.
        String personController = contentOf("gen/emission/api/person/PersonController.java");
        assertTrue(personController.contains(".matches(") && personController.contains("FieldRefusals.pattern("),
                "a field pattern must emit the server-side regex check in the REST controller");
        String personForm = contentOf("gen/emission/views/Person/Person-form.html");
        assertTrue(personForm.contains("pattern=\""), "a field pattern must reach the form input as an HTML pattern attribute");
        // #9249 format: url - a type="url" input while editing, and in preview a link that opens in a
        // new tab, built only from a value that is an http(s) address.
        assertTrue(personForm.contains("type=\"url\" id=\"f_Website\""), "a URL field must be edited in a type=\"url\" input");
        assertTrue(personForm.contains(":href=\"linkHref(loadedRecord?.Website)\" target=\"_blank\" rel=\"noopener noreferrer\""),
                "a URL field must show as a link that opens in a new tab in preview");
        String personListView = contentOf("gen/emission/views/Person/Person-manage-list.html");
        assertTrue(personListView.contains(":href=\"linkHref(row.Website)\" target=\"_blank\" rel=\"noopener noreferrer\""),
                "a URL column must show as a link in the list");
        assertTrue(personListView.contains(":href=\"linkHref(selected?.Website)\""), "a URL field must show as a link in the record sheet");
        // On a document item the dialog is metadata-driven, so the regex travels as a JS literal in
        // the detail register (backslash-safe) rather than as markup.
        // #7726 normalize: the repository brings the value to its stored form on every write, the
        // controller does so before its checks read it, and the form applies the same on blur.
        String personRepository = contentOf("gen/emission/data/person/PersonRepository.java");
        assertTrue(
                personRepository.contains("public static void normalize(PersonEntity entity)")
                        && personRepository.contains("org.eclipse.dirigible.sdk.db.Normalize.apply(entity.Phone, false, \" -()\", null)")
                        && personRepository.contains("org.eclipse.dirigible.sdk.db.Normalize.apply(entity.Iban, true, \" \", \"upper\")"),
                "a field normalize must emit the repository's normalize step, got: " + personRepository);
        assertTrue(personController.contains("PersonRepository.normalize(entity);"),
                "the controller must normalize before its pattern check reads the value");
        assertTrue(personForm.contains(
                "@blur=\"form.Phone = ((v) => typeof v === 'string' ? v.split('').filter((c) => !' -()'.includes(c)).join('') : v)(form.Phone)\""),
                "a field normalize must reach the form input as a blur handler, got: " + personForm);
        String linePatternRegister = contentOf("gen/emission/js/components/pages/Entry/EntryLine.detail.js");
        assertTrue(linePatternRegister.contains("pattern: '^[A-Z]{3}-[0-9]{4}$'"),
                "an item field pattern must reach the item-dialog column metadata, got: " + linePatternRegister);
        // forbidWhen UI half (#7275): the same rule reaches the EntryLine.detail.js panel as a guard it
        // evaluates against the master it already holds, so Add/edit/delete are hidden while Entry is
        // POSTED - the server 400 still holds on every path, this only stops offering the click.
        assertTrue(
                linePatternRegister.contains("forbidWhen:") && linePatternRegister.contains("property: 'Status'")
                        && linePatternRegister.contains("value: '2'"),
                "a forbidWhen over the composition master must reach the detail register as a UI guard, got: " + linePatternRegister);

        // visibleWhen (#7502): the field gate reaches the entry form as the input's x-show, reading the
        // live form and falling back to the init status on a create page that has none yet...
        String entryForm = contentOf("gen/emission/views/Entry/Entry-form.html");
        assertTrue(entryForm.contains("x-show=\"(form.Status == null || form.Status === '' ? '1' : String(form.Status)) === '2'\""),
                "a field visibleWhen must reach the form input as its x-show gate, got: " + entryForm);
        // ...and the panel gate reaches the child's detail registration as terms over the MASTER, which
        // the form's detail panel evaluates against the record it holds.
        String copyRegister = contentOf("gen/emission/js/components/pages/Entry/EntryCopy.detail.js");
        assertTrue(copyRegister.contains("visibleWhen: [{ property: 'Status', equal: false, value: '1' }]"),
                "a child visibleWhen must reach the detail register as master terms, got: " + copyRegister);
        assertFalse(linePatternRegister.contains("visibleWhen:"), "an ungated child registers no gate");
        assertTrue(entryForm.contains("x-show=\"visibleWhenHolds(d.visibleWhen, form)\""),
                "the form's detail panels must be gated on the registered terms, got: " + entryForm);

        // number: stampOn: create - the generated DAO must allocate from the DECLARED series by
        // name (the shape deliberately never appears in generated code - it is tenant data).
        String receiptRepository = contentOf("gen/emission/data/receipt/ReceiptRepository.java");
        assertTrue(receiptRepository.contains("DocumentNumbers.next(\"Emission Receipt\")"),
                "number: stampOn: create must emit the insert-time allocation from the named series into the repository");

        // calculatedActionOnCreate on a to-one RELATION: the FK must be assigned from the action in the
        // generated repository, exactly as for a field. This is the whole regression - a relation IS an
        // ordinary property in the .model, but only FIELDS used to carry the calculated attributes into
        // it, so the keyword parsed, validated and reached the .intent while the emitted repository
        // contained no assignment at all: the create stored null with every pipeline step green.
        // Asserting the .model attribute alone would NOT have caught it (that layer was fine), and
        // asserting the runtime alone could pass on a coincidental default - hence all three layers,
        // here and in assertRuntimeEnforcement.
        String quoteRepository = contentOf("gen/emission/data/quote/QuoteRepository.java");
        assertTrue(quoteRepository.contains("entity.Tariff = Beans.get(QuoteTariffAction.class).calculate(entity);"),
                "calculatedActionOnCreate on a to-one relation must assign the FK from the action in the repository, got: "
                        + quoteRepository);
        assertTrue(quoteRepository.contains("import custom.QuoteTariffAction;"),
                "the entity's imports: must be decoded into the generated repository so the action resolves by simple name");
        assertTrue(contentOf("emission.model").contains("\"calculatedActionOnCreate\": \"QuoteTariffAction\""),
                "the relation's calculated action must reach the .model property every downstream template reads");

        // A requiredWhen conditioned on a status a BUTTON sets is the repository's (#7553): PostDoc is
        // the only way into POSTED and writes through the repository's targeted primitive, so a rule
        // left in the controllers' validate() would never run when a document is posted. The gate is
        // derived from the condition - the model still authors it ungated.
        String docController = contentOf("gen/emission/api/doc/DocController.java");
        assertFalse(docController.contains("A posted document must name its counterparty"),
                "a requiredWhen on a button's status must not be left to the controllers the button bypasses, got: " + docController);
        String docGateRepository = contentOf("gen/emission/data/doc/DocRepository.java");
        assertTrue(
                docGateRepository.contains("A posted document must name its counterparty")
                        && docGateRepository.contains("PartyRepository().findById(hop0Fk)"),
                "a requiredWhen on a button's status must be enforced by the repository every writer reaches, got: " + docGateRepository);
        // A guard on a TO-ONE is compared NUMERICALLY, not with a boxed equality (#7237): the FK
        // column is typed from the target's key, and a cross-model target's key is only readable from
        // the owner's .model, where a long is as legal as an integer - Objects.equals(Long, 2) never
        // holds, so the boxed form would switch the rule off while looking authored. That the guard
        // actually fires is asserted over REST in assertRuntimeEnforcement.
        assertFalse(docGateRepository.contains("java.util.Objects.equals(entity.Status, 2)"),
                "a to-one guard must not be a boxed equality against an int literal, got: " + docGateRepository);
        // ...while a GATED comparison against a literal (#7338) is the repository's, guarded on the
        // status the document is being persisted with - so a draft may still carry nothing.
        assertTrue(
                docGateRepository.contains("if (entity.Status != null && entity.Status == 2)")
                        && docGateRepository.contains(
                                "!(new java.math.BigDecimal(entity.Amount.toString()).compareTo(new java.math.BigDecimal(\"0\")) > 0)")
                        && docGateRepository.contains("A posted document must carry a positive amount"),
                "a gated checks: compare must be enforced by the repository at its gate status, got: " + docGateRepository);

        String entryRepository = contentOf("gen/emission/data/entry/EntryRepository.java");
        assertTrue(entryRepository.contains("An entry needs at least one \\\"line\\\""),
                "checks: itemsMin must emit its authored message into the repository gate, escaped for the literal it lands in");
        assertTrue(entryRepository.contains("Debits must equal credits"),
                "checks: itemsSumEqual must emit its authored message into the repository gate");
        // A value required only under a condition (#7094). The rule reaches the value THROUGH the
        // relation, so the gate loads the related row by FK first - a check that could only ever read
        // the record's own columns would not express the rule the module actually has ("an e-mailed
        // invoice needs the customer's address"), and the condition is rendered against the guarded
        // property's declared type, because a boxed comparison across types is silently always-false.
        assertTrue(
                entryRepository.contains("An audited entry must be booked against an account carrying a tax code")
                        && entryRepository.contains("AccountRepository().findById(hop0Fk)")
                        && entryRepository.contains("java.util.Objects.equals(entity.Note, \"audited\")"),
                "checks: requiredWhen must load the hop, test the condition and refuse the empty value, got: " + entryRepository);
        // ...and required when ANY line satisfies the condition (#7560): the repository reads the lines
        // at the gate and tests the rate BY VALUE - a boxed equality on a decimal never holds.
        assertTrue(
                entryRepository.contains("A zero-rated line needs its legal ground (VAT Act art. 114)")
                        && entryRepository.contains("for (EntryLineEntity item : new EntryLineRepository().findAll(")
                        && entryRepository.contains("compareTo(new java.math.BigDecimal(\"0\")) == 0"),
                "checks: requiredWhen whenAnyItem must read the lines at the gate and compare the rate by value, got: " + entryRepository);
        // ...and every check walking the same relation shares ONE load of its row per call (#7526): the
        // repository declares a single per-call map, and each check's hop goes through it keyed by the
        // repository and the foreign key - N checks over Account.* cost one findById, not N.
        String enforceChecks = entryRepository.substring(entryRepository.indexOf("private void enforceChecks("));
        enforceChecks = enforceChecks.substring(0, enforceChecks.indexOf("\n    }\n"));
        assertEquals(1, countOf(enforceChecks, "java.util.Map<String, Object> loadedHops = new java.util.HashMap<>();"),
                "enforceChecks must declare one shared map of loaded hops, got: " + enforceChecks);
        assertEquals(2, countOf(enforceChecks, "AccountRepository:\" + hop0Fk"),
                "both checks over Account.* must load the account through the shared map, got: " + enforceChecks);
        // ...and the CONDITION may read the hop too (#7495): the ungated twin lands in the controller,
        // loading the account by FK and comparing its to-one BY VALUE - a boxed equality against a key
        // whose Java width follows the target's would switch the rule off (#7237).
        assertTrue(
                entryController.contains("An entry against a tax-exempt account must say why in its note")
                        && entryController.contains("java.util.Objects.equals((hop0 == null ? null : hop0.TaxCode), \"EXEMPT\")")
                        && entryController.contains("(hop0 == null ? null : hop0.Parent).longValue() == 0L"),
                "checks: requiredWhen must read its condition through the hop, got: " + entryController);
        // ...and both gates must query the document's LINES. The items child used to be whichever
        // composition child a HashMap iteration yielded first, so a document that also owns a printed
        // copy, a payment allocation or a promotion counted THOSE rows (#7027) - an invoice guard that
        // could never be satisfied, with every pipeline step green and the authored message present.
        assertTrue(entryRepository.contains("new EntryLineRepository().findAll("),
                "a document check must count the document's line items, got: " + entryRepository);
        assertFalse(entryRepository.contains("new EntryCopyRepository().findAll("),
                "a document check must not count a sibling composition child (the printed copy), got: " + entryRepository);
        // Deleting the master deals with the children it OWNS (#7100). A deleted header used to leave
        // its lines behind pointing at an id that no longer exists - invisible in the UI, since no
        // parent page renders them, and still counted by every report and roll-up over the child. The
        // cascade goes through the child's OWN repository, so its -deleted event (hence the roll-up
        // relinquishing), its history trail and its own cascade all run.
        assertTrue(
                entryRepository.contains("private void deleteOwnedChildren(Object id)")
                        && entryRepository.contains("EntryLineOwner.delete(EntryLineRow)"),
                "a composition master must delete the children it owns through their own repository, got: " + entryRepository);
        // ...and the record and its children leave together or not at all: a repository call is
        // otherwise its own transaction, so a failure half-way through would commit some of the
        // children and keep the record - the very orphan state the cascade exists to prevent. The
        // refusal runs in that same unit, ahead of the children: the record is locked before its
        // references are counted (#8252).
        assertTrue(Pattern.compile(
                "UnitOfWork\\.callRetryingDeadlock\\(\\(\\) -> \\{[^{}]*requireDeletable\\(entity\\.Id\\);\\s*deleteWithOwnedChildren\\(entity\\);\\s*return null;\\s*\\}\\);")
                          .matcher(entryRepository)
                          .find()
                && Pattern.compile(
                        "UnitOfWork\\.callRetryingDeadlock\\(\\(\\) -> \\{[^{}]*requireDeletable\\(id\\);\\s*deleteByIdWithOwnedChildren\\(id\\);\\s*return null;\\s*\\}\\);")
                          .matcher(entryRepository)
                          .find(),
                "the cascade must run as one unit of work with the record's own delete, its refusal first, got: " + entryRepository);
        // ...and the author's alternative is the refusal, on the child that declared it - naming both
        // entities and how many children there are (#8777), in the repository, so it holds for a
        // reaction and a cascade too, not only for REST.
        assertTrue(
                entryRepository.contains("long children2 = new gen.emission.data.entry.EntryCopyRepository()")
                        && entryRepository.contains("if (children2 > 0) {")
                        && entryRepository.contains("DeleteRefusals.hasChildren(messageCatalog(), \"Entry\", labelCatalogKey(),")
                        && entryRepository.contains("\"Entry Copy\", \"") && entryRepository.contains(", children2);"),
                "whenMasterDeleted: refuse must reject the master's delete while children exist, got: " + entryRepository);
        assertFalse(entryRepository.contains("EntryCopyOwner.delete("),
                "a refusing child must not be cascaded into, got: " + entryRepository);
        // ...and EVERY refusal is decided before the FIRST cascade. Checked per child in model order
        // instead - EntryLine is declared before the refusing EntryCopy - a delete of the entry removed
        // every line and only THEN refused. The unit of work brings the rows back, but History writes on
        // its own raw-JDBC connection by design, so the trail permanently recorded deletes of lines that
        // still exist (#7143).
        assertTrue(entryRepository.indexOf("DeleteRefusals.hasChildren(") < entryRepository.indexOf("EntryLineOwner.delete(EntryLineRow)"),
                "a whenMasterDeleted refusal must be checked before the first cascade runs, got: " + entryRepository);
        // Secondary, same cascade: a document line's delete calls the master's recalculate(fk), so
        // sweeping N lines away with their master issued N reads, N targeted updates and N SYSTEM
        // "totals changed" history rows against a row that is gone microseconds later. The master marks
        // its own id for the duration of the cascade, and recalculate honours the mark (#7143).
        // Asserted on Bill, the fixture's DOCUMENT master: the suspension exists only where a totals
        // write-back does. Entry declares no aggregate of its lines and neither of its two composition
        // children is the document's items, so its repository carries no recalculate to suspend - the
        // guard could never be emitted there.
        String documentMasterRepository = contentOf("gen/emission/data/bill/BillRepository.java");
        assertTrue(
                documentMasterRepository.contains("DELETING_IDS.get().add(deletingMaster)")
                        && documentMasterRepository.contains("if (DELETING_IDS.get().contains(String.valueOf(id)))"),
                "a master being deleted must suspend the per-line totals write-back, got: " + documentMasterRepository);
        // The children's own repositories own nothing: neither may cascade into its master.
        assertFalse(contentOf("gen/emission/data/entry/EntryLineRepository.java").contains("deleteOwnedChildren"),
                "a childless composition child must emit no cascade at all");
        // A workflow setter/writer persists via the TARGETED updateProperty/updateProperties write - the
        // checks-bearing repository must OVERRIDE it to still run the posting gate, so converting the
        // setter from a full-row merge to a targeted write did not silently drop the check (the
        // silent-degradation class this IT exists to catch).
        assertTrue(entryRepository.contains("public int updateProperties(") && entryRepository.contains("enforceChecks(entity)"),
                "a checks-bearing entity must enforce its document checks on the targeted updateProperties write path");
        // The mirror image, and the reason the gate is CONDITIONAL: a write that touches only
        // platform-owned columns has nothing for a document check to refuse. The trigger's ProcessId
        // write-back arrives on this very path, after its process instance has already started, so a gate
        // that refused it left the instance running with nothing pointing at it (#6815).
        assertTrue(
                entryRepository.contains("SYSTEM_PROPERTIES = java.util.List.of(\"ProcessId\", \"ProcessIds\")")
                        && entryRepository.contains("boolean authoredWrite = touchesAuthoredColumn(values)")
                        && entryRepository.contains("if (authoredWrite) {"),
                "the document gate must run only for a write that touches an authored column, got: " + entryRepository);

        String lineController = contentOf("gen/emission/api/entry/EntryLineController.java");
        assertTrue(lineController.contains("Exactly one of debit/credit"),
                "checks: exactlyOne must emit its authored message into the row-level REST validation");
        // #6695: the master's immutability reaches its LINES. A child declares no immutability of its
        // own, yet its writes recompute the master's totals - so without this the lock had an
        // unguarded back door through the child's controller, which the UI never offers but REST did.
        assertTrue(lineController.contains("requireMasterMutable"),
                "a composition child of an immutable master must emit the inherited lock into its REST controller");
        assertTrue(lineController.contains("EntryRepository masterRepository"),
                "the inherited lock must consult the MASTER's repository, got: " + lineController);
        // forbidWhen (#7275) UNGATED + one hop to the PARENT: the row-level REST validation loads the
        // parent Entry by FK and refuses the write while it is POSTED - the reject-twin of requiredWhen,
        // reading a value one hop away, with the status NAME resolved to its seed id. The status is a
        // to-one, so its key is compared by value, never boxed (#7509).
        assertTrue(
                lineController.contains("EntryRepository().findById(hop0Fk)")
                        && lineController.contains(
                                "((hop0 == null ? null : hop0.Status) != null && (hop0 == null ? null : hop0.Status).longValue() == 2L)")
                        && lineController.contains("Cannot add a line to a posted entry"),
                "an ungated forbidWhen must load the parent hop and refuse the write on the REST controller, got: " + lineController);
        // ...and the same rule reaches the DELETE verb (#7372): removing a guarded row is a change like
        // any other, and the largest of the three the panel hides. Checked against the STORED row,
        // since a delete carries no payload.
        assertTrue(
                lineController.contains("private static void requireDeletable(EntryLineEntity entity) {")
                        && lineController.contains("repository.findOne(id).ifPresent(stored -> requireDeletable(stored));"),
                "an ungated forbidWhen must refuse the delete of the row it guards, got: " + lineController);
        // The check kinds about the VALUES a write carries have nothing to say about a delete, so the
        // guard is emitted for forbidWhen alone - Doc carries an ungated requiredWhen and no forbidWhen.
        assertFalse(docController.contains("requireDeletable"),
                "only forbidWhen reaches the delete verb - a requiredWhen is about the content of a write, got: " + docController);
        // checks: agree (#7409): both sides are ONE HOP away, so the generated controller loads each
        // related record by its foreign key and compares the property they must share - the rule a
        // hand-written guard class used to carry. The two readings of an unset side are both emitted:
        // the default skips the comparison, `whenNull: refuse` rejects the write.
        String linkController = contentOf("gen/emission/api/entrylink/EntryLinkController.java");
        assertTrue(
                linkController.contains("DocRepository().findById(hop0Fk)") && linkController.contains("Object agreeLeft = (hop0 == null")
                        && linkController.contains("agreeLeft != null && agreeRight != null && !agreeLeft.equals(agreeRight)")
                        && linkController.contains("The document and the entry are not in the same state"),
                "an agree check must load both sides and refuse a disagreement on the REST controller, got: " + linkController);
        assertTrue(
                linkController.contains("agreeLeft == null || agreeRight == null || !agreeLeft.equals(agreeRight)")
                        && linkController.contains("An entry and its storno must be in the same state"),
                "whenNull: refuse must reject an unset side too, got: " + linkController);
        // ...and each parent's repository guards the agreed property on every update path (#7589): the
        // user's full-row update, the system's updateWithoutEvent and the targeted write a workflow
        // setter uses, the last comparing against the values captured before it applies its own.
        String walletRepository = contentOf("gen/emission/data/wallet/WalletRepository.java");
        assertTrue(
                walletRepository.contains("new gen.emission.data.walletcoupon.WalletCouponRepository()")
                        && walletRepository.contains(".eq(\"Wallet\", id))")
                        && walletRepository.contains("\", \"A coupon is redeemed only against a wallet of its own party\");"),
                "a parent of an agree junction must refuse re-pointing the agreed property while referenced, got: " + walletRepository);
        assertEquals(2, countOf(walletRepository, "requireAgreementKept(entity);"), "update() and updateWithoutEvent() must both ask");
        assertTrue(walletRepository.contains("requireAgreementKept(id, agreedBefore, entity);"),
                "the targeted write must ask too, against the values it captured before applying its own");
        assertTrue(contentOf("gen/emission/data/coupon/CouponRepository.java").contains(".eq(\"Coupon\", id))"),
                "BOTH sides of the junction are guarded");

        // The document's own line items are the same story through a different layout - and it is the
        // one where the child literally resums the master (BillLineRepository -> BillRepository).
        assertTrue(contentOf("gen/emission/api/bill/BillLineController.java").contains("requireMasterMutable"),
                "a document ITEM of an immutable master must emit the inherited lock into its REST controller");
        // ...and the opt-out really opts out: the settlement-style collection keeps its writes.
        String campaignNoteController = contentOf("gen/emission/api/campaign/CampaignNoteController.java");
        assertFalse(campaignNoteController.contains("requireMasterMutable"),
                "locksWithMaster: false must leave the child's REST writes unguarded");

        String schema = contentOf("gen/emission/schema/" + PROJECT + ".schema");
        // entity-level unique (#6763): the composite key has to reach the schema, which is the only
        // place it can be created. Asserted here as well as at runtime so a regression says WHICH
        // layer dropped it.
        assertTrue(schema.contains("\"PartyCode_Party_Code\""), "the composite business key must be emitted into the schema: " + schema);
        // The authored conflict message is the repository's (#8661), so every writer answers with it.
        assertTrue(
                contentOf("gen/emission/data/partycode/PartyCodeRepository.java").contains(
                        "This \\\"code\\\" is already registered for the party"),
                "the generated repository must carry the authored conflict message");
        String partyCodeController = contentOf("gen/emission/api/partycode/PartyCodeController.java");
        // entity-level orderBy (#7727): the declared row order has to reach BOTH query shapes of the
        // list endpoint - the paged read and the filtered search - because an unordered page is free
        // to be a different slice on every call, so ordering it after the fact orders the wrong rows.
        assertTrue(partyCodeController.contains("repository.findAll(actualLimit, actualOffset, \"e.Code desc, e.Id asc\")"),
                "the paged list must ask the database for the declared order: " + partyCodeController);
        assertTrue(partyCodeController.contains("orderBy = \"e.Code desc, e.Id asc\";"),
                "a filtered list must read in the same order as the unfiltered one");
        // ...and a picker whose target declares one keeps it rather than re-sorting by display text.
        String partyCodeForm = contentOf("gen/emission/js/components/pages/PartyCode/PartyCodeFormPage.js");
        assertTrue(partyCodeForm.contains("this.sortOptions(") && partyCodeForm.contains(", 'true')"),
                "the Party picker must be told its target is already ordered by the server, so it keeps that order "
                        + "instead of re-sorting by display text: " + partyCodeForm);
        assertTrue(schema.contains("EMISSION_UNIT_LANG"), "multilingual must emit the _LANG translation table into the schema");
        // manyToMany: the link entity is an ordinary entity from parse time on, so it must reach the
        // schema as its own table and the REST layer as its own (detail) controller. Asserting the
        // parsed model alone is exactly what let the keyword generate nothing for so long.
        assertTrue(schema.contains("EMISSION_COURSE_TAG"), "manyToMany must emit the intermediate entity's table into the schema");
        String courseTagController = contentOf("gen/emission/api/course/CourseTagController.java");
        assertTrue(courseTagController.contains("Course") && courseTagController.contains("Tag"),
                "the link controller must carry both ends of the n:m, got: " + courseTagController);
        assertHistoryEmission(schema, entryRepository);
        String unitRepository = contentOf("gen/emission/data/settings/UnitRepository.java");
        assertTrue(unitRepository.contains("Translator"), "multilingual must emit the read-time translation overlay into the repository");

        // A report reading that nomenclature's label overlays it in SQL instead - the report backend
        // never loads an entity, so the Translator cannot reach it. The join is LEFT and the column a
        // COALESCE so an untranslated row keeps its base value, and the language is a bound parameter
        // (never interpolated) that the report repository fills from the request.
        String claimsByUnitReport = contentOf("ClaimsByUnit.report");
        assertTrue(claimsByUnitReport.contains(
                "LEFT JOIN \\\"EMISSION_UNIT_LANG\\\" as Unit_LANG ON Unit_LANG.\\\"Id\\\" = Unit.\\\"UNIT_ID\\\" AND Unit_LANG.\\\"Language\\\" = :language"),
                "a translated report dimension must join the language table for the request language: " + claimsByUnitReport);
        assertTrue(claimsByUnitReport.contains("COALESCE(Unit_LANG.\\\"Name\\\", Unit.\\\"UNIT_NAME\\\")"),
                "a translated report dimension must fall back to its base value: " + claimsByUnitReport);
        String claimsByUnitRepository = contentOf("gen/claimsbyunit/data/reports/ClaimsByUnitRepository.java");
        assertTrue(claimsByUnitRepository.contains("parameter(\"language\", \"VARCHAR\", language())"),
                "the report repository must bind the language parameter its query uses");
        assertTrue(claimsByUnitRepository.contains("User.findLanguageCode()"),
                "the report's language must be the code of the caller's language, reduced by the SDK's one rule (#9373)");
        // Authored parameters: declared on the .report with the value they bind when the request
        // carries none, bound by the repository, and exposed as query parameters by the controller.
        assertTrue(claimsByUnitReport.contains("\"name\": \"minTotal\"") && claimsByUnitReport.contains("\"initial\": \"0\""),
                "an authored report parameter must be declared on the .report with its initial value: " + claimsByUnitReport);
        assertTrue(claimsByUnitRepository.contains(
                "parameter(\"minTotal\", \"DECIMAL\", value(filter, \"minTotal\", \"DECIMAL\", label(\"Min Total\", \"paramMinTotal\"), \"0\"))"),
                "the report repository must bind each authored parameter, typed from its target field");
        assertTrue(contentOf("gen/claimsbyunit/api/reports/ClaimsByUnitController.java").contains("@QueryParam(\"minTotal\")"),
                "the report controller must expose each authored parameter as a query parameter");
        // A dashboard count tile over an AGGREGATING report reads ONE aggregated number: the rows are
        // groups, so the record count is the count(*) measure SUMMED, and summing it in the browser
        // meant shipping every group row of the report per tile per dashboard load (dirigible #7161).
        assertTrue(claimsByUnitRepository.contains("SELECT SUM(\\\"\" + column + \"\\\") AS \\\"REPORT_SUM\\\" FROM ("),
                "the report repository must aggregate the count column in SQL: " + claimsByUnitRepository);
        assertTrue(claimsByUnitRepository.contains("NUMERIC_COLUMN_TYPES.contains"),
                "the summed column must be validated as numeric - a total over a text column is a client error");
        assertTrue(contentOf("gen/claimsbyunit/api/reports/ClaimsByUnitController.java").contains("@Post(\"/sum\")"),
                "the report controller must expose the server-side sum the count tile reads");

        // aging (#7888): the as-of date is the report's own DATE parameter, and its CURRENT_DATE initial
        // is resolved per request - never baked in as the day the module was generated.
        String entryAgingRepository = contentOf("gen/entryaging/data/reports/EntryAgingRepository.java");
        assertTrue(entryAgingRepository.contains(
                "parameter(\"asOf\", \"DATE\", value(filter, \"asOf\", \"DATE\", label(\"As Of\", \"paramAsOf\"), java.time.LocalDate.now().toString()))"),
                "the aging report must bind its as-of date to today when the request carries none: " + entryAgingRepository);

        // A relative-moment initial (#8506) is resolved by the repository per request - never a date
        // frozen at generation.
        String debitInWindowRepository = contentOf("gen/debitinwindow/data/reports/DebitInWindowRepository.java");
        assertTrue(
                debitInWindowRepository.contains(
                        "value(filter, \"toDay\", \"DATE\", label(\"To Day\", \"paramToDay\"), moment(\"START_OF_MONTH+P1M-P1D\"))"),
                "the to-bound must resolve its moment per request: " + debitInWindowRepository);

        // The period's page (#8506): a preset select beside the two dates, the presets with their
        // moments for the page to resolve, and the window named in the title.
        String debitInPeriodPage = contentOf("gen/debitinperiod/reports/DebitInPeriod/index.html");
        assertTrue(debitInPeriodPage.contains("x-model=\"preset\"") && debitInPeriodPage.contains("periodText"),
                "the period report page must offer the presets and name the window: " + debitInPeriodPage);
        String debitInPeriodScript = contentOf("gen/debitinperiod/reports/DebitInPeriod/report.js");
        assertTrue(debitInPeriodScript.contains("previousMonth") && debitInPeriodScript.contains("START_OF_MONTH-P1D"),
                "the period report script must carry the presets' moments: " + debitInPeriodScript);
        String debitInPeriodRepository = contentOf("gen/debitinperiod/data/reports/DebitInPeriodRepository.java");
        assertTrue(debitInPeriodRepository.contains("moment(\"CURRENT_DATE-P29D\")"),
                "the period's default window must be resolved per request: " + debitInPeriodRepository);

        // kind: statement (#6938): the line classification is a generated .view artifact next to the
        // .report - the selectors and labels live THERE, as data the ViewsSynchronizer provisions,
        // never inside the generated repository.
        // union (#7946): the members are a generated <REPORT>_UNION view the report reads as its table.
        String entryUnionView = contentOf("EntryAgingUnionUnion.view");
        assertTrue(entryUnionView.contains("\"name\": \"EMISSION_ENTRY_AGING_UNION_UNION\"") && entryUnionView.contains("UNION ALL"),
                "the union must be emitted as its own view: " + entryUnionView);
        String entrySheetView = contentOf("EntrySheetLines.view");
        assertTrue(entrySheetView.contains("\"name\": \"EMISSION_ENTRY_SHEET_LINES\""),
                "the statement's lines view must be a named database object: " + entrySheetView);
        assertTrue(entrySheetView.contains("LIKE 'Vault%'"), "the line selectors must live in the view: " + entrySheetView);
        assertTrue(entrySheetView.contains("CAST(NULL AS VARCHAR(255)) as \\\"ACCOUNT_CODE\\\""),
                "every line must carry a head arm, so an unmatched line still renders: " + entrySheetView);
        // ...and on the cash basis (#7857) the per-entry cash totals are a second structural view.
        String cashTotalsView = contentOf("CashFlowCashTotals.view");
        assertTrue(cashTotalsView.contains("\"name\": \"EMISSION_CASH_FLOW_CASH_TOTALS\""),
                "the cash-flow statement's entry totals must be a named database object: " + cashTotalsView);
        // kind: ledger (#7887): a group account's subtree is the parameter-free closure of the chart,
        // so it is a generated .view too, and the .report binds the account as a parameter over it.
        String accountTreeView = contentOf("CashCardAccountTree.view");
        assertTrue(accountTreeView.contains("\"name\": \"EMISSION_CASH_CARD_ACCOUNT_TREE\"") && accountTreeView.contains("WITH RECURSIVE"),
                "the ledger's account closure must be a named recursive view: " + accountTreeView);
        String cashCardReport = contentOf("CashCard.report");
        assertTrue(cashCardReport.contains("\"kind\": \"ledger\"") && cashCardReport.contains("\"name\": \"account\""),
                "the ledger report must carry its kind and declare the account parameter: " + cashCardReport);
        String entrySheetReport = contentOf("EntrySheet.report");
        assertTrue(entrySheetReport.contains("FROM \\\"EMISSION_ENTRY_SHEET_LINES\\\""),
                "the .report query must read the generated view: " + entrySheetReport);
        assertFalse(entrySheetReport.contains("LIKE"),
                "the .report query must not re-ship the classification the view holds: " + entrySheetReport);
        // ... and whatever SQL still reaches the repository is joined from PER-LINE literals - a
        // multi-kilobyte single-line literal is what overflowed the source parser and took
        // synchronization down platform-wide (#6936).
        String entrySheetRepository = contentOf("gen/entrysheet/data/reports/EntrySheetRepository.java");
        assertTrue(entrySheetRepository.contains("String.join(\"\\n\""),
                "the repository QUERY must be joined from per-line literals: " + entrySheetRepository);
        assertTrue(entrySheetRepository.contains("WITH \\\"ACCOUNT_BALANCES\\\""),
                "the windowed ledger reduction stays in the repository - it binds the date parameters: " + entrySheetRepository);

        // The seed's RELATION key (Parent: 1) must survive into the CSV as the FK column - an
        // unknown/mis-cased key is dropped silently and CSVIM then skips the rows.
        String accountsCsv = contentOf("accounts.csv");
        assertTrue(accountsCsv.contains("ACCOUNT_PARENT"), "a seed row's relation key must emit the FK column into the seed CSV");

        // subset (#6878): ONE plain VARCHAR column carrying the selected keys as a csv - the
        // schema gets the column and must NOT grow a foreign key over it (the schema's FK gate keys
        // on relationshipEntityName alone, which a subset relation deliberately never carries).
        assertTrue(schema.contains("CAMPAIGN_CHANNELS") && schema.contains("BULLETIN_CHANNELS"),
                "a subset relation must emit its value column into the schema");
        assertFalse(schema.contains("Campaign_Channel") || schema.contains("Bulletin_Channel"),
                "a subset relation must not emit an FK structure - its column is a value list, not a reference");
        String subsetFormPage = contentOf("gen/emission/js/components/pages/Campaign/CampaignFormPage.js");
        assertTrue(subsetFormPage.contains("Channels: [],"),
                "the form model must initialize a subset value as an ARRAY - that is what puts the select in multiple mode");
        assertTrue(subsetFormPage.contains("/api/settings/ChannelController"),
                "the multiselect options must load from the lookup's controller under the Settings perspective");
        assertTrue(subsetFormPage.contains(".split(',')") && subsetFormPage.contains(".join(',')"),
                "the form must split the stored csv on load and join it back to the normative shape on save");
        // where: on a subset - a stored key that later fell outside the filter has no option, so its
        // label would silently drop out of the trigger's list while the record still stores it (#6896).
        assertTrue(subsetFormPage.contains("ensureFilteredCurrent('Channels'"),
                "a filtered subset must splice its stored out-of-filter keys back in for label resolution");
        // The seeded value column: the relation-name key emits the quoted csv cell (the cell carries
        // the field delimiter, so an unquoted emission would shear the row apart).
        String bulletinsCsv = contentOf("bulletins.csv");
        assertTrue(bulletinsCsv.contains("BULLETIN_CHANNELS"), "a seed row's subset key must emit the value column into the seed CSV");
        assertTrue(bulletinsCsv.contains("\"1,3\""),
                "the subset seed cell must be quoted (it carries the field delimiter) and normalized - authored \"3,1,3\"");
        // ... and the register of the records referencing Campaign renders that same value as LABELS:
        // the column carries the `multi` flag beside the options lookup, which is what routes the cell
        // through the lookup per key instead of printing the raw list (#6896).
        String campaignRegister = contentOf("gen/emission/js/components/pages/Campaign/Campaign.related.js");
        assertTrue(campaignRegister.contains("name: 'Channels'") && campaignRegister.contains("multi: true"),
                "a register column over a subset must carry the multi flag, got: " + campaignRegister);
        assertTrue(campaignRegister.contains("lookup: { url: '" + API + "/settings/ChannelController'"),
                "a register column over a subset must carry the options entity's lookup, got: " + campaignRegister);
        // The shape is normative, so the REPOSITORY holds it - on the create path, the user update path
        // and the system write alike. The generated form normalizes too; that is the belt, not the rule
        // (#6897). So do the two rows the checks before a create and an update judge (#9634).
        String campaignRepository = contentOf("gen/emission/data/campaign/CampaignRepository.java");
        assertEquals(5, campaignRepository.split("normalizeKeySet\\(entity.Channels, \"Channels\"", -1).length - 1,
                "every write path of the repository, and the rows the checks judge, must normalize the subset value, got: "
                        + campaignRepository);
        assertTrue(entryRepository.contains("EntryLineRepository"),
                "aggregate: true must make the master repository recompute totals from its items child");

        // A DERIVED recompute (document totals, roll-up, keyed aggregate) must persist ONLY the columns it
        // computed. Merging the whole row back silently reverts a concurrent user write to any other column
        // of that row - the lost-update family fixed for the trigger write-back in #6226 and the workflow
        // setters/writers in #6306, of which the recompute path was the last member.
        String billRepository = contentOf("gen/emission/data/bill/BillRepository.java");
        assertTrue(billRepository.contains("totals.put(\"Amount\"") && billRepository.contains("super.updateProperties(id, totals)"),
                "the document-totals recompute must persist only the total columns, not merge the whole master row");
        assertFalse(billRepository.replaceAll("\\s+", " ")
                                  .contains("recalculate(entity); return super.update(entity);"),
                "the document-totals recompute must not fall back to the full-row write");
        // recalculate() also refreshes the header's EXPRESSION-calculated fields (balanceDue derives
        // from the aggregate amount) and persists them in the same targeted write - actions are
        // deliberately not run there.
        String billHeaderRepository = contentOf("gen/emission/data/bill/BillRepository.java");
        assertTrue(billHeaderRepository.contains("totals.put(\"BalanceDue\", entity.BalanceDue)"),
                "the totals recompute must persist the refreshed calculated field: " + billHeaderRepository);

        // Read-only header (#7501, reworked by #7770): Bill is the fixture's only MANAGE_DOCUMENT
        // master carrying immutableWhen (function: Document + Status == 2), power-only (its Person
        // relation carries no personal: true, so it has no my-surface). An immutable document opens in
        // preview, and preview renders every header field as its VALUE through the shared
        // fieldDisplay() - never a disabled input, never the raw form value. A DATE field (dueOn) is
        // the one the #7501 review's "raw model values" finding named.
        String billDocumentView = contentOf("gen/emission/views/Bill/Bill-document.html");
        assertTrue(billDocumentView.contains("x-text=\"fieldDisplay(record.DueOn, 'DATE', '', null) || '\\u2014'\""),
                "the preview must read a DATE field through fieldDisplay(), not print the raw form value: " + billDocumentView);
        // ...and a DROPDOWN relation through its option label (#7576): the options travel as the Alpine
        // scope's options<Prop>, which an x-text expression resolves, so the preview cannot drop the
        // relation.
        assertTrue(billDocumentView.contains("x-text=\"fieldDisplay(record.Person, 'DROPDOWN', '', optionsPerson) || '\\u2014'\""),
                "the preview must show a DROPDOWN relation's option label through fieldDisplay(): " + billDocumentView);
        // ...and so must the rail's Details, the section the read-only fields live in (#7522).
        assertTrue(billDocumentView.contains("x-text=\"fieldDisplay(record.SendOutcome, "),
                "the Details rail must read a read-only field through fieldDisplay(): " + billDocumentView);
        assertFalse(billDocumentView.contains("x-text=\"form."), "no read-only value may print a raw form value: " + billDocumentView);
        // One read-only rendering: the separate frozen-header card and the form it swapped out are gone,
        // and the editable controls exist only outside preview.
        assertFalse(billDocumentView.contains("x-show=\"mutable\""),
                "the header form must not be swapped for a frozen card any more - preview is the read-only header");
        assertTrue(billDocumentView.contains("<template x-if=\"!isPreview\">"),
                "the header controls must render only in the editable modes");
        // The document follows the manage form's bar (#7770): one primary chosen by the page, no Back to
        // list beside Close/Cancel, and the workflow task as the primary rather than in its own banner.
        assertTrue(billDocumentView.contains("primaryAction === 'save' ? 'primary' : 'outline'"),
                "Save must step down to outlined while a clean document's task holds the primary slot");
        assertFalse(billDocumentView.contains("Back to list"), "the document bar must not carry Back to list beside its dismiss");
        assertFalse(billDocumentView.contains("x-h-card"), "the document's groups are headings and rules, not cards");
        // The page's status stepper is chosen and ordered by status id, never by the label it renders
        // (#7592): the picker's options arrive sorted by their TRANSLATED label - here Bulgarian, which
        // the English terminal heuristic cannot read either - and the stepper read off them listed
        // Анулирана, Публикувана, Чернова with a DRAFT record on step 3. No flow of Bill writes its
        // status, so the steps are the non-terminal nomenclature, DRAFT then POSTED, in seed order.
        String billDocumentPage = contentOf("gen/emission/js/components/pages/Bill/BillDocumentPage.js");
        assertEquals("[1,2] active 1",
                pageStatusSteps(billDocumentPage, "BillDocumentPage", "Status",
                        "[{ value: 3, text: 'Анулирана' }, { value: 2, text: 'Публикувана' }, { value: 1, text: 'Чернова' }]", 1),
                "the document page's stepper must follow the lifecycle, not the label order of its options");
        // A row created through a picker's inline "New" is selected and listed even when the picker's
        // reloaded list is narrowed past it, and a failed save of the record that picked it says the
        // row was already saved (#7725) - two independent commits shown as one failure got the row
        // entered twice. Run on the generated page: the header picker (Person) and an item picker
        // narrowed by a `where:` filter (the Unit column of the line dialog).
        assertEquals("42|42:Ada|Person 'Ada' was saved; this record was not.|42",
                pageInlineCreate(billDocumentPage, "BillDocumentPage", "header"),
                "the header picker must select and list the inline-created row, and its failed save must say it was saved");
        assertEquals("43|43,1|Unit 'Pallet' was saved; this record was not.|43",
                pageInlineCreate(billDocumentPage, "BillDocumentPage", "item"),
                "the line dialog must select and list the inline-created row, and its failed save must say it was saved");
        // ...and a document master WITHOUT immutableWhen / immutable / a period lock must never
        // reference mutable at all (#7543): its page script does not define it, so an x-show="mutable"
        // on the header form threw in Alpine and hid the form - Create and Edit rendered no fields.
        // Ticket is a Document master with none of the three, on both the power and the my surface.
        for (String view : List.of("gen/emission/views/Ticket/Ticket-document.html", "gen/emission/views/my/Ticket-document.html")) {
            String markup = HTML_COMMENT.matcher(contentOf(view))
                                        .replaceAll("");
            assertFalse(MUTABLE_REFERENCE.matcher(markup)
                                         .find(),
                    "a document page without immutability must not reference the undefined mutable flag: " + view);
        }
        // A full-row update() PRESERVES the system-owned columns over the payload - and reports the
        // discard when the payload carried a value of its own that is not the stored one (#6937).
        // Silence there made a system writer on the wrong path indistinguishable from a working one:
        // it kept getting 200 while the column it computed never moved. A date is deliberately not
        // reported (the form's own round-trip truncates it, so a difference means nothing) and an
        // absent value never is - that is the partial payload the preservation exists for.
        assertTrue(billRepository.contains("entity.Amount = existingRow.Amount;"),
                "a full-row update must take the aggregate column from the stored row: " + billRepository);
        assertTrue(
                billRepository.contains("isDiscardedByPreservation(entity.Amount, existingRow.Amount)")
                        && billRepository.contains("discarded.add(\"Amount=\" + entity.Amount)"),
                "a discarded system-owned value must be collected for the report: " + billRepository);
        assertTrue(billRepository.contains("carried system-owned {} - discarded"),
                "the discard must be reported once per write, naming what was dropped: " + billRepository);
        // ...on an AUDITED entity, where the two halves sit next to each other: the audit timestamps are
        // preserved WITHOUT being reported (an <input type=datetime-local> round-trips a stored instant
        // as whole minutes, so a difference there is the widget, not a writer), while the audit user and
        // the platform identifiers next to them are reported like any other system-owned column.
        String auditedClaimRepository = contentOf("gen/emission/data/claim/ClaimRepository.java");
        assertTrue(
                auditedClaimRepository.contains("isDiscardedByPreservation(entity.CreatedBy, existingRow.CreatedBy)")
                        && auditedClaimRepository.contains("isDiscardedByPreservation(entity.ProcessId, existingRow.ProcessId)"),
                "a non-date system-owned column must be reported: " + auditedClaimRepository);
        assertTrue(
                auditedClaimRepository.contains("entity.CreatedAt = existingRow.CreatedAt;")
                        && auditedClaimRepository.contains("entity.UpdatedAt = existingRow.UpdatedAt;"),
                "the audit timestamps must still be preserved: " + auditedClaimRepository);
        assertFalse(
                auditedClaimRepository.contains("isDiscardedByPreservation(entity.CreatedAt")
                        || auditedClaimRepository.contains("isDiscardedByPreservation(entity.UpdatedAt"),
                "a date's lossy UI round-trip must not be reported as a discard: " + auditedClaimRepository);
        String billLineRepository = contentOf("gen/emission/data/bill/BillLineRepository.java");
        assertTrue(billLineRepository.contains("new BillRepository().recalculate("),
                "a line change must trigger the master's document-totals recompute");
        // ...and a line written by a TARGETED primitive is still a line change (#6822). A workflow
        // setField and any glue updateProperty / updateProperties / updateDerived land in
        // updateProperties, which used to write the column and leave the header summing to something
        // else than its lines. The guard is on the written columns, so only a write that actually
        // touches an aggregated column - or the FK, which MOVES the line to another document - pays
        // for the resum.
        assertTrue(billLineRepository.contains("values.containsKey(\"Amount\")"),
                "a targeted write of an aggregated column must resum the master: " + billLineRepository);
        assertTrue(billLineRepository.contains("Object documentBefore = entity == null ? null : entity.Bill;"),
                "the targeted write must capture the document the line belonged to before it: " + billLineRepository);
        assertTrue(
                billLineRepository.contains("new BillRepository().recalculate(documentAfter)")
                        && billLineRepository.contains("new BillRepository().recalculate(documentBefore)"),
                "a line moved between documents must resum both: " + billLineRepository);
        // The event-suppressed system write is the third targeted-ish path: it suppresses the event,
        // not the arithmetic. The write and its resum are one unit (#8096), so the body is the in-unit one.
        assertTrue(billLineRepository.contains("UnitOfWork.callRetryingDeadlock(entity, () -> updateWithoutEventInUnit(entity))"),
                "updateWithoutEvent must resum the master in the line's own unit: " + billLineRepository);
        String updateWithoutEvent =
                billLineRepository.substring(billLineRepository.indexOf("private BillLineEntity updateWithoutEventInUnit"));
        assertTrue(updateWithoutEvent.substring(0, updateWithoutEvent.indexOf("\n    }"))
                                     .contains("new BillRepository().recalculate("),
                "updateWithoutEvent must keep the master's totals in step: " + billLineRepository);

        // The roll-up handler records every column it recomputes and persists them through the targeted
        // derived write. The derived.put assertion is load-bearing in the other direction too: an EMPTY
        // derived map would make updateDerived a no-op and silently stop maintaining the roll-up.
        String claimRollup = contentOf("gen/events/emission/ClaimLineClaimRollupOnCreate.java");
        assertTrue(claimRollup.contains("derived.put(\"TotalCost\""),
                "a roll-up must record each recomputed column into the derived map it persists");
        assertTrue(claimRollup.contains("parents.updateDerived("), "a roll-up must persist through the targeted derived write");
        assertFalse(claimRollup.contains("parents.update(parent)"), "a roll-up must not merge the whole parent row back (lost update)");

        // A status roll-up lets go of the status it set (#7016): the parent carries a hidden column for
        // the status the roll-up displaced, every handler variant snapshots into it on the way in and
        // restores from it at zero, and no generated surface renders the column.
        assertTrue(contentOf("emission.model").contains("\"name\": \"DisplacedStatus\""),
                "the parent of a status roll-up must carry the displaced-status column");
        for (String variant : List.of("OnCreate", "OnUpdate", "OnDelete", "OnRekey")) {
            String pledgeRollup = contentOf("gen/events/emission/PledgePaymentPledgeRollup" + variant + ".java");
            assertTrue(
                    pledgeRollup.contains("parent.DisplacedStatus = parent.Status;")
                            && pledgeRollup.contains("parent.Status = parent.DisplacedStatus;")
                            && pledgeRollup.contains("derived.put(\"DisplacedStatus\", null);"),
                    variant + " must snapshot the displaced status on the way in and restore it when the sum is back at zero");
        }
        // One overdraw check per capacity-bearing roll-up (#7448): PledgePayment draws on its pledge's
        // total AND on its fund's budget, and the repository that used to carry a single guard - the
        // first declaration to win - must now carry both, on the create and on the update path alike, and
        // for the row a delete or a move takes out of its parent (#8965).
        String pledgePaymentRepository = contentOf("gen/emission/data/pledge/PledgePaymentRepository.java");
        assertTrue(pledgePaymentRepository.contains("PledgeEntity guardParent = new PledgeRepository().lockAndFind(entity.Pledge)"),
                "the pledge capacity must be guarded: " + pledgePaymentRepository);
        assertTrue(pledgePaymentRepository.contains("PledgeFundEntity guardParent = new PledgeFundRepository().lockAndFind(entity.Fund)"),
                "the fund capacity must be guarded alongside it - not dropped: " + pledgePaymentRepository);
        assertEquals(3, countOf(pledgePaymentRepository, "throw org.eclipse.dirigible.sdk.db.RecordRefusals.capacityExceeded("),
                "the pledge guard runs on create, on update and on a removal: " + pledgePaymentRepository);
        assertEquals(3,
                countOf(pledgePaymentRepository, ".checks.PledgePayment_rollupGuard_Fund_Budget\", \"This fund has only {remaining}"),
                "so does the fund guard, refusing in the authored words (#7542) as a catalog entry (#8775): " + pledgePaymentRepository);
        // WHICH rows the fund's capacity counts (#7542): the filter narrows the re-sum, and the row being
        // written is tested the same way - a row the filter excludes changes no sum, so cancelling an
        // allocation is never refused by the ceiling the cancellation frees. The fit guard (#8096) projects
        // the fund's total over the same rows, so the filter appears once more per path for it.
        // On create and update the fit guard uses the sums the capacity guard read (#9525).
        assertEquals(5, countOf(pledgePaymentRepository,
                "totals(Criteria.create().eq(\"Fund\", entity.Fund).ne(\"Status\", 2).ne(\"Id\", entity.Id), java.util.List.of(\"Amount\"))"),
                "the fund re-sum must count only the rows the roll-up counts: " + pledgePaymentRepository);
        assertEquals(2, countOf(pledgePaymentRepository,
                "fitTotals = siblingTotals2 != null ? siblingTotals2 : totals(Criteria.create().eq(\"Fund\", entity.Fund).ne(\"Status\", 2)"),
                "the fund total's fit must be projected over the rows the roll-up counts (#8096): " + pledgePaymentRepository);
        assertEquals(5, countOf(pledgePaymentRepository, "!(entity.Status != null && entity.Status.longValue() == 2L)"),
                "a cancelled allocation must not be guarded at all - capacity and fit alike: " + pledgePaymentRepository);
        // ...and the asynchronous recompute reads the SAME clauses, which is what keeps the stored
        // balance and the enforced ceiling from disagreeing.
        assertTrue(
                contentOf("gen/events/emission/PledgePaymentFundRollupOnUpdate.java").contains(
                        "Criteria.create().eq(\"Fund\", entity.Fund).ne(\"Status\", 2)"),
                "the recompute must query by the same filter as the guard");

        assertFalse(contentOf("gen/emission/js/components/pages/Pledge/PledgeFormPage.js").contains("DisplacedStatus"),
                "the displaced status is bookkeeping - it must not reach the form model");
        assertFalse(contentOf("gen/emission/views/Pledge/Pledge-form.html").contains("DisplacedStatus"), "...nor be rendered on the form");
        assertFalse(contentOf("gen/emission/views/Pledge/Pledge-manage-list.html").contains("DisplacedStatus"),
                "...nor on the master's list");

        // The keyed aggregate handler writes the aggregate column of an EXISTING target row targeted. The
        // resolved primary key in the call also proves the descriptor's targetPk reached the template: an
        // unforwarded parameter renders literally and compiles into nothing usable (the #6306 countProperty
        // class of bug).
        // #7703: a posting whose target carries immutableInPeriod asks the register BEFORE it writes,
        // and renders one reopen sweep per channel a register's status moves on.
        String freightPosting = contentOf("gen/events/emission/FreightPostingPosting.java");
        assertTrue(freightPosting.contains("if (!periodOpen("), "the pre-check: " + freightPosting);
        assertTrue(freightPosting.contains("stays unposted"), "and it says which document it left unposted: " + freightPosting);
        assertTrue(freightPosting.contains("public void post(gen.emission.data.consignment.ConsignmentEntity source)"),
                "the body the sweep re-runs: " + freightPosting);
        String freightReopen = contentOf("gen/events/emission/FreightPostingPostingReopen.java");
        assertTrue(freightReopen.contains("\"emission-test-AccountingPeriod-AccountingPeriod-transitioned\""), freightReopen);
        assertTrue(
                freightReopen.contains(".ge(\"ShippedOn\", period.StartDate)")
                        && freightReopen.contains(".le(\"ShippedOn\", period.EndDate)"),
                "the sweep asks for the documents this reopening is about: " + freightReopen);
        assertTrue(
                contentOf("gen/events/emission/FreightPostingPostingReopenOnUpdate.java").contains(
                        "\"emission-test-AccountingPeriod-AccountingPeriod-updated\""),
                "a period is reopened by a transition OR by a plain update, and the two channels are disjoint");

        String ledgerAggregate = contentOf("gen/events/emission/LedgerTotalAggregateOnCreate.java");
        assertTrue(ledgerAggregate.contains("targets.updateDerived(target.Id, derived)"),
                "a keyed aggregate must persist through the targeted derived write with a RESOLVED target pk");
        assertFalse(ledgerAggregate.contains("targets.update(target)"),
                "a keyed aggregate must not merge the whole materialised row back (lost update)");

        // A grouping-key change MOVES a row between tuples. The tuple it moved into is recomputed off
        // the "-updated" event; the tuple it LEFT has no event of its own, so the DAO publishes the
        // PREVIOUS row on "-rekeyed" (only when a key actually moved) and a fourth copy of the handler
        // recomputes that former tuple - otherwise it keeps the moved row's contribution forever.
        String ledgerRepository = contentOf("gen/emission/data/ledger/LedgerRepository.java");
        assertTrue(
                ledgerRepository.contains("groupingPrevious = findBaseById(entity.Id)")
                        && ledgerRepository.contains("java.util.Objects.equals(groupingPrevious.Person, entity.Person)")
                        && ledgerRepository.contains("java.util.Objects.equals(groupingPrevious.Unit, entity.Unit)"),
                "an aggregate source must compare EVERY grouping key against the previous row on update");
        assertTrue(
                ledgerRepository.contains("if (groupingMoved)")
                        && ledgerRepository.contains("-rekeyed\", Json.stringify(groupingPrevious)"),
                "a moved grouping key must publish the PREVIOUS row on the -rekeyed topic");
        String ledgerRekey = contentOf("gen/events/emission/LedgerTotalAggregateOnRekey.java");
        assertTrue(ledgerRekey.contains("-Ledger-rekeyed"), "the rekey handler must bind the source's -rekeyed topic");
        assertTrue(ledgerRekey.contains("targets.updateDerived("),
                "the rekey handler must repair the former tuple through the targeted derived write");

        // The TARGETED writers (a workflow setter, a resolver, a task-form writer) move a grouping column
        // exactly as a user edit does but publish no "-updated" at all - so both sides of the move are
        // signalled here, on the topic only the aggregate / roll-up handlers subscribe to (#6819).
        assertTrue(
                ledgerRepository.contains("Object groupingPreviousPerson = entity.Person")
                        && ledgerRepository.contains("Object groupingPreviousUnit = entity.Unit")
                        && ledgerRepository.contains("groupingMoved = false")
                        && ledgerRepository.contains("!java.util.Objects.equals(groupingPreviousPerson, entity.Person)"),
                "the targeted write must compare every grouping key before and after the write: " + ledgerRepository);
        assertTrue(
                ledgerRepository.contains("java.util.List<DomainEvent> rekeyEvents = groupingMoved")
                        && ledgerRepository.contains("super.updateProperties(id, values, eventTopic, rekeyEvents)")
                        && ledgerRepository.contains("-rekeyed\", groupingPrevious)")
                        && ledgerRepository.contains("-rekeyed\", Json.stringify(entity))"),
                "a targeted write that moved a grouping key must record BOTH the previous and the written row"
                        + " with the write itself (the outbox), never as a bare publish beside it");
        assertFalse(ledgerRepository.contains("Producer.sendToTopic"),
                "a generated repository must announce every event through its writes - no bare publish may remain");

        // Fix 2: the same move on a ROLL-UP child. Its parent FK is a grouping column too, so the child's
        // DAO tracks it and a roll-up handler binds "-rekeyed" - without it the parent a child was moved
        // AWAY from kept the child's contribution forever (no create/update/delete event names it).
        String claimLineRepository = contentOf("gen/emission/data/claim/ClaimLineRepository.java");
        assertTrue(claimLineRepository.contains("java.util.Objects.equals(groupingPrevious.Claim, entity.Claim)"),
                "a roll-up child must compare its parent FK against the previous row: " + claimLineRepository);
        String claimRekey = contentOf("gen/events/emission/ClaimLineClaimRollupOnRekey.java");
        assertTrue(claimRekey.contains("-ClaimLine-rekeyed"), "the roll-up rekey handler must bind the child's -rekeyed topic");
        assertTrue(claimRekey.contains("Criteria.create().eq(\"Claim\", entity.Claim)") && claimRekey.contains("parents.updateDerived("),
                "the roll-up rekey handler must recompute the parent the PAYLOAD names, through the targeted derived write");

        // checks: kind: guard - the aggregate precondition, one assertion per outcome. The guard
        // recomputes the keyed sum from the GUARDED entity's own store (race-free, not the async
        // aggregate target), then acts. block fails the write behind its config gate; task and reject
        // both PERSIST the row and mark it instead of throwing.
        assertTrue(ledgerRepository.contains("Criteria.create().eq(\"Person\", entity.Person).eq(\"Unit\", entity.Unit)"),
                "a guard must recompute its aggregate over the incoming row's full key-tuple");
        // ...and only for a row that HAS a full key-tuple. Criteria.eq is null-safe (#7134), so a null
        // key no longer matches nothing - it matches the null group, a pool of tuple-less rows that the
        // aggregate handler ignores by contract and materialises no target row for (#7180).
        assertTrue(ledgerRepository.contains("boolean guardKeyed = entity.Person != null && entity.Unit != null;"),
                "a guard must test every grouping key for null before it recomputes: " + ledgerRepository);
        assertTrue(ledgerRepository.contains("boolean guardWithin = true;") && ledgerRepository.contains("if (guardKeyed) {"),
                "a row belonging to no key-tuple must pass the guard untouched - no throw, no marker, no forced status");
        // The refusal resolves the authored message for the request's language (#7611): its catalog key
        // and the default text.
        assertTrue(
                ledgerRepository.contains("throw org.eclipse.dirigible.sdk.db.CheckMessages.refusal(\"")
                        && ledgerRepository.contains(".checks.") && ledgerRepository.contains("\", \"Insufficient \\\"balance\\\"\");"),
                "outcome block must fail the write with the authored message: " + ledgerRepository);
        assertTrue(ledgerRepository.contains("Configurations.get(\"EMISSION_BLOCK_NEGATIVE_LEDGER\""),
                "enabledBy must wrap the guard in a config gate, so a tenant can turn it off");

        String bookingRepository = contentOf("gen/emission/data/booking/BookingRepository.java");
        assertTrue(bookingRepository.contains("entity.WithinAllowance = guardWithin"),
                "outcome task must stamp the boolean marker the process decision branches on");
        assertTrue(bookingRepository.contains("entity.Status = 3"), "outcome reject must force the authored EntityStatus seed id");
        assertFalse(bookingRepository.contains("\", \"Over the allowance\", ") || bookingRepository.contains("\", \"No allowance left\", "),
                "a non-blocking outcome must NOT fail the write - that is the whole point of task/reject");

        // A master (MANAGE_MASTER) browses on the manage list - the same page a MANAGE entity gets -
        // and its own page-pair is gone: the record sheet shows its fields, its detail collections
        // render on the form it opens (#7390).
        String campaignListPage = contentOf("gen/emission/js/components/pages/Campaign/CampaignManageListPage.js");
        String campaignListView = contentOf("gen/emission/views/Campaign/Campaign-manage-list.html");
        assertTrue(campaignListView.contains("x-data=\"CampaignManageListPage\""), "a master must browse on the manage list");
        assertFalse(exists("gen/emission/js/components/pages/Campaign/CampaignMasterPage.js"),
                "a master must not emit the retired master page component");
        assertFalse(exists("gen/emission/views/Campaign/Campaign-master.html"), "a master must not emit the retired master view");
        String emissionShell = contentOf("gen/emission/index.html");
        assertTrue(
                emissionShell.contains("x-route=\"/Campaign\" x-template.target.app=\"./views/Campaign/Campaign-manage-list.html\"")
                        && emissionShell.contains(
                                "x-route=\"/Campaign/:id\" x-template.target.app=\"./views/Campaign/Campaign-manage-list.html\"")
                        && emissionShell.contains("/Campaign/CampaignManageListPage.js"),
                "the shell must route a master's browse and deep-link routes to its manage list");
        assertTrue(campaignListView.contains("@click=\"applyFilterDraft()\"") && campaignListPage.contains("readListPage("),
                "a master's list must carry the server-side Filter menu");
        // ...which resolves an EntityStatus FK like every list: a label lookup loaded on the page and
        // a badge cell in the table (the raw-id regression class: the lookup loop skipped
        // DOCUMENT_STATUS widgets).
        assertTrue(campaignListPage.contains("'Status': { url: '"),
                "the master's list must load the EntityStatus label lookup like any dropdown relation");
        assertTrue(campaignListView.contains("statusVariant(lookupText('Status', row.Status), row.Status)"),
                "the master's table must render the EntityStatus column as a resolved badge, not a raw id");
        // ...coloured by what the seeds say each status means (#8373): POSTED is `stage: live`, CANCELLED
        // declares `variant: warning` over its `stage: cancelled`, and a status no row classifies (id 9,
        // here named DRAFT) still falls back to the guess from its name.
        assertEquals("positive|warning|outline|default",
                pageStatusVariant(campaignListPage, "CampaignManageListPage",
                        "[['POSTED', 2], ['CANCELLED', 3], ['DRAFT', 9], ['OPEN', 9]]"),
                "the list's badge must take its colour from the seed's stage/variant before guessing from the name");
        // ...and the list is the server's (#9273): a column sort goes to /search as $sort / $order, on
        // the first page, one page long - never a sort of rows the page already holds.
        String campaignLookups = "{ Status: { 1: 'Sent', 2: 'draft', 3: 'Approved' }, Channels: { 1: 'Web', 2: 'Email', 3: 'Phone' } }";
        assertEquals("$sort Status asc | $limit 10 $offset 0",
                pageListRequest(campaignListPage, "CampaignManageListPage", campaignLookups, "page.cycleSort('Status');"),
                "a column sort must ask the server for the first page in that order");
        assertEquals("$sort Status desc | $limit 10 $offset 0",
                pageListRequest(campaignListPage, "CampaignManageListPage", campaignLookups,
                        "page.sortColumn = 'Status'; page.sortDirection = 'asc'; page.cycleSort('Status');"),
                "a second click must ask for the descending order");
        String entrySortPage = contentOf("gen/emission/js/components/pages/Entry/EntryManageListPage.js");
        assertEquals("$sort Date asc | $limit 10 $offset 0",
                pageListRequest(entrySortPage, "EntryManageListPage", "{}", "page.cycleSort('Date');"),
                "a date column must be sorted by the server, which compares dates as dates");
        // ...and the search box asks the server for what each column shows (#8561): a relation column by
        // the keys whose label holds the text - Approved is key 3 - never by a key no cell shows.
        String approvedSearch = pageListRequest(campaignListPage, "CampaignManageListPage", campaignLookups,
                "page.searchTerm = 'APPR'; page.onSearchChange();");
        assertTrue(approvedSearch.contains("{\"propertyName\":\"Status\",\"operator\":\"IN\",\"value\":[3]}"),
                "the search must look for a relation column's label, case-insensitively, by its keys: " + approvedSearch);
        String keySearch = pageListRequest(campaignListPage, "CampaignManageListPage", campaignLookups,
                "page.searchTerm = '3'; page.onSearchChange();");
        assertFalse(keySearch.contains("\"propertyName\":\"Status\""), "the search must not match a key no cell shows: " + keySearch);
        // #8374: a link may carry filters in the URL - a report row opening the records it counts. The
        // list reads them once before its first load: a relation by its exact label (one key EQ, two
        // keys sharing the label IN, no key = the chip and no rows without a query), a boolean by
        // true/false; a string column and an unknown name are ignored.
        String statusRows = "[{ Id: 1, Name: 'OPEN' }, { Id: 2, Name: 'CLOSED' }, { Id: 3, Name: 'CLOSED' }]";
        assertEquals("posts [[{\"propertyName\":\"Status\",\"operator\":\"EQ\",\"value\":1}]] lists 0 | OPEN",
                pageUrlFilters(campaignListPage, "CampaignManageListPage", "#/Campaign?Status=OPEN", statusRows),
                "a label one key carries must filter EQ by that key");
        assertEquals("posts [[{\"propertyName\":\"Status\",\"operator\":\"IN\",\"value\":[2,3]}]] lists 0 | CLOSED",
                pageUrlFilters(campaignListPage, "CampaignManageListPage", "#/Campaign?Status=CLOSED", statusRows),
                "a label two keys share must filter IN by both");
        assertEquals("posts [] lists 0 no-results | GONE",
                pageUrlFilters(campaignListPage, "CampaignManageListPage", "#/Campaign?Status=GONE", statusRows),
                "a label no key carries must keep its chip and show no rows without a query");
        assertEquals("posts [[]] lists 0 | ",
                pageUrlFilters(campaignListPage, "CampaignManageListPage", "#/Campaign?Name=x&Subject=x", statusRows),
                "a string column and an unknown name must be ignored");
        String bookingListPage = contentOf("gen/emission/js/components/pages/Booking/BookingManageListPage.js");
        assertEquals("posts [[{\"propertyName\":\"WithinAllowance\",\"operator\":\"EQ\",\"value\":true}]] lists 0 | Yes",
                pageUrlFilters(bookingListPage, "BookingManageListPage", "#/Booking?WithinAllowance=true", statusRows),
                "a boolean must filter EQ by its real true/false");
        // #9080: a windowed report's row also names its window, as the date column's range - each
        // bound a whole day, either alone; anything that is no day is ignored.
        assertEquals(
                "posts [[{\"propertyName\":\"Date\",\"operator\":\"GTE\",\"value\":\"2025-10-01\"},"
                        + "{\"propertyName\":\"Date\",\"operator\":\"LT\",\"value\":\"2025-11-01\"}]] lists 0 | 2025-10-01 - 2025-10-31",
                pageUrlFilters(entrySortPage, "EntryManageListPage", "#/Entry?Date.from=2025-10-01&Date.to=2025-10-31", statusRows),
                "a date window must filter the whole days from its first to its last, and show as one chip");
        assertEquals("posts [[{\"propertyName\":\"Date\",\"operator\":\"GTE\",\"value\":\"2025-10-01\"}]] lists 0 | From 2025-10-01",
                pageUrlFilters(entrySortPage, "EntryManageListPage", "#/Entry?Date.from=2025-10-01&Date.to=soon", statusRows),
                "a bound that is no day must be ignored, the other kept");
        assertEquals("posts [[]] lists 0 | ", pageUrlFilters(entrySortPage, "EntryManageListPage", "#/Entry?Date=2025-10-01", statusRows),
                "a date column without a bound must be ignored");
        assertFalse(campaignListView.contains("detailPanel("), "the record sheet shows the master's fields only, not its collections");
        assertTrue(contentOf("gen/emission/views/Campaign/Campaign-form.html").contains("detailPanel({...d"),
                "a master's detail collections must render on the form its Preview / Edit open");

        // #6693: a record that owns detail collections is not finished at create - its children are
        // the next step of the same working session and can only be added from the record's own
        // page, so the create lands there instead of on the list. A flat record has nothing left to
        // do on its page and still returns to the list.
        String campaignFormPage = contentOf("gen/emission/js/components/pages/Campaign/CampaignFormPage.js");
        assertTrue(
                campaignFormPage.contains("App.detailsFor('Campaign').length")
                        && campaignFormPage.contains("window.PineconeRouter.navigate('/Campaign/' + encodeURIComponent(newId) + '/edit')"),
                "a create on an entity with detail children must land on the record page, got: " + campaignFormPage);
        assertTrue(campaignFormPage.contains("!this.returnToParam() && App.detailsFor"),
                "an explicit returnTo must still win - the create was launched from somewhere expecting the user back");

        // Every list surface exports/prints its rows: the manage list and the master list emit the
        // column metadata + toolbar actions wired to the shared basePage CSV/print helpers, with
        // cells resolved like the table (FK labels, formatted dates - never raw ids).
        String unitManageList = contentOf("gen/emission/js/components/pages/Settings/UnitManageListPage.js");
        assertTrue(
                unitManageList.contains("exportRowsCsv(await this.exportScopeRows(scope)")
                        && unitManageList.contains("if (scope === 'page') return this.items;")
                        && unitManageList.contains(
                                "this.readListRows(this.apiPath, filter, { sort: this.sortColumn, order: this.sortDirection })"),
                "the manage list must export the page on screen or every filtered+sorted row the server reads (#9273)");
        assertTrue(unitManageList.contains("printRows(await this.exportScopeRows(scope)"),
                "the manage list must print its filtered+sorted rows or the page on screen (#8434)");
        String unitManageView = contentOf("gen/emission/views/Settings/Unit-manage-list.html");
        // list: [unitPrice, name] (#7614) is the list's exact column set and order - the header, the
        // filter and the export columns all follow it - while the form keeps its own order.
        assertTrue(
                unitManageView.indexOf("cycleSort('UnitPrice')") >= 0
                        && unitManageView.indexOf("cycleSort('UnitPrice')") < unitManageView.indexOf("cycleSort('Name')"),
                "list: must put UnitPrice before Name in the list header");
        // #8132: the header's default text is the label derived from unitPrice, as the record sheet's
        // is - it is what an English user reads, and it used to be the raw name.
        String unitHeader = unitManageView.substring(unitManageView.indexOf("<thead"), unitManageView.indexOf("</thead>"));
        assertTrue(unitHeader.contains("', 'Unit Price')") && !unitHeader.contains("', 'UnitPrice')"),
                "the list header must default to the property's label, not its name: " + unitHeader);
        // #8294: the app-test manifest names that column by the same label, or the generic list flow
        // looks for a "UnitPrice" header the page does not render.
        assertTrue(contentOf("emission.test").matches("(?s).*\"name\": \"UnitPrice\",\\s*\"label\": \"Unit Price\".*"),
                "the manifest must carry each field's label as the list header renders it");
        assertFalse(unitManageView.contains("cycleSort('PackPrice')"), "a property list: leaves out must not be a list column");
        assertTrue(
                unitManageList.indexOf("{ name: 'UnitPrice'") >= 0
                        && unitManageList.indexOf("{ name: 'UnitPrice'") < unitManageList.indexOf("{ name: 'Name'"),
                "the filter / export columns must follow list: too");
        assertFalse(unitManageList.contains("{ name: 'PackPrice'"), "the filter / export columns must leave out what list: leaves out");
        String unitForm = contentOf("gen/emission/views/Settings/Unit-form.html");
        assertTrue(
                unitForm.indexOf("id=\"f_PackPrice\"") >= 0
                        && unitForm.indexOf("id=\"f_PackPrice\"") < unitForm.indexOf("id=\"f_UnitPrice\""),
                "list: must not reorder or trim the form");
        assertTrue(
                unitManageView.contains("defaults.export") && unitManageView.contains("printList('all')")
                        && unitManageView.contains("printList('page')") && unitManageView.contains("exportCsv('page')")
                        && unitManageView.contains("defaults.currentPage") && unitManageView.contains("x-h-menu.sub"),
                "the manage list toolbar must carry Export and Print, each with an All records / Current page choice (#8434)");
        // The per-column filters live in the Filter menu (#7491), not in a row inside the table: the
        // value is edited as a draft and applied once, so the list queries per applied filter rather
        // than per keystroke - and no filter control sits in the table's header any more.
        assertTrue(unitManageView.contains("@click=\"applyFilterDraft()\""),
                "the Filter menu must apply the edited filter through applyFilterDraft");
        // The toolbar's search box reads its page from the server once typing pauses (#9273), and a
        // relation filter's option search finds its target's rows beyond the first page (#8358); those
        // are the only debounced queries the list sends.
        assertFalse(unitManageView.replace("@input.debounce.300ms=\"onSearchChange()\"", "")
                                  .replace("@input.debounce.300ms=\"searchFilterOptions(column.name, $event.target.value)\"", "")
                                  .contains("@input.debounce"),
                "no filter control may debounce a query per keystroke from inside the table any more");
        // ...and it must never blank the table or show the empty state while a POST /search is in
        // flight - it keeps the settled rows and only settles the empty state on a query that
        // returned zero rows (issue #7461).
        assertTrue(unitManageView.contains("x-show=\"filtering\""),
                "an in-flight filter query must be signalled rather than blanking the table (#7461)");
        assertTrue(unitManageList.contains("if (this.filtering) return this.items.length ? 'default' : 'loading'"),
                "displayState must keep the settled view while a filter query is in flight, never the empty state");
        assertTrue(unitManageList.contains("if (seq !== this.filterSeq) return;"),
                "applyServerFilter must discard a stale response superseded by a newer keystroke");
        // A boolean column filters on a Yes/No choice that sends EQ with a real true/false. As a
        // string column it got a text box and LIKE '%true%', which the controller coerced to
        // Boolean.valueOf("%true%") = false - so neither "true" nor "false" ever matched (#7720).
        String channelManageList = contentOf("gen/emission/js/components/pages/Settings/ChannelManageListPage.js");
        assertTrue(channelManageList.contains("{ name: 'Active', type: 'boolean'"),
                "a boolean column must reach the Filter menu as type 'boolean', not 'string' (#7720)");
        assertTrue(channelManageList.contains("operator: 'EQ', value: raw === true || String(raw) === 'true'"),
                "a boolean filter must send EQ with a real boolean, never LIKE '%true%' (#7720)");
        String channelManageView = contentOf("gen/emission/views/Settings/Channel-manage-list.html");
        assertTrue(
                channelManageView.contains("editedFilterColumn.type === 'boolean'")
                        && channelManageView.contains("<option value=\"false\""),
                "a boolean filter must be a Yes/No choice rather than a text box (#7720)");
        assertTrue(campaignListPage.contains("exportRowsCsv(await this.exportScopeRows(scope)"),
                "the master's list must export its filtered+sorted rows as CSV");
        assertTrue(campaignListView.contains("defaults.export") && campaignListView.contains("printList('all')")
                && campaignListView.contains("printList('page')"), "the master's list must carry the Export and Print actions");

        // The detail side panel's field pairs must stack into one column until the pane is wide enough
        // (lg:) and each cell must shrink+wrap its value, so an email/phone value cannot overflow its
        // column and overlap the neighbour at narrow browser widths (issue #7462).
        for (String detailView : new String[] {unitManageView, campaignListView}) {
            assertTrue(detailView.contains("grid grid-cols-1 lg:grid-cols-2"),
                    "the detail panel must stack field pairs to one column below the lg breakpoint");
            assertFalse(detailView.contains("grid grid-cols-1 sm:grid-cols-2"),
                    "the detail panel must not keep the pre-#7462 sm: breakpoint that overlaps in a narrow pane");
            assertTrue(detailView.contains("class=\"vbox min-w-0 wrap-anywhere\""),
                    "each detail field cell must shrink and wrap its value so it never overflows the column");
        }

        // The detail side panel must be dismissible: a close control in its toolbar plus Esc, both
        // wired to closeDetails() which clears the selection and returns to the full-width list (#7463).
        assertTrue(unitManageList.contains("closeDetails()"), "the manage list page must define closeDetails()");
        for (String detailView : new String[] {unitManageView, campaignListView}) {
            assertTrue(detailView.contains("@click=\"closeDetails()\""), "the detail panel must carry a control wired to closeDetails()");
            assertTrue(detailView.contains("@keydown.escape.window"), "Esc must dismiss the detail panel");
        }
        // The manage list's record opens in a sheet OVER the list, so its dismissal is named after
        // where it returns you (#7491).
        assertTrue(unitManageView.contains("defaults.backToList"),
                "the record sheet's dismissal must use the translated Back to list label");

        // personal: the ADDITIONAL scoped controller exists, resolves the current user through the
        // identity entity's repository, and scrubs the sensitive field from responses.
        String claimMy = contentOf("gen/emission/api/claim/ClaimMyController.java");
        assertTrue(claimMy.contains("findByIdentity(\"Email\", username)"),
                "personal must emit the identity match against the logged-in username");
        assertTrue(claimMy.contains("entity.Rate = null"), "sensitive must emit the response scrub in the personal controller");
        assertTrue(claimMy.contains("entity.Person = me"), "personal must force the owner FK server-side on create");
        // act-as (delegated entry): the identity resolution reads the EFFECTIVE user, so an armed
        // acting identity redirects the personal surface while audit stamping stays on getName().
        assertTrue(claimMy.contains("User.getEffectiveName()"),
                "the personal identity resolution must read the effective (act-as aware) user");
        // Auto-sensitive derivation (U5 class): totalCost is NOT authored sensitive, but it sums the
        // sensitive ClaimLine.cost into the personal-rooted Claim - the parser must propagate the
        // flag so the total is scrubbed from the personal wire exactly like the leaf value.
        assertTrue(claimMy.contains("entity.TotalCost = null"),
                "a rollup target summing a sensitive child field into a personal-rooted entity must be auto-scrubbed");
        // Same class one entity further out: the keyed aggregate materialises the sum of the sensitive
        // Ledger.amount into LedgerTotal.total, which is personal-rooted too. The aggregates: keyword
        // arrived after the rollup propagation and was not covered by it.
        String ledgerTotalMy = contentOf("gen/emission/api/ledgertotal/LedgerTotalMyController.java");
        assertTrue(ledgerTotalMy.contains("entity.Total = null"),
                "an aggregates: target summing a sensitive source field into a personal-rooted entity must be auto-scrubbed");
        // visibleTo: the role allow-list reaches the runtime as the model's per-property read AND
        // write roles, and every generated surface enforces it - the whole point of the keyword is
        // that hiding the control alone would be cosmetic. Asserted on the artefacts because the
        // ITs run as a user local basic auth answers isInRole(true) for, so the redaction cannot be
        // provoked over HTTP here; the branch itself is covered by RoleScopedFieldControllerTemplateIT.
        assertTrue(contentOf("emission.model").contains("\"roleRead\": \"Payroll\""),
                "visibleTo must reach the .model as the property's read role, which every template reads");
        String claimController = contentOf("gen/emission/api/claim/ClaimController.java");
        assertTrue(claimController.contains("if (!isInAnyRole(\"Payroll\")) {") && claimController.contains("entity.Bonus = null;"),
                "visibleTo must emit the response redaction in the power controller, got: " + claimController);
        assertTrue(claimController.contains("@Get(\"/restricted\")"),
                "visibleTo must emit the field-visibility pre-check the generated pages ask");
        assertTrue(claimController.contains("entries.removeIf(entry -> hidden.contains("),
                "a role-scoped field must be dropped from the change trail too - it carries the same values");
        assertTrue(claimMy.contains("entity.Bonus = existing.Bonus;"),
                "the personal surface must keep the stored value of a field its caller may not write");
        String claimForm = contentOf("gen/emission/views/Claim/Claim-form.html");
        assertTrue(claimForm.contains("canSee('Bonus')"),
                "the generated form must gate the role-scoped input on the caller's own visibility answer");
        String claimFormPage = contentOf("gen/emission/js/components/pages/Claim/ClaimFormPage.js");
        assertTrue(claimFormPage.contains("loadRestrictedFields()"), "the generated page must ask which fields it may render");
        // The personal surface hides it too, from the columns its list builds in JS.
        String claimMyList = contentOf("gen/emission/js/components/pages/my/ClaimMyListPage.js");
        assertTrue(claimMyList.contains("this.columns.filter(c => this.canSee(c.name))"),
                "the personal list must drop the columns its own controller withholds");
        assertFalse(contentOf("gen/emission/views/Person/Person-form.html").contains("canSee("),
                "an entity with no role-scoped field must carry no visibility gate at all");
        // The read-only Details card (#7522): a role-scoped read-only field is gated like its input
        // would be, with the row hidden on the shared fieldDisplay() output. The personal form prints
        // every value through fieldDisplay(); the record page (#7491) prints through its own preview
        // helpers - a checkbox as its translated state, an audit timestamp in the instance format.
        String claimMyFormView = contentOf("gen/emission/views/my/Claim-form.html");
        for (String form : List.of(claimForm, claimMyFormView)) {
            assertTrue(form.contains("x-show=\"canSee('ReviewedOn') && fieldDisplay(form.ReviewedOn, 'DATE', '', null) !== ''\""),
                    "a role-scoped read-only field must be gated on canSee and its formatted value: " + form);
            assertFalse(form.contains("x-text=\"form."), "a read-only card must not print a raw form value: " + form);
        }
        assertTrue(
                claimMyFormView.contains("x-text=\"fieldDisplay(record.Approved, 'CHECKBOX', '', [{ value: true, text: T('")
                        && claimMyFormView.contains(".defaults.yes', 'Yes') }, { value: false, text: T('"),
                "a read-only checkbox must render its translated state, not the literal true/false: " + claimMyFormView);
        assertTrue(claimForm.contains("x-text=\"fieldText(loadedRecord?.Approved, 'CHECKBOX', '', [{ value: true, text: T('"),
                "a read-only checkbox on the record page must render its translated state, not the literal true/false: " + claimForm);
        // #8367: both print the record as the server answered it, not the input buffer.
        assertTrue(claimForm.contains("x-text=\"fieldText(loadedRecord?.CreatedAt, 'DATETIME-LOCAL', '', null)\""),
                "an audit timestamp must render through the instance format, not as a raw ISO string: " + claimForm);

        String lineMy = contentOf("gen/emission/api/claim/ClaimLineMyController.java");
        assertTrue(lineMy.contains("requireMyParent"),
                "a composition child must inherit the personal scope as an ancestor-ownership guard");
        assertTrue(lineMy.contains("entity.Cost = null"),
                "a sensitive field on a scope-inheriting child must be scrubbed from its personal controller");

        // personalReadOnly: the scoped controller still serves reads but its write methods 403 -
        // no repository.save on the personal surface (the power controller keeps writing).
        String balanceMy = contentOf("gen/emission/api/balance/BalanceMyController.java");
        assertTrue(balanceMy.contains("read-only on your personal surface"),
                "personalReadOnly must emit the write refusal on the personal write methods");
        assertTrue(balanceMy.contains("HttpStatus.FORBIDDEN"), "personalReadOnly write methods must refuse with 403 FORBIDDEN");
        assertTrue(!balanceMy.contains("repository.save(entity)"),
                "personalReadOnly must NOT emit a persisting create/update on the personal controller");
        String balanceMyView = contentOf("gen/emission/views/my/Balance-list.html");
        assertTrue(!balanceMyView.contains("newEntity()"), "personalReadOnly my list must not render the New button");
        assertTrue(balanceMyView.contains("messages.noDataYet") && !balanceMyView.contains("messages.getStarted"),
                "personalReadOnly my list's empty state must not invite the user to create a record");
        // ... and no write affordance survives on the my FORM either. The child panel's Add was the
        // last one left: the child controller refuses every use of it (403), so it was an affordance
        // that always failed on exactly the surface whose point is read-without-author.
        String balanceMyForm = contentOf("gen/emission/views/my/Balance-form.html");
        // The positive anchor first: the READ half must still be there, or the assertions below would
        // pass on an empty/missing file instead of on a rendered see-only form.
        assertTrue(balanceMyForm.contains("x-for=\"child in children\"") && balanceMyForm.contains("goBack()"),
                "personalReadOnly my form must still render the child panel and the Back button");
        assertTrue(!balanceMyForm.contains("addChild(child)"), "personalReadOnly my form must not render the child Add button");
        assertTrue(!balanceMyForm.contains("save()") && !balanceMyForm.contains("deleteOpen = true"),
                "personalReadOnly my form must not render Save or Delete");
        // The guard is conditional, not blanket: a WRITABLE personal form keeps its child Add.
        String claimMyForm = contentOf("gen/emission/views/my/Claim-form.html");
        assertTrue(claimMyForm.contains("addChild(child)"), "a writable personal form must still render the child Add button");
        // Same flag, DOCUMENT shape: items add/delete, the item dialog's Save and the Save/Delete
        // footer all go; Back stays. The read surface (the items table itself) is untouched.
        String payslipMyDoc = contentOf("gen/emission/views/my/Payslip-document.html");
        assertTrue(!payslipMyDoc.contains("openItem(null)") && !payslipMyDoc.contains("deleteItem(row)"),
                "personalReadOnly my document must not render the item Add or the per-row Delete");
        assertTrue(!payslipMyDoc.contains("saveItem()"), "personalReadOnly my document must not render the item dialog's Save");
        assertTrue(!payslipMyDoc.contains("saveAndPreview()") && !payslipMyDoc.contains("deleteOpen = true"),
                "personalReadOnly my document must not render the Save or Delete footer buttons");
        // The line opens through the page's itemRowClicked, which skips the row's own controls (#8259).
        assertTrue(payslipMyDoc.contains("itemRowClicked($event, row)"),
                "personalReadOnly my document must still open an item for reading");
        // Positive control on the document shape too - the writable personal chat keeps its composer.
        String ticketMyDoc = contentOf("gen/emission/views/my/Ticket-document.html");
        assertTrue(ticketMyDoc.contains("sendMessage(chatDraft)"), "a writable personal document must still render the chat composer");

        // #7340: the see-only flag on the CHILD's own composition edge. The master's personal surface
        // stays writable (Save/Delete on the header) while the items panel and the note panel offer no
        // Add - the pairing the master-level flag cannot express, and the window the abuse lived in: a
        // DRAFT header is mutable by definition, so nothing else closed the child's write.
        String lineMyController = contentOf("gen/emission/api/timesheet/TimesheetLineMyController.java");
        assertTrue(lineMyController.contains("read-only on your personal surface") && lineMyController.contains("HttpStatus.FORBIDDEN"),
                "a child whose composition edge declares personalReadOnly must refuse its personal writes with 403");
        assertTrue(!lineMyController.contains("repository.save(entity)"),
                "a see-only child must NOT emit a persisting create/update on its personal controller");
        String timesheetMyDoc = contentOf("gen/emission/views/my/Timesheet-document.html");
        assertTrue(timesheetMyDoc.contains("saveAndPreview()") && timesheetMyDoc.contains("deleteOpen = true"),
                "the master's own personal surface stays writable - the header keeps Save and Delete");
        assertTrue(
                !timesheetMyDoc.contains("openItem(null)") && !timesheetMyDoc.contains("deleteItem(row)")
                        && !timesheetMyDoc.contains("saveItem()"),
                "a see-only items child must strip the items Add, the per-row Delete and the item dialog's Save");
        assertTrue(timesheetMyDoc.contains("itemRowClicked($event, row)"), "a see-only items child must still open a line for reading");
        // The non-item panel is built at runtime, so the refusal travels as the panel's own flag.
        String timesheetMyDocPage = contentOf("gen/emission/js/components/pages/my/TimesheetMyDocumentPage.js");
        assertTrue(timesheetMyDocPage.contains("readOnly: true"), "the panel of a see-only child must carry the refusal");
        String claimMyFormPage = contentOf("gen/emission/js/components/pages/my/ClaimMyFormPage.js");
        assertTrue(claimMyFormPage.contains("readOnly: false"), "a writable child's panel must keep offering its Add");

        // #7358: what a Duplicate does NOT copy. Without the object form every ordinary user field
        // rides along, so "same document as last month" opens dated last month - and a
        // calculatedActionOnCreate cannot repair it, since it fills an empty value and respects a
        // present one.
        String reorderDoc = contentOf("gen/emission/js/components/pages/Reorder/ReorderDocumentPage.js");
        assertTrue(reorderDoc.contains("delete header['Note'];"), "a duplicable reset must be dropped from the cloned header");
        assertTrue(reorderDoc.contains("header['OrderedOn'] = App.utils.todayAs('date');"),
                "now on a date field must be written as today in that field's shape");
        assertTrue(reorderDoc.contains("header['Period'] = App.utils.todayAs('month');"),
                "now on a month field must be the YYYY-MM shape, not a full date");
        // #7396: the same rule one shape further - a timestamp property binds a java.time.Instant, so
        // the copy carries the full ISO instant, not the local YYYY-MM-DD a `date` shape produces.
        assertTrue(reorderDoc.contains("header['RecordedAt'] = App.utils.todayAs('timestamp');"),
                "now on a timestamp field must be written in the timestamp shape, not narrowed to a date");
        assertTrue(reorderDoc.contains("header['Comment'] = \"Copy\";"), "a literal default must reach the page quoted");
        // The shape has ONE implementation, in the shared runtime, read by the duplicate and by the
        // create prefill of every generated page (#7603).
        assertFalse(reorderDoc.contains("todayAs(shape) {"), "the page must not carry its own copy of todayAs");
        String shellApp = classpathResource("/META-INF/dirigible/application-core/shell/js/app.js");
        assertTrue(shellApp.contains("todayAs(shape) {") && shellApp.contains("if (shape === 'timestamp') return now.toISOString();"),
                "todayAs must render a timestamp as the ISO instant the backend binds for a java.time.Instant");
        assertTrue(shellApp.contains("now.getFullYear() + '-' + pad(now.getMonth() + 1)"),
                "todayAs must build from the LOCAL calendar fields - toISOString is UTC, so a copy made in the evening"
                        + " east of Greenwich would be dated yesterday");

        // #7603: `defaultValue: now` - a NEW document opens dated today, in each field's own input shape,
        // before the query-param prefill (so a preset still wins)...
        assertTrue(reorderDoc.contains(
                "if ('OrderedOn' in this.form && !touched.has('OrderedOn')) this.form.OrderedOn = this.toDateInput(App.utils.todayAs('date'), 'DATE');")
                && reorderDoc.contains("this.form.Period = this.toDateInput(App.utils.todayAs('month'), 'MONTH');")
                && reorderDoc.contains("this.form.RecordedAt = this.toDateInput(App.utils.todayAs('timestamp'), 'DATETIME-LOCAL');"),
                "a defaultValue: now field must be prefilled when a new document opens, got: " + reorderDoc);
        assertTrue(
                reorderDoc.indexOf("this.form.OrderedOn = this.toDateInput(App.utils.todayAs(") < reorderDoc.indexOf(
                        "const v = this.queryParam(key);", reorderDoc.indexOf("this.form.OrderedOn = this.toDateInput(App.utils.todayAs(")),
                "a query-param prefill must still win over the default");
        assertTrue(contentOf("gen/emission/js/components/pages/Payment/PaymentFormPage.js").contains(
                "if ('Date' in this.form && !touched.has('Date')) this.form.Date = this.toDateInput(App.utils.todayAs('date'), 'DATE');"),
                "...and so must the plain form");
        // ...a new LINE carries the shape, so its dialog computes today when it opens...
        String reorderItemDetail = contentOf("gen/emission/js/components/pages/Reorder/ReorderItem.detail.js");
        assertTrue(reorderItemDetail.contains("defNow: 'date'") && !reorderItemDetail.contains("def: 'now'"),
                "a line's defaultValue: now must be seeded as a shape, never as the string 'now', got: " + reorderItemDetail);
        assertTrue(reorderDoc.contains("col.defNow ? this.toDateInput(App.utils.todayAs(col.defNow), col.widget) : col.def"),
                "the line dialog must compute a now seed when it opens");
        // ...the server fills it on a create that omits it, in the column's Java type...
        String reorderRepository = contentOf("gen/emission/data/reorder/ReorderRepository.java");
        assertTrue(
                reorderRepository.contains("entity.OrderedOn = java.time.LocalDate.now();")
                        && reorderRepository.contains("entity.Period = java.time.YearMonth.now().toString();")
                        && reorderRepository.contains("entity.RecordedAt = java.time.Instant.now();"),
                "the repository must fill a defaultValue: now on create, got: " + reorderRepository);
        // ...and the column gets no DEFAULT: `now` is not SQL.
        String reorderSchema = contentOf("gen/emission/schema/" + PROJECT + ".schema");
        assertFalse(reorderSchema.contains("\"defaultValue\": \"now\""), "now must never reach the DDL as a column DEFAULT");

        // #7718: every other authored default opens the create page holding the value the server fills
        // (assertNowDefaultRuntime proves those are the same values) - in the shape its input binds: a
        // real boolean, a real number, text, and a relation's `init:` as the option's string data-value...
        assertTrue(
                reorderDoc.contains("if ('Channel' in this.form && !touched.has('Channel')) this.form.Channel = 'web';")
                        && reorderDoc.contains("if ('Rush' in this.form && !touched.has('Rush')) this.form.Rush = true;")
                        && reorderDoc.contains("if ('Copies' in this.form && !touched.has('Copies')) this.form.Copies = 2;")
                        && reorderDoc.contains("if ('Unit' in this.form && !touched.has('Unit')) this.form.Unit = '1';"),
                "a declared default must be prefilled when a new document opens, got: " + reorderDoc);
        assertTrue(reorderDoc.indexOf("this.form.Unit = '1';") < reorderDoc.indexOf("const v = this.queryParam(key);",
                reorderDoc.indexOf("this.form.Unit = '1';")), "a query-param prefill must still win over a declared default");
        // #8315: the create form is editable while its options load, so a value typed or picked in that
        // window is the user's - the defaults and the URL prefill fill only the fields still blank.
        assertEquals("2026-10-28|1|web|true|2|2026-10-28", pageCreateDuringLoad(reorderDoc, "ReorderDocumentPage", "{}", "{}"),
                "an untouched create form must still open holding its defaults");
        assertEquals("2026-09-06|7|web|true|2|2026-10-28",
                pageCreateDuringLoad(reorderDoc, "ReorderDocumentPage", "{ OrderedOn: '2026-09-06', Unit: '7' }", "{}"),
                "a date typed and a relation picked while the options loaded must survive the defaults");
        assertEquals("2026-09-06|9|mail|true|2|2026-10-28",
                pageCreateDuringLoad(reorderDoc, "ReorderDocumentPage", "{ OrderedOn: '2026-09-06' }",
                        "{ OrderedOn: '2026-01-01', Unit: '9', Channel: 'mail' }"),
                "the URL prefill must fill the untouched fields and leave the typed one alone");
        // #8340: a date or date-time picker binds the form through its popup and takes the text typed into
        // its input only on that input's change, so a date typed but not yet committed is on screen and not
        // in the form - the default and the URL prefill must leave that picker alone as well.
        assertEquals("|1|web|true|2|",
                pageCreateDuringLoad(reorderDoc, "ReorderDocumentPage", "{}", "{ OrderedOn: '2026-01-01' }",
                        "{ f_OrderedOn: '2026-09-06', f_RecordedAt: '2026-09-06 09:30' }"),
                "a date typed into a picker but not committed must not be replaced by the default or the URL prefill");
        assertEquals("2026-10-28|1|web|true|2|2026-10-28",
                pageCreateDuringLoad(reorderDoc, "ReorderDocumentPage", "{}", "{}", "{ f_OrderedOn: '  ', f_Unit: '7' }"),
                "a blank picker input, or text in an input that is no picker, is not a typed date");
        assertTrue(
                contentOf("gen/emission/js/components/pages/Payment/PaymentFormPage.js").contains(
                        "if (String((document.getElementById('f_Date') || {}).value || '').trim() !== '') touched.add('Date');"),
                "...and the plain form's date picker counts as touched the same way");
        // #8344: an opened record requests all of its independent option lists at once and the record
        // itself alongside them - not one list per round trip with the record queued behind the last.
        // Every list stays pending here, so a page still loading them in series has asked for one.
        assertEquals("2 lists, record requested",
                pageEditRequests(contentOf("gen/emission/js/components/pages/Bill/BillDocumentPage.js"), "BillDocumentPage", "Bill"),
                "the document page must request its option lists and its header together");
        assertEquals("2 lists, record requested",
                pageEditRequests(contentOf("gen/emission/js/components/pages/Claim/ClaimFormPage.js"), "ClaimFormPage", "Claim"),
                "the form page must request its option lists and its record together");
        // The personal and partner forms have no picker for their owner FK, so one list each: still
        // pending, and the record must be requested anyway.
        assertEquals("1 lists, record requested",
                pageEditRequests(contentOf("gen/emission/js/components/pages/my/ClaimMyFormPage.js"), "ClaimMyFormPage", "my/Claim"),
                "the personal form must request its option lists and its record together");
        assertEquals("1 lists, record requested",
                pageEditRequests(contentOf("gen/emission/js/components/pages/partner/PartnerTicketPartnerFormPage.js"),
                        "PartnerTicketPartnerFormPage", "partner/PartnerTicket"),
                "the partner form must request its option lists and its record together");
        // ...in the create branch only: the form literal stays blank, since loadRecord copies just the
        // keys a record carries and a literal default would surface on an edit of a row holding none...
        assertTrue(reorderDoc.contains("Rush: false,") && reorderDoc.contains("Unit: '',"),
                "the form literal must stay blank, the default is seeded on create only, got: " + reorderDoc);
        // ...on the plain form, the personal one and the partner one alike...
        String claimFormDefaults = contentOf("gen/emission/js/components/pages/Claim/ClaimFormPage.js");
        String claimMyFormDefaults = contentOf("gen/emission/js/components/pages/my/ClaimMyFormPage.js");
        String partnerFormDefaults = contentOf("gen/emission/js/components/pages/partner/PartnerTicketPartnerFormPage.js");
        assertTrue(claimFormDefaults.contains("if ('Billable' in this.form && !touched.has('Billable')) this.form.Billable = true;"),
                "a true default must open checked on the create form, got: " + claimFormDefaults);
        assertTrue(claimMyFormDefaults.contains("if ('Billable' in this.form) this.form.Billable = true;"),
                "...and on the personal create form, got: " + claimMyFormDefaults);
        assertTrue(partnerFormDefaults.contains("if ('Priority' in this.form) this.form.Priority = 3;"),
                "...and on the partner create form, got: " + partnerFormDefaults);
        // ...while the document status is the lifecycle's to stamp: its `init:` may name a status.
        String entryFormDefaults = contentOf("gen/emission/js/components/pages/Entry/EntryFormPage.js");
        assertFalse(entryFormDefaults.contains("this.form.Status = "), "the status must not be seeded on the create form");

        // assignee: personal - the BPMN assigns the task to the start-time-resolved owner and the
        // trigger listener seeds that variable from the identity mapping.
        String bpmn = contentOf("ClaimConfirm.bpmn");
        assertTrue(bpmn.contains("flowable:assignee=\"${__personalUser}\""),
                "assignee: personal must emit a per-user flowable:assignee, not a candidate group");
        String claimTrigger = contentOf("gen/events/emission/ClaimConfirmTrigger.java");
        assertTrue(claimTrigger.contains("variables.put(\"__personalUser\""),
                "the trigger listener must seed the __personalUser variable from the identity mapping");
        // #7077: what a task of this process is ABOUT, for the row that lists it away from this
        // application. The property NAMES travel - the label the record carries, its first major
        // to-one, its leading list column - and the reader resolves their values live, so the line
        // cannot state the total of a document whose lines are added after the process started. The
        // role-restricted fields (`sensitive: rate`, `visibleTo: bonus`) are never among them.
        assertTrue(claimTrigger.contains("variables.put(\"__subjectFields\", \"Name:text,Person:relation,Note:text\")"),
                "the trigger listener must seed the properties a task row identifies its record by");
        // The assignee expression is evaluated when the task is created, INSIDE Process.start, so the
        // variable has to ride the start payload - a setVariable afterwards is too late (and, for a
        // process without a wait state, runs against an instance that already finished).
        assertTrue(claimTrigger.contains("Json.stringify(variables))") && !claimTrigger.contains("Process.setVariable("),
                "every process variable must ride the start payload, not a post-start setVariable");
        // The write-back is the only post-start step, and an instance nothing points at is cancelled
        // rather than left running untracked (#6815).
        assertTrue(
                claimTrigger.contains("repository.updateProperties(entity.Id, stamped)")
                        && claimTrigger.contains("Process.cancel(processId,"),
                "the write-back must be the targeted write, with the instance cancelled when it does not land");
        // ...and the guard it writes is PER PROCESS (#6862): a record can be the subject of several
        // flows, so "has a process run for this record" is the wrong question - a create-triggered flow
        // that stamped the record silently skipped every follow-up flow bound to its transition.
        assertTrue(claimTrigger.contains("ProcessStamps.idFor(entity.ProcessIds, \"ClaimConfirm\")"),
                "the at-most-once guard must ask about THIS process, not about any stamped ProcessId");
        assertTrue(claimTrigger.contains("stamped.put(\"ProcessIds\", ProcessStamps.with(")
                && claimTrigger.contains("\"ClaimConfirm\", processId))") && claimTrigger.contains("stamped.put(\"ProcessId\", processId)"),
                "the per-process stamp must be written back with ProcessId - it is what the guard reads");

        // wait + boundary timers (BPM events wave 1): the catch event, the two boundary timers and
        // the loader/correlating glue must all be present - a missing piece degrades silently into a
        // process that parks forever or never times out.
        String rfqBpmn = contentOf("RfqFlow.bpmn");
        assertTrue(rfqBpmn.contains("<intermediateCatchEvent id=\"awaitReply\"") && rfqBpmn.contains("messageRef=\"RfqFlowAwaitReply\""),
                "the wait step must emit a message intermediate catch event");
        assertTrue(rfqBpmn.contains("<boundaryEvent id=\"reviewTimeout\" attachedToRef=\"review\" cancelActivity=\"false\">")
                && rfqBpmn.contains("<timeDuration>PT2S</timeDuration>"), "timeout must emit a non-cancelling boundary timer");
        assertTrue(
                rfqBpmn.contains("<boundaryEvent id=\"reviewExpire\" attachedToRef=\"review\" cancelActivity=\"true\">")
                        && rfqBpmn.contains("<timeDate>${__reviewExpireDate}</timeDate>"),
                "expire must emit a cancelling boundary timer armed from the loader variable");
        String waitHandler = contentOf("gen/events/emission/RfqFlowAwaitReplyWait.java");
        // On THIS process's instance, read from the record's per-process stamps - not on its single
        // ProcessId, which holds whichever flow started last and would resume a stranger's wait once a
        // record carries more than one (#6862). The ProcessId fallback covers pre-stamp records.
        assertTrue(
                waitHandler.contains("ProcessStamps.idFor(carrier.ProcessIds, \"RfqFlow\")")
                        && waitHandler.contains("instance = carrier.ProcessId;")
                        && waitHandler.contains("Process.deliverMessageEvent(instance, \"RfqFlowAwaitReply\")"),
                "the wait listener must deliver the message to its own process's stamped instance");
        assertTrue(waitHandler.contains("new RfqRepository().findById(entity.Rfq)"),
                "the wait listener must resolve the parked record through the via back-reference");
        // ...and a delivery that does NOT happen is never silent (#7230). Only the ended-instance case -
        // the platform's IllegalArgumentException - is the expected no-op (an instance that has not
        // reached the wait yet keeps the event, #8106); anything else leaves the instance waiting on a
        // step nobody will resume, and is logged with its throwable.
        assertTrue(
                waitHandler.contains("catch (IllegalArgumentException ended)") && waitHandler.contains("LOG.debug(")
                        && waitHandler.contains("ended);"),
                "the ended-instance miss must be caught by its own type and logged with the throwable");
        assertTrue(waitHandler.contains("catch (RuntimeException failed)") && waitHandler.contains("LOG.warn(\"Could not resume")
                && waitHandler.contains("failed);"), "any other correlation failure must be logged with the throwable");
        assertFalse(waitHandler.contains("catch (RuntimeException notParked)"),
                "the empty catch that treated every failure as not-parked must be gone");
        String timerLoader = contentOf("gen/events/emission/LoadRfqFlowReviewExpire.java");
        assertTrue(timerLoader.contains("execution.setVariable(\"__reviewExpireDate\", due)"),
                "the expire date loader must publish the variable the boundary timer arms from");

        // The glue event axis (#6537), step half: the emitter delegate is wired INTO the flow (before
        // the observed task, after the observed service task, carrying its routing), it publishes the
        // trigger record on the step topic, and the consumers bind to that exact topic. A wrong topic
        // on either side is the silent failure mode - the app runs and nobody is ever notified.
        assertTrue(
                rfqBpmn.contains("<serviceTask id=\"rfqFlowReviewReached\"")
                        && rfqBpmn.contains("<sequenceFlow id=\"flow_rfqFlowReviewReached_review\""),
                "onStepReached must insert its emitter right before the observed task");
        assertTrue(
                rfqBpmn.contains("<serviceTask id=\"rfqFlowMarkRepliedCompleted\"")
                        && rfqBpmn.contains("<sequenceFlow id=\"flow_markReplied_rfqFlowMarkRepliedCompleted\""),
                "onStepCompleted must insert its emitter right after the observed step");
        String reachedEmitter = contentOf("gen/events/emission/RfqFlowReviewReached.java");
        assertTrue(reachedEmitter.contains("execution.getVariable(\"Id\")") && reachedEmitter.contains("new RfqRepository()"),
                "the emitter must load the trigger record by the id in the process context");
        assertTrue(reachedEmitter.contains("-step-RfqFlow-review-reached") && reachedEmitter.contains("Process.executeAfterCommit"),
                "the emitter must publish the step topic after the chain commits");
        String stepNotification = contentOf("gen/events/emission/RfqReviewPendingNotification.java");
        assertTrue(
                stepNotification.contains("htmlPart.put(\"contentType\", \"text/html\");")
                        && stepNotification.contains("org.eclipse.dirigible.sdk.mail.MailTexts.html(language, ")
                        && stepNotification.contains("\"<p>RFQ <b>{title}</b> awaits a reviewer.</p>\", \"title\", entity.Title"),
                "a notification's html alternative must be emitted as an escaped text/html part (#7488): " + stepNotification);
        assertTrue(stepNotification.contains("-step-RfqFlow-review-reached"),
                "a step-bound notification must bind to the topic its emitter publishes to");
        // #7369: a record with no recipient must stamp `skipped`, not leave the outcome empty (which
        // reads as "never processed"). This is the Notification template - the one the issue names -
        // and the whole point is that the field is filled on the no-recipient path, not only on
        // sent/failed. Compiled at publish like the rest of this class.
        assertTrue(stepNotification.contains("stampNotifySkipped(entity.Id)"),
                "a notify with no recipient must stamp `skipped` on the record, got: " + stepNotification);
        String stepIntegration = contentOf("gen/events/emission/PushRfqRepliedIntegration.java");
        assertTrue(stepIntegration.contains("-step-RfqFlow-markReplied-completed"),
                "a step-bound integration must bind to the topic its emitter publishes to");

        // The glue event axis, inbound half: the same ingest, three arrivals.
        String consumer = contentOf("gen/events/emission/SignalQueueConsumer.java");
        assertTrue(consumer.contains("return \"emission-signals\";") && consumer.contains("ListenerKind.QUEUE"),
                "a queue source must emit a MessageHandler bound to that queue");
        assertTrue(consumer.contains("Json.parse(message, SignalEntity.class)") && consumer.contains("new SignalRepository().save(entity)"),
                "a message ingest must save the record through the repository, like the webhook does");
        String fileImport = contentOf("gen/events/emission/SignalDropFileImport.java");
        assertTrue(fileImport.contains("return \"0/2 * * * * ?\";") && fileImport.contains("Paths.get(\"target/inbox-emission\")"),
                "a folder source must emit a JobHandler polling that folder on the declared cron");
        assertTrue(fileImport.contains("SignalEntity[].class") && fileImport.contains("Files.move"),
                "a file ingest must accept a batch and move every read file out of the drop folder");

        // Mapping on arrival (#6769): the gate, the projection and the business-key lookup. The three
        // arrivals above must be untouched by it - that is what "omitting the keys changes nothing"
        // means, and only asserting the absence proves it.
        assertFalse(consumer.contains("envelope"), "an arrival declaring no accept/map keeps reading the payload AS the record");
        String mapped = contentOf("gen/events/emission/SignalEnvelopeConsumer.java");
        assertTrue(mapped.contains("java.util.Map<?, ?> envelope = Json.parse(message, java.util.Map.class)"),
                "a mapped arrival reads the payload as an envelope");
        assertTrue(
                mapped.contains("\"signal.raised\".equals(envelope.get(\"type\"))")
                        && mapped.contains("((Number) envelope.get(\"version\")).doubleValue() == 1")
                        && mapped.contains("acknowledged and ignored"),
                "the accept gate must compare both declared keys and IGNORE a message it does not match, never fail it");
        assertTrue(mapped.contains("entity.Note = String.valueOf(raw)") && mapped.contains("envelope.get(\"message\")"),
                "a mapped field is filled from the envelope key the map names, not from its own name");
        assertTrue(
                mapped.contains(".eq(\"Email\", String.valueOf(lookupRaisedByKey))")
                        && mapped.contains("entity.RaisedBy = lookupRaisedByMatches.get(0).Id"),
                "the lookup resolves the target's unique field and stores its primary key");
        assertTrue(mapped.contains("no unique Person matches") && mapped.contains("NOT ingested"),
                "an unresolvable lookup rejects the arrival rather than storing a null relation");
        // Arrival collections (#7593) change nothing for an arrival that declares none: the record is
        // still saved alone, outside any unit of work of the handler's own.
        assertFalse(mapped.contains("UnitOfWork") || mapped.contains("collection"),
                "an arrival without collections must keep saving the record alone, exactly as before");

        // The glue event axis, outbound half (#6767): the publisher subscribes to the record's own
        // event topic, guards, builds the DECLARED envelope and sends it on the named channel. A
        // publisher that forwarded the row instead would put a different contract on the wire.
        String publisher = contentOf("gen/events/emission/PublishSignalPublisher.java");
        assertTrue(publisher.contains("return \"emission-test-Signal-Signal\";") && publisher.contains("ListenerKind.TOPIC"),
                "a departure must subscribe to the topic the entity's repository publishes its create on");
        assertTrue(
                publisher.contains(
                        "!java.util.Objects.equals(entity.Note, \"internal\") && !java.util.Objects.equals(entity.Note, \"secret\")"),
                "the event axis carries a when guard, and a departure must honour EVERY term of its list form (#7289)");
        assertTrue(
                publisher.contains("payload.put(\"type\", \"signal.raised\")")
                        && publisher.contains("payload.put(\"messageId\", java.util.UUID.randomUUID().toString())")
                        && publisher.contains("payload.put(\"note\", entity.Note)"),
                "the declared envelope must be built key by key, in the authored order");
        assertTrue(publisher.contains("Producer.sendToQueue(\"emission-signals-out\", body)"),
                "the departure must send on exactly the channel the intent names");
        assertFalse(publisher.contains("throw new"),
                "a failed departure is logged, never fatal - the write it reacts to is already committed");

        // abortOn (wave 2): the interrupting event subprocess + the correlating listener.
        String approvalBpmn = contentOf("ApprovalFlow.bpmn");
        assertTrue(
                approvalBpmn.contains("<subProcess id=\"ApprovalFlowAbortHandler\"") && approvalBpmn.contains("triggeredByEvent=\"true\"")
                        && approvalBpmn.contains("isInterrupting=\"true\"") && approvalBpmn.contains("<terminateEventDefinition>"),
                "abortOn must emit an interrupting, terminating event subprocess");
        String abortHandler = contentOf("gen/events/emission/ApprovalFlowAbort.java");
        assertTrue(
                abortHandler.contains("-transitioned") && abortHandler.contains("entity.Status == 3")
                        && abortHandler.contains("ProcessStamps.idFor(entity.ProcessIds, \"ApprovalFlow\")")
                        && abortHandler.contains("Process.correlateMessageEvent(instance, \"ApprovalFlowAbort\""),
                "the abort listener must match the status on -transitioned and abort ITS OWN instance, not whichever flow stamped last");
        // ...and an abort that does NOT happen is never silent (#7230), on the same recipe: the
        // not-in-scope miss by its own type at debug, every other failure at warn with its throwable -
        // an instance that should have been cancelled otherwise keeps running with nothing in the log.
        assertTrue(
                abortHandler.contains("catch (IllegalArgumentException notAborting)") && abortHandler.contains("LOG.debug(")
                        && abortHandler.contains("notAborting);"),
                "the not-in-abort-scope miss must be caught by its own type and logged with the throwable");
        assertTrue(abortHandler.contains("catch (RuntimeException failed)") && abortHandler.contains("LOG.warn(\"Could not abort")
                && abortHandler.contains("failed);"), "any other abort failure must be logged with the throwable");
        assertFalse(abortHandler.contains("catch (RuntimeException notAborting)"),
                "the empty catch that treated every failure as not-aborting must be gone");
        // ...and the row's DELETE retires the flow too (#7074): a listener on -deleted for every
        // entity-triggered process, cancelling ITS OWN still-running instance, whether or not abortOn is
        // declared - an Inbox task over a row that is gone opens an empty form and can still be completed.
        String deleteAbort = contentOf("gen/events/emission/ApprovalFlowAbortOnDelete.java");
        assertTrue(
                deleteAbort.contains("-deleted") && deleteAbort.contains("ProcessStamps.idFor(entity.ProcessIds, \"ApprovalFlow\")")
                        && deleteAbort.contains("Process.isRunning(instance)") && deleteAbort.contains("Process.cancel(instance,"),
                "deleting the trigger row must cancel the process's own running instance");
        // ...and a cancellation that does NOT happen is never silent (#7145). Only the already-ended
        // case - the platform's IllegalArgumentException - is the expected no-op; every other failure
        // leaves the orphaned task this listener exists to remove, and is logged with its throwable.
        assertTrue(deleteAbort.contains("catch (IllegalArgumentException alreadyEnded)"),
                "the already-ended miss must be caught by its own type, not by a blanket RuntimeException");
        assertTrue(deleteAbort.contains("catch (RuntimeException failed)") && deleteAbort.contains("LOG.warn(\"Could not cancel")
                && deleteAbort.contains("failed);"), "any other cancellation failure must be logged with the throwable");
        assertFalse(deleteAbort.contains("catch (RuntimeException alreadyEnded)"),
                "the empty catch that treated every failure as already-ended must be gone");

        // ...and the follow-up flow on the same record (#6862) is a listener of its own, on the status
        // channel, guarding on ITS OWN name. Reading the record's single ProcessId here is what made the
        // two flows indistinguishable: ApprovalFlow stamps every Approval on create, so the guard was
        // always already tripped by the time a transition arrived.
        String followUp = contentOf("gen/events/emission/VoidedFollowUpTrigger.java");
        assertTrue(followUp.contains("-transitioned") && followUp.contains("ProcessStamps.idFor(entity.ProcessIds, \"VoidedFollowUp\")"),
                "the transition-triggered flow must guard on its own stamp, not on any ProcessId the record carries");
        assertFalse(followUp.contains("if (entity == null || (entity.ProcessId != null && !entity.ProcessId.isBlank()))"),
                "the record-wide guard is what skipped this flow - it must be gone");
        // The technical column stays out of every generated surface: the form model never carries it (a
        // form that did would post a stale copy back over a stamp written while the record was open) and
        // no view renders it. ProcessId, which names the flow the record is in, is still shown.
        String approvalFormPage = contentOf("gen/emission/js/components/pages/Approval/ApprovalFormPage.js");
        assertFalse(approvalFormPage.contains("ProcessIds"), "the per-process stamps must not reach the form model");
        assertTrue(approvalFormPage.contains("ProcessId"), "...while ProcessId keeps its place");
        assertFalse(contentOf("gen/emission/views/Approval/Approval-form.html").contains("ProcessIds"),
                "the per-process stamps must not be rendered on a form");

        // personal UI (phase B): the my pages exist, the form never mentions the sensitive field,
        // and the SPA routes + sidebar carry the personal surface.
        String myList = contentOf("gen/emission/js/components/pages/my/ClaimMyListPage.js");
        assertTrue(myList.contains("ClaimMyController"), "the my list page must talk to the scoped controller only");
        // The personal list must resolve relation columns to labels exactly like the power list
        // (the raw-FK-id regression class) - and never fetch a lookup for the owner relation,
        // which is not rendered on the personal surface at all.
        assertTrue(myList.contains("'Unit': { url: '"), "the my list must load the label lookup for a rendered relation column");
        assertTrue(!myList.contains("'Person': { url: '"), "the my list must not fetch a lookup for the personal-owner relation");
        // The personal list exports/prints the OWN rows through the same shared helpers - the
        // sensitive/owner columns are already absent from its column set, so they never export.
        assertTrue(myList.contains("exportRowsCsv(await App.services.api.getAll(this.apiPath)"),
                "the personal list must export the own rows as CSV");
        String myListView = contentOf("gen/emission/views/my/Claim-list.html");
        // #9249: the personal list and record page show a URL field as a link.
        assertTrue(myList.contains("name: 'ReceiptUrl'") && myList.contains("link: true"), "a personal URL column must be flagged a link");
        assertTrue(myListView.contains("col.link &amp;&amp; linkHref(row[col.name])"),
                "the personal list must render a link column as a link");
        assertTrue(contentOf("gen/emission/views/my/Claim-form.html").contains(":href=\"linkHref(record.ReceiptUrl)\""),
                "the personal record page must show a URL field as a link");
        assertTrue(myListView.contains("defaults.export") && myListView.contains("printList()"),
                "the personal list toolbar must carry the Export and Print actions");
        String myForm = contentOf("gen/emission/views/my/Claim-form.html");
        assertTrue(!myForm.contains("form.Rate"), "the personal form must not render the sensitive field at all");
        assertTrue(!myForm.contains("form.Person"), "the personal form must not render the owner FK control");
        // #7390: the personal record pages follow the manage form - a row opens the record in Preview
        // (values, not disabled inputs), whose one filled button is Edit; the editable modes save.
        assertTrue(
                contentOf("gen/emission/index.html").contains(
                        "x-route=\"/my/Claim/:id/preview\" x-template.target.app=\"./views/my/Claim-form.html\""),
                "a personal record must be routed in preview");
        assertTrue(myList.contains("'/preview'); },"), "a personal list row must open its record in preview");
        assertTrue(myForm.contains("<template x-if=\"isPreview\">") && myForm.contains("<template x-if=\"!isPreview\">"),
                "the personal form must print values in preview and offer controls while editing");
        assertTrue(myForm.contains("primaryAction === 'edit'") && myForm.contains("@click=\"save()\""),
                "a writable personal form must lead preview with Edit and the editable modes with Save");
        assertTrue(myForm.contains("headerTitle()") && myForm.contains("hasOverflowMenu"),
                "the personal form must carry the record header and the overflow menu");
        String myFormScript = contentOf("gen/emission/js/components/pages/my/ClaimMyFormPage.js");
        assertTrue(myFormScript.contains("routePath.endsWith('/preview') ? 'preview' : 'edit'"),
                "the personal form must take its mode from the route");
        // An edit of a stored record ends in its preview, saved or discarded - not on the list.
        assertTrue(myFormScript.contains("this.mode === 'edit' ? this.navigate(this.previewRoute()) : this.leavePage()"),
                "the personal form must return an edit to the record's preview");
        assertTrue(contentOf("gen/emission/js/components/pages/my/TicketMyDocumentPage.js").contains("async saveAndPreview()"),
                "the personal document's Save must return an edit to the document's preview");
        // #7496: a pickable: rule reaches every picker that builds its own options - the power form,
        // the personal and partner forms, and the line dialog's column metadata - and each view lists
        // through visibleOptions with Harmonia's disabled/description contract on the option.
        String unitRule = "{\"when\":[{\"property\":\"UnitPrice\",\"op\":\"present\"}]";
        for (String picker : new String[] {contentOf("gen/emission/js/components/pages/Claim/ClaimFormPage.js"),
                contentOf("gen/emission/js/components/pages/my/ClaimMyFormPage.js"),
                contentOf("gen/emission/js/components/pages/partner/PartnerTicketPartnerFormPage.js")}) {
            assertTrue(picker.contains("this.pickableOptions(rows") && picker.contains(unitRule),
                    "a to-one declaring pickable: must build its options through the rule");
        }
        for (String view : new String[] {contentOf("gen/emission/views/Claim/Claim-form.html"), myForm,
                contentOf("gen/emission/views/partner/PartnerTicket-form.html")}) {
            assertTrue(view.contains("visibleOptions(options") && view.contains(":aria-disabled=\"opt.disabled ? 'true' : null\""),
                    "a pickable: picker must list visible options and mark a failing one disabled");
        }
        assertTrue(contentOf("gen/emission/js/components/pages/Bill/BillLine.detail.js").contains("pickable: " + unitRule),
                "a line's pickable: rule must travel in the item dialog's column metadata");
        String myLineForm = contentOf("gen/emission/js/components/pages/my/ClaimLineMyFormPage.js");
        assertTrue(myLineForm.contains("ClaimLineMyController"), "a personal child gets its own my form page");
        // Regression guard (#6263): the personal pages must call the shared shell service object
        // App.services.api. The bug emitted App.api - which does not exist - so every personal list
        // and form load, save and delete threw "Cannot read properties of undefined (reading 'get')"
        // at runtime while emission stayed green (the assert above only checked the controller name,
        // which is present regardless of the API object). Assert the object, not just the path.
        String myFormPage = contentOf("gen/emission/js/components/pages/my/ClaimMyFormPage.js");
        for (String personalPage : new String[] {myList, myFormPage, myLineForm}) {
            assertTrue(personalPage.contains("App.services.api"), "a personal page must call the shared API service App.services.api");
            assertTrue(!personalPage.contains("App.api."),
                    "a personal page must not call the nonexistent App.api object (regression #6263)");
        }
        String spaIndex = contentOf("gen/emission/index.html");
        assertTrue(spaIndex.contains("/my/Claim"), "the SPA must route the personal pages");
        String myPerspective = contentOf("gen/emission/perspectives/my/Claim/perspective.extension");
        assertTrue(myPerspective.contains("application-personal-perspectives"),
                "the personal perspective must register on the Personal Shell's extension point");
        // The Personal Shell has a single navigation group, declared as the DEFAULT of its extension
        // point, so the shell owns the placement. A baked-in groupId would be a platform constant this
        // artifact must agree with forever - and the platform-side rename that invalidated it made every
        // personal page vanish silently (#6646).
        assertFalse(contentOf("gen/emission/perspectives/my/Claim/perspective.json").contains("groupId"),
                "a personal perspective must not bake in the shell's navigation group id");

        // partner: the EXTERNAL-partner surface - an ADDITIONAL scoped controller (identity match +
        // forced owner FK + sensitive strip) and a perspective on the DISJOINT Partner-shell point.
        String partnerController = contentOf("gen/emission/api/partnerticket/PartnerTicketPartnerController.java");
        assertTrue(partnerController.contains("findByIdentity(\"Email\", username)"),
                "partner must emit the identity match against the logged-in username");
        assertTrue(partnerController.contains("entity.Person = me"), "partner must force the owner FK server-side on create");
        assertTrue(partnerController.contains("entity.Secret = null"), "sensitive must be stripped in the partner controller");
        String partnerPerspective = contentOf("gen/emission/perspectives/partner/PartnerTicket/perspective.extension");
        assertTrue(partnerPerspective.contains("application-partner-perspectives"),
                "the partner perspective must register on the Partner shell's DISJOINT extension point");
        assertTrue(!partnerPerspective.contains("application-personal-perspectives"),
                "the partner perspective must NOT register on the personal point (disjoint by construction)");
        assertFalse(contentOf("gen/emission/perspectives/partner/PartnerTicket/perspective.json").contains("groupId"),
                "a partner perspective must not bake in the shell's navigation group id (#6646)");
        String partnerList = contentOf("gen/emission/js/components/pages/partner/PartnerTicketPartnerListPage.js");
        assertTrue(partnerList.contains("PartnerTicketPartnerController"),
                "the partner list page must talk to the scoped partner controller");
        assertTrue(spaIndex.contains("/partner/PartnerTicket"), "the SPA must route the partner pages");
        assertTrue(partnerList.contains("exportRowsCsv(await App.services.api.getAll(this.apiPath)"),
                "the partner list must export the own rows as CSV");
        String partnerListView = contentOf("gen/emission/views/partner/PartnerTicket-list.html");
        // #9249: the partner list and record page show a URL field as a link.
        assertTrue(partnerList.contains("name: 'TrackingUrl'") && partnerList.contains("link: true"),
                "a partner URL column must be flagged a link");
        assertTrue(partnerListView.contains("col.link &amp;&amp; linkHref(row[col.name])"),
                "the partner list must render a link column as a link");
        assertTrue(contentOf("gen/emission/views/partner/PartnerTicket-form.html").contains(":href=\"linkHref(record.TrackingUrl)\""),
                "the partner record page must show a URL field as a link");
        assertTrue(partnerListView.contains("defaults.export") && partnerListView.contains("printList()"),
                "the partner list must carry the Export and Print actions");
        // #7390: the partner list takes the personal list's shape - one action row led by the page's
        // title (the Partner shell shows no breadcrumb), Export / Print under More actions, and the
        // failed and empty loads as info pages.
        assertTrue(partnerListView.contains("<h1 ") && partnerListView.contains(".defaults.myEntity', 'My {{name}}'"),
                "the partner list leads its action row with its own title");
        assertFalse(partnerListView.contains("<div x-h-toolbar"), "the partner list's actions are one row, not a toolbar");
        assertTrue(
                partnerListView.contains("defaults.moreActions")
                        && partnerListView.contains("x-h-menu-item :aria-disabled=\"items.length === 0\" @click=\"exportCsv()\""),
                "the partner list keeps Export and Print under More actions");
        assertTrue(
                partnerListView.contains("x-h-info-page") && partnerListView.contains("@click=\"load()\"")
                        && partnerListView.contains("defaults.retry"),
                "the partner list reports a failed load as the info page with Retry");
        assertTrue(
                partnerListView.contains("messages.noDataYet") && partnerListView.contains("messages.getStarted")
                        && partnerListView.contains("defaults.newEntity"),
                "the partner list's empty state invites the partner to create the first record");
        // #7390: the partner record pages follow the personal ones - a row opens the record in Preview,
        // whose one filled button is Edit, and an edit ends in the record's preview. The partner surface
        // carries no contributed record actions, so Delete is all its overflow menu holds.
        assertTrue(
                spaIndex.contains(
                        "x-route=\"/partner/PartnerTicket/:id/preview\" x-template.target.app=\"./views/partner/PartnerTicket-form.html\""),
                "a partner record must be routed in preview");
        assertTrue(partnerList.contains("'/preview'); },"), "a partner list row must open its record in preview");
        String partnerRecord = contentOf("gen/emission/views/partner/PartnerTicket-form.html");
        assertTrue(partnerRecord.contains("<template x-if=\"isPreview\">") && partnerRecord.contains("<template x-if=\"!isPreview\">"),
                "the partner form must print values in preview and offer controls while editing");
        assertTrue(partnerRecord.contains("primaryAction === 'edit'") && partnerRecord.contains("@click=\"save()\""),
                "a writable partner form must lead preview with Edit and the editable modes with Save");
        assertTrue(partnerRecord.contains("headerTitle()") && partnerRecord.contains("isPreview &amp;&amp; menuHasDelete"),
                "the partner form must carry the record header and Delete under More actions");
        assertFalse(partnerRecord.contains("runRecordAction"), "the partner form offers no contributed record actions");
        String partnerRecordScript = contentOf("gen/emission/js/components/pages/partner/PartnerTicketPartnerFormPage.js");
        assertTrue(partnerRecordScript.contains("routePath.endsWith('/preview') ? 'preview' : 'edit'"),
                "the partner form must take its mode from the route");
        assertTrue(partnerRecordScript.contains("this.mode === 'edit' ? this.navigate(this.previewRoute()) : this.leavePage()"),
                "the partner form must return an edit to the record's preview");
        assertFalse(partnerRecordScript.contains("customActions"), "the partner form asks for no contributed record actions");
        // A child panel's rows are added, edited and deleted where they are listed, on the record's preview
        // (editing the record opens its own fields alone): Add and each row's Delete show there when the
        // record may change, and add/edit open the child-row dialog built from the child's detail
        // registration instead of the child's own page.
        assertTrue(
                partnerRecord.contains("x-show=\"childEditable(child)\" @click=\"addChild(child)\"")
                        && partnerRecord.contains("data-row-control @click=\"deleteChildRow(child, row)\"")
                        && partnerRecord.contains("@click=\"childRowClicked($event, child, row)\""),
                "the partner form's child panel must offer Add and a row Delete, and edit a row on click");
        assertTrue(partnerRecord.contains(":data-open=\"childDialog\"") && partnerRecord.contains("@click=\"saveChildRow()\""),
                "the partner form must add and edit a child row in a dialog");
        assertTrue(
                partnerRecordScript.contains("App.detailsFor('PartnerTicket')")
                        && partnerRecordScript.contains("return this.isPreview && this.canEdit && !child.readOnly;"),
                "the child-row dialog must read the child's registration and take writes on the preview of a record that may change");
        // A row's trash button asks first: the delete runs only from the confirmation dialog.
        assertTrue(partnerRecord.contains(":data-open=\"childDeleteOpen\"") && partnerRecord.contains("@click=\"confirmChildDelete()\""),
                "the partner form must confirm a child row's delete");
        // A column without a pattern binds null: Alpine writes undefined as pattern="", which matches only
        // an
        // empty value, so every typed one read as invalid.
        assertTrue(partnerRecord.contains(":pattern=\"col.pattern || null\"") && !partnerRecord.contains(":pattern=\"col.pattern\""),
                "the child-row dialog must not render an empty pattern");
        assertTrue(partnerRecordScript.contains("rowLabel: 'Partner Ticket Stamp'"),
                "the confirmation must name the child row by its singular label");
        // A system-written partner entity is read here, never edited: its record page emits no write.
        String stampRecord = contentOf("gen/emission/views/partner/PartnerTicketStamp-form.html");
        assertTrue(
                !stampRecord.contains("goEdit()") && !stampRecord.contains("@click=\"save()\"")
                        && !stampRecord.contains("deleteOpen = true"),
                "a system-written partner record must offer no Edit, Save or Delete");

        // collection-driven generation: the job creates the parent AND its per-working-day children.
        String job = contentOf("gen/events/emission/MonthlyClaimsJob.java");
        // #8235: the fixture declares the Spring-style "0 0 4 1 * *" (day-of-month AND day-of-week
        // set), which Quartz refuses - the job used to generate and publish clean, be listed as enabled
        // and never fire. The generated cron() must carry the Quartz form; whether the scheduler then
        // really accepts it is assertScheduledJobsRegistered() below.
        assertTrue(job.contains("return \"0 0 4 1 * ?\";"), "a schedule's cron must reach Quartz with the unused day field as ?: " + job);
        assertTrue(job.contains("savedTarget"), "the scheduled generation must save the parent and keep its id for the children");
        assertTrue(job.contains("getDayOfWeek"), "a days child must iterate the working days of the month");
        assertTrue(job.contains("ClaimLineRepository"), "the child rows must be saved through the child's repository");
        // type-aware now: a month field is a String on the generated entity, so the default must
        // render the YYYY-MM string - the untyped LocalDate.now() would not even compile.
        assertTrue(job.contains(".Period = java.time.YearMonth.now().toString()"),
                "a month field's `now` default must render the YYYY-MM string, not LocalDate");
        // #7392: and a timestamp field is a java.time.Instant, so the same rule gives it Instant.now()
        // - the LocalDate.now() the fall-through emitted failed the javac of the WHOLE module below.
        assertTrue(job.contains(".RecordedAt = java.time.Instant.now()"),
                "a timestamp field's `now` default must render the Instant of the moment, not LocalDate: " + job);
        assertTrue(job.contains(".Filed = java.time.LocalDate.now()"), "a date field's `now` default keeps today's LocalDate: " + job);
        // run: month natural key (#7106/#7229): the guard ranges over the month of `filed` - the date
        // this run stamps - so a re-run in the same month finds the first tick's Claim. The key must
        // pick the date-typed field, not the month-typed Period, and the .between over a LocalDate
        // column has to COMPILE, which the publish + client-Java javac below is the first to prove.
        assertTrue(job.contains(".between(\"Filed\", java.time.LocalDate.now().withDayOfMonth(1),"),
                "the run: month key must compile a month range over the date the run writes: " + job);

        // the dunning fan-out (#7233): every per-row database read - the recipient's relation load, the
        // render language's, the print feeder behind the attachment - runs inside the fail-soft try, so
        // one bad row costs one `failed` instead of the tick. The fixture is here to be COMPILED at
        // publish (the loads became locals of the try block); the ordering is pinned once more, on a
        // real document.
        String dunning = contentOf("gen/events/emission/OverdueBillsJob.java");
        assertTrue(dunning.contains("return \"0 0 5 1 * ?\";"), "the Quartz form of the declared cron (#8235): " + dunning);
        assertTrue(
                dunning.contains("htmlPart.put(\"contentType\", \"text/html\");")
                        && dunning.contains("org.eclipse.dirigible.sdk.mail.MailTexts.html(language, ")
                        && dunning.contains("(Person == null ? null : Person.Name)"),
                "a schedule's html alternative must be emitted with its relation value escaped (#7488): " + dunning);
        int dunningTry = dunning.indexOf("try {", dunning.indexOf("for (BillEntity entity : rows) {"));
        int dunningLoad = dunning.indexOf("PersonRepository().findById(entity.Person)");
        int dunningMessage = dunning.indexOf("Message message = message(entity");
        int dunningCatch = dunning.indexOf("} catch (Exception ex) {");
        assertTrue(dunningTry > 0 && dunningTry < dunningLoad && dunningLoad < dunningMessage && dunningMessage < dunningCatch,
                "the row's loads and the message with its attachment must run inside the fail-soft try: " + dunning);
        // #9662 / #9663: the message is built under the language it is delivered in - the row read again,
        // then the attachment rendered - not in the tick's, which reads in none.
        int messageMethod = dunning.indexOf("private static Message message(");
        int messageBinding = dunning.indexOf("User.bindLanguage(language)", messageMethod);
        int messageReread = dunning.indexOf("new BillRepository().findById(row.Id)", messageMethod);
        int dunningRender = dunning.indexOf("Print.render(\"Bill\",", messageMethod);
        assertTrue(messageMethod > 0 && messageMethod < messageBinding && messageBinding < messageReread && messageReread < dunningRender,
                "the row is read again and its document rendered under the mail's language: " + dunning);
        // #7369: a queried row with no recipient stamps `skipped` on that row before it is skip-counted,
        // so the outcome column tells a row the job passed over apart from one it never reached.
        assertTrue(dunning.contains("stampNotifySkipped(entity.Id)"),
                "a schedule row with no recipient must stamp `skipped` on that row, got: " + dunning);

        // #7276 - the escalating dunning tick that records what it sent. The ladder lookup, the level
        // written onto the history row AND into the natural key, and the guard that skips the send for
        // a level already sent all have to COMPILE against the generated entities: `escalation` is a
        // typed local read for a `long` comparison and for an Integer foreign key, and the publish +
        // client-Java javac below is the first thing that proves it.
        String escalating = contentOf("gen/events/emission/BillDunningJob.java");
        assertTrue(escalating.contains("return \"0 0 7 1 1 ?\";"), "the Quartz form of the declared cron (#8235): " + escalating);
        assertTrue(
                escalating.contains("ReminderLevelEntity escalationCandidate = null;")
                        && escalating.contains("ReminderLevelEntity escalation = escalationCandidate;"),
                "the chosen level is a typed, effectively final local of the row's try: " + escalating);
        assertTrue(escalating.contains("java.time.temporal.ChronoUnit.DAYS.between(entity.DueOn"),
                "how overdue the row is decides the level: " + escalating);
        assertTrue(escalating.contains("target.Level = escalation.Id;"), "the level is written onto the history row: " + escalating);
        assertTrue(escalating.contains(".eq(\"Level\", keyLevel)"),
                "the level is part of the key that sends each level once: " + escalating);
        // #7365 - and the order of the row body is the whole claim of the combined form. The guard runs
        // first, then the recipient is resolved (a row with nobody to mail must not leave a history row
        // behind), then the record is written and the mail sent as the LAST act of the SAME unit of
        // work - so a delivery that fails rolls the record back and the next tick retries it, instead of
        // leaving a record the guard reads as "already sent".
        int escalatingGuard = escalating.indexOf("BillReminderRepository().findAll(Criteria.create()");
        int escalatingRecipient = escalating.indexOf("if (to == null || to.isBlank())");
        int escalatingUnit = escalating.indexOf("UnitOfWork.run(");
        int escalatingSend = escalating.indexOf("mail(recipient, message.subject(), message.parts());");
        int escalatingCreated = escalating.indexOf("created++;");
        assertTrue(
                escalatingGuard > 0 && escalatingRecipient > escalatingGuard && escalatingUnit > escalatingRecipient
                        && escalatingSend > escalatingUnit && escalatingCreated > escalatingSend,
                "the natural key gates the send, the recipient is resolved before anything is written, and the send is the"
                        + " unit of work's last act: " + escalating);
        // One counter and one summary line: created and mailed cannot diverge once they are one unit,
        // and `failed` counts rows - reporting it in a generate line and again in a notify line made a
        // tick with one bad row read as two.
        assertFalse(escalating.contains("sent++;"), "the combined form counts rows created-and-mailed, not sends: " + escalating);
        assertTrue(
                escalating.contains("created and mailed [{}] BillReminder(s)")
                        && !escalating.contains("mailed [{}] of [{}] matching Bill row(s)"),
                "the combined form logs ONE summary line: " + escalating);

        // #7385 - an operations mailbox named by configuration. The recipient must be a lookup read at
        // send time, not the key quoted as an address: emitted as a literal, the mail went to
        // `@config:BILLING_OPS_EMAIL` and the only trace anywhere was the delivery failure.
        String stuck = contentOf("gen/events/emission/StuckBillsJob.java");
        assertTrue(stuck.contains("return \"0 0 6 1 1 ?\";"), "the Quartz form of the declared cron (#8235): " + stuck);
        assertTrue(stuck.contains("to = org.eclipse.dirigible.sdk.core.Configurations.get(\"BILLING_OPS_EMAIL\")"),
                "a @config: recipient must resolve through the configuration facade at send time: " + stuck);
        assertFalse(stuck.contains("\"@config:BILLING_OPS_EMAIL\""), "the key must never reach the job as the address: " + stuck);

        // #7384 - the staleness sweep queries the `audit: true` timestamp columns, which generate as
        // java.time.Instant. A moment rendered as a LocalDateTime compiles (Criteria takes an Object)
        // and then fails the BIND at every tick, so the emission is pinned here and the tick is run in
        // assertRuntimeEnforcement() - neither half proves the shape on its own.
        String stale = contentOf("gen/events/emission/StaleClaimsJob.java");
        assertTrue(stale.contains(".lt(\"CreatedAt\", java.time.Instant.now().minus(java.time.Duration.parse(\"PT30M\")))"),
                "a time offset on a timestamp column must render in that column's own shape: " + stale);
        assertTrue(stale.contains(".ge(\"UpdatedAt\", java.time.ZonedDateTime.now().minus(java.time.Period.parse(\"P1M\")).toInstant())"),
                "a calendar amount stays a calendar amount and still arrives as the instant the column carries: " + stale);
        assertFalse(stale.contains("java.time.LocalDateTime"),
                "no timestamp comparison may reach the query as a LocalDateTime - Hibernate refuses to bind it: " + stale);

        // month widget: the YYYY-MM field renders the Harmonia month picker on BOTH writable
        // surfaces - the power form and the personal form (my-shell parity).
        assertTrue(contentOf("gen/emission/views/Claim/Claim-form.html").contains("x-h-month-picker"),
                "a month field must render the Harmonia month picker on the power form");
        assertTrue(contentOf("gen/emission/views/my/Claim-form.html").contains("x-h-month-picker"),
                "a month field must render the Harmonia month picker on the personal form too");

        // boolean widget: a CHECKBOX on both writable surfaces, and on both it sits in a row with its
        // label beside it - the field's column would otherwise put the label under the box. The
        // personal form first shipped it as a text input (#7103).
        String claimPowerForm = contentOf("gen/emission/views/Claim/Claim-form.html");
        assertTrue(claimPowerForm.contains("x-h-checkbox"), "a boolean must render a checkbox on the power form");
        String claimPersonalForm = contentOf("gen/emission/views/my/Claim-form.html");
        assertTrue(claimPersonalForm.contains("x-h-checkbox"), "a boolean must render a checkbox on the personal form, not a text input");
        assertFalse(claimPersonalForm.contains("x-h-input type=\"text\" x-model=\"form.Urgent\""),
                "the boolean must not fall through to the personal form's text-input branch");
        for (String form : new String[] {claimPowerForm, claimPersonalForm}) {
            assertTrue(form.matches("(?s).*<div class=\"hbox items-center gap-3\">\\s*<span x-h-checkbox>.*"),
                    "the checkbox must sit beside its label in a row - the field's column would put the label under it (#7103)");
        }

        // An optional to-one picker can be emptied again (#8658): Harmonia's x-h-select clears on a
        // re-click of the selected option only when its root carries data-clearable="true". Claim.Unit
        // is optional on the power and the personal form; Claim.Person is required and keeps its value.
        assertTrue(
                Pattern.compile("<div x-h-select(?: class=\"flex-1\")? data-clearable=\"true\">\\s*<input x-h-select-input id=\"f_Unit\"")
                       .matcher(claimPowerForm)
                       .find(),
                "an optional picker must be clearable on the power form (#8658)");
        assertTrue(Pattern.compile("<div x-h-select(?: class=\"[^\"]*\")?>\\s*<input x-h-select-input id=\"f_Person\"")
                          .matcher(claimPowerForm)
                          .find(),
                "a required picker must not be clearable on the power form (#8658)");
        assertTrue(Pattern.compile("<div x-h-select data-clearable=\"true\">\\s*<input x-h-select-input x-model=\"form.Unit\"")
                          .matcher(claimPersonalForm)
                          .find(),
                "an optional picker must be clearable on the personal form (#8658)");

        // documentItemsLayout: chat - the .model marker is resolved (body property from the child's
        // messageBody field), and the Harmonia document view + page render the items pane as an
        // x-h-bubble thread with an append-message composer instead of the editable table.
        String intentModel = contentOf("emission.model");
        assertTrue(intentModel.contains("\"documentItemsLayout\": \"chat\""), "documentItemsLayout: chat must reach the .model");
        assertTrue(intentModel.contains("\"chatBodyProperty\": \"Body\""), "the chat body property must be resolved into the .model");
        assertTrue(intentModel.contains("\"chatInternalProperty\": \"Internal\""),
                "the chat internal-flag property must be resolved into the .model");
        // The thread is composed from shipped Harmonia components (a role="log" list of x-h-bubble
        // messages + an input-group composer whose textarea binds chatDraft), so assert the
        // primitives that render the chat rather than one directive.
        String ticketDoc = contentOf("gen/emission/views/Ticket/Ticket-document.html");
        assertTrue(ticketDoc.contains("role=\"log\""),
                "documentItemsLayout: chat must emit the conversation thread (role=log) into the document view");
        assertTrue(ticketDoc.contains("x-model=\"chatDraft\""),
                "documentItemsLayout: chat must emit the message composer into the document view");
        String ticketPage = contentOf("gen/emission/js/components/pages/Ticket/TicketDocumentPage.js");
        assertTrue(ticketPage.contains("sendMessage"), "the chat document page must emit the append-message composer handler");
        // ...and the document-page picker path sorts its relation options the same way (issue #7464).
        assertTrue(ticketPage.contains("this.sortOptions((rows"),
                "a document relation dropdown must sort its options by label (issue #7464)");
        // The PERSONAL document of a chat entity renders the SAME thread + composer (never the
        // generic line-items table), writing through the personal items controller so ownership is
        // enforced server-side (the my-document chat parity class).
        String myTicketDoc = contentOf("gen/emission/views/my/Ticket-document.html");
        assertTrue(myTicketDoc.contains("role=\"log\""),
                "the personal document of a chat entity must render the conversation thread, not the items table");
        assertTrue(myTicketDoc.contains("x-model=\"chatDraft\""), "the personal document must carry the message composer");
        String myTicketPage = contentOf("gen/emission/js/components/pages/my/TicketMyDocumentPage.js");
        assertTrue(myTicketPage.contains("sendMessage") && myTicketPage.contains("TicketMessageMyController"),
                "the personal chat composer must append through the personal items controller");

        // view: calendar on a NON-ITEM composition child of a Document master - the document
        // surface renders the child as an embedded calendar panel on BOTH shells (the class where
        // the calendar was realized on the master layout but silently degraded to a table - or to
        // nothing - on the document layout), and a relation title resolves via the label lookup.
        String ticketDoc2 = contentOf("gen/emission/views/Ticket/Ticket-document.html");
        assertTrue(ticketDoc2.contains("def.calendar") && ticketDoc2.contains("x-h-calendar"),
                "the power document's secondary panels must render a calendar child as an embedded calendar");
        String visitRegister = contentOf("gen/emission/js/components/pages/Ticket/TicketVisit.detail.js");
        assertTrue(visitRegister.contains("calendar: {"), "the calendar child's detail registration must carry the calendar config");
        assertTrue(visitRegister.contains("lookup: {"),
                "the calendar child's relation columns must carry their label lookups (title resolution)");
        assertTrue(myTicketPage.contains("loadChildren") && myTicketPage.contains("TicketVisitMyController"),
                "the personal document must load its non-item children through their scoped controllers");
        assertTrue(myTicketPage.contains("titleLookup"),
                "the personal document's child calendar must resolve a relation title via the label lookup");
        assertTrue(myTicketDoc.contains("onChildEventClick"), "the personal document must render the child calendar panel markup");

        // view: range/calendar + personal - the personal surface renders the calendar, reads through
        // the scoped controller, and /my/<Entity> lands on it.
        String myLeaveCalendar = contentOf("gen/emission/js/components/pages/my/LeaveMyCalendarPage.js");
        assertTrue(myLeaveCalendar.contains("LeaveMyController"), "the personal calendar must read through the scoped controller");
        String myLeaveView = contentOf("gen/emission/views/my/Leave-calendar.html");
        assertTrue(myLeaveView.contains("x-h-calendar"),
                "the personal surface of a range/calendar root must render the calendar, not a plain list");
        String shellIndex = contentOf("gen/emission/index.html");
        assertTrue(shellIndex.contains("x-template.target.app=\"./views/my/Leave-calendar.html\""),
                "/my/<Entity> must land on the personal calendar for a calendar root");
        // A calendar title that names a RELATION must resolve to the referenced label like the
        // list columns do - never render the raw FK id as the event title (power and my alike).
        String leaveCalendar = contentOf("gen/emission/js/components/pages/Leave/LeaveCalendarPage.js");
        assertTrue(leaveCalendar.contains("titleLookup"), "the power calendar must resolve a relation title through a label lookup");
        assertTrue(myLeaveCalendar.contains("titleLookup"), "the personal calendar must resolve a relation title through a label lookup");

        // #6547: the calendar is an ADDITIONAL page - the entity's own layout survives it. The range
        // root above keeps its MANAGE list + form pages (the class where declaring a calendar silently
        // deleted the entity's editing surface), the calendar owns the landing route, and the layout's
        // browse page moves to /<Entity>/list with a switch between the two on both pages.
        assertTrue(shellIndex.contains("x-route=\"/Leave\" x-template.target.app=\"./views/Leave/Leave-calendar.html\""),
                "a calendar entity must land on its calendar");
        assertTrue(shellIndex.contains("x-route=\"/Leave/list\" x-template.target.app=\"./views/Leave/Leave-manage-list.html\""),
                "the entity's own browse page must stay reachable at /<Entity>/list");
        assertTrue(shellIndex.contains("x-route=\"/Leave/create\" x-template.target.app=\"./views/Leave/Leave-form.html\""),
                "the entity's own create/edit form must still be routed");
        assertTrue(shellIndex.contains("x-route=\"/my/Leave/list\" x-template.target.app=\"./views/my/Leave-list.html\""),
                "the personal list must stay reachable at /my/<Entity>/list");
        // #7837: the switch is one icon-only single-choice x-h-button-group on both pages, and the
        // page's viewChoice routes the pick.
        String leaveList = contentOf("gen/emission/views/Leave/Leave-manage-list.html");
        assertTrue(leaveList.contains("x-model=\"viewChoice\"") && leaveList.contains("x-h-button-group-radio=\"'calendar'\""),
                "the entity's browse page must offer the switch to its calendar as the view group");
        assertFalse(leaveList.contains("@click=\"goCalendar()\""), "the calendar is no longer a menu item of the browse page");
        assertTrue(
                contentOf("gen/emission/js/components/pages/Leave/LeaveManageListPage.js").contains(
                        "if (value === 'calendar') return this.goCalendar();"),
                "picking the calendar in the browse page's view group must open the calendar");
        String leaveCalendarView = contentOf("gen/emission/views/Leave/Leave-calendar.html");
        assertTrue(leaveCalendarView.contains("x-model=\"viewChoice\"") && leaveCalendarView.contains("x-h-button-group-radio=\"'table'\""),
                "the calendar must offer the switch back to the entity's own browse page as the view group");
        assertTrue(leaveCalendar.contains("if (value === 'table') this.goList();"),
                "picking the table in the calendar's view group must open the entity's own browse page");
        // The calendar's own chrome is translated, its events come from the shared mapping, and a
        // reload hands over the events alone: the calendar writes the view the user moved to back
        // into its config (`view` is two-way), so the reload keeps it.
        assertTrue(leaveCalendarView.contains(":data-today-label=") && leaveCalendarView.contains(":data-more-label="),
                "the calendar must hand x-h-calendar its labels translated");
        assertTrue(leaveCalendar.contains("window.HarmoniaCalendar.events("),
                "the calendar must map rows through the shared HarmoniaCalendar");
        assertTrue(leaveCalendar.contains("this.calCfg = { events: this.buildEvents() };"),
                "a reload must keep the view the user navigated to");
        // #7390: the personal browse pages take the same shape - one action row, led by the page's
        // title (the Personal shell shows no breadcrumb), and the same icon-only view group between
        // the calendar and the list.
        String myLeaveList = contentOf("gen/emission/views/my/Leave-list.html");
        assertTrue(myLeaveList.contains("x-model=\"viewChoice\"") && myLeaveList.contains("x-h-button-group-radio=\"'calendar'\""),
                "the personal list must offer the switch to the personal calendar as the view group");
        assertTrue(
                contentOf("gen/emission/js/components/pages/my/LeaveMyListPage.js").contains(
                        "set viewChoice(value) { if (value === 'calendar') this.goCalendar(); },"),
                "picking the calendar in the personal list's view group must open the personal calendar");
        assertTrue(myLeaveView.contains("x-model=\"viewChoice\"") && myLeaveView.contains("x-h-button-group-radio=\"'table'\""),
                "the personal calendar must offer the switch back to the personal list as the view group");
        assertTrue(myLeaveCalendar.contains("set viewChoice(value) { if (value === 'table') this.goList(); },"),
                "picking the table in the personal calendar's view group must open the personal list");
        for (String myBrowse : List.of(myLeaveList, myLeaveView)) {
            assertTrue(myBrowse.contains("<h1 ") && myBrowse.contains(".defaults.myEntity', 'My {{name}}'"),
                    "a personal browse page leads its action row with its own title");
            assertTrue(myBrowse.contains("x-h-info-page") && myBrowse.contains("defaults.retry"),
                    "a personal browse page reports a failed load as the info page with Retry");
        }
        assertTrue(myLeaveView.contains(":data-today-label=") && myLeaveView.contains(":data-more-label="),
                "the personal calendar must hand x-h-calendar its labels translated");
        assertTrue(
                myLeaveCalendar.contains("window.HarmoniaCalendar.events(")
                        && myLeaveCalendar.contains("this.calCfg = { events: this.buildEvents() };"),
                "the personal calendar must map rows through the shared HarmoniaCalendar and keep the view on a reload");

        // #6546: a scoped calendar filters through /<Calendar>?<Scope>=<id>, so the record it filters
        // BY must link there. Both of the scope target's record surfaces carry the affordance - the
        // record sheet of its list (selected row) and the entity's own form (open record).
        assertTrue(leaveCalendar.contains("scopeId"), "a scoped calendar must read its scope from the route");
        assertTrue(
                leaveCalendarView.contains("x-h-chip-close") && leaveCalendar.contains("clearScope()")
                        && leaveCalendar.contains("loadScopeText()"),
                "a scoped calendar must name its scope record in a chip that drops the scope");
        assertTrue(
                contentOf("gen/emission/views/Campaign/Campaign-manage-list.html").contains(
                        "openScopedCalendar('CampaignEvent', 'Campaign', selectedId)"),
                "the scope target's record sheet must open the calendar filtered to the selected record");
        assertTrue(personForm.contains("openScopedCalendar('Leave', 'Person', id)"),
                "the scope target's form must open the calendar filtered to the open record");
        assertTrue(contentOf("gen/emission/views/Person/Person-manage-list.html").contains(
                "openScopedCalendar('Leave', 'Person', selectedId)"), "...and so must the record pane of its browse list");

        // The slot picker follows the same additive rule: a DOCUMENT master declaring view: slots keeps
        // its document layout (slot-click creates a document, not a bare form), the document list stays
        // at /<Entity>/list, and the two browse pages switch to each other.
        assertTrue(shellIndex.contains("x-route=\"/Visit\" x-template.target.app=\"./views/Visit/Visit-slots.html\""),
                "a slots entity must land on its picker");
        assertTrue(shellIndex.contains("x-route=\"/Visit/list\" x-template.target.app=\"./views/Visit/Visit-manage-list.html\""),
                "the document list of a slots entity must stay reachable at /<Entity>/list");
        assertTrue(shellIndex.contains("x-route=\"/Visit/create\" x-template.target.app=\"./views/Visit/Visit-document.html\""),
                "slot-click must create through the DOCUMENT editor, not a plain form");
        String visitSlotsView = contentOf("gen/emission/views/Visit/Visit-slots.html");
        String visitSlots = contentOf("gen/emission/js/components/pages/Visit/VisitSlotsPage.js");
        assertTrue(
                visitSlotsView.contains("x-model=\"viewChoice\"") && visitSlotsView.contains("x-h-button-group-radio=\"'table'\"")
                        && visitSlots.contains("if (value === 'table') this.goList();"),
                "the picker must offer the switch to the entity's own browse page as the view group");
        assertTrue(
                contentOf("gen/emission/views/Visit/Visit-manage-list.html").contains("x-h-button-group-radio=\"'slots'\"")
                        && contentOf("gen/emission/js/components/pages/Visit/VisitManageListPage.js").contains(
                                "if (value === 'slots') return this.goSlots();"),
                "the document list must offer the switch back to the picker as the view group");
        // #7837: the picker reads the bookings of the days it shows (range-change, a GTE/LT search on
        // the start column) and a taken slot stays clickable, opening its booking.
        assertTrue(visitSlotsView.contains("@range-change=\"onRange\""), "the picker must load the days it shows");
        assertTrue(visitSlots.contains("operator: 'GTE'") && visitSlots.contains("operator: 'LT'"),
                "the picker must ask the controller for the visible days only");
        assertTrue(visitSlots.contains("clickable: true"), "a taken slot must stay clickable so it opens its booking");

        // #6482: a document whose LINE-ITEMS child declares view: calendar renders the items PANE as
        // the calendar - on the power, personal and partner document surfaces alike. This is the
        // authored-but-unconsumed class: the markup used to be emitted and then filtered out by name.
        String rosterDoc = contentOf("gen/emission/views/Roster/Roster-document.html");
        assertTrue(rosterDoc.contains("x-h-calendar=\"itemsCalCfg\""), "the document's items pane must render as a calendar");
        assertTrue(rosterDoc.contains("onItemsEventClick") && rosterDoc.contains("onItemsDateClick"),
                "the items calendar must be wired to the line dialog (edit on event, add on empty day)");
        assertTrue(!rosterDoc.contains("x-for=\"(col, ci) in tableColumns\""), "the items TABLE must be replaced, not rendered alongside");
        assertTrue(rosterDoc.contains("askDeleteDraft()"), "the line dialog must offer Delete - the calendar pane has no per-row menu");
        String rosterPage = contentOf("gen/emission/js/components/pages/Roster/RosterDocumentPage.js");
        assertTrue(rosterPage.contains("window.HarmoniaCalendar.events"), "the items events must come from the shared calendar mapping");
        assertTrue(rosterPage.contains("this.itemsDef.calendar"),
                "the items calendar must be configured from the child's detail registration, not baked at generation time");
        assertTrue(contentOf("gen/emission/js/components/pages/Roster/RosterItem.detail.js").contains("calendar: {"),
                "the items child's registration must carry the calendar config the document page reads");
        // The PERSONAL document surface renders the same items calendar through its scoped controller
        // (the partner document is the mechanical mirror of this one).
        String myRosterDoc = contentOf("gen/emission/views/my/Roster-document.html");
        assertTrue(myRosterDoc.contains("x-h-calendar=\"itemsCalCfg\""),
                "the personal document's items pane must render as a calendar too");
        String myRosterPage = contentOf("gen/emission/js/components/pages/my/RosterMyDocumentPage.js");
        assertTrue(myRosterPage.contains("window.HarmoniaCalendar.events") && myRosterPage.contains("RosterItemMyController"),
                "the personal items calendar must read through the scoped items controller");

        // #7062: the line-item dialog must say which values are mandatory BEFORE the save, and must
        // say which one was refused AFTER it. The dialog had neither - no required marker (only the
        // header form carried one) and a generic banner that highlighted whatever field the browser
        // had marked, so a rejected line named the wrong field and never named the right one.
        assertTrue(rosterDoc.contains("x-show=\"(col.required || requiredByCheck(col.requiredBy, draft))"),
                "the line dialog must mark a required column, as the header form does");
        assertTrue(contentOf("gen/emission/js/components/pages/Roster/RosterItem.detail.js").contains("required: true"),
                "the item registration must carry the required flag the dialog marker binds to");
        assertTrue(rosterDoc.contains(":aria-invalid=\"draftFieldError === col.name\""),
                "the refused column must carry aria-invalid - what Harmonia colours the label and border from");
        assertTrue(rosterPage.contains("applyDraftError") && rosterPage.contains("namedProperty"),
                "a rejected line must be mapped onto the property the server named, not onto a generic banner");

        // #7152: the same mapping on the PERSONAL line dialog. It got the required marker with #7062
        // but kept printing the raw developer-facing message and marked no field, so the one surface
        // where the owner actually enters lines was the one that named nothing. (The partner document
        // is the mechanical mirror of this page; PartnerTicket carries no items child to emit one.)
        assertTrue(myRosterDoc.contains(":aria-invalid=\"itemFieldError === col.name\""),
                "the personal line dialog's refused column must carry aria-invalid too");
        assertTrue(myRosterDoc.contains("x-text=\"itemError\""),
                "the personal line dialog must show its error INSIDE the dialog - the items-pane banner sits behind it");
        assertTrue(myRosterPage.contains("applyItemError") && myRosterPage.contains("namedProperty"),
                "a refused personal line must be mapped onto the property the server named, not printed raw");

        // #7242: #7151/#7152 reached the shared apiErrors helper and the line dialogs only - the
        // personal/partner form save and the document HEADER save still printed the raw developer-
        // facing e.message and marked no field. Mirror baseFormPage.applyApiError on both surfaces:
        // namedProperty -> fieldError, messageWithLabels, else the refusal text, else the neutral
        // fallback - and route the load/delete paths through the same safe refusalMessageFor helper.
        assertTrue(myFormPage.contains("applyApiError") && myFormPage.contains("namedProperty"),
                "the personal form save must map a named rejection onto its property, not print e.message");
        assertTrue(myFormPage.contains("refusalMessageFor"),
                "the personal form's load/delete paths must go through the safe refusal helper, not e.message");
        assertFalse(myFormPage.contains("(e && e.message)"), "the personal form must never surface the developer-facing e.message");
        assertTrue(myForm.contains(":aria-invalid=\"fieldError === "),
                "the personal form's header controls must mark the field a rejection named");

        String partnerForm = contentOf("gen/emission/views/partner/PartnerTicket-form.html");
        String partnerFormPage = contentOf("gen/emission/js/components/pages/partner/PartnerTicketPartnerFormPage.js");
        assertTrue(partnerFormPage.contains("applyApiError") && partnerFormPage.contains("namedProperty"),
                "the partner form save must map a named rejection onto its property, not print e.message");
        assertTrue(partnerFormPage.contains("refusalMessageFor"),
                "the partner form's load/delete paths must go through the safe refusal helper, not e.message");
        assertFalse(partnerFormPage.contains("(e && e.message)"), "the partner form must never surface the developer-facing e.message");
        assertTrue(partnerForm.contains(":aria-invalid=\"fieldError === "),
                "the partner form's header controls must mark the field a rejection named");

        // The document HEADER save gets the identical treatment - the my-document class is the one
        // #7242 was filed reviewing (the line dialog got it in #7152, the header did not).
        assertTrue(myRosterPage.contains("applyApiError") && myRosterPage.contains("namedProperty"),
                "the personal document's header save must map a named rejection onto its property");
        assertTrue(myRosterPage.contains("refusalMessageFor"),
                "the personal document's load/delete/items paths must go through the safe refusal helper");
        assertFalse(myRosterPage.contains("(e && e.message)"), "the personal document must never surface the developer-facing e.message");
        assertTrue(myRosterDoc.contains(":aria-invalid=\"fieldError === "),
                "the personal document's header controls must mark the field a rejection named");

        // #7263: the checks above name four files, and the fix they guard missed the admin surface
        // #7242 listed, the personal/partner list + calendar loads, the standalone report page and the
        // task form. The rule is a property of EVERY generated page, so it is asserted over every
        // generated page: nothing under gen/ prints e.message - a 500's raw exception text - and the
        // shared apiErrors gate is the only path from a REST error body to a banner.
        List<String> emittedPages = emittedPages("gen");
        // The walk is load-bearing only if it really saw the pages: pin it to files the checks above read.
        assertTrue(
                emittedPages.contains("gen/emission/admin/index.html")
                        && emittedPages.contains("gen/emission/js/components/pages/my/ClaimMyListPage.js"),
                "the generated-page walk must cover the admin page and the SPA pages, else the rule below is vacuous: " + emittedPages);
        // #7296: `error.data.message` (a BPM task form's old .catch, and the old template-bpm
        // scaffold's alert()) is a THIRD spelling of the same defect that neither pattern below
        // matched. It does not collide with the $http shim's own `message: e && e.message` field
        // WRITE (form.js.template), which every generated form.js legitimately still carries for
        // .form code authored against the old AngularJS $http compat shape - that is a different
        // token sequence. FormIntentGenerator's own fix is unit-tested directly (no `forms:` /
        // userTask form binding exists in this fixture to exercise gen/.../forms/*/form.js) - see
        // TaskFormApiErrorTest.
        List<String> rawMessagePages = emittedPages.stream()
                                                   .filter(page -> {
                                                       String content = contentOf(page);
                                                       return content.contains("(e && e.message)") || content.contains("String(e.message")
                                                               || content.contains("error.data.message");
                                                   })
                                                   .toList();
        assertTrue(rawMessagePages.isEmpty(),
                "every generated page must route a failure through apiErrors, never print e.message: " + rawMessagePages);
        // #9182: the browser's own autofill list (the names and VAT numbers typed into earlier
        // records) has no place under a business field, so every input a person types into is
        // emitted with autocomplete="off" - on every generated page, not only the forms. Chrome's
        // address autofill ignores that, so a Harmonia text control also keeps out of its field-type
        // heuristics with role="presentation" (#9624).
        List<String> autofillInputs = emittedPages.stream()
                                                  .filter(page -> page.endsWith(".html"))
                                                  .flatMap(page -> HarmoniaAutofillIT.inputsOpenToAutofill(page, contentOf(page))
                                                                                     .stream())
                                                  .toList();
        assertTrue(autofillInputs.isEmpty(), "every generated text input must carry autocomplete=\"off\" (#9182): " + autofillInputs);
        assertTrue(
                contentOf("gen/emission/views/Claim/Claim-form.html").contains(
                        "<input autocomplete=\"off\" role=\"presentation\" x-h-input type=\"text\""),
                "the power form's text inputs must be emitted with the browser's autofill off (#9182, #9624)");
        assertTrue(myList.contains(".messages.error.loadList', 'Could not load the list.')"),
                "a failed personal list load must show the refusal text or the neutral fallback, never e.message (#7263)");
        assertTrue(partnerList.contains(".messages.error.loadList', 'Could not load the list.')"),
                "a failed partner list load must show the refusal text or the neutral fallback, never e.message (#7263)");
        assertTrue(myLeaveCalendar.contains(".messages.error.loadList', 'Could not load the list.')"),
                "a failed personal calendar load must show the refusal text or the neutral fallback, never e.message (#7263)");

        // The app-test manifest carries the personal UI-parity metadata the runner's my flow
        // drives (wave 2): the /my route, the layout family the personal page belongs to, and
        // the relation columns that must resolve to labels on the personal list.
        String testManifest = contentOf("emission.test");
        assertTrue(testManifest.contains("\"route\": \"#/my/Claim\""),
                "the manifest's personal block must carry the /my route for the UI-parity walk");
        assertTrue(testManifest.contains("\"fkColumns\"") && testManifest.contains("\"Unit\""),
                "the manifest must name the personal list's relation columns (label resolution targets)");
        assertTrue(testManifest.contains("\"layout\": \"document-chat\""),
                "a personal chat document must be flagged so the runner drives the composer round-trip");
        assertTrue(testManifest.contains("\"route\": \"#/my/Leave\""), "the calendar root's personal block must carry its /my route");
        // ...and a compare check rides in too: the sample values are per-type constants, so two dates
        // come out EQUAL and a strict comparison would have every generated app test refused with 400
        // by the very check the module just declared. The runner derives the left operand from the
        // right, which it can only do if the manifest says which fields and which operator (#7095).
        assertTrue(testManifest.contains("\"field\": \"Due\"") && testManifest.contains("\"than\": \"Date\""),
                "the manifest must carry the entity's compare checks so the sample record satisfies them");
        // ...including the literal ones (#7338): a sample value that fails the declared comparison
        // fails the generated app test just as surely, so the runner needs the literal to steer by.
        assertTrue(testManifest.contains("\"field\": \"Paid\"") && testManifest.contains("\"value\": 0"),
                "the manifest must carry a compare check's literal right-hand side too");
        // ...and the two constraints a sample record meets only by choosing its relation rows (#7545):
        // a composite unique key, whose first-row combination a seed most likely holds already, and
        // the agree checks, whose two targets must point at the same third record.
        String compactManifest = testManifest.replaceAll("\\s", "");
        assertTrue(compactManifest.contains("\"uniqueKeys\":[[\"Party\",\"Code\"]]"),
                "the manifest must carry PartyCode's composite unique key so the runner picks a free combination");
        assertTrue(
                compactManifest.contains("\"agree\":[{\"relations\":[\"Doc\",\"Entry\"],\"onProperty\":\"Status\"},"
                        + "{\"relations\":[\"Entry\",\"Storno\"],\"onProperty\":\"Status\"}]"),
                "the manifest must carry EntryLink's agree checks so the runner picks agreeing rows");

        // transitions: the server half is a controller that guards the source status + the when
        // guard (409) and flips ONLY the status column via the targeted updateProperty; the client
        // half is a custom-action contribution carrying the endpoint.
        String transition = contentOf("gen/events/emission/CancelEntryTransition.java");
        assertTrue(transition.contains("currentStatus == 1"), "transitions must emit the allowed-statuses guard");
        assertTrue(transition.contains("Calc.eval(\"Paid\", source, 6)"), "the when guard must emit a Calc comparison");
        assertTrue(transition.contains("Response.setStatus(409)"), "a failed guard must surface as 409");
        assertTrue(transition.contains("repository.updateAuthored(req.id, java.util.Map.of("),
                "the status flip must be the targeted authored write, touching only the status and audit columns");
        assertTrue(transition.contains("-transitioned\");"),
                "the -transitioned notice must ride the targeted write into the outbox, so flip and announcement commit together");
        assertFalse(transition.contains("Producer.sendToTopic"),
                "the transition must not publish beside its write - a broker outage would lose the announcement");
        String transitionExtension = contentOf("CancelEntry-transition-action.extension");
        assertTrue(transitionExtension.contains("-custom-action"),
                "the transition button must contribute to the app's custom-action extension point");

        // lifecycle: the state machine is compiled into the REPOSITORY - the one choke point every
        // status write passes through - not into the transition controllers, which would leave every
        // other writer (a REST update, a workflow setter, a glue action) free to jump anywhere.
        String docRepository = contentOf("gen/emission/data/doc/DocRepository.java");
        assertTrue(docRepository.contains("\"1>2,2>3\".split(\",\")"), "the lifecycle must emit the whole legal edge set");
        // The names ride along as INDIVIDUAL escaped literals, not as one `id=name,` join: a status
        // name is authored prose, and a comma in one shifted every entry after it while a quote broke
        // the literal the join was written into (#7295).
        assertTrue(docRepository.contains("names.put(\"1\", \"DRAFT\");") && docRepository.contains("names.put(\"3\", \"CANCELLED\");"),
                "the seeded status names must ride along so a rejection names statuses, not positional ids: " + docRepository);
        assertTrue(docRepository.contains("enforceLifecycle(entity);"), "a full-row update must be validated against the graph");
        assertTrue(docRepository.contains("enforceLifecycleMove(lifecyclePrevious, entity.Status);"),
                "a targeted write (transition button, workflow setter) must be validated against the graph too");
        assertTrue(docRepository.contains("enforceLifecycleStart(entity.Status);"),
                "with a declared init, a record must not be created mid-lifecycle");

        // stampOn (#7874): compiled into the REPOSITORY beside the lifecycle - every status write passes
        // through it, so every writer stamps, and a targeted write carries the stamp in its own statement.
        String clearanceRepository = contentOf("gen/emission/data/clearance/ClearanceRepository.java");
        assertTrue(
                clearanceRepository.contains("if (\"2\".equals(next) && !\"2\".equals(previous)) {")
                        && clearanceRepository.contains("entity.ApprovedAt = java.time.Instant.now();"),
                "an arrival into APPROVED must stamp the timestamp field: " + clearanceRepository);
        assertTrue(clearanceRepository.contains("entity.ClosedOn = java.time.LocalDate.now();"), "a date field must stamp today's date");
        assertTrue(clearanceRepository.contains("values.putAll(applyStatusStamps(stampPrevious, entity));"),
                "a targeted write (transition button, workflow setter) must carry the stamp in its own statement");
        assertTrue(clearanceRepository.contains("applyStatusStamps(null, entity);"), "a create landing in a stamped status must stamp it");
        assertFalse(docRepository.contains("applyStatusStamps"), "an entity without stampOn must carry none of it");

        // send a document by e-mail: the notify block, at two of its call sites.
        //
        // (1) On a TRANSITION - the mail goes out after the flip, with the record's own print
        // rendered to PDF and attached. The attachment must come from the generated feeder + the
        // server-side print renderer (never a hand-rolled payload), and the whole send must be
        // wrapped so a mail failure cannot fail the already-committed transition.
        String sendBill = contentOf("gen/events/emission/SendBillTransition.java");
        assertTrue(sendBill.contains("Mail.sendAsApplication("), "a transition's notify must emit the actual send call");
        // #7488: the html alternative is a second text part, every interpolated value escaped - the
        // deep link included - while the authored markup stays literal.
        assertTrue(
                sendBill.contains("htmlPart.put(\"contentType\", \"text/html\");")
                        && sendBill.contains("org.eclipse.dirigible.sdk.mail.MailTexts.html(language, ")
                        && sendBill.contains("\"recordUrl\", recordUrl"),
                "a transition's html alternative must be emitted as an escaped text/html part: " + sendBill);
        assertTrue(sendBill.contains("\"type\", \"attachment\"") && sendBill.contains("application/pdf"),
                "attach: print must emit a PDF attachment part");
        assertTrue(sendBill.contains("Print.render(\"Bill\",") && sendBill.contains("new BillPrintFeeder().feed(entity.Id)"),
                "the attachment must be the generated feeder's payload rendered by the server-side print engine");
        // #6947: there is no request here to carry Accept-Language, so the render binds the language to
        // the thread around the feeder call - otherwise the feeder's multilingual overlay resolves
        // nomenclature values in the default language while the template renders in the chosen one.
        assertTrue(sendBill.contains("User.bindLanguage(language)"),
                "the render must bind the render language to the thread so the overlay resolves values in it: " + sendBill);
        // The render language is never hardcoded: languageFrom: Person.locale loads the counterparty
        // and reads it off the record, falling back to the first entry of the tenant-resolved
        // application language set when the chain is null or blank.
        assertFalse(sendBill.contains("Print.render(\"Bill\", \"en\""),
                "the attachment language must come from the languageFrom knob, not a hardcoded literal");
        assertTrue(sendBill.contains("new gen.emission.data.person.PersonRepository().findById(entity.Person)"),
                "languageFrom must load the language source off the record's FK");
        assertTrue(sendBill.contains("attachLanguageSource.Locale"), "the language must be read off the person's locale");
        assertTrue(sendBill.contains("org.eclipse.dirigible.sdk.print.Print.defaultLanguage()"),
                "a null/blank locale must fall back to the application language set at send time");
        // fileName (#6899): the attachment's name is the authored pattern, not a hardcoded expression.
        // Every interpolated value is sanitized by the SDK (business data must not be able to produce
        // a name a file system or mail client rejects), the {A|B} operands become a first-non-blank
        // call, and the hop's own relation load is declared even though the recipient is a literal and
        // the message text never mentions it.
        assertTrue(sendBill.contains("document.put(\"fileName\", \"BILL_\" + org.eclipse.dirigible.sdk.print.FileNames.first("),
                "the attachment name must be the authored pattern, got: " + sendBill);
        assertTrue(
                sendBill.contains("FileNames.part(entity.Note)")
                        && sendBill.contains("FileNames.part((Person == null ? null : Person.Name))"),
                "both operands must be sanitized reads, got: " + sendBill);
        assertTrue(sendBill.contains("PersonEntity Person ="),
                "the pattern's relation must be declared as a load of its own, got: " + sendBill);
        assertFalse(sendBill.contains("document.put(\"fileName\", \"Bill \" + entity.Id"),
                "the pattern must replace the entity-name-plus-id default, got: " + sendBill);
        // #7023: the delivery is recorded. Both branches stamp, the FAILURE rides -notifyFailed into the
        // outbox with its own write (so the trace and its announcement commit together), and the
        // outcome travels back in the response - a fail-soft send that did not leave must not answer a
        // bare 200.
        assertTrue(sendBill.contains("stampNotifyOutcome(entity.Id, null)") && sendBill.contains("stampNotifyOutcome(entity.Id, ex)"),
                "both delivery branches must stamp the outcome, got: " + sendBill);
        assertTrue(sendBill.contains("updateProperties(id, java.util.Map.of(\"SendOutcome\", value)"),
                "the stamp must be a TARGETED write of the trace column only, got: " + sendBill);
        assertTrue(sendBill.contains("failure == null ? null : \"" + PROJECT + "-Bill-Bill-notifyFailed\""),
                "only the FAILURE may announce itself, and it must ride the write into the outbox, got: " + sendBill);
        assertTrue(sendBill.contains("\"{\\\"record\\\": \" + Json.stringify(source) + \", \\\"notify\\\": \""),
                "a transition that mails must report the delivery outcome in its response, got: " + sendBill);
        // #7369: the no-recipient branch stamps `skipped` too, so the outcome field is never empty for
        // a record the handler actually processed.
        assertTrue(sendBill.contains("stampNotifySkipped(entity.Id)"),
                "a transition whose recipient resolves to nothing must stamp `skipped`, got: " + sendBill);

        // The feeder resolves the LINE-ITEM to-one relations per row - an items-table column renders
        // {{Unit}} (the target's label, through the repository so the translation overlay applies) or
        // descends into {{Unit.Name}} - with one load per DISTINCT key, not one per row.
        String billFeeder = contentOf("gen/events/emission/BillPrintFeeder.java");
        assertTrue(billFeeder.contains("itemUnitCache"), "item relation lookups are cached per distinct key: " + billFeeder);
        assertTrue(billFeeder.contains("new gen.emission.data.settings.UnitRepository().findById(item.Unit)"),
                "the item's Unit is loaded through its generated repository");
        assertTrue(billFeeder.contains("itemUnitMap.put(\"__label\", itemUnit.Name)"),
                "the item relation map carries the __label the binder renders for a bare {{Unit}}");
        assertTrue(billFeeder.contains("im.put(\"Unit\", itemUnitMap)"), "the map is hung under the relation's own key on the row");
        assertTrue(sendBill.contains("catch (Exception"), "a transition's mail must be fail-soft - the status flip has already committed");
        // {recordUrl}: the notification carries the link back to the record, and the ROUTE is composed
        // in the template - the only layer that knows it. This is also the compile proof: an
        // undeclared local would fail the whole client-Java batch, taking every REST assertion below
        // with it.
        assertTrue(sendBill.contains("\"/services/web/emission-test/gen/emission/index.html#/Bill/\" + entity.Id"),
                "the transition's mail must compose the record's deep link from the project, gen folder, entity and key");

        // (2) On a PROCESS STEP - a JavaDelegate whose work IS the message: it re-loads the trigger
        // record through the generated repository, resolves the recipient, and sends. The BPMN must
        // bind THAT class (a mismatch silently leaves the step calling a non-existent custom stub),
        // and no custom/ stub may be scaffolded for it.
        String billSend = contentOf("gen/events/emission/BillFlowMailBillSend.java");
        assertTrue(billSend.contains("implements JavaDelegate"), "a sending step must emit a JavaDelegate");
        assertTrue(billSend.contains("htmlPart.put(\"contentType\", \"text/html\");")
                && billSend.contains("org.eclipse.dirigible.sdk.mail.MailTexts.html(language, ") && billSend.contains("entity.Amount"),
                "a sending step's html alternative must be emitted as an escaped text/html part (#7488): " + billSend);
        assertTrue(billSend.contains("new BillRepository().findById("),
                "the sender must re-load the trigger record through its generated repository");
        // The recipient is a one-hop relation.field, so the related record must be loaded by FK
        // before its address can be read (the same mechanism a notification's recipient uses).
        assertTrue(billSend.contains("new PersonRepository().findById(entity.Person)"),
                "a one-hop recipient must load the related record by FK before reading the address");
        assertTrue(billSend.contains("(Person == null ? null : Person.Email)"),
                "the recipient expression must be null-safe on an unset relation");
        assertTrue(billSend.contains("Mail.sendAsApplication("), "the sender must emit the actual send call");
        assertTrue(billSend.contains("no recipient"), "a record with nobody to mail must be a logged no-op, not a failure");
        // attach: { report, bind } (#6931) - the report runs through its OWN generated repository,
        // which lives in the report's gen folder rather than this one, and each declared parameter is
        // bound from the record the message is about. This is also the compile proof for the branch:
        // a wrong package or an undeclared local would fail the whole client-Java batch.
        assertTrue(billSend.contains("new gen.claimsbyunit.data.reports.ClaimsByUnitRepository()"),
                "the report render must go through the report's own generated repository, got: " + billSend);
        assertTrue(
                billSend.contains("reportFilter.put(\"minTotal\", reportValue(entity.Amount))")
                        && billSend.contains("reportFilter.put(\"note\", reportValue(entity.Note))"),
                "each bound parameter must read the record the message is about, got: " + billSend);
        assertTrue(billSend.contains("reportData.put(\"items\", new gen.claimsbyunit.data.reports.ClaimsByUnitRepository()"),
                "the report's rows are the print payload's items, got: " + billSend);
        assertTrue(billSend.contains("Print.render(\"ClaimsByUnit\""),
                "the render must resolve the REPORT's print template by the report's name, got: " + billSend);
        // #6947: the report query's :language overlay reads the thread language, so the render binds it
        // around the report findAll + render (no request here to carry Accept-Language).
        assertTrue(billSend.contains("User.bindLanguage(language)"),
                "the report render must bind the render language to the thread so its :language overlay resolves in it: " + billSend);
        // The bound values double as the rendered header, so the PDF states which slice it is.
        assertTrue(billSend.contains("reportData.put(\"document\", reportFilter)"),
                "the bound parameters must be the rendered document context, got: " + billSend);
        // The scaffold the render resolves through, seeded under doc/ for the CMS - written for the
        // report something MAILS, and binding the aliases that report's own query SELECTs.
        String reportTemplate = contentOf("doc/Templates/ClaimsByUnit/Print/en/standard.print");
        assertTrue(reportTemplate.contains("<table source=\"items\">"), "the report template must bind the rows as its table");
        assertTrue(reportTemplate.contains("{{Count}}"), "the template must bind the report's own column alias, got: " + reportTemplate);
        assertTrue(reportTemplate.contains("{{document.minTotal}}") && reportTemplate.contains("{{document.note}}"),
                "the bound parameters must be the template's header, got: " + reportTemplate);
        // The issuer's logo slot (#7024): one shared content-store path, resolved and inlined at render
        // time, printing nothing until a tenant uploads a file there.
        assertTrue(reportTemplate.contains("<image src=\"Templates/Print/logo.png\" width=\"120\"/>"),
                "a mailed report carries the issuer's logo slot, got: " + reportTemplate);
        String billBpmn = contentOf("BillFlow.bpmn");
        assertTrue(billBpmn.contains("gen.events.emission.BillFlowMailBillSend"),
                "the BPMN service task must bind the generated sender delegate");

        // (3) The FAN-OUT mirror - one document, many recipients (#6717). The rows are only the
        // recipient list, so the recipient still resolves against the ROW while the attachment is the
        // ANCHOR record's, rendered ONCE outside the loop and handed to every message.
        String shareBill = contentOf("gen/events/emission/BillFlowShareBillSend.java");
        assertTrue(shareBill.contains("org.eclipse.dirigible.sdk.mail.MailTexts.html(language, ") && shareBill.contains("source.Note"),
                "a fan-out's html alternative must read the anchor through the record scope, escaped (#7488): " + shareBill);
        assertTrue(shareBill.contains("Map document = rows.isEmpty() ? null : renderDocument(source, language);"),
                "a recordPrint fan-out must render the document once, before the loop - and not at all with no recipients");
        assertTrue(
                shareBill.contains("private Map renderDocument(BillEntity source, String language)")
                        && shareBill.contains("new BillPrintFeeder().feed(source.Id)"),
                "the rendered document must be the ANCHOR record's, fed with the anchor's key: " + shareBill);
        assertEquals(1, shareBill.split("Print\\.render\\(", -1).length - 1,
                "one document for the whole fan-out means exactly one render call");
        // #6947: the once-before-the-loop render binds the language to the thread so the feeder overlay
        // resolves nomenclature values in the render language (no request here to carry Accept-Language).
        assertTrue(shareBill.contains("User.bindLanguage(language)"),
                "the fan-out's single render must bind the render language to the thread for the overlay: " + shareBill);
        assertTrue(shareBill.contains("private boolean send(BillEntity source, BillRecipientEntity entity, Map document, String language)"),
                "the per-row send must take the anchor (a placeholder quotes it), the rendered document and its language (#8787)");
        assertTrue(shareBill.contains("(Person == null ? null : Person.Email)"),
                "the recipient must still resolve against the ROW - the rows ARE the recipient list");
        // #8787: every row's subject is the catalog's, resolved in the document's language, with the
        // anchor's field passed as the parameter its {record.<field>} placeholder names.
        assertTrue(
                shareBill.contains("MailTexts.text(language, \"emission-test:emission-model.mail.steps.BillFlow.shareBill.subject\","
                        + " \"Bill {record.note}\", \"record.note\", source.Note)"),
                "a {record.<field>} placeholder must read the anchor record, not the row: " + shareBill);
        // The deep link follows the SAME scoping rule as every other bare path: it links the ROW the
        // message is about, not the anchor whose document rides along.
        assertTrue(shareBill.contains("\"/services/web/emission-test/gen/emission/index.html#/BillRecipient/\" + entity.Id"),
                "a fan-out's {recordUrl} must link the ROW, not the anchor record: " + shareBill);
        assertTrue(billBpmn.contains("gen.events.emission.BillFlowShareBillSend"),
                "the BPMN service task must bind the generated fan-out sender delegate too");
        assertFalse(repository.getResource(PROJECT_PATH + "/custom/MailBill.java")
                              .exists(),
                "a notify serviceTask must NOT also scaffold a custom stub (it would never be invoked)");

        // postings reverses: the reversal handler negates the sibling's amount expressions on the
        // SAME side, locates the original through the empty storno link (fail-soft skip when none)
        // and stamps the link; the sibling's idempotency guard symmetrically excludes linked rows.
        String stornoPosting = contentOf("gen/events/emission/DocStornoPosting.java");
        assertTrue(stornoPosting.contains("Calc.eval(\"-(Amount)\", source, 2)"),
                "the reversal must negate the sibling's amount expression on the same side");
        assertTrue(stornoPosting.contains("nothing to reverse"), "the reversal must skip fail-soft when the source was never posted");
        assertTrue(stornoPosting.contains("target.Storno = original.Id;"), "the reversal must stamp the storno link to the original");
        String basePosting = contentOf("gen/events/emission/DocPostingPosting.java");
        assertTrue(basePosting.contains("candidate.Storno == null"), "the reversed posting's idempotency guard must exclude reversal rows");
        // #7071: the second occurrence of the moment (an amended, re-issued source) rewrites the post
        // it already made instead of reading it as "already posted" - so the comparison covers every
        // cell the rows assign, the FK dimension included.
        assertTrue(basePosting.contains("same(stored.Party, derived.Party)"),
                "an existing post must be compared cell by cell against what the source derives now");
        // #7131: a compared column carrying a default is compared over the value as it will be STORED -
        // the credit row assigns no Weight, and the insert fills it with the authored 0, so comparing
        // the stored 0 against the derived null would read every redelivery as an amendment.
        assertTrue(basePosting.contains("same(stored.Weight, derived.Weight, new java.math.BigDecimal(\"0\"))"),
                "a defaulted column must be compared against the default the insert would fill it with");
        // ...and the helper that comparison calls must be EMITTED with it. It is emitted only where it
        // is used, and the flag saying so was never bound onto the template context, so every model
        // that reached this branch generated a handler calling a method nobody wrote (#7177).
        assertTrue(basePosting.contains("private static boolean same(Object stored, Object derived, Object derivedDefault)"),
                "the default-aware comparison helper must be emitted wherever the comparison calls it");
        assertTrue(basePosting.contains("targetRepository.update(target) : targetRepository.save(target)"),
                "a diverging post must be rewritten in place, never doubled");
        // #7132: and every write of that rewrite is ONE transaction. A refused line (a validation, a
        // constraint) must leave the previous post standing - a header with a partial line set has no
        // second event to self-heal from, so it is worse than the stale but balanced post it replaced.
        // Asserted by POSITION: the delete of the stale rows and the header write must both sit inside
        // the block, which a mere "the file mentions UnitOfWork" check would not tell apart.
        int unitOfWork = basePosting.indexOf("UnitOfWork.run(() -> {");
        assertTrue(unitOfWork > 0, "the posting's write phase must run in a UnitOfWork");
        assertTrue(basePosting.indexOf("itemsRepository.delete(stale)") > unitOfWork,
                "the stale rows a rewrite replaces must be deleted inside the unit of work, not before it");
        assertTrue(basePosting.indexOf("targetRepository.update(target)") > unitOfWork,
                "the header write must run inside the unit of work");
        assertTrue(basePosting.indexOf("itemsRepository.save(item)") > unitOfWork,
                "the derived lines must be written inside the unit of work");
        // #7177: the header expressions are hoisted into locals so the comparison and the assignment
        // read one evaluation - but they must be evaluated only once a write is actually possible. Every
        // return above the lookup (the status guard, a missing rule row, a reversal with nothing to
        // reverse) leaves without writing, and a map: expression with a cost or a side effect must not
        // run for those. Asserted by POSITION, the only thing that distinguishes the two orders.
        int relatedTargets = basePosting.indexOf("relatedTargets =\n");
        assertTrue(relatedTargets > 0, "the posting must look its existing post up by the back-reference");
        assertTrue(basePosting.indexOf("var header1 =") > relatedTargets,
                "the hoisted header locals must be evaluated after the lookup, not before every early return");
        assertTrue(basePosting.contains("-Doc-transitioned"), "a status-triggered posting must bind the -transitioned topic");
        // source-FK copy (#6533): a to-one relation item cell copies the source FK verbatim onto the
        // line - no Calc, no negation, and it must carry through UNCHANGED onto the reversal line.
        assertTrue(basePosting.contains("item.Party = source.Party;"),
                "a to-one relation item cell must copy the source FK onto the posted line");
        assertTrue(!basePosting.contains("Calc.eval(\"Party\""), "the FK copy must not go through Calc");
        assertTrue(stornoPosting.contains("item.Party = source.Party;"),
                "the reversal must carry the copied source FK dimension UNCHANGED (not negated)");

        // postings onCreate (#6421): a source with no status lifecycle posts on its INSERT - the
        // handler binds the source's bare create topic (creates publish unsuffixed) and carries no
        // status guard.
        String createPosting = contentOf("gen/events/emission/PaymentPostingPosting.java");
        assertTrue(createPosting.contains("-Payment\";"), "an onCreate posting must bind the source's bare create topic");
        // Anchored on the destination()'s return literal, like the positive assertion above: what must
        // not happen is BINDING the status channel, and a whole-file scan also trips on any prose that
        // happens to name it.
        assertTrue(!createPosting.contains("-transitioned\";"), "an onCreate posting must not bind the -transitioned topic");
        assertTrue(!createPosting.contains("source.Status"), "an onCreate posting without a when guard must not emit a status guard");
        assertTrue(createPosting.contains("target.Payment = source.Id;"), "the onCreate posting must stamp its back-reference");

        // conditional dependsOn (#6358): the item register carries the classifier metadata (the
        // header-started by-path, the fetch URL, the cases map, the default) and the document page
        // carries the resolver that picks the copied property at runtime.
        String lineRegister = contentOf("gen/emission/js/components/pages/Entry/EntryLine.detail.js");
        assertTrue(lineRegister.contains("valueBy: { path: 'Entry.Account.Name', header: true,"),
                "the conditional dependsOn must emit the header-started classifier path");
        assertTrue(lineRegister.contains("cases: {\"Assets\":\"PackPrice\",\"Cash\":\"UnitPrice\"}"),
                "the conditional dependsOn must emit the cases map as a JS literal");
        assertTrue(lineRegister.contains("deflt: 'UnitPrice'"), "the conditional dependsOn must emit the no-match default");
        // The resolver ships with every generated document page (Ticket is the fixture's document).
        assertTrue(contentOf("gen/emission/js/components/pages/Ticket/TicketDocumentPage.js").contains("resolveDependsOnSource"),
                "the document page must carry the conditional dependsOn classifier resolver");

        // label: the repository recomputes the stored display Name on every write path.
        String claimRepository = contentOf("gen/emission/data/claim/ClaimRepository.java");
        assertTrue(claimRepository.contains("computeName"), "label must emit the display-name computation into the repository");
        assertTrue(claimRepository.contains("related.Name"),
                "a one-hop label token must load the related record and read its display property");
        // A month field is a YYYY-MM String (not a TemporalAccessor), so a |format label token
        // must parse it back to a temporal - otherwise the label degrades to the raw "2026-07".
        assertTrue(claimRepository.contains("YearMonth.parse"),
                "a |format token on a month field must parse the YYYY-MM string back to a temporal");
        // Every authored string the generated Java writes into a string literal is ESCAPED on the way
        // in (#7295, the #7241/#7154 class): a label's literal segments here, the field description
        // the entity's @Documentation carries, the series a number is allocated from, the seeded
        // status names a lifecycle refusal quotes, a setter's written value and a report parameter's
        // bound fallback. The module javac's as a whole, so an unescaped one of them fails EVERY
        // generated class - these assertions say which value each site wrote, not merely that it did.
        assertTrue(claimRepository.contains("label.append(\"the \\\"\");"),
                "a label's literal segment must reach computeName escaped: " + claimRepository);
        assertTrue(contentOf("gen/emission/data/claim/ClaimEntity.java").contains("@Documentation(\"The claim's \\\"short\\\" note\")"),
                "an authored field description must reach @Documentation escaped");
        assertTrue(contentOf("gen/events/emission/ShipmentFlowDispatch.java").contains("\"DISPATCHED \\\"in full\\\"\""),
                "a setField value must reach the setter delegate escaped");
        String claimNotesRepository = contentOf("gen/claimnotes/data/reports/ClaimNotesRepository.java");
        assertTrue(claimNotesRepository.contains(
                "value(filter, \"search\", \"CHARACTER VARYING\", label(\"Search\", \"paramSearch\"), \"O'Neil \\\"the\\\" note\")"),
                "an authored report parameter initial must be bound escaped: " + claimNotesRepository);

        // A workflow setter/writer targeted write keeps the stored display Name current: the label
        // repository OVERRIDES updateProperties to recompute it on that path too.
        assertTrue(claimRepository.contains("public int updateProperties(") && claimRepository.contains("computeName(entity)"),
                "a label entity must recompute its display Name on the targeted updateProperties write path");

        // The dead-Create family: a user-entered document title must be an editable input on the
        // document page, and a required-with-init property must not be demanded by any validation
        // layer (the DB default guarantees the value). Both halves shipped silently broken once:
        // the title rendered only as the isEdit/isPreview header span, so client validation failed
        // on a field the layout never rendered and the Create button looked dead.
        String voucherView = contentOf("gen/emission/views/Voucher/Voucher-document.html");
        assertTrue(voucherView.contains("x-model=\"form.RefNumber\""),
                "a user-entered documentTitle (no number series) must render an editable input on the document page");
        String voucherController = contentOf("gen/emission/api/voucher/VoucherController.java");
        assertTrue(java.util.regex.Pattern.compile("FieldRefusals\\.required\\([^;]*\"RefNumber\"")
                                          .matcher(voucherController)
                                          .find(),
                "a plain required field keeps its REST create validation");
        assertFalse(java.util.regex.Pattern.compile("FieldRefusals\\.required\\([^;]*\"Status\"")
                                           .matcher(voucherController)
                                           .find(),
                "required + init must not demand the payload value - the DB default guarantees it");
        String voucherPage = contentOf("gen/emission/js/components/pages/Voucher/VoucherDocumentPage.js");
        assertTrue(voucherPage.contains("RefNumber: [{ rule: 'required'"), "the client schema keeps required for the user-entered title");
        assertFalse(voucherPage.contains("Status: [{ rule: 'required'"), "the client schema must not require a defaulted (init:) property");

        // The ADMINISTRATION surface: one plain page per MODULE listing EVERY non-projection,
        // non-report entity (the low-level ones the business UIs hide included), registered on the
        // disjoint application-admin-perspectives point. This is the level above the Database
        // perspective - what an administrator corrects data through.
        String adminPage = contentOf("gen/emission/admin/index.html");
        assertTrue(adminPage.contains("window.AdminConfig"), "the admin surface must bake its entity metadata into the page");
        assertTrue(adminPage.contains("\"name\":\"Snapshot\""),
                "the admin surface must list the low-level append-only entity the business UI hides");
        assertTrue(adminPage.contains("\"name\":\"EntryLine\""),
                "the admin surface must list composition children as first-class entities");
        assertFalse(adminPage.contains("\"name\":\"Company\""),
                "a cross-model PROJECTION is rendered by its OWNER module, never duplicated here");
        // A relation is a combobox over the same lookup controller the business dropdowns use - a raw
        // foreign-key id input is how an administrator corrupts data.
        assertTrue(adminPage.contains("\"lookup\":{\"url\":"), "a relation column must carry its lookup URL for the combobox");
        assertTrue(adminPage.contains("loadLookups"), "the admin page must resolve relation ids to labels");
        assertTrue(adminPage.contains("\"readonly\":true"), "identity/calculated/audit columns must be marked read-only");
        // The admin banner quotes the server's text only for a 400/409 refusal, through the shared gate
        // the page loads for that purpose - a 500's exception text goes to the console, not the screen
        // (#7151, #7263).
        assertTrue(adminPage.contains("shell/js/services/apiError.js"), "the admin page must load the shared refusal gate");
        assertTrue(adminPage.contains("App.services.apiErrors.refusalMessageFor("),
                "the admin banner must go through the shared refusal gate, never the raw response text");
        assertFalse(adminPage.contains("String(e.message"), "the admin surface must never print the developer-facing e.message");
        String adminPerspective = contentOf("gen/emission/perspectives/admin/perspective.json");
        assertTrue(adminPerspective.contains("\"kind\": \"ADMIN\""), "the admin perspective must declare the ADMIN kind");
        assertFalse(adminPerspective.contains("groupId"), "an admin perspective must not bake in the shell's navigation group id (#6646)");
        assertTrue(contentOf("gen/emission/perspectives/admin/perspective.extension").contains("application-admin-perspectives"),
                "the admin perspective must register on the admin extension point (never the application/my/partner ones)");

        // generates computed item lines (#6555): the create-from controller builds ONE synthetic
        // VoucherLine whose cells are expressions over the loaded `source` Slip - a Calc amount rounded
        // to the target field's scale, a {} interpolated string, and a null-safe Calc `when` guard -
        // then re-points it at the saved Voucher through the target repository. The Calc import proves
        // the numeric-expression path is wired.
        String generate = contentOf("gen/events/emission/VoucherFromSlipGenerate.java");
        assertTrue(generate.contains("import org.eclipse.dirigible.sdk.utils.Calc;"),
                "a computed item line must import Calc for its numeric expressions");
        assertTrue(generate.contains("Calc.eval(\"Total * 2\", source, 2)"),
                "a numeric item-line cell must emit a Calc expression over the source, rounded to the target scale");
        // #9697: a {field} string cell is a catalog message of its line, written in the application's
        // language with the source value as its named parameter.
        assertTrue(
                generate.contains(
                        "org.eclipse.dirigible.sdk.db.CheckMessages.messageIn(org.eclipse.dirigible.sdk.print.Print.defaultLanguage(), ")
                        && generate.contains(".lines.1.note\", \"Slip {label}\", \"label\", source.Label)"),
                "a {field} string item-line cell must emit a catalog message over the source: " + generate);
        assertTrue(generate.contains("Calc.eval(\"Total\", source, 6).compareTo(new java.math.BigDecimal(\"0\")) != 0"),
                "an item-line when cell must emit a null-safe Calc row guard");
        assertTrue(generate.contains("VoucherLineEntity item") && generate.contains("item.Voucher = saved.Id;"),
                "the computed line must write into the auto-resolved target items child and re-point it at the saved master");

        // A one-hop `relation.field` map source: the create-from loads the Slip's status row ONCE by the
        // foreign key and copies the NAME off it - a snapshot, where holding the relation would read
        // today's value. Both anchors are code the explanatory comments cannot stand in for: the load
        // call and the guarded read, rather than the field name (which the comments carry too).
        assertTrue(generate.contains("Repository().findById(source.Status)"),
                "a one-hop map source must load the related row by the source's own foreign key");
        assertTrue(generate.contains("target.SlipStatusName = (Status == null ? null : Status.Name);"),
                "the hop must be read off the loaded row through a null guard, so a null relation is an empty value");
        // The load sits AFTER the at-most-once guard: an event redelivery that finds the voucher already
        // minted must cost no extra query at all.
        assertTrue(generate.indexOf("VoucherEntity candidate : existing") < generate.indexOf("Repository().findById(source.Status)"),
                "the one-hop load must follow the at-most-once guard, not precede it");

        // generates event: (#6711): the create-from also runs by itself. The listener binds the SOURCE's
        // -transitioned topic (the channel every status write publishes), guards on the status, and
        // delegates to the SAME create-from the button calls - it must not carry a mapping of its own, or
        // the two triggers would drift. `button: true` keeps the endpoint as the second trigger.
        String generateOnEvent = contentOf("gen/events/emission/VoucherFromSlipGenerateOnEvent.java");
        assertTrue(generateOnEvent.contains("implements MessageHandler"), "the event-driven create-from must be a message handler");
        assertTrue(generateOnEvent.contains("-Slip-transitioned"),
                "an onTransition create-from must bind the source's -transitioned topic");
        assertTrue(generateOnEvent.contains("!(source.Status != null && source.Status == 2)"),
                "the listener must guard on the status the seeded name resolved to");
        assertTrue(generateOnEvent.contains("new VoucherFromSlipGenerate().create("),
                "the listener must delegate to the create-from rather than re-implement the mapping");
        assertFalse(generateOnEvent.contains("VoucherLineEntity"), "the listener must carry no mapping of its own");
        assertTrue(generate.contains("@Post(\"/run\")"), "button: true must keep the endpoint alongside the event trigger");
        // The at-most-once guard lives in the create-from, so BOTH triggers get it - and it is
        // state-aware (#6814): a voucher retired into a stage the seeds classify `cancelled`/`void` is
        // stepped over, so voiding it releases the slip's slot instead of consuming it forever.
        assertTrue(generate.contains(".eq(\"Slip\", sourceId)") && generate.contains("VoucherEntity candidate : existing"),
                "an event-driven create-from must return the document already back-referencing the source");
        assertTrue(generate.contains("if (candidate.Status == null || !(candidate.Status == 3)) {"),
                "the guard must step over a target whose status stage is cancelled/void, and only over those");

        // The MIRROR items form's source-row rule (#7091): the rule is pushed into the very Criteria
        // that already selects the source's item rows by their master foreign key, so an unqualified
        // row is never loaded - and the empty result is refused rather than committed as a header with
        // no lines. The moment is evaluated at each run, not baked at generation.
        String billFromStay = contentOf("gen/events/emission/BillFromStayGenerate.java");
        assertTrue(billFromStay.contains(".le(\"Day\", java.time.LocalDate.now())"),
                "the source-row rule must narrow the item query itself, with the moment evaluated per run");
        assertTrue(billFromStay.contains("StayNightEntity srcItem : qualifying"),
                "the clone loop must read the narrowed result, not the whole child set");
        assertTrue(billFromStay.contains("GenerateRefusals.noItemQualifies("),
                "a rule that qualifies no row must refuse rather than commit a header with no lines");
        assertFalse(billFromStay.contains("java.util.List<Object> unqualified"),
                "without refuse: an unqualified row is simply left out, so no second query collects them");
        // The other reading: the refusal names the rows, so the caller knows which of a hundred lines
        // to go and fix - the whole question they have.
        String checkedBillFromStay = contentOf("gen/events/emission/CheckedBillFromStayGenerate.java");
        assertTrue(
                checkedBillFromStay.contains("GenerateRefusals.itemsRefused(")
                        && checkedBillFromStay.contains("\"Stay night carries no \\\"amount\\\"\"")
                        && checkedBillFromStay.contains("unqualified);"),
                "refuse: must throw the authored message carrying the keys of the offending rows");
        // ...and both refusals are decided BEFORE the header is saved (#7224). The target's save
        // records the History create entry outside the unit of work (the document number too, before
        // #8113), so a refusal fired after it took the header back and left a spent number and a trail
        // row for a document that never existed - once per click.
        int billHeaderSave = billFromStay.indexOf("BillRepository().save(target)");
        assertTrue(billHeaderSave > 0 && billFromStay.indexOf("GenerateRefusals.noItemQualifies(") < billHeaderSave,
                "the source-row rule must refuse before the header is saved, got: " + billFromStay);
        int checkedBillHeaderSave = checkedBillFromStay.indexOf("BillRepository().save(target)");
        assertTrue(checkedBillHeaderSave > 0 && checkedBillFromStay.indexOf("Stay night carries no \\\"amount\\\"") < checkedBillHeaderSave,
                "refuse: must fire before the header is saved, got: " + checkedBillFromStay);

        // generates on the step axis + mode: append (#6800): the listener binds the step-scoped topic
        // the generated emitter publishes the trigger entity on (NOT a lifecycle topic), and the
        // appending create-from renders WITHOUT the existing-target lookup - while its at-most-once
        // sibling on the same moment keeps it. The emitter itself exists because a create-from asked
        // for that moment, with no notification or integration bound to it.
        String logSettleOnEvent = contentOf("gen/events/emission/LogSettleGenerateOnEvent.java");
        assertTrue(logSettleOnEvent.contains("-Shipment-step-ShipmentFlow-settle-completed"),
                "a step-bound create-from must bind the step-scoped topic of the trigger entity");
        assertTrue(
                contentOf("gen/events/emission/LogDispatchGenerateOnEvent.java").contains("-Shipment-step-ShipmentFlow-dispatch-reached"),
                "onStepReached must bind the reached moment's topic");
        String logSettleGenerate = contentOf("gen/events/emission/LogSettleGenerate.java");
        assertFalse(logSettleGenerate.contains(".eq(\"Shipment\", sourceId)"),
                "mode: append must drop the existing-target lookup - every event appends a row");
        assertTrue(logSettleGenerate.contains("target.Step = \"settle\";"),
                "the appended row must still be built by the whole create-from (map + defaults)");
        assertTrue(contentOf("gen/events/emission/SummaryFromShipmentGenerate.java").contains(".eq(\"Shipment\", sourceId)"),
                "the default cardinality must keep the at-most-once lookup");
        assertTrue(contentOf("gen/events/emission/ShipmentFlowSettleCompleted.java").contains("implements JavaDelegate"),
                "a create-from asking for a step moment must get that moment's emitter, even as its only consumer");

        // resolves (#6712): the lookup persists its outcome with a TARGETED write, and when that write
        // routes the record by status it announces the transition by handing the "-transitioned" topic
        // to the routing write itself - flip and announcement commit together through the outbox.
        // Without an announcement the automatic path wrote the status and told nobody, while a
        // transitions: button on the same entity worked: the primary path silently dead, the fallback
        // fine. The consumers are bound to "-transitioned" (see the create-from above), so that is the
        // channel the write must carry.
        String resolve = contentOf("gen/events/emission/AssignInspectorResolve.java");
        assertTrue(resolve.contains("updateProperties("), "the lookup must persist its outcome as one targeted write");
        assertTrue(resolve.contains("-Patrol-transitioned\");"),
                "a resolve that routes the record by status must carry the record's -transitioned topic on the routing write, "
                        + "or nothing bound to onTransition can ever observe an automatic resolution");
        assertFalse(resolve.contains("Producer.sendToTopic"),
                "the resolve must not publish beside its writes - a broker outage would lose the announcement");
        // Guarded on a status having been written: a lookup that only filled the relation (or found
        // nothing) transitioned nothing, and must not announce one.
        assertTrue(resolve.indexOf("if (status != null)") < resolve.indexOf("-Patrol-transitioned\");"),
                "the announcing write must sit under the status guard, so a lookup that wrote no status announces no transition");
        String reportOnEvent = contentOf("gen/events/emission/ReportFromPatrolGenerateOnEvent.java");
        assertTrue(reportOnEvent.contains("-Patrol-transitioned"),
                "the create-from driven by the lookup must listen on the very topic the lookup publishes");

        // generates prompt (#6685): the prompted controller takes a values map, enforces the
        // required input with a 400, and converts each posted value to the target field's Java type
        // (decimal -> BigDecimal). The action descriptor carries the prompt so the customActions
        // store opens the input dialog instead of the plain confirm.
        String promptedGenerate = contentOf("gen/events/emission/AddVoucherLineGenerate.java");
        assertTrue(promptedGenerate.contains("public java.util.Map<String, Object> values;"),
                "a prompted create-from must accept the declared inputs in the posted body");
        assertTrue(promptedGenerate.contains("FieldRefusals.required(REFUSAL_CATALOG, \"Amount\""),
                "a missing required prompt input must answer 400, naming the input, before anything is written");
        assertTrue(promptedGenerate.contains("FieldValues.read(raw, java.math.BigDecimal.class, \"Amount\")"),
                "a decimal prompt input must convert to the generated entity's BigDecimal field, refusing another type (#9009)");
        String promptedDescriptor = contentOf("add-voucher-line-generate-action.json");
        assertTrue(promptedDescriptor.contains("\"prompt\"") && promptedDescriptor.contains("\"promptEntity\": \"VoucherLine\""),
                "the action descriptor must carry the prompt and the target entity for the dialog's metadata lookup");
        assertTrue(promptedDescriptor.contains("\"name\": \"Amount\""),
                "prompt entries must carry the PascalCase property names the detail registration uses");

        // step resilience (#6762): the declared retry becomes a failed-job retry cycle on the
        // delegate task (R<count+1> - the R number counts TOTAL attempts), onError an error boundary
        // catching the INTENT_STEP_FAILED error the runtime conversion raises for the final failed
        // attempt, clearAfter an end-listener removing the produced secret, and the {error} setter a
        // read of the published failure-message variable.
        String provisionBpmn = contentOf("ProvisionFlow.bpmn");
        assertTrue(provisionBpmn.contains("<flowable:failedJobRetryTimeCycle>R3/PT2S</flowable:failedJobRetryTimeCycle>"),
                "retry count: 2 must emit an R3 failed-job retry cycle on the flaky delegate task");
        assertTrue(provisionBpmn.contains("<flowable:failedJobRetryTimeCycle>R2/PT2S</flowable:failedJobRetryTimeCycle>"),
                "retry count: 1 must emit an R2 failed-job retry cycle on the doomed delegate task");
        assertTrue(
                provisionBpmn.contains("errorCode=\"INTENT_STEP_FAILED\"")
                        && provisionBpmn.contains(
                                "<boundaryEvent id=\"flakyCallError\" attachedToRef=\"flakyCall\" cancelActivity=\"true\">")
                        && provisionBpmn.contains("sourceRef=\"doomedCallError\" targetRef=\"recordFailure\""),
                "onError must emit the intent error definition, a cancelling boundary per step and the routed flow");
        assertTrue(provisionBpmn.contains("${execution.removeVariable('apiKey')}"),
                "clearAfter must emit the end-listener removing the produced secret from the instance data");
        // #8009: a `call:` naming a Java source binds the class the way `delegate:` does - never a
        // JavaScript task, which would need the JavaScript engine for that one step.
        assertTrue(
                provisionBpmn.contains("<serviceTask id=\"storeKey\" name=\"Store Key\"")
                        && provisionBpmn.contains("flowable:class=\"custom.ProvisionKeyWriter\""),
                "a Java call must bind its class through flowable:class, as a delegate does");
        assertFalse(provisionBpmn.contains("${JSTask}"), "a Java call must never emit a JavaScript task");
        String failureSetter = contentOf("gen/events/emission/ProvisionFlowRecordFailure.java");
        assertTrue(failureSetter.contains("execution.getVariable(\"__errorMessage\")"),
                "the {error} setter must read the failure message the conversion published");

        // #7056: the send is the second shape step resilience applies to, and it is emitted on the
        // ${JavaTask} delegate-expression path - so its cycle has to share the extensionElements block
        // with the handler field, and the boundary machinery has to treat it like any other step.
        int send = provisionBpmn.indexOf("<serviceTask id=\"notifyOwner\"");
        int sendHandler = provisionBpmn.indexOf("ProvisionFlowNotifyOwnerSend");
        int sendCycle = provisionBpmn.indexOf("R2/PT1S");
        assertTrue(send >= 0 && send < sendHandler && sendHandler < sendCycle && sendCycle < provisionBpmn.indexOf("<userTask id=\"hold\""),
                "the send's retry cycle must ride its own element, after the handler field the dispatcher reads");
        assertTrue(provisionBpmn.contains("<serviceTask id=\"notifyOwner\" name=\"Notify Owner\" flowable:async=\"true\""),
                "the send must keep its async boundary - a retry cycle only re-runs an async job");
        assertTrue(
                provisionBpmn.contains("<boundaryEvent id=\"notifyOwnerError\" attachedToRef=\"notifyOwner\" cancelActivity=\"true\">")
                        && provisionBpmn.contains("sourceRef=\"notifyOwnerError\" targetRef=\"recordSendFailure\""),
                "the send must carry its own cancelling boundary, routed like a delegate's");
        String sendCode = contentOf("gen/events/emission/ProvisionFlowNotifyOwnerSend.java");
        assertTrue(sendCode.contains("process: \" + ex.getMessage()"),
                "the send's failure must name its cause - that message is what the error route records via {error}");
    }

    /**
     * {@code history: true} - the shadow trail, across every layer it has to reach: the schema's
     * sibling table, the repository's append on each write path (with the user/system attribution), the
     * read-only endpoint, the panel on the record's form, and the two interactions the keyword had to
     * specify - the audit columns stay out of the tracked set, and a surface that hides a sensitive
     * field is offered no history endpoint at all.
     */
    private void assertHistoryEmission(String schema, String entryRepository) {
        assertTrue(schema.contains("EMISSION_ENTRY_HISTORY") && schema.contains("EMISSION_CLAIM_HISTORY"),
                "history: true must emit the sibling _HISTORY shadow table into the schema");
        assertTrue(
                schema.contains("\"name\": \"OldValue\"") && schema.contains("\"name\": \"NewValue\"")
                        && schema.contains("\"name\": \"Source\""),
                "the shadow table must carry the delta, the actor and the write's source");

        // Every write path appends, and the SOURCE is what separates an edit somebody made from a
        // total the application recomputed. A repository that recorded only user writes would leave a
        // record silently changing between two entries in its own trail.
        assertTrue(
                entryRepository.contains("History.recordCreate(") && entryRepository.contains("History.recordUpdate(")
                        && entryRepository.contains("History.recordDelete("),
                "history: true must append on the create, update and delete paths");
        assertTrue(entryRepository.contains("History.USER") && entryRepository.contains("History.SYSTEM"),
                "the trail must attribute user writes and system writes differently");
        assertTrue(entryRepository.contains("findBaseById(entity.Id)"),
                "the before-image must be read through the BASE find - the other finds translate");

        // The audit columns say exactly what the history row itself says (who and when), and the
        // primary key never changes: tracking either is noise in every single entry.
        String claimRepository = contentOf("gen/emission/data/claim/ClaimRepository.java");
        String tracked = claimRepository.substring(claimRepository.indexOf("HISTORY_PROPERTIES"));
        tracked = tracked.substring(0, tracked.indexOf(");"));
        assertTrue(tracked.contains("\"Note\"") && tracked.contains("\"Rate\"") && tracked.contains("\"Person\""),
                "the tracked set must carry the entity's own fields and foreign keys, got: " + tracked);
        assertFalse(tracked.contains("\"CreatedAt\"") || tracked.contains("\"UpdatedBy\"") || tracked.contains("\"Id\""),
                "the tracked set must exclude the audit columns and the primary key, got: " + tracked);

        // The read is read-only and power-surface only. A scoped surface strips a sensitive field from
        // its responses, so handing it a trail carrying that field's old and new values would leak
        // exactly what the scoping hides - the personal controller therefore has no history verb.
        assertTrue(contentOf("gen/emission/api/claim/ClaimController.java").contains("/{id}/history"),
                "history: true must emit the read-only history endpoint on the power controller");
        assertFalse(contentOf("gen/emission/api/claim/ClaimMyController.java").contains("history"),
                "the personal surface must expose no history endpoint - a sensitive field's deltas must not reach it");

        // The panel: the record's own form shows the trail, read-only.
        assertTrue(contentOf("gen/emission/js/components/pages/Entry/EntryFormPage.js").contains("loadHistory()"),
                "the record form must load its change trail");
        assertTrue(contentOf("gen/emission/views/Entry/Entry-form.html").contains("historyLabel(entry.Property)"),
                "the record form must render the change trail as a read-only panel");
    }

    /** Layer 2 (the outermost): the published app enforces the features over REST. */
    private void assertRuntimeEnforcement() {
        // Seeds imported COMPLETELY - all three account rows incl. the ones with the relation column
        // (regression: a dropped FK column made CSVIM skip every row with zero errors).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/account/AccountController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(3)),
                30);

        // subset (#6878): the seeded value survived CSVIM - both bulletin rows imported, row 1
        // carrying the csv VERBATIM (a plain column round-trips untouched) and row 2's omitted set
        // null - and a REST write round-trips the normative shape unchanged.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/bulletin/BulletinController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(2))
                                                 .body("find { it.Id == 1 }.Channels", equalTo("1,3"))
                                                 .body("find { it.Id == 2 }.Channels", nullValue()),
                30);
        // #7720: the condition the manage list's boolean filter now sends binds a real boolean - every
        // seeded channel is active, so Yes answers all three and No answers none.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"propertyName\":\"Active\",\"operator\":\"EQ\",\"value\":true}]}")
                                                 .when()
                                                 .post(API + "/settings/ChannelController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(3)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"propertyName\":\"Active\",\"operator\":\"EQ\",\"value\":false}]}")
                                                 .when()
                                                 .post(API + "/settings/ChannelController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)));
        // A write posts a SET, so the caller may send it in any order and with a repeat; the stored value
        // is the normative shape (ascending, de-duplicated) because the REPOSITORY normalizes it - not
        // only the generated form. Before that, "3,1,1" persisted verbatim and was silently rewritten
        // the first time a person opened the record and saved it (dirigible #6897).
        AtomicInteger multiCampaign = new AtomicInteger();
        restAssuredExecutor.execute(() -> multiCampaign.set(given().contentType("application/json")
                                                                   .body("{\"Name\":\"Multi\",\"Channels\":\"3,1,1\"}")
                                                                   .when()
                                                                   .post(API + "/campaign/CampaignController")
                                                                   .then()
                                                                   .statusCode(200)
                                                                   .body("Channels", equalTo("1,3"))
                                                                   .extract()
                                                                   .path("Id")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/campaign/CampaignController/" + multiCampaign.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Channels", equalTo("1,3")));

        // The emitted widgetPattern is the ONLY server-side shape guard (no FK constrains the
        // column), so an API write that is not a comma-separated id list must be refused.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"BadMulti\",\"Channels\":\"Email,Print\"}")
                                                 .when()
                                                 .post(API + "/campaign/CampaignController")
                                                 .then()
                                                 .statusCode(400));

        // multilingual read-time overlay: the bg translation replaces the seeded name.
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg")
                                                 .when()
                                                 .get(API + "/settings/UnitController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].Name", equalTo("Брой")));

        // A required string's length check reads the value without a second null guard - the required
        // check right above it has already refused a null (#7696) - and the two still answer in order:
        // a missing name is refused by name, an overlong one by its length, neither as a 500.
        String unitController = contentOf("gen/emission/api/settings/UnitController.java");
        assertTrue(
                unitController.contains("if (entity.Name.length() > 100) {")
                        && !unitController.contains("entity.Name != null && entity.Name.length()"),
                "a required string's length check must not repeat the required null check, got: " + unitController);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"UnitPrice\":1}")
                                                 .when()
                                                 .post(API + "/settings/UnitController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("The 'Name' property is required")));
        // Spaces alone are no value either (#7719): a required string blank after trimming is refused
        // with the same message as a missing one, and a value is stored without its surrounding
        // whitespace - on create and on update - so " Acme " and "Acme" are one name.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"   \",\"UnitPrice\":1}")
                                                 .when()
                                                 .post(API + "/settings/UnitController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("The 'Name' property is required")));
        AtomicInteger trimmedCampaign = new AtomicInteger();
        restAssuredExecutor.execute(() -> trimmedCampaign.set(given().contentType("application/json")
                                                                     .body("{\"Name\":\"  Padded  \"}")
                                                                     .when()
                                                                     .post(API + "/campaign/CampaignController")
                                                                     .then()
                                                                     .statusCode(200)
                                                                     .body("Name", equalTo("Padded"))
                                                                     .extract()
                                                                     .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\" Repadded \",\"Status\":1}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignController/" + trimmedCampaign.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo("Repadded")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/campaign/CampaignController/" + trimmedCampaign.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo("Repadded")));
        // ...nor are the characters that only LOOK empty (#8110): a no-break space, a zero-width space
        // or a byte-order mark alone is refused like spaces, on create and on update, and they are
        // trimmed off a value's edges like spaces. The bodies carry them as JSON escapes.
        for (String blank : List.of("\\u00a0", " \\u00a0 ", "\\u200b", "\\u200c\\u200d", "\\ufeff\\u2007")) {
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body("{\"Name\":\"" + blank + "\",\"UnitPrice\":1}")
                                                     .when()
                                                     .post(API + "/settings/UnitController")
                                                     .then()
                                                     .statusCode(400)
                                                     .body("message", equalTo("The 'Name' property is required")));
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body("{\"Name\":\"" + blank + "\",\"Status\":1}")
                                                     .when()
                                                     .put(API + "/campaign/CampaignController/" + trimmedCampaign.get())
                                                     .then()
                                                     .statusCode(400)
                                                     .body("message", equalTo("The 'Name' property is required")));
        }
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"\\u200b\\u00a0Edged\\u00a0\\ufeff\",\"Status\":1}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignController/" + trimmedCampaign.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Name", equalTo("Edged")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"" + "x".repeat(101) + "\"}")
                                                 .when()
                                                 .post(API + "/settings/UnitController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("The 'Name' exceeds the maximum length of 100")));

        // ... and a REPORT grouping by that nomenclature agrees with the list page it sits next to:
        // the same request language, the same value. A report is raw SQL over the base tables, so
        // before the language-table overlay reached the SELECT list this row read "Piece" while the
        // list beside it read "Брой" (dirigible #6544).
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "bg")
                                                 .when()
                                                 .get(REPORT_API + "/ClaimsByUnitController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].Unit", equalTo("Брой"))
                                                 // The group is both claim rows, so the join did not
                                                 // multiply them.
                                                 .body("[0].Count", equalTo(2)),
                30);
        // The fallback half: no translation for the caller's language leaves the base value - which
        // is what makes the join LEFT and the column a COALESCE rather than a plain translated read.
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "de")
                                                 .when()
                                                 .get(REPORT_API + "/ClaimsByUnitController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].Unit", equalTo("Piece")));

        // Authored report parameters, end to end. The two calls above already proved the half that is
        // easy to get wrong: both claims are counted although the report declares a `>= :minTotal`
        // bound over a totalCost neither of them has - an unset parameter must not narrow anything.
        // Here the values are actually supplied, which is what proves the generated SQL runs: the
        // contains-search concatenation (LIKE '%' || :note || '%') and the bound numeric comparison,
        // on whichever database the suite runs against.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT_API + "/ClaimsByUnitController?note=mine")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].Count", equalTo(1)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT_API + "/ClaimsByUnitController?minTotal=1000")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)));

        // The count tile's number, server-side (dirigible #7161). Both claims sit in ONE unit group,
        // so the report yields a single row: its record count is the count(*) measure SUMMED (2) and
        // NOT the number of rows (1), which is what the count endpoint reports - the two answers here
        // differ, so this asserts the tile reads the right one. Only numeric columns total: the
        // grouping label and an alias the report does not carry are client errors, not 500s.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"column\":\"Count\"}")
                                                 .when()
                                                 .post(REPORT_API + "/ClaimsByUnitController/sum")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("sum", equalTo(2)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(REPORT_API + "/ClaimsByUnitController/count")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("count", equalTo(1)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"column\":\"Unit\"}")
                                                 .when()
                                                 .post(REPORT_API + "/ClaimsByUnitController/sum")
                                                 .then()
                                                 .statusCode(400));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"column\":\"Nonexistent\"}")
                                                 .when()
                                                 .post(REPORT_API + "/ClaimsByUnitController/sum")
                                                 .then()
                                                 .statusCode(400));
        // ... and the tile's `at` pins ride the same per-column conditions the report page filters
        // with, so a pinned sum narrows to the pinned group.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"column\":\"Count\",\"conditions\":[{\"column\":\"Unit\",\"operator\":\"EQ\",\"value\":\"Nothing\"}]}")
                                                 .when()
                                                 .post(REPORT_API + "/ClaimsByUnitController/sum")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("sum", equalTo(0)));
        // The report page's text filter ("contains", #8431) matches a part of the value whatever its
        // case - a plain LIKE is case-sensitive on PostgreSQL, so "iec" missed "Piece" there - and a
        // typed wildcard matches only itself.
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "de")
                                                 .contentType("application/json")
                                                 .body("{\"conditions\":[{\"column\":\"Unit\",\"operator\":\"CONTAINS\",\"value\":\"iEC\"}]}")
                                                 .when()
                                                 .post(REPORT_API + "/ClaimsByUnitController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("[0].Unit", equalTo("Piece")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"column\":\"Unit\",\"operator\":\"CONTAINS\",\"value\":\"%\"}]}")
                                                 .when()
                                                 .post(REPORT_API + "/ClaimsByUnitController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)));

        // kind: statement, end to end (#6938): the published .view artifact was provisioned by the
        // ViewsSynchronizer AFTER the tables it reads, and the thin repository query joins it - so
        // correct figures prove the whole split lifecycle, not just the emission tokens. Vault holds
        // 100 debit against 40 credit: closingNetDebit nets per account BEFORE the line sums (60),
        // the no-match line still renders (0), and the flattened total adds its leaves' own terms.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(STATEMENT_API + "/EntrySheetController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].Code", equalTo("CASH"))
                                                 .body("[0].Amount", equalTo(60.0F))
                                                 .body("[1].Code", equalTo("MISS"))
                                                 .body("[1].Amount", numberOf("0"))
                                                 .body("[2].Code", equalTo("TOTAL"))
                                                 .body("[2].Amount", equalTo(60.0F)));

        // kind: statement on the cash basis, end to end (#7857): both generated views provisioned, the
        // thin query joining them. The sections reconcile with the change in the cash accounts (+1080):
        // the transfer between two cash accounts is no flow, and the compound voucher's cash is spread
        // over its credit side by amount (75 to the customer, 25 to sales).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/java/" + PROJECT + "/gen/cashflow/api/reports/CashFlowController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Code",
                                                         contains("OP.IN", "OP.SALES", "OP.OUT", "OP", "INV", "INV.OUT", "FIN", "NET"))
                                                 .body("[0].Amount", equalTo(375.0F))
                                                 .body("[1].Amount", equalTo(25.0F))
                                                 .body("[2].Amount", equalTo(120.0F))
                                                 .body("[3].Amount", equalTo(280.0F))
                                                 .body("[4].Amount", equalTo(-200.0F))
                                                 .body("[6].Amount", equalTo(1000.0F))
                                                 .body("[7].Amount", equalTo(1080.0F)));

        // aging, end to end (#7888): Vault holds 100 debit (2026-01-10) against 40 credit (2026-01-11).
        // As of today both are long past 90 days; as of 2026-01-10 the debit is due that very day - not
        // late yet (#9108) - and the credit is not yet due; as of 2026-01-11 the debit is one day past due,
        // the first day of Overdue 1-30, and the credit falls due. Either way the buckets add up to 60.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/java/" + PROJECT + "/gen/entryaging/api/reports/EntryAgingController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.'Account Name' == 'Vault' }.'Overdue 90+'", equalTo(60.0F))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Not Yet Due'", numberOf("0"))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Open Amount'", equalTo(60.0F)));
        restAssuredExecutor.execute(() -> given().queryParam("asOf", "2026-01-10")
                                                 .when()
                                                 .get("/services/java/" + PROJECT + "/gen/entryaging/api/reports/EntryAgingController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.'Account Name' == 'Vault' }.'Overdue 1-30'", numberOf("0"))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Not Yet Due'", equalTo(60.0F))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Overdue 90+'", numberOf("0"))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Open Amount'", equalTo(60.0F)));
        restAssuredExecutor.execute(() -> given().queryParam("asOf", "2026-01-11")
                                                 .when()
                                                 .get("/services/java/" + PROJECT + "/gen/entryaging/api/reports/EntryAgingController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.'Account Name' == 'Vault' }.'Overdue 1-30'", equalTo(100.0F))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Not Yet Due'", equalTo(-40.0F))
                                                 .body("find { it.'Account Name' == 'Vault' }.'Open Amount'", equalTo(60.0F)));

        // union, end to end (#7946): the debit and the negated credit, read as two members of one
        // report, age exactly as the single-source EntryAging above does.
        String entryAgingUnion = "/services/java/" + PROJECT + "/gen/entryagingunion/api/reports/EntryAgingUnionController";
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(entryAgingUnion)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Overdue 90+'", equalTo(60.0F))
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Open Amount'", equalTo(60.0F)));
        restAssuredExecutor.execute(() -> given().queryParam("asOf", "2026-01-10")
                                                 .when()
                                                 .get(entryAgingUnion)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Overdue 1-30'", numberOf("0"))
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Not Yet Due'", equalTo(100.0F))
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Open Amount'", equalTo(100.0F)));
        restAssuredExecutor.execute(() -> given().queryParam("asOf", "2026-01-11")
                                                 .when()
                                                 .get(entryAgingUnion)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Overdue 1-30'", equalTo(100.0F))
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Not Yet Due'", equalTo(-40.0F))
                                                 .body("find { it.'Counterparty' == 'Vault' }.'Open Amount'", equalTo(60.0F)));

        // orderBy + relative moments, end to end (#8435). The debit turnover per account is 1050 (5030),
        // 400 (5010), 200 (2040) and 120 (4010): the report answers it largest first. The per-column
        // filter wraps the query in a derived table, which does not keep an inner ORDER BY - the
        // repository re-applies it outside - and the dashboard list tile's $limit then takes a real
        // top N rather than any N rows.
        String debitByAccount = "/services/java/" + PROJECT + "/gen/debitbyaccount/api/reports/DebitByAccountController";
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(debitByAccount)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("'Sum Debit'", contains(1050.0F, 400.0F, 200.0F, 120.0F)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"conditions\":[{\"column\":\"Sum Debit\",\"operator\":\"GT\",\"value\":150}],\"$limit\":2}")
                                                 .when()
                                                 .post(debitByAccount + "/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("'Sum Debit'", contains(1050.0F, 400.0F)));

        // Relative moments as parameter initials, end to end (#8506): the generated repository resolves
        // the moment on every request. Unparameterized, the window is the moments' (all four seeded
        // accounts); a request value replaces a moment; and a window starting tomorrow holds nothing.
        String debitInWindow = "/services/java/" + PROJECT + "/gen/debitinwindow/api/reports/DebitInWindowController";
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(debitInWindow)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("'Sum Debit'", contains(1050.0F, 400.0F, 200.0F, 120.0F)));
        restAssuredExecutor.execute(() -> given().queryParam("toDay", "2026-02-05")
                                                 .when()
                                                 .get(debitInWindow)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("'Sum Debit'", contains(300.0F, 120.0F)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/java/" + PROJECT
                                                         + "/gen/debitfromtomorrow/api/reports/DebitFromTomorrowController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("size()", equalTo(0)));

        // period: (#8506), end to end: the default preset's window is the moments' (the last 30 days,
        // which hold none of the February vouchers), and the two dates the page's presets fill replace it.
        String debitInPeriod = "/services/java/" + PROJECT + "/gen/debitinperiod/api/reports/DebitInPeriodController";
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(debitInPeriod)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("size()", equalTo(0)));
        restAssuredExecutor.execute(() -> given().queryParam("fromDate", "2026-02-01")
                                                 .queryParam("toDate", "2026-02-10")
                                                 .when()
                                                 .get(debitInPeriod)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("'Sum Debit'", contains(300.0F, 200.0F, 120.0F)));

        // kind: ledger, end to end (#7887): the card of the GROUP 50 over [2026-02-06, 2026-12-31].
        // Before the window the desk took +300 and the bank -120, so the card opens at 180; the five
        // lines of the window run it to 1080 - the cash accounts' total change - which is also what the
        // closing row reports, with the window's turnover (1150 debit, 250 credit) beside it.
        String cashCard = "/services/java/" + PROJECT + "/gen/cashcard/api/reports/CashCardController";
        restAssuredExecutor.execute(() -> given().queryParam("fromDate", "2026-02-06")
                                                 .queryParam("toDate", "2026-12-31")
                                                 .queryParam("account", 8)
                                                 .when()
                                                 .get(cashCard)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Line", contains("Opening balance", null, null, null, null, null, "Closing balance"))
                                                 .body("Balance", contains(180.0F, -20.0F, 980.0F, 1030.0F, 980.0F, 1080.0F, 1080.0F))
                                                 .body("[1].\"Ledger Account Code\"", equalTo("5010"))
                                                 .body("[1].\"Correspondent Accounts\"", equalTo("2040"))
                                                 .body("[5].\"Correspondent Accounts\"", equalTo("4110, 7010"))
                                                 .body("[6].Debit", equalTo(1150.0F))
                                                 .body("[6].Credit", equalTo(250.0F)));
        // ... and a later page carries the running balance of the whole window rather than restarting.
        restAssuredExecutor.execute(() -> given().queryParam("fromDate", "2026-02-06")
                                                 .queryParam("toDate", "2026-12-31")
                                                 .queryParam("account", 8)
                                                 .queryParam("$limit", 2)
                                                 .queryParam("$offset", 3)
                                                 .when()
                                                 .get(cashCard)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Balance", contains(1030.0F, 980.0F)));

        // calculatedActionOnCreate on a to-one relation, end to end: a create that OMITS the FK comes
        // back carrying the one the action resolved. Tariff 2 is the row flagged `base` - not the first
        // row and not any default the column could otherwise acquire - so this can only pass if the
        // action actually ran on the server. Before the relation carried the calculated attributes into
        // the .model this returned null, silently.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"defaulted\"}")
                                                 .when()
                                                 .post(API + "/quote/QuoteController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Tariff", equalTo(2)));

        // The other half of the contract: the action runs on EVERY create, so it must return an
        // already-set value unchanged - a caller's explicit pick always wins. Without this the feature
        // would silently overwrite whatever the caller chose.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"explicit\",\"Tariff\":1}")
                                                 .when()
                                                 .post(API + "/quote/QuoteController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Tariff", equalTo(1)));

        // First-class numbering end-to-end: publish provisioned the authored .numbers series for
        // the tenant, and the generated DAO stamps prefix + zero-padded sequence at insert -
        // gap-free, in the DECLARED shape (an undeclared series would fail this create with 500,
        // never invent a shape). Both creates run in one executor pass, so a retry that re-runs
        // the lambda still yields two consecutive numbers - assert RELATIVELY.
        AtomicReference<String> firstNumber = new AtomicReference<>();
        AtomicReference<String> secondNumber = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            firstNumber.set(given().contentType("application/json")
                                   .body("{\"Note\":\"first\"}")
                                   .when()
                                   .post(API + "/receipt/ReceiptController")
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .path("Number"));
            secondNumber.set(given().contentType("application/json")
                                    .body("{\"Note\":\"second\"}")
                                    .when()
                                    .post(API + "/receipt/ReceiptController")
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .path("Number"));
        });
        assertTrue(firstNumber.get()
                              .matches("ER-\\d{5}"),
                "the stamped number must render in the DECLARED shape (prefix + zero-padded to the total width): " + firstNumber.get());
        assertEquals(Integer.parseInt(firstNumber.get()
                                                 .substring(3))
                + 1,
                Integer.parseInt(secondNumber.get()
                                             .substring(3)),
                "the series must be gap-free: " + firstNumber.get() + " then " + secondNumber.get());

        // The dead-Create family at the outermost layer: creating the document WITHOUT the
        // defaulted status must succeed, and the echo must carry the applied default (the persisted
        // row, not the request payload the caller sent) - assigned by the repository before the
        // create-time calculations, and by the column's DEFAULT for a row that arrives otherwise.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"RefNumber\":\"INV-77\",\"Date\":\"2026-01-15\"}")
                                                 .when()
                                                 .post(API + "/voucher/VoucherController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(1))
                                                 .body("RefNumber", equalTo("INV-77")));
        // Omitting the user-entered title stays a validation rejection.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-15\"}")
                                                 .when()
                                                 .post(API + "/voucher/VoucherController")
                                                 .then()
                                                 .statusCode(400));

        // generates computed item lines (#6555) at the outermost layer: create a Slip, fire the
        // create-from, and assert the Voucher was born with ONE computed line - amount = Total * 2
        // (Calc arithmetic over the source), note = "Slip <label>" ({} interpolation). This is the
        // capability that did not exist before: a create-from that builds a COMPUTED line, not a
        // 1:1 clone of a source child.
        AtomicInteger slipId = new AtomicInteger();
        restAssuredExecutor.execute(() -> slipId.set(given().contentType("application/json")
                                                            .body("{\"Label\":\"March\",\"Total\":21}")
                                                            .when()
                                                            .post(API + "/slip/SlipController")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Id")));
        AtomicInteger generatedVoucherId = new AtomicInteger();
        // The generated create-from controller returns Json.stringify(saved) as a String, which the SDK
        // serves as text/plain - so parse the body as JSON explicitly rather than RestAssured's
        // content-type-driven .path() (which only maps a JSON/XML response).
        restAssuredExecutor.execute(() -> {
            String voucher = given().contentType("application/json")
                                    .body("{\"id\":" + slipId.get() + "}")
                                    .when()
                                    .post("/services/java/" + PROJECT + "/gen/events/emission/VoucherFromSlipGenerate/run")
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .asString();
            generatedVoucherId.set(io.restassured.path.json.JsonPath.from(voucher)
                                                                    .getInt("Id"));
        });
        restAssuredExecutor.execute(() -> {
            int voucherId = generatedVoucherId.get();
            String matching = "findAll { it.Voucher == " + voucherId + " }";
            io.restassured.path.json.JsonPath lines = given().when()
                                                             .get(API + "/voucher/VoucherLineController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .jsonPath();
            assertEquals(1, lines.getList(matching)
                                 .size(),
                    "the computed create-from must produce exactly one synthetic line");
            // amount = Total(21) * 2, computed by Calc over the source (not a copied literal).
            assertEquals(42.0f, lines.getFloat(matching + ".Amount[0]"), 0.001f);
            // note = "Slip " + the source's label, via {} interpolation.
            assertEquals("Slip March", lines.getString(matching + ".Note[0]"));
        });

        // generates event: (#6711) at the outermost layer, and the capability that did not exist:
        // NOBODY calls the create-from here. A second Slip is posted through its transition, and the
        // Voucher has to appear by itself - with its computed line, so the whole create-from ran and not
        // just an empty header.
        AtomicInteger postedSlip = new AtomicInteger();
        restAssuredExecutor.execute(() -> postedSlip.set(given().contentType("application/json")
                                                                .body("{\"Label\":\"April\",\"Total\":7}")
                                                                .when()
                                                                .post(API + "/slip/SlipController")
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + postedSlip.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/PostSlipTransition/run")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(2)));
        AtomicInteger autoVoucherId = new AtomicInteger();
        // The listener runs asynchronously off the -transitioned topic, so retry until it lands.
        restAssuredExecutor.execute(() -> {
            String matching = "findAll { it.Slip == " + postedSlip.get() + " }";
            io.restassured.path.json.JsonPath vouchers = given().when()
                                                                .get(API + "/voucher/VoucherController")
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .jsonPath();
            assertEquals(1, vouchers.getList(matching)
                                    .size(),
                    "posting the slip must mint exactly one voucher back-referencing it");
            // The one-hop map source at RUNTIME: the create-from loaded the Slip's EntryStatus row by the
            // foreign key and copied its NAME onto the voucher. Asserted on the row rather than on the
            // generated source because what the hop promises is a VALUE that landed - a load that
            // silently resolved to null would render and compile exactly the same.
            assertEquals("POSTED", vouchers.getString(matching + ".SlipStatusName[0]"),
                    "the one-hop map must snapshot the name of the status the slip was in when it was minted");
            autoVoucherId.set(vouchers.getInt(matching + ".Id[0]"));
        }, 60);
        restAssuredExecutor.execute(() -> {
            String matching = "findAll { it.Voucher == " + autoVoucherId.get() + " }";
            io.restassured.path.json.JsonPath lines = given().when()
                                                             .get(API + "/voucher/VoucherLineController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .jsonPath();
            assertEquals(1, lines.getList(matching)
                                 .size(),
                    "the event-driven create-from must run the WHOLE create-from, computed line included");
            assertEquals(14.0f, lines.getFloat(matching + ".Amount[0]"), 0.001f);
        }, 60);
        // At-most-once, across both triggers: clicking the button for a slip the event already generated
        // for hands back the SAME voucher instead of minting a second one. Without the back-reference
        // guard an event redelivery would do the same damage silently.
        restAssuredExecutor.execute(() -> {
            String voucher = given().contentType("application/json")
                                    .body("{\"id\":" + postedSlip.get() + "}")
                                    .when()
                                    .post("/services/java/" + PROJECT + "/gen/events/emission/VoucherFromSlipGenerate/run")
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .asString();
            assertEquals(autoVoucherId.get(), io.restassured.path.json.JsonPath.from(voucher)
                                                                               .getInt("Id"),
                    "a click after the event must return the existing voucher, not a second one");
        });

        // ...and the other half of that guard's semantics (#6814): VOIDING the voucher releases the
        // slip. The guard is not "has this slip ever produced a voucher" but "does it have one that
        // still counts", so once the voided one is classified `cancelled` by the seeds, generating from
        // the same slip mints a SECOND voucher instead of handing back the retired one. Void and
        // reissue - an ordinary business flow - was inexpressible while the guard asked existence only.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + autoVoucherId.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/VoidVoucherTransition/run")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(3)));
        restAssuredExecutor.execute(() -> {
            String reissuedVoucher = given().contentType("application/json")
                                            .body("{\"id\":" + postedSlip.get() + "}")
                                            .when()
                                            .post("/services/java/" + PROJECT + "/gen/events/emission/VoucherFromSlipGenerate/run")
                                            .then()
                                            .statusCode(200)
                                            .extract()
                                            .asString();
            int reissued = io.restassured.path.json.JsonPath.from(reissuedVoucher)
                                                            .getInt("Id");
            assertNotEquals(autoVoucherId.get(), reissued, "a voided voucher must not go on blocking its replacement");
            String matching = "findAll { it.Slip == " + postedSlip.get() + " }";
            assertEquals(2, given().when()
                                   .get(API + "/voucher/VoucherController")
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .jsonPath()
                                   .getList(matching)
                                   .size(),
                    "the voided voucher must be kept, not replaced in place - both documents stay on the audit trail");
        });

        // generates prompt (#6685) at the outermost layer: the prompted values reach the created
        // child, and a missing required input is a 400 that creates nothing. Runs against the
        // voucher the create-from above just made.
        restAssuredExecutor.execute(() -> {
            int voucherId = generatedVoucherId.get();
            given().contentType("application/json")
                   .body("{\"id\":" + voucherId + ", \"values\": {\"Note\": \"no amount\"}}")
                   .when()
                   .post("/services/java/" + PROJECT + "/gen/events/emission/AddVoucherLineGenerate/run")
                   .then()
                   .statusCode(400);
            given().contentType("application/json")
                   .body("{\"id\":" + voucherId + ", \"values\": {\"Amount\": 7.5, \"Note\": \"manual\"}}")
                   .when()
                   .post("/services/java/" + PROJECT + "/gen/events/emission/AddVoucherLineGenerate/run")
                   .then()
                   .statusCode(200);
            String matching = "findAll { it.Voucher == " + voucherId + " && it.Note == 'manual' }";
            io.restassured.path.json.JsonPath lines = given().when()
                                                             .get(API + "/voucher/VoucherLineController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .jsonPath();
            assertEquals(1, lines.getList(matching)
                                 .size(),
                    "the prompted create-from must produce exactly one manual line (and none for the rejected 400 run)");
            assertEquals(7.5f, lines.getFloat(matching + ".Amount[0]"), 0.001f,
                    "the prompted decimal must reach the created child's column");
        });

        // #6336 pattern: a malformed e-mail must be rejected by the generated controller, and a
        // well-formed one accepted - the regex authored in the intent is what actually runs.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"Bad\",\"Email\":\"p1@example.com\",\"ContactEmail\":\"not-an-email\"}")
                                                 .when()
                                                 .post(API + "/person/PersonController")
                                                 .then()
                                                 .statusCode(400));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"Good\",\"Email\":\"p2@example.com\",\"ContactEmail\":\"good@example.com\"}")
                                                 .when()
                                                 .post(API + "/person/PersonController")
                                                 .then()
                                                 .statusCode(200));

        // #7726 normalize: the pasted forms are accepted and stored without their separators, the
        // pattern judging the normalized value; what still does not match after normalizing is refused.
        int normalizedPerson = createRecord("/person/PersonController",
                "{\"Name\":\"Pasted\",\"Email\":\"p3@example.com\",\"Phone\":\"+359 898-123 (456)\",\"Iban\":\" bg80 bnbg 9661 1020 3456 78 \"}");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/person/PersonController/" + normalizedPerson)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Phone", equalTo("+359898123456"))
                                                 .body("Iban", equalTo("BG80BNBG96611020345678")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"Letters\",\"Email\":\"p4@example.com\",\"Phone\":\"+359 898 12a\"}")
                                                 .when()
                                                 .post(API + "/person/PersonController")
                                                 .then()
                                                 .statusCode(400));
        // #8302 format: iban - the pasted form of the same account with check digits that cannot hold
        // is normalized, matches the shape, and is still refused, naming the field, on a create and on
        // an update; the stored valid IBAN is kept.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"Checksum\",\"Email\":\"p5@example.com\",\"Iban\":\" bg00 bnbg 9661 1020 3456 78 \"}")
                                                 .when()
                                                 .post(API + "/person/PersonController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo("Iban"))
                                                 .body("messageKey", endsWith(".checks.fieldIban"))
                                                 .body("message", equalTo("The value of 'Iban' is not a valid IBAN")));
        updateRecord("/person/PersonController", normalizedPerson,
                "{\"Id\":" + normalizedPerson + ",\"Name\":\"Pasted\",\"Email\":\"p3@example.com\",\"Iban\":\"BG81BNBG96611020345678\"}",
                400);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/person/PersonController/" + normalizedPerson)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Iban", equalTo("BG80BNBG96611020345678")));
        // #9249 format: url - a value that is no absolute http(s) address is refused on write, naming
        // the field, with the sentence that says what is expected; an address is stored as sent.
        for (String notAnAddress : List.of("github.com/eclipse-dirigible", "javascript:alert(1)")) {
            restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                     .body("{\"Name\":\"Linked\",\"Email\":\"p6@example.com\",\"Website\":\"" + notAnAddress
                                                             + "\"}")
                                                     .when()
                                                     .post(API + "/person/PersonController")
                                                     .then()
                                                     .statusCode(400)
                                                     .body("field", equalTo("Website"))
                                                     .body("message", equalTo("Enter a web address that starts with http:// or https://")));
        }
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Name\":\"Linked\",\"Email\":\"p6@example.com\",\"Website\":\"https://github.com/eclipse-dirigible/dirigible/issues/9249\"}")
                                                 .when()
                                                 .post(API + "/person/PersonController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Website", equalTo("https://github.com/eclipse-dirigible/dirigible/issues/9249")));

        // leafOnly: Account 1 has a child, so referencing it must be rejected server-side.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-15\",\"Account\":1}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(400));

        // checks: compare, at runtime - the whole point of the keyword. A due date behind the entry
        // date is refused with the authored message (400), the same date is fine (`ge` is inclusive),
        // and the valid create below carries no Due at all: an absent operand is not a violation.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-15\",\"Due\":\"2026-01-01\",\"Account\":2}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("A \"due\" date is never before the entry date")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-15\",\"Due\":\"2026-01-15\",\"Account\":2}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(200));

        // checks: compare against a LITERAL, at runtime (#7338) - a negative paid amount is refused
        // with the authored message, zero passes (`ge` is inclusive), and the creates above carry no
        // Paid at all: an absent operand is not a violation here either.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-15\",\"Paid\":-1,\"Account\":2}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("A paid amount cannot be negative")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-15\",\"Paid\":0,\"Account\":2}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(200));

        // A valid DRAFT entry on the leaf account.
        AtomicInteger created = new AtomicInteger();
        restAssuredExecutor.execute(() -> created.set(given().contentType("application/json")
                                                             .body("{\"Date\":\"2026-01-15\",\"Account\":2}")
                                                             .when()
                                                             .post(API + "/entry/EntryController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .path("Id")));
        int entryId = created.get();

        // related, at runtime: the register's data path is the source controller's generic search,
        // filtered on the foreign key back to the open record - there is no master-filter query
        // parameter outside a composition detail, so this is the whole mechanism. Account 2 must
        // answer with the entry just booked against it, and account 1 (a parent node, referenced by
        // nothing) with none: a register that returned every row would look right on a fixture with
        // one account and be wrong everywhere else.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"equals\":{\"Account\":2}}")
                                                 .when()
                                                 .post(API + "/entry/EntryController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Id", hasItem(entryId)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"equals\":{\"Account\":1}}")
                                                 .when()
                                                 .post(API + "/entry/EntryController/search")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)));

        // A printed copy of the entry - a row in a SIBLING composition child, not a line (#7027). The
        // guard below must still refuse: what satisfies "at least one line" is a line.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + entryId + ",\"Note\":\"printed copy\"}")
                                                 .when()
                                                 .post(API + "/entry/EntryCopyController")
                                                 .then()
                                                 .statusCode(200));

        // transitions: a button owns the status it SETS (#7553) - a plain PUT of CancelEntry's target
        // bypasses the button's from/when guards and is refused. Any other status is not the button's,
        // so the itemsMin refusal below is still the guard that answers a move to POSTED.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + entryId + ",\"Date\":\"2026-01-15\",\"Account\":2,\"Status\":3}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + entryId)
                                                 .then()
                                                 .statusCode(409)
                                                 .body(containsString("changes through the workflow"))
                                                 .body("messageKey", endsWith(".checks.fieldWorkflowOwned"))
                                                 .body("field", equalTo("Status")));

        // checks: itemsMin - carrying the gate status with no lines must be rejected.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + entryId + ",\"Date\":\"2026-01-15\",\"Account\":2,\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + entryId)
                                                 .then()
                                                 .statusCode(400));

        // checks: exactlyOne - a line with BOTH sides must be rejected at the row level.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + entryId + ",\"Debit\":100,\"Credit\":100}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(400));

        // One debit line only -> sums unequal -> the itemsSumEqual gate must reject POSTED.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + entryId + ",\"Debit\":100}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + entryId + ",\"Date\":\"2026-01-15\",\"Account\":2,\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + entryId)
                                                 .then()
                                                 .statusCode(400));

        // Balance the entry -> POSTED is accepted...
        AtomicInteger creditLine = new AtomicInteger();
        restAssuredExecutor.execute(() -> creditLine.set(given().contentType("application/json")
                                                                .body("{\"Entry\":" + entryId + ",\"Credit\":100}")
                                                                .when()
                                                                .post(API + "/entry/EntryLineController")
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + entryId + ",\"Date\":\"2026-01-15\",\"Account\":2,\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + entryId)
                                                 .then()
                                                 .statusCode(200));

        // checks: requiredWhen, GATED and reading a value one HOP away, at runtime (#7238). Doc's
        // ungated twin above is the controller's; this is the other routing - no controller carries
        // the rule, the repository enforces it at the gate status - and the hop is the reason the
        // kind exists at all ("an e-mailed invoice needs the customer's address"). A source-text
        // assertion cannot tell a gate that fires from one whose condition is never true, which is
        // why the refusal, its authored message and the acceptance afterwards are asserted here.
        AtomicInteger uncodedAccount = new AtomicInteger();
        restAssuredExecutor.execute(() -> uncodedAccount.set(given().contentType("application/json")
                                                                    .body("{\"Name\":\"Uncoded\"}")
                                                                    .when()
                                                                    .post(API + "/account/AccountController")
                                                                    .then()
                                                                    .statusCode(200)
                                                                    .extract()
                                                                    .path("Id")));
        AtomicInteger auditedEntry = new AtomicInteger();
        restAssuredExecutor.execute(() -> auditedEntry.set(given().contentType("application/json")
                                                                  .body("{\"Date\":\"2026-01-21\",\"Account\":" + uncodedAccount.get()
                                                                          + ",\"Note\":\"audited\"}")
                                                                  .when()
                                                                  .post(API + "/entry/EntryController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")));
        // Balanced lines, so the two document checks that gate on the same status are satisfied and
        // the refusal below can only be the requiredWhen one.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + auditedEntry.get() + ",\"Debit\":30}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + auditedEntry.get() + ",\"Credit\":30}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + auditedEntry.get() + ",\"Date\":\"2026-01-21\",\"Account\":"
                                                         + uncodedAccount.get() + ",\"Note\":\"audited\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + auditedEntry.get())
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString(
                                                         "An audited entry must be booked against an account carrying a tax code")));
        // ...and the condition is a CONDITION: an entry with no note reaches the same status against
        // the SAME un-coded account, so what was just refused is the authored rule and not a
        // `required` nobody declared.
        AtomicInteger plainEntry = new AtomicInteger();
        restAssuredExecutor.execute(() -> plainEntry.set(given().contentType("application/json")
                                                                .body("{\"Date\":\"2026-01-22\",\"Account\":" + uncodedAccount.get() + "}")
                                                                .when()
                                                                .post(API + "/entry/EntryController")
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + plainEntry.get() + ",\"Debit\":10}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + plainEntry.get() + ",\"Credit\":10}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + plainEntry.get() + ",\"Date\":\"2026-01-22\",\"Account\":"
                                                         + uncodedAccount.get() + ",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + plainEntry.get())
                                                 .then()
                                                 .statusCode(200));
        // ...and the audited entry passes once the RELATED row carries the value. The ACCOUNT is
        // amended, not the entry, which is what proves the gate reads the hop when the write is
        // checked rather than a copy the entry took when it was created.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + uncodedAccount.get() + ",\"Name\":\"Uncoded\",\"TaxCode\":\"BG-42\"}")
                                                 .when()
                                                 .put(API + "/account/AccountController/" + uncodedAccount.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + auditedEntry.get() + ",\"Date\":\"2026-01-21\",\"Account\":"
                                                         + uncodedAccount.get() + ",\"Note\":\"audited\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + auditedEntry.get())
                                                 .then()
                                                 .statusCode(200));

        // checks: requiredWhen over the LINES, at runtime (#7560): a zero-rated line makes the header's
        // legal ground required at POSTED - refused without it, posted with it, and an entry whose lines
        // carry no zero rate is posted with no ground at all (the plain entry above).
        AtomicInteger zeroRatedEntry = new AtomicInteger();
        restAssuredExecutor.execute(() -> zeroRatedEntry.set(given().contentType("application/json")
                                                                    .body("{\"Date\":\"2026-01-23\",\"Account\":" + uncodedAccount.get()
                                                                            + "}")
                                                                    .when()
                                                                    .post(API + "/entry/EntryController")
                                                                    .then()
                                                                    .statusCode(200)
                                                                    .extract()
                                                                    .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + zeroRatedEntry.get() + ",\"Debit\":10,\"VatRate\":0}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + zeroRatedEntry.get() + ",\"Credit\":10,\"VatRate\":20}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + zeroRatedEntry.get() + ",\"Date\":\"2026-01-23\",\"Account\":"
                                                         + uncodedAccount.get() + ",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + zeroRatedEntry.get())
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("A zero-rated line needs its legal ground")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + zeroRatedEntry.get() + ",\"Date\":\"2026-01-23\",\"Account\":"
                                                         + uncodedAccount.get()
                                                         + ",\"VatGround\":\"ЗДДС чл. 114, ал. 1, т. 12\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + zeroRatedEntry.get())
                                                 .then()
                                                 .statusCode(200));

        // checks: requiredWhen with its CONDITION one hop away, at runtime (#7495): the note is
        // required only against an account whose own tax code says it is exempt - the rule is decided
        // by the RELATED row, so the same note-less entry is refused against one account and accepted
        // against another.
        AtomicInteger exemptAccount = new AtomicInteger();
        restAssuredExecutor.execute(() -> exemptAccount.set(given().contentType("application/json")
                                                                   .body("{\"Name\":\"Exempt\",\"TaxCode\":\"EXEMPT\"}")
                                                                   .when()
                                                                   .post(API + "/account/AccountController")
                                                                   .then()
                                                                   .statusCode(200)
                                                                   .extract()
                                                                   .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-23\",\"Account\":" + exemptAccount.get() + "}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message",
                                                         containsString("An entry against a tax-exempt account must say why in its note")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-23\",\"Account\":" + uncodedAccount.get() + "}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-23\",\"Account\":" + exemptAccount.get()
                                                         + ",\"Note\":\"export of services\"}")
                                                 .when()
                                                 .post(API + "/entry/EntryController")
                                                 .then()
                                                 .statusCode(200));

        // entity-level unique (#6763): the composite key exists in the database (the second insert
        // cannot land) AND the generated controller recognises which key was hit, so the caller is
        // told what collided instead of getting a 500. The third write flips one column, which must
        // be accepted - a constraint over (party, code) that rejected a different code would be a
        // single-column unique wearing a composite name.
        AtomicInteger partyId = new AtomicInteger();
        restAssuredExecutor.execute(() -> partyId.set(given().contentType("application/json")
                                                             .body("{\"Name\":\"Unique Co\"}")
                                                             .when()
                                                             .post(API + "/party/PartyController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Party\":" + partyId.get() + ",\"Code\":\"AB-1\"}")
                                                 .when()
                                                 .post(API + "/partycode/PartyCodeController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Party\":" + partyId.get() + ",\"Code\":\"AB-1\"}")
                                                 .when()
                                                 .post(API + "/partycode/PartyCodeController")
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Party\":" + partyId.get() + ",\"Code\":\"AB-2\"}")
                                                 .when()
                                                 .post(API + "/partycode/PartyCodeController")
                                                 .then()
                                                 .statusCode(200));

        // entity-level orderBy (#7727): the list the UI reads comes back in the declared order - the
        // whole point being that the ORDER BY is the database's, so paging stays coherent. Asserted
        // over the live endpoint because a token assertion says nothing about what the query returns.
        restAssuredExecutor.execute(() -> {
            List<String> codes = given().when()
                                        .get(API + "/partycode/PartyCodeController")
                                        .then()
                                        .statusCode(200)
                                        .extract()
                                        .path("Code");
            List<String> descending = new java.util.ArrayList<>(codes);
            descending.sort(java.util.Comparator.reverseOrder());
            assertEquals(descending, codes, "the list must read in the entity's declared orderBy, got: " + codes);
        });

        // ...and immutableWhen now enforces: user writes and deletes on the POSTED record are 409.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + entryId
                                                         + ",\"Date\":\"2026-01-15\",\"Account\":2,\"Status\":2,\"Note\":\"tamper\"}")
                                                 .when()
                                                 .put(API + "/entry/EntryController/" + entryId)
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/entry/EntryController/" + entryId)
                                                 .then()
                                                 .statusCode(409));
        // ...and the UI pre-check endpoint reports it, so the generated pages disable Edit up front.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryController/" + entryId + "/mutable")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("mutable", equalTo(false)));

        // ...and so are the document's LINES (#6695): a line write recomputes the master's totals, so
        // the lock has to reach the child's own controller too - otherwise the one operation the lock
        // exists to prevent stays reachable, and rewrites the totals after the ledger posted from them.
        int lineId = creditLine.get();
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Entry\":" + entryId + ",\"Debit\":50}")
                                                 .when()
                                                 .post(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + lineId + ",\"Entry\":" + entryId + ",\"Credit\":500}")
                                                 .when()
                                                 .put(API + "/entry/EntryLineController/" + lineId)
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/entry/EntryLineController/" + lineId)
                                                 .then()
                                                 .statusCode(409));
        // ...and the collection is exactly as the entry left it - the refusals wrote nothing.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryLineController?Entry=" + entryId)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(2))
                                                 .body("find { it.Id == " + lineId + " }.Credit", equalTo(100.0f)));

        // ...while the collection that declared `locksWithMaster: false` keeps its writes past the
        // master's lock - the settlement case (#6700), which is why the inherited lock has an opt-out
        // rather than being unconditional.
        AtomicInteger campaign = new AtomicInteger();
        restAssuredExecutor.execute(() -> campaign.set(given().contentType("application/json")
                                                              .body("{\"Name\":\"Spring\"}")
                                                              .when()
                                                              .post(API + "/campaign/CampaignController")
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + campaign.get() + ",\"Name\":\"Spring\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignController/" + campaign.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + campaign.get() + ",\"Name\":\"Summer\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignController/" + campaign.get())
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Campaign\":" + campaign.get() + ",\"Note\":\"called the sponsor\"}")
                                                 .when()
                                                 .post(API + "/campaign/CampaignNoteController")
                                                 .then()
                                                 .statusCode(200));

        // forbidWhen refuses the REMOVAL of a guarded row as well as its create and its update
        // (#7372). The rule read "no task changes once the campaign is closed" and the panel hid all
        // three affordances, but only two thirds of it was enforced: the DELETE returned 200 and the
        // row was gone - the largest of the three changes, reachable from any caller that is not the
        // generated page. The task created BEFORE the campaign closed is the control: the same three
        // verbs were all legal while the condition did not hold.
        AtomicInteger openCampaign = new AtomicInteger();
        restAssuredExecutor.execute(() -> openCampaign.set(given().contentType("application/json")
                                                                  .body("{\"Name\":\"Autumn\"}")
                                                                  .when()
                                                                  .post(API + "/campaign/CampaignController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")));
        AtomicInteger task = new AtomicInteger();
        restAssuredExecutor.execute(() -> task.set(given().contentType("application/json")
                                                          .body("{\"Campaign\":" + openCampaign.get() + ",\"Title\":\"book the venue\"}")
                                                          .when()
                                                          .post(API + "/campaign/CampaignTaskController")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + openCampaign.get() + ",\"Name\":\"Autumn\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignController/" + openCampaign.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Campaign\":" + openCampaign.get() + ",\"Title\":\"late addition\"}")
                                                 .when()
                                                 .post(API + "/campaign/CampaignTaskController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString("A closed campaign's tasks are frozen")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + task.get() + ",\"Campaign\":" + openCampaign.get()
                                                         + ",\"Title\":\"renamed\"}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignTaskController/" + task.get())
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString("A closed campaign's tasks are frozen")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/campaign/CampaignTaskController/" + task.get())
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString("A closed campaign's tasks are frozen")));
        // ...and the refused delete really wrote nothing - the row the panel would not let go of.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/campaign/CampaignTaskController/" + task.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Title", equalTo("book the venue")));

        // ...and a lock reaches the grandchildren too (#7550): the step of a stage is refused once the
        // campaign above both is closed, although the stage declares no lock of its own - the walk goes
        // from the step through its stage to the campaign. While the campaign was open all three wrote.
        AtomicInteger stagedCampaign = new AtomicInteger();
        restAssuredExecutor.execute(() -> stagedCampaign.set(given().contentType("application/json")
                                                                    .body("{\"Name\":\"Winter\"}")
                                                                    .when()
                                                                    .post(API + "/campaign/CampaignController")
                                                                    .then()
                                                                    .statusCode(200)
                                                                    .extract()
                                                                    .path("Id")));
        AtomicInteger stage = new AtomicInteger();
        restAssuredExecutor.execute(() -> stage.set(given().contentType("application/json")
                                                           .body("{\"Campaign\":" + stagedCampaign.get() + ",\"Title\":\"launch\"}")
                                                           .when()
                                                           .post(API + "/campaign/CampaignStageController")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path("Id")));
        AtomicInteger step = new AtomicInteger();
        restAssuredExecutor.execute(() -> step.set(given().contentType("application/json")
                                                          .body("{\"CampaignStage\":" + stage.get() + ",\"Title\":\"print flyers\"}")
                                                          .when()
                                                          .post(API + "/campaign/CampaignStageStepController")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + stagedCampaign.get() + ",\"Name\":\"Winter\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignController/" + stagedCampaign.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"CampaignStage\":" + stage.get() + ",\"Title\":\"late step\"}")
                                                 .when()
                                                 .post(API + "/campaign/CampaignStageStepController")
                                                 .then()
                                                 .statusCode(409)
                                                 .body("message", containsString("The Campaign of this Campaign Stage Step is immutable"))
                                                 .body("messageKey", endsWith(".checks.masterImmutable")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + step.get() + ",\"CampaignStage\":" + stage.get()
                                                         + ",\"Title\":\"renamed\"}")
                                                 .when()
                                                 .put(API + "/campaign/CampaignStageStepController/" + step.get())
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/campaign/CampaignStageStepController/" + step.get())
                                                 .then()
                                                 .statusCode(409));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/campaign/CampaignStageStepController/" + step.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Title", equalTo("print flyers")));

        // history: the whole life of the record is readable from one endpoint - the create, and the
        // status hop the user made with both sides of it recorded, so "who changed this from what"
        // has an answer. The audit columns and the key stay out: they restate what the entry carries.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryController/" + entryId + "/history")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Operation == 'CREATE' && it.Property == 'Account' }.Source",
                                                         hasItem("USER"))
                                                 .body("findAll { it.Property == 'Status' && it.NewValue == '2' }.OldValue", hasItem("1"))
                                                 .body("findAll { it.Property == 'Status' && it.NewValue == '2' }.Source", hasItem("USER"))
                                                 .body("Property", not(hasItem("Id"))));
        // A trail is only meaningful for a record that exists - an unknown id is a 404, never an empty
        // history a caller could read as "nothing ever happened here".
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryController/999999/history")
                                                 .then()
                                                 .statusCode(404));

        // immutable: true (append-only): a snapshot can be created, then never edited or deleted.
        AtomicInteger snapshot = new AtomicInteger();
        restAssuredExecutor.execute(() -> snapshot.set(given().contentType("application/json")
                                                              .body("{\"Payload\":\"sent-invoice snapshot\"}")
                                                              .when()
                                                              .post(API + "/snapshot/SnapshotController")
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + snapshot.get() + ",\"Payload\":\"tamper\"}")
                                                 .when()
                                                 .put(API + "/snapshot/SnapshotController/" + snapshot.get())
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", endsWith(".checks.recordAppendOnly")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/snapshot/SnapshotController/" + snapshot.get())
                                                 .then()
                                                 .statusCode(409));
        // An append-only record reports immutable from the moment it exists.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/snapshot/SnapshotController/" + snapshot.get() + "/mutable")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("mutable", equalTo(false)));

        // immutableInPeriod: the lock is DATA-driven, so it has to be exercised over the register's
        // own lifecycle - a record booked into an open period is writable, and the very same record
        // stops being writable the moment the accountant closes the period around it.
        AtomicInteger fiscalPeriod = new AtomicInteger();
        restAssuredExecutor.execute(() -> fiscalPeriod.set(given().contentType("application/json")
                                                                  .body("{\"Name\":\"2026-03\",\"StartDate\":\"2026-03-01\",\"EndDate\":\"2026-03-31\",\"Status\":1}")
                                                                  .when()
                                                                  .post(API + "/accountingperiod/AccountingPeriodController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")));
        AtomicInteger ledgerBooking = new AtomicInteger();
        restAssuredExecutor.execute(() -> ledgerBooking.set(given().contentType("application/json")
                                                                   .body("{\"BookedOn\":\"2026-03-10\",\"Amount\":100}")
                                                                   .when()
                                                                   .post(API + "/ledgerbooking/LedgerBookingController")
                                                                   .then()
                                                                   .statusCode(200)
                                                                   .extract()
                                                                   .path("Id")));
        // A date no period covers at all stays writable - periods are opened as they are needed, and
        // an undeclared month must not freeze what is booked into it.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"BookedOn\":\"2027-07-04\",\"Amount\":5}")
                                                 .when()
                                                 .post(API + "/ledgerbooking/LedgerBookingController")
                                                 .then()
                                                 .statusCode(200));
        // Close March.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + fiscalPeriod.get()
                                                         + ",\"Name\":\"2026-03\",\"StartDate\":\"2026-03-01\",\"EndDate\":\"2026-03-31\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/accountingperiod/AccountingPeriodController/" + fiscalPeriod.get())
                                                 .then()
                                                 .statusCode(200));
        // The stored record is frozen - edit, delete, and a new record dated inside the closed window.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + ledgerBooking.get() + ",\"BookedOn\":\"2026-03-10\",\"Amount\":999}")
                                                 .when()
                                                 .put(API + "/ledgerbooking/LedgerBookingController/" + ledgerBooking.get())
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", endsWith(".checks.recordPeriodClosed")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/ledgerbooking/LedgerBookingController/" + ledgerBooking.get())
                                                 .then()
                                                 .statusCode(409));
        // The refusal is the catalog's sentence in the request's language, never an English literal
        // (#9072): asked in Bulgarian, it answers in Bulgarian under the same key.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .header("Accept-Language", "bg")
                                                 .body("{\"BookedOn\":\"2026-03-20\",\"Amount\":7}")
                                                 .when()
                                                 .post(API + "/ledgerbooking/LedgerBookingController")
                                                 .then()
                                                 .statusCode(409)
                                                 .body("message", containsString(
                                                         "който обхваща тази дата, е приключен - осчетоводете корекцията в отворен период"))
                                                 .body("messageKey", endsWith(".checks.recordPeriodClosed")));
        // Moving a record INTO the closed period is refused as well - otherwise the guard would only
        // protect what was already there.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"BookedOn\":\"2026-04-02\",\"Amount\":11}")
                                                 .when()
                                                 .post(API + "/ledgerbooking/LedgerBookingController")
                                                 .then()
                                                 .statusCode(200)
                                                 .extract()
                                                 .path("Id"));
        AtomicInteger april = new AtomicInteger();
        restAssuredExecutor.execute(() -> april.set(given().contentType("application/json")
                                                           .body("{\"BookedOn\":\"2026-04-03\",\"Amount\":12}")
                                                           .when()
                                                           .post(API + "/ledgerbooking/LedgerBookingController")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + april.get() + ",\"BookedOn\":\"2026-03-15\",\"Amount\":12}")
                                                 .when()
                                                 .put(API + "/ledgerbooking/LedgerBookingController/" + april.get())
                                                 .then()
                                                 .statusCode(409));
        // ...and a SYSTEM writer meets the same lock (#7590): the create-from books a row dated with the
        // period's own start, through the repository - it used to land in the closed period with every
        // step green. Refused for the closed period, accepted for an open one.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + fiscalPeriod.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/BookingFromPeriodGenerate/run")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("The Accounting Period covering this date is closed"))
                                                 .body("messageKey", endsWith(".checks.recordPeriodClosed")));
        AtomicInteger openPeriod = new AtomicInteger();
        restAssuredExecutor.execute(() -> openPeriod.set(given().contentType("application/json")
                                                                .body("{\"Name\":\"2026-05\",\"StartDate\":\"2026-05-01\",\"EndDate\":\"2026-05-31\",\"Status\":1}")
                                                                .when()
                                                                .post(API + "/accountingperiod/AccountingPeriodController")
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + openPeriod.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/BookingFromPeriodGenerate/run")
                                                 .then()
                                                 .statusCode(200));
        // ...and the pre-check endpoint reports it, so the form opens read-only rather than 409-ing
        // on Save.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/ledgerbooking/LedgerBookingController/" + ledgerBooking.get() + "/mutable")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("mutable", equalTo(false)));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/ledgerbooking/LedgerBookingController/" + april.get() + "/mutable")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("mutable", equalTo(true)));

        // transitions: a fresh DRAFT entry cancels (200, status CANCELLED)...
        String transitionRun = "/services/java/" + PROJECT + "/gen/events/emission/CancelEntryTransition/run";
        AtomicInteger cancellable = new AtomicInteger();
        restAssuredExecutor.execute(() -> cancellable.set(given().contentType("application/json")
                                                                 .body("{\"Date\":\"2026-01-16\",\"Account\":2}")
                                                                 .when()
                                                                 .post(API + "/entry/EntryController")
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .path("Id")));
        // While DRAFT the pre-check reports the record editable (the Edit affordances stay live).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryController/" + cancellable.get() + "/mutable")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("mutable", equalTo(true)));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + cancellable.get() + "}")
                                                 .when()
                                                 .post(transitionRun)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(3)));
        // A record that does not exist is 404, never a 500 (#6540): the endpoint re-loads by id and
        // the absent case is its own answer, the way the guard violations below are theirs. A missing
        // id in the body stays 400 - that is a malformed request, not a missing record.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\": 999999}")
                                                 .when()
                                                 .post(transitionRun)
                                                 .then()
                                                 .statusCode(404)
                                                 .body("error", containsString("not found")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{}")
                                                 .when()
                                                 .post(transitionRun)
                                                 .then()
                                                 .statusCode(400));
        // ...a second cancel is rejected from the wrong status (409, record untouched)...
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + cancellable.get() + "}")
                                                 .when()
                                                 .post(transitionRun)
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", endsWith(".checks.actionStatusNotAllowed"))
                                                 .body("message", containsString(" is allowed only from "))
                                                 // The platform's one refusal body (#9547).
                                                 .body("status", equalTo(409))
                                                 .body("error", equalTo("Conflict"))
                                                 .body("requestId", notNullValue()));
        // ...and the when guard rejects a DRAFT entry with something paid, leaving it DRAFT.
        AtomicInteger guarded = new AtomicInteger();
        restAssuredExecutor.execute(() -> guarded.set(given().contentType("application/json")
                                                             .body("{\"Date\":\"2026-01-16\",\"Account\":2,\"Paid\":100}")
                                                             .when()
                                                             .post(API + "/entry/EntryController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + guarded.get() + "}")
                                                 .when()
                                                 .post(transitionRun)
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", endsWith(".checks.actionGuardNotMet"))
                                                 // the action and the record, never the guard's expression (#9359)
                                                 .body("message", containsString(" is not possible for this "))
                                                 .body("message", not(containsString("=="))));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .header("Accept-Language", "bg-BG")
                                                 .body("{\"id\":" + guarded.get() + "}")
                                                 .when()
                                                 .post(transitionRun)
                                                 .then()
                                                 .statusCode(409)
                                                 .body("message", containsString(" не е възможно за този запис ")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryController/" + guarded.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(1)));

        // send a document by e-mail, at its outermost layer: SendBill flips the status AND tries to
        // mail the bill's rendered PDF. This instance has no SMTP and no print template in the CMS,
        // so the send cannot succeed - and that must not matter: the transition is still a 200 with
        // the status written. (A regression here - an unguarded send - turns every mail
        // misconfiguration into a failed business transaction, which is exactly why the generated
        // controller wraps it.)
        AtomicInteger bill = new AtomicInteger();
        restAssuredExecutor.execute(() -> bill.set(given().contentType("application/json")
                                                          .body("{\"Note\":\"mailed bill\"}")
                                                          .when()
                                                          .post(API + "/bill/BillController")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("Id")));
        // A line change must refresh the header's expression-calculated field in the same recompute:
        // balanceDue (= amount) follows the aggregate the moment the line lands - it must never stay
        // null/stale until an explicit header save (the unpaid-invoice Balance printed empty).
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Amount\":250,\"Bill\":" + bill.get() + "}")
                                                 .when()
                                                 .post(API + "/bill/BillLineController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> {
            Object balanceDue = given().when()
                                       .get(API + "/bill/BillController/" + bill.get())
                                       .then()
                                       .statusCode(200)
                                       .extract()
                                       .path("BalanceDue");
            assertTrue(balanceDue instanceof Number && Math.abs(((Number) balanceDue).doubleValue() - 250.0) < 0.001,
                    "the calculated header field must follow the totals recompute, got: " + balanceDue);
        });
        // ...and the response says so: the flip is still a 200 with the status written, but the mail is
        // reported rather than swallowed (#7023) - a green answer on a delivery that never left is how
        // a document sits in SENT that nobody received.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + bill.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/SendBillTransition/run")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("record.Status", equalTo(2))
                                                 .body("notify.status", equalTo("failed")));
        // ...and the record itself carries the trace, so "which bills did not go out" is a filter
        // rather than a log search. The stamp lands on a document the send just FROZE
        // (immutableWhen: Status == 2), which is exactly why it goes through the repository's targeted
        // write and not the REST layer's guarded one.
        restAssuredExecutor.execute(() -> {
            Object outcome = given().when()
                                    .get(API + "/bill/BillController/" + bill.get())
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .path("SendOutcome");
            assertTrue(outcome instanceof String && ((String) outcome).startsWith("failed:"),
                    "the failed delivery must be stamped on the record with its reason, got: " + outcome);
        });
        // ...and the send froze the document, LINES INCLUDED (#6695). This is the whole point of the
        // inherited lock: a line write recomputes the header's totals, so accepting one here would
        // move the amount the mailed PDF was rendered from, on a document nobody may edit any more.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Amount\":999,\"Bill\":" + bill.get() + "}")
                                                 .when()
                                                 .post(API + "/bill/BillLineController")
                                                 .then()
                                                 .statusCode(409)
                                                 .body("messageKey", endsWith(".checks.masterImmutable")));
        restAssuredExecutor.execute(() -> {
            Object amount = given().when()
                                   .get(API + "/bill/BillController/" + bill.get())
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .path("Amount");
            assertTrue(amount instanceof Number && Math.abs(((Number) amount).doubleValue() - 250.0) < 0.001,
                    "a refused line write must leave the locked document's total untouched, got: " + amount);
        });

        // checks: requiredWhen guarded on a TO-ONE (#7237) - the guard must actually FIRE. The
        // condition is `Status == POSTED`, and the status FK is compared numerically because its Java
        // width is not knowable at generation (a cross-model target's key is typed by the owner's
        // .model, where a long is as legal as an integer). A boxed Objects.equals(Long, 2) never
        // holds, so the rule would look authored and enforce nothing - which is exactly what a
        // generated-source assertion alone cannot tell apart from a working guard.
        //
        // POSTED is the PostDoc button's status (#7553): a plain PUT of it is refused as a bypass of
        // the button, so the rule is exercised the one way a document gets posted - through the button,
        // whose targeted write reaches the rule in the repository (the gate derived from the condition).
        String postDoc = "/services/java/" + PROJECT + "/gen/events/emission/PostDocTransition/run";
        AtomicInteger toOneGuarded = new AtomicInteger();
        restAssuredExecutor.execute(() -> toOneGuarded.set(given().contentType("application/json")
                                                                  .body("{\"Date\":\"2026-01-18\",\"Amount\":10}")
                                                                  .when()
                                                                  .post(API + "/doc/DocController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + toOneGuarded.get() + "}")
                                                 .when()
                                                 .post(postDoc)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("A posted document must name its counterparty")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/doc/DocController/" + toOneGuarded.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(1)));
        // ...and the same post WITH a counterparty is accepted, so the guard is a condition and not a
        // plain `required` nobody authored - a draft without one saved fine above.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + toOneGuarded.get()
                                                         + ",\"Date\":\"2026-01-18\",\"Amount\":10,\"Party\":1}")
                                                 .when()
                                                 .put(API + "/doc/DocController/" + toOneGuarded.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + toOneGuarded.get() + "}")
                                                 .when()
                                                 .post(postDoc)
                                                 .then()
                                                 .statusCode(200));

        // ...and the GATED comparison against a literal (#7338): a zero-amount document is a perfectly
        // good DRAFT, and is refused only when the write carries the POSTED status - the gate is the
        // whole point, and a check that fired on the draft would be the itemsMin mis-authoring that
        // refused every submission in the field.
        AtomicInteger gatedCompare = new AtomicInteger();
        restAssuredExecutor.execute(() -> gatedCompare.set(given().contentType("application/json")
                                                                  .body("{\"Date\":\"2026-01-19\",\"Amount\":0,\"Party\":1}")
                                                                  .when()
                                                                  .post(API + "/doc/DocController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + gatedCompare.get() + "}")
                                                 .when()
                                                 .post(postDoc)
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("A posted document must carry a positive amount")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + gatedCompare.get()
                                                         + ",\"Date\":\"2026-01-19\",\"Amount\":25,\"Party\":1}")
                                                 .when()
                                                 .put(API + "/doc/DocController/" + gatedCompare.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + gatedCompare.get() + "}")
                                                 .when()
                                                 .post(postDoc)
                                                 .then()
                                                 .statusCode(200));

        // postings: posting a Doc creates the balanced Entry (async handler - poll)...
        AtomicInteger doc = new AtomicInteger();
        restAssuredExecutor.execute(() -> doc.set(given().contentType("application/json")
                                                         .body("{\"Date\":\"2026-01-17\",\"Amount\":250,\"Party\":1}")
                                                         .when()
                                                         .post(API + "/doc/DocController")
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + doc.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/PostDocTransition/run")
                                                 .then()
                                                 .statusCode(200));
        AtomicInteger originalEntry = new AtomicInteger();
        restAssuredExecutor.execute(() -> originalEntry.set(given().when()
                                                                   .get(API + "/entry/EntryController")
                                                                   .then()
                                                                   .statusCode(200)
                                                                   .body("findAll { it.Doc == " + doc.get()
                                                                           + " && it.Storno == null }.size()", equalTo(1))
                                                                   .extract()
                                                                   .path("find { it.Doc == " + doc.get() + " && it.Storno == null }.Id")),
                30);
        // source-FK copy (#6533): the debit line copied Doc.Party as its dimension; the credit line
        // (no Party cell) carries none.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Entry == " + originalEntry.get() + " && it.Party == 1 }.size()",
                                                         equalTo(1))
                                                 .body("findAll { it.Entry == " + originalEntry.get() + " && it.Party == null }.size()",
                                                         equalTo(1)));
        // ...and reverses: voiding the Doc creates the red storno - the SAME lines negated on the
        // SAME sides, linked to the original through the storno self-relation.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + doc.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/VoidDocTransition/run")
                                                 .then()
                                                 .statusCode(200));
        AtomicInteger reversalEntry = new AtomicInteger();
        restAssuredExecutor.execute(() -> reversalEntry.set(given().when()
                                                                   .get(API + "/entry/EntryController")
                                                                   .then()
                                                                   .statusCode(200)
                                                                   .body("findAll { it.Doc == " + doc.get() + " && it.Storno == "
                                                                           + originalEntry.get() + " }.size()", equalTo(1))
                                                                   .extract()
                                                                   .path("find { it.Doc == " + doc.get() + " && it.Storno == "
                                                                           + originalEntry.get() + " }.Id")),
                30);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Entry == " + reversalEntry.get()
                                                         + " && it.Debit != null && it.Debit < 0 }.size()", equalTo(1))
                                                 .body("findAll { it.Entry == " + reversalEntry.get()
                                                         + " && it.Credit != null && it.Credit < 0 }.size()", equalTo(1))
                                                 // storno carry-through (#6533): the reversal's debit line
                                                 // carries the SAME Party dimension, unnegated.
                                                 .body("findAll { it.Entry == " + reversalEntry.get() + " && it.Party == 1 }.size()",
                                                         equalTo(1)));

        // lifecycle at the outermost layer: the two transitions above walked the graph (DRAFT ->
        // POSTED -> CANCELLED) and both returned 200. What the declaration adds is everything ELSE
        // being refused - through the plain REST surface, which no transition guard covers.
        //
        // (1) A move no edge declares: the voided Doc dragged back to DRAFT.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + doc.get() + ",\"Date\":\"2026-01-17\",\"Amount\":250,\"Status\":1}")
                                                 .when()
                                                 .put(API + "/doc/DocController/" + doc.get())
                                                 .then()
                                                 .statusCode(400));
        // The record is untouched - a rejected move must not half-write.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/doc/DocController/" + doc.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(3)));
        // (2) A move the graph DOES declare still goes through the same guard: an edit that leaves
        // the status where it stands is not a move at all.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + doc.get() + ",\"Date\":\"2026-01-17\",\"Amount\":260,\"Status\":3}")
                                                 .when()
                                                 .put(API + "/doc/DocController/" + doc.get())
                                                 .then()
                                                 .statusCode(200));
        // (3) Entering the lifecycle anywhere but at its declared start: a Doc filed as POSTED. POSTED
        // is the PostDoc button's status, so the controller refuses it first as a bypass of the button
        // (#7553, 409) - the repository's lifecycle start guard stands behind it for every other writer.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Date\":\"2026-01-19\",\"Amount\":10,\"Status\":2}")
                                                 .when()
                                                 .post(API + "/doc/DocController")
                                                 .then()
                                                 .statusCode(409));

        // postings onCreate (#6421): a booked Payment has no status lifecycle - its INSERT posts
        // the balanced Entry (async handler - poll), back-referenced through Entry.Payment.
        AtomicInteger payment = new AtomicInteger();
        restAssuredExecutor.execute(() -> payment.set(given().contentType("application/json")
                                                             .body("{\"Date\":\"2026-01-18\",\"Amount\":90}")
                                                             .when()
                                                             .post(API + "/payment/PaymentController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .path("Id")));
        AtomicInteger paymentEntry = new AtomicInteger();
        restAssuredExecutor.execute(() -> paymentEntry.set(given().when()
                                                                  .get(API + "/entry/EntryController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .body("findAll { it.Payment == " + payment.get() + " }.size()",
                                                                          equalTo(1))
                                                                  .extract()
                                                                  .path("find { it.Payment == " + payment.get() + " }.Id")),
                30);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/entry/EntryLineController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Entry == " + paymentEntry.get() + " && it.Debit != null }.size()",
                                                         equalTo(1))
                                                 .body("findAll { it.Entry == " + paymentEntry.get() + " && it.Credit != null }.size()",
                                                         equalTo(1)));

        // personal: the my-surface lists ONLY the current user's rows, with the sensitive field
        // stripped; a foreign record is a 404 (indistinguishable from missing).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimMyController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("[0].Note", equalTo("mine"))
                                                 .body("[0].Rate", nullValue()),
                30);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimMyController/2")
                                                 .then()
                                                 .statusCode(404));
        // The power surface is unaffected: all rows, sensitive values included.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(2))
                                                 .body("[0].Rate", equalTo(50.0F)));

        // Writes force the owner and ignore the sensitive field, whatever the client sends.
        AtomicInteger ownClaim = new AtomicInteger();
        restAssuredExecutor.execute(() -> ownClaim.set(given().contentType("application/json")
                                                              .body("{\"Note\":\"spoofed\",\"Person\":2,\"Rate\":999,\"Period\":\"2026-07\"}")
                                                              .when()
                                                              .post(API + "/claim/ClaimMyController")
                                                              .then()
                                                              .statusCode(200)
                                                              .body("Person", equalTo(1))
                                                              .body("Rate", nullValue())
                                                              // label: the stored display name computed on write -
                                                              // the \"{note}\" ({Person.name}) {period|yyyy MMMM}; the
                                                              // month value formats through the pattern, never the raw
                                                              // 2026-07, and the pattern's own quotes survive the Java
                                                              // literal they are written into (#7295).
                                                              .body("Name", equalTo("the \"spoofed\" (Admin) 2026 July"))
                                                              .extract()
                                                              .path("Id")));

        // history, the other half of the trail: the SYSTEM attribution. Creating this claim started
        // its process, and the trigger wrote the instance id back onto the record - a write no person
        // made. Without the source column that write is indistinguishable in the trail from the user's
        // own edit one row above it, which is the first thing a supervisory audit asks about.
        // (Asynchronous: the trigger reacts to the create event, hence the retry.)
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimController/" + ownClaim.get() + "/history")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Property == 'ProcessId' }.Source", hasItem("SYSTEM"))
                                                 .body("findAll { it.Operation == 'CREATE' && it.Property == 'Note' }.Source",
                                                         hasItem("USER")),
                30);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"edited\",\"Person\":2,\"Rate\":999}")
                                                 .when()
                                                 .put(API + "/claim/ClaimMyController/1")
                                                 .then()
                                                 .statusCode(200));
        // #8302: the personal controller refuses an IBAN whose check digits fail, as the power one does.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"edited\",\"PayoutIban\":\"BG00BNBG96611020345678\"}")
                                                 .when()
                                                 .put(API + "/claim/ClaimMyController/1")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo("PayoutIban")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimController/1")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Note", equalTo("edited"))
                                                 .body("Person", equalTo(1))
                                                 .body("Rate", equalTo(50.0F))
                                                 .body("Name", equalTo("the \"edited\" (Admin)")));

        // The personal-assignee task landed in the owner's (admin's) Inbox - assigned, not just
        // claimable (the trigger + BPMN chain resolved the identity mapping at start time).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/inbox/tasks?type=assigned")
                                                 .then()
                                                 .statusCode(200)
                                                 .body(org.hamcrest.Matchers.containsString("Confirm")),
                30);

        // ...and the row says what it is ABOUT (#7077): the subject locators the trigger seeded travel
        // with the listing. They ride the task query itself now - one statement for the whole inbox
        // instead of a variable read per task on every 30 s poll (#7141) - so a listing that lost them
        // would silently go back to reading `Ref <id>`.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/inbox/tasks?type=assigned")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.name == 'Confirm' }.subject.url", notNullValue())
                                                 .body("find { it.name == 'Confirm' }.subject.fields.property", hasItem("Name"))
                                                 // ...and the record's key is the WHOLE number the generated controller's
                                                 // integer path parameter accepts (#7373): started as an untyped JSON
                                                 // number it used to reach the variable store as a Double, so the locator
                                                 // read "1.0" and the card could not load the record it exists to show.
                                                 .body("find { it.name == 'Confirm' }.subject.id",
                                                         org.hamcrest.Matchers.matchesPattern("\\d+")),
                30);

        // ...and the record knows about the instance that task belongs to: the trigger stamped the
        // started instance's id back onto it. That stamp is the at-most-once guard, so an unstamped
        // ProcessId is not a cosmetic gap - the instance is untracked and the next qualifying event
        // starts a second one (#6815). It also pins the ordering the listener depends on: the write-back
        // must survive whatever the entity layers onto a targeted write (this entity carries a `label:`,
        // so its repository overrides that path).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Note == 'spoofed' && it.ProcessId != null && it.ProcessId != '' }.size()",
                                                         equalTo(1)),
                30);

        // The composition child guards through its parent: the foreign claim's lines are a 404,
        // creating a line under a foreign claim is a 404, under my own claim it works.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimLineMyController?Claim=2")
                                                 .then()
                                                 .statusCode(404));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Claim\":2,\"Amount\":10}")
                                                 .when()
                                                 .post(API + "/claim/ClaimLineMyController")
                                                 .then()
                                                 .statusCode(404));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Claim\":1,\"Amount\":10}")
                                                 .when()
                                                 .post(API + "/claim/ClaimLineMyController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimLineMyController?Claim=1")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1)));
        // A parent id that is not a number is the caller's mistake (#8099): a 400 about the parameter,
        // the platform catalog's sentence with the parameter in `field` (#8856), on the personal and the
        // power list of the child alike - never a 500, and never the JDK's NumberFormatException text.
        for (String list : List.of("/claim/ClaimLineMyController?Claim=abc", "/claim/ClaimLineController?Claim=abc")) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .get(API + list)
                                                     .then()
                                                     .statusCode(400)
                                                     .body("message", equalTo("The value entered is not valid."))
                                                     .body("field", equalTo("Claim"))
                                                     .body(not(containsString("For input string")))
                                                     .body(not(containsString("Exception"))));
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimLineController?Claim=1")
                                                 .then()
                                                 .statusCode(200));

        // ---- A status roll-up lets go (#7016): a pledge paid in full is SETTLED, and when its only
        // payment is deleted it is OPEN again - the status the payment found, not a declared one - with
        // the displaced-status memory cleared. Before the fix the pledge stayed SETTLED owing everything.
        AtomicReference<Integer> pledgeId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> pledgeId.set(given().contentType("application/json")
                                                              .body("{\"Total\":1000,\"Status\":1}")
                                                              .when()
                                                              .post(API + "/pledge/PledgeController")
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .path("Id")));
        AtomicReference<Integer> pledgePaymentId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> pledgePaymentId.set(given().contentType("application/json")
                                                                     .body("{\"Pledge\":" + pledgeId.get() + ",\"Amount\":1000}")
                                                                     .when()
                                                                     .post(API + "/pledge/PledgePaymentController")
                                                                     .then()
                                                                     .statusCode(200)
                                                                     .extract()
                                                                     .path("Id")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/pledge/PledgeController/" + pledgeId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", equalTo(1000.0F))
                                                 .body("Balance", equalTo(0.0F))
                                                 .body("Status", equalTo(3))
                                                 .body("DisplacedStatus", equalTo(1)),
                30);
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(API + "/pledge/PledgePaymentController/" + pledgePaymentId.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/pledge/PledgeController/" + pledgeId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Paid", equalTo(0.0F))
                                                 .body("Balance", equalTo(1000.0F))
                                                 .body("Status", equalTo(1))
                                                 .body("DisplacedStatus", nullValue()),
                30);

        // ---- Both capacities of a junction are enforced (#7448): a payment may exceed neither its
        // pledge's total nor its fund's budget. The fund guard is the SECOND declaration, the one that
        // used to be dropped at Generate with nothing in the output saying so - allocating 2000 out of a
        // 1500 budget while every check reported success.
        AtomicReference<Integer> fundId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> fundId.set(given().contentType("application/json")
                                                            .body("{\"Budget\":1500}")
                                                            .when()
                                                            .post(API + "/pledgefund/PledgeFundController")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Id")));
        AtomicReference<Integer> firstPledge = new AtomicReference<>();
        restAssuredExecutor.execute(() -> firstPledge.set(given().contentType("application/json")
                                                                 .body("{\"Total\":1000,\"Status\":1}")
                                                                 .when()
                                                                 .post(API + "/pledge/PledgeController")
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .path("Id")));
        AtomicReference<Integer> secondPledge = new AtomicReference<>();
        restAssuredExecutor.execute(() -> secondPledge.set(given().contentType("application/json")
                                                                  .body("{\"Total\":1000,\"Status\":1}")
                                                                  .when()
                                                                  .post(API + "/pledge/PledgeController")
                                                                  .then()
                                                                  .statusCode(200)
                                                                  .extract()
                                                                  .path("Id")));
        // Within both capacities: 1000 of a 1000 pledge, 1000 of a 1500 budget.
        AtomicReference<Integer> firstAllocation = new AtomicReference<>();
        restAssuredExecutor.execute(() -> firstAllocation.set(given().contentType("application/json")
                                                                     .body("{\"Pledge\":" + firstPledge.get() + ",\"Fund\":" + fundId.get()
                                                                             + ",\"Amount\":1000}")
                                                                     .when()
                                                                     .post(API + "/pledge/PledgePaymentController")
                                                                     .then()
                                                                     .statusCode(200)
                                                                     .extract()
                                                                     .path("Id")));
        // The FIRST guard still refuses: 1500 against a 1000 pledge, whatever the fund has left.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Pledge\":" + secondPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":1500}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("The Pledge capacity is exceeded"))
                                                 .body("messageKey", endsWith(".checks.capacityExceeded"))
                                                 .body("field", equalTo("Amount")));
        // ...in the request's language (#9072): the same refusal asked in Bulgarian is the catalog's
        // Bulgarian sentence with the same key and figures, never the English one.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .header("Accept-Language", "bg")
                                                 .body("{\"Pledge\":" + secondPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":1500}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("е надхвърлен: капацитет"))
                                                 .body("message", containsString("заявени 1500"))
                                                 .body("messageKey", endsWith(".checks.capacityExceeded"))
                                                 .body("field", equalTo("Amount")));
        // ...and so does the SECOND: 1000 more is inside the other pledge's total but overdraws the fund,
        // which has 500 left. This is the request that used to return 200.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Pledge\":" + secondPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":1000}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(400)
                                                 // ...in the AUTHORED words (#7542): `message:` with its
                                                 // four figures spliced in where the author placed them.
                                                 .body(containsString("This fund has only 500.00 left of 1500.00"))
                                                 .body(containsString("this allocation asks 1000"))
                                                 .body("messageKey", endsWith(".checks.PledgePayment_rollupGuard_Fund_Budget"))
                                                 .body("field", equalTo("Amount")));
        // The authored message is a catalog entry of the model too: a Bulgarian request is answered
        // under the same key with the figures as parameters, so a bg catalog of the model translates it.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .header("Accept-Language", "bg")
                                                 .body("{\"Pledge\":" + secondPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":1000}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("messageKey", endsWith(".checks.PledgePayment_rollupGuard_Fund_Budget"))
                                                 .body("messageParams.requested", notNullValue())
                                                 .body("messageParams.remaining", notNullValue()));
        // What fits under both is still accepted, and the fund's own roll-up follows it.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Pledge\":" + secondPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":500}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/pledgefund/PledgeFundController/" + fundId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Allocated", equalTo(1500.0F))
                                                 .body("Unallocated", equalTo(0.0F)),
                30);
        // ---- WHICH rows the capacity counts (#7542). The fund is exhausted, so a further allocation is
        // refused - in the AUTHORED words, which is the whole point of `message:`.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Pledge\":" + secondPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":100}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString("This fund has only"))
                                                 .body(containsString("this allocation asks")));
        // Cancel the first allocation. Without the filter it would go on consuming the budget for ever
        // and the replacement below could never be made - the defect the issue reports.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + firstAllocation.get() + ",\"Pledge\":" + firstPledge.get()
                                                         + ",\"Fund\":" + fundId.get() + ",\"Amount\":1000,\"Status\":2}")
                                                 .when()
                                                 .put(API + "/pledge/PledgePaymentController/" + firstAllocation.get())
                                                 .then()
                                                 .statusCode(200));
        // The asynchronous recompute reads the same filter, so the stored balance follows: 500 of 1500.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/pledgefund/PledgeFundController/" + fundId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Allocated", equalTo(500.0F))
                                                 .body("Unallocated", equalTo(1000.0F)),
                30);
        // ...and the synchronous guard agrees: the replacement allocation now fits. It is filed against a
        // THIRD pledge, because the filter is per roll-up: the pledge's own `paid` sum declares none, so
        // it still counts the cancelled row and its own ceiling is unmoved - which is the point.
        AtomicReference<Integer> thirdPledge = new AtomicReference<>();
        restAssuredExecutor.execute(() -> thirdPledge.set(given().contentType("application/json")
                                                                 .body("{\"Total\":1000,\"Status\":1}")
                                                                 .when()
                                                                 .post(API + "/pledge/PledgeController")
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Pledge\":" + thirdPledge.get() + ",\"Fund\":" + fundId.get()
                                                         + ",\"Amount\":1000}")
                                                 .when()
                                                 .post(API + "/pledge/PledgePaymentController")
                                                 .then()
                                                 .statusCode(200));

        // ---- Act as (delegated entry): an entitled user arms an acting identity for the SESSION
        // and the personal surfaces serve THAT person's world - the manager-does-the-entry mode.
        // The override lives in the server-side session, so the sequence pins one session.
        restAssuredExecutor.execute(() -> {
            io.restassured.filter.session.SessionFilter session = new io.restassured.filter.session.SessionFilter();
            given().filter(session)
                   .when()
                   .get("/services/core/actas")
                   .then()
                   .statusCode(200)
                   .body("entitled", equalTo(true))
                   .body("actingAs", nullValue());
            given().filter(session)
                   .contentType("application/json")
                   .body("{\"username\":\"other@example.com\"}")
                   .when()
                   .put("/services/core/actas")
                   .then()
                   .statusCode(200)
                   .body("actingAs", equalTo("other@example.com"));
            // The my list now serves the ACTING person's rows - and the sensitive strip still holds.
            given().filter(session)
                   .when()
                   .get(API + "/claim/ClaimMyController")
                   .then()
                   .statusCode(200)
                   .body("findAll { it.Person != 2 }.size()", equalTo(0))
                   .body("findAll { it.Note == 'foreign' }.size()", equalTo(1))
                   .body("[0].Rate", nullValue());
            // A write goes under the ACTING identity, while the audit column keeps the REAL user -
            // the record shows whose it is AND who really entered it.
            given().filter(session)
                   .contentType("application/json")
                   .body("{\"Note\":\"delegated\",\"Rate\":123}")
                   .when()
                   .post(API + "/claim/ClaimMyController")
                   .then()
                   .statusCode(200)
                   .body("Person", equalTo(2))
                   .body("Rate", nullValue())
                   .body("CreatedBy", equalTo("admin"));
            // personalReadOnly still refuses writes - acting as the owner does not grant authoring.
            given().filter(session)
                   .contentType("application/json")
                   .body("{\"Days\":5}")
                   .when()
                   .post(API + "/balance/BalanceMyController")
                   .then()
                   .statusCode(403);
            // Disarm restores self - the my list is the real user's again.
            given().filter(session)
                   .when()
                   .delete("/services/core/actas")
                   .then()
                   .statusCode(200)
                   .body("actingAs", nullValue());
            given().filter(session)
                   .when()
                   .get(API + "/claim/ClaimMyController")
                   .then()
                   .statusCode(200)
                   .body("findAll { it.Person != 1 }.size()", equalTo(0));
            // Person's register of its claims (#8062) reads them through this very search - and the
            // audit columns it shows are there: when the delegated claim was opened, and by whom.
            given().filter(session)
                   .contentType("application/json")
                   .body("{\"equals\":{\"Person\":2}}")
                   .when()
                   .post(API + "/claim/ClaimController/search")
                   .then()
                   .statusCode(200)
                   .body("find { it.Note == 'delegated' }.CreatedAt", notNullValue())
                   .body("find { it.Note == 'delegated' }.CreatedBy", equalTo("admin"));
        });
        // While armed, the Inbox's assignee query serves the ACTING person's personal-assigned
        // tasks - the delegated claim's confirm task, which the real user could never see before.
        // Retried (the task spawns off the create event); every step here is idempotent.
        restAssuredExecutor.execute(() -> {
            io.restassured.filter.session.SessionFilter session = new io.restassured.filter.session.SessionFilter();
            given().filter(session)
                   .contentType("application/json")
                   .body("{\"username\":\"other@example.com\"}")
                   .when()
                   .put("/services/core/actas")
                   .then()
                   .statusCode(200);
            given().filter(session)
                   .when()
                   .get("/services/inbox/tasks?type=assigned")
                   .then()
                   .statusCode(200)
                   .body("findAll { it.assignee == 'other@example.com' }.size()", greaterThanOrEqualTo(1));
            given().filter(session)
                   .when()
                   .delete("/services/core/actas")
                   .then()
                   .statusCode(200);
        }, 30);

        // Personal Shell (phase C): the shell page is served and aggregates the published personal
        // perspective through the application-personal-perspectives extension point.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/web/personal/index.html")
                                                 .then()
                                                 .statusCode(200));
        // Assert the perspective is INSIDE the shell's navigation group, not merely present somewhere in
        // the response: the aggregator places perspectives by group, and one it cannot place used to be
        // dropped, leaving the group rendered empty with no diagnostic anywhere (#6646).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/js/platform-core/extension-services/perspectives.js?extensionPoints=application-personal-perspectives")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("perspectives.find { it.id == 'personal' }.items.id",
                                                         hasItem("emission-test-my-Claim")),
                30);

        // partner: the partner controller scopes to the logged-in partner (admin -> Person 1); a
        // created PartnerTicket comes back with the owner forced and the sensitive field stripped.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Subject\":\"help\",\"Secret\":99}")
                                                 .when()
                                                 .post(API + "/partnerticket/PartnerTicketPartnerController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Person", equalTo(1))
                                                 .body("Secret", nullValue()));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/partnerticket/PartnerTicketPartnerController")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1)));
        // The partner list of a child refuses a non-numeric parent id the same way (#8099), and still
        // serves the partner's own ticket.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/partnerticket/PartnerTicketStampPartnerController?PartnerTicket=abc")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("The value entered is not valid."))
                                                 .body("field", equalTo("PartnerTicket"))
                                                 .body(not(containsString("For input string"))));
        AtomicReference<Integer> partnerTicket = new AtomicReference<>();
        restAssuredExecutor.execute(() -> partnerTicket.set(given().when()
                                                                   .get(API + "/partnerticket/PartnerTicketPartnerController")
                                                                   .then()
                                                                   .statusCode(200)
                                                                   .extract()
                                                                   .path("[0].Id")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/partnerticket/PartnerTicketStampPartnerController?PartnerTicket="
                                                         + partnerTicket.get())
                                                 .then()
                                                 .statusCode(200));
        // ADMINISTRATION shell: the shell page is served, aggregates this module's admin perspective
        // through its own disjoint extension point, and the generated admin page itself serves.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/web/admin/index.html")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/js/platform-core/extension-services/perspectives.js?extensionPoints=application-admin-perspectives")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("perspectives.find { it.id == 'admin' }.items.id", hasItem(PROJECT + "-admin")),
                30);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/web/" + PROJECT + "/gen/emission/admin/index.html")
                                                 .then()
                                                 .statusCode(200));
        // The promise that makes this surface safe: an admin correction goes through the SAME power
        // controller, so an append-only record is still rejected (409) - the administrator sees the
        // reason, never a silent bypass.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + snapshot.get() + ",\"Payload\":\"admin tamper\"}")
                                                 .when()
                                                 .put(API + "/snapshot/SnapshotController/" + snapshot.get())
                                                 .then()
                                                 .statusCode(409));

        // Partner shell: served + aggregates the published partner perspective (the disjoint point).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/web/partner/index.html")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/js/platform-core/extension-services/perspectives.js?extensionPoints=application-partner-perspectives")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("perspectives.find { it.id == 'partner' }.items.id",
                                                         hasItem("emission-test-partner-PartnerTicket")),
                30);

        // personalReadOnly: the scoped read serves 200 (the owner sees their own rows), but a write
        // to the personal surface is refused 403 - the see-only guarantee at the outermost layer.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/balance/BalanceMyController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Days\":5}")
                                                 .when()
                                                 .post(API + "/balance/BalanceMyController")
                                                 .then()
                                                 .statusCode(403));

        assertPreservationReportsDiscardRuntime();
        assertManyToManyRuntime();
        assertInboundSourcesRuntime();
        assertOutboundDepartureRuntime();
        assertExpansionLifecycleRuntime();
        assertBpmEventsRuntime();
        assertResolveTransitionRuntime();
        assertGeneratesStepAxisRuntime();
        assertGeneratesItemsRuleRuntime();
        assertStalenessSweepRuntime();
        assertScheduledJobsRegistered();
        assertFileFamiliesRuntime();
    }

    /**
     * The staleness sweep really runs (#7384): a {@code where} moment must reach the query in the shape
     * the queried COLUMN carries, and the {@code audit: true} timestamp columns this construct exists
     * to query are {@code java.time.Instant}s.
     *
     * <p>
     * Nothing below this layer can show it. {@code Criteria} takes an {@code Object}, so a
     * {@code LocalDateTime} compiles; Hibernate then refuses to bind it and the tick throws before it
     * reads a row, which is why triggering the job - the Jobs perspective's play button, run
     * synchronously on the Java engine - is the assertion: a 200 cannot come back without the whole
     * query having been built and bound. The schedule's own cron never fires inside a test run.
     */
    private void assertStalenessSweepRuntime() {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("[]")
                                                 .when()
                                                 .post("/services/jobs/trigger/gen.events.emission.StaleClaimsJob")
                                                 .then()
                                                 .statusCode(200),
                30);
    }

    /**
     * Every schedule of the fixture is a registered, enabled job on the shared scheduler (#8235).
     *
     * <p>
     * The emitted text cannot show this. Four of the schedules are declared Spring-style, with
     * day-of-month AND day-of-week set, which the Quartz parser refuses; before the fix the generated
     * {@code cron()} was handed over unchanged, and the registration saved the {@code Job} row and then
     * failed the trigger build - so {@code /services/jobs} listed the job as enabled while it never
     * fired, and the only trace was a WARN per reconciliation pass. The consumer now writes no row for
     * a cron the scheduler cannot run, so a listed, enabled row is one Quartz accepted. The
     * registration lands asynchronously after the publish, hence the retry.
     */
    private void assertScheduledJobsRegistered() {
        for (String job : List.of("MonthlyClaimsJob", "OverdueBillsJob", "BillDunningJob", "StuckBillsJob", "StaleClaimsJob")) {
            String name = "gen.events.emission." + job;
            restAssuredExecutor.execute(() -> given().when()
                                                     .get("/services/jobs")
                                                     .then()
                                                     .statusCode(200)
                                                     .body("findAll { it.name == '" + name + "' && it.enabled == true }.size()",
                                                             equalTo(1)),
                    30);
        }
    }

    /**
     * The source-row rule of a create-from's mirror items block, end to end (#7091): which of the
     * source document's rows become lines, and what an unqualified one costs.
     *
     * <p>
     * Only this layer shows the three things the rule is for. A rule that qualifies SOME rows must
     * produce a document of exactly those (the skip reading); a rule that qualifies NONE must refuse
     * rather than commit a header with no lines at all - the harder of the two failures to notice,
     * since the document exists and counts as the period's billing; and a {@code refuse:} rule must
     * stop the run naming the offending rows, which is the reading a document whose rejected lines must
     * not be silently dropped needs. Asserting the emitted source cannot show any of it: the
     * unqualified rows have to really not be there, and the refusals have to really be 4xx.
     *
     * <p>
     * The nights are the {@code nights} expansion's own rows, spread from the stay's total - so the
     * fixture is the model's, not a hand-built child set, and the day rule is read against the clock of
     * the run exactly as a schedule's query is.
     */
    private void assertGeneratesItemsRuleRuntime() {
        java.time.LocalDate today = java.time.LocalDate.now();
        // Four nights, three of them already past: the day rule qualifies exactly three.
        int mixed = createStay(today.minusDays(2), today.plusDays(1), 400);
        // Three nights, all in the future and all spread from a zero total: neither rule qualifies a
        // single one of them.
        int unqualified = createStay(today.plusDays(1), today.plusDays(3), 0);
        restAssuredExecutor.execute(() -> assertEquals(4, stayNights(mixed).size(), "the mixed stay must expand into four nights"), 60);
        restAssuredExecutor.execute(
                () -> assertEquals(3, stayNights(unqualified).size(), "the unqualified stay must expand into three nights"), 60);

        // The skip reading: the bill carries the three past nights and not the future one.
        AtomicInteger bill = new AtomicInteger();
        AtomicReference<String> billNumber = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            io.restassured.path.json.JsonPath created = io.restassured.path.json.JsonPath.from(given().contentType("application/json")
                                                                                                      .body("{\"id\":" + mixed + "}")
                                                                                                      .when()
                                                                                                      .post("/services/java/" + PROJECT
                                                                                                              + "/gen/events/emission/BillFromStayGenerate/run")
                                                                                                      .then()
                                                                                                      .statusCode(200)
                                                                                                      .extract()
                                                                                                      .asString());
            bill.set(created.getInt("Id"));
            billNumber.set(created.getString("Number"));
        });
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/bill/BillLineController?Bill=" + bill.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(3)),
                30);

        // A refused run must cost NOTHING (#7224). The Bill's save records its History create entry
        // outside the unit of work (and, before #8113, allocated its document number there too), which
        // the rollback of a refusal fired AFTER the save could not undo: every refused click spent a
        // number of a gap-free series and left the trail of a document that never existed. The trail is
        // read as CREATE rows only, because the BillFlow process the bill above started writes its
        // ProcessId back on its own time.
        long billsRecorded = billHistoryCreates();

        // The refusal reading: every night fails the amount rule, so the run stops with the authored
        // message rather than leaving them out - and it names the rows to go and fix.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + unqualified + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/CheckedBillFromStayGenerate/run")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", containsString("Stay night carries no \"amount\"")));

        // No rule qualifies a row, so the document would have no lines at all - refused, not committed.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + unqualified + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/BillFromStayGenerate/run")
                                                 .then()
                                                 .statusCode(400)
                                                 .body(containsString("would have no lines")));

        assertEquals(billsRecorded, billHistoryCreates(), "a refused create-from must leave no history entry - its document never existed");
        // ...nor a spent number: the next Bill minted takes the number right after the one above. A
        // click create-from keeps no at-most-once guard, so the same stay is simply billed again.
        AtomicReference<String> nextNumber = new AtomicReference<>();
        restAssuredExecutor.execute(() -> nextNumber.set(io.restassured.path.json.JsonPath.from(given().contentType("application/json")
                                                                                                       .body("{\"id\":" + mixed + "}")
                                                                                                       .when()
                                                                                                       .post("/services/java/" + PROJECT
                                                                                                               + "/gen/events/emission/BillFromStayGenerate/run")
                                                                                                       .then()
                                                                                                       .statusCode(200)
                                                                                                       .extract()
                                                                                                       .asString())
                                                                                          .getString("Number")));
        assertEquals(nextBillNumber(billNumber.get()), nextNumber.get(),
                "a refused create-from must not spend a document number - the next Bill minted must take the very next one");
    }

    /** The number the Bill series hands out right after the given one: same prefix, same width. */
    private static String nextBillNumber(String number) {
        String digits = number.substring(BILL_NUMBER_PREFIX.length());
        return BILL_NUMBER_PREFIX + String.format("%0" + digits.length() + "d", Integer.parseInt(digits) + 1);
    }

    /**
     * How many Bill creates the history trail has recorded. A CREATE writes one row per tracked
     * property, so the count moves by a whole record's worth at a time - what matters here is that a
     * refused run moves it by nothing.
     */
    private long billHistoryCreates() {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement();
                ResultSet count = statement.executeQuery("SELECT COUNT(*) FROM \"EMISSION_BILL_HISTORY\" WHERE \"Operation\" = 'CREATE'")) {
            assertTrue(count.next(), "the Bill history table must be readable");
            return count.getLong(1);
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to count the Bill history's create rows", ex);
        }
    }

    /** A stay whose nights the {@code nights} expansion spreads the given total across. */
    private int createStay(java.time.LocalDate from, java.time.LocalDate to, int total) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body("{\"FromDate\":\"" + from + "\",\"ToDate\":\"" + to + "\",\"Total\":" + total
                                                                + "}")
                                                        .when()
                                                        .post(API + "/stay/StayController")
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")));
        return id.get();
    }

    /**
     * The register lookup end to end (#6712), and specifically what happens once it succeeds: the
     * resolved relation and the routing status are written, and the create-from bound to that
     * transition mints its document - with nobody clicking anything.
     *
     * <p>
     * The last step is the one worth having. The lookup persists through a targeted write, which
     * publishes no event, so an automatic resolution used to reach no consumer at all while a manual
     * transition on the same entity reached every one of them - the automation's primary path silently
     * doing nothing, its fallback working, and no log line either way. Asserting only that the
     * Inspector was filled in would still pass in that world.
     */
    private void assertResolveTransitionRuntime() {
        String patrolApi = API + "/patrol/PatrolController";
        AtomicInteger patrol = new AtomicInteger();
        // Zone 1 has two duties; this date falls inside the SECOND window only.
        restAssuredExecutor.execute(() -> patrol.set(given().contentType("application/json")
                                                            .body("{\"Zone\":1,\"VisitedAt\":\"2021-06-15\"}")
                                                            .when()
                                                            .post(patrolApi)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Id")));
        // The lookup runs off the create event, so it lands after the POST returns.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(patrolApi + "/" + patrol.get())
                                                 .then()
                                                 .statusCode(200)
                                                 // Inspector 2, not 1: the covering period decided it, not the zone alone.
                                                 .body("Inspector", equalTo(2))
                                                 .body("Outcome", equalTo("found"))
                                                 .body("Status", equalTo(2)),
                90);
        // The transition the lookup wrote must have reached the create-from bound to it.
        restAssuredExecutor.execute(() -> {
            io.restassured.path.json.JsonPath reports = given().when()
                                                               .get(API + "/patrolreport/PatrolReportController")
                                                               .then()
                                                               .statusCode(200)
                                                               .extract()
                                                               .jsonPath();
            assertEquals(1, reports.getList("findAll { it.Patrol == " + patrol.get() + " }")
                                   .size(),
                    "the create-from bound to onTransition must mint its document from an AUTOMATIC resolution, "
                            + "not only from a transition button");
        }, 90);
    }

    /**
     * The step axis and both cardinalities of an event-driven create-from (#6800) at the outermost
     * layer, on ONE shipment whose all-serviceTask flow runs by itself: the two appending create-froms
     * bound to two moments of it append TWO log rows for that single source - sharing the target AND
     * the back-reference, which is exactly what {@code mode: once} makes impossible - and clicking the
     * kept button appends a THIRD, because append is the absence of a guard rather than a state-aware
     * one. The at-most-once create-from bound to the SAME moment mints exactly one summary, and a click
     * after the event hands back that one instead of a second.
     */
    private void assertGeneratesStepAxisRuntime() {
        AtomicInteger shipmentId = new AtomicInteger();
        restAssuredExecutor.execute(() -> shipmentId.set(given().contentType("application/json")
                                                                .body("{\"Note\":\"crate 7\"}")
                                                                .when()
                                                                .post(API + "/shipment/ShipmentController")
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .path("Id")));

        // Both moments of the process fired and each appended its own row - the step topic reached a
        // create-from, which no construct could do before, and the second rule was NOT swallowed by the
        // first one's back-reference.
        restAssuredExecutor.execute(() -> {
            String rows = "findAll { it.Shipment == " + shipmentId.get() + " }";
            io.restassured.path.json.JsonPath logs = given().when()
                                                            .get(API + "/shipmentlog/ShipmentLogController")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath();
            assertEquals(2, logs.getList(rows)
                                .size(),
                    "each observed step moment must append its own log row");
            assertEquals(List.of("dispatch", "settle"), logs.getList(rows + ".Step")
                                                            .stream()
                                                            .map(String::valueOf)
                                                            .sorted()
                                                            .toList(),
                    "the appended rows must record which moment each of them is about");
        }, 60);

        // The at-most-once sibling on the same moment: exactly one summary.
        AtomicInteger summaryId = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            String rows = "findAll { it.Shipment == " + shipmentId.get() + " }";
            io.restassured.path.json.JsonPath summaries = given().when()
                                                                 .get(API + "/shipmentsummary/ShipmentSummaryController")
                                                                 .then()
                                                                 .statusCode(200)
                                                                 .extract()
                                                                 .jsonPath();
            assertEquals(1, summaries.getList(rows)
                                     .size(),
                    "the default cardinality must mint exactly one summary per source");
            summaryId.set(summaries.getInt(rows + ".Id[0]"));
        }, 60);

        // A click on the appending create-from's kept button appends a THIRD row...
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + shipmentId.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/LogSettleGenerate/run")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> {
            String rows = "findAll { it.Shipment == " + shipmentId.get() + " }";
            assertEquals(3, given().when()
                                   .get(API + "/shipmentlog/ShipmentLogController")
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .jsonPath()
                                   .getList(rows)
                                   .size(),
                    "append carries no guard at all - a click after the events appends another row");
        });

        // ...while the same click on the at-most-once sibling hands back the summary that exists.
        restAssuredExecutor.execute(() -> {
            String summary = given().contentType("application/json")
                                    .body("{\"id\":" + shipmentId.get() + "}")
                                    .when()
                                    .post("/services/java/" + PROJECT + "/gen/events/emission/SummaryFromShipmentGenerate/run")
                                    .then()
                                    .statusCode(200)
                                    .extract()
                                    .asString();
            assertEquals(summaryId.get(), io.restassured.path.json.JsonPath.from(summary)
                                                                           .getInt("Id"),
                    "mode: once must still return the existing target on a second delivery");
        });
    }

    /**
     * The preservation REPORT end to end (#6937): a full-row {@code update()} carrying a DIFFERENT
     * value for a system-owned column keeps the stored one - and now says so. Only this layer shows the
     * part that matters: that an ordinary round-trip stays silent while a caller that computed its own
     * value is named. A report that fired on every form save would be noise, and noise is how the
     * original silence was survivable in the first place.
     */
    private void assertPreservationReportsDiscardRuntime() {
        // Attached here rather than in a field: Spring re-initializes logback while it starts the
        // context, which drops an appender attached any earlier.
        LogsAsserter billLogs = new LogsAsserter("app.gen.emission.data.bill.BillRepository", Level.WARN);

        AtomicInteger bill = new AtomicInteger();
        restAssuredExecutor.execute(() -> bill.set(given().contentType("application/json")
                                                          .body("{\"Note\":\"preserved bill\",\"Status\":1}")
                                                          .when()
                                                          .post(API + "/bill/BillController")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("Id")));
        // The stored total is what the LINE says, written by the targeted recompute - never by a payload.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Amount\":100,\"Bill\":" + bill.get() + "}")
                                                 .when()
                                                 .post(API + "/bill/BillLineController")
                                                 .then()
                                                 .statusCode(200));

        // The ordinary form round-trip: the header PUT carries the aggregate back exactly as it was
        // read (scale included or not - a total is compared by amount, and a browser's number type
        // drops the trailing zeros). Nothing is discarded, so nothing is reported.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + bill.get() + ",\"Note\":\"round-tripped\",\"Status\":1,\"Amount\":100}")
                                                 .when()
                                                 .put(API + "/bill/BillController/" + bill.get())
                                                 .then()
                                                 .statusCode(200));
        assertFalse(billLogs.containsMessage("carried system-owned", Level.WARN),
                "a payload carrying the stored value back must be preserved SILENTLY, logged: " + billLogs.getLoggedMessages());

        // ...and the contract violation: a caller that computed a total of its own. The write still
        // succeeds with the stored value kept - that is the protection - and the discard is named, so
        // the writer's wrong path is visible the first time instead of after the data has frozen.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + bill.get()
                                                         + ",\"Note\":\"computed elsewhere\",\"Status\":1,\"Amount\":999}")
                                                 .when()
                                                 .put(API + "/bill/BillController/" + bill.get())
                                                 .then()
                                                 .statusCode(200));
        billLogs.assertLoggedMessage("carried system-owned [Amount=999]", Level.WARN);
        restAssuredExecutor.execute(() -> {
            Object amount = given().when()
                                   .get(API + "/bill/BillController/" + bill.get())
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .path("Amount");
            assertTrue(amount instanceof Number && Math.abs(((Number) amount).doubleValue() - 100.0) < 0.001,
                    "the discarded total must not have been persisted, got: " + amount);
        });
    }

    /**
     * An expansion's generated rows, over their whole life (#6821): they appear when the master is
     * created and they are gone once it is deleted. The delete half is the one that was missing - the
     * construct bound create and update only, and because a foreign key never becomes a database
     * constraint here, the rows simply survived as orphans still counted by every roll-up and report.
     * Only the runtime shows it: the emitted handler can be present and still be subscribed to a topic
     * nothing publishes to.
     */
    private void assertExpansionLifecycleRuntime() {
        String retainerApi = API + "/retainer/RetainerController";
        String periodApi = API + "/retainer/RetainerPeriodController";
        AtomicInteger retainerId = new AtomicInteger();
        restAssuredExecutor.execute(() -> retainerId.set(given().contentType("application/json")
                                                                .body("{\"Note\":\"expanded\",\"StartDate\":\"2026-01-15\",\"EndDate\":\"2026-03-15\",\"Fee\":300}")
                                                                .when()
                                                                .post(retainerApi)
                                                                .then()
                                                                .statusCode(200)
                                                                .extract()
                                                                .path("Id")));
        // A month span over three months yields a row per month, each carrying its share of the fee.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(periodApi + "?Retainer=" + retainerId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(3)),
                30);

        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(retainerApi + "/" + retainerId.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(periodApi + "?Retainer=" + retainerId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(0)),
                30);
    }

    /**
     * The non-HTTP inbound arrivals end to end (#6537): a JSON record sent to the declared queue, and
     * one dropped as a file into the polled folder, both turn into rows through the entity's own
     * repository. This is the layer the declaration is about - the generated listener actually being
     * subscribed, and the generated job actually polling - which no amount of asserting the emitted
     * source can show.
     */
    private void assertInboundSourcesRuntime() {
        String signalApi = API + "/signal/SignalController";

        // The HTTP arrival, POSTed for real. It had never been until #6769 needed it, and it did not
        // work: the platform binds a request body straight into the declared parameter type, so the
        // `@Body String` the template used could only accept a JSON *string* and answered 400 to the
        // object every sender posts. Asserting the emitted source could not have shown that.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"from the webhook\"}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/SignalHookWebhook/signal")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Note", equalTo("from the webhook")));

        MessagingFacade.sendToQueue("emission-signals", "{\"Note\":\"from the queue\"}");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(signalApi)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Note", hasItem("from the queue")),
                60);

        // The drop folder is relative to the running instance's working directory, exactly as the
        // intent declares it. A file is only read once it has been untouched for the generated
        // handler's stability window, so the poll below is generous.
        Path dropFolder = Paths.get("target/inbox-emission");
        try {
            Files.createDirectories(dropFolder);
            // A batch, so the array form of the payload is exercised too.
            Files.writeString(dropFolder.resolve("signals.json"), "[{\"Note\":\"from the file\"},{\"Note\":\"from the file too\"}]");
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to drop the ingest file into " + dropFolder.toAbsolutePath(), ex);
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(signalApi)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Note", hasItem("from the file"))
                                                 .body("Note", hasItem("from the file too")),
                120);
        // Every read file leaves the drop folder, so the next tick cannot ingest it again. The handler
        // moves it right after its rows commit, so the rows can be visible a moment before the move.
        Awaitility.await()
                  .atMost(30, TimeUnit.SECONDS)
                  .untilAsserted(() -> assertTrue(Files.exists(dropFolder.resolve("processed/signals.json")),
                          "an ingested file must be moved out of the drop folder, into processed/"));

        assertArrivalMappingRuntime(signalApi);
    }

    /**
     * Mapping on arrival end to end (#6769). The three outcomes only exist at this layer: the emitted
     * source can show that a lookup was generated, not that it resolves a name to the row's id, that a
     * gate really drops what it does not match, and that an unresolvable key really stores nothing.
     *
     * <p>
     * The two refused envelopes are published FIRST and the accepted one last, so the arrival of the
     * accepted record proves the refused ones were already consumed - one queue, one consumer, in order
     * - and their absence is a fact rather than a race.
     */
    private void assertArrivalMappingRuntime(String signalApi) {
        // Attached here rather than in a field: Spring re-initializes logback while it starts the
        // context, which drops an appender attached any earlier.
        LogsAsserter consumerLogs = new LogsAsserter("app.gen.events.emission.SignalEnvelopeConsumer", Level.WARN);

        MessagingFacade.sendToQueue("emission-signal-envelopes", envelope("envelope-v2", 2, "other@example.com"));
        MessagingFacade.sendToQueue("emission-signal-envelopes", envelope("envelope-nobody", 1, "nobody@example.com"));
        MessagingFacade.sendToQueue("emission-signal-envelopes", envelope("envelope-ok", 1, "other@example.com"));

        // The business key becomes the relation: Person row 2 is deliberately not the first row, so a
        // RaisedBy of 2 can only be the lookup having matched the e-mail the envelope sent.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(signalApi)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("find { it.Note == 'envelope-ok' }.RaisedBy", equalTo(2))
                                                 .body("Note", not(hasItem("envelope-v2")))
                                                 .body("Note", not(hasItem("envelope-nobody"))),
                60);

        // Both refusals are observable - which is the whole point of ignoring rather than failing: a
        // silent drop and a working receiver look identical from the outside.
        consumerLogs.assertLoggedMessage("does not match accept", Level.WARN);
        consumerLogs.assertLoggedMessage("no unique Person matches", Level.ERROR);
    }

    /** The arrival contract as a sender writes it: an envelope, not the row. */
    private static String envelope(String message, int version, String raisedBy) {
        return "{\"type\":\"signal.raised\",\"version\":" + version + ",\"message\":\"" + message + "\",\"raisedBy\":\"" + raisedBy + "\"}";
    }

    /**
     * The outbound departure end to end (#6767): creating a record puts the DECLARED envelope on the
     * declared queue, and a record the guard excludes puts nothing there. Only this layer can show it -
     * the publisher being really subscribed, the envelope being really built, and the guard really
     * running - which no assertion over the emitted source reaches.
     *
     * <p>
     * The guard is the LIST form, so this is also where the #7289 degradation shows: rendered as
     * {@code true}, as the axis rendered every list guard, BOTH excluded records would depart.
     */
    private void assertOutboundDepartureRuntime() {
        String signalApi = API + "/signal/SignalController";
        // The guarded record first: the queue is FIFO, so had it departed it would arrive BEFORE the
        // one that must, and the drain below would see it.
        createSignal(signalApi, "internal");
        createSignal(signalApi, "secret");
        createSignal(signalApi, "outbound-ok");

        String departed = null;
        for (int attempt = 0; attempt < 30 && departed == null; attempt++) {
            String message = MessagingFacade.receiveFromQueue("emission-signals-out", 2000);
            if (message == null) {
                continue;
            }
            assertFalse(message.contains("\"internal\"") || message.contains("\"secret\""),
                    "a record any term of the when guard excludes must never depart: " + message);
            if (message.contains("outbound-ok")) {
                departed = message;
            }
        }
        assertNotNull(departed, "the created record must depart on the queue the intent names");
        assertTrue(
                departed.contains("\"type\":\"signal.raised\"") && departed.contains("\"version\":1")
                        && departed.contains("\"note\":\"outbound-ok\""),
                "the departure must carry the declared envelope, not the row: " + departed);
        assertFalse(departed.contains("\"Note\""), "the envelope replaces the record - a stored column must not leak into it: " + departed);
    }

    /** Creates a Signal through the generated REST surface, which is what raises the departure. */
    private void createSignal(String signalApi, String note) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Note\":\"" + note + "\"}")
                                                 .when()
                                                 .post(signalApi)
                                                 .then()
                                                 .statusCode(200));
    }

    /**
     * n:m end to end (#6718): the link entity materialised from {@code kind: manyToMany} is a real
     * table with a working REST surface - a link row is created against both ends and comes back
     * through the very query the master's detail grid uses. This is the layer the keyword never reached
     * while it was parsed and dropped.
     */
    private void assertManyToManyRuntime() {
        AtomicInteger tagId = new AtomicInteger();
        AtomicInteger courseId = new AtomicInteger();
        restAssuredExecutor.execute(() -> tagId.set(given().contentType("application/json")
                                                           .body("{\"Name\":\"Modeling\"}")
                                                           .when()
                                                           .post(API + "/tag/TagController")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .path("Id")));
        restAssuredExecutor.execute(() -> courseId.set(given().contentType("application/json")
                                                              .body("{\"Name\":\"Intent 101\"}")
                                                              .when()
                                                              .post(API + "/course/CourseController")
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .path("Id")));
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Course\":" + courseId.get() + ",\"Tag\":" + tagId.get() + "}")
                                                 .when()
                                                 .post(API + "/course/CourseTagController")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/course/CourseTagController?Course=" + courseId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("$", hasSize(1))
                                                 .body("[0].Tag", equalTo(tagId.get())));

        assertExpansionReconcilesTheChildSet();
    }

    /**
     * The expansion RECONCILES its child set instead of rebuilding it (dirigible #6817). A client-Java
     * handler has no transaction boundary - every delete and every insert commits on its own - so
     * wiping the whole set before recreating it meant a failure partway through the recreation had
     * already committed the deletes: rows lost for good, with a stale count and roll-ups that consumed
     * a shrink which never happened.
     *
     * <p>
     * The observable promise of the diff is a property of the ROWS, which is why it is asserted here
     * and not only on the generated source: a day that survives an edited span keeps its identity, so
     * whatever referenced that night row still references the same row. The dropped day goes, the new
     * days arrive, and every kept row's share is re-spread for the new row count.
     */
    private void assertExpansionReconcilesTheChildSet() {
        AtomicInteger stayId = new AtomicInteger();
        restAssuredExecutor.execute(() -> stayId.set(given().contentType("application/json")
                                                            .body("{\"FromDate\":\"2026-03-10\",\"ToDate\":\"2026-03-12\",\"Total\":300}")
                                                            .when()
                                                            .post(API + "/stay/StayController")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Id")));
        // The expansion runs off the master's create event, so the rows arrive asynchronously.
        AtomicReference<Map<String, Integer>> before = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            Map<String, Integer> nights = stayNights(stayId.get());
            assertEquals(3, nights.size(), "a three-day span expands into one night row per day, got: " + nights);
            before.set(nights);
        }, 60);

        // The span moves one day forward and two days out: 10 falls out, 11 and 12 survive, 13 and 14
        // are new.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + stayId.get()
                                                         + ",\"FromDate\":\"2026-03-11\",\"ToDate\":\"2026-03-14\",\"Total\":300}")
                                                 .when()
                                                 .put(API + "/stay/StayController/" + stayId.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> {
            Map<String, Integer> after = stayNights(stayId.get());
            assertEquals(4, after.size(), "the edited span expands into four night rows, got: " + after);
            // The surviving days KEPT their rows - the whole point of the diff. Two of the three
            // original days are still in the span, and both must answer with the identifier they had.
            int survivors = 0;
            for (Map.Entry<String, Integer> night : before.get()
                                                          .entrySet()) {
                if (after.containsKey(night.getKey())) {
                    survivors++;
                    assertEquals(night.getValue(), after.get(night.getKey()),
                            "a day the edited span still covers must keep its row, day " + night.getKey());
                }
            }
            assertEquals(2, survivors, "two of the three original days stay in the span, got before " + before.get() + " after " + after);
        }, 60);

        // A kept row's share is DERIVED from the total and the row count, so it is re-spread rather
        // than left at the value the old count produced (300 over four nights, not three).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/stay/StayNightController?Stay=" + stayId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Amount", everyItem(equalTo(75.0F))),
                60);
        // ... and the count write-back followed the new row count.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/stay/StayController/" + stayId.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Nights", equalTo(4)),
                60);
    }

    /** The stay's night rows as day (as serialized) to row identifier. */
    private Map<String, Integer> stayNights(int stayId) {
        List<Map<String, Object>> rows = given().when()
                                                .get(API + "/stay/StayNightController?Stay=" + stayId)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getList("$");
        Map<String, Integer> nights = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            nights.put(String.valueOf(row.get("Day")), (Integer) row.get("Id"));
        }
        return nights;
    }

    /**
     * BPM events wave 1, at the outermost layer: the PT2S timeout fires while the review task stays
     * claimable (non-cancelling); the parked wait ignores a guarded-out (internal) reply and resumes on
     * a matching one; and a past validity date withdraws a bid's vet task (cancelling expire). Every
     * assertion reads the state the boundary/wait BRANCH wrote - reachable only through the real
     * Flowable timer jobs and message correlation.
     */
    private void assertBpmEventsRuntime() {
        // Wave 2 abortOn first - fast, timer-free, so it is verified independently of the slow
        // timer-driven wave-1 scenarios below.
        assertAbortOnRuntime();

        String rfqApi = API + "/rfq/RfqController";
        String replyApi = API + "/rfq/RfqReplyController";

        // Scenario A: far-future validity - only the timeout can fire.
        AtomicInteger rfqA = new AtomicInteger();
        restAssuredExecutor.execute(() -> rfqA.set(given().contentType("application/json")
                                                          .body("{\"Title\":\"quote A\",\"ValidUntil\":\"9999-12-01\"}")
                                                          .when()
                                                          .post(rfqApi)
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .path("Id")));

        // The PT2S timeout escalates the stale review (the async executor's timer job fired). The
        // poll is generous (Flowable's single async executor acquires timer jobs on a cycle, and a
        // fresh-DB cold first-timer plus the other processes sharing the executor push first-fire
        // latency well past a naive PT2S on a loaded CI box - a broken timer never fires at all, so
        // the wide window cannot mask a logic bug)...
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(rfqApi + "/" + rfqA.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("ESCALATED")),
                180);

        // ...while the review task STAYS claimable (non-cancelling) - find and complete it.
        AtomicReference<String> reviewTaskId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> tasks = given().when()
                                                     .get("/services/inbox/tasks?type=groups")
                                                     .then()
                                                     .statusCode(200)
                                                     .extract()
                                                     .jsonPath()
                                                     .getList("$");
            Map<String, Object> review = tasks.stream()
                                              .filter(task -> "Review".equals(task.get("name")))
                                              .findFirst()
                                              .orElseThrow(() -> new AssertionError(
                                                      "the non-cancelling timeout must leave the review task claimable, got: " + tasks));
            reviewTaskId.set(String.valueOf(review.get("id")));
        }, 30);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\"}")
                                                 .when()
                                                 .post("/services/inbox/tasks/" + reviewTaskId.get())
                                                 .then()
                                                 .statusCode(200));

        // Parked at the wait now. A guarded-out (internal) reply must NOT resume it...
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Text\":\"internal note\",\"Internal\":true,\"Rfq\":" + rfqA.get() + "}")
                                                 .when()
                                                 .post(replyApi)
                                                 .then()
                                                 .statusCode(200));
        sleep(2000);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(rfqApi + "/" + rfqA.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("ESCALATED")));

        // ...and a matching (non-internal) reply resumes the flow into the markReplied branch.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Text\":\"customer answer\",\"Internal\":false,\"Rfq\":" + rfqA.get() + "}")
                                                 .when()
                                                 .post(replyApi)
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(rfqApi + "/" + rfqA.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("REPLIED")),
                180);

        // Scenario B: the validity date already passed - the cancelling expire withdraws the vet task
        // (the date the loader re-read at task entry) and the flow continues at markExpired. It runs on
        // a Bid, whose task has no other boundary timer (#9984): on an Rfq the PT2S timeout is due as
        // well, and which of the two the job executor runs first is not promised.
        String bidApi = API + "/bid/BidController";
        AtomicInteger bid = new AtomicInteger();
        restAssuredExecutor.execute(() -> bid.set(given().contentType("application/json")
                                                         .body("{\"Title\":\"quote B\",\"ValidUntil\":\"2020-01-01\"}")
                                                         .when()
                                                         .post(bidApi)
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .path("Id")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(bidApi + "/" + bid.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("State", equalTo("EXPIRED")),
                180);
        // The cancelled vet task is gone - no Vet task remains in the inbox.
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> tasks = given().when()
                                                     .get("/services/inbox/tasks?type=groups")
                                                     .then()
                                                     .statusCode(200)
                                                     .extract()
                                                     .jsonPath()
                                                     .getList("$");
            boolean vetLeft = tasks.stream()
                                   .anyMatch(task -> "Vet".equals(task.get("name")));
            assertTrue(!vetLeft, "the cancelling expire must withdraw the vet task, got: " + tasks);
        }, 30);

        assertStepResilienceRuntime();
    }

    /**
     * Step resilience (#6762) at the outermost layer, one instance end to end: the flaky delegate fails
     * twice and the declared {@code retry: { count: 2, every: PT2S }} re-runs it until the THIRD
     * attempt succeeds ({@code GeneratedKey == KEY-3} pins the R3 cycle exactly); the produced secret
     * flowed through {@code uses} into the writer and is GONE from the live instance data once its
     * {@code clearAfter} step completed; and after the hold task the doomed delegate exhausts its
     * single retry, the runtime conversion turns the SECOND attempt's failure into the caught BPMN
     * error, and the {@code onError} route records that exact message on the record via {@code {error}}
     * - instead of the dead-letter incident it would be without the declaration.
     *
     * <p>
     * The send between the writer and the hold is the #7056 half, and it is the case the issue is
     * about: this instance has no SMTP, so the delivery cannot succeed, and without the declaration the
     * step would dead-letter and the process would stop there with nothing on the record to say so.
     * With it, the exhausted retry routes the failure onto the record and the flow carries on to the
     * hold - which the hold assertions below then prove it reached.
     */
    private void assertStepResilienceRuntime() {
        String provisionApi = API + "/provision/ProvisionController";
        AtomicInteger provision = new AtomicInteger();
        restAssuredExecutor.execute(() -> provision.set(given().contentType("application/json")
                                                               .body("{\"Title\":\"tenant A\"}")
                                                               .when()
                                                               .post(provisionApi)
                                                               .then()
                                                               .statusCode(200)
                                                               .extract()
                                                               .path("Id")));

        // The retries recovered the flaky call and the produced apiKey reached the record through
        // the `uses` step. KEY-3 = one initial attempt + the two declared re-attempts, no more.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(provisionApi + "/" + provision.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("GeneratedKey", equalTo("KEY-3")),
                180);

        // #7056: the send's exhausted retry converted instead of dead-lettering, so its error route
        // recorded the FINAL attempt's message - which names the cause, not just "the mail failed".
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(provisionApi + "/" + provision.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("SendFailure", containsString(
                                                         "Failed to send the notifyOwner mail of the" + " ProvisionFlow process: ")),
                180);

        // clearAfter: the instance parks at the hold task with the secret already removed from its
        // live variables - it must not survive in the process data (or its history).
        AtomicReference<String> processId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> processId.set(given().when()
                                                               .get(provisionApi + "/" + provision.get())
                                                               .then()
                                                               .statusCode(200)
                                                               .extract()
                                                               .path("ProcessId")));
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> variables = given().when()
                                                         .get("/services/bpm/bpm-processes/instance/" + processId.get() + "/variables")
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .jsonPath()
                                                         .getList("$");
            assertTrue(variables.stream()
                                .anyMatch(variable -> "Id".equals(variable.get("name"))),
                    "the live instance must be inspectable (its context variables present), got: " + variables);
            assertTrue(variables.stream()
                                .noneMatch(variable -> "apiKey".equals(variable.get("name"))),
                    "clearAfter must remove the produced secret from the instance data, got: " + variables);
        }, 30);

        // Completing the hold releases the doomed call: retry count 1 = exactly two attempts, and
        // the recorded {error} message is the FINAL attempt's - the conversion fired on exhaustion,
        // not on the first failure, and the incident path was never taken.
        AtomicReference<String> holdTaskId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> tasks = given().when()
                                                     .get("/services/inbox/tasks?type=groups")
                                                     .then()
                                                     .statusCode(200)
                                                     .extract()
                                                     .jsonPath()
                                                     .getList("$");
            Map<String, Object> hold = tasks.stream()
                                            .filter(task -> "Hold".equals(task.get("name")))
                                            .findFirst()
                                            .orElseThrow(() -> new AssertionError(
                                                    "the resilience flow must park at the hold task, got: " + tasks));
            holdTaskId.set(String.valueOf(hold.get("id")));
        }, 90);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"action\":\"COMPLETE\"}")
                                                 .when()
                                                 .post("/services/inbox/tasks/" + holdTaskId.get())
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(provisionApi + "/" + provision.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("FailureMessage", equalTo("partner registration refused (attempt 2)")),
                180);
    }

    /**
     * BPM events wave 2 ({@code abortOn}), at the outermost layer: create an Approval -> its confirm
     * task appears -> void it via the CancelApproval transition -> the interrupting event subprocess
     * cancels the confirm task (the orphaned-Inbox-task hole closed) and the record carries the
     * CANCELLED status. Uses no async timer (a trigger + a JMS-correlated abort), so it is fast and
     * deterministic - run it BEFORE the timer-driven wave-1 scenarios so it verifies independently.
     */
    private void assertAbortOnRuntime() {
        String approvalApi = API + "/approval/ApprovalController";
        AtomicInteger approval = new AtomicInteger();
        restAssuredExecutor.execute(() -> approval.set(given().contentType("application/json")
                                                              .body("{\"Note\":\"abort me\"}")
                                                              .when()
                                                              .post(approvalApi)
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .path("Id")));
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> tasks = given().when()
                                                     .get("/services/inbox/tasks?type=groups")
                                                     .then()
                                                     .statusCode(200)
                                                     .extract()
                                                     .jsonPath()
                                                     .getList("$");
            assertTrue(tasks.stream()
                            .anyMatch(task -> "Confirm".equals(task.get("name"))),
                    "the approval confirm task must appear, got: " + tasks);
        }, 90);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + approval.get() + "}")
                                                 .when()
                                                 .post("/services/java/" + PROJECT + "/gen/events/emission/CancelApprovalTransition/run")
                                                 .then()
                                                 .statusCode(200));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(approvalApi + "/" + approval.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Status", equalTo(3)));
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> tasks = given().when()
                                                     .get("/services/inbox/tasks?type=groups")
                                                     .then()
                                                     .statusCode(200)
                                                     .extract()
                                                     .jsonPath()
                                                     .getList("$");
            boolean confirmLeft = tasks.stream()
                                       .anyMatch(task -> "Confirm".equals(task.get("name")));
            assertTrue(!confirmLeft, "abortOn must cancel the confirm task when the approval is voided, got: " + tasks);
        }, 90);
        // The composition, end to end (#6862): this record was stamped by the create-triggered
        // ApprovalFlow, and the void transition then started the SECOND flow bound to that status. Both
        // stamps are on the record, each against its own process name. With one ProcessId to read, the
        // follow-up never started at all - the record was already stamped, so the guard skipped it.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(approvalApi + "/" + approval.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ProcessIds", org.hamcrest.Matchers.containsString("ApprovalFlow="))
                                                 .body("ProcessIds", org.hamcrest.Matchers.containsString("VoidedFollowUp=")),
                90);
    }

    /**
     * Run a generated document page's status stepper: the step values {@code statusSteps()} returns and
     * the {@code activeStep()} it marks, for a record standing at {@code current} whose status options
     * are {@code options}. The page registers itself through Alpine.data inside an alpine:init
     * listener; both are stubbed, and baseFormPage and printActions contribute nothing the stepper
     * reads.
     */
    private static String pageStatusSteps(String pageScript, String componentName, String statusProperty, String options, int current) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var pages = {}; var window = {}; var document = { addEventListener: (event, callback) => callback() };"
                            + "var Alpine = { data: (name, factory) => { pages[name] = factory; } }; var baseFormPage = () => ({});"
                            + " var printActions = () => ({});");
            context.eval("js", pageScript);
            return context.eval("js",
                    "(() => { const page = pages['" + componentName + "'](); page.options" + statusProperty + " = " + options + ";"
                            + " page.form = { " + statusProperty + ": " + current + " };"
                            + " return '[' + page.statusSteps().map(o => o.value).join(',') + '] active ' + page.activeStep(); })()")
                          .asString();
        }
    }

    /**
     * Run a generated page's status badge colouring (#8373): the {@code statusVariant(text, id)} answer
     * for each {@code [text, id]} pair of {@code calls}, pipe-joined. The page is evaluated over the
     * shipped {@code basePage.js}, so the map it carries is the one generated from the seeds.
     */
    private static String pageStatusVariant(String pageScript, String componentName, String calls) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var pages = {}; var window = this; var localStorage = { getItem: () => null };"
                            + " var document = { addEventListener: (event, callback) => callback() };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; } };");
            context.eval("js", classpathResource("/META-INF/dirigible/application-core/shell/js/components/pages/basePage.js"));
            context.eval("js", pageScript);
            return context.eval("js",
                    "(() => { const page = pages['" + componentName + "'](); return " + calls
                            + ".map(c => page.statusVariant(c[0], c[1])).join('|'); })()")
                          .asString();
        }
    }

    /**
     * Run a generated list page's URL filters (#8374) the way its {@code init()} does - read the
     * {@code hash}'s query, then the first load - over the shipped {@code basePage.js} with a stubbed
     * REST client whose relation lookups all answer {@code lookupRows}. Answers
     * {@code posts <the /search condition lists> lists <entity list reads>[ no-results] | <chip texts>}.
     */
    private static String pageUrlFilters(String pageScript, String componentName, String hash, String lookupRows) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var pages = {}; var window = this; var localStorage = { getItem: () => null };"
                            + " var document = { addEventListener: (event, callback) => callback() };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, directive: () => {} };"
                            + " window.location = { hash: '" + hash + "', pathname: '/' };"
                            // a date chip prints its days through the shell's formatter
                            + " window.HarmoniaFormat = { value: (v) => String(v) };");
            // the shared runtime a generated index.html loads first: T() and App
            context.eval("js", classpathResource("/META-INF/dirigible/application-core/shell/js/app.js"));
            context.eval("js",
                    "var __posts = []; var __lists = 0;" + " App.services.api = {"
                            + "   getAll: (url, options) => { if (options && options.baseUrl === '') return Promise.resolve(" + lookupRows
                            + "); __lists++; return Promise.resolve([]); },"
                            // a relation's target is read by its keys or its label (#8358), out of lookupRows
                            + "   post: (url, body, options) => { if (options && options.baseUrl === '') { const c = body.conditions[body.conditions.length - 1];"
                            + "     return Promise.resolve(" + lookupRows
                            + ".filter(r => c.operator === 'IN' ? c.value.map(String).includes(String(r[c.propertyName]))"
                            + "       : String(r[c.propertyName]) === String(c.value))); }"
                            + "     if (!/\\/search/.test(url)) return Promise.resolve({ count: 1 });"
                            + "     __posts.push(JSON.stringify(body.conditions)); return Promise.resolve([{ Id: 9 }]); } };");
            context.eval("js", classpathResource("/META-INF/dirigible/application-core/shell/js/components/pages/basePage.js"));
            context.eval("js", pageScript);
            context.eval("js", "var page = pages['" + componentName + "'](); var __done = false;"
                    + " (async () => { const filtered = await page.applyUrlFilters(); await page.load(filtered); __done = true; })();");
            return context.eval("js",
                    "__done ? 'posts [' + __posts.join(',') + '] lists ' + __lists"
                            + " + (page.displayState === 'no-results' ? ' no-results' : '')"
                            + " + ' | ' + page.activeFilterChips.map(c => c.text).join(',') : 'pending'")
                          .asString();
        }
    }

    /**
     * Run a generated list page's sheet overflow decision (#8436): {@code menuHasAnything} for the
     * selected record, over the shipped {@code basePage.js} with stubbed {@code customActions} and
     * {@code processTasks} stores - no task pending, and the contributed actions each case names. The
     * cases: a DRAFT entry (status 1), a POSTED one (status 2, read-only) with no action, with one
     * applicable action, with one applicable destructive action, and a DRAFT entry for a caller who may
     * only read.
     */
    private static String pageSheetMenu(String pageScript, String componentName) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var pages = {}; var window = this; var localStorage = { getItem: () => null };"
                            + " var document = { addEventListener: (event, callback) => callback() }; var __actions = [];"
                            + " var __stores = { customActions: { getActions: () => __actions, isDestructive: (a) => !!a.destructive },"
                            + "   processTasks: { getTasks: () => [] } };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, store: (name) => __stores[name] };");
            context.eval("js", classpathResource("/META-INF/dirigible/application-core/shell/js/components/pages/basePage.js"));
            context.eval("js", pageScript);
            return context.eval("js", "(() => { const page = pages['" + componentName + "'](); page.access = { read: true, write: true };"
                    + " const answer = (label, status, actions) => { __actions = actions; page.selected = { Id: 7, Status: status };"
                    + "   return label + ' ' + page.menuHasAnything; };" + " const out = [answer('draft', 1, []), answer('posted', 2, []),"
                    + "   answer('posted+action', 2, [{ id: 'reverse' }]), answer('posted+destructive', 2, [{ id: 'purge', destructive: true }])];"
                    + " page.access = { read: true, write: false }; out.push(answer('read-only', 1, []));"
                    + " return out.join(' | '); })()")
                          .asString();
        }
    }

    /**
     * Run a generated server-paged list page (#9273) over the shipped shell runtime with a stubbed REST
     * client: {@code lookups} are the loaded relation labels, {@code action} runs against {@code page},
     * and the answer is the last {@code /search} body it posted - {@code $sort <column> <order> | }
     * when sorted, {@code anyOf <json> | } when searched, then {@code $limit <n> $offset <n>}.
     */
    private static String pageListRequest(String pageScript, String componentName, String lookups, String action) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js", "var pages = {}; var window = this; var localStorage = { getItem: () => null };"
                    + " var document = { addEventListener: (event, callback) => callback() };"
                    + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, store: () => undefined, directive: () => {} };"
                    + " window.location = { hash: '', pathname: '/' };");
            context.eval("js", classpathResource("/META-INF/dirigible/application-core/shell/js/app.js"));
            // A search without $offset is a relation's label search (#8358): it is answered from the
            // seeded labels of the relation whose controller it names.
            context.eval("js",
                    "var __search = null; var __seed = " + lookups + "; App.services.api = {" + "   post: (url, body) => {"
                            + "     if (/\\/search/.test(url) && body.$offset === undefined) {"
                            + "       var rel = Object.entries(page.relations || {}).find(e => url.indexOf(e[1].url) === 0);"
                            + "       if (!rel) return Promise.resolve([]);"
                            + "       var map = __seed[rel[0]] || {}; var c = body.conditions[body.conditions.length - 1];"
                            + "       var hit = k => c.operator === 'IN' ? c.value.map(String).includes(k)"
                            + "         : String(map[k]).toLowerCase().includes(String(c.value).replace(/%/g, '').toLowerCase());"
                            + "       return Promise.resolve(Object.keys(map).filter(hit)"
                            + "         .map(k => ({ [rel[1].key]: isNaN(Number(k)) ? k : Number(k), [rel[1].text]: map[k] })));" + "     }"
                            + "     if (/\\/search/.test(url)) { __search = body; return Promise.resolve([]); }"
                            + "     return Promise.resolve({ count: 0 }); } };");
            context.eval("js", classpathResource("/META-INF/dirigible/application-core/shell/js/components/pages/basePage.js"));
            context.eval("js", pageScript);
            context.eval("js", "var page = pages['" + componentName + "'](); page.lookups = JSON.parse(JSON.stringify(__seed)); " + action);
            return context.eval("js",
                    "!__search ? 'pending' : (__search.$sort ? '$sort ' + __search.$sort + ' ' + __search.$order + ' | ' : '')"
                            + " + (__search.anyOf ? 'anyOf ' + JSON.stringify(__search.anyOf) + ' | ' : '')"
                            + " + '$limit ' + __search.$limit + ' $offset ' + __search.$offset")
                          .asString();
        }
    }

    /**
     * Run a generated document page's inline create (#7725) over the shipped shell runtime (basePage,
     * baseFormPage, apiError) with a stubbed REST client: the "New" dialog reports id 42 (header
     * {@code Person}) or 43 (line {@code Unit}), the picker's reloaded list does not carry it, and the
     * save that follows is refused with a 400. Answers
     * {@code selected|listed|saved-sentence|selected-after-the-failure}.
     */
    private static String pageInlineCreate(String pageScript, String componentName, String surface) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js", "var window = this; var pages = {}; var __related = {};"
                    + " var document = { addEventListener: (event, callback) => callback(), getElementById: () => null };"
                    + " var Alpine = { data: (name, factory) => { pages[name] = factory; },"
                    + "   store: () => ({ create: (url, title, onCreated) => { __related.onCreated = onCreated; } }) };"
                    + " var T = (key, fallback, options) => String(fallback).replace(/\\{\\{(\\w+)\\}\\}/g, (m, n) => options && options[n] != null ? options[n] : m);"
                    + " var requestAnimationFrame = (f) => f(); var FormValidation = { validate: () => ({ errors: {}, valid: true }) };"
                    + " window.HarmoniaFormat = { toPayload: (v) => v, value: (v) => v };");
            for (String script : List.of("components/pages/basePage.js", "components/pages/baseFormPage.js", "components/printActions.js",
                    "services/apiError.js")) {
                context.eval("js", shellScript(script));
            }
            context.eval("js", "var __refused = { isApiError: true, httpStatus: 400, errorType: 'BadRequest', errorMessage: 'refused' };"
                    + " App.utils = { relatedCreateUrl: () => 'create-url' };" + " App.services.api = {"
                    + "   getAll: (url) => Promise.resolve(url === '/units' ? [{ Id: 1, Name: 'Kg' }, { Id: 43, Name: 'Pallet' }] : []),"
                    + "   get: (url) => Promise.resolve(/\\/42$/.test(url) ? { Id: 42, Name: 'Ada' } : url === '/units/43' ? { Id: 43, Name: 'Pallet' } : {}),"
                    + "   post: (url) => url === '/units/search' ? Promise.resolve([{ Id: 1, Name: 'Kg' }]) : Promise.reject(__refused),"
                    + "   put: () => Promise.reject(__refused) };");
            context.eval("js", pageScript);
            context.eval("js",
                    "var page = pages['" + componentName + "'](); page.$nextTick = (f) => f && f(); page.refreshIcons = () => {};"
                            + " page.id = 7; page.mode = 'edit'; page.form = { Person: '' };");
            if ("header".equals(surface)) {
                context.eval("js", "page.addRelated('Person', 'app-url', 'Person'); __related.onCreated(42);");
                context.eval("js",
                        "var __before = page.form.Person + '|' + page.optionsPerson.map(o => o.value + ':' + o.text).join(','); page.save();");
                return context.eval("js",
                        "__before + '|' + page.savedAlongside(page.inlineCreated).split(' It ')[0] + '|' + page.form.Person")
                              .asString();
            }
            context.eval("js", "page.itemsEnabled = true; page.isDirty = () => false; page.itemRestricted = [];"
                    + " page.itemsDef = { apiPath: '/lines', masterEntityId: 'Bill', primaryKey: 'Id', editColumns: [{ name: 'Unit',"
                    + "   widget: 'DROPDOWN', label: 'Unit', tkey: 'unit', filter: { by: 'Active', value: true },"
                    + "   lookup: { url: '/units', key: 'Id', text: 'Name', entity: 'Unit' } }] };"
                    + " page.openRowDialog(null); page.addRelatedItem(page.editColumns[0]); __related.onCreated(43);");
            context.eval("js",
                    "var __before = page.draft.Unit + '|' + page.dialogOptionsFor('Unit').map(o => o.value).join(','); page.saveDraft();");
            return context.eval("js",
                    "__before + '|' + page.savedAlongside(page.draftInlineCreated).split(' It ')[0] + '|' + page.draft.Unit")
                          .asString();
        }
    }

    private static String pageCreateDuringLoad(String pageScript, String componentName, String typed, String query) {
        return pageCreateDuringLoad(pageScript, componentName, typed, query, "{}");
    }

    /**
     * Run a generated document page's create-mode {@code init()} (#8315) over the shipped shell runtime
     * while the user types during the awaited option load: {@code typed} is assigned to the form from
     * inside {@code loadOptions}, and {@code query} answers {@code queryParam}. {@code pickerText} maps
     * an input id to the text typed into it in the same window but not committed to the form, as a date
     * picker holds it until its input's {@code change} (#8340). Today is 2026-10-28. Answers the
     * Reorder fixture's {@code OrderedOn|Unit|Channel|Rush|Copies|RecordedAt} once init settled.
     */
    private static String pageCreateDuringLoad(String pageScript, String componentName, String typed, String query, String pickerText) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var window = this; var pages = {}; var localStorage = { getItem: () => null }; var __inputs = {};"
                            + " var document = { addEventListener: (event, callback) => callback(),"
                            + " getElementById: (id) => id in __inputs ? { value: __inputs[id] } : null };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, store: () => ({}) };"
                            + " window.location = { hash: '#/Reorder/create' }; window.PineconeRouter = { context: { params: {} } };"
                            + " window.HarmoniaFormat = { toDateInput: (v) => v, toPayload: (v) => v, value: (v) => v };");
            for (String script : List.of("components/pages/basePage.js", "components/pages/baseFormPage.js", "components/printActions.js",
                    "services/apiError.js")) {
                context.eval("js", shellScript(script));
            }
            context.eval("js", "App.utils = { todayAs: () => '2026-10-28' }; App.detailsFor = () => []; App.relatedFor = () => [];");
            context.eval("js", pageScript);
            context.eval("js",
                    "var page = pages['" + componentName + "'](); var __query = " + query + ";"
                            + " page.$watch = () => {}; page.$nextTick = (f) => f && f(); page.watchViewport = () => {};"
                            + " page.onActionDone = () => {}; page.onTasksChanged = () => {};"
                            + " page.queryParam = (key) => key in __query ? String(__query[key]) : null;"
                            + " page.loadOptions = async () => { await null; Object.assign(page.form, " + typed + ");"
                            + " Object.assign(__inputs, " + pickerText + "); }; page.init();");
            return context.eval("js",
                    "[page.form.OrderedOn, page.form.Unit, page.form.Channel, page.form.Rush, page.form.Copies, page.form.RecordedAt].join('|')")
                          .asString();
        }
    }

    /**
     * Run a generated page's edit-mode {@code init()} (#8344) over the shipped shell runtime against a
     * REST client on which no relation option list ever answers - a request with {@code baseUrl: ''} is
     * an option list and stays pending; every other request (the record, its satellites) answers at
     * once. Answers {@code <option lists requested> lists, record <requested|not requested>}: a page
     * that loads its lists one after another has requested exactly one and not yet the record.
     */
    private static String pageEditRequests(String pageScript, String componentName, String route) {
        try (Context context = Context.newBuilder("js")
                                      .option("engine.WarnInterpreterOnly", "false")
                                      .build()) {
            context.eval("js",
                    "var window = this; var pages = {}; var localStorage = { getItem: () => null };"
                            + " var document = { addEventListener: (event, callback) => callback(), getElementById: () => null };"
                            + " var Alpine = { data: (name, factory) => { pages[name] = factory; }, store: () => ({}) };"
                            + " window.location = { hash: '#/" + route + "/7/edit' };"
                            + " window.PineconeRouter = { context: { params: { id: '7' } } };"
                            + " window.HarmoniaFormat = { toDateInput: (v) => v, toPayload: (v) => v, value: (v) => v };");
            for (String script : List.of("components/pages/basePage.js", "components/pages/baseFormPage.js", "components/printActions.js",
                    "services/apiError.js")) {
                context.eval("js", shellScript(script));
            }
            context.eval("js",
                    "App.detailsFor = () => []; App.relatedFor = () => []; var __lists = 0; var __record = false;"
                            + " var __answer = (url, options) => {"
                            + "   if (options && options.baseUrl === '') { __lists++; return new Promise(() => {}); }"
                            + "   if (/\\/7$/.test(url)) __record = true;" + "   return Promise.resolve({ Id: 7 }); };"
                            // post's options follow its body: a picker's first page is a search (#8343).
                            + " App.services.api = { get: __answer, getAll: __answer, post: (url, body, options) => __answer(url, options) };");
            context.eval("js", pageScript);
            context.eval("js",
                    "var page = pages['" + componentName + "'](); page.$watch = () => {}; page.$nextTick = (f) => f && f();"
                            + " page.watchViewport = () => {}; page.refreshIcons = () => {}; page.onActionDone = () => {};"
                            + " page.onTasksChanged = () => {}; page.loadRestrictedFields = () => {}; page.loadAccess = async () => {};"
                            + " page.canWrite = () => true; page.init();");
            return context.eval("js", "__lists + ' lists, record ' + (__record ? 'requested' : 'not requested')")
                          .asString();
        }
    }

    private static String shellScript(String script) {
        String resource = "/META-INF/dirigible/application-core/shell/js/" + script;
        try (java.io.InputStream in = IntentEmissionCoverageIT.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to read " + resource, ex);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException("interrupted while waiting for the guarded-out reply window", ex);
        }
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent(String yaml) {
        writeProjectFile("app.intent", yaml);
    }

    private void writeProjectFile(String fileName, String content) {
        String path = PROJECT_PATH + "/" + fileName;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Every generated script and view under {@code folder} (project-relative), as project-relative
     * paths - the surface a rule about "every generated page" is asserted over, so a page a template
     * adds later cannot fall outside the check by not being named.
     */
    private List<String> emittedPages(String folder) {
        List<String> pages = new java.util.ArrayList<>();
        collectPages(repository.getCollection(PROJECT_PATH + "/" + folder), pages);
        return pages;
    }

    private void collectPages(ICollection collection, List<String> pages) {
        for (IResource resource : collection.getResources()) {
            String name = resource.getName();
            if (name.endsWith(".js") || name.endsWith(".html")) {
                pages.add(resource.getPath()
                                  .substring(PROJECT_PATH.length() + 1));
            }
        }
        for (ICollection child : collection.getCollections()) {
            collectPages(child, pages);
        }
    }

    /** How many times a literal occurs - a guard must be emitted on BOTH write paths, not just one. */
    private static int countOf(String haystack, String needle) {
        return haystack.split(java.util.regex.Pattern.quote(needle), -1).length - 1;
    }

    private boolean exists(String fileName) {
        return repository.hasResource(PROJECT_PATH + "/" + fileName);
    }

    private String contentOf(String fileName) {
        return new String(repository.getResource(PROJECT_PATH + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    /** The one-line column entry a generated {@code *.related.js} register writes for a property. */
    private static String registerColumn(String register, String name) {
        return register.lines()
                       .filter(line -> line.contains("{ name: '" + name + "'"))
                       .findFirst()
                       .orElseThrow(() -> new AssertionError("no register column [" + name + "] in: " + register));
    }

    /** A resource the platform ships on the classpath - the shared shell runtime, for one. */
    private static String classpathResource(String resource) {
        try (java.io.InputStream content = IntentEmissionCoverageIT.class.getResourceAsStream(resource)) {
            assertNotNull(content, "missing classpath resource " + resource);
            return new String(content.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @AfterEach
    void cleanup() {
        // Unpublish leniently - the run may fail before publish ever happened.
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        removeDropFolder();
    }

    /** The inbound drop folder is outside the repository - clear it so a rerun starts empty. */
    private void removeDropFolder() {
        Path dropFolder = Paths.get("target/inbox-emission");
        if (!Files.isDirectory(dropFolder)) {
            return;
        }
        try (java.util.stream.Stream<Path> tree = Files.walk(dropFolder)) {
            for (Path path : tree.sorted(java.util.Comparator.reverseOrder())
                                 .toList()) {
                Files.deleteIfExists(path);
            }
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to clear the inbound drop folder " + dropFolder.toAbsolutePath(), ex);
        }
    }


    /**
     * The two writer families whose create path is the repository's {@code save()} and which no other
     * assertion here reaches (#7623): the {@code function: Attachment} upload and the
     * {@code function: Snapshot} mint. Both assign the five system-owned file columns themselves - the
     * upload from the stored file, the mint from the rendered copy - so a drop of those columns on the
     * create path stores a row pointing at nothing, and the download that follows fails on the null
     * path. Asserted over HTTP against the generated controllers, because reading the rendered template
     * proved nothing about the row the last time (#7568 shipped green).
     */
    private void assertFileFamiliesRuntime() {
        AtomicInteger archive = new AtomicInteger();
        restAssuredExecutor.execute(() -> archive.set(given().contentType("application/json")
                                                             .body("{\"Title\":\"Minutes\"}")
                                                             .when()
                                                             .post(API + "/archive/ArchiveController")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .path("Id")),
                60);

        byte[] bytes = "every byte of this must come back".getBytes(StandardCharsets.UTF_8);
        // (1) The upload answers with the metadata of the file it just wrote...
        restAssuredExecutor.execute(() -> given().multiPart("file", "minutes.txt", bytes, "text/plain")
                                                 .when()
                                                 .post(API + "/archive/ArchiveFileController/upload?Archive=" + archive.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(1))
                                                 .body("[0].FileName", equalTo("minutes.txt"))
                                                 .body("[0].ContentType", equalTo("text/plain"))
                                                 .body("[0].FileSize", equalTo(bytes.length))
                                                 .body("[0].StoragePath", startsWith("/Attachments/ArchiveFile/"))
                                                 .body("[0].Uuid", notNullValue()),
                60);

        // ...and the STORED row carries it, read back through the master-scoped list the panel uses.
        AtomicInteger file = new AtomicInteger();
        restAssuredExecutor.execute(() -> file.set(given().when()
                                                          .get(API + "/archive/ArchiveFileController?Archive=" + archive.get())
                                                          .then()
                                                          .statusCode(200)
                                                          .body("", hasSize(1))
                                                          .extract()
                                                          .path("[0].Id")));
        restAssuredExecutor.execute(() -> {
            JsonPath stored = given().when()
                                     .get(API + "/archive/ArchiveFileController/" + file.get())
                                     .then()
                                     .statusCode(200)
                                     .body("FileName", equalTo("minutes.txt"))
                                     .body("FileSize", equalTo(bytes.length))
                                     .extract()
                                     .jsonPath();
            // the two columns must name ONE object, not merely both be present
            assertTrue(stored.getString("StoragePath")
                             .endsWith("/" + stored.getString("Uuid") + "/minutes.txt"),
                    "the stored Uuid must be the folder of the stored file, got: " + stored.getString("StoragePath"));
        });

        // (2) ...and the file downloads through the generated endpoint, byte for byte.
        restAssuredExecutor.execute(() -> {
            byte[] served = given().when()
                                   .get(API + "/archive/ArchiveFileController/" + file.get() + "/download")
                                   .then()
                                   .statusCode(200)
                                   .extract()
                                   .asByteArray();
            assertArrayEquals(bytes, served, "the download must stream the uploaded bytes verbatim");
        });

        // (3) A plain create still cannot forge the five columns, while the authored one is kept.
        AtomicInteger forged = new AtomicInteger();
        restAssuredExecutor.execute(() -> forged.set(given().contentType("application/json")
                                                            .body("{\"Archive\":" + archive.get()
                                                                    + ",\"Caption\":\"forged\",\"FileName\":\"forged.txt\","
                                                                    + "\"ContentType\":\"text/plain\",\"FileSize\":1,"
                                                                    + "\"StoragePath\":\"/Attachments/ArchiveFile/forged.txt\","
                                                                    + "\"Uuid\":\"forged\"}")
                                                            .when()
                                                            .post(API + "/archive/ArchiveFileController")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .path("Id")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/archive/ArchiveFileController/" + forged.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Caption", equalTo("forged"))
                                                 .body("FileName", nullValue())
                                                 .body("ContentType", nullValue())
                                                 .body("FileSize", nullValue())
                                                 .body("StoragePath", nullValue())
                                                 .body("Uuid", nullValue()));

        // (4) The MINT: the archive's own process ran the generated delegate twice, so the document
        // carries two copies - Version 1 then 2 - each describing the PDF it stored.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/archive/ArchiveCopyController?Archive=" + archive.get())
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(2))
                                                 .body("Version", hasItem(1))
                                                 .body("Version", hasItem(2))
                                                 .body("FileName", everyItem(notNullValue()))
                                                 .body("ContentType", everyItem(equalTo("application/pdf")))
                                                 .body("FileSize", everyItem(greaterThanOrEqualTo(1)))
                                                 .body("StoragePath", everyItem(startsWith("/Attachments/ArchiveCopy/")))
                                                 .body("Uuid", everyItem(notNullValue())),
                120);
    }



    /**
     * {@code systemWritten: true} (#8503): every generated controller of the entity - the power one,
     * the personal one, the partner one - answers 405 to a create, an update and a delete, for the
     * ADMINISTRATOR this IT runs as; the refusal comes before any lookup, so no row is needed.
     */
    private void assertSystemWrittenRefusedOnEverySurface() {
        for (String controller : List.of("/claim/ClaimReceiptController", "/claim/ClaimReceiptMyController",
                "/partnerticket/PartnerTicketStampPartnerController")) {
            String entity = controller.contains("ClaimReceipt") ? "ClaimReceipt" : "PartnerTicketStamp";
            for (String[] call : List.of(new String[] {"POST", "", "created"}, new String[] {"PUT", "/1", "updated"},
                    new String[] {"DELETE", "/1", "deleted"})) {
                restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                         .body("{}")
                                                         .when()
                                                         .request(call[0], API + controller + call[1])
                                                         .then()
                                                         .statusCode(405)
                                                         .body(containsString(
                                                                 entity + " records are written by the system only - they cannot be "
                                                                         + call[2] + " over REST")));
            }
        }
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(API + "/claim/ClaimReceiptController/access")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("write", equalTo(false)));
    }
}
