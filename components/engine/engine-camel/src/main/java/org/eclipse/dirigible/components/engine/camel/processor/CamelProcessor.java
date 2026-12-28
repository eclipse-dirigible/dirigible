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

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.camel.FluentProducerTemplate;
import org.apache.camel.component.platform.http.springboot.CamelRequestHandlerMapping;
import org.apache.camel.impl.engine.DefaultRoutesLoader;
import org.apache.camel.model.RouteConfigurationDefinition;
import org.apache.camel.spi.NodeIdFactory;
import org.apache.camel.spi.RoutesLoader;
import org.apache.camel.spring.boot.SpringBootCamelContext;
import org.apache.camel.support.ResourceHelper;
import org.eclipse.dirigible.components.engine.camel.domain.Camel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The Class CamelProcessor.
 */
@Component
public class CamelProcessor {

    /** The Constant LOGGER. */
    private static final Logger LOGGER = LoggerFactory.getLogger(CamelProcessor.class);

    /** The context. */
    private final SpringBootCamelContext context;

    /** The camel request handler mapping. */
    private final CamelRequestHandlerMapping camelRequestHandlerMapping;

    /** The loader. */
    private final RoutesLoader loader;

    /** The camels by location, so they are loaded in the same order whatever order they arrived in. */
    private final Map<String, Camel> camels = new TreeMap<>();

    /**
     * Instantiates a new camel processor.
     *
     * @param context the context
     * @param camelRequestHandlerMapping the camel request handler mapping
     */
    @Autowired
    public CamelProcessor(SpringBootCamelContext context, CamelRequestHandlerMapping camelRequestHandlerMapping) {
        this.context = context;
        this.camelRequestHandlerMapping = camelRequestHandlerMapping;
        loader = new DefaultRoutesLoader(context);
    }

    /**
     * On create or update.
     *
     * @param camel the camel
     */
    public void onCreateOrUpdate(Camel camel) {
        camels.put(camel.getLocation(), camel);
        removeAllRoutes();
        Exception failure = addAllRoutes(camel);
        if (failure != null) {
            throw new CamelProcessorException(failure);
        }
    }

    /**
     * Adds the all routes. Each camel is loaded on its own, so one that cannot be loaded does not keep
     * the others from running.
     *
     * @param changed the camel whose failure is returned instead of logged, or null when none is
     * @return the failure of that camel, or null
     */
    private Exception addAllRoutes(Camel changed) {
        Exception failure = null;
        for (Camel camel : camels.values()) {
            try {
                loader.loadRoutes(ResourceHelper.fromString("any.yaml", camel.getContent()));
            } catch (Exception e) {
                if (camel == changed) {
                    failure = e;
                } else {
                    LOGGER.error("Failed to load the routes of [{}]", camel.getLocation(), e);
                }
            }
        }
        return failure;
    }

    /**
     * Removes the all routes.
     */
    private void removeAllRoutes() {
        try {
            context.stopAllRoutes();
            context.removeAllRoutes();
            // the route configurations and templates stay in the context when the routes are removed,
            // and loading the camels again would add them a second time
            NodeIdFactory nodeIdFactory = context.getCamelContextExtension()
                                                 .getContextPlugin(NodeIdFactory.class);
            for (RouteConfigurationDefinition configuration : List.copyOf(context.getRouteConfigurationDefinitions())) {
                if (configuration.getResource() != null) {
                    // it is looked up by its id, which one declared without an id has not been given yet
                    configuration.idOrCreate(nodeIdFactory);
                    context.removeRouteConfiguration(configuration);
                }
            }
            context.removeRouteTemplatesFromResources("*");
            camelRequestHandlerMapping.getHandlerMethods()
                                      .forEach((info, method) -> camelRequestHandlerMapping.unregisterMapping(info));
        } catch (Exception e) {
            throw new CamelProcessorException(e);
        }
    }

    /**
     * On remove.
     *
     * @param camel the camel
     */
    public void onRemove(Camel camel) {
        camels.remove(camel.getLocation());
        removeAllRoutes();
        addAllRoutes(null);
    }

    /**
     * Invoke route.
     *
     * @param routeId the route id
     * @param payload the payload
     * @param headers the headers
     * @param exchangeProperties
     * @return the object
     */
    public Object invokeRoute(String routeId, Object payload, Map<String, Object> headers, Map<String, Object> exchangeProperties) {
        try (FluentProducerTemplate producer = context.createFluentProducerTemplate()) {
            return producer.withHeaders(headers)
                           .withBody(payload)
                           .withExchangeProperties(exchangeProperties)
                           .to(routeId)
                           .request();
        } catch (IOException e) {
            throw new CamelProcessorException("Could not invoke route: " + routeId, e);
        }
    }
}
