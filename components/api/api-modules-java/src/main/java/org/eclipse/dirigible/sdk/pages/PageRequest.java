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
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One request for a server-rendered page, as its {@link PageHandler} sees it. Headers and cookies
 * are read through {@code org.eclipse.dirigible.sdk.http.Request}.
 *
 * @param path the requested path relative to the site, e.g. {@code /product/blue-shirt}
 * @param pathParams the values of the route's variables, by name
 * @param queryParams the query parameters, each with every value it was sent with
 * @param language the language of the page, e.g. {@code en} or {@code bg-BG}
 */
public record PageRequest(String path, Map<String, String> pathParams, Map<String, List<String>> queryParams, String language) {

    /**
     * Creates a request.
     *
     * @param path the requested path relative to the site
     * @param pathParams the values of the route's variables, by name
     * @param queryParams the query parameters
     * @param language the language of the page
     */
    public PageRequest {
        pathParams = Collections.unmodifiableMap(new LinkedHashMap<>(pathParams));
        Map<String, List<String>> query = new LinkedHashMap<>();
        queryParams.forEach((name, values) -> query.put(name, List.copyOf(values)));
        queryParams = Collections.unmodifiableMap(query);
    }

    /**
     * The value of a variable of the route.
     *
     * @param name the variable's name, as written in {@link PageHandler#path()}
     * @return the value
     * @throws IllegalArgumentException when the route declares no such variable
     */
    public String pathParam(String name) {
        String value = pathParams.get(name);
        if (value == null) {
            throw new IllegalArgumentException("The route declares no variable [" + name + "]");
        }
        return value;
    }

    /**
     * The first value of a query parameter.
     *
     * @param name the parameter's name
     * @return the value, or empty when the parameter was not sent
     */
    public Optional<String> queryParam(String name) {
        List<String> values = queryParams.get(name);
        return values == null || values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst());
    }
}
