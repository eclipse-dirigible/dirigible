/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.tests.framework.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import org.junit.jupiter.api.Test;

class InMemoryAppenderTest {

    @Test
    void aMessageLoggedByAnotherThreadDuringAReadDoesNotFailIt() {
        InMemoryAppender appender = new InMemoryAppender();
        appender.setContext(new LoggerContext());
        appender.start();

        appender.doAppend(new AppendingWhileRead(appender));
        appender.doAppend(event("second"));

        assertThat(appender.contains("second", Level.INFO)).isTrue();
        assertThat(appender.getLoggedMessages()).containsExactly("first", "second", "logged during the read");
    }

    private static LoggingEvent event(String message) {
        LoggingEvent event = new LoggingEvent();
        event.setLevel(Level.INFO);
        event.setMessage(message);
        return event;
    }

    /** An event whose inspection by the reader lets another thread log, once. */
    private static final class AppendingWhileRead extends LoggingEvent {

        private final InMemoryAppender appender;
        private boolean appended;

        AppendingWhileRead(InMemoryAppender appender) {
            this.appender = appender;
            setLevel(Level.INFO);
            setMessage("first");
        }

        @Override
        public String toString() {
            if (!appended) {
                appended = true;
                Thread logging = new Thread(() -> appender.doAppend(event("logged during the read")));
                logging.start();
                try {
                    logging.join();
                } catch (InterruptedException e) {
                    Thread.currentThread()
                          .interrupt();
                    throw new IllegalStateException("Interrupted while another thread was logging", e);
                }
            }
            return super.toString();
        }
    }
}
