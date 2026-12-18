/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.export;

import java.time.Instant;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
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
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import jakarta.annotation.security.RolesAllowed;

/**
 * The export of a named tenant, for the system that provisions it - what it copies a tenant to
 * another instance with: start a complete export, see where it stands and what its archive holds,
 * get a link the other instance fetches the archive with, delete it.
 *
 * <p>
 * Part of the tenant-provisioning API: its prefix, its roles, its error body. The routes exist only
 * when both that API and the tenant export are enabled. The archive never passes through the
 * caller: it gets a link, valid once, and hands it on.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_TENANT_PROVISIONING)
@RolesAllowed({TenantProvisioningRoles.TENANT_PROVISIONER, TenantProvisioningRoles.ADMINISTRATOR, TenantProvisioningRoles.OPERATOR})
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantExportProvisioningEndpoint extends BaseEndpoint {

    private final TenantExportProvisioningService service;

    TenantExportProvisioningEndpoint(TenantExportProvisioningService service) {
        this.service = service;
    }

    /**
     * What an export is asked with.
     *
     * @param profile what it takes of the tenant's schema; {@code COMPLETE} is the one this API exports
     */
    record StartExport(String profile) {
    }

    /**
     * A link to an export's archive.
     *
     * @param url the link, at the address this request reached the instance by
     * @param path the link's path on the instance, for a caller that knows the instance by a better
     *        address than the one it called
     * @param expiresAt until when it answers
     */
    record ArchiveLink(String url, String path, Instant expiresAt) {
    }

    /**
     * Starts a complete export of a tenant. Asked again while it still runs, it answers the export that
     * runs, so a caller may repeat the request.
     *
     * @param tenantId the tenant
     * @param body what is asked
     * @return 202 with the export; 400 for another profile or the default tenant; 404 for an unknown
     *         tenant; 409 while an owner's export of the tenant runs, while the tenant keeps as many
     *         archives as it may, or while it is being deprovisioned
     */
    @PostMapping(path = "tenants/{tenantId}/exports", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TenantExportState> start(@PathVariable("tenantId") String tenantId, @RequestBody StartExport body) {
        if (!TenantExportProfile.COMPLETE.name()
                                         .equals(body.profile())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "profile: must be " + TenantExportProfile.COMPLETE + " - the profile a tenant is exported in through this API");
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                             .body(service.start(tenantId, requestedBy()));
    }

    /**
     * One export of a tenant.
     *
     * @param tenantId the tenant
     * @param exportId the export
     * @return the export, with its archive's manifest once it is {@code COMPLETED}; 404 for an unknown
     *         tenant, an unknown export or one of another tenant
     */
    @GetMapping(path = "tenants/{tenantId}/exports/{exportId}", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<TenantExportState> get(@PathVariable("tenantId") String tenantId, @PathVariable("exportId") long exportId) {
        return ResponseEntity.ok(service.get(tenantId, exportId));
    }

    /**
     * Makes the link an export's archive is fetched with: without a session, once, for minutes. The
     * link is answered here and nowhere else, and asking for another ends this one.
     *
     * @param tenantId the tenant
     * @param exportId the export
     * @return 201 with the link; 404 for an unknown tenant or export; 409 while the export runs or when
     *         it failed; 410 once it expired
     */
    @PostMapping(path = "tenants/{tenantId}/exports/{exportId}/link", produces = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<ArchiveLink> link(@PathVariable("tenantId") String tenantId, @PathVariable("exportId") long exportId) {
        TenantExportService.Link link = service.link(tenantId, exportId);
        String path = "/" + TenantExportLinkEndpoint.PATH + "/" + link.token();
        String url = ServletUriComponentsBuilder.fromCurrentContextPath()
                                                .path(path)
                                                .toUriString();
        return ResponseEntity.status(HttpStatus.CREATED)
                             .body(new ArchiveLink(url, path, link.expiresAt()));
    }

    /**
     * Deletes an export of a tenant, with its archive - how the caller makes room for the next one.
     *
     * @param tenantId the tenant
     * @param exportId the export
     * @return 204; 404 for an unknown tenant or export; 409 while it runs
     */
    @DeleteMapping(path = "tenants/{tenantId}/exports/{exportId}")
    ResponseEntity<Void> delete(@PathVariable("tenantId") String tenantId, @PathVariable("exportId") long exportId) {
        service.delete(tenantId, exportId);
        return ResponseEntity.noContent()
                             .build();
    }

    /** Who asks, as the export's row records it and the tenant's owners read it: the client. */
    private static String requestedBy() {
        Authentication authentication = SecurityContextHolder.getContext()
                                                             .getAuthentication();
        return authentication == null ? null : authentication.getName();
    }
}
