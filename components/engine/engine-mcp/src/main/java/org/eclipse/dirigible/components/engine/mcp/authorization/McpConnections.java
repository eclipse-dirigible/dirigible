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

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The connections of assistants and their tokens: a person allows one, the assistant redeems its
 * code, renews its tokens, calls with them, and somebody ends it.
 *
 * <p>
 * Every decision is taken from the rows, in one transaction with the write that follows from it. A
 * refusal that has to leave a trace - a code or a refresh token presented twice ends the
 * connection, since one of the two presenters is not the assistant the person allowed - is
 * therefore returned from the transaction and raised after it, never thrown through it.
 */
@Component
class McpConnections {

    private static final Logger LOGGER = LoggerFactory.getLogger(McpConnections.class);

    /** How often at most the last use of a connection is written. */
    private static final Duration USE_RESOLUTION = Duration.ofMinutes(1);

    /** How long an ended connection is kept: what ended it and when is in its row. */
    private static final Duration ENDED_KEPT = Duration.ofDays(30);

    /** Who ended a connection whose code or refresh token was presented twice. */
    static final String ENDED_BY_REPLAY = "replayed-credential";

    /** Who ended a connection whose person has to sign in again. */
    static final String ENDED_BY_SIGN_IN_EXPIRY = "sign-in-expired";

    /** Who ended a connection the assistant itself gave up. */
    static final String ENDED_BY_ASSISTANT = "assistant";

    private static final int PKCE_VERIFIER_MIN = 43;

    private static final int PKCE_VERIFIER_MAX = 128;

    private final McpConnectionRepository connections;

    private final McpTokenRepository tokens;

    private final TransactionTemplate writes;

    private final TransactionTemplate reads;

    private final Clock clock;

    private final List<McpConnectionEndParticipant> endParticipants;

    @Autowired
    McpConnections(McpConnectionRepository connections, McpTokenRepository tokens,
            @Qualifier("transactionManager") PlatformTransactionManager transactionManager,
            List<McpConnectionEndParticipant> endParticipants) {
        this(connections, tokens, transactionManager, Clock.systemUTC(), endParticipants);
    }

    McpConnections(McpConnectionRepository connections, McpTokenRepository tokens, PlatformTransactionManager transactionManager,
            Clock clock) {
        this(connections, tokens, transactionManager, clock, List.of());
    }

    McpConnections(McpConnectionRepository connections, McpTokenRepository tokens, PlatformTransactionManager transactionManager,
            Clock clock, List<McpConnectionEndParticipant> endParticipants) {
        this.connections = connections;
        this.tokens = tokens;
        this.writes = new TransactionTemplate(transactionManager);
        this.writes.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.clock = clock;
        this.endParticipants = List.copyOf(endParticipants);
    }

    /** The tokens handed to an assistant. */
    record Grant(String accessToken, long expiresInSeconds, String refreshToken) {
    }

    /** What an access token stands for at the moment of a call. */
    record Access(long connectionId, String tenantId, String username, String resource, List<String> roles, Instant rolesObservedAt,
            Instant lastUsedAt, String clientId, String clientName) {
    }

    /** A connection, as its person is shown it. */
    record Summary(long id, String clientId, String clientName, String resource, Instant createdAt, Instant lastUsedAt, String username) {
    }

    private record Outcome(Grant grant, OAuthRefusal refusal) {

        static Outcome refused(String error, String description) {
            return new Outcome(null, new OAuthRefusal(error, description));
        }

        Grant orThrow() throws OAuthRefusal {
            if (refusal != null) {
                throw refusal;
            }
            return grant;
        }
    }

    /**
     * Opens the connection a person has just allowed.
     *
     * @param request what the assistant asked for and who allowed it
     * @param roles the roles the person holds at this moment
     * @return the authorization code for the assistant
     */
    String allow(AuthorizationRequest request, Collection<String> roles) {
        String code = OpaqueTokens.generate(OpaqueTokens.CODE);
        Instant now = clock.instant();
        writes.executeWithoutResult(status -> {
            connections.deleteAbandoned(request.tenantId(), request.username(), now);
            // the one place connections nobody can use any more are removed: a consent is a rare event
            connections.deleteDead(now, now.minus(ENDED_KEPT));
            connections.save(new McpConnection(request, OpaqueTokens.hash(code), roles, now));
        });
        return code;
    }

