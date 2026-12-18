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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.function.Supplier;

import org.eclipse.dirigible.components.base.tenant.DefaultTenant;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportArchives;
import org.eclipse.dirigible.components.data.processes.tenant.export.TenantExportEnabledCondition;
import org.eclipse.dirigible.components.tenants.domain.TenantStatus;
import org.eclipse.dirigible.components.tenants.provisioning.external.TenantProvisioningApiEnabledCondition;
import org.eclipse.dirigible.components.tenants.service.TenantService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * The import of a named tenant, for the system that provisions tenants.
 * <p>
 * <b>A tenant is imported while it is suspended, and only then.</b> An import empties and loads the
 * tenant's tables and replaces its documents; nothing else may write there meanwhile - no person,
 * no job, no listener - and the one state that stops a tenant's runtime is {@code SUSPENDED}. The
 * process of the import is the exception that runs ({@link TenantImportRunsWhileSuspended}), and
 * the tenant cannot be resumed before the import is over and its data is one copy again
 * ({@link TenantImportResumeGuard}).
 * <p>
 * The archive is another tenant's data, and it is named: {@code from.tenantId} must be the tenant
 * the archive says it is of. It comes through a link, which this instance fetches, or it is in the
 * tenant's own exports already.
 */
@Service
@Conditional({TenantProvisioningApiEnabledCondition.class, TenantExportEnabledCondition.class})
class TenantImportProvisioningService {

    /** The one way an archive is imported: the tenant's data is replaced by it. */
    static final String MODE_REPLACE = "REPLACE";

    private static final int MAX_LINK_LENGTH = 2000;

    private static final int MAX_PATH_LENGTH = 1000;

    private static final int MAX_TENANT_ID_LENGTH = 255;

    private final TenantImportService service;
    private final TenantService tenants;
    private final TenantContext tenantContext;
    private final String defaultTenantId;

    @Autowired
    TenantImportProvisioningService(TenantImportService service, TenantService tenants, TenantContext tenantContext,
            @DefaultTenant Tenant defaultTenant) {
        this(service, tenants, tenantContext, defaultTenant.getId());
    }

    TenantImportProvisioningService(TenantImportService service, TenantService tenants, TenantContext tenantContext,
            String defaultTenantId) {
        this.service = service;
        this.tenants = tenants;
        this.tenantContext = tenantContext;
        this.defaultTenantId = defaultTenantId;
    }

    /**
     * Starts an import into a suspended tenant, or answers the one this request was asked with.
     *
     * @param tenantId the tenant
     * @param mode how the archive is imported - {@code REPLACE}
     * @param fromTenantId the tenant the archive is of
     * @param link the link the archive is fetched through, or null
     * @param path the archive's path in the tenant's exports, or null
     * @param requestedBy who asks
     * @return the import
     */
    TenantImportState start(String tenantId, String mode, String fromTenantId, String link, String path, String requestedBy) {
        if (!MODE_REPLACE.equals(mode)) {
            throw badRequest("mode: must be " + MODE_REPLACE + " - the tenant's data is replaced by the archive's");
        }
        if (fromTenantId == null || fromTenantId.isBlank() || fromTenantId.length() > MAX_TENANT_ID_LENGTH) {
            throw badRequest("from.tenantId: is required - the tenant the archive is of");
        }
        boolean hasLink = link != null && !link.isBlank();
        boolean hasPath = path != null && !path.isBlank();
        if (hasLink == hasPath) {
            throw badRequest("from: needs either link, to fetch the archive through, or path, of an archive in the tenant's exports");
        }
        TenantImportService.Source source = hasLink ? new TenantImportService.Source(fromTenantId, validLink(link), null)
                : new TenantImportService.Source(fromTenantId, null, validPath(path));
        return inTenant(tenantId, true, () -> state(service.request(tenantId, requestedBy, source)));
    }

    /**
     * An import of a tenant.
     *
     * @param tenantId the tenant
     * @param importId the import
     * @return the import, with its report once it has verified
     */
    TenantImportState get(String tenantId, long importId) {
        return inTenant(tenantId, false, () -> state(service.find(tenantId, importId)));
    }

    /**
     * Removes an import and the archive it fetched.
     *
     * @param tenantId the tenant
     * @param importId the import
     */
    void delete(String tenantId, long importId) {
        inTenant(tenantId, false, () -> {
            service.delete(tenantId, importId);
            return null;
        });
    }

    private TenantImportState state(TenantImport tenantImport) {
        return TenantImportState.of(tenantImport, service.report(tenantImport)
                                                         .orElse(null));
    }

    private static String validLink(String link) {
        if (link.length() > MAX_LINK_LENGTH) {
            throw badRequest("from.link: is too long");
        }
        try {
            URI uri = new URI(link);
            boolean http = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
            if (!http || uri.getHost() == null || uri.getUserInfo() != null) {
                throw badRequest("from.link: must be an http or https address");
            }
        } catch (URISyntaxException ex) {
            // without the cause: its message quotes the link
            throw badRequest("from.link: must be an http or https address");
        }
        return link;
    }

    private static String validPath(String path) {
        boolean plain = path.length() <= MAX_PATH_LENGTH && TenantExportArchives.isExportsPath(path) && !path.endsWith("/");
        for (String segment : path.split("/", -1)) {
            plain = plain && !segment.equals("..") && !segment.equals(".");
        }
        if (!plain) {
            throw badRequest("from.path: must be the path of an archive under " + TenantExportArchives.EXPORTS_FOLDER
                    + " in the tenant's documents");
        }
        return path;
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private <T> T inTenant(String tenantId, boolean toImport, Supplier<T> action) {
        if (defaultTenantId.equals(tenantId)) {
            throw badRequest("The default tenant [" + tenantId + "] can never be imported into through this API");
        }
        TenantStatus status = tenants.findById(tenantId)
                                     .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                                             "There is no tenant with id [" + tenantId + "]"))
                                     .getStatus();
        if (TenantStatus.DEPROVISIONING == status) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] is being deprovisioned");
        }
        if (toImport && TenantStatus.SUSPENDED != status) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Tenant [" + tenantId + "] is [" + status
                    + "] - a tenant is imported into while it is [" + TenantStatus.SUSPENDED + "], and resumed afterwards");
        }
        return tenantContext.execute(tenantId, action::get);
    }

}
