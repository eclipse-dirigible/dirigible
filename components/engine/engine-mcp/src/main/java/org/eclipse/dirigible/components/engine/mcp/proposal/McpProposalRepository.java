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
 * The proposals of assistants that wait for their person.
 */
@Repository("mcpProposalRepository")
public interface McpProposalRepository extends JpaRepository<McpProposal, Long> {

    /**
     * The proposals of one person in a tenant, the newest first.
     *
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @return the proposals
     */
    @Query("select p from McpProposal p where p.tenantId = :tenantId and p.username = :username order by p.id desc")
    List<McpProposal> findOf(@Param("tenantId") String tenantId, @Param("username") String username);

    /**
     * How many proposals of one person wait in a tenant, the expired ones not counted.
     *
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @param now the moment
     * @return the count
     */
    @Query("select count(p) from McpProposal p where p.tenantId = :tenantId and p.username = :username and p.expiresAt > :now")
    long countWaiting(@Param("tenantId") String tenantId, @Param("username") String username, @Param("now") Instant now);

    /**
     * One proposal of one person in a tenant, locked until the transaction ends, so that two
     * confirmations of it never both find it.
     *
     * @param id the proposal
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @return the proposal; empty for another person's, another tenant's or none
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from McpProposal p where p.id = :id and p.tenantId = :tenantId and p.username = :username")
    Optional<McpProposal> findForUpdate(@Param("id") long id, @Param("tenantId") String tenantId, @Param("username") String username);

    /**
     * One proposal of one person in a tenant.
     *
     * @param id the proposal
     * @param tenantId the tenant
     * @param username the person, as signed in
     * @return the proposal; empty for another person's, another tenant's or none
     */
    @Query("select p from McpProposal p where p.id = :id and p.tenantId = :tenantId and p.username = :username")
    Optional<McpProposal> findOne(@Param("id") long id, @Param("tenantId") String tenantId, @Param("username") String username);

    /**
     * The proposals that stopped waiting.
     *
     * @param now the moment
     * @return the expired proposals
     */
    @Query("select p from McpProposal p where p.expiresAt <= :now")
    List<McpProposal> findExpired(@Param("now") Instant now);

    /**
     * Deletes one proposal, if it is still there.
     *
     * @param id the proposal
     * @return 1 when it was deleted, 0 when it was gone
     */
    @Modifying
    @Query("delete from McpProposal p where p.id = :id")
    int deleteOne(@Param("id") long id);

    /**
     * Deletes the proposals of a tenant.
     *
     * @param tenantId the tenant
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpProposal p where p.tenantId = :tenantId")
    int deleteOfTenant(@Param("tenantId") String tenantId);

    /**
     * Deletes the proposals of one person in a tenant.
     *
     * @param tenantId the tenant
     * @param username the person's name, lower-cased; matched ignoring case
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpProposal p where p.tenantId = :tenantId and lower(p.username) = :username")
    int deleteOfPerson(@Param("tenantId") String tenantId, @Param("username") String username);

    /**
     * Deletes the proposals that came through one connection of an assistant.
     *
     * @param connectionId the connection
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpProposal p where p.connectionId = :connectionId")
    int deleteOfConnection(@Param("connectionId") long connectionId);
}
