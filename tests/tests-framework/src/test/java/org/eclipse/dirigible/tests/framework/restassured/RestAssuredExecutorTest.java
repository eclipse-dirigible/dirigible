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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.restassured.RestAssured;
import io.restassured.authentication.AuthenticationScheme;

/**
 * The settings of REST Assured are global and the IT classes share one JVM: what a call leaves
 * behind signs in the anonymous requests of every later class.
 */
class RestAssuredExecutorTest {

    private static final int PORT = 1;

    private RestAssuredExecutor executor;

    private AuthenticationScheme authentication;

    private String baseURI;

    private int port;

    @BeforeEach
    void setUp() {
        authentication = RestAssured.authentication;
        baseURI = RestAssured.baseURI;
        port = RestAssured.port;
        executor = new RestAssuredExecutor(PORT);
    }

    @AfterEach
    void tearDown() {
        executor.restoreProxy();
        RestAssured.authentication = authentication;
        RestAssured.baseURI = baseURI;
        RestAssured.port = port;
    }

    @Test
    void overlappingCallsLeaveTheSettingsAsTheyWere() throws Exception {
        CountDownLatch firstRuns = new CountDownLatch(1);
        CountDownLatch secondRuns = new CountDownLatch(1);
        CountDownLatch firstEnded = new CountDownLatch(1);

        CompletableFuture<Void> first = CompletableFuture.runAsync(() -> executor.execute(() -> {
            firstRuns.countDown();
            await(secondRuns);
        }, "first", "user", "password"));
        await(firstRuns);
        CompletableFuture<String> second = CompletableFuture.supplyAsync(() -> executor.executeWithResult(() -> {
            secondRuns.countDown();
            await(firstEnded);
            return "done";
        }, "second", "user", "password"));

        first.get(10, TimeUnit.SECONDS);
        firstEnded.countDown();
        assertEquals("done", second.get(10, TimeUnit.SECONDS));

        assertSettingsAreAsBefore();
    }

    @Test
    void aNestedCallGivesTheSettingsBackToTheOneAroundIt() {
        executor.execute(() -> {
            AuthenticationScheme outer = RestAssured.authentication;
            assertNotSame(authentication, outer);

            executor.execute(() -> assertNotSame(outer, RestAssured.authentication), "inner", "other", "password");

            assertSame(outer, RestAssured.authentication);
            assertEquals("http://outer", RestAssured.baseURI);
        }, "outer", "user", "password");

        assertSettingsAreAsBefore();
    }

    @Test
    void anAnonymousCallKeepsTheAuthentication() {
        executor.execute(() -> {
            assertSame(authentication, RestAssured.authentication);
            assertEquals("http://host", RestAssured.baseURI);
            assertEquals(PORT, RestAssured.port);
        }, "host");

        assertSettingsAreAsBefore();
    }

    private void assertSettingsAreAsBefore() {
        assertSame(authentication, RestAssured.authentication);
        assertEquals(baseURI, RestAssured.baseURI);
        assertEquals(port, RestAssured.port);
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The other call did not get there in time");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread()
                  .interrupt();
            throw new IllegalStateException(ex);
        }
    }
}
