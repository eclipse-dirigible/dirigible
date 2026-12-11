/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.pages;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What a {@link PageHandler} answers a request with: a page file to render with its data, the fact
 * that there is no such page, or the address the page moved to. Immutable: every method that adds
 * something returns a new result.
 */
public final class PageResult {

    /** What a result stands for. */
    public enum Kind {
        /** A page file rendered with the result's data, answered 200. */
        VIEW,
        /** No such page, answered 404. */
        NOT_FOUND,
        /** The page existed and was removed for good, answered 410. */
        GONE,
        /** The page is somewhere else for now, answered 302. */
        REDIRECT,
        /** The page moved for good, answered 301. */
        PERMANENT_REDIRECT
    }

    private final Kind kind;

    private final String template;

    private final String location;

    private final Map<String, Object> model;

    private final String canonical;

    private final String cacheControl;

    private final boolean indexable;

    private PageResult(Kind kind, String template, String location, Map<String, Object> model, String canonical, String cacheControl,
            boolean indexable) {
        this.kind = kind;
        this.template = template;
        this.location = location;
        this.model = model;
        this.canonical = canonical;
        this.cacheControl = cacheControl;
        this.indexable = indexable;
    }

    /**
     * A page file rendered with the data added through {@link #with(String, Object)}.
     *
     * @param template the page file, relative to the project, e.g. {@code pages/product.ssr.html}
     * @return the result
     */
    public static PageResult view(String template) {
        return new PageResult(Kind.VIEW, Objects.requireNonNull(template, "template"), null, Map.of(), null, null, true);
    }

    /**
     * No such page: the site's not-found page with a 404.
     *
     * @return the result
     */
    public static PageResult notFound() {
        return new PageResult(Kind.NOT_FOUND, null, null, Map.of(), null, null, false);
    }

    /**
     * The page existed and was removed for good: a 410, which tells a search engine to drop it.
     *
     * @return the result
     */
    public static PageResult gone() {
        return new PageResult(Kind.GONE, null, null, Map.of(), null, null, false);
    }

    /**
     * The page is somewhere else for now: a 302.
     *
     * @param location a path of the site starting with {@code /}, or an absolute {@code http(s)} URL
     * @return the result
     */
    public static PageResult redirect(String location) {
        return new PageResult(Kind.REDIRECT, null, Objects.requireNonNull(location, "location"), Map.of(), null, null, false);
    }

    /**
     * The page moved for good: a 301, which a search engine follows and remembers.
     *
     * @param location a path of the site starting with {@code /}, or an absolute {@code http(s)} URL
     * @return the result
     */
    public static PageResult permanentRedirect(String location) {
        return new PageResult(Kind.PERMANENT_REDIRECT, null, Objects.requireNonNull(location, "location"), Map.of(), null, null, false);
    }

    /**
     * Adds a value the page file reads by this name.
     *
     * @param name the name, as the page file writes it
     * @param value the value, may be {@code null}
     * @return a result carrying the value as well
     */
    public PageResult with(String name, Object value) {
        Map<String, Object> extended = new LinkedHashMap<>(model);
        extended.put(Objects.requireNonNull(name, "name"), value);
        return new PageResult(kind, template, location, Collections.unmodifiableMap(extended), canonical, cacheControl, indexable);
    }

    /**
     * Names the one address a search engine should index this page under, when the page answers at
     * several (a list with its sort order in the query, say). Without it the requested path is used.
     *
     * @param pathAndQuery a path of the site starting with {@code /}, with its query when it has one
     * @return a result carrying the address
     */
    public PageResult canonical(String pathAndQuery) {
        return new PageResult(kind, template, location, model, Objects.requireNonNull(pathAndQuery, "pathAndQuery"), cacheControl,
                indexable);
    }

    /**
     * Sets the {@code Cache-Control} header of the answer. Without it the page is answered
     * {@code no-cache}: a cache may keep it and asks whether it changed before every use. Allow a
     * shared cache ({@code public, max-age=60}) only for a page that is the same for every visitor.
     *
     * @param headerValue the header's value
     * @return a result carrying the header
     */
    public PageResult cacheControl(String headerValue) {
        return new PageResult(kind, template, location, model, canonical, Objects.requireNonNull(headerValue, "headerValue"), indexable);
    }

    /**
     * Keeps the page out of search engines: a search result page, a page of a visitor's own data.
     *
     * @return a result marked as not to be indexed
     */
    public PageResult noIndex() {
        return new PageResult(kind, template, location, model, canonical, cacheControl, false);
    }

    /**
     * What the result stands for.
     *
     * @return the kind
     */
    public Kind kind() {
        return kind;
    }

    /**
     * The page file of a {@link Kind#VIEW}.
     *
     * @return the page file, {@code null} for every other kind
     */
    public String template() {
        return template;
    }

    /**
     * The target of a redirect.
     *
     * @return the target, {@code null} for every other kind
     */
    public String location() {
        return location;
    }

    /**
     * The values the page file reads.
     *
     * @return the values by name, unmodifiable
     */
    public Map<String, Object> model() {
        return model;
    }

    /**
     * The address named through {@link #canonical(String)}.
     *
     * @return the address, or {@code null} when the requested path is the one to index
     */
    public String canonical() {
        return canonical;
    }

    /**
     * The value set through {@link #cacheControl(String)}.
     *
     * @return the header's value, or {@code null} for the default
     */
    public String cacheControl() {
        return cacheControl;
    }

    /**
     * Whether a search engine may index the page.
     *
     * @return false for a result that is not a page, or one marked through {@link #noIndex()}
     */
    public boolean indexable() {
        return indexable;
    }
}
