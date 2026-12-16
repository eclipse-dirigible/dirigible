/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.api.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.eclipse.dirigible.commons.config.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import java.lang.reflect.Proxy;

/**
 * The endpoint, region and path style of the S3 client come from the settings, not from the SDK's
 * environment.
 */
class S3ClientBuildTest {

    @AfterEach
    void clearRegions() {
        Configuration.remove("AWS_REGION");
        Configuration.remove("AWS_DEFAULT_REGION");
    }

    @Test
    void pathStyleAddressesTheBucketInThePath() throws IOException {
        List<String> paths = new ArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            paths.add(exchange.getRequestURI()
                              .getPath());
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try (S3Client client = S3Facade.buildClient("http://localhost:" + server.getAddress()
                                                                                .getPort(),
                "eu-central-1", true, "key", "secret")) {
            client.headBucket(HeadBucketRequest.builder()
                                               .bucket("documents")
                                               .build());
        } finally {
            server.stop(0);
        }
        assertEquals(List.of("/documents"), paths);
    }

    @Test
    void awsRegionWinsOverAwsDefaultRegion() {
        Configuration.set("AWS_DEFAULT_REGION", "us-east-1");
        Configuration.set("AWS_REGION", "eu-central-1");

        assertEquals("eu-central-1", S3Facade.ClientSettings.fromConfiguration()
                                                            .region());
    }

    @Test
    void awsDefaultRegionIsUsedOnlyWhenAwsRegionIsUnset() {
        Configuration.set("AWS_DEFAULT_REGION", "us-east-1");

        assertEquals("us-east-1", S3Facade.ClientSettings.fromConfiguration()
                                                         .region());
    }

    @Test
    void existingBucketIsNotCreated() {
        List<String> calls = new ArrayList<>();
        S3Facade.ensureBucket(recording(calls, null), "b", "loc");
        assertEquals(List.of("headBucket"), calls);
    }

    @Test
    void missingBucketIsCreatedAndAConcurrentCreatorIsTolerated() {
        List<String> calls = new ArrayList<>();
        S3Facade.ensureBucket(recording(calls, BucketAlreadyOwnedByYouException.builder()
                                                                               .build()),
                "b", "loc");
        assertEquals(List.of("headBucket", "createBucket"), calls);
    }

    @Test
    void forbiddenHeadNamesTheBucketAndTheLocation() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> S3Facade.ensureBucket(failingHead(status(403)), "my-bucket", "http://store:9000"));
        assertTrue(ex.getMessage()
                     .contains("not allowed to access S3 bucket [my-bucket] at [http://store:9000]"));
        assertTrue(ex.getCause() instanceof S3Exception);
    }

    @Test
    void refusedCreateOfAMissingBucketSaysItDoesNotExist() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> S3Facade.ensureBucket(recording(new ArrayList<>(), status(403)), "my-bucket", "http://store:9000"));
        assertEquals(
                "S3 bucket [my-bucket] does not exist at [http://store:9000] and the configured credentials are not allowed to create it",
                ex.getMessage());
    }

    @Test
    void unreachableStoreNamesTheEndpoint() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> S3Facade.ensureBucket(failingHead(SdkClientException.create("connect refused")), "b", "http://store:9000"));
        assertEquals("The S3 store at [http://store:9000] could not be reached", ex.getMessage());
    }

    private static S3Exception status(int code) {
        return (S3Exception) S3Exception.builder()
                                        .statusCode(code)
                                        .build();
    }

    /**
     * A client whose head answers "no such bucket" unless {@code createFailure} is null (then it
     * exists).
     */
    private static S3Client recording(List<String> calls, RuntimeException createFailure) {
        return (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(), new Class<?>[] {S3Client.class},
                (proxy, method, args) -> {
                    calls.add(method.getName());
                    if (method.getName()
                              .equals("headBucket")
                            && createFailure != null) {
                        throw NoSuchBucketException.builder()
                                                   .build();
                    }
                    if (method.getName()
                              .equals("createBucket")
                            && createFailure != null) {
                        throw createFailure;
                    }
                    return null;
                });
    }

    private static S3Client failingHead(RuntimeException failure) {
        return (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(), new Class<?>[] {S3Client.class},
                (proxy, method, args) -> {
                    throw failure;
                });
    }

    @Test
    void endpointRegionAndPathStyleAreApplied() {
        try (S3Client client = S3Facade.buildClient("http://minio.example:9000", "eu-central-1", true, "key", "secret")) {
            assertEquals(URI.create("http://minio.example:9000"), client.serviceClientConfiguration()
                                                                        .endpointOverride()
                                                                        .orElseThrow());
            assertEquals("eu-central-1", client.serviceClientConfiguration()
                                               .region()
                                               .id());
        }
    }

    @Test
    void withoutEndpointTheSdkChoosesAws() {
        try (S3Client client = S3Facade.buildClient(null, "us-east-1", false, "key", "secret")) {
            assertTrue(client.serviceClientConfiguration()
                             .endpointOverride()
                             .isEmpty());
        }
    }
}
