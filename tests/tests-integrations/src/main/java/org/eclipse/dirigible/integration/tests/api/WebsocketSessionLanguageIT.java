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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

/**
 * A websocket message is handled in the language of the user whose session sent it (#9692).
 *
 * <p>
 * A frame is not an HTTP request and carries no {@code Accept-Language}, so a handler answered
 * every user in the default language. The handshake is an HTTP request: the session records its
 * language there, and every frame of the session is handled in it. The handler here is hand-written
 * client Java next to a generated model: it answers with the model's check message - translated by
 * a bg overlay - and the name of a multilingual row.
 */
class WebsocketSessionLanguageIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "wslang";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String ENDPOINT = "session-language-it";
    private static final String REPLIES = "/user/queue/reply/" + ENDPOINT;
    private static final String SEND_TO = "/ws/stomp/" + ENDPOINT;
    /** A reply goes to every session of its user, so each session here has a user of its own. */
    private static final String PASSWORD = "ws-session-language-password";

    private static final String BG = "България | Сумата на бележката не може да е отрицателна";
    private static final String EN = "Bulgaria | A remark amount is never negative";

    private static final String INTENT = """
            name: wslang
            description: a websocket handler answers in the language of the session
            languages: [en, bg]

            entities:
              - name: Country
                kind: setting
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string,  required: true, length: 100 }

              - name: Remark
                checks:
                  - { kind: compare, field: amount, op: ge, value: 0, message: "A remark amount is never negative" }
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal, precision: 18, scale: 2 }

            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, name: Bulgaria }
              - name: countries-bg
                entity: Country
                language: bg
                rows:
                  - { id: 1, name: "България" }
            """;

    /**
     * A translator's overlay of the check's message, under the key the generated en-US catalog writes.
     */
    private static final String BG_OVERLAY = """
            {
              "wslang-model": {
                "checks": {
                  "Remark_compare_amount_ge": "Сумата на бележката не може да е отрицателна"
                }
              }
            }
            """;

    /** Answers with the multilingual row's name and the check's message, in the language it runs in. */
    private static final String HANDLER =
            """
                    package custom;

                    import org.eclipse.dirigible.sdk.db.CheckMessages;
                    import org.eclipse.dirigible.sdk.net.OnMessage;
                    import org.eclipse.dirigible.sdk.net.Websocket;

                    import gen.wslang.data.settings.CountryRepository;

                    @Websocket(name = "SessionLanguage", endpoint = "%s")
                    public class SessionLanguageSocket {

                        @OnMessage
                        public String onMessage(String message) {
                            return new CountryRepository().findById(1).Name + " | "
                                    + CheckMessages.message("wslang:wslang-model.checks.Remark_compare_amount_ge", "A remark amount is never negative");
                        }
                    }
                    """.formatted(
                    ENDPOINT);

    private static ThreadPoolTaskScheduler stompScheduler;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    @BeforeAll
    static void startScheduler() {
        stompScheduler = new ThreadPoolTaskScheduler();
        stompScheduler.setThreadNamePrefix("ws-session-language-it-");
        stompScheduler.initialize();
    }

    @AfterAll
    static void stopScheduler() {
        stompScheduler.shutdown();
    }

    @Test
    void each_session_is_answered_in_the_language_it_was_opened_in() throws Exception {
        deployProject();

        Session bg = open("ws-bg-reader", "bg");
        Session en = open("ws-en-reader", "en");
        Session none = open("ws-plain-reader", null);
        try {
            // interleaved: one handler thread serves frames of different sessions
            for (int round = 0; round < 3; round++) {
                assertEquals(BG, bg.ask(), "a session opened in bg is answered in bg");
                assertEquals(EN, en.ask(), "a session opened in en is answered in en");
                assertEquals(EN, none.ask(), "a session opened without a language reads the default");
            }
        } finally {
            bg.close();
            en.close();
            none.close();
        }
    }

    private void deployProject() {
        writeProjectFile("app.intent", INTENT);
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
        writeProjectFile("i18n/bg-BG/wslang.model.json", BG_OVERLAY);
        writeProjectFile("custom/SessionLanguageSocket.java", HANDLER);
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private Session open(String user, String language) throws Exception {
        securityUtil.createUserInDefaultTenant(user, PASSWORD);
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        handshakeHeaders.setBasicAuth(user, PASSWORD);
        if (language != null) {
            handshakeHeaders.set("Accept-Language", language);
        }
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setTaskScheduler(stompScheduler);
        StompSession session = client
                                     .connectAsync("ws://localhost:" + port + "/stomp", handshakeHeaders, new StompHeaders(),
                                             new StompSessionHandlerAdapter() {})
                                     .get(15, TimeUnit.SECONDS);
        BlockingQueue<String> replies = new LinkedBlockingQueue<>();
        session.subscribe(REPLIES, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                replies.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        });
        return new Session(session, replies);
    }

    /** One STOMP session and the replies the user's reply queue brings it. */
    private record Session(StompSession session, BlockingQueue<String> replies) {

        /** Sends a frame, until the handler is live, and answers the text of its reply. */
        String ask() throws InterruptedException {
            for (int attempt = 0; attempt < 30; attempt++) {
                session.send(SEND_TO, "{\"from\":\"it\",\"text\":\"hello\"}".getBytes(StandardCharsets.UTF_8));
                String reply = replies.poll(2, TimeUnit.SECONDS);
                // until the handler is wired, the frame is answered as not processed
                if (reply != null && textOf(reply).contains(" | ")) {
                    return textOf(reply);
                }
            }
            throw new AssertionError("no reply from the handler on [" + ENDPOINT + "]");
        }

        void close() {
            session.disconnect();
        }

        private static String textOf(String reply) {
            String marker = "\"text\":\"";
            int start = reply.indexOf(marker) + marker.length();
            return reply.substring(start, reply.indexOf('"', start));
        }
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
