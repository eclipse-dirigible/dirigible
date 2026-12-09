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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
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
import org.springframework.test.annotation.DirtiesContext;

import com.icegreen.greenmail.util.GreenMail;

import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Multipart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;

/**
 * Notify blocks share one e-mail layout - dirigible #9251.
 *
 * <p>
 * The model's {@code mailLayout:} default wraps a notification's markup and plain text in the
 * declared layout, whose own placeholder resolves against the record and is escaped in the markup
 * like any value; a transition's {@code layout: none} sends its text as written.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentNotifyLayoutIT extends IntegrationTest {

    static {
        GreenMailConfig.configureDirigibleEmailService();
    }

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "notifylayout";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String TICKETS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/ticket/TicketController";
    private static final String CLOSE_TICKET = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/CloseTicketTransition/run";
    private static final long TIMEOUT_SECONDS = 90;
    private static final long MAIL_TIMEOUT_SECONDS = 60;

    private static final String READER = "reader@notify-layout.test";

    private static final String INTENT_YAML = """
            name: notifylayout
            description: notify blocks share one e-mail layout

            mailLayout: standard
            mailLayouts:
              - name: standard
                html: '<div class="header">Acme</div>{content}<div class="footer">About {name}</div>'
                body: "{content}\\n\\n-- Acme"

            entities:
              - name: TicketStatus
                function: Setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 50 }
              - name: Ticket
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: name,  type: string, required: true, length: 100 }
                  - { name: email, type: string, length: 200 }
                relations:
                  - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }

            notifications:
              - name: ticketOpened
                event: { onCreate: Ticket }
                to: email
                subject: "Ticket opened"
                body: "Ticket {name} was opened."
                html: "<p>Ticket <b>{name}</b> was opened.</p>"

            transitions:
              - name: CloseTicket
                forEntity: Ticket
                from: [1]
                setStatus: 2
                notify:
                  layout: none
                  to: email
                  subject: "Ticket closed"
                  body: "Ticket {name} is closed."

            seeds:
              - name: ticket-statuses
                entity: TicketStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Closed }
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
    void notify_blocks_share_the_declared_layout() throws Exception {
        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();

        int ticket = create(TICKETS, "{\"Name\":\"T1 & Co\",\"Email\":\"" + READER + "\"}");
        MimeMessage opened = awaitMail("Ticket opened");
        assertEquals(
                "<div class=\"header\">Acme</div><p>Ticket <b>T1 &amp; Co</b> was opened.</p>"
                        + "<div class=\"footer\">About T1 &amp; Co</div>",
                part(opened, "text/html"),
                "the block's markup sits in the layout's slot, and the layout's own placeholder is an escaped value");
        assertEquals("Ticket T1 & Co was opened.\n\n-- Acme", part(opened, "text/plain"));

        create(CLOSE_TICKET, "{\"id\":" + ticket + "}");
        MimeMessage closed = awaitMail("Ticket closed");
        assertEquals("Ticket T1 & Co is closed.", part(closed, "text/plain"), "layout: none keeps the block out of the default");
        assertNull(part(closed, "text/html"));
    }

    /** The one message with this subject delivered to the reader, once it has arrived. */
    private MimeMessage awaitMail(String subject) throws MessagingException {
        await().atMost(MAIL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
               .until(() -> received(subject).size() == 1);
        return received(subject).get(0);
    }

    private List<MimeMessage> received(String subject) throws MessagingException {
        List<MimeMessage> matching = new ArrayList<>();
        for (MimeMessage message : greenMail.getReceivedMessages()) {
            if (subject.equals(message.getSubject()) && message.getRecipients(Message.RecipientType.TO)[0].toString()
                                                                                                          .equals(READER)) {
                matching.add(message);
            }
        }
        return matching;
    }

    /**
     * The decoded part of the given type, line endings normalised; null when the message has none. The
     * parts are walked recursively, as the alternative may sit inside a mixed multipart.
     */
    private static String part(Part part, String mimeType) throws MessagingException, IOException {
        if (part.isMimeType(mimeType)) {
            return normalized(String.valueOf(part.getContent()));
        }
        if (part.getContent() instanceof Multipart multipart) {
            for (int i = 0; i < multipart.getCount(); i++) {
                String found = part(multipart.getBodyPart(i), mimeType);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static String normalized(String text) {
        return text.replace("\r\n", "\n")
                   .trim();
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
