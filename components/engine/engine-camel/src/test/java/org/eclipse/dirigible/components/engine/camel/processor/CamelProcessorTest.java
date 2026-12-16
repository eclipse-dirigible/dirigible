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

import org.apache.camel.component.platform.http.springboot.CamelRequestHandlerMapping;
import org.apache.camel.spring.boot.CamelSpringBootApplicationController;
import org.apache.camel.spring.boot.SpringBootCamelContext;
import org.eclipse.dirigible.components.engine.camel.domain.Camel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.GenericApplicationContext;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    }

    /**
     * Stops the contexts.
     */
    @AfterEach
    void tearDown() {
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

    private Object invoke(String uri) {
        return processor.invokeRoute(uri, null, Map.of(), Map.of());
    }

    private static Camel camel(Long id, String content) {
        Camel camel = new Camel();
        camel.setId(id);
        camel.setLocation("/project/routes-" + id + ".camel");
        camel.setName("routes-" + id + ".camel");
        camel.setType(Camel.ARTEFACT_TYPE);
        camel.updateKey();
        camel.setContent(content);
        return camel;
    }
}
