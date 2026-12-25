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
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.lessThan;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.mail.GreenMailConfig;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.icegreen.greenmail.util.GreenMail;

import jakarta.mail.BodyPart;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.internet.MimeMessage;

/**
 * A notify block's subject and body are translated like any other message - dirigible #8787.
 *
 * <p>
 * The generated en-US catalog carries each block's texts under {@code mail.<site>.<name>}, a
 * translator's bg-BG catalog translates them, and the generated sender resolves them in the
 * language the mail is delivered in - here the recipient's, read off the record through
 * {@code languageFrom:} on a plain notice with no attachment. A bg recipient reads the bg texts
 * with the fields filled, an en recipient the English ones, and a block the bg catalog does not
 * translate falls back to the authored text.
 *
 * <p>
 * The values in those texts are read in that language too (dirigible #9663), and so is a scheduled
 * notice's attachment (#9662): the record itself and its relations, translated through the
 * {@code _LANG} seeds, reach a bg recipient in bg whoever's work sends the mail - an event handler
 * bound to its en writer, a transition an en user moves, a process step acting for that user, or a
 * job that reads in no language.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentNotifyLanguageIT extends IntegrationTest {

    static {
        GreenMailConfig.configureDirigibleEmailService();
    }

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "notifylang";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String TICKETS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/ticket/TicketController";
    private static final String CLOSE_TICKET = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/CloseTicketTransition/run";
    private static final String REOPEN_TICKET = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/ReopenTicketTransition/run";
    private static final String JOBS = "/services/jobs/trigger/gen.events." + PROJECT + ".";

    /** A seeded ticket translated into bg, with a bg recipient. */
    private static final int PRINTER = 100;
    private static final long TIMEOUT_SECONDS = 90;
    private static final long MAIL_TIMEOUT_SECONDS = 60;

    private static final String BG_READER = "bg.reader@notify-language.test";
    private static final String EN_READER = "en.reader@notify-language.test";

    private static final String INTENT_YAML =
            """
                    name: notifylang
                    description: a mail is delivered in its recipient's language
                    languages: [en, bg]

                    entities:
                      - name: Language
                        fields:
                          - { name: id,   type: integer, primaryKey: true, generated: true }
                          - { name: code, type: string, length: 2 }
                      - name: TicketStatus
                        function: Setting
                        multilingual: true
                        fields:
                          - { name: id,   type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, length: 50 }
                      - name: Ticket
                        multilingual: true
                        fields:
                          - { name: id,    type: integer, primaryKey: true, generated: true }
                          - { name: name,  type: string, required: true, length: 100 }
                          - { name: email, type: string, length: 200, translatable: false }
                          - { name: note,  type: string, length: 20, translatable: false }
                        relations:
                          - { name: Language, kind: manyToOne, to: Language }
                          - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }
                      - name: Watcher
                        multilingual: true
                        fields:
                          - { name: id,    type: integer, primaryKey: true, generated: true }
                          - { name: title, type: string, length: 50 }
                          - { name: email, type: string, length: 200, translatable: false }
                        relations:
                          - { name: Ticket, kind: manyToOne, to: Ticket, required: true }
                          - { name: Language, kind: manyToOne, to: Language }
                      - name: Product
                        multilingual: true
                        fields:
                          - { name: id,   type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, length: 100 }
                      - name: ReminderLevel
                        function: Setting
                        multilingual: true
                        fields:
                          - { name: id,           type: integer, primaryKey: true, generated: true }
                          - { name: name,         type: string, length: 50 }
                          - { name: daysAfterDue, type: integer }
                          - { name: wording,      type: string, length: 200 }
                      - name: Invoice
                        function: Document
                        multilingual: true
                        fields:
                          - { name: id,      type: integer, primaryKey: true, generated: true }
                          - { name: number,  type: string, length: 20, function: DocumentTitle, translatable: false }
                          - { name: title,   type: string, length: 100 }
                          - { name: email,   type: string, length: 200, translatable: false }
                          - { name: dueDate, type: date }
                        relations:
                          - { name: Language, kind: manyToOne, to: Language }
                          - { name: Ticket, kind: manyToOne, to: Ticket }
                      - name: InvoiceItem
                        function: DocumentItem
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: quantity, type: integer }
                        relations:
                          - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                          - { name: Product, kind: manyToOne, to: Product, required: true }
                      - name: PaymentReminder
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                        relations:
                          - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                          - { name: Level,   kind: manyToOne, to: ReminderLevel }

                    notifications:
                      - name: ticketOpened
                        event: { onCreate: Ticket }
                        to: email
                        subject: "Ticket {name} opened"
                        body: "Ticket {name} was opened for {email}."
                        languageFrom: Language.code
                      - name: ticketUpdated
                        event: { onUpdate: Ticket, when: "note == 'notify'" }
                        to: email
                        subject: "Ticket {name} updated"
                        body: "Ticket {name} is {Status.name}."
                        languageFrom: Language.code
                      - name: ticketDeleted
                        event: { onDelete: Ticket }
                        to: email
                        subject: "Ticket {name} deleted"
                        body: "Ticket {name} was deleted."
                        languageFrom: Language.code

                    processes:
                      - name: Reviewing
                        trigger: { onUpdate: Ticket, when: "note == 'review'" }
                        steps:
                          - name: notify
                            kind: serviceTask
                            args:
                              notify:
                                to: email
                                subject: "Reviewing {name}"
                                body: "Ticket {name} is {Status.name}."
                                languageFrom: Language.code
                              next: done
                          - { name: done, kind: end }

                    transitions:
                      - name: CloseTicket
                        forEntity: Ticket
                        from: [1]
                        setStatus: 2
                        notify:
                          to: email
                          subject: "Ticket {name} closed"
                          body: "Ticket {name} is {Status.name}."
                          languageFrom: Language.code
                      - name: ReopenTicket
                        forEntity: Ticket
                        from: [2]
                        setStatus: 1
                        notify:
                          forEach: Watcher
                          to: email
                          subject: "Ticket {record.name} reopened"
                          body: "{title}: {record.name} is open again."
                          languageFrom: Language.code

                    reports:
                      - name: InvoiceLines
                        source: InvoiceItem
                        dimensions: [Product.name]
                        measures: ["sum(quantity)"]
                        parameters:
                          - { name: invoice, target: Invoice.number, op: like }

                    schedules:
                      - name: dunning
                        cron: "0 0 3 1 1 ?"
                        entity: Invoice
                        where:
                          - { field: dueDate, op: lt, value: CURRENT_DATE }
                        escalate:
                          ladder: ReminderLevel
                          after: daysAfterDue
                          since: dueDate
                          into: Level
                        generate:
                          to: PaymentReminder
                          unique: [Invoice, Level]
                          map: { Invoice: id }
                        notify:
                          to: email
                          subject: "Invoice {number} - {escalation.name}"
                          body: "{escalation.wording}: {title} ({Ticket.name})."
                          languageFrom: Language.code
                          attach: print
                      - name: statements
                        cron: "0 0 3 1 1 ?"
                        entity: Invoice
                        where:
                          - { field: id, op: eq, value: 1 }
                        notify:
                          to: email
                          subject: "Statement {number}"
                          body: "Your statement for {title}."
                          languageFrom: Language.code
                          attach: { report: InvoiceLines, bind: { invoice: number } }

                    seeds:
                      - name: languages
                        entity: Language
                        rows:
                          - { id: 1, code: bg }
                          - { id: 2, code: en }
                      - name: ticket-statuses
                        entity: TicketStatus
                        rows:
                          - { id: 1, name: Open }
                          - { id: 2, name: Closed }
                      - name: ticket-statuses-bg
                        entity: TicketStatus
                        language: bg
                        rows:
                          - { id: 1, name: "Отворена" }
                          - { id: 2, name: "Затворена" }
                      - name: tickets
                        entity: Ticket
                        rows:
                          - { id: 100, name: Printer, email: "bg.reader@notify-language.test", Language: 1, Status: 1 }
                      - name: tickets-bg
                        entity: Ticket
                        language: bg
                        rows:
                          - { id: 100, name: "Принтер" }
                      - name: watchers
                        entity: Watcher
                        rows:
                          - { id: 1, title: Owner, email: "bg.reader@notify-language.test", Ticket: 100, Language: 1 }
                      - name: watchers-bg
                        entity: Watcher
                        language: bg
                        rows:
                          - { id: 1, title: "Собственик" }
                      - name: products
                        entity: Product
                        rows:
                          - { id: 1, name: Laptop }
                      - name: products-bg
                        entity: Product
                        language: bg
                        rows:
                          - { id: 1, name: "Лаптоп" }
                      - name: reminder-levels
                        entity: ReminderLevel
                        rows:
                          - { id: 1, name: First, daysAfterDue: 1, wording: Please pay }
                      - name: reminder-levels-bg
                        entity: ReminderLevel
                        language: bg
                        rows:
                          - { id: 1, name: "Първо", wording: "Моля, платете" }
                      - name: invoices
                        entity: Invoice
                        rows:
                          - { id: 1, number: INV-1, title: Laptop order, email: "bg.reader@notify-language.test", dueDate: "2020-01-01", Language: 1, Ticket: 100 }
                      - name: invoices-bg
                        entity: Invoice
                        language: bg
                        rows:
                          - { id: 1, title: "Поръчка на лаптоп" }
                      - name: invoice-items
                        entity: InvoiceItem
                        rows:
                          - { id: 1, quantity: 2, Invoice: 1, Product: 1 }
                    """;

    /** The translator's overlay: the notification is translated, the transition's notice is not. */
    private static final String BG_CATALOG = """
            {
              "notifylang-model": {
                "mail": {
                  "notifications": {
                    "ticketOpened": {
                      "subject": "Заявка {name} е отворена",
                      "body": "Заявка {name} е отворена за {email}."
                    }
                  }
                }
              }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private GreenMail greenMail;

    @Test
    void a_mail_is_delivered_in_its_recipients_language() throws Exception {
        generateProject();
        assertGeneratedCatalog();
        writeProjectFile("i18n/bg-BG/notifylang.model.json", BG_CATALOG);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        create("{\"Name\":\"T1\",\"Email\":\"" + BG_READER + "\",\"Language\":1}");
        MimeMessage opened = awaitMail(BG_READER, "Заявка T1 е отворена");
        assertEquals("Заявка T1 е отворена за " + BG_READER + ".", plainText(opened));

        create("{\"Name\":\"T2\",\"Email\":\"" + EN_READER + "\",\"Language\":2}");
        MimeMessage english = awaitMail(EN_READER, "Ticket T2 opened");
        assertEquals("Ticket T2 was opened for " + EN_READER + ".", plainText(english));

        // An en user closes the bg customer's ticket. The bg catalog does not translate the
        // transition's notice, so the authored text goes out - with the ticket's own name and its
        // status read in bg (#9663), not in the language of the user who moved it.
        create(CLOSE_TICKET, "{\"id\":" + PRINTER + "}");
        awaitMail(BG_READER, "Ticket Принтер closed", "Ticket Принтер is Затворена.");

        // An en writer's update: the event carries the ticket as its writer read it, the notification
        // reads it again in bg.
        updateNote(PRINTER, "notify");
        awaitMail(BG_READER, "Ticket Принтер updated", "Ticket Принтер is Затворена.");

        // A process step, acting for the en writer whose update started it.
        updateNote(PRINTER, "review");
        awaitMail(BG_READER, "Reviewing Принтер", "Ticket Принтер is Затворена.");

        // A fan-out: each watcher's message reads its own row and the ticket again, in the row's language.
        create(REOPEN_TICKET, "{\"id\":" + PRINTER + "}");
        awaitMail(BG_READER, "Ticket Принтер reopened", "Собственик: Принтер is open again.");

        // A record deleted before its mail is read still gets it, from the event.
        int removed = create("{\"Name\":\"T3\",\"Email\":\"" + BG_READER + "\",\"Language\":1}");
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "en")
                                                 .when()
                                                 .delete(TICKETS + "/" + removed)
                                                 .then()
                                                 .statusCode(lessThan(300)),
                TIMEOUT_SECONDS);
        awaitMail(BG_READER, "Ticket T3 deleted", "Ticket T3 was deleted.");
    }

    /**
     * A schedule reads in no language (#9375), and its notice is read again in the mail's: the row, its
     * relation and its escalation level in the text, the document and the report it attaches - #9662
     * for the attachments, #9663 for the text.
     */
    @Test
    void a_scheduled_notice_and_its_attachment_are_read_in_the_mails_language() throws Exception {
        generateProject();
        // The scaffold seeds the en print templates; a bg reader's documents render from a bg copy.
        copyPrintTemplateToBg("Invoice");
        copyPrintTemplateToBg("InvoiceLines");
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        triggerJob("DunningJob");
        MimeMessage reminder = awaitMail(BG_READER, "Invoice INV-1 - Първо", "Моля, платете: Поръчка на лаптоп (Принтер).");
        assertTrue(attachedPdfText(reminder).contains("Лаптоп"), "the attached invoice prints its line's product in bg");

        triggerJob("StatementsJob");
        MimeMessage statement = awaitMail(BG_READER, "Statement INV-1", "Your statement for Поръчка на лаптоп.");
        assertTrue(attachedPdfText(statement).contains("Лаптоп"), "the attached report shows its product in bg");
    }

    private void copyPrintTemplateToBg(String document) {
        IResource template = repository.getResource(PROJECT_PATH + "/doc/Templates/" + document + "/Print/en/standard.print");
        assertTrue(template.exists(), "the en print template of " + document + " was not scaffolded");
        writeProjectFile("doc/Templates/" + document + "/Print/bg/standard.print",
                new String(template.getContent(), StandardCharsets.UTF_8));
    }

    /** Sets the ticket's note as an en writer: the form sends back the whole record it read. */
    private void updateNote(int id, String note) {
        restAssuredExecutor.execute(() -> {
            Map<String, Object> ticket = given().header("Accept-Language", "en")
                                                .when()
                                                .get(TICKETS + "/" + id)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getMap("");
            ticket.put("Note", note);
            given().header("Accept-Language", "en")
                   .contentType("application/json")
                   .body(ticket)
                   .when()
                   .put(TICKETS + "/" + id)
                   .then()
                   .statusCode(200);
        }, TIMEOUT_SECONDS);
    }

    /** Runs the job as the Jobs perspective's play button does, from an en request. */
    private void triggerJob(String job) {
        restAssuredExecutor.execute(() -> given().header("Accept-Language", "en")
                                                 .contentType("application/json")
                                                 .body("[]")
                                                 .when()
                                                 .post(JOBS + job)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
    }

    /**
     * The generated en-US catalog carries every notify block's texts under the key its sender reads.
     */
    private void assertGeneratedCatalog() {
        IResource catalog = repository.getResource(PROJECT_PATH + "/i18n/en-US/notifylang.model.json");
        assertTrue(catalog.exists(), "the en-US catalog of the model was not generated");
        JsonObject mail = JsonParser.parseString(new String(catalog.getContent(), StandardCharsets.UTF_8))
                                    .getAsJsonObject()
                                    .getAsJsonObject("notifylang-model")
                                    .getAsJsonObject("mail");
        JsonObject opened = mail.getAsJsonObject("notifications")
                                .getAsJsonObject("ticketOpened");
        assertEquals("Ticket {name} opened", opened.get("subject")
                                                   .getAsString());
        assertEquals("Ticket {name} was opened for {email}.", opened.get("body")
                                                                    .getAsString());
        assertEquals("Ticket {name} closed", mail.getAsJsonObject("transitions")
                                                 .getAsJsonObject("CloseTicket")
                                                 .get("subject")
                                                 .getAsString());
    }

    /**
     * A message with this subject and plain text delivered to the recipient, once it has arrived. A job
     * or a later update may mail the same subject again, so the text picks the message.
     */
    private MimeMessage awaitMail(String recipient, String subject, String text) throws MessagingException {
        AtomicReference<MimeMessage> found = new AtomicReference<>();
        await().atMost(MAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .until(() -> {
                   for (MimeMessage message : received(recipient, subject)) {
                       if (text.equals(plainText(message))) {
                           found.set(message);
                           return true;
                       }
                   }
                   return false;
               });
        return found.get();
    }

    /** The text of the message's PDF attachment. */
    private static String attachedPdfText(MimeMessage message) throws MessagingException, IOException {
        Multipart multipart = (Multipart) message.getContent();
        for (int i = 0; i < multipart.getCount(); i++) {
            BodyPart part = multipart.getBodyPart(i);
            if (part.isMimeType("application/pdf")) {
                try (PDDocument document = Loader.loadPDF(part.getInputStream()
                                                              .readAllBytes())) {
                    return new PDFTextStripper().getText(document);
                }
            }
        }
        throw new AssertionError("the message has no PDF attachment");
    }

    /** The one message with this subject delivered to the recipient, once it has arrived. */
    private MimeMessage awaitMail(String recipient, String subject) throws MessagingException {
        await().atMost(MAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .until(() -> received(recipient, subject).size() == 1);
        return received(recipient, subject).get(0);
    }

    private List<MimeMessage> received(String recipient, String subject) throws MessagingException {
        List<MimeMessage> matching = new ArrayList<>();
        for (MimeMessage message : greenMail.getReceivedMessages()) {
            if (subject.equals(message.getSubject()) && message.getRecipients(Message.RecipientType.TO)[0].toString()
                                                                                                          .equals(recipient)) {
                matching.add(message);
            }
        }
        return matching;
    }

    /** The decoded plain-text part of a message. */
    private static String plainText(MimeMessage message) throws MessagingException, IOException {
        Object content = message.getContent();
        if (content instanceof String text) {
            return text.trim();
        }
        Multipart multipart = (Multipart) content;
        for (int i = 0; i < multipart.getCount(); i++) {
            BodyPart part = multipart.getBodyPart(i);
            if (part.isMimeType("text/plain")) {
                return String.valueOf(part.getContent())
                             .trim();
            }
        }
        throw new AssertionError("the message has no plain-text part");
    }

    private int create(String body) {
        return create(TICKETS, body);
    }

    private int create(String controller, String body) {
        AtomicReference<Object> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get() instanceof Number number ? number.intValue() : -1;
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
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

    private void writeProjectFile(String fileName, String content) {
        String path = PROJECT_PATH + "/" + fileName;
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
