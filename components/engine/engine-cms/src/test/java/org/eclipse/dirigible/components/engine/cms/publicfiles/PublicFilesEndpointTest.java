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
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.engine.cms.CmisContentStream;
import org.eclipse.dirigible.components.engine.cms.CmisDocument;
import org.eclipse.dirigible.components.engine.cms.CmisFolder;
import org.eclipse.dirigible.components.engine.cms.CmisObjectNotFoundException;
import org.eclipse.dirigible.components.engine.cms.documents.DocumentAccessEvaluator;
import org.eclipse.dirigible.components.engine.cms.service.CmsService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;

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

    private PublicFilesEndpoint cappedEndpoint;

    @BeforeEach
    void setUp() throws IOException {
        PublicFoldersTest.declareNothingElse(repository);
        PublicFoldersTest.declare(repository, "shop", "{\"folders\": [\"/shop/images\", \"/shop/leaflets\"]}");
        when(accessEvaluator.isReadableWithoutRoles(anyString())).thenReturn(true);
        doThrow(new CmisObjectNotFoundException("/a/missing/path")).when(cmsService)
                                                                   .getObjectByPath(anyString());
        mvc = MockMvcBuilders.standaloneSetup(new PublicFilesEndpoint(new PublicFolders(repository), accessEvaluator, cmsService))
                             .build();
    }

    @AfterEach
    void tearDown() {
        Configuration.remove(DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_AGE_SECONDS.getKey());
        Configuration.remove(DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_CONCURRENT_STREAMS.getKey());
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
           .andExpect(header().string(HttpHeaders.ETAG, startsWith("W/\"")))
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
    void anAskAgainForAnUnchangedFileDoesNotReadItsContent() throws Exception {
        UnreadContent content = new UnreadContent();
        store("/shop/images/film.mp4", "film.mp4", "video/mp4", content, MODIFIED, null, -1);
        String etag = "W/\"" + Long.toHexString(MODIFIED.toEpochMilli()) + "\"";

        mvc.perform(get("/public/files/shop/shop/images/film.mp4").header(HttpHeaders.IF_NONE_MATCH, etag))
           .andExpect(status().isNotModified())
           .andExpect(header().string(HttpHeaders.ETAG, etag))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, startsWith("max-age=")))
           .andExpect(content().bytes(new byte[0]));

        assertEquals(0, content.read, "a conditional request is answered from what the store records, not from the bytes");
        assertTrue(content.closed, "the content the store opened is given back");
    }

    @Test
    void aFileLargerThanAnyBufferIsPassedOnAsItIsReadAndNeverHeldWhole() throws Exception {
        long size = 64L * 1024 * 1024;
        GeneratedContent content = new GeneratedContent(size);
        store("/shop/images/film.mp4", "film.mp4", "video/mp4", content, MODIFIED, null, size);
        CountingResponse response = new CountingResponse();

        new PublicFilesEndpoint(new PublicFolders(repository), accessEvaluator, cmsService).file("shop", "/shop/images/film.mp4",
                new MockHttpServletRequest("GET", "/public/files/shop/shop/images/film.mp4"), response);

        assertEquals(size, response.written, "every byte reaches the response");
        assertEquals(String.valueOf(size), response.getHeader(HttpHeaders.CONTENT_LENGTH));
        assertTrue(content.largestRead < size / 64,
                "the content is asked for in pieces, the largest of [" + content.largestRead + "] bytes");
        assertTrue(content.closed);
    }

    @Test
    void theStoresOwnTagOfTheContentIsAStrongValidator() throws Exception {
        store("/shop/images/logo.png", "logo.png", "image/png", new ByteArrayInputStream(LOGO), MODIFIED,
                "\"9b2cf535f27731c974343645a3985328\"", LOGO.length);
        MvcResult first = mvc.perform(get("/public/files/shop/shop/images/logo.png"))
                             .andExpect(status().isOk())
                             .andExpect(header().string(HttpHeaders.ETAG, startsWith("\"")))
                             .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, LOGO.length))
                             .andExpect(content().bytes(LOGO))
                             .andReturn();

        mvc.perform(get("/public/files/shop/shop/images/logo.png").header(HttpHeaders.IF_NONE_MATCH, first.getResponse()
                                                                                                          .getHeader(HttpHeaders.ETAG)))
           .andExpect(status().isNotModified());
    }

    @Test
    void aFileTheStoreRecordsNothingAboutIsServedWithoutAValidator() throws Exception {
        store("/shop/images/logo.png", "logo.png", "image/png", LOGO, null);

        mvc.perform(get("/public/files/shop/shop/images/logo.png").header(HttpHeaders.IF_NONE_MATCH, "\"anything\""))
           .andExpect(status().isOk())
           .andExpect(content().bytes(LOGO))
           .andExpect(header().doesNotExist(HttpHeaders.ETAG))
           .andExpect(header().doesNotExist(HttpHeaders.LAST_MODIFIED));
    }

    @Test
    void aStoreThatFailsWhileTheContentIsReadEndsTheAnswerWithoutAFile() throws Exception {
        InputStream broken = new InputStream() {

            @Override
            public int read() throws IOException {
                throw new IOException("bucket unreachable");
            }
        };
        store("/shop/images/logo.png", "logo.png", "image/png", broken, MODIFIED, null, -1);

        mvc.perform(get("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isInternalServerError())
           .andExpect(content().bytes(new byte[0]))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
           .andExpect(header().doesNotExist(HttpHeaders.ETAG))
           .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION));
    }

    @Test
    void aHeadIsAnsweredWithTheHeadersOfTheFileAndNoneOfItsContent() throws Exception {
        UnreadContent content = new UnreadContent();
        store("/shop/images/logo.png", "logo.png", "image/png", content, MODIFIED, null, 7);

        mvc.perform(head("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isOk())
           .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/png"))
           .andExpect(header().longValue(HttpHeaders.CONTENT_LENGTH, 7))
           .andExpect(header().exists(HttpHeaders.ETAG));

        assertEquals(0, content.read);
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

    @Test
    void aStoreThatCannotSayWhetherTheFileExistsIsA500NotAMiss() throws Exception {
        doThrow(new IOException("bucket unreachable")).when(cmsService)
                                                      .getObjectByPath("/shop/images/logo.png");

        mvc.perform(get("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isInternalServerError())
           .andExpect(content().bytes(new byte[0]))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }

    @Test
    void aStoreThatFailsInItsOwnWayAfterTheFileWasDescribedLeavesNothingACacheMayKeep() throws Exception {
        CmisContentStream stream = stream("image/png", new ByteArrayInputStream(LOGO), MODIFIED, null, -1);
        when(stream.getLength()).thenThrow(new IllegalStateException("bucket unreachable"));
        CmisDocument document = mock(CmisDocument.class);
        when(document.getName()).thenReturn("logo.png");
        when(document.getContentStream()).thenReturn(stream);
        doReturn(document).when(cmsService)
                          .getObjectByPath("/shop/images/logo.png");

        mvc.perform(get("/public/files/shop/shop/images/logo.png"))
           .andExpect(status().isInternalServerError())
           .andExpect(content().bytes(new byte[0]))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
           .andExpect(header().doesNotExist(HttpHeaders.ETAG));
    }

    @Test
    void aContentStreamBeyondTheCapIsAnswered503AtOnceAndTheOnesWithinItAreServed() throws Exception {
        MockMvc capped = cappedAt(2);
        HeldContent first = new HeldContent();
        HeldContent second = new HeldContent();
        store("/shop/images/a.mp4", "a.mp4", "video/mp4", first, MODIFIED, null, -1);
        store("/shop/images/b.mp4", "b.mp4", "video/mp4", second, MODIFIED, null, -1);
        UnreadContent third = new UnreadContent();
        CmisDocument thirdDocument = store("/shop/images/c.mp4", "c.mp4", "video/mp4", third, MODIFIED, null, -1);
        ExecutorService visitors = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> a = visitors.submit(() -> capped.perform(get("/public/files/shop/shop/images/a.mp4"))
                                                              .andReturn());
            Future<MvcResult> b = visitors.submit(() -> capped.perform(get("/public/files/shop/shop/images/b.mp4"))
                                                              .andReturn());
            assertTrue(first.beingRead.await(10, TimeUnit.SECONDS) && second.beingRead.await(10, TimeUnit.SECONDS),
                    "both visitors are reading");

            capped.perform(get("/public/files/shop/shop/images/c.mp4"))
                  .andExpect(status().isServiceUnavailable())
                  .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                  .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                  .andExpect(header().doesNotExist(HttpHeaders.ETAG))
                  .andExpect(header().doesNotExist(HttpHeaders.CONTENT_DISPOSITION))
                  .andExpect(content().bytes(new byte[0]));
            verify(thirdDocument, never()).getContentStream();

            // a conditional request is known to need the content only once the store has answered for it
            capped.perform(get("/public/files/shop/shop/images/c.mp4").header(HttpHeaders.IF_NONE_MATCH, "\"stale\""))
                  .andExpect(status().isServiceUnavailable())
                  .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                  .andExpect(header().doesNotExist(HttpHeaders.ETAG))
                  .andExpect(content().bytes(new byte[0]));
            assertEquals(0, third.read, "the content of the refused answer is not read");
            assertTrue(third.closed, "and what the store opened for it is given back");

            first.release.countDown();
            second.release.countDown();
            assertEquals(200, a.get(10, TimeUnit.SECONDS)
                               .getResponse()
                               .getStatus());
            assertEquals(200, b.get(10, TimeUnit.SECONDS)
                               .getResponse()
                               .getStatus());
        } finally {
            first.release.countDown();
            second.release.countDown();
            visitors.shutdownNow();
        }

        capped.perform(get("/public/files/shop/shop/images/c.mp4"))
              .andExpect(status().isOk());
    }

    @Test
    void anAnswerWithoutContentIsGivenWhileEveryStreamIsTaken() throws Exception {
        MockMvc capped = cappedAt(1);
        HeldContent held = new HeldContent();
        store("/shop/images/a.mp4", "a.mp4", "video/mp4", held, MODIFIED, null, -1);
        store("/shop/images/logo.png", "logo.png", "image/png", LOGO, MODIFIED);
        ExecutorService visitors = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> a = visitors.submit(() -> capped.perform(get("/public/files/shop/shop/images/a.mp4"))
                                                              .andReturn());
            assertTrue(held.beingRead.await(10, TimeUnit.SECONDS), "the visitor is reading");

            String tag = capped.perform(head("/public/files/shop/shop/images/logo.png"))
                               .andExpect(status().isOk())
                               .andReturn()
                               .getResponse()
                               .getHeader(HttpHeaders.ETAG);
            capped.perform(get("/public/files/shop/shop/images/logo.png").header(HttpHeaders.IF_NONE_MATCH, tag))
                  .andExpect(status().isNotModified());
            capped.perform(get("/public/files/shop/shop/images/missing.png"))
                  .andExpect(status().isNotFound());
            capped.perform(get("/public/files/shop/shop/images/logo.png"))
                  .andExpect(status().isServiceUnavailable());

            held.release.countDown();
            assertEquals(200, a.get(10, TimeUnit.SECONDS)
                               .getResponse()
                               .getStatus());
        } finally {
            held.release.countDown();
            visitors.shutdownNow();
        }
    }

    @Test
    void aStreamThatBreaksOffGivesItsPlaceBack() throws Exception {
        MockMvc capped = cappedAt(1);
        InputStream failing = new InputStream() {

            @Override
            public int read() throws IOException {
                throw new IOException("the store went away");
            }
        };
        store("/shop/images/broken.png", "broken.png", "image/png", failing, MODIFIED, null, -1);
        store("/shop/images/logo.png", "logo.png", "image/png", LOGO, MODIFIED);

        for (int attempt = 0; attempt < 3; attempt++) {
            capped.perform(get("/public/files/shop/shop/images/broken.png"))
                  .andExpect(status().isInternalServerError());
        }
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/public/files/shop/shop/images/logo.png");
        assertThrows(IOException.class, () -> cappedEndpoint.file("shop", "/shop/images/logo.png", request, new ClientGoneResponse()));

        capped.perform(get("/public/files/shop/shop/images/logo.png"))
              .andExpect(status().isOk())
              .andExpect(content().bytes(LOGO));
    }

    @Test
    void aCapOfZeroOrLessIsNoCap() throws Exception {
        for (int cap : new int[] {0, -1}) {
            MockMvc uncapped = cappedAt(cap);
            HeldContent held = new HeldContent();
            store("/shop/images/a.mp4", "a.mp4", "video/mp4", held, MODIFIED, null, -1);
            store("/shop/images/logo.png", "logo.png", "image/png", LOGO, MODIFIED);
            ExecutorService visitors = Executors.newSingleThreadExecutor();
            try {
                Future<MvcResult> a = visitors.submit(() -> uncapped.perform(get("/public/files/shop/shop/images/a.mp4"))
                                                                    .andReturn());
                assertTrue(held.beingRead.await(10, TimeUnit.SECONDS), "the visitor is reading");

                uncapped.perform(get("/public/files/shop/shop/images/logo.png"))
                        .andExpect(status().isOk());

                held.release.countDown();
                assertEquals(200, a.get(10, TimeUnit.SECONDS)
                                   .getResponse()
                                   .getStatus());
            } finally {
                held.release.countDown();
                visitors.shutdownNow();
            }
        }
    }

    /** The endpoint as it is built when the cap on concurrent content streams is the given one. */
    private MockMvc cappedAt(int streams) {
        Configuration.set(DirigibleConfig.DOCUMENTS_PUBLIC_FILES_MAX_CONCURRENT_STREAMS.getKey(), String.valueOf(streams));
        cappedEndpoint = endpoint();
        return MockMvcBuilders.standaloneSetup(cappedEndpoint)
                              .build();
    }

    private PublicFilesEndpoint endpoint() {
        return new PublicFilesEndpoint(new PublicFolders(repository), accessEvaluator, cmsService);
    }

    private void assertMiss(String url) throws Exception {
        mvc.perform(get(url))
           .andExpect(status().isNotFound())
           .andExpect(content().bytes(new byte[0]))
           .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"));
    }

    /** A file of the internal store: its content, the time it was changed, no length and no tag. */
    private void store(String path, String name, String type, byte[] bytes, Instant modified) throws IOException {
        CmisDocument document = mock(CmisDocument.class);
        when(document.getName()).thenReturn(name);
        when(document.getContentStream()).thenAnswer(invocation -> stream(type, new ByteArrayInputStream(bytes), modified, null, -1));
        doReturn(document).when(cmsService)
                          .getObjectByPath(path);
    }

    private CmisDocument store(String path, String name, String type, InputStream content, Instant modified, String tag, long length)
            throws IOException {
        CmisDocument document = mock(CmisDocument.class);
        when(document.getName()).thenReturn(name);
        when(document.getContentStream()).thenAnswer(invocation -> stream(type, content, modified, tag, length));
        doReturn(document).when(cmsService)
                          .getObjectByPath(path);
        return document;
    }

    private static CmisContentStream stream(String type, InputStream input, Instant modified, String tag, long length) {
        CmisContentStream stream = mock(CmisContentStream.class);
        when(stream.getMimeType()).thenReturn(type);
        when(stream.getInputStream()).thenReturn(input);
        when(stream.getLength()).thenReturn(length);
        when(stream.getLastModified()).thenReturn(Optional.ofNullable(modified));
        when(stream.getContentTag()).thenReturn(Optional.ofNullable(tag));
        return stream;
    }

    /** Content that counts what is read of it. */
    private static class UnreadContent extends InputStream {

        int read;

        boolean closed;

        @Override
        public int read() {
            read++;
            return -1;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /**
     * Content whose reader waits, as the store does for a visitor on a slow line, until it is released.
     */
    private static final class HeldContent extends InputStream {

        final CountDownLatch beingRead = new CountDownLatch(1);

        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public int read() throws IOException {
            beingRead.countDown();
            try {
                if (!release.await(30, TimeUnit.SECONDS)) {
                    throw new IOException("the content was never released");
                }
            } catch (InterruptedException e) {
                Thread.currentThread()
                      .interrupt();
                throw new IOException(e);
            }
            return -1;
        }
    }

    /** A response whose visitor has gone: nothing can be written to it. */
    private static final class ClientGoneResponse extends MockHttpServletResponse {

        @Override
        public ServletOutputStream getOutputStream() {
            return new ServletOutputStream() {

                @Override
                public void write(int value) throws IOException {
                    setCommitted(true);
                    throw new IOException("Broken pipe");
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener listener) {
                    throw new UnsupportedOperationException("the endpoint writes on the request's thread");
                }
            };
        }
    }

    /** Content of a given size that exists nowhere, and remembers the largest piece asked of it. */
    private static final class GeneratedContent extends InputStream {

        private long left;

        int largestRead;

        boolean closed;

        GeneratedContent(long size) {
            left = size;
        }

        @Override
        public int read() {
            if (left == 0) {
                return -1;
            }
            left--;
            return 0;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) {
            if (left == 0) {
                return -1;
            }
            int given = (int) Math.min(length, left);
            largestRead = Math.max(largestRead, given);
            left -= given;
            return given;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** A response that counts the bytes written to it and keeps none. */
    private static final class CountingResponse extends MockHttpServletResponse {

        long written;

        @Override
        public ServletOutputStream getOutputStream() {
            return new ServletOutputStream() {

                @Override
                public void write(int value) {
                    written++;
                }

                @Override
                public void write(byte[] buffer, int offset, int length) {
                    written += length;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setWriteListener(WriteListener listener) {
                    throw new UnsupportedOperationException("the endpoint writes on the request's thread");
                }
            };
        }
    }

    private static String httpDate(Instant instant) {
        return DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
                                .format(ZonedDateTime.ofInstant(instant, ZoneOffset.UTC));
    }
}
