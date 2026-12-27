/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.tests.framework.restassured;

import io.restassured.RestAssured;
import io.restassured.authentication.AuthenticationScheme;
import io.restassured.filter.log.RequestLoggingFilter;
import io.restassured.filter.log.ResponseLoggingFilter;
import io.restassured.specification.ProxySpecification;
import jakarta.annotation.PreDestroy;
import org.eclipse.dirigible.components.base.callable.CallableNoResultAndNoException;
import org.eclipse.dirigible.components.base.callable.CallableResultAndNoException;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

import static io.restassured.specification.ProxySpecification.host;
import static org.awaitility.Awaitility.await;

@Lazy
@Component
public class RestAssuredExecutor {

    private static final Logger LOGGER = LoggerFactory.getLogger(RestAssuredExecutor.class);

    static {
        RestAssured.filters(new RequestLoggingFilter(), new ResponseLoggingFilter());
    }

    /** How many calls run at the moment, on all threads. */
    private static int runningCalls;

    /** The settings before the first of the running calls. */
    private static Settings beforeCalls;

    private final int port;

    private final ProxySpecification replacedProxy;

    public RestAssuredExecutor(@LocalServerPort int port) {
        this.port = port;

        replacedProxy = RestAssured.proxy;
        RestAssured.proxy = host("127.0.0.1").withPort(port);
    }

    /**
     * The proxy is this context's server, and the IT classes share one JVM (#7868): left in place, it
     * sends every request of a later class to a port nothing listens on any more.
     */
    @PreDestroy
    void restoreProxy() {
        RestAssured.proxy = replacedProxy;
    }

    /** The global settings of REST Assured a call replaces. */
    private record Settings(String baseURI, int port, AuthenticationScheme authentication) {

        static Settings current() {
            return new Settings(RestAssured.baseURI, RestAssured.port, RestAssured.authentication);
        }

        void apply() {
            RestAssured.baseURI = baseURI;
            RestAssured.port = port;
            RestAssured.authentication = authentication;
        }
    }

    private static synchronized Settings enter() {
        Settings current = Settings.current();
        if (runningCalls++ == 0) {
            beforeCalls = current;
        }
        return current;
    }

    /**
     * Gives the settings back to the call around this one. The last running call gives back those from
     * before all of them: of two calls that overlap on two threads the second one has seen the
     * credentials of the first, and restoring them would sign in every anonymous request from then on,
     * those of later classes included.
     */
    private static synchronized void leave(Settings configured) {
        Settings previous = --runningCalls == 0 ? beforeCalls : configured;
        previous.apply();
    }

    /**
     * Execute REST Assured validation in tenant scope.
     *
     * @param tenant tenant
     * @param callable rest assured validation
     */
    public void execute(DirigibleTestTenant tenant, CallableNoResultAndNoException callable) {
        this.execute(callable, tenant.getHost(), tenant.getUsername(), tenant.getPassword());
    }

    public void execute(CallableNoResultAndNoException callable, String host, String user, String password) {
        Settings configured = enter();
        try {
            RestAssured.baseURI = "http://" + host;
            RestAssured.port = port;

            RestAssured.authentication = RestAssured.preemptive()
                                                    .basic(user, password);

            callable.call();
        } finally {
            leave(configured);
        }
    }

    public void execute(DirigibleTestTenant tenant, CallableNoResultAndNoException callable, long timeoutSeconds) {
        await().atMost(timeoutSeconds, TimeUnit.SECONDS)
               .pollInterval(500, TimeUnit.MILLISECONDS)
               .until(() -> {
                   try {
                       this.execute(callable, tenant.getHost(), tenant.getUsername(), tenant.getPassword());
                       return true;
                   } catch (AssertionError err) {
                       LOGGER.warn("Assertion error. Will try again until timeout is reached.", err);
                       return false;
                   }
               });
    }

    public void execute(CallableNoResultAndNoException callable, String host) {
        Settings configured = enter();
        try {
            RestAssured.baseURI = "http://" + host;
            RestAssured.port = port;

            callable.call();
        } finally {
            leave(configured);
        }
    }

    public void execute(CallableNoResultAndNoException callable, long timeoutSeconds) {
        await().atMost(timeoutSeconds, TimeUnit.SECONDS)
               .pollInterval(500, TimeUnit.MILLISECONDS)
               .until(() -> {
                   try {
                       this.execute(callable);
                       return true;
                   } catch (AssertionError err) {
                       LOGGER.warn("Assertion error. Will try again until timeout is reached.", err);
                       return false;
                   }
               });
    }

    public void execute(CallableNoResultAndNoException callable) {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        String user = defaultTenant.getUsername();
        String pass = defaultTenant.getPassword();
        this.execute(callable, "localhost", user, pass);
    }

    public <R> R executeWithResult(CallableResultAndNoException<R> callable) {
        DirigibleTestTenant defaultTenant = DirigibleTestTenant.createDefaultTenant();
        String user = defaultTenant.getUsername();
        String pass = defaultTenant.getPassword();
        return this.executeWithResult(callable, "localhost", user, pass);
    }

    public <R> R executeWithResult(CallableResultAndNoException<R> callable, String host, String user, String password) {
        Settings configured = enter();
        try {
            RestAssured.baseURI = "http://" + host;
            RestAssured.port = port;

            RestAssured.authentication = RestAssured.preemptive()
                                                    .basic(user, password);

            return callable.call();
        } finally {
            leave(configured);
        }
    }

    public void execute(CallableNoResultAndNoException callable, String user, String password) {
        this.execute(callable, "localhost", user, password);
    }

    public void execute(CallableNoResultAndNoException callable, String user, String password, long timeoutSeconds) {
        await().atMost(timeoutSeconds, TimeUnit.SECONDS)
               .pollInterval(500, TimeUnit.MILLISECONDS)
               .until(() -> {
                   try {
                       this.execute(callable, user, password);
                       return true;
                   } catch (AssertionError err) {
                       LOGGER.warn("Assertion error. Will try again until timeout is reached.", err);
                       return false;
                   }
               });
    }

}