    /**
     * Redeems an authorization code for the first tokens of its connection.
     *
     * @param code the code
     * @param tenantId the tenant the request arrived in; {@code null} where one address serves every
     *        tenant
     * @param clientId the assistant that presents it
     * @param redirectUri the address the code was sent to
     * @param codeVerifier the PKCE code verifier
     * @param resource the MCP endpoint the tokens are for, in its one spelling; {@code null} for the
     *        one the code was issued for
     * @return the tokens
     * @throws OAuthRefusal when the code is not redeemed
     */
    Grant redeem(String code, String tenantId, String clientId, String redirectUri, String codeVerifier, String resource)
            throws OAuthRefusal {
        Instant now = clock.instant();
        return writes.execute(status -> {
            Optional<McpConnection> found = connections.findForUpdateByCodeHash(OpaqueTokens.hash(code))
                                                       .filter(connection -> isOf(connection, tenantId));
            if (found.isEmpty()) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The authorization code is not known");
            }
            McpConnection connection = found.get();
            if (connection.getCodeUsedAt() != null) {
                end(connection, ENDED_BY_REPLAY, now);
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The authorization code was used before");
            }
            if (connection.isEnded() || !connection.getCodeExpiresAt()
                                                   .isAfter(now)) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The authorization code has expired");
            }
            if (!connection.getClientId()
                           .equals(clientId)
                    || !connection.getRedirectUri()
                                  .equals(redirectUri)) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The authorization code was issued to another client or redirect URI");
            }
            if (codeVerifier == null || codeVerifier.length() < PKCE_VERIFIER_MIN || codeVerifier.length() > PKCE_VERIFIER_MAX
                    || !OpaqueTokens.same(OpaqueTokens.challengeOf(codeVerifier), connection.getCodeChallenge())) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The code verifier does not match the code challenge");
            }
            if (resource != null && !connection.getResource()
                                               .equals(resource)) {
                return Outcome.refused(OAuthRefusal.INVALID_TARGET, "The authorization code was issued for another resource");
            }
            connection.codeUsed(now);
            return new Outcome(issue(connection, now), null);
        })
                     .orThrow();
    }

    /**
     * Renews the tokens of a connection: the refresh token is used up and a new pair is issued.
     *
     * @param refreshToken the refresh token
     * @param tenantId the tenant the request arrived in; {@code null} where one address serves every
     *        tenant
     * @param clientId the assistant that presents it
     * @param resource the MCP endpoint the tokens are for, in its one spelling; {@code null} for the
     *        connection's own
     * @param signedIn whether the roles of the connection's person are still known; a connection that
     *        fails it ends
     * @return the new tokens
     * @throws OAuthRefusal when the tokens are not renewed
     */
    Grant renew(String refreshToken, String tenantId, String clientId, String resource, Predicate<Access> signedIn) throws OAuthRefusal {
        Instant now = clock.instant();
        return writes.execute(status -> {
            Optional<McpToken> found = lockedWithItsConnection(OpaqueTokens.hash(refreshToken)).filter(
                    token -> McpToken.Kind.REFRESH == token.getKind() && isOf(token.getConnection(), tenantId));
            if (found.isEmpty()) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The refresh token is not known");
            }
            McpToken token = found.get();
            McpConnection connection = token.getConnection();
            if (connection.isEnded()) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The connection has ended");
            }
            if (token.getUsedAt() != null) {
                end(connection, ENDED_BY_REPLAY, now);
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The refresh token was used before");
            }
            if (token.isExpired(now)) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The refresh token has expired");
            }
            if (!connection.getClientId()
                           .equals(clientId)) {
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The refresh token was issued to another client");
            }
            if (resource != null && !connection.getResource()
                                               .equals(resource)) {
                return Outcome.refused(OAuthRefusal.INVALID_TARGET, "The refresh token was issued for another resource");
            }
            if (!signedIn.test(accessOf(connection))) {
                end(connection, ENDED_BY_SIGN_IN_EXPIRY, now);
                return Outcome.refused(OAuthRefusal.INVALID_GRANT, "The person has to sign in again");
            }
            token.used(now);
            return new Outcome(issue(connection, now), null);
        })
                     .orThrow();
    }

    /**
     * What an access token stands for.
     *
     * @param accessToken the token
     * @return its connection, empty for a token that is unknown, expired, no access token, or of an
     *         ended connection
     */
    Optional<Access> verify(String accessToken) {
        Instant now = clock.instant();
        return reads.execute(status -> tokens.findByHash(OpaqueTokens.hash(accessToken))
                                             .filter(token -> McpToken.Kind.ACCESS == token.getKind() && !token.isExpired(now))
                                             .map(McpToken::getConnection)
                                             .filter(connection -> !connection.isEnded())
                                             .map(McpConnections::accessOf));
    }

    /**
     * Notes that a connection was just used, at most once a minute.
     *
     * @param access what the call's token stands for
     */
    void used(Access access) {
        Instant now = clock.instant();
        if (access.lastUsedAt() != null && access.lastUsedAt()
                                                 .plus(USE_RESOLUTION)
                                                 .isAfter(now)) {
            return;
        }
        writes.executeWithoutResult(status -> connections.touch(access.connectionId(), now));
    }

    /**
     * Records the roles a person was just seen with.
     *
     * @param tenantId the tenant
     * @param username the person
     * @param roles the roles
     */
    void observe(String tenantId, String username, Collection<String> roles) {
        String joined = McpConnection.joined(roles);
        if (joined.length() > McpConnection.ROLES_LENGTH) {
            LOGGER.warn("The roles of a person are longer than a connection keeps; the person's connections will ask for a new sign-in.");
            return;
        }
        Instant now = clock.instant();
        writes.executeWithoutResult(status -> connections.observe(tenantId, username, joined, now));
    }

    /**
     * The connections a person has in a tenant.
     *
     * @param tenantId the tenant
     * @param username the person
     * @return the connections an assistant holds tokens of, the newest first
     */
    List<Summary> of(String tenantId, String username) {
        Instant now = clock.instant();
        return reads.execute(status -> connections.findLive(tenantId, username, now)
                                                  .stream()
                                                  .map(McpConnections::summaryOf)
                                                  .toList());
    }

    /**
     * The connections of everybody in a tenant, for its administrators.
     *
     * @param tenantId the tenant
     * @return the connections an assistant holds tokens of, the newest first
     */
    List<Summary> ofTenant(String tenantId) {
        Instant now = clock.instant();
        return reads.execute(status -> connections.findLiveOfTenant(tenantId, now)
                                                  .stream()
                                                  .map(McpConnections::summaryOf)
                                                  .toList());
    }

    /**
     * Ends a connection of anybody in a tenant, at the request of one of its administrators.
     *
     * @param id the connection
     * @param tenantId the tenant the administrator works in
     * @param by the administrator
     * @return {@code false} when the tenant has no such connection
     */
    boolean endInTenant(long id, String tenantId, String by) {
        Instant now = clock.instant();
        return Boolean.TRUE.equals(writes.execute(status -> {
            Optional<McpConnection> found = connections.findForUpdateById(id)
                                                       .filter(connection -> !connection.isEnded() && connection.getTenantId()
                                                                                                                .equals(tenantId));
            found.ifPresent(connection -> end(connection, by, "an administrator", now));
            return found.isPresent();
        }));
    }

    /**
     * Ends every connection of a tenant: assistant access of the tenant was turned off.
     *
     * @param tenantId the tenant
     * @param by who turned it off
     * @return how many connections ended
     */
    int endAllInTenant(String tenantId, String by) {
        Instant now = clock.instant();
        Integer ended = writes.execute(status -> {
            int count = 0;
            for (Long id : connections.findOpenIdsOfTenant(tenantId)) {
                Optional<McpConnection> found = connections.findForUpdateById(id)
                                                           .filter(connection -> !connection.isEnded());
                if (found.isPresent()) {
                    end(found.get(), by, "assistant access turned off", now);
                    count++;
                }
            }
            return count;
        });
        return ended == null ? 0 : ended;
    }

    private static Summary summaryOf(McpConnection connection) {
        return new Summary(connection.getId(), connection.getClientId(), connection.getClientName(), connection.getResource(),
                connection.getCreatedAt(), connection.getLastUsedAt(), connection.getUsername());
    }

    /**
     * Ends a connection of a person: from the next call on, none of its tokens is accepted.
     *
     * @param id the connection
     * @param tenantId the tenant the person works in
     * @param username the person
     * @return {@code false} when the person has no such connection in the tenant
     */
    boolean end(long id, String tenantId, String username) {
        Instant now = clock.instant();
        return Boolean.TRUE.equals(writes.execute(status -> {
            Optional<McpConnection> found = connections.findForUpdateById(id)
                                                       .filter(connection -> !connection.isEnded() && connection.getTenantId()
                                                                                                                .equals(tenantId)
                                                               && connection.getUsername()
                                                                            .equals(username));
            found.ifPresent(connection -> end(connection, username, now));
            return found.isPresent();
        }));
    }

    /**
     * Ends the connection a token belongs to, at the request of the assistant that holds it (RFC 7009).
     * A token nobody knows ends nothing, and the assistant is not told the difference.
     *
     * @param token an access or a refresh token
     * @param tenantId the tenant the request arrived in; {@code null} where one address serves every
     *        tenant
     * @param clientId the assistant that presents it
     */
    void revoke(String token, String tenantId, String clientId) {
        Instant now = clock.instant();
        writes.executeWithoutResult(status -> lockedWithItsConnection(OpaqueTokens.hash(token)).map(McpToken::getConnection)
                                                                                               .filter(connection -> !connection.isEnded()
                                                                                                       && isOf(connection, tenantId)
                                                                                                       && connection.getClientId()
                                                                                                                    .equals(clientId))
                                                                                               .ifPresent(connection -> end(connection,
                                                                                                       ENDED_BY_ASSISTANT, now)));
    }

    /**
     * Deletes the connections of a tenant.
     *
     * @param tenantId the tenant
     * @return how many were deleted
     */
    int deleteOfTenant(String tenantId) {
        Integer deleted = writes.execute(status -> connections.deleteOfTenant(tenantId));
        return deleted == null ? 0 : deleted;
    }

    private static boolean isOf(McpConnection connection, String tenantId) {
        return tenantId == null || connection.getTenantId()
                                             .equals(tenantId);
    }

    /**
     * A token for a decision about its connection: the connection is locked first, as everything that
     * ends one does, so the decision is taken on the connection as it is and waits for an end in
     * progress instead of crossing it.
     */
    private Optional<McpToken> lockedWithItsConnection(String hash) {
        return tokens.findConnectionIdByHash(hash)
                     .flatMap(connections::findForUpdateById)
                     .flatMap(connection -> tokens.findForUpdateByHash(hash));
    }

    private void end(McpConnection connection, String by, Instant now) {
        end(connection, by, loggedAs(by), now);
    }

    /**
     * Ends a connection. The row keeps who ended it; the log line says only in what role, a name being
     * whatever its owner typed at the identity provider.
     */
    private void end(McpConnection connection, String by, String logged, Instant now) {
        connection.end(by, now);
        tokens.deleteOf(connection);
        LOGGER.info("The connection [{}] of an assistant has ended: {}.", connection.getId(), logged);
        endParticipants.forEach(participant -> participant.connectionEnded(connection.getId()));
    }

    /**
     * What a log line says ended a connection. The row keeps the name of a person who ended their own;
     * the log does not repeat it, a name being whatever its owner typed at the identity provider.
     */
    private static String loggedAs(String by) {
        return switch (by) {
            case ENDED_BY_REPLAY -> ENDED_BY_REPLAY;
            case ENDED_BY_SIGN_IN_EXPIRY -> ENDED_BY_SIGN_IN_EXPIRY;
            case ENDED_BY_ASSISTANT -> ENDED_BY_ASSISTANT;
            default -> "its person";
        };
    }

    private Grant issue(McpConnection connection, Instant now) {
        tokens.deleteExpiredOf(connection, now);
        Duration accessLifetime = McpOAuth.accessTokenLifetime();
        String accessToken = OpaqueTokens.generate(OpaqueTokens.ACCESS);
        String refreshToken = OpaqueTokens.generate(OpaqueTokens.REFRESH);
        tokens.save(new McpToken(connection, McpToken.Kind.ACCESS, OpaqueTokens.hash(accessToken), now.plus(accessLifetime)));
        tokens.save(new McpToken(connection, McpToken.Kind.REFRESH, OpaqueTokens.hash(refreshToken),
                now.plus(McpOAuth.refreshTokenLifetime())));
        return new Grant(accessToken, accessLifetime.toSeconds(), refreshToken);
    }

    private static Access accessOf(McpConnection connection) {
        return new Access(connection.getId(), connection.getTenantId(), connection.getUsername(), connection.getResource(),
                connection.getRoles(), connection.getRolesObservedAt(), connection.getLastUsedAt(), connection.getClientId(),
                connection.getClientName());
    }
}
