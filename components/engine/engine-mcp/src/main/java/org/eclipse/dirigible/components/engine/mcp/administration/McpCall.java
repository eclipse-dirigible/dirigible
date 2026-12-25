/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.administration;

import java.time.Instant;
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
 * One tool call an assistant made: who, through which assistant, which tool of which application,
 * when, and how much it answered. Never what the call asked or what it answered.
 *
 * <p>
 * The connection is a plain id and no foreign key: a connection's row is deleted a while after it
 * ended, and the record of what it did outlives it.
 */
@Entity
@Table(name = "DIRIGIBLE_MCP_CALLS",
        indexes = {@Index(name = "IX_DIRIGIBLE_MCP_CALLS_TENANT_USERNAME", columnList = "MCPCALL_TENANT_ID, MCPCALL_USERNAME"),
                @Index(name = "IX_DIRIGIBLE_MCP_CALLS_TENANT_APPLICATION", columnList = "MCPCALL_TENANT_ID, MCPCALL_APPLICATION"),
                @Index(name = "IX_DIRIGIBLE_MCP_CALLS_CALLED_AT", columnList = "MCPCALL_CALLED_AT")})
public class McpCall {

    /** The most characters a tool's or an application's name is kept with. */
    static final int NAME_LENGTH = 255;

    /** The most characters an assistant's client id is kept with. */
    static final int CLIENT_ID_LENGTH = 2000;

    /** How a tool call ended. */
    public enum Outcome {
        /** The operation answered and the answer was handed over. */
        OK,
        /** The operation answered an error, or was not reached. */
        ERROR,
        /** The call named no tool the endpoint offers. */
        UNKNOWN_TOOL,
        /** The call was refused for the rate limit; the operation was not called. */
        RATE_LIMITED,
        /** The operation answered more than a result may carry; the answer was withheld. */
        TOO_LARGE,

        /** A tool that changes data was called: the change was stored as a proposal and not made. */
        PROPOSED,

        /** The person confirmed a proposal in the application and the application made the change. */
        CONFIRMED,

        /** The person dismissed a proposal; nothing was changed. */
        DISMISSED,

        /** The person confirmed a proposal and the application refused the change; nothing was changed. */
        REFUSED,

        /** A proposal was not confirmed in time and was removed; nothing was changed. */
        EXPIRED,

        /**
         * The person confirmed a proposal and what became of it is not known: the application failed
         * without refusing the change, or its confirmation had not ended when the person dismissed the
         * proposal or its time was up. The change may have been made.
         */
        INTERRUPTED
    }

    /** How the caller signed in. */
    public enum SignIn {
        /** With an access token an assistant was given at a person's consent. */
        OAUTH,
        /** With a bearer token of the deployment's own login. */
        BEARER,
        /** With a user name and password. */
        BASIC,
        /** With the session of a browser sign-in. */
        SESSION
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "MCPCALL_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    @Column(name = "MCPCALL_TENANT_ID", columnDefinition = "VARCHAR", nullable = false, length = 255)
    private String tenantId;

    @Column(name = "MCPCALL_USERNAME", columnDefinition = "VARCHAR", nullable = false, length = 320)
    private String username;

    @Enumerated(EnumType.STRING)
    @Column(name = "MCPCALL_SIGN_IN", columnDefinition = "VARCHAR", nullable = false, length = 16)
    private SignIn signIn;

    @Column(name = "MCPCALL_CONNECTION_ID", columnDefinition = "BIGINT")
    private Long connectionId;

    @Column(name = "MCPCALL_CLIENT_ID", columnDefinition = "VARCHAR", length = CLIENT_ID_LENGTH)
    private String clientId;

    @Column(name = "MCPCALL_CLIENT_NAME", columnDefinition = "VARCHAR", length = NAME_LENGTH)
    private String clientName;

    @Column(name = "MCPCALL_GROUP", columnDefinition = "BOOLEAN", nullable = false)
    private boolean groupEndpoint;

    @Column(name = "MCPCALL_APPLICATION", columnDefinition = "VARCHAR", length = NAME_LENGTH)
    private String application;

    @Column(name = "MCPCALL_TOOL", columnDefinition = "VARCHAR", nullable = false, length = NAME_LENGTH)
    private String tool;

    @Enumerated(EnumType.STRING)
    @Column(name = "MCPCALL_OUTCOME", columnDefinition = "VARCHAR", nullable = false, length = 32)
    private Outcome outcome;

    @Column(name = "MCPCALL_RESULT_BYTES", columnDefinition = "BIGINT", nullable = false)
    private long resultBytes;

    @Column(name = "MCPCALL_DURATION_MS", columnDefinition = "BIGINT", nullable = false)
    private long durationMillis;

    @Column(name = "MCPCALL_CALLED_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant calledAt;

    @Column(name = "MCPCALL_PROPOSAL_ID", columnDefinition = "BIGINT")
    private Long proposalId;

    /**
     * For JPA.
     */
    McpCall() {}

    /**
     * A call as it is recorded.
     *
     * @param caller who called, in which tenant, through which assistant
     * @param call what was called and how it ended
     * @param calledAt when the call arrived
     */
    McpCall(McpCaller caller, McpCallRecord.Call call, Instant calledAt) {
        this.tenantId = caller.tenantId();
        this.username = caller.username();
        this.signIn = caller.signIn();
        this.connectionId = caller.connectionId();
        this.clientId = cut(caller.clientId(), CLIENT_ID_LENGTH);
        this.clientName = cut(caller.clientName(), NAME_LENGTH);
        this.groupEndpoint = call.groupEndpoint();
        this.application = cut(call.application(), NAME_LENGTH);
        this.tool = cut(call.tool(), NAME_LENGTH);
        this.outcome = call.outcome();
        this.resultBytes = call.resultBytes();
        this.durationMillis = call.durationMillis();
        this.calledAt = calledAt;
        this.proposalId = call.proposalId();
    }

    private static String cut(String value, int length) {
        return value == null || value.length() <= length ? value : value.substring(0, length);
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

    public SignIn getSignIn() {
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

    public String getApplication() {
        return application;
    }

    public String getTool() {
        return tool;
    }

    public Outcome getOutcome() {
        return outcome;
    }

    public long getResultBytes() {
        return resultBytes;
    }

    public long getDurationMillis() {
        return durationMillis;
    }

    public Instant getCalledAt() {
        return calledAt;
    }

    public Long getProposalId() {
        return proposalId;
    }
}
