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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.dirigible.components.engine.cms.TenantPathResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Whether a key exists is answered only when the store answered: a store that throttles or fails
 * has not said that the key is missing, and whoever asked must not act as if it had.
 */
class S3FacadeExistsTest {

    private final S3Client client = mock(S3Client.class);

    @BeforeEach
    void wire() {
        TenantPathResolver resolver = mock(TenantPathResolver.class);
        when(resolver.resolve(any())).thenAnswer(invocation -> invocation.getArgument(0));
        new S3Facade(resolver).setS3Client(client);
    }

    @Test
    void aKeyTheStoreHoldsExists() {
        when(client.headObject(any(HeadObjectRequest.class))).thenReturn(HeadObjectResponse.builder()
                                                                                           .build());

        assertTrue(S3Facade.exists("acme/note.txt"));
    }

    @Test
    void aKeyTheStoreSaysItDoesNotHoldIsMissing() {
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder()
                                                                                          .statusCode(404)
                                                                                          .build());
        assertFalse(S3Facade.exists("acme/gone.txt"));

        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(refusal(404));
        assertFalse(S3Facade.exists("acme/gone.txt"));
    }

    @Test
    void aKeyRefusedToCredentialsThatMayNotListTheBucketIsMissing() {
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(refusal(403));

        assertFalse(S3Facade.exists("acme/gone.txt"));
    }

    @Test
    void aStoreThatCouldNotAnswerHasNotSaidTheKeyIsMissing() {
        S3Exception slowDown = refusal(503);
        when(client.headObject(any(HeadObjectRequest.class))).thenThrow(slowDown);

        assertSame(slowDown, assertThrows(S3Exception.class, () -> S3Facade.exists("acme/note.txt")));
    }

    private static S3Exception refusal(int status) {
        return (S3Exception) S3Exception.builder()
                                        .statusCode(status)
                                        .message("status " + status)
                                        .build();
    }
}
