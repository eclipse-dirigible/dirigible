/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.publicfiles;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.engine.cms.CmisContentStream;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentAccessEvaluator;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant's files a public site shows - a logo, a product photo, a leaflet:
 * {@code GET|HEAD /public/files/<project>/<path>}, answered without a user (#9266).
 *
 * <p>
 * {@code <path>} is a path of the document store of the tenant the request resolves to, and only a
 * document under a folder the project declares public ({@link PublicFolders}) is served - and of
 * those only one that its access grants let a visitor without any role read, because a shared cache
 * hands the answer to everybody. Everything else, a folder, another tenant's document and a missing
 * one alike, is a 404 with no body, so a miss tells nothing about what exists.
 *
 * <p>
 * A file is served with its stored content type, never a guessed one, and {@code nosniff}; inline
 * only when it is a raster image or a PDF, as a download otherwise. A strong {@code ETag} (the
 * content's digest) and, when the store records it, {@code Last-Modified} let Spring answer a
 * conditional request 304, and {@code Cache-Control: public} with
 * {@link DirigibleConfig#DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS} lets a CDN hold the file. No
 * cookie is set and no session read.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_PUBLIC + "files")
class PublicFilesEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(PublicFilesEndpoint.class);

    private static final String CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";

    private static final String NO_SNIFF = "nosniff";

    private final PublicFolders publicFolders;

    private final DocumentAccessEvaluator accessEvaluator;

    private final CmsService cmsService;

    PublicFilesEndpoint(PublicFolders publicFolders, DocumentAccessEvaluator accessEvaluator, CmsService cmsService) {
        this.publicFolders = publicFolders;
        this.accessEvaluator = accessEvaluator;
        this.cmsService = cmsService;
    }

    /**
     * Serves a public file of a project's site.
     *
     * @param project the project that declares the file's folder public
     * @param path the file's path in the tenant's document store
     * @return the file, 404 when it is not a public file of the project, 500 when the store cannot be
     *         read
     */
    @GetMapping("/{project}/{*path}")
    ResponseEntity<byte[]> file(@PathVariable("project") String project, @PathVariable("path") String path) {
        Optional<String> canonical = PublicPaths.canonical(path);
        if (!PublicPaths.isPlainSegment(project) || canonical.isEmpty() || !publicFolders.covers(project, canonical.get())
                || !accessEvaluator.isReadableWithoutRoles(canonical.get())) {
            return notFound();
        }
        Optional<CmisDocument> document = document(canonical.get());
        if (document.isEmpty()) {
            return notFound();
        }
        try {
            CmisContentStream stream = document.get()
                                               .getContentStream();
            byte[] content;
            try (InputStream input = stream.getInputStream()) {
                content = input.readAllBytes();
            }
            return served(document.get()
                                  .getName(),
                    stream, content);
        } catch (IOException e) {
            LOGGER.error("The public file [{}] of [{}] cannot be read from the document store", LogSanitizer.sanitize(canonical.get()),
                    LogSanitizer.sanitize(project), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                                 .cacheControl(CacheControl.noStore())
                                 .build();
        }
    }

    private Optional<CmisDocument> document(String path) {
        CmisObject object;
        try {
            object = cmsService.getObjectByPath(path);
        } catch (IOException e) {
            // The stores answer a path that holds nothing with an exception, not with an empty result
            LOGGER.debug("No document at the public path [{}]", LogSanitizer.sanitize(path), e);
            return Optional.empty();
        }
        return object instanceof CmisDocument document ? Optional.of(document) : Optional.empty();
    }

    private static ResponseEntity<byte[]> served(String name, CmisContentStream stream, byte[] content) {
        MediaType type = mediaType(stream.getMimeType());
        ContentDisposition.Builder disposition = isShownInline(type) ? ContentDisposition.inline() : ContentDisposition.attachment();
        ResponseEntity.BodyBuilder answer = ResponseEntity.ok()
                                                          .contentType(type)
                                                          .header(HttpHeaders.CONTENT_DISPOSITION,
                                                                  disposition.filename(name, StandardCharsets.UTF_8)
                                                                             .build()
                                                                             .toString())
                                                          .header(CONTENT_TYPE_OPTIONS, NO_SNIFF)
                                                          .eTag(validatorOf(content))
                                                          .cacheControl(CacheControl.maxAge(maxAge())
                                                                                    .cachePublic());
        stream.getLastModified()
              .ifPresent(answer::lastModified);
        return answer.body(content);
    }

    private static ResponseEntity<byte[]> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                             .cacheControl(CacheControl.noStore())
                             .header(CONTENT_TYPE_OPTIONS, NO_SNIFF)
                             .build();
    }

    /**
     * The stored content type. A file stored without one, or with one that does not parse, is served as
     * bytes: guessing a type from the content is what {@code nosniff} rules out.
     */
    private static MediaType mediaType(String stored) {
        if (stored == null || stored.isBlank()) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        try {
            return MediaType.parseMediaType(stored);
        } catch (IllegalArgumentException e) {
            LOGGER.debug("A public file carries the unreadable content type [{}]", LogSanitizer.sanitize(stored), e);
            return MediaType.APPLICATION_OCTET_STREAM;
        }
    }

    /**
     * Whether the browser shows the file in place: a raster image or a PDF. An SVG is a document that
     * runs scripts on this origin when it is opened by itself, so it is a download - an {@code <img>}
     * shows it either way.
     */
    private static boolean isShownInline(MediaType type) {
        boolean rasterImage = "image".equals(type.getType()) && !type.getSubtype()
                                                                     .contains("svg");
        return rasterImage || MediaType.APPLICATION_PDF.equalsTypeAndSubtype(type);
    }

    private static Duration maxAge() {
        return Duration.ofSeconds(Math.max(0, DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS.getIntValue()));
    }

    /** A strong validator: the digest of the content, the same for the same bytes only. */
    private static String validatorOf(byte[] content) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                                         .digest(content);
            return "\"" + Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(digest)
                    + "\"";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }
}
