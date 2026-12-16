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

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * One connection of an assistant: a person allowed one assistant to use one application's MCP
 * endpoint on their behalf, in one tenant. Everything a token of the connection stands for is read
 * from this row on every call - the application, the tenant, the person - so ending the connection
 * ends every token of it at once. An ended connection keeps its row.
 *
 * <p>
 * The row is written when the person allows the connection, together with the authorization code
 * the assistant redeems for its first tokens. A code that is never redeemed leaves a connection
 * that never had a token.
 */
@Entity
@Table(name = "DIRIGIBLE_MCP_CONNECTIONS",
        uniqueConstraints = {@UniqueConstraint(name = "UK_DIRIGIBLE_MCP_CONNECTIONS_CODE_HASH", columnNames = {"MCPCONN_CODE_HASH"})},
        indexes = {@Index(name = "IX_DIRIGIBLE_MCP_CONNECTIONS_TENANT_USERNAME", columnList = "MCPCONN_TENANT_ID, MCPCONN_USERNAME")})
public class McpConnection {

    /** Roles are kept one per line: a role name may carry a comma, never a line break. */
    private static final String ROLE_SEPARATOR = "\n";

    /** The most characters the roles column holds. */
    static final int ROLES_LENGTH = 4000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "MCPCONN_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    @Column(name = "MCPCONN_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "MCPCONN_USERNAME", columnDefinition = "VARCHAR", nullable = false, length = 320)
    private String username;

    @Column(name = "MCPCONN_CLIENT_ID", columnDefinition = "VARCHAR", nullable = false, length = 2000)
    private String clientId;

    @Column(name = "MCPCONN_CLIENT_NAME", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String clientName;

    @Column(name = "MCPCONN_RESOURCE", columnDefinition = "VARCHAR", nullable = false, length = 2000)
    private String resource;

    @Column(name = "MCPCONN_REDIRECT_URI", columnDefinition = "VARCHAR", nullable = false, length = 2000)
    private String redirectUri;

    @Column(name = "MCPCONN_CODE_HASH", columnDefinition = "VARCHAR", nullable = false, length = 64)
    private String codeHash;

    @Column(name = "MCPCONN_CODE_CHALLENGE", columnDefinition = "VARCHAR", nullable = false, length = 128)
    private String codeChallenge;

    @Column(name = "MCPCONN_CODE_EXPIRES_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant codeExpiresAt;

    @Column(name = "MCPCONN_CODE_USED_AT", columnDefinition = "TIMESTAMP")
    private Instant codeUsedAt;

    @Column(name = "MCPCONN_ROLES", columnDefinition = "VARCHAR", length = ROLES_LENGTH)
    private String roles;

    @Column(name = "MCPCONN_ROLES_OBSERVED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant rolesObservedAt;

    @Column(name = "MCPCONN_CREATED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant createdAt;

    @Column(name = "MCPCONN_LAST_USED_AT", columnDefinition = "TIMESTAMP")
    private Instant lastUsedAt;

    @Column(name = "MCPCONN_ENDED_AT", columnDefinition = "TIMESTAMP")
    private Instant endedAt;

    @Column(name = "MCPCONN_ENDED_BY", columnDefinition = "VARCHAR", length = 320)
    private String endedBy;

    /**
     * For JPA.
     */
    McpConnection() {}

    /**
     * A connection a person has just allowed.
     *
     * @param request what the assistant asked for and who allowed it
     * @param codeHash the hash of the authorization code handed to the assistant
     * @param roles the roles the person holds at this moment
     * @param now this moment
     */
    McpConnection(AuthorizationRequest request, String codeHash, Collection<String> roles, Instant now) {
        this.tenantId = request.tenantId();
        this.username = request.username();
        this.clientId = request.clientId();
        this.clientName = request.clientName();
        this.resource = request.resource();
        this.redirectUri = request.redirectUri();
        this.codeChallenge = request.codeChallenge();
        this.codeHash = codeHash;
        this.codeExpiresAt = now.plus(McpOAuth.CODE_LIFETIME);
        String held = joined(roles);
        // Roles the row cannot hold are not kept in part: the connection then knows of no sign-in.
        this.roles = held.length() > ROLES_LENGTH ? null : held;
        this.rolesObservedAt = held.length() > ROLES_LENGTH ? Instant.EPOCH : now;
        this.createdAt = now;
    }

    /**
     * The roles as the row keeps them.
     *
     * @param roles the role names
     * @return one role per line, sorted
     */
    static String joined(Collection<String> roles) {
        return String.join(ROLE_SEPARATOR, new TreeSet<>(roles));
    }

    public Long getId() {
        return id;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getUsername() {
        return username;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientName() {
        return clientName;
    }

    public String getResource() {
        return resource;
    }

    public String getRedirectUri() {
        return redirectUri;
    }

    public String getCodeChallenge() {
        return codeChallenge;
    }

    public Instant getCodeExpiresAt() {
        return codeExpiresAt;
    }

    public Instant getCodeUsedAt() {
        return codeUsedAt;
    }

    /**
     * The roles last seen for the person.
     *
     * @return the role names
     */
    public List<String> getRoles() {
        return roles == null || roles.isEmpty() ? List.of() : Arrays.asList(roles.split(ROLE_SEPARATOR));
    }

    public Instant getRolesObservedAt() {
        return rolesObservedAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getLastUsedAt() {
        return lastUsedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public String getEndedBy() {
        return endedBy;
    }

    public boolean isEnded() {
        return endedAt != null;
    }

    void codeUsed(Instant now) {
        this.codeUsedAt = now;
    }

    void end(String by, Instant now) {
        if (endedAt == null) {
            this.endedAt = now;
            this.endedBy = by;
        }
    }
}
