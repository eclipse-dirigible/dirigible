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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.eclipse.dirigible.components.engine.cms.TenantPathResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CopyObjectRequest;
import software.amazon.awssdk.services.s3.model.CopyObjectResponse;
import software.amazon.awssdk.services.s3.model.DeleteObjectsRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectsResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;

/**
 * S3 has no rename, so {@link S3Facade#rename} is copy-then-delete; what it promises about failure
 * part-way, an existing target and paging is verified here against an in-memory bucket.
 */
class S3FacadeRenameTest {

    private final Set<String> bucket = new TreeSet<>();
    private final Set<String> copyRefused = new TreeSet<>();
    private final Set<String> deleteRefused = new TreeSet<>();

    @BeforeEach
    void wire() {
        TenantPathResolver resolver = mock(TenantPathResolver.class);
        when(resolver.resolve(any())).thenAnswer(invocation -> "acme/" + invocation.getArgument(0));
        new S3Facade(resolver).setS3Client(fakeClient());
    }

    @Test
    void aFileIsCopiedToItsNewKeyAndTheOldOneDeleted() {
        bucket.addAll(List.of("acme/docs/a.txt", "acme/docs/b.txt"));

        S3Facade.rename("docs/a.txt", "docs/c.txt");

        assertEquals(List.of("acme/docs/b.txt", "acme/docs/c.txt"), List.copyOf(bucket));
    }

    @Test
    void aFolderMovesEveryKeyUnderItIncludingTheMarkerAndNestedKeys() {
        bucket.addAll(
                List.of("acme/old/", "acme/old/a.txt", "acme/old/sub/", "acme/old/sub/deep/b.txt", "acme/old2/keep.txt", "acme/other.txt"));

        S3Facade.rename("old/", "new/");

        assertEquals(
                List.of("acme/new/", "acme/new/a.txt", "acme/new/sub/", "acme/new/sub/deep/b.txt", "acme/old2/keep.txt", "acme/other.txt"),
                List.copyOf(bucket));
    }

    @Test
    void aFolderLargerThanOneListingPageIsMovedWhole() {
        for (int i = 0; i < 2500; i++) {
            bucket.add("acme/big/" + String.format("%04d", i));
        }

        S3Facade.rename("big/", "huge/");

        assertEquals(2500, bucket.size());
        assertTrue(bucket.stream()
                         .allMatch(key -> key.startsWith("acme/huge/")));
    }

    @Test
    void anExistingFileAtTheTargetRefusesTheRenameAndChangesNothing() {
        bucket.addAll(List.of("acme/a.txt", "acme/b.txt"));

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> S3Facade.rename("a.txt", "b.txt"));

        assertTrue(refused.getMessage()
                          .contains("already exists"),
                refused.getMessage());
        assertEquals(List.of("acme/a.txt", "acme/b.txt"), List.copyOf(bucket));
    }

    @Test
    void anExistingFolderAtTheTargetRefusesTheRenameAndChangesNothing() {
        bucket.addAll(List.of("acme/old/a.txt", "acme/new/x.txt"));

        assertThrows(IllegalStateException.class, () -> S3Facade.rename("old/", "new/"));

        assertEquals(List.of("acme/new/x.txt", "acme/old/a.txt"), List.copyOf(bucket));
    }

    @Test
    void aCopyThatFailsPartWayLeavesTheSourceWholeAndTakesTheCopiesBack() {
        bucket.addAll(List.of("acme/old/a.txt", "acme/old/b.txt", "acme/old/c.txt"));
        copyRefused.add("acme/old/c.txt");

        IllegalStateException failed = assertThrows(IllegalStateException.class, () -> S3Facade.rename("old/", "new/"));

        assertTrue(failed.getMessage()
                         .contains("nothing was renamed"),
                failed.getMessage());
        assertEquals(List.of("acme/old/a.txt", "acme/old/b.txt", "acme/old/c.txt"), List.copyOf(bucket));
    }

    @Test
    void aDeleteThatFailsAfterTheCopiesIsReportedAndLosesNothing() {
        bucket.addAll(List.of("acme/old/a.txt", "acme/old/b.txt"));
        deleteRefused.add("acme/old/b.txt");

        IllegalStateException failed = assertThrows(IllegalStateException.class, () -> S3Facade.rename("old/", "new/"));

        assertTrue(failed.getMessage()
                         .contains("both exist"),
                failed.getMessage());
        assertTrue(bucket.containsAll(List.of("acme/new/a.txt", "acme/new/b.txt", "acme/old/b.txt")), bucket.toString());
    }

    @Test
    void aFolderCannotMoveIntoItselfOrBecomeAFile() {
        bucket.add("acme/old/a.txt");

        assertThrows(IllegalArgumentException.class, () -> S3Facade.rename("old/", "old/inner/"));
        assertThrows(IllegalArgumentException.class, () -> S3Facade.rename("old/", "old"));
        assertEquals(List.of("acme/old/a.txt"), List.copyOf(bucket));
    }

    @Test
    void aMissingFolderIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> S3Facade.rename("nothing/", "else/"));
    }

    /**
     * An in-memory bucket behind the client calls the rename makes, listing in pages of 1000 like S3.
     */
    private S3Client fakeClient() {
        return (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(), new Class<?>[] {S3Client.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "listObjectsV2":
                            return list((ListObjectsV2Request) args[0]);
                        case "headObject":
                            String key = ((HeadObjectRequest) args[0]).key();
                            if (!bucket.contains(key)) {
                                throw NoSuchKeyException.builder()
                                                        .message("missing")
                                                        .build();
                            }
                            return HeadObjectResponse.builder()
                                                     .build();
                        case "copyObject":
                            CopyObjectRequest copy = (CopyObjectRequest) args[0];
                            if (copyRefused.contains(copy.sourceKey())) {
                                throw S3Exception.builder()
                                                 .message("copy refused")
                                                 .build();
                            }
                            bucket.add(copy.destinationKey());
                            return CopyObjectResponse.builder()
                                                     .build();
                        case "deleteObjects":
                            return delete((DeleteObjectsRequest) args[0]);
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private ListObjectsV2Response list(ListObjectsV2Request request) {
        List<String> matching = bucket.stream()
                                      .filter(key -> key.startsWith(request.prefix()))
                                      .filter(key -> request.continuationToken() == null || key.compareTo(request.continuationToken()) > 0)
                                      .toList();
        List<String> page = matching.subList(0, Math.min(1000, matching.size()));
        boolean truncated = matching.size() > page.size();
        return ListObjectsV2Response.builder()
                                    .contents(page.stream()
                                                  .map(key -> S3Object.builder()
                                                                      .key(key)
                                                                      .build())
                                                  .toList())
                                    .isTruncated(truncated)
                                    .nextContinuationToken(truncated ? page.get(page.size() - 1) : null)
                                    .build();
    }

    private DeleteObjectsResponse delete(DeleteObjectsRequest request) {
        List<S3Error> errors = new ArrayList<>();
        for (ObjectIdentifier identifier : request.delete()
                                                  .objects()) {
            if (deleteRefused.contains(identifier.key())) {
                errors.add(S3Error.builder()
                                  .key(identifier.key())
                                  .code("AccessDenied")
                                  .message("Access Denied")
                                  .build());
            } else {
                bucket.remove(identifier.key());
            }
        }
        return DeleteObjectsResponse.builder()
                                    .errors(errors)
                                    .build();
    }

}
