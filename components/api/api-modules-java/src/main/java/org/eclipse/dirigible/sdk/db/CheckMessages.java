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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.api.platform.RepositoryFacade;
import org.eclipse.dirigible.components.base.i18n.CatalogMessages;
import org.eclipse.dirigible.components.base.i18n.EffectiveLanguage;
import org.eclipse.dirigible.components.base.i18n.PluralCategories;

import com.google.gson.JsonElement;

/**
 * Resolves a generated {@code checks:} message for the language of the request (issue #7611), or of
 * the user whose write raised the event being handled (#8776) - the refusal a generated controller
 * or repository throws, and the warning it asks the person saving to confirm.
 *
 * <p>
 * A check message takes part in the module's i18n exactly like a label: the generator writes its
 * default-language text into the module's en-US catalog ({@code i18n/en-US/<model>.model.json})
 * under {@code <catalog prefix>.checks.<key>}, and a language catalog of the module
 * ({@code i18n/bg-BG/<model>.model.json}, or any other catalog file in that language's folder)
 * translates it under the same key. The text is resolved in this order:
 * <ol>
 * <li>the request language's own catalog - an overlay a translator maintains;</li>
 * <li>for a sentence the platform shares between every model (a {@code checks.<key>} the platform
 * catalog {@code application-core:generated.checks} carries - a required value, a status move, a
 * locked record, dirigible #8775), the platform's translation in that language;</li>
 * <li>the default-language text, the one the model authors.</li>
 * </ol>
 * Placeholders ({@code {count}}, {@code {match}}, a value of the record such as
 * {@code {taxRateCap}} or {@code {Category.code}} (#8665), and their i18next spelling
 * {@code {{count}}}) are interpolated AFTER translation, so a translation may move them.
 *
 * <p>
 * Two pieces of i18next's grammar work here as they do in the browser (#8777), so a catalog entry
 * reads the same on both sides:
 * <ul>
 * <li><b>plural forms</b> - when the parameters carry a whole-number {@code count}, the catalog's
 * {@code <key>_one} / {@code _few} / {@code _many} / {@code _other} entry the language's CLDR rule
 * picks wins over the plain {@code <key>}, which stays the fallback, so a catalog without suffixed
 * entries keeps working;</li>
 * <li><b>{@code {name, lowercase}}</b> (and {@code {{name, lowercase}}}) - a label that sits inside
 * a sentence, lower-cased word by word except a word in capitals (an acronym such as ДДС), the rule
 * of the browser's {@code lowercase} formatter (#8133). Only the catalog phrase that opts in is
 * affected.</li>
 * </ul>
 *
 * <p>
 * Resolution never fails the refusal it serves: a catalog that cannot be read is skipped and the
 * next source used.
 */
public final class CheckMessages {


    /** The segment of a fully qualified key that starts a catalog's check messages. */
    private static final String CHECKS_SEGMENT = ".checks.";

    /**
     * The platform catalog the sentences shared by every model are translated in - the
     * {@code generated} section of {@code application-core/i18n/<locale>/generated.json}, the same
     * catalog a generated page's own catalog falls back to.
     */
    static final String PLATFORM_CATALOG = "application-core:generated";

    /**
     * Reads the request language's own catalog entry for a key - the platform's reader, by this class's
     * name.
     */
    @FunctionalInterface
    interface CatalogReader extends CatalogMessages.CatalogReader {
    }

    private CheckMessages() {}

    /**
     * The refusal of a failed check, its message resolved for the request's language.
     *
     * @param catalogKey the message's fully qualified catalog key
     * @param text the default-language text
     * @param params the placeholder values, as alternating name and value
     * @return the exception to throw - mapped to HTTP 400 carrying the key and the parameters
     */
    public static ValidationException refusal(String catalogKey, String text, Object... params) {
        Map<String, Object> values = params(params);
        return new ValidationException(resolve(language(), CheckMessages::readCatalog, catalogKey, text, values), catalogKey, values);
    }

