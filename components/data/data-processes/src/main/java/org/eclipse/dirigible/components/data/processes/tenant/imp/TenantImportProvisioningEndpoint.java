/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningRoles;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.security.RolesAllowed;

/**
 * The provisioning API's import of a named tenant: start one into a suspended tenant, read where it
 * stands and what it verified, and remove it with the archive it fetched.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_TENANT_PROVISIONING)
@RolesAllowed({TenantProvisioningRoles.TENANT_PROVISIONER, TenantProvisioningRoles.ADMINISTRATOR, TenantProvisioningRoles.OPERATOR})
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportProvisioningEndpoint extends BaseEndpoint {

    private final TenantImportProvisioningService service;

    TenantImportProvisioningEndpoint(TenantImportProvisioningService service) {
        this.service = service;
    }

    /**
     * Where the archive comes from.
     *
     * @param tenantId the tenant the archive is of - it must be the one the archive names
     * @param link the link the archive is fetched through, once
     * @param path instead of a link: an archive in the tenant's own exports
     */
    record From(String tenantId, String link, String path) {

        @Override
        public String toString() {
            // the link is the way to a tenant's whole data: it is in no text
            return "From[tenantId=" + tenantId + "]";
        }
    }

    /**
     * The request for an import.
     *
     * @param mode {@code REPLACE}
     * @param from where the archive comes from
     */
    record StartImport(String mode, From from) {
    }

    /**
     * Starts an import into a suspended tenant. Asked again while it runs, it answers the import that
     * runs; asked again after it failed, it starts the same import again, with the archive it fetched.
     *
     * @param tenantId the tenant
     * @param body the mode and the archive
     * @return 202 with the import; 400 for the default tenant or a body that is not valid, 404 for an
     *         unknown tenant, 409 for a tenant that is not suspended or is being deprovisioned and
     *         while an import from another archive runs
     */
    @PostMapping(path = "tenants/{tenantId}/imports", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TenantImportState> start(@PathVariable("tenantId") String tenantId, @RequestBody StartImport body) {
        if (body.from() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "from: is required - the tenant the archive is of, and the archive's link or path");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                             .body(service.start(tenantId, body.mode(), body.from()
                                                                            .tenantId(),
                                     body.from()
                                         .link(),
                                     body.from()
                                         .path(),
                                     requestedBy()));
    }

    /**
     * An import of a tenant.
     *
     * @param tenantId the tenant
     * @param importId the import
     * @return the import, with its report once it has verified; 404 for an unknown tenant, an unknown
     *         import or one of another tenant
     */
    @GetMapping(path = "tenants/{tenantId}/imports/{importId}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TenantImportState> get(@PathVariable("tenantId") String tenantId, @PathVariable("importId") long importId) {
        return ResponseEntity.ok(service.get(tenantId, importId));
    }

    /**
     * Removes an import, with the archive it fetched and its report.
     *
     * @param tenantId the tenant
     * @param importId the import
     * @return 204; 409 while the import runs, and for the failed import that left the tenant's data
     *         between two copies
     */
    @DeleteMapping(path = "tenants/{tenantId}/imports/{importId}")
    ResponseEntity<Void> delete(@PathVariable("tenantId") String tenantId, @PathVariable("importId") long importId) {
        service.delete(tenantId, importId);
        return ResponseEntity.noContent()
                             .build();
    }

    private static String requestedBy() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        return authentication == null ? null : authentication.getName();
    }

}
