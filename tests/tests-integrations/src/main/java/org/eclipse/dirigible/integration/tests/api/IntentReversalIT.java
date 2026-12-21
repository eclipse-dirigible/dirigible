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
import static org.hamcrest.Matchers.comparesEqualTo;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.awaitility.Awaitility;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.logging.LogsAsserter;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import ch.qos.logback.classic.Level;
import io.restassured.config.JsonConfig;
import io.restassured.config.RestAssuredConfig;
import io.restassured.path.json.JsonPath;
import io.restassured.path.json.config.JsonPathConfig.NumberReturnType;

/**
 * A {@code reversals:} action (issue #7886) reverses a posted journal entry at runtime, through the
 * published application: the generated create-from compiles, creates the negated twin with every
 * line on its own side, links the two both ways past the original's {@code immutableWhen}, nets the
 * pair to zero, and refuses a second reversal, the reversal of a reversal, a draft, and a twin
 * dated into a CLOSED period.
 *
 * <p>
 * An entry an {@code onCreate} posting drafted for a payment, once rejected or reversed, is history
 * (#7959): the payment's next edit drafts a new entry from what it says now - and only an edit
 * does, not the derived write a roll-up makes on the payment when the twin is posted (#8504).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentReversalIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "reversal";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String EVENTS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT;
    private static final String REVERSE = EVENTS + "/ReverseEntryGenerate/run";
    private static final String POST = EVENTS + "/PostEntryTransition/run";
    private static final String ENTRIES = API + "/entry/EntryController";
    private static final String LINES = API + "/entry/EntryItemController";
    private static final String PAYMENTS = API + "/payment/PaymentController";
    private static final long TIMEOUT_SECONDS = 90;
    private static final String ACCOUNTS = API + "/account/AccountController";
    private static final String JOURNALS = API + "/journal/JournalController";
    private static final String JOURNAL_LINES = API + "/journal/JournalLineController";
    private static final String CLOSE_YEAR = EVENTS + "/CloseYearGenerate";
    private static final String OPENING_BALANCES = EVENTS + "/OpeningBalancesGenerate";
    private static final String OPENINGS = API + "/openingbalance/OpeningBalanceController";
    private static final String YEAR_BALANCE = "/services/java/" + PROJECT + "/gen/yearbalance/api/reports/YearBalanceController";
    /**
     * Numbers read as the decimals they are written as - an amount compared exactly, never as a float.
     */
    private static final RestAssuredConfig EXACT = RestAssuredConfig.config()
                                                                    .jsonConfig(JsonConfig.jsonConfig()
                                                                                          .numberReturnType(NumberReturnType.BIG_DECIMAL));

    private static final String INTENT_YAML = """
            name: reversal
            description: manual Reverse of a posted entry - the negated twin, linked both ways

            entities:
              - name: EntryStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              - name: PeriodStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              - name: FiscalPeriod
                period: { start: startDate, end: endDate, closedWhen: "Status == CLOSED" }
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: name,      type: string, length: 100 }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }
                relations:
                  - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }

              - name: Payment
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: date,   type: date, required: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }
                  # Kept from the entries by a roll-up: a DERIVED write on the payment, which posting the
                  # reversal's twin moves (#8504).
                  - { name: postedEntries, type: integer }

              - name: Entry
                immutableWhen: "Status == POSTED"
                immutableInPeriod: { period: FiscalPeriod, date: date }
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: date, type: date, required: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Status,     kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  - { name: Storno,     kind: manyToOne, to: Entry }
                  - { name: ReversedBy, kind: manyToOne, to: Entry }
                  - { name: Payment,    kind: manyToOne, to: Payment }

              - name: Account
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: code, type: string, required: true, length: 20 }
                relations:
                  - { name: ClosingAccount, kind: manyToOne, to: Account }

              - name: FiscalYear
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: name,      type: string, length: 20 }
                  - { name: startDate, type: date, required: true }
                  - { name: endDate,   type: date, required: true }

              # The ledger a year close books into (#8329): its reversal keeps the original's date, so
              # reversing a closing entry reopens the year it closed.
              - name: Journal
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  # Its number names it in a refusal, not its key (#9548).
                  - { name: number, type: string, length: 20, function: DocumentTitle, number: { series: Year Journal, stampOn: create } }
                  - { name: date, type: date, required: true }
                  - { name: note, type: string, length: 200 }
                relations:
                  - { name: Status,     kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  - { name: Year,       kind: manyToOne, to: FiscalYear }
                  - { name: Storno,     kind: manyToOne, to: Journal }
                  - { name: ReversedBy, kind: manyToOne, to: Journal }

              - name: JournalLine
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Journal,  kind: manyToOne, to: Journal, composition: true, required: true }
                  - { name: Account,  kind: manyToOne, to: Account, required: true }
                  - { name: Partner,  kind: manyToOne, to: Partner }
                  - { name: Document, kind: manyToOne, to: Invoice }

              # The subledger dimensions of a line: the counterparty and the open document it settles.
              - name: Partner
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }

              - name: Invoice
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, length: 20 }

              # Next year's opening balances (#8329): one row per balance-sheet row of the year's balance.
              - name: OpeningBalance
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                relations:
                  - { name: Year,     kind: manyToOne, to: FiscalYear }
                  - { name: Account,  kind: manyToOne, to: Account, required: true }
                  - { name: Partner,  kind: manyToOne, to: Partner }
                  - { name: Document, kind: manyToOne, to: Invoice }

              - name: EntryItem
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: debit,  type: decimal, precision: 18, scale: 2 }
                  - { name: credit, type: decimal, precision: 18, scale: 2 }
                  - { name: rate,   type: decimal, precision: 18, scale: 6 }
                  - { name: note,   type: string, length: 200 }
                relations:
                  - { name: Entry, kind: manyToOne, to: Entry, composition: true, required: true }

            seeds:
              - name: entry-statuses
                entity: EntryStatus
                rows:
                  - { id: 1, name: DRAFT,     stage: draft }
                  - { id: 2, name: POSTED,    stage: live }
                  - { id: 3, name: CANCELLED, stage: cancelled }
              - name: period-statuses
                entity: PeriodStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: CLOSED }

            transitions:
              - name: PostEntry
                forEntity: Entry
                from: [DRAFT]
                setStatus: POSTED
              # The accountant rejects a draft the posting made.
              - name: RejectEntry
                forEntity: Entry
                from: [DRAFT]
                setStatus: CANCELLED
              - name: PostJournal
                forEntity: Journal
                from: [DRAFT]
                setStatus: POSTED

            reports:
              - name: YearBalance
                kind: balance
                source: JournalLine
                date: Journal.date
                debit: debit
                credit: credit
                dimensions: [Account.id, Account.ClosingAccount, Partner.id, Document.id]

            # The year close (#8329): one journal whose lines take every result account's balance off it,
            # and one counter line per closing account receiving the opposite.
            generates:
              - name: closeYear
                from: FiscalYear
                to: Journal
                label: Close year
                map: { Year: id, date: endDate }
                defaults: { note: Year close }
                items:
                  fromReport: YearBalance
                  parameters: { fromDate: startDate, toDate: endDate }
                  to: JournalLine
                  where:
                    - { field: Account.ClosingAccount, op: ne, value: null }
                  map: { Account: Account.id, debit: closingCredit, credit: closingDebit }
                  counter: { Account: Account.ClosingAccount, debit: closingDebit, credit: closingCredit }
                undo: reverse
              # One opening row per balance-sheet account, counterparty and document still open (#8329).
              - name: openingBalances
                from: FiscalYear
                to: OpeningBalance
                label: Carry balances forward
                fromReport: YearBalance
                parameters: { fromDate: startDate, toDate: endDate }
                where:
                  - { field: Account.ClosingAccount, op: eq, value: null }
                  - { field: closingBalance, op: ne, value: 0 }
                backReference: Year
                map: { Account: Account.id, Partner: Partner.id, Document: Document.id, debit: closingNetDebit, credit: closingNetCredit }
                undo: delete

            postings:
              - name: paymentPosting
                event: { onCreate: Payment }
                creates: Entry
                backReference: Payment
                map: { date: date }
                items:
                  - { debit: "Amount" }
                  - { credit: "Amount" }

            rollups:
              - name: paymentPostedEntries
                entity: Entry
                via: Payment
                field: postedEntries
                where:
                  - { field: Status, op: eq, value: POSTED }

            reversals:
              - name: reverseEntry
                forEntity: Entry
                when: "Status == POSTED"
                label: Reverse
                link: Storno
                backLink: ReversedBy
                negate: [debit, credit]
                defaults: { date: now }
                refuse:
                  - { when: "ReversedBy != null", message: "This entry is already reversed" }
                  - { when: "Storno != null", message: "A reversal cannot be reversed - reverse the original entry" }
              - name: reverseJournal
                forEntity: Journal
                when: "Status == POSTED"
                link: Storno
                backLink: ReversedBy
                negate: [debit, credit]
                refuse:
                  - { when: "ReversedBy != null", message: "This journal is already reversed" }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    /** The generated handlers log through the client SDK, under {@code app.}; attached per test. */
    private LogsAsserter postingLogs;

    @BeforeEach
    void attachLogsAsserter() {
        postingLogs = new LogsAsserter("app.gen.events", Level.ERROR);
    }

    @Test
    void a_posted_entry_is_reversed_by_its_negated_twin_linked_both_ways() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        YearMonth month = YearMonth.now();
        int period = create(API + "/fiscalperiod/FiscalPeriodController", "{\"Name\":\"" + month + "\",\"StartDate\":\"" + month.atDay(1)
                + "\",\"EndDate\":\"" + month.atEndOfMonth() + "\",\"Status\":1}");
        LocalDate now = LocalDate.now();
        String today = now.toString();

        int original = postedEntry(today, "accrual");

        // A draft is not offered the action, and refused it when called anyway.
        int draft = create(ENTRIES, "{\"Date\":\"" + today + "\",\"Note\":\"draft\"}");
        reverse(draft, 409, "is allowed only from");

        // Reverse the posted entry: the twin is a DRAFT dated today, pointing at the original.
        int twin = reverse(original);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ENTRIES + "/" + twin)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Storno", equalTo(original))
                                                 .body("Status", equalTo(1))
                                                 .body("Date", equalTo(today))
                                                 .body("Note", equalTo("accrual"))
                                                 .body("ReversedBy", nullValue()),
                TIMEOUT_SECONDS);
        // Every line is copied onto its own side, the amount negated; the rate is copied as it stands.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(LINES + "?Entry=" + twin)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(2))
                                                 .body("Debit", equalTo(java.util.Arrays.asList(-100.0f, null)))
                                                 .body("Credit", equalTo(java.util.Arrays.asList(null, -100.0f)))
                                                 .body("Rate", equalTo(List.of(1.5f, 1.5f)))
                                                 .body("Note", equalTo(List.of("expense", "liability"))),
                TIMEOUT_SECONDS);
        // A typo in the master filter is the caller's mistake: a 400 about the parameter, like an
        // unparsable $limit, and never a 500 carrying Hibernate's coercion message (dirigible #8237).
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(LINES + "?Entry=abc")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("message", equalTo("The value entered is not valid."))
                                                 .body("field", equalTo("Entry")),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ENTRIES + "?$limit=abc")
                                                 .then()
                                                 .statusCode(400)
                                                 .body("field", equalTo("$limit")),
                TIMEOUT_SECONDS);
        // The original stays as it was, and names its reversal - written past its immutableWhen.
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ENTRIES + "/" + original)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReversedBy", equalTo(twin))
                                                 .body("Status", equalTo(2)),
                TIMEOUT_SECONDS);
        // The pair nets to zero on both sides once the twin is posted.
        post(twin);
        assertEquals(0.0, sum(original, "Debit") + sum(twin, "Debit"), 0.0001);
        assertEquals(0.0, sum(original, "Credit") + sum(twin, "Credit"), 0.0001);

        // A second Reverse of the same entry and a Reverse of the reversal are refused by name.
        reverse(original, 409, "This entry is already reversed");
        reverse(twin, 409, "A reversal cannot be reversed - reverse the original entry");

        // A twin dated into a CLOSED period is refused by the period lock, and nothing of it remains.
        int another = postedEntry(today, "rent");
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + period + ",\"Name\":\"" + month + "\",\"StartDate\":\"" + month.atDay(1)
                                                         + "\",\"EndDate\":\"" + month.atEndOfMonth() + "\",\"Status\":2}")
                                                 .when()
                                                 .put(API + "/fiscalperiod/FiscalPeriodController/" + period)
                                                 .then()
                                                 .statusCode(200));
        reverse(another, 400, "The Fiscal Period covering this date is closed");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ENTRIES + "/" + another)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("ReversedBy", nullValue()),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ENTRIES)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Storno", not(hasItem(another))),
                TIMEOUT_SECONDS);
        // Reopened: the methods share the database, and the other one books into this month.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + period + ",\"Name\":\"" + month + "\",\"StartDate\":\"" + month.atDay(1)
                                                         + "\",\"EndDate\":\"" + month.atEndOfMonth() + "\",\"Status\":1}")
                                                 .when()
                                                 .put(API + "/fiscalperiod/FiscalPeriodController/" + period)
                                                 .then()
                                                 .statusCode(200));
    }

    /**
     * The payment's entry is the LIVE one (#7959): an edit after the accountant rejected it, or after a
     * posted twin reversed it, drafts a new entry from the edited figures; rejections accumulate, and a
     * live draft is rewritten in place. A posted entry nobody reversed is still left alone.
     */
    @Test
    void an_edit_redrafts_the_entry_a_rejection_or_a_posted_reversal_retired() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        String today = LocalDate.now()
                                .toString();

        // Rejected, edited: a new draft. Rejected again, edited again: another. The live draft is then
        // rewritten by the next edit, never duplicated.
        int payment = create(PAYMENTS, "{\"Date\":\"" + today + "\",\"Amount\":10}");
        transition("RejectEntry", draftOf(payment, 10.0f));
        updatePayment(payment, today, 12);
        transition("RejectEntry", draftOf(payment, 12.0f));
        updatePayment(payment, today, 13);
        int live = draftOf(payment, 13.0f);
        updatePayment(payment, today, 14);
        awaitLines(live, 14.0f);
        assertEquals(3, entriesOf(payment).size(), "one entry per rejection round, and the live draft rewritten in place");

        // Posted, reversed by a twin that is posted too (the twin carries the payment's back-reference),
        // edited: a new draft.
        int reversed = create(PAYMENTS, "{\"Date\":\"" + today + "\",\"Amount\":20}");
        int original = draftOf(reversed, 20.0f);
        post(original);
        post(reverse(original));
        // Posting the twin moves the payment's roll-up - a derived write, announced on the payment's
        // -updated topic like an edit, but marked with the one column it wrote. It is not an edit: the
        // reversed payment keeps its two entries, the original and the twin (#8504).
        awaitPostedEntries(reversed, 2);
        Awaitility.await()
                  .pollInterval(1, TimeUnit.SECONDS)
                  .during(10, TimeUnit.SECONDS)
                  .atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                  .until(() -> entriesOf(reversed).size() == 2);
        updatePayment(reversed, today, 25);
        draftOf(reversed, 25.0f);
        assertEquals(3, entriesOf(reversed).size(), "the edit drafts the third entry, the original and the twin stay history");

        // Posted and not reversed, edited: reported, not redrafted.
        int posted = create(PAYMENTS, "{\"Date\":\"" + today + "\",\"Amount\":30}");
        int entry = draftOf(posted, 30.0f);
        post(entry);
        updatePayment(posted, today, 35);
        Awaitility.await()
                  .pollInterval(1, TimeUnit.SECONDS)
                  .atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                  .until(() -> postingLogs.containsMessage("Payment [" + posted + "] changed after Entry [" + entry + "]", Level.ERROR));
        assertEquals(List.of(entry), entriesOf(posted));
        awaitLines(entry, 30.0f);
    }

    /**
     * A year close generated from a balance report's rows (#8329): the closing journal takes every
     * result account's year balance off it - so the result accounts' trial balance is zero once it is
     * posted - and books the opposite on their closing account, one counter line for both. A second run
     * is refused while that journal stands; undo books its reversal, and once the reversal is posted
     * the year's balances are what they were and the year can be closed again.
     */
    @Test
    void a_year_is_closed_from_its_balance_report_and_the_undo_reopens_it() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int profitAndLoss = create(ACCOUNTS, "{\"Code\":\"899\"}");
        int expense = create(ACCOUNTS, "{\"Code\":\"600\",\"ClosingAccount\":" + profitAndLoss + "}");
        int revenue = create(ACCOUNTS, "{\"Code\":\"700\",\"ClosingAccount\":" + profitAndLoss + "}");
        int cash = create(ACCOUNTS, "{\"Code\":\"501\"}");
        int year = create(API + "/fiscalyear/FiscalYearController",
                "{\"Name\":\"2020\",\"StartDate\":\"2020-01-01\",\"EndDate\":\"2020-12-31\"}");
        postedJournal("2020-03-01", expense, "100.25", cash);
        postedJournal("2020-06-01", cash, "300.10", revenue);
        postedJournal("2020-09-01", expense, "50.00", cash);
        // After the year: not closed with it.
        postedJournal("2021-01-15", expense, "7.00", cash);

        int closing = closeYear(year, 200);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(JOURNALS + "/" + closing)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("Year", equalTo(year))
                                                 .body("Date", equalTo("2020-12-31"))
                                                 .body("Note", equalTo("Year close"))
                                                 .body("Status", equalTo(1)),
                TIMEOUT_SECONDS);
        // One line per result account, its year balance taken off; one counter line on the closing account.
        assertLine(closing, expense, "0", "150.25");
        assertLine(closing, revenue, "300.10", "0");
        assertLine(closing, profitAndLoss, "150.25", "300.10");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(JOURNAL_LINES + "?Journal=" + closing)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(3)),
                TIMEOUT_SECONDS);

        transition("PostJournal", closing);
        // The result accounts' trial balance over the year is zero; the closing account holds the profit.
        assertBalance(expense, "2020-12-31", "150.25", "150.25");
        assertBalance(revenue, "2020-12-31", "300.10", "300.10");
        assertBalance(profitAndLoss, "2020-12-31", "150.25", "300.10");

        // A second run is refused while the closing journal stands - naming it by its number, not its
        // key (#9548).
        String closingNumber = journalNumber(closing);
        JsonPath secondRun = refusal(CLOSE_YEAR + "/run", year);
        assertTrue(secondRun.getString("message")
                            .contains("already generated Journal [" + closingNumber + "]"),
                secondRun.prettify());
        assertEquals(closingNumber, secondRun.getString("messageParams.id"));

        // Undo books the journal's reversal: a negated twin linked both ways.
        AtomicReference<String> undone = new AtomicReference<>();
        restAssuredExecutor.execute(() -> undone.set(given().contentType("application/json")
                                                            .body("{\"id\":" + year + "}")
                                                            .when()
                                                            .post(CLOSE_YEAR + "/undo")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .asString()),
                TIMEOUT_SECONDS);
        JsonPath reversals = JsonPath.from(undone.get());
        assertEquals(1, reversals.getList("")
                                 .size(),
                "the undo should answer the one reversal it booked, got: " + undone.get());
        assertEquals(closing, reversals.getInt("[0].Storno"));
        int twin = reversals.getInt("[0].Id");
        // Both journals are named by their numbers, not their keys (#9548).
        String twinNumber = journalNumber(twin);
        assertNotEquals(closingNumber, twinNumber, "the reversal has a number of its own");
        JsonPath reversed = refusal(CLOSE_YEAR + "/undo", year);
        assertTrue(reversed.getString("message")
                           .contains("Journal [" + closingNumber + "] is already reversed by [" + twinNumber + "]"),
                reversed.prettify());
        assertEquals(closingNumber, reversed.getString("messageParams.id"));
        assertEquals(twinNumber, reversed.getString("messageParams.reversal"));
        // Not posted yet, the reversal retires nothing: the year stays closed.
        closeYear(year, 409);

        transition("PostJournal", twin);
        assertBalance(expense, "2020-12-31", "150.25", "0");
        assertBalance(revenue, "2020-12-31", "0", "300.10");
        assertBalance(profitAndLoss, "2020-12-31", "0", "0");
        // Reopened: the year closes again, to the same lines.
        int again = closeYear(year, 200);
        assertLine(again, expense, "0", "150.25");
        assertLine(again, profitAndLoss, "150.25", "300.10");
    }

    /**
     * Next year's opening balances generated from the same balance report (#8329): one row per
     * balance-sheet account, and per counterparty and document where the line carries them, holding its
     * net closing balance exactly - a settled document carries nothing forward. A second run is
     * refused, the undo deletes exactly the rows the run wrote, and the year can then be carried
     * forward again.
     */
    @Test
    void the_opening_balances_reproduce_the_closing_balance_sheet_and_the_undo_deletes_them() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int bank = create(ACCOUNTS, "{\"Code\":\"101\"}");
        int receivables = create(ACCOUNTS, "{\"Code\":\"411\"}");
        int equity = create(ACCOUNTS, "{\"Code\":\"301\"}");
        int acme = create(API + "/partner/PartnerController", "{\"Name\":\"Acme\"}");
        int globex = create(API + "/partner/PartnerController", "{\"Name\":\"Globex\"}");
        int paid = create(API + "/invoice/InvoiceController", "{\"Number\":\"INV-1\"}");
        int open = create(API + "/invoice/InvoiceController", "{\"Number\":\"INV-2\"}");
        int partly = create(API + "/invoice/InvoiceController", "{\"Number\":\"INV-3\"}");
        int year = create(API + "/fiscalyear/FiscalYearController",
                "{\"Name\":\"2018\",\"StartDate\":\"2018-01-01\",\"EndDate\":\"2018-12-31\"}");
        int earlier = create(API + "/fiscalyear/FiscalYearController",
                "{\"Name\":\"2017\",\"StartDate\":\"2017-01-01\",\"EndDate\":\"2017-12-31\"}");
        postedJournal("2018-02-01", receivable(receivables, acme, paid, "1000.00", true), line(equity, "1000.00", false));
        postedJournal("2018-03-01", receivable(receivables, globex, open, "250.50", true), line(equity, "250.50", false));
        postedJournal("2018-04-01", line(bank, "1000.00", true), receivable(receivables, acme, paid, "1000.00", false));
        postedJournal("2018-05-01", receivable(receivables, acme, partly, "99.99", true), line(equity, "99.99", false));
        // Paid after the year: still open at its end.
        postedJournal("2019-01-10", line(bank, "250.50", true), receivable(receivables, globex, open, "250.50", false));
        // A row of another year, which the undo of this one must leave alone.
        int other = create(OPENINGS, "{\"Year\":" + earlier + ",\"Account\":" + bank + ",\"Debit\":5}");

        AtomicReference<String> answer = new AtomicReference<>();
        restAssuredExecutor.execute(() -> answer.set(given().contentType("application/json")
                                                            .body("{\"id\":" + year + "}")
                                                            .when()
                                                            .post(OPENING_BALANCES + "/run")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .asString()),
                TIMEOUT_SECONDS);
        assertEquals(4, JsonPath.from(answer.get())
                                .getList("")
                                .size(),
                "one row per balance-sheet account, counterparty and open document, got: " + answer.get());
        // The closing balance sheet: the bank, each document still open on its counterparty, the equity -
        // and nothing for the settled invoice.
        assertOpening(year, "it.Account == " + bank, "1000.00", "0");
        assertOpening(year, "it.Document == " + open + " && it.Partner == " + globex, "250.50", "0");
        assertOpening(year, "it.Document == " + partly + " && it.Partner == " + acme, "99.99", "0");
        assertOpening(year, "it.Account == " + equity, "0", "1350.49");
        assertOpening(year, "it.Document == " + paid, null, null);

        // A second run is refused while the rows stand.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + year + "}")
                                                 .when()
                                                 .post(OPENING_BALANCES + "/run")
                                                 .then()
                                                 .statusCode(409)
                                                 .body(containsString("already generated 4 Opening Balance rows")),
                TIMEOUT_SECONDS);

        // Undo deletes exactly the rows the run wrote; another year's row stays.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + year + "}")
                                                 .when()
                                                 .post(OPENING_BALANCES + "/undo")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        assertEquals(0, openingRows(year).size());
        assertEquals(1, openingRows(earlier).size());
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(OPENINGS + "/" + other)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + year + "}")
                                                 .when()
                                                 .post(OPENING_BALANCES + "/undo")
                                                 .then()
                                                 .statusCode(409)
                                                 .body(containsString("there is nothing to undo")),
                TIMEOUT_SECONDS);

        // Undone, the year is carried forward again, to the same rows.
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + year + "}")
                                                 .when()
                                                 .post(OPENING_BALANCES + "/run")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
        assertEquals(4, openingRows(year).size());
        assertOpening(year, "it.Account == " + equity, "0", "1350.49");
    }

    /** A line on the account, debit or credit. */
    private static String line(int account, String amount, boolean debit) {
        return "\"Account\":" + account + ",\"" + (debit ? "Debit" : "Credit") + "\":" + amount;
    }

    /** A line on the account kept per counterparty and document. */
    private static String receivable(int account, int partner, int document, String amount, boolean debit) {
        return line(account, amount, debit) + ",\"Partner\":" + partner + ",\"Document\":" + document;
    }

    /** A POSTED journal of the two lines. */
    private void postedJournal(String date, String debitLine, String creditLine) {
        int journal = create(JOURNALS, "{\"Date\":\"" + date + "\"}");
        create(JOURNAL_LINES, "{\"Journal\":" + journal + "," + debitLine + "}");
        create(JOURNAL_LINES, "{\"Journal\":" + journal + "," + creditLine + "}");
        transition("PostJournal", journal);
    }

    /** The opening rows the year's run wrote. */
    private List<Object> openingRows(int year) {
        AtomicReference<List<Object>> rows = new AtomicReference<>();
        restAssuredExecutor.execute(() -> rows.set(given().when()
                                                          .get(OPENINGS + "?$limit=1000")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("findAll { it.Year == " + year + " }")),
                TIMEOUT_SECONDS);
        return rows.get();
    }

    /**
     * The year's one opening row matching {@code where} carries exactly these amounts - or, given none,
     * no row matches.
     */
    private void assertOpening(int year, String where, String debit, String credit) {
        String rows = "findAll { it.Year == " + year + " && " + where + " }";
        restAssuredExecutor.execute(() -> {
            var body = given().config(EXACT)
                              .when()
                              .get(OPENINGS + "?$limit=1000")
                              .then()
                              .statusCode(200)
                              .body(rows, hasSize(debit == null ? 0 : 1));
            if (debit != null) {
                body.body(rows + "[0].Debit", comparesEqualTo(new BigDecimal(debit)))
                    .body(rows + "[0].Credit", comparesEqualTo(new BigDecimal(credit)));
            }
        }, TIMEOUT_SECONDS);
    }

    /** A POSTED journal of one debit line and one credit line of {@code amount}. */
    private void postedJournal(String date, int debitAccount, String amount, int creditAccount) {
        int journal = create(JOURNALS, "{\"Date\":\"" + date + "\"}");
        create(JOURNAL_LINES, "{\"Journal\":" + journal + ",\"Account\":" + debitAccount + ",\"Debit\":" + amount + "}");
        create(JOURNAL_LINES, "{\"Journal\":" + journal + ",\"Account\":" + creditAccount + ",\"Credit\":" + amount + "}");
        transition("PostJournal", journal);
    }

    /** Runs the close; the journal it answers on 200, else 0. */
    /** A 409 a create-from endpoint answers, its JSON read from the text it is sent as. */
    private JsonPath refusal(String url, int id) {
        AtomicReference<String> body = new AtomicReference<>();
        restAssuredExecutor.execute(() -> body.set(given().contentType("application/json")
                                                          .body("{\"id\":" + id + "}")
                                                          .when()
                                                          .post(url)
                                                          .then()
                                                          .statusCode(409)
                                                          .extract()
                                                          .asString()),
                TIMEOUT_SECONDS);
        return JsonPath.from(body.get());
    }

    private String journalNumber(int journal) {
        AtomicReference<String> number = new AtomicReference<>();
        restAssuredExecutor.execute(() -> number.set(given().when()
                                                            .get(JOURNALS + "/" + journal)
                                                            .then()
                                                            .statusCode(200)
                                                            .body("Number", startsWith("YJ"))
                                                            .extract()
                                                            .path("Number")),
                TIMEOUT_SECONDS);
        return number.get();
    }

    private int closeYear(int year, int status) {
        AtomicInteger journal = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            var response = given().contentType("application/json")
                                  .body("{\"id\":" + year + "}")
                                  .when()
                                  .post(CLOSE_YEAR + "/run")
                                  .then()
                                  .statusCode(status);
            if (status == 200) {
                // The run answers its JSON as text, the way every generated create-from does.
                journal.set(JsonPath.from(response.extract()
                                                  .asString())
                                    .getInt("Id"));
            } else {
                response.body(containsString("already generated Journal"));
            }
        }, TIMEOUT_SECONDS);
        return journal.get();
    }

    /** The journal's one line on the account carries exactly these amounts. */
    private void assertLine(int journal, int account, String debit, String credit) {
        restAssuredExecutor.execute(() -> given().config(EXACT)
                                                 .when()
                                                 .get(JOURNAL_LINES + "?Journal=" + journal)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.Account == " + account + " }", hasSize(1))
                                                 .body("find { it.Account == " + account + " }.Debit",
                                                         comparesEqualTo(new BigDecimal(debit)))
                                                 .body("find { it.Account == " + account + " }.Credit",
                                                         comparesEqualTo(new BigDecimal(credit))),
                TIMEOUT_SECONDS);
    }

    /** The account's closing debit and credit in the balance report over 2020-01-01..{@code to}. */
    private void assertBalance(int account, String to, String debit, String credit) {
        String row = "find { it['Account Id'] == " + account + " }";
        restAssuredExecutor.execute(() -> given().config(EXACT)
                                                 .when()
                                                 .get(YEAR_BALANCE + "?fromDate=2020-01-01&toDate=" + to)
                                                 .then()
                                                 .statusCode(200)
                                                 .body(row + "['Closing Debit']", comparesEqualTo(new BigDecimal(debit)))
                                                 .body(row + "['Closing Credit']", comparesEqualTo(new BigDecimal(credit))),
                TIMEOUT_SECONDS);
    }

    /** The payment's one DRAFT entry, once its lines carry {@code amount} on both sides. */
    private int draftOf(int payment, float amount) {
        String drafts = "findAll { it.Payment == " + payment + " && it.Status == 1 }";
        AtomicInteger entry = new AtomicInteger();
        restAssuredExecutor.execute(() -> entry.set(given().when()
                                                           .get(ENTRIES + "?$limit=1000")
                                                           .then()
                                                           .statusCode(200)
                                                           .body(drafts, hasSize(1))
                                                           .extract()
                                                           .jsonPath()
                                                           .getInt(drafts + "[0].Id")),
                TIMEOUT_SECONDS);
        awaitLines(entry.get(), amount);
        return entry.get();
    }

    /** The payment's roll-up of its POSTED entries, once it reads {@code count}. */
    private void awaitPostedEntries(int payment, int count) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PAYMENTS + "/" + payment)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("PostedEntries", equalTo(count)),
                TIMEOUT_SECONDS);
    }

    private List<Integer> entriesOf(int payment) {
        AtomicReference<List<Integer>> entries = new AtomicReference<>();
        restAssuredExecutor.execute(() -> entries.set(given().when()
                                                             .get(ENTRIES + "?$limit=1000")
                                                             .then()
                                                             .statusCode(200)
                                                             .extract()
                                                             .jsonPath()
                                                             .getList("findAll { it.Payment == " + payment + " }.Id", Integer.class)));
        return entries.get();
    }

    private void awaitLines(int entry, float amount) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(LINES + "?Entry=" + entry)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(2))
                                                 .body("findAll { it.Debit == (" + amount + ") }.size()", equalTo(1))
                                                 .body("findAll { it.Credit == (" + amount + ") }.size()", equalTo(1)),
                TIMEOUT_SECONDS);
    }

    private void updatePayment(int payment, String date, int amount) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"Id\":" + payment + ",\"Date\":\"" + date + "\",\"Amount\":" + amount + "}")
                                                 .when()
                                                 .put(PAYMENTS + "/" + payment)
                                                 .then()
                                                 .statusCode(200));
    }

    private void transition(String name, int entry) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + entry + "}")
                                                 .when()
                                                 .post(EVENTS + "/" + name + "Transition/run")
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /** A POSTED entry dated {@code date}: a debit line and a credit line of 100 each. */
    private int postedEntry(String date, String note) {
        int entry = create(ENTRIES, "{\"Date\":\"" + date + "\",\"Note\":\"" + note + "\"}");
        create(LINES, "{\"Entry\":" + entry + ",\"Debit\":100,\"Rate\":1.5,\"Note\":\"expense\"}");
        create(LINES, "{\"Entry\":" + entry + ",\"Credit\":100,\"Rate\":1.5,\"Note\":\"liability\"}");
        post(entry);
        return entry;
    }

    private void post(int entry) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + entry + "}")
                                                 .when()
                                                 .post(POST)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    private int reverse(int entry) {
        AtomicReference<String> answer = new AtomicReference<>();
        restAssuredExecutor.execute(() -> answer.set(given().contentType("application/json")
                                                            .body("{\"id\":" + entry + "}")
                                                            .when()
                                                            .post(REVERSE)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .asString()),
                TIMEOUT_SECONDS);
        Matcher id = Pattern.compile("\"Id\"\\s*:\\s*(\\d+)")
                            .matcher(answer.get());
        assertTrue(id.find(), "the reversal should answer the created twin, got: " + answer.get());
        return Integer.parseInt(id.group(1));
    }

    private void reverse(int entry, int status, String message) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + entry + "}")
                                                 .when()
                                                 .post(REVERSE)
                                                 .then()
                                                 .statusCode(status)
                                                 .body(containsString(message)),
                TIMEOUT_SECONDS);
    }

    private double sum(int entry, String side) {
        AtomicReference<List<Float>> values = new AtomicReference<>();
        restAssuredExecutor.execute(() -> values.set(given().when()
                                                            .get(LINES + "?Entry=" + entry)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getList(side, Float.class)),
                TIMEOUT_SECONDS);
        return values.get()
                     .stream()
                     .filter(java.util.Objects::nonNull)
                     .mapToDouble(Float::doubleValue)
                     .sum();
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeIntent();
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeIntent() {
        writeProjectFile("app.intent", INTENT_YAML);
        writeProjectFile(PROJECT + ".numbers", "{\"series\": [{\"name\": \"Year Journal\", \"prefix\": \"YJ\", \"size\": 8}]}");
    }

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
