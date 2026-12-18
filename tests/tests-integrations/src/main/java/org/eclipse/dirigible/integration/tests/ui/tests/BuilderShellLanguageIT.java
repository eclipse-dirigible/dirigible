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

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * #9152: the Builder shell speaks the user's language while it works, not only on its page - the
 * publish steps, the model counters, the assistant's phases and its failures, read in Bulgarian.
 * What comes from outside stays as it arrives: a refused proposal shows the intent parser's own
 * issues under a Bulgarian heading.
 *
 * <p>
 * The assistant's upstream is a local HTTP stub, as in {@code IntentBuilderShellIT}, answering with
 * a valid proposal, an invalid one, or an error, per test.
 */
class BuilderShellLanguageIT extends UserInterfaceIntegrationTest {

    private static final Duration WAIT = Duration.ofSeconds(60);

    private static final String BUILDER_PATH = "/services/web/builder/index.html";
    private static final String API_KEY_ENV = "DIRIGIBLE_INTENT_AI_API_KEY";
    private static final String BASE_URL_ENV = "DIRIGIBLE_INTENT_AI_BASE_URL";

    private static final String PROJECT = "langexpenses";
    private static final String WORKSPACE_PROJECT = IRepositoryStructure.PATH_USERS + "/admin/workspace/" + PROJECT;

    private static final String VALID_INTENT = """
            name: langexpenses
            description: Track employee expenses
            entities:
              - name: Expense
                fields:
                  - { name: id,          type: integer, primaryKey: true, generated: true }
                  - { name: description, type: string,  length: 200, required: true }
                  - { name: amount,      type: decimal, precision: 12, scale: 2 }
            """;

    /** A proposal the intent parser refuses: a field type it does not know. */
    private static final String INVALID_INTENT = """
            name: langexpenses
            entities:
              - name: Expense
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: banana }
            """;

    @Autowired
    private IRepository repository;

    private HttpServer upstream;

    /** What the stubbed assistant answers: a proposal (its YAML), or an HTTP error when null. */
    private String proposal;

    @BeforeEach
    void startStubbedAssistant() throws IOException {
        upstream = HttpServer.create(new InetSocketAddress(0), 16);
        upstream.createContext("/v1/messages", this::respond);
        // one exchange the client is still uploading to must not hold up the next request
        upstream.setExecutor(Executors.newCachedThreadPool());
        upstream.start();
        Configuration.set(API_KEY_ENV, "test-key");
        Configuration.set(BASE_URL_ENV, "http://localhost:" + upstream.getAddress()
                                                                      .getPort());
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @Test
    void a_failing_assistant_is_reported_in_bulgarian() {
        proposal = null;
        openBuilderInBulgarian();
        send("Искам приложение за разходи.");

        Selenide.$(By.xpath("//div[contains(@class, 'builder-message') and contains(text(), 'Асистентът не е достъпен')]"))
                .shouldBe(Condition.visible, WAIT);
        assertEquals("Чета описанието ви...", Selenide.executeJavaScript("return Alpine.store('conversation').phaseText(0);"));
    }

    @Test
    void a_refused_proposal_keeps_the_parser_issues_under_a_bulgarian_heading() {
        proposal = INVALID_INTENT;
        openBuilderInBulgarian();
        send("Искам приложение за разходи.");

        // the heading is ours and translated; the issue below it is the parser's, as it arrived
        Selenide.$(By.xpath("//div[contains(@class, 'builder-message') and contains(text(), 'Промяната още не е валидна')]"))
                .shouldBe(Condition.visible, Duration.ofMinutes(3))
                .shouldHave(Condition.text("banana"));
    }

    @Test
    void a_publish_run_reads_in_bulgarian() {
        proposal = VALID_INTENT;
        openBuilderInBulgarian();
        send("Искам приложение за разходи.");

        // the model counters on the canvas
        Selenide.$(By.xpath("//*[normalize-space(text())='Обекти']"))
                .shouldBe(Condition.visible, WAIT);

        Selenide.executeJavaScript("Alpine.store('publish').run();");
        awaitTrue("return Alpine.store('publish').state === 'success' || Alpine.store('publish').state === 'failure';", 300);
        assertEquals("success", Selenide.executeJavaScript("return Alpine.store('publish').state;"));
        assertEquals(
                "Запазване на приложението|Проверка на текущото състояние|Генериране на модела|Генериране на кода|Публикуване|Проверка",
                Selenide.executeJavaScript("return Alpine.store('publish').steps.map(function (s) { return s.label; }).join('|');"));
    }

    private void openBuilderInBulgarian() {
        ide.openHomePage();
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        browser.openPath(BUILDER_PATH);
        awaitTrue("return !!(window.Alpine && Alpine.store('i18n') && Alpine.store('i18n').ready);", 60);
    }

    /** Sends a message as the composer's Send button does. */
    private void send(String text) {
        Selenide.$(By.id("builder-input"))
                .shouldBe(Condition.visible, WAIT);
        Selenide.executeJavaScript("Alpine.store('conversation').send(arguments[0]);", text);
    }

    private static void awaitTrue(String script, int seconds) {
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        while (!Boolean.TRUE.equals(Selenide.executeJavaScript(script))) {
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("timed out waiting for: " + script);
            }
            Selenide.sleep(250);
        }
    }

    /** One {@code propose_intent} tool call streamed as the agent service reads it, or a 500. */
    private void respond(HttpExchange exchange) throws IOException {
        // The request carries the whole assistant guide (~480 KB): read it before answering. Answered
        // unread, the server drains only 64 KB and closes the connection under a client still uploading,
        // and that request can hang past the test's wait.
        try (InputStream body = exchange.getRequestBody()) {
            body.readAllBytes();
        }
        if (proposal == null) {
            exchange.sendResponseHeaders(500, -1);
            exchange.close();
            return;
        }
        String toolInput = new Gson().toJson(Map.of("explanation", "A proposal.", "yaml", proposal));
        JsonObject delta = new JsonObject();
        delta.addProperty("type", "input_json_delta");
        delta.addProperty("partial_json", toolInput);
        JsonObject block = new JsonObject();
        block.addProperty("type", "content_block_delta");
        block.addProperty("index", 0);
        block.add("delta", delta);
        String stream = event("message_start", "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_stub\",\"content\":[]}}")
                + event("content_block_start",
                        "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":"
                                + "{\"type\":\"tool_use\",\"id\":\"toolu_stub\",\"name\":\"propose_intent\",\"input\":{}}}")
                + event("content_block_delta", block.toString())
                + event("content_block_stop", "{\"type\":\"content_block_stop\",\"index\":0}")
                + event("message_delta", "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"}}")
                + event("message_stop", "{\"type\":\"message_stop\"}");
        byte[] payload = stream.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders()
                .set("Content-Type", "text/event-stream");
        exchange.sendResponseHeaders(200, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    private static String event(String type, String data) {
        return "event: " + type + "\ndata: " + data + "\n\n";
    }

    @AfterEach
    void stopStubbedAssistant() {
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Configuration.remove(API_KEY_ENV);
        Configuration.remove(BASE_URL_ENV);
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
        if (upstream != null) {
            upstream.stop(0);
        }
        if (repository.hasCollection(WORKSPACE_PROJECT)) {
            repository.removeCollection(WORKSPACE_PROJECT);
        }
    }
}
