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

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.data.store.java.manager.RegisteredEntity;

/**
 * One read of a multilingual entity in a language, translated in the query (dirigible #9165): the
 * entity's language table is left-joined ad hoc on the row's key and the language, every
 * translatable property is selected as {@code coalesce(<translation>, <base value>)}, and an order
 * or a condition on such a property uses the same expression - so the database orders, pages and
 * filters by the value the reader sees. The base entity is selected whole, beside the translations,
 * and is never changed: the translated values go into the bean built from it.
 *
 * <p>
 * The fragments handed in (a {@code where} condition, an {@code order by} list) are written over
 * the alias {@value #ALIAS}; a reference {@code e.<property>} to a translatable property, outside a
 * quoted literal, reads the translation.
 */
final class TranslatedRead {

    /** The alias of the base entity in every query and fragment. */
    static final String ALIAS = "e";

    /** The alias of the joined language row. */
    private static final String LANGUAGE_ALIAS = "translation";

    /** The bound language code; a name no generated or criteria parameter takes. */
    static final String LANGUAGE_PARAMETER = "translationLanguage";

    /** An {@code e.<identifier>} reference not preceded by part of another path or name. */
    private static final Pattern REFERENCE =
            Pattern.compile("(?<![A-Za-z0-9_.])" + ALIAS + "\\.([A-Za-z_][A-Za-z0-9_]*)(?![A-Za-z0-9_.(])");

    private final RegisteredEntity meta;

    private final String language;

    private final String collation;

    private final Set<String> translatable;

    /**
     * @param meta a multilingual entity
     * @param language the language code the read is in
     * @param collation the quoted collation the database orders the language's text by, or {@code null}
     */
    TranslatedRead(RegisteredEntity meta, String language, String collation) {
        this.meta = meta;
        this.language = language;
        this.collation = collation;
        this.translatable = meta.translations()
                                .properties()
                                .stream()
                                .map(RegisteredEntity.PropertyInfo::propertyName)
                                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * The select list: the base entity, then each translatable property's read value in the order of
     * {@link RegisteredEntity.Translations#properties()}.
     */
    String select() {
        StringBuilder select = new StringBuilder("select ").append(ALIAS);
        for (RegisteredEntity.PropertyInfo property : meta.translations()
                                                          .properties()) {
            select.append(", ")
                  .append(translated(property.propertyName()));
        }
        return select.toString();
    }

    /** The {@code from} clause joining the language row of the read's language, if the row has one. */
    String from() {
        return "from " + meta.entityName() + " " + ALIAS + " left join " + meta.translations()
                                                                               .entityName()
                + " " + LANGUAGE_ALIAS + " on " + LANGUAGE_ALIAS + ".Id = " + ALIAS + "." + meta.idField()
                                                                                                .getName()
                + " and " + LANGUAGE_ALIAS + ".Language = :" + LANGUAGE_PARAMETER;
    }

    /** @return the entity read */
    RegisteredEntity meta() {
        return meta;
    }

    /**
     * The expression a property is read as, for a criteria condition or ordering.
     *
     * @param property a property name
     * @return its translated expression, or the qualified base property
     */
    String expression(String property) {
        return translatable.contains(property) ? translated(property) : ALIAS + "." + property;
    }

    /**
     * An ordering term's expression: a translated text is ordered by the language's collation where the
     * database has one.
     *
     * @param property a property name
     * @return the expression to order by
     */
    String orderExpression(String property) {
        return translatable.contains(property) ? collated(translated(property)) : ALIAS + "." + property;
    }

    /**
     * A condition over the alias {@value #ALIAS} with its translatable references read translated.
     *
     * @param where the condition; may be blank
     * @return the rewritten condition
     */
    String where(String where) {
        return rewrite(where, this::translated);
    }

    /**
     * An {@code order by} list over the alias {@value #ALIAS} with its translatable references read
     * translated and collated.
     *
     * @param orderBy the ordering; may be blank
     * @return the rewritten ordering
     */
    String orderBy(String orderBy) {
        return rewrite(orderBy, property -> collated(translated(property)));
    }

    /**
     * The row a translated query answered, as the base entity's map with the translated values in place
     * of the base ones - a copy, so the managed row of the session is never changed.
     *
     * @param row the selected tuple: the entity's map, then the translated values
     * @return the map to build the bean from
     */
    Map<String, Object> merge(Object[] row) {
        @SuppressWarnings("unchecked")
        Map<String, Object> data = new HashMap<>((Map<String, Object>) row[0]);
        List<RegisteredEntity.PropertyInfo> properties = meta.translations()
                                                             .properties();
        for (int i = 0; i < properties.size(); i++) {
            data.put(properties.get(i)
                               .propertyName(),
                    row[i + 1]);
        }
        return data;
    }

    /** The parameters of a query: the caller's, then the language. */
    Map<String, Object> parameters(Map<String, Object> parameters) {
        Map<String, Object> all = new LinkedHashMap<>();
        if (parameters != null) {
            all.putAll(parameters);
        }
        all.put(LANGUAGE_PARAMETER, language);
        return all;
    }

    private String translated(String property) {
        return "coalesce(" + LANGUAGE_ALIAS + "." + property + ", " + ALIAS + "." + property + ")";
    }

    /**
     * The expression under the language's collation. The cast gives {@code sql()}, whose result has no
     * type, the text type a function over an ordering term asks for ({@code lower(e.Name)}, dirigible
     * #9622); the collation stays the expression's own through it.
     */
    private String collated(String expression) {
        return collation == null ? expression : "cast(sql('? collate " + collation + "', " + expression + ") as String)";
    }

    /**
     * Rewrites the translatable references of a fragment outside its quoted literals; a doubled quote
     * inside a literal closes and reopens it, which leaves the parity intact.
     */
    private String rewrite(String fragment, UnaryOperator<String> replacement) {
        if (fragment == null || fragment.isBlank()) {
            return fragment;
        }
        String[] parts = fragment.split("'", -1);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                out.append('\'');
            }
            out.append(i % 2 == 0 ? rewritePlain(parts[i], replacement) : parts[i]);
        }
        return out.toString();
    }

    private String rewritePlain(String text, UnaryOperator<String> replacement) {
        Matcher matcher = REFERENCE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String property = matcher.group(1);
            String expression = translatable.contains(property) ? replacement.apply(property) : matcher.group();
            matcher.appendReplacement(out, Matcher.quoteReplacement(expression));
        }
        matcher.appendTail(out);
        return out.toString();
    }
}
