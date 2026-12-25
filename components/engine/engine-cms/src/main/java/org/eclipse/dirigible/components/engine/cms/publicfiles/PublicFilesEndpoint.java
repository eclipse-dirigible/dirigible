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
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.Semaphore;

import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.engine.cms.CmisContentStream;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisObject;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentAccessEvaluator;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.ServletWebRequest;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The tenant's files a public site shows - a logo, a product photo, a leaflet:
 * {@code GET|HEAD /public/files/<project>/<path>}, answered without a user (#9266).
 *
 * <p>
 * {@code <path>} is a path of the document store of the tenant the request resolves to, and only a
 * document under a folder the project declares public ({@link PublicFolders}) is served - and of
 * those only one that its access grants let a visitor without any role read, because a shared cache
 * hands the answer to everybody. Everything else, a folder, another tenant's document and a missing
 * one alike, is a 404 with no body, so a miss tells nothing about what exists. A store that cannot
 * be asked is a 500, never a 404 a cache would take for the file being gone.
 *
 * <p>
 * A file is served with its stored content type, never a guessed one, and {@code nosniff}; inline
 * only when it is a raster image or a PDF, as a download otherwise. {@code Cache-Control: public}
 * with {@link DirigibleConfig#DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS} lets a CDN hold the file. No
 * cookie is set and no session read.
 *
 * <p>
 * <b>The content is never held in memory, and a conditional request does not read it.</b> Anybody
 * may ask, for a file of any size, so the validators come from what the store records about the
 * content - its entity tag where it keeps one (a strong {@code ETag}), else the time it was last
 * changed (a weak {@code ETag}, with {@code Last-Modified}) - and an unchanged file is answered 304
 * before a byte of it is read. Otherwise the content goes from the store to the response as it is
 * read. A store that records neither serves the file without a validator.
 *
 * <p>
 * <b>Only so many files are on their way at one time.</b> A file being sent holds a connection of
 * the store for as long as its visitor takes to read it, and anybody may ask, slowly. Beyond
 * {@link DirigibleConfig#DOCUMENTS_PUBLIC_FILES_MAX_CONCURRENT_STREAMS} a request for content is
 * answered 503 with {@code Retry-After} at once - it never waits for a place, which would hold a
 * request thread instead - and, when it is a plain {@code GET}, before the store is asked for the
 * content. An answer without content takes no place.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_PUBLIC + "files")
class PublicFilesEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(PublicFilesEndpoint.class);

    private static final String CONTENT_TYPE_OPTIONS = "X-Content-Type-Options";

    private static final String NO_SNIFF = "nosniff";

    /**
     * How long a visitor refused for want of a place is told to wait: one is free as soon as a file is
     * sent.
     */
    private static final String RETRY_AFTER_SECONDS = "1";

    private final PublicFolders publicFolders;

    private final DocumentAccessEvaluator accessEvaluator;

    private final CmsService cmsService;

    /** The places for files on their way to visitors; null when their number is not capped. */
    private final Semaphore streams;

    PublicFilesEndpoint(PublicFolders publicFolders, DocumentAccessEvaluator accessEvaluator, CmsService cmsService) {
        this.publicFolders = publicFolders;
        this.accessEvaluator = accessEvaluator;
        this.cmsService = cmsService;
        int cap = DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_CONCURRENT_STREAMS.getIntValue();
        this.streams = cap > 0 ? new Semaphore(cap) : null;
    }

    /**
     * Serves a public file of a project's site: the file, 304 when the caller holds it already, 404
     * when it is not a public file of the project, 503 when as many files as may be are on their way
     * already, 500 when the store cannot be read.
     *
     * @param project the project that declares the file's folder public
     * @param path the file's path in the tenant's document store
     * @param request the request
     * @param response the response the file is written to
     * @throws IOException when the content stops coming, or going, after the answer has begun
     */
    @GetMapping("/{project}/{*path}")
    void file(@PathVariable("project") String project, @PathVariable("path") String path, HttpServletRequest request,
            HttpServletResponse response) throws IOException {
        Optional<String> canonical = PublicPaths.canonical(path);
        if (!PublicPaths.isPlainSegment(project) || canonical.isEmpty() || !publicFolders.covers(project, canonical.get())
                || !accessEvaluator.isReadableWithoutRoles(canonical.get())) {
            refuse(response, HttpStatus.NOT_FOUND);
            return;
        }
        boolean streaming = false;
        try {
            Optional<CmisDocument> document = document(canonical.get());
            if (document.isEmpty()) {
                refuse(response, HttpStatus.NOT_FOUND);
                return;
            }
            if (isCertainToCarryContent(request)) {
                // before the store is asked for the content: a request beyond the cap takes no connection at all
                streaming = takePlace();
                if (!streaming) {
                    busy(response);
                    return;
                }
            }
            CmisContentStream stream = document.get()
                                               .getContentStream();
            try (InputStream content = stream.getInputStream()) {
                describe(response, document.get()
                                           .getName(),
                        stream);
                long lastModified = stream.getLastModified()
                                          .map(Instant::toEpochMilli)
                                          .orElse(-1L);
                if (new ServletWebRequest(request, response).checkNotModified(validatorOf(stream), lastModified)) {
                    return;
                }
                if (stream.getLength() >= 0) {
                    response.setContentLengthLong(stream.getLength());
                }
                if (HttpMethod.HEAD.matches(request.getMethod())) {
                    return;
                }
                if (!streaming) {
                    // a conditional request that turned out to need the content after all
                    streaming = takePlace();
                    if (!streaming) {
                        busy(response);
                        return;
                    }
                }
                content.transferTo(response.getOutputStream());
            }
        } catch (IOException | RuntimeException e) {
            if (response.isCommitted()) {
                // a part is sent: the connection is broken off, so the part is not taken for the file
                throw e;
            }
            LOGGER.error("The public file [{}] of [{}] cannot be read from the document store", LogSanitizer.sanitize(canonical.get()),
                    LogSanitizer.sanitize(project), e);
            response.reset();
            refuse(response, HttpStatus.INTERNAL_SERVER_ERROR);
        } finally {
            // after the content is closed, however the answer ended: the store's connection is back by now
            if (streaming && streams != null) {
                streams.release();
            }
        }
    }

    /**
     * Whether the request can only be answered with the file's content, if the file is there: a
     * {@code GET} without a condition. A {@code HEAD} never carries content, and a conditional request
     * only when the store's record of the file says the caller's copy is stale.
     */
    private static boolean isCertainToCarryContent(HttpServletRequest request) {
        return HttpMethod.GET.matches(request.getMethod()) && request.getHeader(HttpHeaders.IF_NONE_MATCH) == null
                && request.getHeader(HttpHeaders.IF_MODIFIED_SINCE) == null && request.getHeader(HttpHeaders.IF_MATCH) == null
                && request.getHeader(HttpHeaders.IF_UNMODIFIED_SINCE) == null;
    }

    /** Takes a place for a file on its way, if one is free; never waits for one. */
    private boolean takePlace() {
        return streams == null || streams.tryAcquire();
    }

    /** The answer when every place is taken: nothing of the file, and when to ask again. */
    private static void busy(HttpServletResponse response) {
        response.reset();
        refuse(response, HttpStatus.SERVICE_UNAVAILABLE);
        response.setHeader(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS);
    }

    /**
     * The document at a path, if the path holds one.
     *
     * @throws IOException when the store could not be asked - which is not the answer that nothing is
     *         there
     */
    private Optional<CmisDocument> document(String path) throws IOException {
        CmisObject object;
        try {
            object = cmsService.getObjectByPath(path);
        } catch (CmisObjectNotFoundException e) {
            // The stores answer a path that holds nothing with this exception, not with an empty result
            LOGGER.debug("No document at the public path [{}]", LogSanitizer.sanitize(path), e);
            return Optional.empty();
        }
        return object instanceof CmisDocument document ? Optional.of(document) : Optional.empty();
    }

    /** The headers of a file, whether its content follows or not. */
    private static void describe(HttpServletResponse response, String name, CmisContentStream stream) {
        MediaType type = mediaType(stream.getMimeType());
        ContentDisposition.Builder disposition = isShownInline(type) ? ContentDisposition.inline() : ContentDisposition.attachment();
        response.setStatus(HttpStatus.OK.value());
        response.setContentType(type.toString());
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(name, StandardCharsets.UTF_8)
                                                                       .build()
                                                                       .toString());
        response.setHeader(CONTENT_TYPE_OPTIONS, NO_SNIFF);
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.maxAge(maxAge())
                                                                  .cachePublic()
                                                                  .getHeaderValue());
    }

    /** An answer without a file: no body, and nothing a cache may keep. */
    private static void refuse(HttpServletResponse response, HttpStatus status) {
        response.setStatus(status.value());
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore()
                                                                  .getHeaderValue());
        response.setHeader(CONTENT_TYPE_OPTIONS, NO_SNIFF);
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

    /**
     * The validator of the stored content, from what the store records about it and never from the
     * content: strong when the store keeps an entity tag, which changes with the bytes; weak when only
     * the time of the last change is known, which two changes within one tick of the store's clock
     * share. Null when the store records neither.
     */
    private static String validatorOf(CmisContentStream stream) {
        Optional<String> tag = stream.getContentTag();
        if (tag.isPresent()) {
            return "\"" + Base64.getUrlEncoder()
                                .withoutPadding()
                                .encodeToString(tag.get()
                                                   .getBytes(StandardCharsets.UTF_8))
                    + "\"";
        }
        return stream.getLastModified()
                     .map(modified -> "W/\"" + Long.toHexString(modified.toEpochMilli())
                             + (stream.getLength() >= 0 ? "-" + Long.toHexString(stream.getLength()) : "") + "\"")
                     .orElse(null);
    }
}
