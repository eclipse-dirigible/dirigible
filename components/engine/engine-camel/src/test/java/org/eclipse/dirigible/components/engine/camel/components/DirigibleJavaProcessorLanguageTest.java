/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.camel.components;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.apache.camel.CamelContext;
import org.apache.camel.Exchange;
import org.apache.camel.spi.Registry;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * An exchange ends with the language its thread had when it started (#9693): the client processor
 * may set one and not clear it, and the next exchange on the thread would read in it.
 */
class DirigibleJavaProcessorLanguageTest {

    @AfterEach
    void clearThread() {
        ThreadLanguage.clear();
    }

    @Test
    void aLanguageTheProcessorLeavesIsGoneAfterTheExchange() {
        new DirigibleJavaProcessor("client.Processor").process(exchangeWhoseProcessorSets("bg", false));

        assertThat(ThreadLanguage.get()).isEmpty();
    }

    @Test
    void anExchangeStartedWithALanguageKeepsIt() {
        try (ThreadLanguage.Scope request = ThreadLanguage.bind("en")) {
            new DirigibleJavaProcessor("client.Processor").process(exchangeWhoseProcessorSets("bg", false));

            assertThat(ThreadLanguage.get()).contains("en");
        }
    }

    @Test
    void aProcessorThatThrowsLeavesTheLanguageAsItFoundIt() {
        try (ThreadLanguage.Scope request = ThreadLanguage.bind("en")) {
            assertThatThrownBy(
                    () -> new DirigibleJavaProcessor("client.Processor").process(exchangeWhoseProcessorSets("bg", true))).isInstanceOf(
                            DirigibleJavaException.class);

            assertThat(ThreadLanguage.get()).contains("en");
        }
    }

    /** An exchange whose client processor sets the language, and throws when asked to. */
    private static Exchange exchangeWhoseProcessorSets(String language, boolean fails) {
        DirigibleJavaInvoker invoker = mock(DirigibleJavaInvoker.class);
        doAnswer(invocation -> {
            ThreadLanguage.set(language);
            if (fails) {
                throw new IllegalStateException("the processor failed");
            }
            return null;
        }).when(invoker)
          .invoke(any(Exchange.class), anyString());
        Registry registry = mock(Registry.class);
        when(registry.findSingleByType(DirigibleJavaInvoker.class)).thenReturn(invoker);
        CamelContext context = mock(CamelContext.class);
        when(context.getRegistry()).thenReturn(registry);
        Exchange exchange = mock(Exchange.class);
        when(exchange.getContext()).thenReturn(context);
        return exchange;
    }
}
