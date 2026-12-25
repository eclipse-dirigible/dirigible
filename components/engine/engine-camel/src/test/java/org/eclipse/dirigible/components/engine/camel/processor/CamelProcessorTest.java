/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.camel.processor;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.apache.camel.component.platform.http.springboot.CamelRequestHandlerMapping;
import org.apache.camel.spring.boot.CamelSpringBootApplicationController;
import org.apache.camel.spring.boot.SpringBootCamelContext;
import org.eclipse.dirigible.components.engine.camel.domain.Camel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.context.support.GenericApplicationContext;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Every change of a route file reloads the routes of all files, so whatever a file adds to the
 * context besides its routes has to be gone before the next load (#9402).
 */
class CamelProcessorTest {

    /** A shared error handler, and a route that relies on it. */
    private static final String RETRY_POLICY = """
            - routeConfiguration:
                id: retry-policy
                onException:
                  - onException:
                      exception:
                        - java.io.IOException
                      redeliveryPolicy:
                        maximumRedeliveries: "3"
                        redeliveryDelay: "0"
                      handled:
                        constant: "true"
                      steps:
                        - setBody:
                            constant: recovered
            - route:
                id: configured
                routeConfigurationId: retry-policy
                from:
                  uri: direct:configured
                  steps:
                    - throwException:
                        exceptionType: java.io.IOException
                        message: unavailable
            """;

    /** An error handler for every route, as it has no id, and a route that relies on it. */
    private static final String GLOBAL_POLICY = """
            - routeConfiguration:
                onException:
                  - onException:
                      exception:
                        - java.io.IOException
                      handled:
                        constant: "true"
                      steps:
                        - setBody:
                            constant: recovered
            - route:
                id: configured
                from:
                  uri: direct:configured
                  steps:
                    - throwException:
                        exceptionType: java.io.IOException
                        message: unavailable
            """;

    /** A plain route. */
    private static final String OTHER = """
            - route:
                id: other
                from:
                  uri: direct:other
                  steps:
                    - setBody:
                        constant: other
            """;

    /** A route the context cannot create. */
    private static final String BROKEN = """
            - route:
                id: broken
                from:
                  uri: direct:broken
                  steps:
                    - to:
                        uri: no-such-component:anywhere
            """;

    /** A route template, and a route made from it. */
    private static final String GREETING = """
            - routeTemplate:
                id: greeting
                parameters:
                  - name: name
                from:
                  uri: direct:{{name}}
                  steps:
                    - setBody:
                        constant: %s
            - templatedRoute:
                routeTemplateRef: greeting
                parameters:
                  - name: name
                    value: greeting
            """;

    /** A route under an id another file may declare too. */
    private static final String SAME_ID = """
            - route:
                id: same
                from:
                  uri: direct:same
                  steps:
                    - setBody:
                        constant: %s
            """;

    /** A route through the Kamelet in the test resources. */
    private static final String STAMPING = """
            - route:
                id: stamping
                from:
                  uri: direct:stamping
                  steps:
                    - to:
                        uri: kamelet:stamp
            """;

    /** What the processor logs. */
    private final ListAppender<ILoggingEvent> log = new ListAppender<>();

    /** The logger of the processor. */
    private final Logger logger = (Logger) LoggerFactory.getLogger(CamelProcessor.class);

    /** The Spring context the Camel context reads its beans from. */
    private GenericApplicationContext applicationContext;

    /** The Camel context. */
    private SpringBootCamelContext context;

    /** The processor under test. */
    private CamelProcessor processor;

    /**
     * Starts a Camel context with the YAML DSL, as the platform does.
     */
    @BeforeEach
    void setUp() {
        applicationContext = new GenericApplicationContext();
        applicationContext.refresh();
        context = new SpringBootCamelContext(applicationContext, false, new CamelSpringBootApplicationController(applicationContext));
        context.start();
        processor = new CamelProcessor(context, mock(CamelRequestHandlerMapping.class));
        log.start();
        logger.addAppender(log);
    }

    /**
     * Stops the contexts.
     */
    @AfterEach
    void tearDown() {
        logger.detachAppender(log);
        context.stop();
        applicationContext.close();
    }

    /**
     * A new file is loaded on create and again on start, and every other file is loaded again on each
     * change; the route configuration of the first load used to refuse the second one.
     */
    @Test
    void aRouteConfigurationStillAppliesAfterTheRoutesAreReloaded() {
        processor.onCreateOrUpdate(camel(1L, RETRY_POLICY));
        processor.onCreateOrUpdate(camel(1L, RETRY_POLICY));
        processor.onCreateOrUpdate(camel(2L, OTHER));

        assertEquals("recovered", invoke("direct:configured"));
        assertEquals("other", invoke("direct:other"));
        assertEquals(1, context.getRouteConfigurationDefinitions()
                               .size());
    }

    /**
     * Removing a file takes its route configuration along, so another file may declare it.
     */
    @Test
    void aRemovedFileTakesItsRouteConfigurationAlong() {
        processor.onCreateOrUpdate(camel(1L, RETRY_POLICY));
        processor.onRemove(camel(1L, RETRY_POLICY));

        assertTrue(context.getRouteConfigurationDefinitions()
                          .isEmpty());
        processor.onCreateOrUpdate(camel(2L, RETRY_POLICY));
        assertEquals("recovered", invoke("direct:configured"));
    }

    /**
     * A file that cannot be loaded fails on its own; it no longer keeps the files loaded after it from
     * running.
     */
    @Test
    void aFileThatCannotBeLoadedFailsAlone() {
        processor.onCreateOrUpdate(camel(1L, OTHER));
        assertThrows(CamelProcessorException.class, () -> processor.onCreateOrUpdate(camel(2L, BROKEN)));

        processor.onCreateOrUpdate(camel(3L, RETRY_POLICY));

        assertEquals("other", invoke("direct:other"));
        assertEquals("recovered", invoke("direct:configured"));
    }

    /**
     * A changed route template replaces the former one instead of being added after it.
     */
    @Test
    void aChangedRouteTemplateReplacesTheFormerOne() {
        processor.onCreateOrUpdate(camel(1L, GREETING.formatted("hello")));
        processor.onCreateOrUpdate(camel(1L, GREETING.formatted("welcome")));

        assertEquals("welcome", invoke("direct:greeting"));
        assertEquals(1, context.getRouteTemplateDefinitions()
                               .size());
    }

    /**
     * A route configuration without an id is removed with its file too, instead of staying behind and
     * handling the errors of the other routes.
     */
    @Test
    void aRouteConfigurationWithoutAnIdGoesWithItsFile() {
        processor.onCreateOrUpdate(camel(1L, GLOBAL_POLICY));
        processor.onCreateOrUpdate(camel(1L, GLOBAL_POLICY));

        assertEquals("recovered", invoke("direct:configured"));
        assertEquals(1, context.getRouteConfigurationDefinitions()
                               .size());

        processor.onRemove(camel(1L, GLOBAL_POLICY));
        assertTrue(context.getRouteConfigurationDefinitions()
                          .isEmpty());
    }

    /**
     * The failure of a file other than the one being changed is logged with the exception, so the cause
     * is in the log.
     */
    @Test
    void theFailureOfAnotherFileIsLoggedWithItsException() {
        assertThrows(CamelProcessorException.class, () -> processor.onCreateOrUpdate(camel(1L, BROKEN)));
        processor.onCreateOrUpdate(camel(2L, OTHER));

        List<ILoggingEvent> errors = log.list.stream()
                                             .filter(event -> Level.ERROR.equals(event.getLevel()))
                                             .toList();
        assertEquals(1, errors.size());
        assertEquals("Failed to load the routes of [/project/routes-1.camel]", errors.get(0)
                                                                                     .getFormattedMessage());
        assertNotNull(errors.get(0)
                            .getThrowableProxy());
    }

    /**
     * A route replaces the one that has its id, so of two files that declare the same route id the one
     * loaded last answers. The files are loaded in the order of their locations, so it is the same one
     * whichever of them came first.
     */
    @Test
    void theSameFileAnswersWhicheverOfTwoWithTheSameRouteIdCameFirst() {
        Camel first = camel(17L, "/project/a.camel", SAME_ID.formatted("a"));
        Camel second = camel(1L, "/project/b.camel", SAME_ID.formatted("b"));

        processor.onCreateOrUpdate(second);
        processor.onCreateOrUpdate(first);
        assertEquals("b", invoke("direct:same"));

        processor.onRemove(second);
        processor.onRemove(first);
        processor.onCreateOrUpdate(first);
        processor.onCreateOrUpdate(second);
        assertEquals("b", invoke("direct:same"));
    }

    /**
     * The template of a Kamelet comes from a resource as well, so a reload removes it; it is loaded
     * again with the route that uses it.
     */
    @Test
    void aKameletRouteStillAnswersAfterAnotherFileReloadsTheRoutes() {
        processor.onCreateOrUpdate(camel(1L, STAMPING));
        assertEquals("stamped", invoke("direct:stamping"));

        processor.onCreateOrUpdate(camel(2L, OTHER));
        assertEquals("stamped", invoke("direct:stamping"));

        processor.onRemove(camel(2L, OTHER));
        assertEquals("stamped", invoke("direct:stamping"));
        assertEquals(1, context.getRouteTemplateDefinitions()
                               .size());
    }

    private Object invoke(String uri) {
        return processor.invokeRoute(uri, null, Map.of(), Map.of());
    }

    private static Camel camel(Long id, String content) {
        return camel(id, "/project/routes-" + id + ".camel", content);
    }

    private static Camel camel(Long id, String location, String content) {
        Camel camel = new Camel();
        camel.setId(id);
        camel.setLocation(location);
        camel.setName(location.substring(location.lastIndexOf('/') + 1));
        camel.setType(Camel.ARTEFACT_TYPE);
        camel.updateKey();
        camel.setContent(content);
        return camel;
    }
}
