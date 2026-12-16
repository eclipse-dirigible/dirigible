/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.s3.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.api.s3.S3Facade;
import org.eclipse.dirigible.components.base.spring.BeanProvider;
import org.eclipse.dirigible.components.engine.cms.CmisConstants;
import org.eclipse.dirigible.components.engine.cms.TenantPathResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Object;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy;
import org.testcontainers.utility.MountableFile;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * The S3 content provider against an S3-compatible store (MinIO) on a non-default address,
 * configured only through the endpoint, path-style, bucket, key and region settings.
 */
@Tag("testcontainers")
class S3CompatibleStoreTest {

    private static final String BUCKET = "documents-bucket";
    private static final String[] KEYS = {"DIRIGIBLE_S3_PROVIDER", "DIRIGIBLE_S3_ENDPOINT", "DIRIGIBLE_S3_PATH_STYLE_ACCESS",
            "DIRIGIBLE_S3_BUCKET", "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "AWS_DEFAULT_REGION"};

    private static final Network NETWORK = Network.newNetwork();

    /**
     * The official minio/minio image is no longer published to a registry that allows anonymous pulls.
     */
    private static final GenericContainer<?> MINIO = new GenericContainer<>(DockerImageName.parse(
            "chainguard/minio:latest@sha256:f6ecf956e424c4c2e1fc441a1066a49bf6fc941712572799185bc9670a595990")).withCommand("server",
                    "/data")
                                                                                                               .withNetwork(NETWORK)
                                                                                                               .withNetworkAliases("minio")
                                                                                                               .withExposedPorts(9000)
                                                                                                               .waitingFor(Wait.forHttp(
                                                                                                                       "/minio/health/ready")
                                                                                                                               .forPort(
                                                                                                                                       9000));

    private static final String MC_IMAGE =
            "cgr.dev/chainguard/minio-client:latest@sha256:22eb4134f7aeea47620be87eb369e39734a19aa4bd7914d58391e70c7b483dd0";

    private static final String RESTRICTED_BUCKET = "existing-bucket";

    private static AnnotationConfigApplicationContext context;

    @BeforeAll
    static void start() {
        MINIO.start();
        Configuration.set("DIRIGIBLE_S3_PROVIDER", "aws");
        Configuration.set("DIRIGIBLE_S3_ENDPOINT", "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000));
        Configuration.set("DIRIGIBLE_S3_PATH_STYLE_ACCESS", "true");
        Configuration.set("DIRIGIBLE_S3_BUCKET", BUCKET);
        Configuration.set("AWS_ACCESS_KEY_ID", "minioadmin");
        Configuration.set("AWS_SECRET_ACCESS_KEY", "minioadmin");
        Configuration.set("AWS_DEFAULT_REGION", "eu-central-1");

        TenantPathResolver resolver = mock(TenantPathResolver.class);
        when(resolver.resolve(anyString())).thenAnswer(invocation -> {
            String path = invocation.getArgument(0);
            if (path.startsWith("tenant/")) {
                return path;
            }
            return path.startsWith("/") ? "tenant" + path : "tenant/" + path;
        });
        context = new AnnotationConfigApplicationContext();
        context.registerBean(TenantPathResolver.class, () -> resolver);
        context.register(S3Facade.class, BeanProvider.class);
        context.refresh();
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
        for (String key : KEYS) {
            Configuration.remove(key);
        }
        MINIO.stop();
        NETWORK.close();
    }

    @Test
    void objectRoundTripsInTheBucketCreatedOnDemand() throws IOException {
        S3Facade.put("note.txt", "hello".getBytes(), "text/plain");

        assertThat(S3Facade.get("note.txt")).isEqualTo("hello".getBytes());
        assertThat(S3Facade.listObjects("note")).extracting(o -> o.key())
                                                .containsExactly("tenant/note.txt");
        assertThat(S3Facade.exists("note.txt")).isTrue();

        S3Facade.delete("note.txt");
        assertThat(S3Facade.exists("note.txt")).isFalse();
    }

    @Test
    void directoryUploadArrivesInTheConfiguredStore(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("one.txt"), "1");
        Files.createDirectories(directory.resolve("sub"));
        Files.writeString(directory.resolve("sub")
                                   .resolve("two.txt"),
                "2");

        S3Facade.uploadDirectory(directory.toString());

        try (S3Client store = S3Client.builder()
                                      .endpointOverride(URI.create(Configuration.get("DIRIGIBLE_S3_ENDPOINT")))
                                      .forcePathStyle(true)
                                      .region(Region.EU_CENTRAL_1)
                                      .credentialsProvider(
                                              StaticCredentialsProvider.create(AwsBasicCredentials.create("minioadmin", "minioadmin")))
                                      .build()) {
            assertThat(store.listObjectsV2(request -> request.bucket(BUCKET))
                            .contents()).extracting(S3Object::key)
                                        .contains("tenant/one.txt", "tenant/sub/two.txt");
        }
    }

    @Test
    void keysWithoutCreateBucketWorkOnAnExistingBucket() throws Exception {
        String policy =
                """
                        {"Version":"2012-10-17","Statement":[
                         {"Effect":"Allow","Action":["s3:ListBucket","s3:GetBucketLocation"],"Resource":["arn:aws:s3:::existing-bucket"]},
                         {"Effect":"Allow","Action":["s3:GetObject","s3:PutObject","s3:DeleteObject"],"Resource":["arn:aws:s3:::existing-bucket/*"]}]}
                        """;
        Path policyFile = Files.createTempFile("policy", ".json");
        Files.writeString(policyFile, policy);
        try (S3Client root = S3Client.builder()
                                     .endpointOverride(URI.create(Configuration.get("DIRIGIBLE_S3_ENDPOINT")))
                                     .forcePathStyle(true)
                                     .region(Region.EU_CENTRAL_1)
                                     .credentialsProvider(
                                             StaticCredentialsProvider.create(AwsBasicCredentials.create("minioadmin", "minioadmin")))
                                     .build()) {
            root.createBucket(request -> request.bucket(RESTRICTED_BUCKET));
        }
        mc(null, "admin", "user", "add", "local", "restricted", "restricted-secret");
        mc(policyFile, "admin", "policy", "create", "local", "no-create", "/policy.json");
        mc(null, "admin", "policy", "attach", "local", "no-create", "--user", "restricted");

        String bucket = Configuration.get("DIRIGIBLE_S3_BUCKET");
        try {
            Configuration.set("DIRIGIBLE_S3_BUCKET", RESTRICTED_BUCKET);
            Configuration.set("AWS_ACCESS_KEY_ID", "restricted");
            Configuration.set("AWS_SECRET_ACCESS_KEY", "restricted-secret");
            S3Facade.get()
                    .setS3Client(null);

            S3Facade.put("restricted.txt", "hello".getBytes(), "text/plain");

            assertThat(S3Facade.get("restricted.txt")).isEqualTo("hello".getBytes());
        } finally {
            Configuration.set("DIRIGIBLE_S3_BUCKET", bucket);
            Configuration.set("AWS_ACCESS_KEY_ID", "minioadmin");
            Configuration.set("AWS_SECRET_ACCESS_KEY", "minioadmin");
            S3Facade.get()
                    .setS3Client(null);
            Files.deleteIfExists(policyFile);
        }
    }

    @Test
    void restrictedKeysAndAMissingBucketFailWithAMessageNamingTheBucket() {
        mc(null, "admin", "user", "add", "local", "limited", "limited-secret");
        String bucket = Configuration.get("DIRIGIBLE_S3_BUCKET");
        try {
            Configuration.set("DIRIGIBLE_S3_BUCKET", "bucket-that-is-missing");
            Configuration.set("AWS_ACCESS_KEY_ID", "limited");
            Configuration.set("AWS_SECRET_ACCESS_KEY", "limited-secret");
            S3Facade.get()
                    .setS3Client(null);

            assertThatThrownBy(() -> S3Facade.put("x.txt", "x".getBytes(), "text/plain")).isInstanceOf(IllegalStateException.class)
                                                                                         .hasMessageContaining("[bucket-that-is-missing]")
                                                                                         .hasMessageContaining(Configuration.get(
                                                                                                 "DIRIGIBLE_S3_ENDPOINT"));
        } finally {
            Configuration.set("DIRIGIBLE_S3_BUCKET", bucket);
            Configuration.set("AWS_ACCESS_KEY_ID", "minioadmin");
            Configuration.set("AWS_SECRET_ACCESS_KEY", "minioadmin");
            S3Facade.get()
                    .setS3Client(null);
        }
    }

    /**
     * Runs one {@code mc} command against the store; the image has no shell, so one container per
     * command.
     */
    private static void mc(Path file, String... arguments) {
        GenericContainer<?> mc = new GenericContainer<>(DockerImageName.parse(MC_IMAGE)).withNetwork(NETWORK)
                                                                                        .withEnv("MC_HOST_local",
                                                                                                "http://minioadmin:minioadmin@minio:9000")
                                                                                        .withCreateContainerCmdModifier(
                                                                                                cmd -> cmd.withCmd(arguments))
                                                                                        .withStartupCheckStrategy(
                                                                                                new OneShotStartupCheckStrategy());
        if (file != null) {
            mc.withCopyFileToContainer(MountableFile.forHostPath(file, 0644), "/policy.json");
        }
        try {
            mc.start();
        } finally {
            mc.stop();
        }
    }

    @Test
    void folderIsListedByItsNameWithoutTheTrailingSlash() {
        CmisS3Folder root = new CmisS3Folder("/", "/", true);
        root.createFolder(Map.of(CmisConstants.NAME, "Customers"));

        List<CmisS3Object> children = root.getChildren();

        assertThat(children).extracting(CmisS3Object::getName)
                            .contains("Customers");
        assertThat(children).extracting(CmisS3Object::getId)
                            .contains("/Customers/");
    }
}
