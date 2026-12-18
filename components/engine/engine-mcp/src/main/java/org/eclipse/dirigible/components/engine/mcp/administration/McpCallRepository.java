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
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * The record of the tool calls assistants made.
 */
@Repository("mcpCallRepository")
public interface McpCallRepository extends JpaRepository<McpCall, Long>, JpaSpecificationExecutor<McpCall> {

    /**
     * Deletes the calls older than the record keeps.
     *
     * @param before the moment before which a call is deleted
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpCall c where c.calledAt < :before")
    int deleteCalledBefore(@Param("before") Instant before);

    /**
     * Deletes the calls of a tenant.
     *
     * @param tenantId the tenant
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpCall c where c.tenantId = :tenantId")
    int deleteOfTenant(@Param("tenantId") String tenantId);

    /**
     * Deletes the calls of one person in a tenant.
     *
     * @param tenantId the tenant
     * @param username the person's name, lower-cased; matched ignoring case
     * @return how many were deleted
     */
    @Modifying
    @Query("delete from McpCall c where c.tenantId = :tenantId and lower(c.username) = :username")
    int deleteOfPerson(@Param("tenantId") String tenantId, @Param("username") String username);
}
