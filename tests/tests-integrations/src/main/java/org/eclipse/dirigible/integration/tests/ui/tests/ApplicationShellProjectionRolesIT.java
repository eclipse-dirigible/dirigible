/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItems;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.awaitility.Awaitility;
import org.awaitility.core.ConditionTimeoutException;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.ide.IDE;
import org.eclipse.dirigible.tests.framework.ide.IDEFactory;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * A role confined to one projection of the application shell (#9556). A projection that names no
 * {@code roles} is offered to everybody, so a role meant to see one area only was offered every
 * other projection too, and landed on whichever sorted first. A projection declaring
 * {@code exclusiveRoles} is now the only lens a holder of one of them is offered - without a
 * {@code roles} list on any other projection - while a user who holds a role another projection
 * names, and the administrator, are offered every projection as before.
 *
 * <p>
 * The offer is decided where the projections are aggregated, so the other projections never reach
 * the requester's browser; the shell then shows no switcher and selects the one projection.
 */
class ApplicationShellProjectionRolesIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "/projection-roles-it";
    private static final String PROJECTIONS = "/services/platform/extensions/projections?extensionPoints=application-projections";
    private static final String SHELL = "/services/web/application/index.html";
    private static final String PASSWORD = "secret";
    private static final Duration WAIT = Duration.ofSeconds(60);
    private static final long ASSERTION_TIMEOUT_SECONDS = 30;

    private static final String REQUESTER_ROLE = "ProjectionRolesItRequester";
    private static final String FINANCE_ROLE = "ProjectionRolesItFinance";

    private static final String SALES = "projection-roles-it-sales";
    private static final String FINANCE = "projection-roles-it-finance";
    private static final String SUPPORT = "projection-roles-it-support";

    /**
     * The open shell's projections of this test, the selected one and whether the switcher is shown:
     * {@code <ids>|<selected>|<switcher>}, once the shell has loaded them.
     */
    private static final String SHELL_STATE = """
            var shell = window.Alpine && document.body._x_dataStack ? Alpine.$data(document.body) : null;
            if (!shell || shell.loading) return 'loading';
            var ids = shell.projections.map(function (p) { return p.id; })
                .filter(function (id) { return id.indexOf('projection-roles-it-') === 0; });
            var switcher = !!document.querySelector('[x-h-sidebar-header] button[x-h-sidebar-menu-button]');
            return ids.join(',') + '|' + shell.projectionId + '|' + switcher;
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private IDEFactory ideFactory;

    /** The registry paths this test published, for the teardown. */
    private final Map<String, String> published = new LinkedHashMap<>();

    @Test
    void a_requester_is_offered_only_the_support_projection_and_a_broader_user_every_projection() {
        // Support sorts last, so the requester did not even land on it before.
        publishProjection(SALES, "Sales", 10, "");
        publishProjection(FINANCE, "Finance", 20, "\"roles\": [\"" + FINANCE_ROLE + "\"],");
        publishProjection(SUPPORT, "Support", 30, "\"exclusiveRoles\": [\"" + REQUESTER_ROLE + "\"],");
        synchronizationProcessor.forceProcessSynchronizers();

        securityUtil.ensureRole(REQUESTER_ROLE);
        securityUtil.ensureRole(FINANCE_ROLE);
        securityUtil.createUserInDefaultTenant("requester", PASSWORD, REQUESTER_ROLE);
        securityUtil.createUserInDefaultTenant("accountant", PASSWORD, FINANCE_ROLE);
        securityUtil.createUserInDefaultTenant("accountantrequester", PASSWORD, FINANCE_ROLE);
        securityUtil.assignRoleToUser("accountantrequester", DirigibleTestTenant.createDefaultTenant()
                                                                                .getId(),
                REQUESTER_ROLE);

        // The whole answer: no other projection of the instance reaches the requester either.
        restAssuredExecutor.execute(() -> given().get(PROJECTIONS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("projections.id", contains(SUPPORT)),
                "requester", PASSWORD, ASSERTION_TIMEOUT_SECONDS);
        // Support declares no roles, so it is still offered to everybody else.
        restAssuredExecutor.execute(() -> given().get(PROJECTIONS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("projections.id", hasItems(SALES, FINANCE, SUPPORT)),
                "accountant", PASSWORD, ASSERTION_TIMEOUT_SECONDS);
        // A requester whom another projection names in its roles is not confined.
        restAssuredExecutor.execute(() -> given().get(PROJECTIONS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("projections.id", hasItems(SALES, FINANCE, SUPPORT)),
                "accountantrequester", PASSWORD, ASSERTION_TIMEOUT_SECONDS);
        restAssuredExecutor.execute(() -> given().get(PROJECTIONS)
                                                 .then()
                                                 .statusCode(200)
                                                 .body("projections.id", hasItems(SALES, FINANCE, SUPPORT)),
                ASSERTION_TIMEOUT_SECONDS);

        IDE requester = ideFactory.create("requester", PASSWORD);
        requester.openPath(SHELL);
        awaitShellState(SUPPORT + "|" + SUPPORT + "|false", "the requester lands on Support, with no switcher");
        requester.close();

        IDE accountant = ideFactory.create("accountant", PASSWORD);
        accountant.openPath(SHELL);
        awaitShellState(String.join(",", SALES, FINANCE, SUPPORT) + "|" + SALES + "|true",
                "the accountant is offered every projection in the switcher, as before");
        accountant.close();
    }

    private void awaitShellState(String expected, String message) {
        AtomicReference<String> last = new AtomicReference<>();
        try {
            Awaitility.await()
                      .pollInSameThread() // Selenide binds the WebDriver to the test thread
                      .atMost(WAIT)
                      .pollInterval(Duration.ofMillis(250))
                      .until(() -> {
                          last.set(String.valueOf((Object) Selenide.executeJavaScript(SHELL_STATE)));
                          return expected.equals(last.get());
                      });
        } catch (ConditionTimeoutException e) {
            fail(message + " (expected " + expected + ", last seen: " + last.get() + ")", e);
        }
    }

    /** Publishes a projection module and the extension registering it on application-projections. */
    private void publishProjection(String id, String label, int order, String roles) {
        String module = PROJECT + "/" + id + ".json";
        createResource(module, """
                {
                    "id": "%s",
                    "label": "%s",
                    %s
                    "order": %d,
                    "groups": []
                }
                """.formatted(id, label, roles, order));
        createResource(PROJECT + "/" + id + ".extension", """
                {
                    "module": "%s",
                    "extensionPoint": "application-projections",
                    "description": "Projection roles test - %s"
                }
                """.formatted(module.substring(1), id));
    }

    private void createResource(String location, String content) {
        String path = IRepositoryStructure.PATH_REGISTRY_PUBLIC + location;
        repository.createResource(path, content.getBytes(StandardCharsets.UTF_8), false, "application/json", true);
        published.put(location, path);
    }

    @AfterEach
    void removePublishedArtefacts() {
        published.values()
                 .stream()
                 .filter(repository::hasResource)
                 .forEach(repository::removeResource);
        published.clear();
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
