/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.pack;

import java.util.List;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.annotation.security.RolesAllowed;

/**
 * The optional seed packs of the current tenant, for its Owner (#9275): the packs the installed
 * projects ship, and an import of one of them.
 *
 * <p>
 * <b>No route takes a tenant</b>: it is always the caller's current tenant. Admitted are the
 * tenant's {@link ApplicationRoles#OWNER} and the instance's administrators and operators, as for
 * the other tenant-scoped settings (#7877).
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_CORE + "seed-packs")
@RolesAllowed({ApplicationRoles.OWNER, RoleNames.ADMINISTRATOR, RoleNames.OPERATOR})
class SeedPackEndpoint extends BaseEndpoint {

    private final SeedPackImportService service;
    private final TenantContext tenantContext;

    SeedPackEndpoint(SeedPackImportService service, TenantContext tenantContext) {
        this.service = service;
        this.tenantContext = tenantContext;
    }

    /**
     * The packs of the installed projects, with where the tenant's import of each stands.
     *
     * @return the packs
     */
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<List<SeedPackView>> list() {
        return ResponseEntity.ok(service.list(tenantId()));
    }

    /**
     * Starts the import of a pack for the current tenant; it runs in the background.
     *
     * @param pack the pack
     * @return 202 with the pack, its import running; 404 for a pack no installed project ships; 409
     *         when it is imported or its import runs
     */
    @PostMapping(path = "/{pack}/import", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<SeedPackView> importPack(@PathVariable("pack") String pack) {
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                             .body(service.request(tenantId(), pack));
    }

    private String tenantId() {
        return tenantContext.getCurrentTenant()
                            .getId();
    }
}
