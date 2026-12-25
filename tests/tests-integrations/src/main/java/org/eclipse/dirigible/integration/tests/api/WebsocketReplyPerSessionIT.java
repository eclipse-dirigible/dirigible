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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.apache.commons.lang3.RandomStringUtils;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterAll;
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
 * A websocket handler's reply reaches the session that sent the message, and no other.
 *
 * <p>
 * The broker addresses a user's reply queue by the user's name, and a name is unique per tenant
 * only: the same name may be a user of two tenants, and one user may hold several sessions. A reply
 * is the answer to one session's message - computed in that session's tenant - so it is delivered
 * to that session alone. Here two tenants have a user of the same name, each opens a session on the
 * same endpoint and asks its own question.
 */
class WebsocketReplyPerSessionIT extends IntegrationTest {

    private static final String PROJECT = "websocket-reply-per-session-it";
    private static final String ENDPOINT = "reply-per-session-it";
    private static final String REPLIES = "/user/queue/reply/" + ENDPOINT;
    private static final String SEND_TO = "/ws/stomp/" + ENDPOINT;

    private static final String ANSWERED = "answer-to:";
    private static final String WARM_UP = "warm-up";
    private static final String DEFAULT_TENANT_QUESTION = "question-of-the-default-tenant";
    private static final String SECOND_TENANT_QUESTION = "question-of-the-second-tenant";
    /** A question the handler takes its time over, so that the asker can leave before the answer. */
    private static final String SLOW_QUESTION = "slow-question-of-the-default-tenant";
    private static final long SLOW_ANSWER_MILLIS = 2000;

    /** Answers with the text it was sent, a slow question late. */
    private static final String HANDLER = """
            package wsreply;

            import org.eclipse.dirigible.sdk.net.OnMessage;
            import org.eclipse.dirigible.sdk.net.Websocket;

            @Websocket(name = "ReplyPerSession", endpoint = "%s")
            public class ReplyPerSessionSocket {

                @OnMessage
                public String onMessage(String message) throws InterruptedException {
                    if (message.startsWith("slow-")) {
                        Thread.sleep(%d);
                    }
                    return "%s" + message;
                }
            }
            """.formatted(ENDPOINT, SLOW_ANSWER_MILLIS, ANSWERED);

    private static ThreadPoolTaskScheduler stompScheduler;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @BeforeAll
    static void startScheduler() {
        stompScheduler = new ThreadPoolTaskScheduler();
        stompScheduler.setThreadNamePrefix("ws-reply-per-session-it-");
        stompScheduler.initialize();
    }

    @AfterAll
    static void stopScheduler() {
        stompScheduler.shutdown();
    }

    @Test
    void a_reply_reaches_only_the_session_that_asked() throws Exception {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        DirigibleTestTenant secondTenant = tenantWithTheUserNameOf(defaultTenant);
        createTenants(secondTenant);
        waitForTenantProvisioning(secondTenant);
        publishFixture();

        Session ofDefault = open(defaultTenant);
        Session ofSecond = null;
        try {
            ofSecond = open(secondTenant);
            ofDefault.awaitHandler();
            ofSecond.awaitHandler();

            ofDefault.send(DEFAULT_TENANT_QUESTION);
            ofSecond.send(SECOND_TENANT_QUESTION);

            List<String> toDefault = ofDefault.repliesUntilQuiet();
            List<String> toSecond = ofSecond.repliesUntilQuiet();

            assertEquals(1, answersTo(DEFAULT_TENANT_QUESTION, toDefault), "the session that asked is answered once: " + toDefault);
            assertEquals(1, answersTo(SECOND_TENANT_QUESTION, toSecond), "the session that asked is answered once: " + toSecond);
            assertEquals(0, answersTo(SECOND_TENANT_QUESTION, toDefault), "a session receives no other session's reply: " + toDefault);
            assertEquals(0, answersTo(DEFAULT_TENANT_QUESTION, toSecond), "a session receives no other session's reply: " + toSecond);
        } finally {
            ofDefault.close();
            if (ofSecond != null) {
                ofSecond.close();
            }
        }
    }

