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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.restassured.response.Response;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;

/**
 * The intent's {@code share:} at runtime (#8613), through the published application: an issued
 * document gets a link a user creates, a reader without a session opens the stored copy through it,
 * and every way the link must NOT answer - a draft, a caller without the role, the record's own
 * identifiers in place of the token, another tenant's host, a revoke, an expiry, a void - is asked
 * over HTTP, at the public route itself. A document revised and re-published under the same record
 * reaches its links only when its entity declares {@code serves: latest} (#9566).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentShareLinkIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "sharing";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String INVOICES = API + "/invoice/InvoiceController";
    private static final String COPIES = API + "/invoice/InvoiceCopyController";
    private static final String NOTES = API + "/note/NoteController";
    private static final String ARTICLES = API + "/article/ArticleController";
    private static final String ARTICLE_COPIES = API + "/article/ArticleCopyController";
    private static final String PROCEDURES = API + "/procedure/ProcedureController";
    private static final String PROCEDURE_COPIES = API + "/procedure/ProcedureCopyController";
    private static final String PUBLIC_SHARE = "/public/share/";
    private static final String HOST = "localhost";
    private static final long TIMEOUT_SECONDS = 120;

    private static final int DRAFT = 1;
    private static final int ISSUED = 2;
    private static final int VOIDED = 3;

    private static final int PUBLISHED = 1;
    private static final int REVISING = 2;
    private static final int WITHDRAWN = 3;

    private static final String OUTSIDER = "share-it-outsider";
    private static final String SHARER = "share-it-sharer";
    private static final String PASSWORD = "share-it-password";

    /**
     * An invoice whose issued copy may be shared while it is ISSUED, by the Sharer role; its copy is
     * minted by the process its creation starts. Note declares no share: - it must get no route. An
     * article and a procedure are published documents, minted once when created and once more when
     * re-published after a revision; the article's links serve its newest copy (serves: latest), the
     * procedure's the copy they were created with.
     */
    private static final String INTENT_YAML = """
            name: sharing
            description: share fixture - an issued document handed out through a link

            entities:
              - name: InvoiceStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }

              - name: Invoice
                function: Document
                share:
                  when: "status == ISSUED"
                  copy: InvoiceCopy
                  roles: [Sharer]
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 60, required: true, function: DocumentTitle }
                  - { name: ref,   type: uuid }
                relations:
                  - { name: status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus }

              - name: InvoiceLine
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }

              - name: InvoiceCopy
                function: Snapshot
                relations:
                  - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }

              - name: Note
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string, length: 60 }

              - name: PublicationStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 40 }

              - name: Article
                function: Document
                share:
                  when: "status != WITHDRAWN"
                  copy: ArticleCopy
                  serves: latest
                  roles: [Sharer]
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 60, required: true, function: DocumentTitle }
                relations:
                  - { name: status, kind: manyToOne, to: PublicationStatus, function: EntityStatus }

              - name: ArticleSection
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Article, kind: manyToOne, to: Article, composition: true, required: true }

              - name: ArticleCopy
                function: Snapshot
                relations:
                  - { name: Article, kind: manyToOne, to: Article, composition: true, required: true }

              - name: Procedure
                function: Document
                share:
                  when: "status != WITHDRAWN"
                  copy: ProcedureCopy
                  roles: [Sharer]
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 60, required: true, function: DocumentTitle }
                relations:
                  - { name: status, kind: manyToOne, to: PublicationStatus, function: EntityStatus }

              - name: ProcedureStep
                function: DocumentItem
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: note, type: string, length: 60 }
                relations:
                  - { name: Procedure, kind: manyToOne, to: Procedure, composition: true, required: true }

              - name: ProcedureCopy
                function: Snapshot
                relations:
                  - { name: Procedure, kind: manyToOne, to: Procedure, composition: true, required: true }

            permissions:
              - { role: Sharer, description: May hand an issued invoice to its customer }

            seeds:
              - name: invoice-statuses
                entity: InvoiceStatus
                rows:
                  - { id: 1, name: DRAFT }
                  - { id: 2, name: ISSUED }
                  - { id: 3, name: VOIDED }
              - name: publication-statuses
                entity: PublicationStatus
                rows:
                  - { id: 1, name: PUBLISHED }
                  - { id: 2, name: REVISING }
                  - { id: 3, name: WITHDRAWN }

            processes:
              - name: InvoiceMint
                trigger: { onCreate: Invoice }
                steps:
                  - { name: mint,   kind: serviceTask, args: { delegate: gen.events.InvoiceSnapshotGenerator, next: minted } }
                  - { name: minted, kind: end }
              - name: ArticlePublish
                trigger: { onCreate: Article }
                steps:
                  - { name: mint,      kind: serviceTask, args: { delegate: gen.events.ArticleSnapshotGenerator, next: republish } }
                  - { name: republish, kind: wait, args: { onUpdate: Article, when: "status == PUBLISHED", next: remint } }
                  - { name: remint,    kind: serviceTask, args: { delegate: gen.events.ArticleSnapshotGenerator, next: minted } }
                  - { name: minted,    kind: end }
              - name: ProcedurePublish
                trigger: { onCreate: Procedure }
                steps:
                  - { name: mint,      kind: serviceTask, args: { delegate: gen.events.ProcedureSnapshotGenerator, next: republish } }
                  - { name: republish, kind: wait, args: { onUpdate: Procedure, when: "status == PUBLISHED", next: remint } }
                  - { name: remint,    kind: serviceTask, args: { delegate: gen.events.ProcedureSnapshotGenerator, next: minted } }
                  - { name: minted,    kind: end }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Test
    void an_issued_document_is_read_through_its_link_and_through_nothing_else() throws SQLException {
        DirigibleTestTenant otherTenant = new DirigibleTestTenant("share-it-other");
        createTenants(otherTenant);
        waitForTenantsProvisioning(List.of(otherTenant));

        generateProject();
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        securityUtil.ensureUserInDefaultTenant(OUTSIDER, PASSWORD);
        securityUtil.ensureUserInDefaultTenant(SHARER, PASSWORD, "Sharer");

        int invoice = create(INVOICES, "First invoice", DRAFT);
        Map<String, Object> copy = awaitCopy(invoice);
        byte[] issuedCopy = download(COPIES, (Integer) copy.get("Id"));
        assertTrue(new String(issuedCopy, 0, 5, StandardCharsets.ISO_8859_1).startsWith("%PDF"), "the minted copy is a PDF");

        // (1) A DRAFT has a copy and still cannot be shared: the declared state decides, not the file.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(INVOICES + "/" + invoice + "/share-links")
                                                 .then()
                                                 .statusCode(409)
                                                 .body(containsString("cannot be shared in its current state")));
        moveTo(INVOICES, invoice, ISSUED);

        // (2) Creating a link takes one of the declared roles - a signed-in user without it is refused
        // on all three endpoints, and so is nobody at all.
        restAssuredExecutor.execute(() -> {
            given().when()
                   .post(INVOICES + "/" + invoice + "/share-links")
                   .then()
                   .statusCode(403);
            given().when()
                   .get(INVOICES + "/" + invoice + "/share-links")
                   .then()
                   .statusCode(403);
            given().when()
                   .delete(INVOICES + "/" + invoice + "/share-links/anything")
                   .then()
                   .statusCode(403);
        }, OUTSIDER, PASSWORD);

        // (3) A holder of the role creates the link; the answer carries the URL once, and no listing
        // gives the token back.
        AtomicReference<String> url = new AtomicReference<>();
        AtomicReference<String> linkId = new AtomicReference<>();
        restAssuredExecutor.execute(() -> {
            Response created = given().when()
                                      .post(INVOICES + "/" + invoice + "/share-links");
            created.then()
                   .statusCode(201)
                   .body("status", equalTo("ACTIVE"))
                   .body("expiresAt", nullValue())
                   .body("fileName", equalTo(copy.get("FileName")))
                   .body("url", containsString(PUBLIC_SHARE));
            url.set(created.path("url"));
            linkId.set(created.path("id"));
        }, SHARER, PASSWORD);
        String token = url.get()
                          .substring(url.get()
                                        .indexOf(PUBLIC_SHARE)
                                  + PUBLIC_SHARE.length());
        assertEquals(43, token.length(), "the token is 256 random bits, base64url");
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + invoice + "/share-links")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("", hasSize(1))
                                                 .body("[0].id", equalTo(linkId.get()))
                                                 .body("[0].openCount", equalTo(0))
                                                 .body(not(containsString(token))));

        // (4) A reader with no session opens exactly the issued copy - and the answer creates no
        // session, is not cacheable, not indexable and leaks no referrer.
        restAssuredExecutor.execute(() -> {
            Response opened = given().when()
                                     .get(PUBLIC_SHARE + token);
            opened.then()
                  .statusCode(200)
                  .header("Content-Type", startsWith("application/pdf"))
                  .header("Content-Disposition", startsWith("inline"))
                  .header("Cache-Control", containsString("no-store"))
                  .header("X-Robots-Tag", containsString("noindex"))
                  .header("Referrer-Policy", equalTo("no-referrer"))
                  .header("Set-Cookie", nullValue());
            assertArrayEquals(issuedCopy, opened.asByteArray(), "the link serves the stored copy, byte for byte");
        }, HOST);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(INVOICES + "/" + invoice + "/share-links")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].openCount", equalTo(1))
                                                 .body("[0].lastOpenedAt", notNullValue()));

        // (5) What identifies the document does not open it: the record's uuid is printed on it and is
        // no secret, and neither the link's id nor the record's key is the token.
        String recordUuid = recordUuid(invoice);
        assertMiss(recordUuid, HOST);
        assertMiss(linkId.get(), HOST);

        // (6) The token is bound to its tenant: on another tenant's host it is nobody's link.
        assertMiss(token, otherTenant.getHost());

        // (7) An entity that declares no share: has no route at all.
        restAssuredExecutor.execute(() -> given().when()
                                                 .post(NOTES + "/1/share-links")
                                                 .then()
                                                 .statusCode(404));

        // (8) A revoke is immediate, and takes the link through the record it belongs to only.
        restAssuredExecutor.execute(() -> {
            given().when()
                   .delete(INVOICES + "/" + (invoice + 1000) + "/share-links/" + linkId.get())
                   .then()
                   .statusCode(404);
            given().when()
                   .delete(INVOICES + "/" + invoice + "/share-links/" + linkId.get())
                   .then()
                   .statusCode(greaterThanOrEqualTo(200));
            given().when()
                   .get(INVOICES + "/" + invoice + "/share-links")
                   .then()
                   .statusCode(200)
                   .body("[0].status", equalTo("REVOKED"))
                   .body("[0].revokedBy", equalTo(SHARER));
        }, SHARER, PASSWORD);
        assertMiss(token, HOST);

        // (9) An expired link answers the same 404.
        String expiring = createLink(INVOICES, invoice);
        assertOpens(expiring);
        expire(expiring);
        assertMiss(expiring, HOST);

        // (10) A voided document takes its links with it: the link stops answering, is revoked for good,
        // and no new one can be created.
        String voided = createLink(INVOICES, invoice);
        assertOpens(voided);
        moveTo(INVOICES, invoice, VOIDED);
        assertMiss(voided, HOST);
        restAssuredExecutor.execute(() -> {
            given().when()
                   .get(INVOICES + "/" + invoice + "/share-links")
                   .then()
                   .statusCode(200)
                   .body("[0].status", equalTo("REVOKED"))
                   .body("[0].revokedBy", equalTo("system"));
            given().when()
                   .post(INVOICES + "/" + invoice + "/share-links")
                   .then()
                   .statusCode(409);
        });

        // (11) A document revised and re-published under the same record (#9566): the re-publish mints
        // the next copy. The article's link (serves: latest) follows it; the procedure's (the default)
        // keeps the copy it was created with; and neither serves a revision that is not published yet.
        int article = create(ARTICLES, "Article as first published", PUBLISHED);
        int procedure = create(PROCEDURES, "Procedure as first published", PUBLISHED);
        byte[] articleFirst = download(ARTICLE_COPIES, newestCopy(ARTICLE_COPIES, "Article", article, 1));
        byte[] procedureFirst = download(PROCEDURE_COPIES, newestCopy(PROCEDURE_COPIES, "Procedure", procedure, 1));
        String articleLink = createLink(ARTICLES, article);
        String procedureLink = createLink(PROCEDURES, procedure);
        assertServes(articleLink, articleFirst);
        assertServes(procedureLink, procedureFirst);

        edit(ARTICLES, article, Map.of("Title", "Article revised, not published yet", "Status", REVISING));
        edit(PROCEDURES, procedure, Map.of("Title", "Procedure revised, not published yet", "Status", REVISING));
        assertServes(articleLink, articleFirst);
        assertServes(procedureLink, procedureFirst);

        moveTo(ARTICLES, article, PUBLISHED);
        moveTo(PROCEDURES, procedure, PUBLISHED);
        byte[] articleRevised = download(ARTICLE_COPIES, newestCopy(ARTICLE_COPIES, "Article", article, 2));
        newestCopy(PROCEDURE_COPIES, "Procedure", procedure, 2);
        assertFalse(Arrays.equals(articleFirst, articleRevised), "the re-publish stores a copy of its own");
        assertServes(articleLink, articleRevised);
        assertServes(procedureLink, procedureFirst);

        // (12) Withdrawn, the article takes its link with it for good, newest copy or not; deleted, the
        // procedure takes its own.
        moveTo(ARTICLES, article, WITHDRAWN);
        assertMiss(articleLink, HOST);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(ARTICLES + "/" + article + "/share-links")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("[0].status", equalTo("REVOKED"))
                                                 .body("[0].revokedBy", equalTo("system")));
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete(PROCEDURES + "/" + procedure)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200))
                                                 .statusCode(lessThan(300)));
        assertMiss(procedureLink, HOST);

        // A link of another issued document, which has to keep answering through the throttle below.
        int kept = create(INVOICES, "Kept invoice", DRAFT);
        awaitCopy(kept);
        moveTo(INVOICES, kept, ISSUED);
        String keptToken = createLink(INVOICES, kept);
        assertOpens(keptToken);

        // (13) An address that keeps asking for links that do not answer is throttled - 429 with a
        // Retry-After - well before it could try a meaningful number of tokens.
        boolean throttled = false;
        for (int attempt = 0; attempt < 12 && !throttled; attempt++) {
            AtomicInteger status = new AtomicInteger();
            AtomicReference<String> retryAfter = new AtomicReference<>();
            String guess = "guess-" + attempt;
            restAssuredExecutor.execute(() -> {
                Response answer = given().when()
                                         .get(PUBLIC_SHARE + guess);
                status.set(answer.statusCode());
                retryAfter.set(answer.header("Retry-After"));
            }, HOST);
            if (status.get() == 429) {
                assertNotNull(retryAfter.get(), "a throttled answer says when to come back");
                throttled = true;
            } else {
                assertEquals(404, status.get());
            }
        }
        assertTrue(throttled, "repeated misses from one address must be throttled");

        // (14) The throttle is for the misses only: every reader behind one proxy shares its address, so
        // a link that answers still opens from the throttled address, while the next guess is refused.
        assertOpens(keptToken);
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SHARE + "guess-after-a-hit")
                                                 .then()
                                                 .statusCode(429)
                                                 .header("Retry-After", notNullValue()),
                HOST);
    }

    private void assertOpens(String token) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .get(PUBLIC_SHARE + token)
                                                 .then()
                                                 .statusCode(200),
                HOST);
    }

    /** An unknown, expired, revoked or foreign token: one and the same 404, with nothing in it. */
    private void assertMiss(String token, String host) {
        restAssuredExecutor.execute(() -> {
            Response missed = given().when()
                                     .get(PUBLIC_SHARE + token);
            missed.then()
                  .statusCode(404)
                  .header("Set-Cookie", nullValue());
            assertFalse(missed.asString()
                              .contains("%PDF"),
                    "a miss serves no document");
            assertEquals("", missed.asString(), "a miss says nothing about why");
        }, host);
    }

    /** The one stored copy a link answers with, byte for byte. */
    private void assertServes(String token, byte[] copy) {
        restAssuredExecutor.execute(() -> assertArrayEquals(copy, given().when()
                                                                         .get(PUBLIC_SHARE + token)
                                                                         .then()
                                                                         .statusCode(200)
                                                                         .extract()
                                                                         .asByteArray()),
                HOST);
    }

    private String createLink(String api, int document) {
        AtomicReference<String> url = new AtomicReference<>();
        restAssuredExecutor.execute(() -> url.set(given().when()
                                                         .post(api + "/" + document + "/share-links")
                                                         .then()
                                                         .statusCode(201)
                                                         .extract()
                                                         .path("url")));
        return url.get()
                  .substring(url.get()
                                .indexOf(PUBLIC_SHARE)
                          + PUBLIC_SHARE.length());
    }

    /**
     * Puts the newest link of the default tenant in the past - the one thing a test cannot wait for.
     */
    private void expire(String token) throws SQLException {
        String sql = "UPDATE \"DIRIGIBLE_SHARE_LINKS\" SET \"SHARE_EXPIRES_AT\" = ? WHERE \"SHARE_REVOKED_AT\" IS NULL";
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setTimestamp(1, Timestamp.from(Instant.now()
                                                            .minusSeconds(60)));
            assertEquals(1, statement.executeUpdate(), "exactly the one live link [" + token.substring(0, 4) + "...] expires");
        }
    }

    private int create(String api, String title, int status) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body("{\"Title\":\"" + title + "\",\"Status\":" + status + "}")
                                                        .when()
                                                        .post(api)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    private void moveTo(String api, int document, int status) {
        edit(api, document, Map.of("Status", status));
    }

    private void edit(String api, int document, Map<String, Object> changes) {
        restAssuredExecutor.execute(() -> {
            Map<String, Object> stored = given().when()
                                                .get(api + "/" + document)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .jsonPath()
                                                .getMap("");
            stored.putAll(changes);
            Response updated = given().contentType("application/json")
                                      .body(stored)
                                      .when()
                                      .put(api + "/" + document);
            updated.then()
                   .statusCode(200);
            changes.forEach((property, value) -> updated.then()
                                                        .body(property, equalTo(value)));
        });
    }

    private String recordUuid(int invoice) {
        AtomicReference<String> uuid = new AtomicReference<>();
        restAssuredExecutor.execute(() -> uuid.set(given().when()
                                                          .get(INVOICES + "/" + invoice)
                                                          .then()
                                                          .statusCode(200)
                                                          .body("Ref", notNullValue())
                                                          .extract()
                                                          .path("Ref")));
        return uuid.get();
    }

    /** The copy the creation's process minted - asynchronous, so polled. */
    private Map<String, Object> awaitCopy(int invoice) {
        AtomicReference<Map<String, Object>> copy = new AtomicReference<>();
        restAssuredExecutor.execute(() -> copy.set(given().when()
                                                          .get(COPIES + "?Invoice=" + invoice)
                                                          .then()
                                                          .statusCode(200)
                                                          .body("", hasSize(1))
                                                          .body("[0].StoragePath", startsWith("/Attachments/InvoiceCopy/"))
                                                          .extract()
                                                          .jsonPath()
                                                          .getMap("[0]")),
                TIMEOUT_SECONDS);
        return copy.get();
    }

    /**
     * The id of a document's newest stored copy, once it has {@code count} of them - minted by its
     * process, so polled.
     */
    private int newestCopy(String copies, String master, int document, int count) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> {
            List<Map<String, Object>> stored = given().when()
                                                      .get(copies + "?" + master + "=" + document)
                                                      .then()
                                                      .statusCode(200)
                                                      .body("", hasSize(count))
                                                      .body("StoragePath", everyItem(startsWith("/Attachments/")))
                                                      .extract()
                                                      .jsonPath()
                                                      .getList("");
            stored.stream()
                  .filter(copy -> Integer.valueOf(count)
                                         .equals(copy.get("Version")))
                  .findFirst()
                  .ifPresentOrElse(copy -> id.set((Integer) copy.get("Id")), () -> fail("no copy of version " + count + ": " + stored));
        }, TIMEOUT_SECONDS);
        return id.get();
    }

    private byte[] download(String copies, int copy) {
        AtomicReference<byte[]> bytes = new AtomicReference<>();
        restAssuredExecutor.execute(() -> bytes.set(given().when()
                                                           .get(copies + "/" + copy + "/download")
                                                           .then()
                                                           .statusCode(200)
                                                           .extract()
                                                           .asByteArray()));
        return bytes.get();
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
        String path = PROJECT_PATH + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(INTENT_YAML.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, INTENT_YAML.getBytes(StandardCharsets.UTF_8));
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