    /**
     * The refusal of a failed check about one property - a {@code compare} or {@code requiredWhen}
     * naming its {@code field:} (dirigible #8597) - its message resolved for the request's language.
     *
     * @param field the property the check is about
     * @param catalogKey the message's fully qualified catalog key
     * @param text the default-language text
     * @param params the placeholder values, as alternating name and value
     * @return the exception to throw - mapped to HTTP 400 carrying the key, the parameters and the
     *         field
     */
    public static ValidationException fieldRefusal(String field, String catalogKey, String text, Object... params) {
        Map<String, Object> values = params(params);
        return new ValidationException(resolve(language(), CheckMessages::readCatalog, catalogKey, text, values), catalogKey, values,
                field);
    }

    /**
     * The warning of a soft check, its message resolved for the request's language.
     *
     * @param code the warning's confirmation code
     * @param catalogKey the message's fully qualified catalog key
     * @param text the default-language text
     * @param params the placeholder values, as alternating name and value
     * @return the warning
     */
    public static Warning warning(String code, String catalogKey, String text, Object... params) {
        Map<String, Object> values = params(params);
        return new Warning(code, resolve(language(), CheckMessages::readCatalog, catalogKey, text, values), catalogKey, values);
    }

    /**
     * A message resolved for the request's language.
     *
     * @param catalogKey the message's fully qualified catalog key
     * @param text the default-language text
     * @param params the placeholder values, as alternating name and value
     * @return the resolved, interpolated text
     */
    public static String message(String catalogKey, String text, Object... params) {
        return resolve(language(), CheckMessages::readCatalog, catalogKey, text, params(params));
    }

    /**
     * A message resolved for a language the caller names: the language a notification is delivered in
     * (#8787), which is its recipient's, not the language of the user or event whose work sends it.
     *
     * @param language the language to resolve in; {@code null} or blank resolves to the default text
     * @param catalogKey the message's fully qualified catalog key
     * @param text the default-language text
     * @param params the placeholder values, as alternating name and value
     * @return the resolved, interpolated text
     */
    public static String messageIn(String language, String catalogKey, String text, Object... params) {
        return resolve(language, CheckMessages::readCatalog, catalogKey, text, params(params));
    }

    /**
     * Resolves a message: the language's catalog, else the default text - and interpolates the
     * placeholders into the winner.
     *
     * @param language the request language, may be blank
     * @param catalogs the catalog reader
     * @param catalogKey the fully qualified catalog key, may be {@code null}
     * @param text the default-language text
     * @param params the placeholder values
     * @return the resolved text
     */
    static String resolve(String language, CatalogReader catalogs, String catalogKey, String text, Map<String, Object> params) {
        // singletonMap: a text may be null (a label nobody gave), which Map.of refuses.
        return resolve(language, catalogs, catalogKey, Collections.singletonMap(PluralCategories.OTHER, text), params);
    }

    /**
     * The platform catalog's key of a model's check message - {@code <project>:<prefix>.checks.<key>}
     * becomes {@code application-core:generated.checks.<key>}; {@code null} for a key that names no
     * check message. A message the platform does not share (an authored one, keyed by its entity) is
     * simply not found there.
     *
     * @param catalogKey the model's fully qualified key
     * @return the platform's key, or {@code null}
     */
    static String platformKey(String catalogKey) {
        int checks = catalogKey.lastIndexOf(CHECKS_SEGMENT);
        return checks < 0 ? null : PLATFORM_CATALOG + catalogKey.substring(checks);
    }

    /**
     * The fully qualified key of a check message: under the model's catalog, or - for a refusal built
     * without one, by hand-written code - the platform's shared sentence of the same key (#9544).
     *
     * @param catalog the model catalog ({@code <project>:<catalog prefix>}), may be {@code null}
     * @param key the key under the catalog's {@code checks}
     * @return the fully qualified key
     */
    static String checkKey(String catalog, String key) {
        return (catalog == null || catalog.isBlank() ? PLATFORM_CATALOG : catalog) + CHECKS_SEGMENT + key;
    }

