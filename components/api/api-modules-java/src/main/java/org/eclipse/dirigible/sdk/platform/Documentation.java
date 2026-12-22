/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.platform;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Attaches a human-readable description to a type, field, method or parameter. Surfaced in the
 * auto-generated OpenAPI document for {@code @Controller} classes (class-level → description;
 * method-level → operation summary) and, on a path or query parameter and on the fields and record
 * components of the types an operation takes and answers, in the schemas both that document and the
 * Model Context Protocol tool list show.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER})
public @interface Documentation {

    /**
     * The description, written for a reader that knows nothing else about the application.
     *
     * @return the description
     */
    String value();

}
