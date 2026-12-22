/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.transfer.service;

/**
 * A column whose type cannot be created in the target. Its message is what a person reads; the
 * lookup that found nothing stays the cause, for the log.
 */
class UnsupportedColumnTypeException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    UnsupportedColumnTypeException(String message, Throwable cause) {
        super(message, cause);
    }
}
