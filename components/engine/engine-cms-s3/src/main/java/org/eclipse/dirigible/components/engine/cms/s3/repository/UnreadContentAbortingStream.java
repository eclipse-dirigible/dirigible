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

import java.io.FilterInputStream;
import java.io.IOException;

import software.amazon.awssdk.core.ResponseInputStream;

/**
 * An object's content that is not downloaded when its reader closes it early.
 * <p>
 * Closing an S3 response reads what is left of the object first, so that the connection can be used
 * again - for a reader that only wanted to know what the store records about a large object, that
 * is the whole object. This closes a response that was not read to its end by aborting it, which
 * gives up the connection instead of the bytes.
 */
class UnreadContentAbortingStream extends FilterInputStream {

    private final ResponseInputStream<?> response;

    private boolean readToTheEnd;

    UnreadContentAbortingStream(ResponseInputStream<?> response) {
        super(response);
        this.response = response;
    }

    @Override
    public int read() throws IOException {
        int value = super.read();
        readToTheEnd |= value < 0;
        return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        int count = super.read(buffer, offset, length);
        readToTheEnd |= count < 0;
        return count;
    }

    @Override
    public void close() throws IOException {
        if (readToTheEnd) {
            super.close();
        } else {
            response.abort();
        }
    }
}