    /**
     * Resolves a message whose default text has plural forms: the language's catalog - the key itself,
     * then the platform's shared sentence of a check message - else the default text, through the one
     * catalog mechanism of the platform ({@link CatalogMessages}).
     *
     * @param language the request language, may be blank
     * @param catalogs the catalog reader
     * @param catalogKey the fully qualified catalog key, may be {@code null}
     * @param texts the default-language text by CLDR plural category; {@code other} is required
     * @param params the placeholder values
     * @return the resolved text
     */
    static String resolve(String language, CatalogReader catalogs, String catalogKey, Map<String, String> texts,
            Map<String, Object> params) {
        List<String> keys = new ArrayList<>(2);
        if (catalogKey != null) {
            keys.add(catalogKey);
            String platformKey = platformKey(catalogKey);
            if (!catalogKey.equals(platformKey)) {
                keys.add(platformKey);
            }
        }
        return CatalogMessages.resolve(language, catalogs, keys, texts, params);
    }

    /**
     * Interpolates {@code {name}} and {@code {{name}}} placeholders in the default language.
     *
     * @param text the text
     * @param params the values
     * @return the interpolated text
     * @see #interpolate(String, Map, String)
     */
    static String interpolate(String text, Map<String, Object> params) {
        return interpolate(text, params, CatalogMessages.DEFAULT_LANGUAGE);
    }

    /**
     * Interpolates {@code {name}} and {@code {{name}}} placeholders, each optionally formatted.
     *
     * @param text the text
     * @param params the values
     * @param language the language of the text
     * @return the interpolated text
     * @see CatalogMessages#interpolate(String, Map, String)
     */
    static String interpolate(String text, Map<String, Object> params, String language) {
        return CatalogMessages.interpolate(text, params, language);
    }

    /**
     * A label lower-cased for the inside of a sentence.
     *
     * @param value the label
     * @param language the language whose case rules apply
     * @return the lower-cased label
     * @see CatalogMessages#lowercase(String, String)
     */
    static String lowercase(String value, String language) {
        return CatalogMessages.lowercase(value, language);
    }

    /**
     * The alternating name/value arguments as a map.
     *
     * @param params name, value, name, value...
     * @return the map, in argument order
     */
    static Map<String, Object> params(Object... params) {
        return CatalogMessages.params(params);
    }

    /**
     * The language to resolve in ({@link EffectiveLanguage#current()}, #9162) - the thread-bound one (a
     * render's override, or the language of the user whose write raised the event being handled,
     * #8776), else the request's {@code Accept-Language}, else the installation's default: a job's
     * refusal reads in the language its {@code notify:} mail does.
     */
    static String language() {
        return EffectiveLanguage.current();
    }

    /**
     * Reads a key from the registry catalogs of its project in one language.
     *
     * @param language the language tag
     * @param catalogKey the fully qualified key
     * @return the catalog text, or {@code null}
     * @see CatalogMessages#readRegistryCatalog(java.util.function.Function, String, String)
     */
    static String readCatalog(String language, String catalogKey) {
        return CatalogMessages.readRegistryCatalog(RepositoryFacade::getCollection, language, catalogKey);
    }

    /**
     * The locale folder for a language.
     *
     * @param folders the folder names under {@code i18n/}
     * @param language the language tag
     * @return the folder, or {@code null} when none matches
     */
    static String localeFolder(List<String> folders, String language) {
        return CatalogMessages.localeFolder(folders, language);
    }

    /**
     * Walks a dotted path through a parsed catalog.
     *
     * @param root the catalog
     * @param path the path segments
     * @return the string at the path, or {@code null}
     */
    static String lookup(JsonElement root, String[] path) {
        return CatalogMessages.lookup(root, path);
    }
}
