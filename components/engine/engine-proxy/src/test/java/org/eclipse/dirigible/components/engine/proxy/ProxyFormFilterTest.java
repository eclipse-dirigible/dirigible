/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.dirigible.components.engine.proxy.domain.Proxy;
import org.eclipse.dirigible.components.engine.proxy.service.ProxyService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.http.client.autoconfigure.HttpClientAutoConfiguration;
import org.springframework.boot.http.converter.autoconfigure.HttpMessageConvertersAutoConfiguration;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.cloud.gateway.server.mvc.GatewayServerMvcAutoConfiguration;
import org.springframework.cloud.gateway.server.mvc.filter.FilterAutoConfiguration;
import org.springframework.cloud.gateway.server.mvc.filter.FormFilter;
import org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctionAutoConfiguration;
import org.springframework.cloud.gateway.server.mvc.predicate.PredicateAutoConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

/**
 * The gateway's form filter stays on the proxy path (#9313): a form posted anywhere else - a Java
 * controller, a script service - keeps its fields as request parameters, and a form posted through
 * a proxy still reaches the target with its fields in the body.
 */
@SpringBootTest(classes = ProxyFormFilterTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProxyFormFilterTest {

    @Autowired
    private Environment environment;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ProxyRegistry proxyRegistry;

    @Test
    void aFormPostedThroughAProxyReachesTheTargetWithItsFields() throws Exception {
        Proxy proxy = new Proxy();
        proxy.setName("shop");
        proxy.setUrl("http://localhost:" + environment.getProperty("local.server.port"));
        proxyRegistry.register(proxy);

        assertEquals("application/x-www-form-urlencoded name=Ann", post("/services/proxy/shop/target/form", "name=Ann"));
    }

    @Test
    void theFieldsOfAFormPostedToAnotherEndpointAreRequestParameters() throws Exception {
        assertEquals("Ann", post("/services/java/demo/shop/FormEcho/echo", "name=Ann"));
    }

    @Test
    void theQueryStringOfAFormPostIsStillARequestParameter() throws Exception {
        assertEquals("Ann", post("/services/java/demo/shop/FormEcho/echo?name=Ann", "x=1"));
    }

    @Test
    void aControllerThatReadsTheBodyItselfStillGetsTheForm() throws Exception {
        assertEquals("name=Ann", post("/services/java/demo/shop/FormEcho/raw", "name=Ann"));
    }

    @Test
    void theGatewayFormFilterIsRegisteredOnTheProxyPathOnly() {
        FilterRegistrationBean<?> registration = context.getBean("proxyFormFilter", FilterRegistrationBean.class);
        assertSame(context.getBean(FormFilter.class), registration.getFilter());
        assertEquals(List.of("/services/proxy/*"), List.copyOf(registration.getUrlPatterns()));
    }

    private String post(String path, String form) throws IOException, InterruptedException {
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest request =
                    HttpRequest.newBuilder(URI.create("http://localhost:" + environment.getProperty("local.server.port") + path))
                               .header("Content-Type", "application/x-www-form-urlencoded")
                               .POST(HttpRequest.BodyPublishers.ofString(form))
                               .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode(), response.body());
            return response.body();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({TomcatServletWebServerAutoConfiguration.class, DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class, HttpMessageConvertersAutoConfiguration.class, HttpClientAutoConfiguration.class,
            RestClientAutoConfiguration.class, FilterAutoConfiguration.class, PredicateAutoConfiguration.class,
            HandlerFunctionAutoConfiguration.class, GatewayServerMvcAutoConfiguration.class})
    @Import(ProxyRouterConfig.class)
    static class App {

        @Bean
        ProxyRegistry proxyRegistry() {
            return new ProxyRegistry(mock(ProxyService.class));
        }

        @Bean
        ProxyFilter proxyFilter(ProxyRegistry proxyRegistry) {
            return new ProxyFilter(proxyRegistry);
        }

        @Bean
        ProxyDispatcher proxyDispatcher() {
            return new ProxyDispatcher();
        }

        @Bean
        FormEcho formEcho() {
            return new FormEcho();
        }
    }

    @RestController
    static class FormEcho {

        @PostMapping("/services/java/demo/shop/FormEcho/echo")
        String echo(HttpServletRequest request) {
            return String.valueOf(request.getParameter("name"));
        }

        @PostMapping("/services/java/demo/shop/FormEcho/raw")
        String raw(HttpServletRequest request) throws IOException {
            return new String(request.getInputStream()
                                     .readAllBytes(),
                    StandardCharsets.UTF_8);
        }

        /** The server a proxy forwards to: what it was sent. */
        @PostMapping("/target/form")
        String target(HttpServletRequest request) throws IOException {
            return request.getContentType() + " " + raw(request);
        }
    }
}
