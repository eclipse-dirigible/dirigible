/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * The life of a connection: allowed, redeemed, renewed, used and ended. The repositories are lists
 * the test holds, so every rule is read from the rows as the service leaves them.
 */
class McpConnectionsTest {

    private static final String TENANT = "acme";

    private static final String USER = "ada";

    private static final String CLIENT = "https://assistant.example.com/client.json";

    private static final String REDIRECT = "https://assistant.example.com/callback";

    private static final String RESOURCE = "https://acme.example.com/services/mcp/shop";

    private static final String VERIFIER = "v".repeat(64);

    private final List<McpConnection> storedConnections = new ArrayList<>();

    private final List<McpToken> storedTokens = new ArrayList<>();

    private Instant now = Instant.parse("2026-12-15T10:00:00Z");

    private final Clock clock = new Clock() {

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    };

    private McpConnections connections;

    @BeforeEach
    void setUp() {
        McpConnectionRepository connectionRepository = mock(McpConnectionRepository.class);
        McpTokenRepository tokenRepository = mock(McpTokenRepository.class);
        when(connectionRepository.save(any(McpConnection.class))).thenAnswer(invocation -> {
            McpConnection connection = invocation.getArgument(0);
            ReflectionTestUtils.setField(connection, "id", (long) storedConnections.size() + 1);
            storedConnections.add(connection);
            return connection;
        });
        when(connectionRepository.findForUpdateByCodeHash(anyString())).thenAnswer(invocation -> storedConnections.stream()
                                                                                                                  .filter(connection -> invocation.getArgument(
                                                                                                                          0)
                                                                                                                                                  .equals(ReflectionTestUtils.getField(
                                                                                                                                                          connection,
                                                                                                                                                          "codeHash")))
                                                                                                                  .findFirst());
        when(connectionRepository.findForUpdateById(anyLong())).thenAnswer(invocation -> byId(invocation.getArgument(0)));
        when(connectionRepository.findById(anyLong())).thenAnswer(invocation -> byId(invocation.getArgument(0)));
        when(tokenRepository.save(any(McpToken.class))).thenAnswer(invocation -> {
            storedTokens.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(tokenRepository.findByHash(anyString())).thenAnswer(invocation -> tokenByHash(invocation.getArgument(0)));
        when(tokenRepository.findForUpdateByHash(anyString())).thenAnswer(invocation -> tokenByHash(invocation.getArgument(0)));
        when(tokenRepository.findConnectionIdByHash(anyString())).thenAnswer(
                invocation -> tokenByHash(invocation.getArgument(0)).map(token -> token.getConnection()
                                                                                       .getId()));
        when(tokenRepository.deleteOf(any(McpConnection.class))).thenAnswer(invocation -> {
            storedTokens.removeIf(token -> token.getConnection() == invocation.getArgument(0));
            return 0;
        });
        // A mock manager runs every TransactionTemplate callback inline.
        connections = new McpConnections(connectionRepository, tokenRepository, mock(PlatformTransactionManager.class), clock);
    }

    @Test
    void anAllowedAssistantRedeemsItsCodeForTokensThatStandForThePerson() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        assertTrue(grant.accessToken()
                        .startsWith(OpaqueTokens.ACCESS));
        assertTrue(grant.refreshToken()
                        .startsWith(OpaqueTokens.REFRESH));
        assertEquals(3600, grant.expiresInSeconds());
        McpConnections.Access access = connections.verify(grant.accessToken())
                                                  .orElseThrow();
        assertEquals(TENANT, access.tenantId());
        assertEquals(USER, access.username());
        assertEquals(RESOURCE, access.resource());
        assertEquals(List.of("accountant", "reader"), access.roles());
    }

    @Test
    void onlyTheHashOfATokenIsKept() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        for (McpToken token : storedTokens) {
            String hash = (String) ReflectionTestUtils.getField(token, "hash");
            assertNotEquals(grant.accessToken(), hash);
            assertNotEquals(grant.refreshToken(), hash);
        }
        assertEquals(2, storedTokens.size());
    }

