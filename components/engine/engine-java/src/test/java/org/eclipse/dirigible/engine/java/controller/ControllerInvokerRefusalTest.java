/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.eclipse.dirigible.components.base.refusal.RefusalMessages;
import org.eclipse.dirigible.repository.api.ICollection;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.sdk.db.ConfirmationRequiredException;
import org.eclipse.dirigible.sdk.db.Warning;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Post;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.http.HttpServletResponse;
import tools.jackson.databind.ObjectMapper;

/**
 * dirigible #9545: a platform {@link Refusal} thrown from a controller method's body is answered
 * like one thrown while its parameters are bound - its status, its key, its sentence in the
 * request's language - never as a 500 fault.
 */
class ControllerInvokerRefusalTest {

    static final String KEY = "app:refusals.issues.completeFromIssuesPage";

    static final String TEXT = "Complete this task from the issue's page.";

    private static final String BG = "Завършете тази задача от страницата на сигнала.";

    @BeforeEach
    void offer() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @AfterEach
    void restore() {
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
    }

    @Test
    void a_refusal_from_a_method_body_is_answered_409_with_its_key_in_the_requests_language() throws Exception {
        ControllerInvoker invoker = new ControllerInvoker(new StaticListableBeanFactory().getBeanProvider(ObjectMapper.class),
                provider(refusalMessages(registry())));
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/complete");
        request.addHeader("Accept-Language", "bg");
        MockHttpServletResponse response = new MockHttpServletResponse();

        invoker.invoke(new RouteMatch(entry(), route("complete"), Map.of()), request, response);

        assertEquals(HttpStatus.CONFLICT.value(), response.getStatus(), response.getContentAsString());
        Map<?, ?> body = new ObjectMapper().readValue(response.getContentAsString(StandardCharsets.UTF_8), Map.class);
        assertEquals(KEY, body.get("messageKey"));
        assertEquals(BG, body.get("message"));
        assertEquals("Conflict", body.get("error"));
    }

    @Test
    void without_a_translator_the_refusal_keeps_its_default_text() throws Exception {
        ControllerInvoker invoker = new ControllerInvoker(new ObjectMapper());
        MockHttpServletResponse response = new MockHttpServletResponse();

        invoker.invoke(new RouteMatch(entry(), route("complete"), Map.of()), new MockHttpServletRequest(), response);

        assertEquals(HttpStatus.CONFLICT.value(), response.getStatus());
        Map<?, ?> body = new ObjectMapper().readValue(response.getContentAsString(StandardCharsets.UTF_8), Map.class);
        assertEquals(TEXT, body.get("message"));
        assertEquals(KEY, body.get("messageKey"));
    }

    @Test
    void a_fault_from_a_method_body_is_still_500_without_its_text() throws Exception {
        ControllerInvoker invoker = new ControllerInvoker(new ObjectMapper());
        MockHttpServletResponse response = new MockHttpServletResponse();

        invoker.invoke(new RouteMatch(entry(), route("fail"), Map.of()), new MockHttpServletRequest(), response);

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR.value(), response.getStatus());
        assertFalse(response.getContentAsString()
                            .contains("secret"),
                response.getContentAsString());
    }

    /** CR-9: a confirmation body that cannot be written is logged with its throwable. */
    @Test
    void a_confirmation_body_that_cannot_be_written_is_logged_with_its_throwable() throws Exception {
        Logger log = (Logger) LoggerFactory.getLogger(ControllerInvoker.class);
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        log.addAppender(logged);
        try {
            HttpServletResponse response = mock(HttpServletResponse.class);
            IOException broken = new IOException("connection reset");
            when(response.getOutputStream()).thenThrow(broken);

            new ControllerInvoker(new ObjectMapper()).invoke(new RouteMatch(entry(), route("confirm"), Map.of()),
                    new MockHttpServletRequest(), response);

            ILoggingEvent warning = logged.list.stream()
                                               .filter(event -> event.getLevel() == Level.WARN)
                                               .findFirst()
                                               .orElseThrow();
            assertEquals("connection reset", warning.getThrowableProxy()
                                                    .getMessage());
        } finally {
            log.detachAppender(logged);
        }
    }

    private static ControllerEntry entry() {
        ControllerClassConsumer consumer = new ControllerClassConsumer(new ControllerRouter(), Optional.empty(),
                org.eclipse.dirigible.engine.java.component.TestComponentContainers.of(Refusing.class));
        return consumer.build(ControllerInvokerBindingTest.loaded(Refusing.class));
    }

    private static Route route(String name) {
        return entry().routes()
                      .stream()
                      .filter(r -> r.method()
                                    .getName()
                                    .equals(name))
                      .findFirst()
                      .orElseThrow();
    }

    /** The platform's translator, over a registry with a bg-BG catalog of project {@code app}. */
    static RefusalMessages refusalMessages(IRepository registry) throws ReflectiveOperationException {
        Constructor<RefusalMessages> constructor = RefusalMessages.class.getDeclaredConstructor(ObjectProvider.class);
        constructor.setAccessible(true);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("repository", registry);
        return constructor.newInstance(beans.getBeanProvider(IRepository.class));
    }

    static ObjectProvider<RefusalMessages> provider(RefusalMessages messages) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("refusalMessages", messages);
        return beans.getBeanProvider(RefusalMessages.class);
    }

    static IRepository registry() throws IOException {
        IResource catalog = mock(IResource.class);
        when(catalog.getContent()).thenReturn(
                ("{ \"refusals\": { \"issues\": { \"completeFromIssuesPage\": \"" + BG + "\" } } }").getBytes(StandardCharsets.UTF_8));
        ICollection locale = mock(ICollection.class);
        when(locale.getResourcesNames()).thenReturn(List.of("app.json"));
        when(locale.getResource("app.json")).thenReturn(catalog);
        ICollection i18n = mock(ICollection.class);
        when(i18n.exists()).thenReturn(true);
        when(i18n.getCollectionsNames()).thenReturn(List.of("bg-BG"));
        when(i18n.getCollection("bg-BG")).thenReturn(locale);
        IRepository repository = mock(IRepository.class);
        when(repository.getCollection(anyString())).thenReturn(mock(ICollection.class));
        when(repository.getCollection(IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/app/i18n")).thenReturn(i18n);
        return repository;
    }

    @Controller
    static class Refusing {

        @Post("/complete")
        public String complete() {
            throw Refusal.conflict(KEY, TEXT);
        }

        @Post("/confirm")
        public String confirm() {
            throw new ConfirmationRequiredException(List.of(new Warning("W1", "Are you sure?")));
        }

        @Post("/fail")
        public String fail() {
            throw new IllegalStateException("secret internal state");
        }
    }
}
