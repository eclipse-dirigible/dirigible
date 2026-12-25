/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.security;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Optional;

/**
 * Applies an entity's own read rule to a record that is about to be answered to the signed-in
 * caller.
 *
 * <p>
 * A generated entity whose properties carry a read role (the modeler's {@code roleRead}, the
 * intent's {@code visibleTo:} allow-list) declares that rule as
 * {@code public static boolean isWithheldFromCaller(String property)}. Its own REST controllers ask
 * it property by property; a surface that answers records of an entity it does not own the code of
 * - a transition, a create-from, a print feeder, possibly over another model's entity - asks it
 * through here, so the rule stays the entity's and is never restated. An entity that declares no
 * such method withholds nothing.
 */
public final class WithheldFields {

    /** The name of the rule a generated entity declares. */
    static final String RULE = "isWithheldFromCaller";

    private static final ClassValue<Optional<Method>> RULES = new ClassValue<>() {
        @Override
        protected Optional<Method> computeValue(Class<?> type) {
            try {
                Method rule = type.getMethod(RULE, String.class);
                boolean declared = Modifier.isStatic(rule.getModifiers()) && rule.getReturnType() == boolean.class;
                return declared ? Optional.of(rule) : Optional.empty();
            } catch (NoSuchMethodException none) {
                return Optional.empty();
            }
        }
    };

    private WithheldFields() {}

    /**
     * Empties, in place, every property of the record that its entity withholds from the caller.
     *
     * @param <T> the record type
     * @param record the record about to be answered; {@code null} is answered as {@code null}
     * @return the same record
     * @throws IllegalStateException when the rule cannot be asked, or a withheld property cannot be
     *         emptied - a record is never answered with a value the rule withholds
     */
    public static <T> T redact(T record) {
        if (record == null) {
            return null;
        }
        Optional<Method> rule = RULES.get(record.getClass());
        if (rule.isEmpty()) {
            return record;
        }
        for (Field field : record.getClass()
                                 .getFields()) {
            if (Modifier.isStatic(field.getModifiers()) || !isWithheld(rule.get(), field.getName())) {
                continue;
            }
            empty(record, field);
        }
        return record;
    }

    /**
     * Whether an entity withholds one of its properties from the caller - what a surface that answers
     * the property's values alone, and no record, asks before it reads them.
     *
     * @param type the entity type
     * @param property the property name
     * @return {@code true} when the caller may not read the property; {@code false} for an entity that
     *         declares no rule
     * @throws IllegalStateException when the rule cannot be asked
     */
    public static boolean isWithheld(Class<?> type, String property) {
        Optional<Method> rule = RULES.get(type);
        return rule.isPresent() && isWithheld(rule.get(), property);
    }

    private static boolean isWithheld(Method rule, String property) {
        try {
            return (boolean) rule.invoke(null, property);
        } catch (IllegalAccessException | InvocationTargetException ex) {
            throw new IllegalStateException("Could not ask " + rule.getDeclaringClass()
                                                                   .getName()
                    + "." + RULE + " about [" + property + "]", ex);
        }
    }

    private static void empty(Object record, Field field) {
        if (field.getType()
                 .isPrimitive()
                || Modifier.isFinal(field.getModifiers())) {
            throw new IllegalStateException("The withheld property [" + field.getName() + "] of " + record.getClass()
                                                                                                          .getName()
                    + " cannot be emptied");
        }
        try {
            field.set(record, null);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Could not empty the withheld property [" + field.getName() + "] of " + record.getClass()
                                                                                                                          .getName(),
                    ex);
        }
    }
}
