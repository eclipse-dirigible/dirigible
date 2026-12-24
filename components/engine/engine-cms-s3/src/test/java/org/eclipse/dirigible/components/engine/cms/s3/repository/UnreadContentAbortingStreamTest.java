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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.http.AbortableInputStream;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/**
 * Content closed before its end is given up, not downloaded; content read to its end is closed as
 * ever, so its connection is used again.
 */
class UnreadContentAbortingStreamTest {

    private static final byte[] CONTENT = {1, 2, 3, 4, 5, 6, 7, 8};

    private final AtomicInteger read = new AtomicInteger();

    private final AtomicBoolean aborted = new AtomicBoolean();

    @Test
    void contentClosedUnreadIsAbortedAndNotAByteOfItIsRead() throws IOException {
        InputStream content = new UnreadContentAbortingStream(response());

        content.close();

        assertTrue(aborted.get());
        assertEquals(0, read.get());
    }

    @Test
    void contentClosedHalfReadIsAborted() throws IOException {
        InputStream content = new UnreadContentAbortingStream(response());

        assertEquals(3, content.read(new byte[3], 0, 3));
        content.close();

        assertTrue(aborted.get());
        assertEquals(3, read.get());
    }

    @Test
    void contentReadToItsEndIsClosedWithoutGivingUpTheConnection() throws IOException {
        try (InputStream content = new UnreadContentAbortingStream(response())) {
            assertArrayEquals(CONTENT, content.readAllBytes());
        }

        assertFalse(aborted.get());
    }

    private ResponseInputStream<GetObjectResponse> response() {
        InputStream counted = new ByteArrayInputStream(CONTENT) {

            @Override
            public synchronized int read(byte[] buffer, int offset, int length) {
                int count = super.read(buffer, offset, length);
                read.addAndGet(Math.max(count, 0));
                return count;
            }
        };
        return new ResponseInputStream<>(GetObjectResponse.builder()
                                                          .build(),
                AbortableInputStream.create(counted, () -> aborted.set(true)));
    }
}
