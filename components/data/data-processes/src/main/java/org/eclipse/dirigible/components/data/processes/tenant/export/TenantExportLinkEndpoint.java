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

import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.engine.share.ShareRateLimiter;
import org.eclipse.dirigible.components.engine.share.ShareTokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The public end of a link to a tenant export's archive: {@code GET /public/tenant-export/<token>},
 * answered without a session. The instance that imports the archive fetches it here, so the system
 * that provisions both never holds a tenant's data.
 *
 * <p>
 * The token is the whole authorization, so it is one a caller cannot guess (256 random bits, stored
 * as a hash) and it works <b>once</b>: the request that starts the download uses it up, and a
 * download that breaks needs a new link. The archive is streamed from the CMS to the response,
 * never through memory. Whatever keeps a link from answering, the answer is the same empty
 * {@code 404}, and the misses of an address are throttled as the document share links' are.
 */
@RestController
@RequestMapping(TenantExportLinkEndpoint.PATH)
@Conditional(TenantExportEnabledCondition.class)
class TenantExportLinkEndpoint {

    /** Where the links are served, from the instance's root. */
    static final String PATH = BaseEndpoint.PREFIX_ENDPOINT_PUBLIC + "tenant-export";

    private static final Logger LOGGER = LoggerFactory.getLogger(TenantExportLinkEndpoint.class);

    private final TenantExportService service;
    private final TenantContext tenantContext;
    private final ShareRateLimiter rateLimiter;

    TenantExportLinkEndpoint(TenantExportService service, TenantContext tenantContext, ShareRateLimiter rateLimiter) {
        this.service = service;
        this.tenantContext = tenantContext;
        this.rateLimiter = rateLimiter;
    }

    /**
     * Streams the archive a link was made for, this once.
     *
     * @param token the link's token
     * @param request the request, read for the remote address only
     * @param response the response the archive is written to
     * @throws IOException when the archive cannot be read or the response cannot be written
     */
    @GetMapping("/{token}")
    void download(@PathVariable("token") String token, HttpServletRequest request, HttpServletResponse response) throws IOException {
        harden(response);
        // Hashed before anything looks at it: the limiter keys on a bounded value whatever was sent.
        long wait = rateLimiter.acquire(ShareTokens.hash(token));
        if (wait > 0) {
            tooManyRequests(response, wait);
            return;
        }
        Optional<TenantExport> export = service.useLink(token);
        if (export.isEmpty() || !stream(export.get(), response)) {
            long missWait = rateLimiter.miss(request.getRemoteAddr());
            if (missWait > 0) {
                tooManyRequests(response, missWait);
            } else {
                response.setStatus(HttpStatus.NOT_FOUND.value());
            }
        }
    }

    /**
     * Streams the export's archive from its tenant's CMS.
     *
     * @return whether there was an archive to stream
     */
    private boolean stream(TenantExport export, HttpServletResponse response) throws IOException {
        return tenantContext.execute(export.getTenantId(), () -> {
            String path = export.getArchivePath();
            try (InputStream content = service.openArchive(export)) {
                response.setStatus(HttpStatus.OK.value());
                response.setContentType("application/zip");
                response.setHeader(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + path.substring(path.lastIndexOf('/') + 1) + "\"");
                if (export.getSizeBytes() != null) {
                    response.setContentLengthLong(export.getSizeBytes());
                }
                content.transferTo(response.getOutputStream());
                LOGGER.info("The archive of export [{}] of tenant [{}] was fetched through its link", export.getId(),
                        LogSanitizer.sanitize(export.getTenantId()));
                return true;
            } catch (ResponseStatusException gone) {
                // the archive is no longer stored: a miss like any other, said to nobody but the log
                LOGGER.warn("The archive of export [{}] of tenant [{}] was asked for through its link and is gone", export.getId(),
                        LogSanitizer.sanitize(export.getTenantId()), gone);
                return false;
            }
        });
    }

    private static void tooManyRequests(HttpServletResponse response, long wait) {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(wait));
    }

    /** The archive is not for a search engine, a shared cache or a browser's guess at its type. */
    private static void harden(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store, private");
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Content-Type-Options", "nosniff");
    }
}
