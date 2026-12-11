/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.time.temporal.TemporalAccessor;
import java.util.Currency;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.util.UriUtils;

import tools.jackson.databind.ObjectMapper;

/**
 * The helpers a page file calls by a bare name - {@code url('/products')},
 * {@code t('shop:title', 'Shop')}, {@code json(product)}. The set is closed: a page file reaches
 * the platform through these and nothing else.
 */
final class PageFunctions {

    /** One helper: what it answers for the arguments a page file gave it. */
    @FunctionalInterface
    private interface Helper {

        Object call(RenderContext context, Object[] arguments);
    }

    private final Map<String, Helper> helpers;

    private final ObjectMapper mapper;

    /**
     * Creates the helpers.
     *
     * @param mapper the mapper {@code json()} serializes with
     */
    PageFunctions(ObjectMapper mapper) {
        this.mapper = mapper;
        this.helpers = Map.of( //
                "url", this::url, //
                "asset", this::asset, //
                "file", this::file, //
                "absolute", this::absolute, //
                "t", this::text, //
                "json", (context, arguments) -> json(single("json(value)", arguments)), //
                "js", (context, arguments) -> javaScript(single("js(value)", arguments)), //
                "number", this::number, //
                "money", this::money, //
                "date", this::date);
    }

    /**
     * Whether a name is a helper.
     *
     * @param name the name a page file calls
     * @return true when there is such a helper
     */
    boolean has(String name) {
        return helpers.containsKey(name);
    }

    /**
     * Calls a helper.
     *
     * @param name the helper's name
     * @param context the render the call is part of
     * @param arguments the arguments, as the page file's expressions evaluated them
     * @return the helper's answer
     * @throws IllegalArgumentException when the helper is called with arguments it does not take
     */
    Object call(String name, RenderContext context, Object[] arguments) {
        return helpers.get(name)
                      .call(context, arguments);
    }

    private Object url(RenderContext context, Object[] arguments) {
        if (arguments.length == 0 || !(arguments[0] instanceof String path) || !path.startsWith("/")) {
            throw new IllegalArgumentException("url(path, segments...) takes a path of the site starting with [/]");
        }
        StringBuilder link = new StringBuilder(path);
        for (int index = 1; index < arguments.length; index++) {
            if (arguments[index] == null) {
                throw new IllegalArgumentException("url(path, segments...) was given nothing for segment " + index);
            }
            if (link.charAt(link.length() - 1) != '/') {
                link.append('/');
            }
            link.append(UriUtils.encodePathSegment(String.valueOf(arguments[index]), StandardCharsets.UTF_8));
        }
        return context.links()
                      .page(link.toString());
    }

    private Object asset(RenderContext context, Object[] arguments) {
        if (!(single("asset(path)", arguments) instanceof String path) || path.isBlank()) {
            throw new IllegalArgumentException("asset(path) takes the path of a file of the project");
        }
        return context.links()
                      .asset(path);
    }

    private Object file(RenderContext context, Object[] arguments) {
        if (!(single("file(path)", arguments) instanceof String path) || !path.startsWith("/") || path.length() == 1) {
            throw new IllegalArgumentException("file(path) takes the path of a public file in the document store, starting with [/]");
        }
        return context.links()
                      .file(path);
    }

    private Object absolute(RenderContext context, Object[] arguments) {
        if (!(single("absolute(link)", arguments) instanceof String link) || link.isBlank()) {
            throw new IllegalArgumentException("absolute(link) takes a link");
        }
        return context.links()
                      .absolute(link);
    }

    private Object text(RenderContext context, Object[] arguments) {
        boolean parameterized = arguments.length == 3 && arguments[2] instanceof Map;
        if ((arguments.length != 2 && !parameterized) || !(arguments[0] instanceof String key)
                || !(arguments[1] instanceof String fallback)) {
            throw new IllegalArgumentException("t(key, fallback, {name: value}) takes a catalog key, the default text and optional values");
        }
        Map<String, Object> parameters = new LinkedHashMap<>();
        if (parameterized) {
            ((Map<?, ?>) arguments[2]).forEach((name, value) -> parameters.put(String.valueOf(name), value));
        }
        return context.messages()
                      .text(key, fallback, parameters);
    }

