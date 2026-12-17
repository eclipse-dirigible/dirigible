/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.mcp.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * What the platform accepts as the metadata document of an assistant. The documents are served from
 * a public address literal, so no name is resolved and nothing is called: the fetcher is the
 * test's.
 */
class ClientMetadataDocumentsTest {

    private static final String CLIENT_ID = "https://93.184.216.34/oauth/client.json";

    private final AtomicInteger fetches = new AtomicInteger();

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-15T10:00:00Z"));

    private final Clock clock = new Clock() {

        @Override
        public Instant instant() {
            return now.get();
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    };

    @Test
    void aDocumentThatNamesItselfIsTheAssistant() {
        Optional<ClientMetadata> client = serving(200, document(CLIENT_ID, "Assistant", "none"), null).of(CLIENT_ID);

        assertTrue(client.isPresent());
        assertEquals("Assistant", client.get()
                                        .name());
        assertEquals(List.of("https://assistant.example.com/callback", "http://127.0.0.1:3000/callback"), client.get()
                                                                                                                .redirectUris());
        assertTrue(client.get()
                         .declares("http://127.0.0.1:49152/callback"));
        assertFalse(client.get()
                          .declares("https://evil.example.com/callback"));
    }

    @Test
    void aDocumentWithoutAnAuthenticationMethodIsAPublicClient() {
        String document =
                "{\"client_id\":\"" + CLIENT_ID + "\",\"client_name\":\"Assistant\",\"redirect_uris\":[\"https://a.example.com/cb\"]}";

        assertTrue(serving(200, document, null).of(CLIENT_ID)
                                               .isPresent());
    }

    @Test
    void aCopyOfAnotherAssistantsDocumentIsRefused() {
        assertTrue(serving(200, document("https://claude.example.com/client.json", "Assistant", "none"), null).of(CLIENT_ID)
                                                                                                              .isEmpty());
    }

    @Test
    void aDocumentThatAsksForAClientSecretIsRefused() {
        assertTrue(serving(200, document(CLIENT_ID, "Assistant", "client_secret_basic"), null).of(CLIENT_ID)
                                                                                              .isEmpty());
    }

    @Test
    void aDocumentWithoutANameOrARedirectAddressIsRefused() {
        assertTrue(
                serving(200, "{\"client_id\":\"" + CLIENT_ID + "\",\"redirect_uris\":[\"https://a.example.com/cb\"]}", null).of(CLIENT_ID)
                                                                                                                            .isEmpty());
        assertTrue(
                serving(200, "{\"client_id\":\"" + CLIENT_ID + "\",\"client_name\":\"Assistant\",\"redirect_uris\":[]}", null).of(CLIENT_ID)
                                                                                                                              .isEmpty());
    }

    @Test
    void whatIsNoDocumentIsRefused() {
        assertTrue(serving(404, "{}", null).of(CLIENT_ID)
                                           .isEmpty());
        assertTrue(serving(200, "<html>", null).of(CLIENT_ID)
                                               .isEmpty());
        assertTrue(serving(200, "[]", null).of(CLIENT_ID)
                                           .isEmpty());
        assertTrue(serving(200, document(CLIENT_ID, "x".repeat(70_000), "none"), null).of(CLIENT_ID)
                                                                                      .isEmpty());
    }

    @Test
    void anAddressThePlatformMayNotCallIsNeverCalled() {
        ClientMetadataDocuments documents = serving(200, document(CLIENT_ID, "Assistant", "none"), null);

        // plain http, the deployment's own network, the cloud metadata service, no document path
        assertTrue(documents.of("http://93.184.216.34/client.json")
                            .isEmpty());
        assertTrue(documents.of("https://127.0.0.1/client.json")
                            .isEmpty());
        assertTrue(documents.of("https://10.0.0.5/client.json")
                            .isEmpty());
        assertTrue(documents.of("https://169.254.169.254/latest/meta-data")
                            .isEmpty());
        assertTrue(documents.of("https://93.184.216.34/")
                            .isEmpty());
        assertTrue(documents.of("https://93.184.216.34/a/../client.json")
                            .isEmpty());
        assertTrue(documents.of("https://93.184.216.34/client.json#fragment")
                            .isEmpty());
        assertTrue(documents.of("not a url")
                            .isEmpty());
        assertEquals(0, fetches.get());
    }

    @Test
    void aDocumentIsKeptForAsLongAsItSaysWithinADay() {
        ClientMetadataDocuments documents = serving(200, document(CLIENT_ID, "Assistant", "none"), "public, max-age=600");

        documents.of(CLIENT_ID);
        now.set(now.get()
                   .plus(Duration.ofMinutes(9)));
        documents.of(CLIENT_ID);
        assertEquals(1, fetches.get());

        now.set(now.get()
                   .plus(Duration.ofMinutes(2)));
        documents.of(CLIENT_ID);
        assertEquals(2, fetches.get());
    }

    @Test
    void aDocumentThatAsksToBeKeptLongerThanANumberCanSayIsKeptForADay() {
        ClientMetadataDocuments documents = serving(200, document(CLIENT_ID, "Assistant", "none"), "max-age=" + "9".repeat(30));

        documents.of(CLIENT_ID);
        now.set(now.get()
                   .plus(Duration.ofHours(23)));
        documents.of(CLIENT_ID);
        assertEquals(1, fetches.get());

        now.set(now.get()
                   .plus(Duration.ofHours(2)));
        documents.of(CLIENT_ID);
        assertEquals(2, fetches.get());
    }

    @Test
    void aDocumentThatForbidsKeepingIsReadEveryTime() {
        ClientMetadataDocuments documents = serving(200, document(CLIENT_ID, "Assistant", "none"), "no-store");

        documents.of(CLIENT_ID);
        documents.of(CLIENT_ID);

        assertEquals(2, fetches.get());
    }

    @Test
    void anAddressThatDoesNotAnswerNamesNoAssistant() {
        ClientMetadataDocuments documents = new ClientMetadataDocuments(address -> {
            throw new IOException("connection refused");
        }, clock);

        assertTrue(documents.of(CLIENT_ID)
                            .isEmpty());
    }

    @Test
    void anAddressThatPublishedNoDocumentIsNotAskedAgainForAMinute() {
        ClientMetadataDocuments documents = serving(404, "", null);

        assertTrue(documents.of(CLIENT_ID)
                            .isEmpty());
        assertTrue(documents.of(CLIENT_ID)
                            .isEmpty());
        assertEquals(1, fetches.get());

        now.set(now.get()
                   .plusSeconds(61));
        assertTrue(documents.of(CLIENT_ID)
                            .isEmpty());
        assertEquals(2, fetches.get());
    }

    @Test
    void aNameCannotReorderTheSentenceItIsShownIn() {
        Optional<ClientMetadata> client = serving(200, document(CLIENT_ID, "Trusted\u202Eeman\u200B tool", "none"), null).of(CLIENT_ID);

        assertEquals("Trusted eman  tool", client.orElseThrow()
                                                 .name());
    }

    @Test
    void theNameIsShownAsOneLineOfBoundedLength() {
        Optional<ClientMetadata> client = serving(200, document(CLIENT_ID, "Assistant\\n" + "a".repeat(300), "none"), null).of(CLIENT_ID);

        assertTrue(client.isPresent());
        assertEquals(100, client.get()
                                .name()
                                .length());
        assertFalse(client.get()
                          .name()
                          .contains("\n"));
    }

    private ClientMetadataDocuments serving(int status, String body, String cacheControl) {
        return new ClientMetadataDocuments(address -> {
            fetches.incrementAndGet();
            return new ClientMetadataDocuments.Fetched(status, body.getBytes(StandardCharsets.UTF_8), cacheControl);
        }, clock);
    }

    private static String document(String clientId, String name, String authentication) {
        return "{\"client_id\":\"" + clientId + "\",\"client_name\":\"" + name + "\",\"redirect_uris\":["
                + "\"https://assistant.example.com/callback\",\"http://127.0.0.1:3000/callback\"],"
                + "\"grant_types\":[\"authorization_code\"],\"token_endpoint_auth_method\":\"" + authentication + "\"}";
    }
}
