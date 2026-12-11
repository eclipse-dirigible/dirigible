/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.cms.internal.repository;

import org.eclipse.dirigible.components.engine.cms.CmisContentStream;

import java.io.InputStream;
import java.time.Instant;
import java.util.Optional;

/**
 * The Class CmisInternalContentStream.
 */
public class CmisInternalContentStream implements CmisContentStream {

    /** The filename. */
    private final String filename;

    /** The length. */
    private final long length;

    /** The mimetype. */
    private final String mimetype;

    /** The input stream. */
    private final InputStream inputStream;

    private final Instant lastModified;

    /**
     * Instantiates a new content stream.
     *
     * @param filename the filename
     * @param length the length
     * @param mimetype the mimetype
     * @param inputStream the input stream
     */
    public CmisInternalContentStream(String filename, long length, String mimetype, InputStream inputStream) {
        this(filename, length, mimetype, inputStream, null);
    }

    /**
     * A stream of stored content, with the time the store last changed it.
     *
     * @param filename the file name
     * @param length the length, -1 when unknown
     * @param mimetype the stored content type
     * @param inputStream the content
     * @param lastModified when the content was last changed, null when the store does not tell
     */
    public CmisInternalContentStream(String filename, long length, String mimetype, InputStream inputStream, Instant lastModified) {
        this.filename = filename;
        this.length = length;
        this.mimetype = mimetype;
        this.inputStream = inputStream;
        this.lastModified = lastModified;
    }

    /**
     * Returns the InputStream of this CmisInternalContentStream object.
     *
     * @return Input Stream
     */
    @Override
    public InputStream getStream() {
        return this.inputStream;
    }

    /**
     * Gets the filename.
     *
     * @return the filename
     */
    @Override
    public String getFilename() {
        return filename;
    }

    /**
     * Gets the length.
     *
     * @return the length
     */
    @Override
    public long getLength() {
        return length;
    }

    /**
     * Gets the mime type.
     *
     * @return the mime type
     */
    @Override
    public String getMimeType() {
        return mimetype;
    }

    /**
     * Gets the input stream.
     *
     * @return the input stream
     */
    @Override
    public InputStream getInputStream() {
        return inputStream;
    }

    @Override
    public Optional<Instant> getLastModified() {
        return Optional.ofNullable(lastModified);
    }

}