    private String json(Object value) {
        return PageEscapes.scriptSafe(mapper.writeValueAsString(value));
    }

    /**
     * A value as a JavaScript expression: a text as a string literal, a number or a boolean as itself,
     * anything structured as its JSON, which is a JavaScript literal too.
     */
    private String javaScript(Object value) {
        return switch (value) {
            case null -> "null";
            case Boolean bool -> bool.toString();
            case CharSequence text -> PageEscapes.javaScriptString(text.toString());
            case Character character -> PageEscapes.javaScriptString(character.toString());
            case Enum<?> constant -> PageEscapes.javaScriptString(constant.name());
            case BigDecimal decimal -> decimal.toPlainString();
            case Double real when !Double.isFinite(real) -> throw new IllegalArgumentException("js(value) cannot write [" + real + "]");
            case Float real when !Float.isFinite(real) -> throw new IllegalArgumentException("js(value) cannot write [" + real + "]");
            case Number number -> number.toString();
            default -> json(value);
        };
    }

    private Object number(RenderContext context, Object[] arguments) {
        if (arguments.length == 0 || arguments.length > 2 || (arguments.length == 2 && !(arguments[1] instanceof String))) {
            throw new IllegalArgumentException("number(value, pattern) takes a number and an optional pattern");
        }
        if (arguments[0] == null) {
            return "";
        }
        Number value = numberOf("number(value, pattern)", arguments[0]);
        NumberFormat format =
                arguments.length == 2 ? new DecimalFormat((String) arguments[1], DecimalFormatSymbols.getInstance(context.locale()))
                        : NumberFormat.getNumberInstance(context.locale());
        return format.format(value);
    }

    private Object money(RenderContext context, Object[] arguments) {
        if (arguments.length != 2 || !(arguments[1] instanceof String currency)) {
            throw new IllegalArgumentException("money(value, currency) takes an amount and a currency code");
        }
        if (arguments[0] == null) {
            return "";
        }
        NumberFormat format = NumberFormat.getCurrencyInstance(context.locale());
        format.setCurrency(Currency.getInstance(currency));
        return format.format(numberOf("money(value, currency)", arguments[0]));
    }

    private Object date(RenderContext context, Object[] arguments) {
        if (arguments.length == 0 || arguments.length > 2 || (arguments.length == 2 && !(arguments[1] instanceof String))) {
            throw new IllegalArgumentException("date(value, pattern) takes a date and an optional pattern");
        }
        if (arguments[0] == null) {
            return "";
        }
        DateTimeFormatter format = arguments.length == 2 ? DateTimeFormatter.ofPattern((String) arguments[1], context.locale())
                : DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                                   .withLocale(context.locale());
        return format.format(temporalOf(arguments[0]));
    }

    /** A point in time is shown in the time zone of the instance. */
    private static TemporalAccessor temporalOf(Object value) {
        return switch (value) {
            case Date date -> Instant.ofEpochMilli(date.getTime())
                                     .atZone(ZoneId.systemDefault());
            case Instant instant -> instant.atZone(ZoneId.systemDefault());
            case TemporalAccessor temporal -> temporal;
            default -> throw new IllegalArgumentException("date(value, pattern) cannot read a [" + value.getClass()
                                                                                                        .getSimpleName()
                    + "] as a date");
        };
    }

    private static Number numberOf(String usage, Object value) {
        if (value instanceof Number number) {
            return number;
        }
        throw new IllegalArgumentException(usage + " cannot read a [" + value.getClass()
                                                                             .getSimpleName()
                + "] as a number");
    }

    private static Object single(String usage, Object[] arguments) {
        if (arguments.length != 1) {
            throw new IllegalArgumentException(usage + " takes one argument");
        }
        return arguments[0];
    }
}
