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
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import jakarta.persistence.LockModeType;

/**
 * The connections of assistants.
 */
@Repository("mcpConnectionRepository")
public interface McpConnectionRepository extends JpaRepository<McpConnection, Long> {

    /**
     * The connection an authorization code belongs to, locked for its redemption.
     *
     * @param codeHash the hash of the code
     * @return the connection
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<McpConnection> findForUpdateByCodeHash(String codeHash);

    /**
     * A connection, locked for its end.
     *
     * @param id the id
     * @return the connection
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<McpConnection> findForUpdateById(Long id);

    /**
     * The connections a person has in a tenant that an assistant holds tokens of.
     *
     * @param tenantId the tenant
     * @param username the person
     * @param now this moment
     * @return the connections, the newest first
     */
    @Query("select c from McpConnection c where c.tenantId = :tenantId and c.username = :username and c.endedAt is null"
            + " and exists (select t.id from McpToken t where t.connection = c and t.expiresAt > :now) order by c.createdAt desc")
    List<McpConnection> findLive(@Param("tenantId") String tenantId, @Param("username") String username, @Param("now") Instant now);

    /**
     * The connections of everybody in a tenant that an assistant holds tokens of.
     *
     * @param tenantId the tenant
     * @param now this moment
     * @return the connections, the newest first
     */
    @Query("select c from McpConnection c where c.tenantId = :tenantId and c.endedAt is null"
            + " and exists (select t.id from McpToken t where t.connection = c and t.expiresAt > :now) order by c.createdAt desc")
    List<McpConnection> findLiveOfTenant(@Param("tenantId") String tenantId, @Param("now") Instant now);

    /**
     * The connections of a tenant that have not ended, whether an assistant holds tokens of them or has
     * still to redeem its code.
     *
     * @param tenantId the tenant
     * @return their ids
     */
    @Query("select c.id from McpConnection c where c.tenantId = :tenantId and c.endedAt is null")
    List<Long> findOpenIdsOfTenant(@Param("tenantId") String tenantId);

    /**
     * Notes that a connection was just used. Only that is written, and only while the connection has
     * not ended: a write of the whole row would undo an end that happened in between.
     *
     * @param id the connection
     * @param now this moment
     * @return 1 when it was noted
     */
    @Modifying
    @Query("update McpConnection c set c.lastUsedAt = :now where c.id = :id and c.endedAt is null")
    int touch(@Param("id") Long id, @Param("now") Instant now);

    /**
     * Deletes the connections nobody can use any more, their tokens through the cascade: those that
     * ended a while ago, and those whose code was redeemed and whose last token has expired.
     *
     * @param now this moment
     * @param endedBefore the moment up to which an ended connection is kept
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpConnection c where c.endedAt < :endedBefore or (c.endedAt is null and c.codeUsedAt is not null"
            + " and not exists (select t.id from McpToken t where t.connection = c and t.expiresAt > :now))")
    int deleteDead(@Param("now") Instant now, @Param("endedBefore") Instant endedBefore);

    /**
     * Records the roles a person was just seen with on every connection the person has in a tenant.
     *
     * @param tenantId the tenant
     * @param username the person
     * @param roles the roles, as a connection keeps them
     * @param now this moment
     * @return how many connections there are
     */
    @Modifying
    @Query("update McpConnection c set c.roles = :roles, c.rolesObservedAt = :now where c.tenantId = :tenantId"
            + " and c.username = :username and c.endedAt is null")
    int observe(@Param("tenantId") String tenantId, @Param("username") String username, @Param("roles") String roles,
            @Param("now") Instant now);

    /**
     * Deletes what a person allowed and the assistant never came back for.
     *
     * @param tenantId the tenant
     * @param username the person
     * @param now this moment
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpConnection c where c.tenantId = :tenantId and c.username = :username and c.codeUsedAt is null"
            + " and c.codeExpiresAt < :now")
    int deleteAbandoned(@Param("tenantId") String tenantId, @Param("username") String username, @Param("now") Instant now);

    /**
     * Deletes the connections of a tenant, their tokens through the cascade.
     *
     * @param tenantId the tenant
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpConnection c where c.tenantId = :tenantId")
    int deleteOfTenant(@Param("tenantId") String tenantId);
}
