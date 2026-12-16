/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.listeners.service;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.context.ThreadContextFacade;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The language a message carries is the sending write's: the thread-bound one, else the request's
 * (#9160).
 */
@ExtendWith(MockitoExtension.class)
class OriginatingUserPropertyTest {

    @Mock
    private Message message;

    @Mock
    private HttpServletRequest request;

    private boolean contextSetUp;

    /**
     * Tears down only a context this test set up: an unmatched tearDown leaves the thread's context
     * half-open, and a later test on the same thread then fails reading it.
     */
    @AfterEach
    void tearDown() {
        if (contextSetUp) {
            ThreadContextFacade.tearDown();
        }
    }

    @Test
    void aBoundLanguageWinsOverTheRequests() throws Exception {
        inRequest("bg-BG");
        try (ThreadLanguage.Scope scope = ThreadLanguage.bind("de")) {
            OriginatingUserProperty.stamp(message);
        }
        verify(message).setStringProperty(OriginatingUserProperty.LANGUAGE_PROPERTY_NAME, "de");
    }

    @Test
    void withoutABoundLanguageTheRequestsIsStamped() throws Exception {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        try {
            inRequest("bg-BG,en;q=0.8");
            OriginatingUserProperty.stamp(message);
            // The first range an offered language matches, in the offered form, as every layer reads it
            // (#9162, #9376).
            verify(message).setStringProperty(OriginatingUserProperty.LANGUAGE_PROPERTY_NAME, "bg");
        } finally {
            Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
        }
    }

    @Test
    void aRequestNamingAnyLanguageStampsNone() throws Exception {
        inRequest("*");
        OriginatingUserProperty.stamp(message);
        verify(message, never()).setStringProperty(eq(OriginatingUserProperty.LANGUAGE_PROPERTY_NAME), anyString());
    }

    @Test
    void withNeitherNoLanguageIsStamped() throws JMSException {
        OriginatingUserProperty.stamp(message);
        verify(message, never()).setStringProperty(eq(OriginatingUserProperty.LANGUAGE_PROPERTY_NAME), anyString());
    }

    private void inRequest(String acceptLanguage) throws Exception {
        lenient().when(request.getHeader("Accept-Language"))
                 .thenReturn(acceptLanguage);
        ThreadContextFacade.setUp();
        contextSetUp = true;
        ThreadContextFacade.set(HttpServletRequest.class.getCanonicalName(), request);
    }
}
