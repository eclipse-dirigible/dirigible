/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store.java.store;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An entity's fields as they were at one moment, to put back before a write that changed them is
 * run again. The values themselves are not copied: a write assigns an entity's fields, it does not
 * change the numbers, strings and dates they hold.
 */
final class EntitySnapshot {

    private final Object entity;

    private final Map<Field, Object> values = new LinkedHashMap<>();

    EntitySnapshot(Object entity) {
        this.entity = entity;
        try {
            for (Class<?> type = entity.getClass(); type != Object.class; type = type.getSuperclass()) {
                for (Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && !Modifier.isFinal(field.getModifiers())) {
                        field.setAccessible(true);
                        values.put(field, field.get(entity));
                    }
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot read the fields of [" + entity.getClass()
                                                                                  .getName()
                    + "]", e);
        }
    }

    /** Puts every field back to the value it had. */
    void restore() {
        try {
            for (Map.Entry<Field, Object> value : values.entrySet()) {
                value.getKey()
                     .set(entity, value.getValue());
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Cannot write the fields of [" + entity.getClass()
                                                                                   .getName()
                    + "]", e);
        }
    }
}
