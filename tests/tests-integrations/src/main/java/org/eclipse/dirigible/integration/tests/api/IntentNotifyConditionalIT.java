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
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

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

import com.icegreen.greenmail.util.GreenMail;

import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;

/**
 * A notify text leaves a line out, and prints an empty value as nothing - dirigible #9252.
 *
 * <p>
 * The generator and parser tests prove the emitted conditions; this proves that they compile and
 * decide the delivered mail at three notify sites - a lifecycle notification with its marked-up
 * alternative, a process step and a transition - for a ticket that carries the optional values and
 * one that does not: a set-test on a text and a boolean, and a status compared by its seeded name.
 */
class IntentNotifyConditionalIT extends IntegrationTest {

    static {
        GreenMailConfig.configureDirigibleEmailService();
    }

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "notifycond";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/ticket/TicketController";
    private static final String DECLINE = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/DeclineTransition/run";
    private static final long TIMEOUT_SECONDS = 90;
    private static final long MAIL_TIMEOUT_SECONDS = 60;

    private static final String FULL = "full@notify-cond.test";
    private static final String BARE = "bare@notify-cond.test";

    private static final String INTENT_YAML = """
            name: notifycond
            description: a ticket's mails leave out the lines its empty values do not support

            entities:
              - name: TicketStatus
                function: Setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }
              - name: Ticket
                fields:
                  - { name: id,            type: integer, primaryKey: true, generated: true }
                  - { name: number,        type: string, length: 50 }
                  - { name: email,         type: string, length: 200 }
                  - { name: note,          type: string, length: 200 }
                  - { name: declineReason, type: string, length: 200 }
                  - { name: urgent,        type: boolean }
                relations:
                  - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }

            notifications:
              - name: ticketReceived
                event: { onCreate: Ticket }
                to: email
                subject: "Received {number}{#if urgent} (urgent){/if}"
                body: |
                  Your ticket {number} was received.
                  {#if note}Note: {note}{/if}
                  {#if Status == Open}It waits for a review.{/if}
                  Regards
                html: "<p>Ticket <b>{number}</b>{#if note}: <i>{note}</i>{/if}</p><p>Reason: [{declineReason}]</p>"

            processes:
              - name: Reviewing
                trigger: { onCreate: Ticket }
                steps:
                  - name: notify
                    kind: serviceTask
                    args:
                      notify:
                        to: email
                        subject: "Reviewing {number}"
                        body: "Reviewing{#if urgent} urgently{/if}."
                      next: done
                  - { name: done, kind: end }

            transitions:
              - name: Decline
                forEntity: Ticket
                from: [1]
                setStatus: 2
                notify:
                  to: email
                  subject: "Declined {number}"
                  body: |
                    Your ticket {number} was declined.
                    {#if declineReason}Reason: {declineReason}{/if}
                    {#if Status != Open}It is closed.{/if}

            seeds:
              - name: ticket-statuses
                entity: TicketStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Declined }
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
    void every_notify_site_keeps_only_the_lines_its_values_support() {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int full = create("{\"Number\":\"T-1\",\"Email\":\"" + FULL
                + "\",\"Note\":\"call me\",\"DeclineReason\":\"Smith & Sons <Ltd>\",\"Urgent\":true}");
        int bare = create("{\"Number\":\"T-2\",\"Email\":\"" + BARE + "\",\"Urgent\":false}");

        // A lifecycle notification: a boolean and a text set-test, and a status compared by its name.
        MimeMessage fullReceived = awaitMessage("Received T-1 (urgent)");
        assertThat(text(fullReceived, "text/plain")).isEqualTo(
                "Your ticket T-1 was received.\nNote: call me\nIt waits for a review.\nRegards");
        assertThat(text(fullReceived, "text/html")).isEqualTo(
                "<p>Ticket <b>T-1</b>: <i>call me</i></p><p>Reason: [Smith &amp; Sons &lt;Ltd&gt;]</p>");
        MimeMessage bareReceived = awaitMessage("Received T-2");
        assertThat(text(bareReceived, "text/plain")).as("a left-out block takes its line with it")
                                                    .isEqualTo("Your ticket T-2 was received.\nIt waits for a review.\nRegards");
        assertThat(text(bareReceived, "text/html")).as("an empty value prints as nothing in the markup too, never null")
                                                   .isEqualTo("<p>Ticket <b>T-2</b></p><p>Reason: []</p>");

        // A process step.
        assertThat(text(awaitMessage("Reviewing T-1"), "text/plain")).isEqualTo("Reviewing urgently.");
        assertThat(text(awaitMessage("Reviewing T-2"), "text/plain")).isEqualTo("Reviewing.");

        // A transition, decided on the record as it stands after the flip.
        decline(full);
        decline(bare);
        assertThat(text(awaitMessage("Declined T-1"), "text/plain")).isEqualTo(
                "Your ticket T-1 was declined.\nReason: Smith & Sons <Ltd>\nIt is closed.");
        assertThat(text(awaitMessage("Declined T-2"), "text/plain")).isEqualTo("Your ticket T-2 was declined.\nIt is closed.");
    }

    private MimeMessage awaitMessage(String subject) {
        AtomicReference<MimeMessage> found = new AtomicReference<>();
        await().atMost(MAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .until(() -> {
                   for (MimeMessage message : greenMail.getReceivedMessages()) {
                       if (subject.equals(message.getSubject())) {
                           found.set(message);
                           return true;
                       }
                   }
                   return false;
               });
        return found.get();
    }

    /**
     * The decoded text of a message's part of one type, with the transport's line ends read back as the
     * authored ones and the trailing line end of a block scalar dropped.
     */
    private static String text(Part part, String type) {
        try {
            if (part.isMimeType(type)) {
                return part.getContent()
                           .toString()
                           .replace("\r\n", "\n")
                           .stripTrailing();
            }
            if (part.getContent() instanceof Multipart multipart) {
                for (int i = 0; i < multipart.getCount(); i++) {
                    String found = text(multipart.getBodyPart(i), type);
                    if (found != null) {
                        return found;
                    }
                }
            }
            return null;
        } catch (MessagingException | java.io.IOException e) {
            throw new IllegalStateException("Cannot read the mailed " + type + " part", e);
        }
    }

    private int create(String body) {
        AtomicReference<Object> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(API)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get() instanceof Number number ? number.intValue() : -1;
    }

    private void decline(int ticket) {
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body("{\"id\":" + ticket + "}")
                                                 .when()
                                                 .post(DECLINE)
                                                 .then()
                                                 .statusCode(200),
                TIMEOUT_SECONDS);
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
