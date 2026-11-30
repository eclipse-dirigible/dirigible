/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.repository.api;

/**
 * Thrown when an archive handed to an import is refused for its own content - it is not a zip
 * archive, or one of its entries would be written outside the folder the import targets. The import
 * refuses before it writes anything, so nothing of such an archive is imported.
 */
public class RepositoryArchiveRefusedException extends RepositoryImportException {

    private static final long serialVersionUID = 1L;

    /**
     * Instantiates a refusal.
     *
     * @param message what is wrong with the archive, naming the offending entry where there is one
     */
    public RepositoryArchiveRefusedException(String message) {
        super(message);
    }

    /**
     * Instantiates a refusal caused by an archive that cannot be read.
     *
     * @param message what is wrong with the archive
     * @param cause the read failure
     */
    public RepositoryArchiveRefusedException(String message, Throwable cause) {
        super(message, cause);
    }
}
