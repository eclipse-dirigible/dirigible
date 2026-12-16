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
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

/**
 * A token of a connection, as the platform keeps it: its hash, what it is and until when it is
 * accepted. A refresh token is used once; it stays, marked used, until it expires, so that a second
 * use of it is recognised as a copy.
 */
@Entity
@Table(name = "DIRIGIBLE_MCP_TOKENS",
        uniqueConstraints = {@UniqueConstraint(name = "UK_DIRIGIBLE_MCP_TOKENS_HASH", columnNames = {"MCPTOK_HASH"})},
        indexes = {@Index(name = "IX_DIRIGIBLE_MCP_TOKENS_MCPTOK_CONNECTION", columnList = "MCPTOK_CONNECTION")})
public class McpToken {

    /** What a token is. */
    public enum Kind {
        /** Accepted by the MCP endpoint. */
        ACCESS,
        /** Accepted by the token endpoint, once, for a new pair. */
        REFRESH
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "MCPTOK_ID", columnDefinition = "BIGINT", nullable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "MCPTOK_CONNECTION", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private McpConnection connection;

    @Column(name = "MCPTOK_HASH", columnDefinition = "VARCHAR", nullable = false, length = 64)
    private String hash;

    @Enumerated(EnumType.STRING)
    @Column(name = "MCPTOK_KIND", columnDefinition = "VARCHAR", nullable = false, length = 16)
    private Kind kind;

    @Column(name = "MCPTOK_EXPIRES_AT", columnDefinition = "TIMESTAMP", nullable = false)
    private Instant expiresAt;

    @Column(name = "MCPTOK_USED_AT", columnDefinition = "TIMESTAMP")
    private Instant usedAt;

    /**
     * For JPA.
     */
    McpToken() {}

    McpToken(McpConnection connection, Kind kind, String hash, Instant expiresAt) {
        this.connection = connection;
        this.kind = kind;
        this.hash = hash;
        this.expiresAt = expiresAt;
    }

    public Long getId() {
        return id;
    }

    public McpConnection getConnection() {
        return connection;
    }

    public Kind getKind() {
        return kind;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getUsedAt() {
        return usedAt;
    }

    boolean isExpired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    void used(Instant now) {
        this.usedAt = now;
    }
}
