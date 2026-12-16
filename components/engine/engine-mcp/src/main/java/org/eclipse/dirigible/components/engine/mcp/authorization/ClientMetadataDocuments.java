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

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.dirigible.components.base.http.OutboundUrlGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the metadata document an assistant identifies itself by (OAuth Client ID Metadata
 * Documents): the client identifier is an https address, and what is published there says what the
 * assistant is called and where it may be answered.
 *
 * <p>
 * The address is named by whoever starts an authorization, so it is called as any address a
 * stranger names: never inside the deployment's own network ({@link OutboundUrlGuard}), without
 * following a redirect, within seconds and up to a size no honest document reaches. A document is
 * kept for as long as its {@code Cache-Control} allows, within bounds, so a person's every consent
 * does not call the assistant's publisher; a failure is not kept.
 */
@Component
class ClientMetadataDocuments {

    private static final Logger LOGGER = LoggerFactory.getLogger(ClientMetadataDocuments.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    /** How long a whole exchange may take, its body included. */
    private static final Duration DEADLINE = Duration.ofSeconds(10);

    /** How long an address that published no document of an assistant is not asked again. */
    private static final Duration REFUSAL_KEPT = Duration.ofMinutes(1);

    private static final int MAX_BYTES = 64 * 1024;

    private static final int MAX_NAME_LENGTH = 100;

    private static final Duration DEFAULT_KEPT = Duration.ofMinutes(5);

    private static final Duration LONGEST_KEPT = Duration.ofHours(24);

    private static final long MAX_DOCUMENTS = 500;

    private static final Pattern MAX_AGE = Pattern.compile("(?i)(?:^|[,\\s])max-age\\s*=\\s*(\\d+)");

    private static final Pattern NOT_KEPT = Pattern.compile("(?i)(?:^|[,\\s])(no-store|no-cache)(?:$|[,\\s])");

    private static final String PUBLIC_CLIENT = "none";

    /** Calls an address and answers what was published there. */
    @FunctionalInterface
    interface Fetcher {

        /**
         * Fetches a document.
         *
         * @param address the address
         * @return the answer
         * @throws IOException when the address does not answer
         * @throws InterruptedException when the wait was interrupted
         */
        Fetched fetch(URI address) throws IOException, InterruptedException;
    }

    /** What an address answered. */
    record Fetched(int status, byte[] body, String cacheControl) {
    }

    private record Kept(Optional<ClientMetadata> metadata, Instant until) {
    }

    private final Cache<String, Kept> documents = Caffeine.newBuilder()
                                                          .maximumSize(MAX_DOCUMENTS)
                                                          .expireAfterWrite(LONGEST_KEPT)
                                                          .build();

    private final Fetcher fetcher;

    private final Clock clock;

    ClientMetadataDocuments() {
        this(ClientMetadataDocuments::fetch, Clock.systemUTC());
    }

    ClientMetadataDocuments(Fetcher fetcher, Clock clock) {
        this.fetcher = fetcher;
        this.clock = clock;
    }

    /**
     * The assistant a client identifier names.
     *
     * @param clientId the client identifier of an authorization request
     * @return the assistant, empty when the identifier is no address the platform may call or what is
     *         published there is no metadata document of that assistant
     */
    Optional<ClientMetadata> of(String clientId) {
        Optional<String> problem = problemOf(clientId);
        if (problem.isPresent()) {
            LOGGER.info("Refused a client identifier: it {}.", problem.get());
            return Optional.empty();
        }
        Instant now = clock.instant();
        Kept kept = documents.getIfPresent(clientId);
        if (kept != null && kept.until()
                                .isAfter(now)) {
            return kept.metadata();
        }
        Fetched fetched;
        try {
            fetched = fetcher.fetch(URI.create(clientId));
        } catch (IOException e) {
            LOGGER.info("The client metadata document of an assistant could not be read.", e);
            return refused(clientId, now);
        } catch (InterruptedException e) {
            Thread.currentThread()
                  .interrupt();
            return Optional.empty();
        }
        Optional<ClientMetadata> metadata = parse(clientId, fetched);
        if (metadata.isEmpty()) {
            return refused(clientId, now);
        }
        Duration keep = keptFor(fetched.cacheControl());
        if (keep.isZero()) {
            documents.invalidate(clientId);
        } else {
            documents.put(clientId, new Kept(metadata, now.plus(keep)));
        }
        return metadata;
    }

    /**
     * Remembers for a short while that an address published nothing usable, so a request repeated with
     * it does not make the platform call that address again each time.
     */
    private Optional<ClientMetadata> refused(String clientId, Instant now) {
        documents.put(clientId, new Kept(Optional.empty(), now.plus(REFUSAL_KEPT)));
        return Optional.empty();
    }

    /** Why a client identifier is no address of a metadata document the platform may call. */
    private static Optional<String> problemOf(String clientId) {
        Optional<String> unsafe = OutboundUrlGuard.problem(clientId, McpOAuth.loopbackClientsAllowed());
        if (unsafe.isPresent()) {
            return unsafe;
        }
        URI uri;
        try {
            uri = new URI(clientId);
        } catch (URISyntaxException e) {
            return Optional.of("is not a valid URL");
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty() || "/".equals(path)) {
            return Optional.of("names no document: it has no path");
        }
        if (uri.getRawFragment() != null) {
            return Optional.of("carries a fragment");
        }
        for (String segment : path.split("/")) {
            if (".".equals(segment) || "..".equals(segment)) {
                return Optional.of("carries a dot segment");
            }
        }
        return Optional.empty();
    }

    private static Optional<ClientMetadata> parse(String clientId, Fetched fetched) {
        if (fetched.status() != 200) {
            LOGGER.info("The client metadata document of an assistant was answered with status [{}].", fetched.status());
            return Optional.empty();
        }
        if (fetched.body().length > MAX_BYTES) {
            LOGGER.info("The client metadata document of an assistant is longer than [{}] bytes.", MAX_BYTES);
            return Optional.empty();
        }
        JsonNode document;
        try {
            document = JSON.readTree(fetched.body());
        } catch (JacksonException e) {
            LOGGER.info("The client metadata document of an assistant is not JSON.", e);
            return Optional.empty();
        }
        if (document == null || !document.isObject()) {
            LOGGER.info("The client metadata document of an assistant is not a JSON object.");
            return Optional.empty();
        }
        // The document names itself: a copy of another assistant's document served elsewhere is not it.
        if (!clientId.equals(text(document.get("client_id")))) {
            LOGGER.info("The client metadata document of an assistant names another client identifier than its address.");
            return Optional.empty();
        }
        String name = text(document.get("client_name"));
        List<String> redirectUris = new ArrayList<>();
        JsonNode declared = document.get("redirect_uris");
        if (declared != null && declared.isArray()) {
            for (JsonNode uri : declared) {
                String value = text(uri);
                if (value != null) {
                    redirectUris.add(value);
                }
            }
        }
        if (name == null || name.isBlank() || redirectUris.isEmpty()) {
            LOGGER.info("The client metadata document of an assistant names no client_name or no redirect_uris.");
            return Optional.empty();
        }
        // Only an assistant that keeps no secret is served: no other way to authenticate one exists here.
        String authentication = text(document.get("token_endpoint_auth_method"));
        if (authentication != null && !PUBLIC_CLIENT.equals(authentication)) {
            LOGGER.info("The client metadata document of an assistant asks for a client authentication, which is not offered.");
            return Optional.empty();
        }
        return Optional.of(new ClientMetadata(clientId, shown(name), List.copyOf(redirectUris)));
    }

    /** A name as a person is shown it: one line, of a length a page can carry. */
    private static String shown(String name) {
        String oneLine = name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ")
                             .trim();
        return oneLine.length() > MAX_NAME_LENGTH ? oneLine.substring(0, MAX_NAME_LENGTH) : oneLine;
    }

    private static Duration keptFor(String cacheControl) {
        if (cacheControl == null) {
            return DEFAULT_KEPT;
        }
        if (NOT_KEPT.matcher(cacheControl)
                    .find()) {
            return Duration.ZERO;
        }
        Matcher maxAge = MAX_AGE.matcher(cacheControl);
        if (!maxAge.find()) {
            return DEFAULT_KEPT;
        }
        long seconds;
        try {
            seconds = Long.parseLong(maxAge.group(1));
        } catch (NumberFormatException e) {
            // more digits than a number of seconds can have: longer than anything is kept
            return LONGEST_KEPT;
        }
        Duration asked = Duration.ofSeconds(seconds);
        return asked.compareTo(LONGEST_KEPT) > 0 ? LONGEST_KEPT : asked;
    }

    private static String text(JsonNode node) {
        return node != null && node.isString() ? node.asString() : null;
    }

    private static Fetched fetch(URI address) throws IOException, InterruptedException {
        HttpClient client = HttpClient.newBuilder()
                                      .followRedirects(HttpClient.Redirect.NEVER)
                                      .connectTimeout(TIMEOUT)
                                      .build();
        try {
            HttpRequest request = HttpRequest.newBuilder(address)
                                             .timeout(TIMEOUT)
                                             .header("Accept", "application/json")
                                             .GET()
                                             .build();
            // the request's own timeout ends with the answer's headers; the body is read under one
            // deadline for the whole exchange, or a document sent a byte at a time would hold the thread
            return client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
                         .thenApply(ClientMetadataDocuments::read)
                         .get(DEADLINE.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new IOException("No whole answer within " + DEADLINE, e);
        } catch (ExecutionException e) {
            throw new IOException("The address did not answer", e.getCause());
        } finally {
            // also ends an exchange the deadline has given up on
            client.shutdownNow();
        }
    }

    private static Fetched read(HttpResponse<InputStream> response) {
        try (InputStream body = response.body()) {
            // one byte past the limit tells a document that is too long from one that just fits
            return new Fetched(response.statusCode(), body.readNBytes(MAX_BYTES + 1), response.headers()
                                                                                              .firstValue("Cache-Control")
                                                                                              .orElse(null));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
