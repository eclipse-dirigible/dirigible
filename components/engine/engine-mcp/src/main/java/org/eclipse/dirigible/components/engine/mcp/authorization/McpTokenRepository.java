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
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;

/**
 * The tokens of the connections of assistants.
 */
@Repository("mcpTokenRepository")
public interface McpTokenRepository extends JpaRepository<McpToken, Long> {

    /**
     * A token by its hash.
     *
     * @param hash the hash
     * @return the token
     */
    Optional<McpToken> findByHash(String hash);

    /**
     * The connection of a token, without loading either.
     *
     * @param hash the hash of the token
     * @return the id of the connection
     */
    @Query("select t.connection.id from McpToken t where t.hash = :hash")
    Optional<Long> findConnectionIdByHash(@Param("hash") String hash);

    /**
     * A token by its hash, locked for its one use.
     *
     * @param hash the hash
     * @return the token
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<McpToken> findForUpdateByHash(String hash);

    /**
     * Deletes every token of a connection.
     *
     * @param connection the connection
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpToken t where t.connection = :connection")
    int deleteOf(@Param("connection") McpConnection connection);

    /**
     * Deletes the tokens of a connection that are no longer accepted.
     *
     * @param connection the connection
     * @param now this moment
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpToken t where t.connection = :connection and t.expiresAt < :now")
    int deleteExpiredOf(@Param("connection") McpConnection connection, @Param("now") Instant now);
}
