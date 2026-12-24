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

import static com.codeborne.selenide.Condition.exactText;
import static com.codeborne.selenide.Condition.hidden;
import static com.codeborne.selenide.Condition.text;
import static com.codeborne.selenide.Condition.visible;
import static com.codeborne.selenide.Selenide.$;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import org.eclipse.dirigible.components.engine.mcp.administration.McpCall;
import org.eclipse.dirigible.components.engine.mcp.administration.McpCaller;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.engine.mcp.proposal.McpProposals;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Selenide;

/**
 * The Proposals page of the Application shell in a real browser (#9729): it says that a change was
 * not made only where the application refused it. Where the application failed, or its answer never
 * arrived, the change may have been made: the page says so, and offers to dismiss the proposal and
 * no longer to confirm it.
 */
class ProposalsPageIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "ProposalsPageIT";

    private static final String PROJECT_PATH = IRepositoryStructure.PATH_REGISTRY_PUBLIC + "/" + PROJECT;

    private static final String PERSON = "admin";

    private static final Duration RENDER = Duration.ofSeconds(30);

    private static final String DESK_JAVA = """
            package tools;

            import org.eclipse.dirigible.sdk.http.Body;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Post;
            import org.eclipse.dirigible.sdk.mcp.Tool;
            import org.springframework.http.HttpStatus;
            import org.springframework.web.server.ResponseStatusException;

            @Controller
            public class Desk {

                public record Order(String Note) {
                }

                @Post("/open")
                @Tool(name = "open_order", value = "Opens an order.")
                public String open(@Body Order order) {
                    return "opened";
                }

                @Post("/fail")
                @Tool(name = "fail_order", value = "Opens an order and fails.")
                public String fail(@Body Order order) {
                    throw new IllegalStateException("The connection was lost after the order was opened");
                }

                @Post("/gone")
                @Tool(name = "gone_order", value = "Refuses an order whose customer is gone.")
                public String gone(@Body Order order) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such customer");
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private McpTenantAccessService assistantAccess;

    @Autowired
    private McpProposals proposals;

    @BeforeEach
    void offerTheTools() {
        repository.createResource(PROJECT_PATH + "/tools/Desk.java", DESK_JAVA.getBytes(StandardCharsets.UTF_8));
        synchronizationProcessor.forceProcessSynchronizers();
        assistantAccess.set(tenantId(), true, List.of(), "proposals-page-it");
    }

    @AfterEach
    void removeTheTools() {
        // turning assistants off removes what still waits
        assistantAccess.set(tenantId(), false, List.of(), "proposals-page-it");
        repository.removeCollection(PROJECT_PATH);
        synchronizationProcessor.forceProcessSynchronizers();
    }

    @Test
    void aFailureOfTheApplicationIsShownAsAChangeThatMayHaveBeenMade() {
        long failing = proposed("fail_order");
        open(failing);

        confirm();

        assertMayHaveBeenMade();
        $(rowOf(failing)).shouldHave(text("Outcome not known"), RENDER);
        // so it is after the page is opened anew
        open(failing);
        assertMayHaveBeenMade();

        browser.clickOnElementById("proposals-dismiss");
        $(rowOf(failing)).shouldNotBe(visible, RENDER);
    }

    @Test
    void aConfirmationWhoseAnswerIsLostIsNotShownAsNotMade() {
        long opening = proposed("open_order");
        open(opening);
        // the request arrives and the change is made, and the connection is lost before the answer
        Selenide.executeJavaScript("const sent = App.services.api.fetch;"
                + "App.services.api.fetch = async function (url) { const answer = await sent.apply(this, arguments);"
                + " if (url.endsWith('/confirm')) throw new TypeError('connection lost'); return answer; };");

        confirm();

        assertMayHaveBeenMade();
        browser.clickOnElementById("proposals-dismiss");
        $(By.id("proposals-list-refusal")).shouldHave(
                exactText("This proposal has ended in the meantime. Its change may already have been made."), RENDER);
    }

    @Test
    void aChangeTheApplicationRefusesKeepsWaiting() {
        long refused = proposed("gone_order");
        open(refused);

        confirm();

        $(By.id("proposals-refusal")).shouldBe(visible, RENDER)
                                     .shouldHave(text("Not changed"))
                                     .shouldHave(text("The change was not made."));
        $(By.id("proposals-started")).shouldBe(hidden);
        $(By.id("proposals-confirm")).shouldBe(visible);
    }

    private static void assertMayHaveBeenMade() {
        $(By.id("proposals-started")).shouldBe(visible, RENDER)
                                     .shouldHave(text("This change may already have been made"));
        $(By.id("proposals-confirm")).shouldBe(hidden);
        $(By.id("proposals-notice")).shouldBe(hidden);
        $(By.id("proposals-refusal")).shouldBe(hidden);
        $(By.id("proposals-dismiss")).shouldBe(visible);
    }

    private void open(long proposalId) {
        ide.openPath("/services/web/application/index.html");
        // the sign-in drops what follows the hash, so the page is chosen once the shell is there
        $(By.id("user-menu-trigger")).shouldBe(visible, RENDER);
        Selenide.executeJavaScript("window.location.hash = '#/proposals/" + proposalId + "';");
        $(By.id("proposals-fields")).shouldHave(text("jams on every page"), RENDER);
    }

    private void confirm() {
        $(By.id("proposals-confirm")).shouldBe(visible, RENDER);
        browser.clickOnElementById("proposals-confirm");
    }

    private long proposed(String tool) {
        return proposals.store(new McpCaller(tenantId(), PERSON, McpCall.SignIn.BASIC, null, null, "Desk assistant"), false, PROJECT, tool,
                "{\"Note\":\"jams on every page\"}")
                        .getId();
    }

    private static By rowOf(long proposalId) {
        return By.cssSelector("#proposals-page [data-proposal='" + proposalId + "']");
    }

    private static String tenantId() {
        return DirigibleTestTenant.createDefaultTenant()
                                  .getId();
    }
}
