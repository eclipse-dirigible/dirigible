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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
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
 * A websocket message is handled in the tenant its session was opened in.
 *
 * <p>
 * A frame is handled on a pooled thread of the messaging channel, outside any HTTP request, so
 * nothing bound a tenant to it and a handler's data source was the default tenant's whatever host
 * the session was opened on. The handshake is an HTTP request with a resolved tenant: the session
 * records it there, and every frame of the session is handled in it. The handler here reads a table
 * that both tenants have, with a different row in each.
 */
class WebsocketSessionTenantIT extends IntegrationTest {

    private static final String PROJECT = "websocket-session-tenant-it";
    private static final String ENDPOINT = "session-tenant-it";
    private static final String REPLIES = "/user/queue/reply/" + ENDPOINT;
    private static final String SEND_TO = "/ws/stomp/" + ENDPOINT;

    private static final String TABLE_NAME = "WS_SESSION_TENANT_NOTE";
    private static final String ANSWERED = "notes=";
    private static final String DEFAULT_TENANT_NOTE = "note-of-the-default-tenant";
    private static final String SECOND_TENANT_NOTE = "note-of-the-second-tenant";

    private static final String TABLE_SOURCE = """
            {
                "name": "WS_SESSION_TENANT_NOTE",
                "type": "TABLE",
                "columns": [
                    {
                        "type": "INTEGER",
                        "primaryKey": true,
                        "nullable": false,
                        "name": "NOTE_ID"
                    },
                    {
                        "type": "VARCHAR",
                        "length": 60,
                        "nullable": false,
                        "name": "NOTE_TEXT"
                    }
                ]
            }
            """;

    /** Answers with the rows of the table in the data source of the thread it runs on. */
    private static final String HANDLER = """
            package wstenant;

            import org.eclipse.dirigible.sdk.db.Database;
            import org.eclipse.dirigible.sdk.net.OnMessage;
            import org.eclipse.dirigible.sdk.net.Websocket;

            @Websocket(name = "SessionTenant", endpoint = "%s")
            public class SessionTenantSocket {

                @OnMessage
                public String onMessage(String message) throws Throwable {
                    return "%s" + Database.query("SELECT \\"NOTE_TEXT\\" FROM \\"%s\\"");
                }
            }
            """.formatted(ENDPOINT, ANSWERED, TABLE_NAME);

    private static ThreadPoolTaskScheduler stompScheduler;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @Autowired
    private TenantContext tenantContext;

    @BeforeAll
    static void startScheduler() {
        stompScheduler = new ThreadPoolTaskScheduler();
        stompScheduler.setThreadNamePrefix("ws-session-tenant-it-");
        stompScheduler.initialize();
    }

    @AfterAll
    static void stopScheduler() {
        stompScheduler.shutdown();
    }

    @Test
    void each_session_reads_the_data_of_the_tenant_it_was_opened_in() throws Exception {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        DirigibleTestTenant secondTenant = new DirigibleTestTenant(PROJECT);
        createTenants(secondTenant);
        waitForTenantProvisioning(secondTenant);

        publishFixture();
        insertNote(DEFAULT_TENANT_NOTE);
        tenantContext.execute(secondTenant.getId(), () -> {
            insertNote(SECOND_TENANT_NOTE);
            return null;
        });

        Session ofDefault = open(defaultTenant);
        Session ofSecond = null;
        try {
            ofSecond = open(secondTenant);
            // interleaved: one pool of handler threads serves the frames of both sessions
            for (int round = 0; round < 3; round++) {
                String defaultAnswer = ofDefault.ask();
                assertTrue(defaultAnswer.contains(DEFAULT_TENANT_NOTE), "the default tenant's session reads its own row: " + defaultAnswer);
                assertFalse(defaultAnswer.contains(SECOND_TENANT_NOTE),
                        "the default tenant's session reads no other tenant's row: " + defaultAnswer);

                String secondAnswer = ofSecond.ask();
                assertTrue(secondAnswer.contains(SECOND_TENANT_NOTE), "a tenant's session reads that tenant's row: " + secondAnswer);
                assertFalse(secondAnswer.contains(DEFAULT_TENANT_NOTE), "a tenant's session reads no other tenant's row: " + secondAnswer);
            }
        } finally {
            ofDefault.close();
            if (ofSecond != null) {
                ofSecond.close();
            }
        }
    }

    private void publishFixture() {
        String root = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;
        repository.createResource(root + "/tables/note.table", TABLE_SOURCE.getBytes(StandardCharsets.UTF_8), false, "text/plain", true);
        repository.createResource(root + "/wstenant/SessionTenantSocket.java", HANDLER.getBytes(StandardCharsets.UTF_8), false,
                "text/x-java", true);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    /** Writes the row into the data source of the calling thread's tenant. */
    private void insertNote(String text) throws SQLException {
        try (Connection connection = dataSourcesManager.getDefaultDataSource()
                                                       .getConnection();
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO \"" + TABLE_NAME + "\" (\"NOTE_ID\", \"NOTE_TEXT\") VALUES (1, '" + text + "')");
        }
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

        /** Sends a frame, until the handler is live, and answers its reply. */
        String ask() throws InterruptedException {
            for (int attempt = 0; attempt < 30; attempt++) {
                session.send(SEND_TO, "{\"from\":\"it\",\"text\":\"hello\"}".getBytes(StandardCharsets.UTF_8));
                String reply = replies.poll(2, TimeUnit.SECONDS);
                // until the handler is wired, the frame is answered as not processed
                if (reply != null && reply.contains(ANSWERED)) {
                    return reply;
                }
            }
            throw new AssertionError("no reply from the handler on [" + ENDPOINT + "]");
        }

        void close() {
            session.disconnect();
        }
    }
}
