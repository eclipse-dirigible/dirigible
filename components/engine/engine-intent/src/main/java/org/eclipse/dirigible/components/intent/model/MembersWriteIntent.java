/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A write {@code members:} makes on an existing member record - its {@code removed:} or its
 * {@code forget:} (#9180): the fields it names, and nothing else.
 */
public class MembersWriteIntent {

    /**
     * The values written, by field - a literal, {@code null}, or (under {@code forget:} only)
     * {@code "{erased}"}, a placeholder unique to the record.
     */
    private Map<String, Object> set = new LinkedHashMap<>();

    public Map<String, Object> getSet() {
        return set == null ? Map.of() : set;
    }

    public void setSet(Map<String, Object> set) {
        this.set = set;
    }
}