    @Test
    void a_second_session_of_the_same_user_receives_no_reply_to_the_first() throws Exception {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        publishFixture();

        Session asking = open(defaultTenant);
        Session listening = null;
        try {
            listening = open(defaultTenant);
            asking.awaitHandler();
            listening.awaitHandler();

            asking.send(DEFAULT_TENANT_QUESTION);

            assertEquals(1, answersTo(DEFAULT_TENANT_QUESTION, asking.repliesUntilQuiet()), "the session that asked is answered once");
            List<String> toListening = listening.repliesUntilQuiet();
            assertFalse(toListening.stream()
                                   .anyMatch(reply -> reply.contains(DEFAULT_TENANT_QUESTION)),
                    "the user's other session receives no reply to a message it did not send: " + toListening);
        } finally {
            asking.close();
            if (listening != null) {
                listening.close();
            }
        }
    }

    /**
     * The asking session ends while its handler still works. The answer has nobody to go to: it is not
     * handed to another session that happens to carry the same user name.
     */
    @Test
    void the_reply_to_a_session_that_has_ended_reaches_no_other_session_of_the_name() throws Exception {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        DirigibleTestTenant secondTenant = tenantWithTheUserNameOf(defaultTenant);
        createTenants(secondTenant);
        waitForTenantProvisioning(secondTenant);
        publishFixture();

        Session asking = open(defaultTenant);
        Session ofSecond = null;
        try {
            ofSecond = open(secondTenant);
            asking.awaitHandler();
            ofSecond.awaitHandler();

            asking.send(SLOW_QUESTION);
            // long enough for the frame to reach its handler, shorter than the handler takes
            Thread.sleep(SLOW_ANSWER_MILLIS / 4);
            asking.close();

            List<String> toSecond = ofSecond.repliesUntilQuiet();
            assertEquals(0, answersTo(SLOW_QUESTION, toSecond), "a session receives no reply to a session that has ended: " + toSecond);
        } finally {
            if (ofSecond != null) {
                ofSecond.close();
            }
        }
    }

    /** A second tenant whose user has the name of the given tenant's user. */
    private static DirigibleTestTenant tenantWithTheUserNameOf(DirigibleTestTenant tenant) {
        return new DirigibleTestTenant(false, PROJECT, UUID.randomUUID()
                                                           .toString(),
                RandomStringUtils.randomAlphabetic(10)
                                 .toLowerCase(),
                tenant.getUsername(), UUID.randomUUID()
                                          .toString());
    }

    private static long answersTo(String question, List<String> replies) {
        return replies.stream()
                      .filter(reply -> reply.contains(ANSWERED + question))
                      .count();
    }

    private void publishFixture() {
        String root = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;
        repository.createResource(root + "/wsreply/ReplyPerSessionSocket.java", HANDLER.getBytes(StandardCharsets.UTF_8), false,
                "text/x-java", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    private Session open(DirigibleTestTenant tenant) throws Exception {
        WebSocketHttpHeaders handshakeHeaders = new WebSocketHttpHeaders();
        handshakeHeaders.setBasicAuth(tenant.getUsername(), tenant.getPassword());
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setTaskScheduler(stompScheduler);
        StompSession session = client
                                     .connectAsync("ws://" + tenant.getHost() + ":" + port + "/stomp", handshakeHeaders, new StompHeaders(),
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

        private static final long QUIET_SECONDS = 3;

        void send(String text) {
            session.send(SEND_TO, ("{\"from\":\"it\",\"text\":\"" + text + "\"}").getBytes(StandardCharsets.UTF_8));
        }

        /**
         * Sends frames until the handler answers one, i.e. until it is live and this session is subscribed.
         */
        void awaitHandler() throws InterruptedException {
            for (int attempt = 0; attempt < 30; attempt++) {
                send(WARM_UP);
                String reply = replies.poll(2, TimeUnit.SECONDS);
                // until the handler is wired, the frame is answered as not processed
                if (reply != null && reply.contains(ANSWERED)) {
                    return;
                }
            }
            throw new AssertionError("no reply from the handler on [" + ENDPOINT + "]");
        }

        /** Everything the session receives until nothing more arrives for a while. */
        List<String> repliesUntilQuiet() throws InterruptedException {
            List<String> received = new ArrayList<>();
            String reply;
            while ((reply = replies.poll(QUIET_SECONDS, TimeUnit.SECONDS)) != null) {
                received.add(reply);
            }
            return received;
        }

        void close() {
            session.disconnect();
        }
    }
}
