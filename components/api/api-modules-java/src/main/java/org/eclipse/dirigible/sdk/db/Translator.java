/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.db;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.eclipse.dirigible.commons.config.AppLanguage;
import org.eclipse.dirigible.commons.config.ApplicationLanguages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Translates entity properties from a dedicated language table - the Java counterpart of the
 * TypeScript {@code db/translator} module. A multilingual entity keeps its base values in its own
 * table and per-language overrides in a sibling <code>&lt;TABLE&gt;_LANG</code> table shaped
 * <code>GUID, Id, &lt;translated property columns&gt;, Language</code> (the codbex convention -
 * e.g. {@code CODBEX_UOM_LANG}): {@code Id} references the base row, {@code Language} is the
 * language code (e.g. {@code bg}), and every other column is named after the entity <b>property</b>
 * it overrides (e.g. {@code Name}).
 *
 * <p>
 * {@link #translateList(List, String, String)} and
 * {@link #translateEntity(Object, Object, String, String)} overlay the translated values onto
 * already-loaded entities by matching language-table columns to entity fields <b>by name,
 * case-insensitively</b> ({@code GUID}/{@code Id}/{@code
 * Language} excluded). The whole language table is read and filtered in memory - translation tables
 * are small nomenclature data, and this keeps the lookup independent of how the table's identifiers
 * were cased/quoted at creation time.
 *
 * <p>
 * A {@code null}/blank language is a no-op, and a full locale tag is reduced to its primary subtag
 * ({@code en-US} &rarr; {@code en}). A missing language table is tolerated (logged, the entities
 * stay untranslated) so a multilingual entity works before its translations arrive.
 */
public final class Translator {

    private static final Logger LOGGER = LoggerFactory.getLogger(Translator.class);

    private static final String LANGUAGE_TABLE_SUFFIX = "_LANG";
    private static final String ID_COLUMN = "Id";
    private static final String GUID_COLUMN = "GUID";
    private static final String LANGUAGE_COLUMN = "Language";

    private Translator() {}

    /**
     * Overlay the translated property values for the given language onto every entity in the list.
     *
     * @param <T> the entity type (public fields named after the model properties)
     * @param list the loaded entities; may be null or empty
     * @param language the target language code or locale tag; null/blank skips translation
     * @param table the BASE table name (the language table is {@code <table>_LANG})
     * @return the same list, with translated values applied where present
     */
    public static <T> List<T> translateList(List<T> list, String language, String table) {
        String lang = normalize(language);
        if (list == null || list.isEmpty() || lang == null) {
            return list;
        }
        List<Map<String, Object>> rows = readLanguageRows(table, lang);
        if (rows.isEmpty()) {
            return list;
        }
        Map<String, Map<String, Object>> byId = new HashMap<>();
        for (Map<String, Object> row : rows) {
            Object id = valueIgnoreCase(row, ID_COLUMN);
            if (id != null) {
                byId.put(String.valueOf(id), row);
            }
        }
        for (T entity : list) {
            Object id = readField(entity, ID_COLUMN);
            if (id == null) {
                continue;
            }
            Map<String, Object> row = byId.get(String.valueOf(id));
            if (row != null) {
                overlay(entity, row);
            }
        }
        return list;
    }

    /**
     * Overlay the translated property values for the given language onto a single entity.
     *
     * @param <T> the entity type (public fields named after the model properties)
     * @param entity the loaded entity; may be null
     * @param id the entity's identifier (matched against the language table's {@code Id})
     * @param language the target language code or locale tag; null/blank skips translation
     * @param table the BASE table name (the language table is {@code <table>_LANG})
     * @return the same entity, with translated values applied where present
     */
    public static <T> T translateEntity(T entity, Object id, String language, String table) {
        String lang = normalize(language);
        if (entity == null || id == null || lang == null) {
            return entity;
        }
        Map<String, Object> row = languageRow(table, lang, id);
        if (row != null) {
            overlay(entity, row);
        }
        return entity;
    }

    /**
     * Put back, onto an entity about to be written to the base table, the stored base value of every
     * property the read overlay replaces in the given language - the write-side counterpart of
     * {@link #translateEntity(Object, Object, String, String)}. A record read in a translated language
     * and saved whole carries the translations; without this they would overwrite the base values.
     * Exactly the properties the overlay would set are kept: the language row's non-null columns that
     * match an entity field. A language with no row for the entity, or a null/blank language, keeps
     * nothing and leaves the stored row unread.
     *
     * @param <T> the entity type (public fields named after the model properties)
     * @param entity the entity about to be updated; may be null
     * @param id the entity's identifier (matched against the language table's {@code Id})
     * @param language the language code or locale tag the write is made in; null/blank keeps nothing
     * @param table the BASE table name (the language table is {@code <table>_LANG})
     * @param stored reads the stored row, untranslated; asked only when a translation applies
     * @return the same entity, its translated properties carrying the stored base values
     */
    public static <T> T keepBaseValues(T entity, Object id, String language, String table, Supplier<T> stored) {
        String lang = normalize(language);
        if (entity == null || id == null || lang == null) {
            return entity;
        }
        Map<String, Object> row = languageRow(table, lang, id);
        if (row == null) {
            return entity;
        }
        T base = stored.get();
        if (base == null) {
            return entity;
        }
        for (Map.Entry<String, Object> column : row.entrySet()) {
            Field field = overlaidField(entity, column.getKey(), column.getValue());
            if (field == null) {
                continue;
            }
            try {
                field.set(entity, field.get(base));
            } catch (IllegalAccessException e) {
                LOGGER.warn("Cannot keep the base value of field [{}] of [{}]", field.getName(), entity.getClass()
                                                                                                       .getName(),
                        e);
            }
        }
        return entity;
    }

    /**
     * The ids of the base rows whose translation of a property, in the given language, satisfies a
     * condition - what a search in the language the user reads matches against, beside the base column.
     * The property is matched to its language-table column case-insensitively; a property the language
     * table does not carry matches nothing.
     *
     * @param table the BASE table name (the language table is {@code <table>_LANG})
     * @param language the language code or locale tag; null/blank matches nothing
     * @param property the entity property whose translated value is tested
     * @param condition the test applied to each non-null translated value
     * @return the {@code Id} values of the matching language rows, as the database returned them
     */
    public static List<Object> idsWhere(String table, String language, String property, Predicate<String> condition) {
        String lang = normalize(language);
        List<Object> ids = new ArrayList<>();
        if (lang == null) {
            return ids;
        }
        for (Map<String, Object> row : readLanguageRows(table, lang)) {
            Object translated = valueIgnoreCase(row, property);
            Object id = valueIgnoreCase(row, ID_COLUMN);
            if (translated != null && id != null && condition.test(String.valueOf(translated))) {
                ids.add(id);
            }
        }
        return ids;
    }

    /**
     * How completely a multilingual entity is translated: the number of its base rows and, for every
     * language of the application language set ({@code DIRIGIBLE_APPLICATION_LANGUAGES},
     * tenant-overridable) except the first, how many of them have no row of that language in the
     * language table. The first language is the default one, which the base rows themselves hold.
     * Unlike the read overlay, a database failure is not tolerated: an answer that cannot be read is
     * not an answer of "nothing translated".
     *
     * @param table the BASE table name (the language table is {@code <table>_LANG})
     * @param idColumn the base table's primary key column, which the language table's {@code Id}
     *        references
     * @return the coverage, one {@code COUNT} per language
     * @throws IllegalStateException when either table cannot be read
     * @deprecated an application generated before dirigible #9599 asks this; regenerated, it asks
     *             {@link #coverage(String, String, String, List)} with its module's base language and
     *             its translatable columns
     */
    @Deprecated
    public static TranslationCoverage coverage(String table, String idColumn) {
        return coverage(table, idColumn, null, List.of());
    }

    /**
     * How completely a multilingual entity is translated (dirigible #9599): the number of its base rows
     * and, for every language of the application language set ({@code DIRIGIBLE_APPLICATION_LANGUAGES},
     * tenant-overridable) except the base language, how many of them are not translated into it. The
     * base language is the one the base rows hold - the first of its module's {@code languages:}, which
     * a tenant's configuration does not change; without one, the application set's first language. A
     * record is translated into a language only when its row of that language holds a value in every
     * given column: a row that leaves one empty reads that value in the base language. Unlike the read
     * overlay, a database failure is not tolerated: an answer that cannot be read is not an answer of
     * "nothing translated".
     *
     * @param table the BASE table name (the language table is {@code <table>_LANG})
     * @param idColumn the base table's primary key column, which the language table's {@code Id}
     *        references
     * @param baseLanguage the language the base rows hold, or null for the application set's first
     * @param translatedColumns the language table's translatable columns, each of which a translated
     *        row fills
     * @return the coverage, one {@code COUNT} per language, keyed by its primary subtag
     * @throws IllegalStateException when either table cannot be read
     */
    public static TranslationCoverage coverage(String table, String idColumn, String baseLanguage, List<String> translatedColumns) {
        String countAll = "SELECT COUNT(*) FROM \"" + table + "\"";
        StringBuilder translatedRow = new StringBuilder("SELECT 1 FROM \"").append(table)
                                                                           .append(LANGUAGE_TABLE_SUFFIX)
                                                                           .append("\" l WHERE l.\"")
                                                                           .append(ID_COLUMN)
                                                                           .append("\" = b.\"")
                                                                           .append(idColumn)
                                                                           .append("\" AND l.\"")
                                                                           .append(LANGUAGE_COLUMN)
                                                                           .append("\" = ?");
        for (String column : translatedColumns) {
            translatedRow.append(" AND l.\"")
                         .append(column)
                         .append("\" IS NOT NULL");
        }
        String countUntranslated = countAll + " b WHERE NOT EXISTS (" + translatedRow + ")";
        Map<String, Long> untranslated = new LinkedHashMap<>();
        try (Connection connection = Database.getDefaultDataSource()
                                             .getConnection()) {
            long total;
            try (PreparedStatement statement = connection.prepareStatement(countAll)) {
                total = count(statement);
            }
            try (PreparedStatement statement = connection.prepareStatement(countUntranslated)) {
                for (String language : translatedLanguages(baseLanguage)) {
                    statement.setString(1, language);
                    untranslated.put(language, count(statement));
                }
            }
            return new TranslationCoverage(total, untranslated);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the translation coverage of [" + table + "]", e);
        }
    }

    private static long count(PreparedStatement statement) throws SQLException {
        try (ResultSet resultSet = statement.executeQuery()) {
            return resultSet.next() ? resultSet.getLong(1) : 0;
        }
    }

    /**
     * The languages of the application language set a translation can be missing in: every configured
     * code but the base language - the given one, else the first configured - normalized and without
     * repetitions.
     */
    private static List<String> translatedLanguages(String baseLanguage) {
        List<String> languages = ApplicationLanguages.get()
                                                     .stream()
                                                     .map(Translator::normalize)
                                                     .filter(Objects::nonNull)
                                                     .distinct()
                                                     .toList();
        String base = normalize(baseLanguage);
        if (base == null) {
            return languages.stream()
                            .skip(1)
                            .toList();
        }
        return languages.stream()
                        .filter(language -> !language.equals(base))
                        .toList();
    }

    /**
     * Reduce a language to its primary subtag by the one rule ({@link AppLanguage#code()}, #9162):
     * {@code en-US}, {@code en_us} and {@code EN} are {@code en}; the first range of an
     * {@code Accept-Language}-shaped value counts; null for a null, blank or unreadable input.
     */
    private static String normalize(String language) {
        if (language == null) {
            return null;
        }
        return AppLanguage.of(language.split("[,;]")[0])
                          .map(AppLanguage::code)
                          .orElse(null);
    }

    /**
     * Read the whole language table and keep the rows of the requested language. The table name is
     * quoted (platform-created tables carry exact-case quoted identifiers); the language match is done
     * in memory, case-insensitively on both the column name and the code, so hand-created tables with
     * folded identifiers work too. A missing table is tolerated.
     */
    private static List<Map<String, Object>> readLanguageRows(String table, String language) {
        List<Map<String, Object>> rows = new ArrayList<>();
        String languageTable = table + LANGUAGE_TABLE_SUFFIX;
        String script = "SELECT * FROM \"" + languageTable + "\"";
        try (Connection connection = Database.getConnection();
                PreparedStatement statement = connection.prepareStatement(script);
                ResultSet resultSet = statement.executeQuery()) {
            ResultSetMetaData metaData = resultSet.getMetaData();
            int columns = metaData.getColumnCount();
            while (resultSet.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (int i = 1; i <= columns; i++) {
                    row.put(metaData.getColumnLabel(i), resultSet.getObject(i));
                }
                Object rowLanguage = valueIgnoreCase(row, LANGUAGE_COLUMN);
                if (rowLanguage != null && language.equalsIgnoreCase(String.valueOf(rowLanguage)
                                                                           .trim())) {
                    rows.add(row);
                }
            }
        } catch (Throwable e) {
            LOGGER.warn("Entity is marked as language dependent, but its language table [{}] is not accessible", languageTable, e);
        }
        return rows;
    }

    /**
     * Set every language-row column onto the matching entity field (by name, case-insensitively),
     * skipping the {@code GUID}/{@code Id}/{@code Language} bookkeeping columns, null values, and
     * columns without a matching field.
     */
    private static void overlay(Object entity, Map<String, Object> row) {
        for (Map.Entry<String, Object> column : row.entrySet()) {
            Object value = column.getValue();
            Field field = overlaidField(entity, column.getKey(), value);
            if (field == null) {
                continue;
            }
            try {
                field.set(entity, field.getType()
                                       .isAssignableFrom(value.getClass()) ? value : String.valueOf(value));
            } catch (IllegalAccessException e) {
                LOGGER.warn("Cannot overlay translated value onto field [{}] of [{}]", field.getName(), entity.getClass()
                                                                                                              .getName(),
                        e);
            }
        }
    }

    /**
     * The entity field a language-row column overlays, or null when the column overlays nothing: a
     * bookkeeping column, a null value, a column without a matching field, or a value the field can
     * take neither as it is nor as a string.
     */
    private static Field overlaidField(Object entity, String column, Object value) {
        if (value == null || GUID_COLUMN.equalsIgnoreCase(column) || ID_COLUMN.equalsIgnoreCase(column)
                || LANGUAGE_COLUMN.equalsIgnoreCase(column)) {
            return null;
        }
        Field field = fieldIgnoreCase(entity.getClass(), column);
        if (field == null || !(field.getType()
                                    .isAssignableFrom(value.getClass())
                || field.getType() == String.class)) {
            return null;
        }
        return field;
    }

    /** The language row of the given entity id, or null when the language has none. */
    private static Map<String, Object> languageRow(String table, String language, Object id) {
        for (Map<String, Object> row : readLanguageRows(table, language)) {
            Object rowId = valueIgnoreCase(row, ID_COLUMN);
            if (rowId != null && String.valueOf(rowId)
                                       .equals(String.valueOf(id))) {
                return row;
            }
        }
        return null;
    }

    private static Object readField(Object entity, String name) {
        Field field = fieldIgnoreCase(entity.getClass(), name);
        if (field == null) {
            return null;
        }
        try {
            return field.get(entity);
        } catch (IllegalAccessException e) {
            LOGGER.warn("Cannot read field [{}] of [{}]", name, entity.getClass()
                                                                      .getName(),
                    e);
            return null;
        }
    }

    private static Field fieldIgnoreCase(Class<?> type, String name) {
        for (Field field : type.getFields()) {
            if (field.getName()
                     .equalsIgnoreCase(name)) {
                return field;
            }
        }
        return null;
    }

    private static Object valueIgnoreCase(Map<String, Object> row, String column) {
        for (Map.Entry<String, Object> entry : row.entrySet()) {
            if (entry.getKey()
                     .equalsIgnoreCase(column)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