    @Test
    void aCodeIsRedeemedOnlyByItsAssistantAtItsAddressWithItsVerifier() {
        String code = allowed();

        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.redeem(code, TENANT, "https://evil.example.com/client.json", REDIRECT, VERIFIER, RESOURCE)));
        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.redeem(code, TENANT, CLIENT, "https://evil.example.com/callback", VERIFIER, RESOURCE)));
        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.redeem(code, TENANT, CLIENT, REDIRECT, "w".repeat(64), RESOURCE)));
        assertEquals(OAuthRefusal.INVALID_GRANT, refusalOf(() -> connections.redeem(code, TENANT, CLIENT, REDIRECT, null, RESOURCE)));
        assertEquals(OAuthRefusal.INVALID_GRANT, refusalOf(() -> connections.redeem(code, "other", CLIENT, REDIRECT, VERIFIER, RESOURCE)));
        assertTrue(storedTokens.isEmpty());
    }

    @Test
    void aCodeIsNotRedeemedForAnotherApplication() {
        String code = allowed();

        assertEquals(OAuthRefusal.INVALID_TARGET, refusalOf(
                () -> connections.redeem(code, TENANT, CLIENT, REDIRECT, VERIFIER, "https://acme.example.com/services/mcp/payroll")));
    }

    @Test
    void aCodeLivesForAMinute() {
        String code = allowed();
        now = now.plus(Duration.ofSeconds(61));

        assertEquals(OAuthRefusal.INVALID_GRANT, refusalOf(() -> connections.redeem(code, TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE)));
    }

    @Test
    void aCodePresentedTwiceEndsTheConnection() throws OAuthRefusal {
        String code = allowed();
        McpConnections.Grant grant = connections.redeem(code, TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        assertEquals(OAuthRefusal.INVALID_GRANT, refusalOf(() -> connections.redeem(code, TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE)));

        assertTrue(connections.verify(grant.accessToken())
                              .isEmpty());
        assertEquals(McpConnections.ENDED_BY_REPLAY, storedConnections.get(0)
                                                                      .getEndedBy());
    }

    @Test
    void anAccessTokenLivesForItsLifetimeAndARefreshTokenIsNoAccessToken() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        assertTrue(connections.verify(grant.refreshToken())
                              .isEmpty());
        assertTrue(connections.verify("mcpat_unknown")
                              .isEmpty());
        now = now.plus(Duration.ofMinutes(61));
        assertTrue(connections.verify(grant.accessToken())
                              .isEmpty());
    }

    @Test
    void aRenewalUsesTheRefreshTokenUpAndIssuesANewPair() throws OAuthRefusal {
        McpConnections.Grant first = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        McpConnections.Grant second = connections.renew(first.refreshToken(), TENANT, CLIENT, RESOURCE, access -> true);

        assertNotEquals(first.accessToken(), second.accessToken());
        assertNotEquals(first.refreshToken(), second.refreshToken());
        assertTrue(connections.verify(second.accessToken())
                              .isPresent());
    }

    @Test
    void aRefreshTokenPresentedTwiceEndsTheConnection() throws OAuthRefusal {
        McpConnections.Grant first = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);
        McpConnections.Grant second = connections.renew(first.refreshToken(), TENANT, CLIENT, null, access -> true);

        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.renew(first.refreshToken(), TENANT, CLIENT, null, access -> true)));

        assertTrue(connections.verify(second.accessToken())
                              .isEmpty());
        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.renew(second.refreshToken(), TENANT, CLIENT, null, access -> true)));
    }

    @Test
    void aRenewalIsRefusedToAnotherAssistantAndForAnotherApplication() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        assertEquals(OAuthRefusal.INVALID_GRANT, refusalOf(
                () -> connections.renew(grant.refreshToken(), TENANT, "https://evil.example.com/client.json", null, access -> true)));
        assertEquals(OAuthRefusal.INVALID_TARGET, refusalOf(() -> connections.renew(grant.refreshToken(), TENANT, CLIENT,
                "https://acme.example.com/services/mcp/payroll", access -> true)));
        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.renew(grant.refreshToken(), "other", CLIENT, null, access -> true)));
        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.renew(grant.accessToken(), TENANT, CLIENT, null, access -> true)));
        // none of the refusals used the token up
        assertTrue(connections.verify(grant.accessToken())
                              .isPresent());
    }

    @Test
    void aRenewalForAPersonWhoHasToSignInAgainEndsTheConnection() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.renew(grant.refreshToken(), TENANT, CLIENT, null, access -> false)));

        assertEquals(McpConnections.ENDED_BY_SIGN_IN_EXPIRY, storedConnections.get(0)
                                                                              .getEndedBy());
        assertTrue(connections.verify(grant.accessToken())
                              .isEmpty());
    }

    @Test
    void endingAConnectionAppliesToTheNextCall() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);
        long id = storedConnections.get(0)
                                   .getId();

        assertFalse(connections.end(id, TENANT, "somebody-else"));
        assertFalse(connections.end(id, "other", USER));
        assertTrue(connections.verify(grant.accessToken())
                              .isPresent());

        assertTrue(connections.end(id, TENANT, USER));

        assertTrue(connections.verify(grant.accessToken())
                              .isEmpty());
        assertEquals(OAuthRefusal.INVALID_GRANT,
                refusalOf(() -> connections.renew(grant.refreshToken(), TENANT, CLIENT, null, access -> true)));
        assertEquals(USER, storedConnections.get(0)
                                            .getEndedBy());
        assertFalse(connections.end(id, TENANT, USER));
    }

    @Test
    void theAssistantEndsItsOwnConnectionByEitherToken() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), TENANT, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        connections.revoke(grant.refreshToken(), TENANT, "https://evil.example.com/client.json");
        connections.revoke("mcprt_unknown", TENANT, CLIENT);
        assertTrue(connections.verify(grant.accessToken())
                              .isPresent());

        connections.revoke(grant.refreshToken(), TENANT, CLIENT);

        assertTrue(connections.verify(grant.accessToken())
                              .isEmpty());
        assertEquals(McpConnections.ENDED_BY_ASSISTANT, storedConnections.get(0)
                                                                         .getEndedBy());
    }

    @Test
    void whereOneAddressServesEveryTenantTheTokenNamesItsTenant() throws OAuthRefusal {
        McpConnections.Grant grant = connections.redeem(allowed(), null, CLIENT, REDIRECT, VERIFIER, RESOURCE);

        assertEquals(TENANT, connections.verify(grant.accessToken())
                                        .orElseThrow()
                                        .tenantId());
        assertTrue(connections.renew(grant.refreshToken(), null, CLIENT, null, access -> true)
                              .accessToken()
                              .startsWith(OpaqueTokens.ACCESS));
    }

    private String allowed() {
        AuthorizationRequest request = new AuthorizationRequest(CLIENT, "Assistant", REDIRECT, "state", OpaqueTokens.challengeOf(VERIFIER),
                RESOURCE, "shop", "https://acme.example.com", TENANT, USER, now);
        return connections.allow(request, List.of("reader", "accountant"));
    }

    private Optional<McpConnection> byId(Long id) {
        return storedConnections.stream()
                                .filter(connection -> connection.getId()
                                                                .equals(id))
                                .findFirst();
    }

    private Optional<McpToken> tokenByHash(String hash) {
        return storedTokens.stream()
                           .filter(token -> hash.equals(ReflectionTestUtils.getField(token, "hash")))
                           .findFirst();
    }

    private interface Redemption {

        void run() throws OAuthRefusal;
    }

    private static String refusalOf(Redemption redemption) {
        return assertThrows(OAuthRefusal.class, redemption::run).error();
    }
}
