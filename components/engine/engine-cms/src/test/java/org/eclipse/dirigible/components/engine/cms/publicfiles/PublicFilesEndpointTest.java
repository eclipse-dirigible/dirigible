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

import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.engine.cms.CmisContentStream;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentAccessEvaluator;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * The public route of a site's tenant files (#9266), through Spring MVC: what is served, with which
 * headers, and that everything else answers the same empty 404.
 */
class PublicFilesEndpointTest {

    private static final byte[] LOGO = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    private static final Instant MODIFIED = Instant.parse("2026-12-01T10:15:30Z");

    private final IRepository repository = mock(IRepository.class);

    private final DocumentAccessEvaluator accessEvaluator = mock(DocumentAccessEvaluator.class);

    private final CmsService cmsService = mock(CmsService.class);

    private MockMvc mvc;

    @BeforeEach
    void setUp() throws IOException {
        PublicFoldersTest.declareNothingElse(repository);
        PublicFoldersTest.declare(repository, "shop", "{\"folders\": [\"/shop/images\", \"/shop/leaflets\"]}");
        when(accessEvaluator.isReadableWithoutRoles(anyString())).thenReturn(true);
        doThrow(new IOException("Object does not exist")).when(cmsService)
                                                         .getObjectByPath(anyString());
        mvc = MockMvcBuilders.standaloneSetup(new PublicFilesEndpoint(new PublicFolders(repository), accessEvaluator, cmsService))
                             .build();
    }

    @AfterEach
    void tearDown() {
        Configuration.remove(DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS.getKey());
    }

