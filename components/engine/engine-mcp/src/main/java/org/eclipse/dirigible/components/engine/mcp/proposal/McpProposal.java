/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.proposal;

import java.time.Instant;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * A change an assistant proposed on a person's behalf, waiting for that person to confirm it in the
 * application: which tool of which application it was proposed with, the arguments exactly as they
 * will be written, and through which assistant it came. It never changes after it is stored, and it
 * is deleted when it is confirmed, dismissed or expired - the table holds what waits, the record of
 * calls holds what happened.
 */
@Entity
@Table(name = "DIRIGIBLE_MCP_PROPOSALS",
        indexes = {@Index(name = "IX_DIRIGIBLE_MCP_PROPOSALS_TENANT_USERNAME", columnList = "MCPPROPOSAL_TENANT_ID, MCPPROPOSAL_USERNAME"),
                @Index(name = "IX_DIRIGIBLE_MCP_PROPOSALS_EXPIRES_AT", columnList = "MCPPROPOSAL_EXPIRES_AT")})
public class McpProposal {

    private static final int NAME_LENGTH = 255;

    private static final int CLIENT_ID_LENGTH = 2000;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "MCPPROPOSAL_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    @Column(name = "MCPPROPOSAL_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "MCPPROPOSAL_USERNAME", columnDefinition = "VARCHAR", nullable = false, length = 320)
    private String username;

    @Column(name = "MCPPROPOSAL_APPLICATION", columnDefinition = "VARCHAR", nullable = false, length = NAME_LENGTH)
    private String application;

    @Column(name = "MCPPROPOSAL_TOOL", columnDefinition = "VARCHAR", nullable = false, length = NAME_LENGTH)
    private String tool;

    @Column(name = "MCPPROPOSAL_ARGUMENTS", columnDefinition = "TEXT", nullable = false)
    private String arguments;

    @Enumerated(EnumType.STRING)
    @Column(name = "MCPPROPOSAL_SIGN_IN", columnDefinition = "VARCHAR", nullable = false, length = 16)
    private McpCall.SignIn signIn;

    @Column(name = "MCPPROPOSAL_CONNECTION_ID", columnDefinition = "BIGINT")
    private Long connectionId;

    @Column(name = "MCPPROPOSAL_CLIENT_ID", columnDefinition = "VARCHAR", length = CLIENT_ID_LENGTH)
    private String clientId;

    @Column(name = "MCPPROPOSAL_CLIENT_NAME", columnDefinition = "VARCHAR", length = NAME_LENGTH)
    private String clientName;

    @Column(name = "MCPPROPOSAL_GROUP", columnDefinition = "BOOLEAN", nullable = false)
    private boolean groupEndpoint;

    @Column(name = "MCPPROPOSAL_CREATED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant createdAt;

    @Column(name = "MCPPROPOSAL_EXPIRES_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant expiresAt;

    /**
     * For JPA.
     */
    McpProposal() {}

    /**
     * A proposal as it is stored.
     *
     * @param caller on whose behalf it was proposed, in which tenant, through which assistant
     * @param groupEndpoint whether the tool was called at the endpoint of every application
     * @param application the application whose tool proposed it
     * @param tool the tool, by its name in its application
     * @param arguments the arguments of the call, a JSON object
     * @param createdAt when it was proposed
     * @param expiresAt when it stops waiting
     */
    McpProposal(McpCaller caller, boolean groupEndpoint, String application, String tool, String arguments, Instant createdAt,
            Instant expiresAt) {
        this.tenantId = caller.tenantId();
        this.username = caller.username();
        this.signIn = caller.signIn();
        this.connectionId = caller.connectionId();
        this.clientId = cut(caller.clientId(), CLIENT_ID_LENGTH);
        this.clientName = cut(caller.clientName(), NAME_LENGTH);
        this.groupEndpoint = groupEndpoint;
        this.application = application;
        this.tool = tool;
        this.arguments = arguments;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    private static String cut(String value, int length) {
        return value == null || value.length() <= length ? value : value.substring(0, length);
    }

    /**
     * Whether the proposal no longer waits at a moment.
     *
     * @param now the moment
     * @return {@code true} from its expiry on
     */
    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    /**
     * The caller the record of calls names for what happens to this proposal without a request of its
     * person - its expiry: the person, as they were signed in when the assistant proposed it.
     *
     * @return the caller
     */
    public McpCaller proposer() {
        return new McpCaller(tenantId, username, signIn, connectionId, clientId, clientName);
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

    public String getApplication() {
        return application;
    }

    public String getTool() {
        return tool;
    }

    public String getArguments() {
        return arguments;
    }

    public McpCall.SignIn getSignIn() {
        return signIn;
    }

    public Long getConnectionId() {
        return connectionId;
    }

    public String getClientId() {
        return clientId;
    }

    public String getClientName() {
        return clientName;
    }

    public boolean isGroupEndpoint() {
        return groupEndpoint;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }
}
