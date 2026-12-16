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

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.engine.cms.TenantPathResolver;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.testcontainers.containers.localstack.LocalStackContainer;
import org.testcontainers.utility.DockerImageName;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.testcontainers.containers.localstack.LocalStackContainer.Service.S3;

@Tag("testcontainers")
@ExtendWith(SpringExtension.class)
@SpringBootTest(classes = {S3Facade.class, S3FacadeTest.TestConfig.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public class S3FacadeTest {

    private static S3Client s3Client;

    private static final String BUCKET_NAME = "test-cmis-bucket";

    private static DockerImageName localstackImage = DockerImageName.parse("localstack/localstack:3.8.1");

    private static LocalStackContainer localstack = new LocalStackContainer(localstackImage).withServices(S3);

    @BeforeAll
    public static void setUp() {
        System.setProperty("aws.accessKeyId", "localstack");
        System.setProperty("aws.secretAccessKey", "localstack");
        System.setProperty("aws.region", Region.EU_CENTRAL_1.id());
        System.setProperty("DIRIGIBLE_S3_PROVIDER", "test");
        Configuration.set("DIRIGIBLE_S3_BUCKET", BUCKET_NAME);
        localstack.start();
        S3Facade.setClientForTestContainer(localstack.getEndpoint(), BUCKET_NAME);
        s3Client = S3Client.builder()
                           .endpointOverride(localstack.getEndpoint())
                           .credentialsProvider(StaticCredentialsProvider.create(
                                   AwsBasicCredentials.create(localstack.getAccessKey(), localstack.getSecretKey())))
                           .region(Region.EU_CENTRAL_1)
                           .build();
    }

    @AfterAll
    public static void tearDown() {
        deleteBucket(BUCKET_NAME);
        localstack.stop();
    }

    @Test
    public void testPutObject() {
        byte[] inputData = "Test data".getBytes();
        String objectKey = "testPutObject";
        String contentType = "text/plain";

        S3Facade.put(objectKey, inputData, contentType);

        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                                                            .bucket(BUCKET_NAME)
                                                            .key(objectKey)
                                                            .build();

        GetObjectResponse getObjectResponse = s3Client.getObject(getObjectRequest)
                                                      .response();

        assertEquals(contentType, getObjectResponse.contentType());
        assertEquals(inputData.length, getObjectResponse.contentLength());
    }

    @Test
    public void testGetObject() throws IOException {
        byte[] expectedContent = "Test content".getBytes();
        String objectKey = "getGetObject";
        String contentType = "text/plain";

        S3Facade.put(objectKey, expectedContent, contentType);

        byte[] actualContent = S3Facade.get(objectKey);

        assertArrayEquals(expectedContent, actualContent);
    }

    @Test
    public void deleteFolderRemovesMoreThanOneBatch() {
        int count = S3Facade.DELETE_BATCH_SIZE + 1;
        for (int i = 0; i < count; i++) {
            putDirectly("big/" + i);
        }
        putDirectly("big-sibling/kept");

        S3Facade.deleteFolder("big/");

        assertEquals(List.of(), keysUnder("big/"));
        assertEquals(List.of("big-sibling/kept"), keysUnder("big-sibling/"));
    }

    @Test
    public void deleteFolderLeavesAPrefixSharingItsLeadingStringUntouched() {
        putDirectly("acme/documents/a.txt");
        putDirectly("acme/b.txt");
        putDirectly("acme-2/c.txt");

        S3Facade.deleteFolder("acme/");

        assertEquals(List.of(), keysUnder("acme/"));
        assertEquals(List.of("acme-2/c.txt"), keysUnder("acme-2/"));
    }

    @Test
    public void deleteFolderOfAnEmptyPrefixIsANoOp() {
        assertDoesNotThrow(() -> S3Facade.deleteFolder("nothing-here/"));
    }

    @Test
    public void renameMovesAFileToItsNewKey() {
        putDirectly("rename-file/old.txt");

        S3Facade.rename("rename-file/old.txt", "rename-file/new.txt");

        assertEquals(List.of("rename-file/new.txt"), keysUnder("rename-file/"));
        assertEquals("rename-file/old.txt", getContent("rename-file/new.txt"));
    }

    @Test
    public void renameMovesAFolderWithItsMarkerAndNestedKeys() {
        putDirectly("rename-folder/old/");
        putDirectly("rename-folder/old/a.txt");
        putDirectly("rename-folder/old/sub/b.txt");
        putDirectly("rename-folder/old-sibling/c.txt");

        S3Facade.rename("rename-folder/old/", "rename-folder/new/");

        assertEquals(
                List.of("rename-folder/new/", "rename-folder/new/a.txt", "rename-folder/new/sub/b.txt", "rename-folder/old-sibling/c.txt"),
                keysUnder("rename-folder/"));
        assertEquals("rename-folder/old/sub/b.txt", getContent("rename-folder/new/sub/b.txt"));
    }

    @Test
    public void renameOntoAnExistingNameChangesNothing() {
        putDirectly("rename-clash/a.txt");
        putDirectly("rename-clash/b.txt");

        assertThrows(Refusal.class, () -> S3Facade.rename("rename-clash/a.txt", "rename-clash/b.txt"));

        assertEquals(List.of("rename-clash/a.txt", "rename-clash/b.txt"), keysUnder("rename-clash/"));
    }

    @Test
    public void aFileCannotBeRenamedToTheNameOfAFolder() {
        putDirectly("rename-kind/a.txt");
        putDirectly("rename-kind/y/inner.txt");

        assertThrows(Refusal.class, () -> S3Facade.rename("rename-kind/a.txt", "rename-kind/y"));

        assertEquals(List.of("rename-kind/a.txt", "rename-kind/y/inner.txt"), keysUnder("rename-kind/"));
    }

    private static String getContent(String key) {
        return s3Client.getObjectAsBytes(GetObjectRequest.builder()
                                                         .bucket(BUCKET_NAME)
                                                         .key(key)
                                                         .build())
                       .asUtf8String();
    }

    private static void putDirectly(String key) {
        s3Client.putObject(PutObjectRequest.builder()
                                           .bucket(BUCKET_NAME)
                                           .key(key)
                                           .build(),
                RequestBody.fromString(key));
    }

    private static List<String> keysUnder(String prefix) {
        return s3Client.listObjectsV2Paginator(ListObjectsV2Request.builder()
                                                                   .bucket(BUCKET_NAME)
                                                                   .prefix(prefix)
                                                                   .build())
                       .contents()
                       .stream()
                       .map(S3Object::key)
                       .toList();
    }

    private static void deleteBucket(String bucketName) {
        ListObjectsV2Request listObjectsRequest = ListObjectsV2Request.builder()
                                                                      .bucket(bucketName)
                                                                      .build();

        s3Client.listObjectsV2Paginator(listObjectsRequest)
                .contents()
                .forEach(object -> {
                    DeleteObjectRequest deleteObjectRequest = DeleteObjectRequest.builder()
                                                                                 .bucket(bucketName)
                                                                                 .key(object.key())
                                                                                 .build();
                    s3Client.deleteObject(deleteObjectRequest);
                });

        DeleteBucketRequest deleteBucketRequest = DeleteBucketRequest.builder()
                                                                     .bucket(bucketName)
                                                                     .build();
        s3Client.deleteBucket(deleteBucketRequest);
    }

    /**
     * Supplies a pass-through {@link TenantPathResolver} so the test exercises S3 I/O without standing
     * up the tenant subsystem (its {@code TenantContext} / default {@code Tenant} collaborators live in
     * core-tenants, which is not on this module's test classpath).
     */
    @org.springframework.context.annotation.Configuration
    static class TestConfig {

        @Bean
        TenantPathResolver tenantPathResolver() {
            TenantPathResolver resolver = Mockito.mock(TenantPathResolver.class);
            Mockito.when(resolver.resolve(Mockito.anyString()))
                   .thenAnswer(invocation -> invocation.getArgument(0));
            return resolver;
        }
    }
}