    @Test
    void aFileUnderAPublicFolderIsServedWithItsStoredTypeAndCacheableHeaders() throws Exception {
        store("/shop/images/logo.png", "logo.png", "image/png", LOGO, MODIFIED);
        Configuration.set(DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS.getKey(), "600");

        mvc.perform(get("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isOk())
           .andExpect(content().bytes(LOGO))
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
           .andExpect(header().string("X-Content-Type-Options", "nosniff"))
           .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("inline")))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=600, public"))
           .andExpect(header().string(HttpHeaders.ETAG, startsWith("\"")))
           .andExpect(header().string(HttpHeaders.LAST_MODIFIED, httpDate(MODIFIED)))
           .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    @Test
    void aPdfIsShownInlineAndAnythingElseIsADownload() throws Exception {
        store("/shop/leaflets/spring.pdf", "spring.pdf", "application/pdf", "%PDF-1.7".getBytes(StandardCharsets.US_ASCII), null);
        store("/shop/leaflets/badge.svg", "badge.svg", "image/svg+xml", "<svg/>".getBytes(StandardCharsets.US_ASCII), null);
        store("/shop/leaflets/prices.html", "prices.html", "text/html", "<p>".getBytes(StandardCharsets.US_ASCII), null);

        mvc.perform(get("/public/files/shop/shop/leaflets/spring.pdf"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("inline")))
           .andExpect(header().doesNotExist(HttpHeaders.LAST_MODIFIED));
        mvc.perform(get("/public/files/shop/shop/leaflets/badge.svg"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/svg+xml"))
           .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("attachment")));
        mvc.perform(get("/public/files/shop/shop/leaflets/prices.html"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, startsWith("text/html")))
           .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("attachment")));
    }

    @Test
    void aFileStoredWithoutATypeIsServedAsBytesNeverAsAGuess() throws Exception {
        store("/shop/images/logo", "logo", null, LOGO, null);

        mvc.perform(get("/public/files/shop/shop/images/logo"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/octet-stream"))
           .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, startsWith("attachment")));
    }

    @Test
    void anAskAgainForAnUnchangedFileIsAnswered304() throws Exception {
        store("/shop/images/logo.png", "logo.png", "image/png", LOGO, MODIFIED);
        MvcResult first = mvc.perform(get("/public/files/shop/shop/images/logo.png"))
                             .andExpect(status().isOk())
                             .andReturn();
        String etag = first.getResponse()
                           .getHeader(HttpHeaders.ETAG);

        mvc.perform(get("/public/files/shop/shop/images/logo.png").header(HttpHeaders.IF_NONE_MATCH, etag))
           .andExpect(status().isNotModified())
           .andExpect(content().bytes(new byte[0]));
        mvc.perform(get("/public/files/shop/shop/images/logo.png").header(HttpHeaders.IF_MODIFIED_SINCE, httpDate(MODIFIED)))
           .andExpect(status().isNotModified());
        mvc.perform(get("/public/files/shop/shop/images/logo.png").header(HttpHeaders.IF_NONE_MATCH, "\"another\""))
           .andExpect(status().isOk());
    }

    @Test
    void aHeadIsAnsweredWithTheHeadersOfTheFile() throws Exception {
        store("/shop/images/logo.png", "logo.png", "image/png", LOGO, MODIFIED);

        mvc.perform(head("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
           .andExpect(header().exists(HttpHeaders.ETAG));
    }

    @Test
    void aFileOutsideEveryPublicFolderIsNotFoundAndNeverRead() throws Exception {
        store("/shop/invoices/1.pdf", "1.pdf", "application/pdf", "%PDF".getBytes(StandardCharsets.US_ASCII), null);

        assertMiss("/public/files/shop/shop/invoices/1.pdf");
        assertMiss("/public/files/other/shop/images/logo.png");
        verify(cmsService, never()).getObjectByPath("/shop/invoices/1.pdf");
    }

    @Test
    void aPathThatWouldClimbOutOfAPublicFolderIsNotFound() throws Exception {
        store("/shop/invoices/1.pdf", "1.pdf", "application/pdf", "%PDF".getBytes(StandardCharsets.US_ASCII), null);

        assertMiss("/public/files/shop/shop/images/../invoices/1.pdf");
        assertMiss("/public/files/shop/shop/images/%2E%2E/invoices/1.pdf");
        assertMiss("/public/files/shop/shop/images/..%2Finvoices%2F1.pdf");
        assertMiss("/public/files/%2E%2E/shop/images/logo.png");
        verify(cmsService, never()).getObjectByPath("/shop/invoices/1.pdf");
    }

    @Test
    void aFileItsGrantsKeepFromAVisitorWithoutRolesIsNotFound() throws Exception {
        store("/shop/images/staff.png", "staff.png", "image/png", LOGO, null);
        when(accessEvaluator.isReadableWithoutRoles("/shop/images/staff.png")).thenReturn(false);

        assertMiss("/public/files/shop/shop/images/staff.png");
        verify(cmsService, never()).getObjectByPath("/shop/images/staff.png");
    }

    @Test
    void aMissingFileAndAFolderAreNotFound() throws Exception {
        doReturn(mock(CmisFolder.class)).when(cmsService)
                                        .getObjectByPath("/shop/images/sub");

        assertMiss("/public/files/shop/shop/images/missing.png");
        assertMiss("/public/files/shop/shop/images/sub");
        assertMiss("/public/files/shop/shop/images");
        assertMiss("/public/files/shop/");
    }

    @Test
    void aStoreThatFailsToReadIsA500WithoutItsText() throws Exception {
        CmisDocument document = mock(CmisDocument.class);
        when(document.getContentStream()).thenThrow(new IOException("bucket unreachable"));
        doReturn(document).when(cmsService)
                          .getObjectByPath("/shop/images/logo.png");

        mvc.perform(get("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isInternalServerError())
           .andExpect(content().bytes(new byte[0]))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }

    private void assertMiss(String url) throws Exception {
        mvc.perform(get(url))
           .andExpect(status().isNotFound())
           .andExpect(content().bytes(new byte[0]))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }

    private void store(String path, String name, String type, byte[] bytes, Instant modified) throws IOException {
        CmisDocument document = mock(CmisDocument.class);
        when(document.getName()).thenReturn(name);
        when(document.getContentStream()).thenAnswer(invocation -> stream(type, bytes, modified));
        doReturn(document).when(cmsService)
                          .getObjectByPath(path);
    }

    private static CmisContentStream stream(String type, byte[] bytes, Instant modified) {
        CmisContentStream stream = mock(CmisContentStream.class);
        InputStream input = new ByteArrayInputStream(bytes);
        when(stream.getMimeType()).thenReturn(type);
        when(stream.getInputStream()).thenReturn(input);
        when(stream.getLastModified()).thenReturn(Optional.ofNullable(modified));
        return stream;
    }

    private static String httpDate(Instant instant) {
        return DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
                                .format(ZonedDateTime.ofInstant(instant, ZoneOffset.UTC));
    }
}
