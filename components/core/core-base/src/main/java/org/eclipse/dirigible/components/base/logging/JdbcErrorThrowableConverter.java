/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.logging;

import java.sql.SQLException;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import ch.qos.logback.classic.pattern.ExtendedThrowableProxyConverter;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.StackTraceElementProxy;
import ch.qos.logback.classic.spi.ThrowableProxy;

/**
 * Renders a logged throwable without the driver's message of an integrity constraint violation or a
 * data exception of its chain (dirigible #9219).
 *
 * <p>
 * A fault is logged with its throwable wherever it is caught, and when the database refused its
 * statement the cause chain ends in the driver's {@link SQLException}, whose message quotes the
 * refused data - H2's {@code ... VALUES ( 'ann@example.com' )}, PostgreSQL's
 * {@code Detail: Key ("EMAIL")=(ann@example.com) already exists.} - and Hibernate's and Spring's
 * exceptions above it repeat that message in their own. For every {@link SQLException} of SQLState
 * class 23 or 22 in the chain (causes, suppressed exceptions and next exceptions), that message is
 * replaced wherever the chain quotes it by what {@link JdbcErrorLogFilter} logs for the same error:
 * the error code, the SQLState and, where it can be read apart from the data, the constraint. The
 * exceptions, their classes and their stack frames are rendered as before; any other message is
 * left as it is.
 *
 * <p>
 * Registered as {@code %redactedEx} in the logback configuration, beside {@code %redactedMsg}
 * ({@link JdbcErrorMessageConverter}) for a log line that quotes the exception's message too. A
 * throwable that reaches the event only as a copy, without the exception itself, is rendered as it
 * is.
 */
public class JdbcErrorThrowableConverter extends ExtendedThrowableProxyConverter {

    /** A message that quotes a shorter one is replaced whole. */
    private static final Comparator<String> LONGEST_FIRST = Comparator.comparingInt(String::length)
                                                                      .reversed()
                                                                      .thenComparing(Comparator.naturalOrder());

    @Override
    protected String throwableProxyToString(IThrowableProxy throwable) {
        return super.throwableProxyToString(withoutDriverMessages(throwable));
    }

    /**
     * The throwable as it is to be logged.
     *
     * @param throwable the throwable of a logging event, may be {@code null}
     * @return the throwable, with the driver's message of an integrity constraint violation or a data
     *         exception of its chain replaced wherever the chain quotes it
     */
    public static IThrowableProxy withoutDriverMessages(IThrowableProxy throwable) {
        Replacements replacements = replacementsOf(throwable);
        return replacements.isEmpty() ? throwable : new Redacted(throwable, replacements);
    }

    /**
     * A text logged with a throwable, as it is to be logged.
     *
     * @param text the text, may be {@code null}
     * @param throwable the throwable logged with it, may be {@code null}
     * @return the text, with the driver's message of an integrity constraint violation or a data
     *         exception of the throwable's chain replaced wherever the text quotes it
     */
    public static String withoutDriverMessages(String text, IThrowableProxy throwable) {
        if (text == null || throwable == null) {
            return text;
        }
        return replacementsOf(throwable).apply(text);
    }

    private static Replacements replacementsOf(IThrowableProxy throwable) {
        if (!(throwable instanceof ThrowableProxy proxy)) {
            return Replacements.NONE;
        }
        Map<String, String> summaries = new TreeMap<>(LONGEST_FIRST);
        collect(proxy.getThrowable(), summaries, Collections.newSetFromMap(new IdentityHashMap<>()));
        return summaries.isEmpty() ? Replacements.NONE : new Replacements(summaries);
    }

    private static void collect(Throwable failure, Map<String, String> summaries, Set<Throwable> seen) {
        if (failure == null || !seen.add(failure)) {
            return;
        }
        if (failure instanceof SQLException error) {
            String message = error.getMessage();
            String summary = JdbcErrorLogFilter.summaryOf(error);
            if (summary != null && message != null && !message.isBlank()) {
                summaries.putIfAbsent(message, summary);
            }
            collect(error.getNextException(), summaries, seen);
        }
        for (Throwable suppressed : failure.getSuppressed()) {
            collect(suppressed, summaries, seen);
        }
        collect(failure.getCause(), summaries, seen);
    }

    /** The driver's messages of a chain, each with the summary that replaces it. */
    private static final class Replacements {

        private static final Replacements NONE = new Replacements(Map.of());

        private final Map<String, String> summaries;
        private final Pattern quoted;

        private Replacements(Map<String, String> summaries) {
            this.summaries = summaries;
            this.quoted = summaries.isEmpty() ? null
                    : Pattern.compile(summaries.keySet()
                                               .stream()
                                               .map(Pattern::quote)
                                               .collect(Collectors.joining("|")));
        }

        private boolean isEmpty() {
            return quoted == null;
        }

        private String apply(String text) {
            if (text == null || quoted == null) {
                return text;
            }
            // one pass, so that a summary put in is never searched again
            return quoted.matcher(text)
                         .replaceAll(match -> Matcher.quoteReplacement(summaries.get(match.group())));
        }
    }

    /** A throwable of the chain whose messages are redacted, everything else as it is. */
    private static final class Redacted implements IThrowableProxy {

        private final IThrowableProxy throwable;
        private final Replacements replacements;

        private Redacted(IThrowableProxy throwable, Replacements replacements) {
            this.throwable = throwable;
            this.replacements = replacements;
        }

        @Override
        public String getMessage() {
            return replacements.apply(throwable.getMessage());
        }

        @Override
        public String getOverridingMessage() {
            return replacements.apply(throwable.getOverridingMessage());
        }

        @Override
        public String getClassName() {
            return throwable.getClassName();
        }

        @Override
        public StackTraceElementProxy[] getStackTraceElementProxyArray() {
            return throwable.getStackTraceElementProxyArray();
        }

        @Override
        public int getCommonFrames() {
            return throwable.getCommonFrames();
        }

        @Override
        public IThrowableProxy getCause() {
            IThrowableProxy cause = throwable.getCause();
            return cause == null ? null : new Redacted(cause, replacements);
        }

        @Override
        public IThrowableProxy[] getSuppressed() {
            IThrowableProxy[] suppressed = throwable.getSuppressed();
            if (suppressed == null) {
                return null;
            }
            IThrowableProxy[] redacted = new IThrowableProxy[suppressed.length];
            for (int i = 0; i < suppressed.length; i++) {
                redacted[i] = new Redacted(suppressed[i], replacements);
            }
            return redacted;
        }

        @Override
        public boolean isCyclic() {
            return throwable.isCyclic();
        }
    }
}
