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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.Selenide;

import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;

/**
 * #9197: a create-from's dialog says what the action does. {@code description:} is the paragraph
 * under the title of its prompt - and of the plain confirm of a create-from without one - with the
 * {@code {property}} placeholders read off the record the button is on, {@code submit:} captions
 * the run button and a prompt input's {@code help:} is the line under its control. The three are
 * translated through the model's catalog, under {@code actionTexts.<name>}.
 *
 * <p>
 * This needs a real browser: the texts are resolved by the shared shell runtime through the i18n
 * catalogs and rendered by the generated shell's dialogs, opened from a generated page.
 */
class GeneratesDialogTextsHarmoniaIT extends UserInterfaceIntegrationTest {

    private static final long POLL_TIMEOUT_MILLIS = 60_000;

    private static final long POLL_INTERVAL_MILLIS = 250;

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "gdtexts";
    private static final String APP = "/services/web/" + PROJECT + "/gen/" + PROJECT + "/index.html#";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";

    private static final String INTENT = """
            name: gdtexts
            description: Tickets and their callbacks
            languages: [en, bg]
            entities:
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true }
              - name: Ticket
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string, required: true, description: "The ticket's number, < 20 characters" }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer, required: true }
              - name: Callback
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: outcome, type: string }
                  - { name: ticket,  type: integer }
              - name: Visit
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: ticket, type: integer }
            generates:
              - name: record-callback
                from: Ticket
                to: Callback
                label: Record Callback
                description: "Records that {Customer} was called back about ticket {number}. No e-mail is sent."
                submit: Record
                map: { ticket: id }
                prompt:
                  - { field: outcome, required: true, help: "What the customer said, in a sentence." }
              - name: log-visit
                from: Ticket
                to: Visit
                label: Log Visit
                description: "Logs a visit for ticket {number}."
                submit: Log
                map: { ticket: id }
            # #9495: a call's dialog is translated as a create-from's - one with a prompt, one with the
            # plain confirm. Neither is run here.
            actions:
              - name: EscalateTicket
                forEntity: Ticket
                label: Escalate
                description: "Sends ticket {number} to the second line."
                submit: Send
                prompt:
                  - { name: reason, type: text, label: Reason, help: "Why it cannot wait." }
                call: { method: POST, path: "/services/java/gdtexts/custom/api/Tickets/escalate/{id}" }
              - name: CloseTicket
                forEntity: Ticket
                label: Close
                description: "Closes ticket {number}."
                submit: Close it
                call: { method: POST, path: "/services/java/gdtexts/custom/api/Tickets/close/{id}" }
            """;

    private static final String BG_CATALOG = """
            { "gdtexts-model": { "actionTexts": {
                "record-callback": { "description": "Записва, че на {Customer} е върнато обаждане по заявка {number}. Не се изпраща имейл.",
                                     "submit": "Запиши",
                                     "help": { "Outcome": "Какво каза клиентът, с едно изречение." } },
                "log-visit": { "description": "Отбелязва посещение по заявка {number}.", "submit": "Отбележи" },
                "EscalateTicket": { "description": "Изпраща заявка {number} към втората линия.", "submit": "Изпрати",
                                    "help": { "reason": "Защо не може да чака." } },
                "CloseTicket": { "description": "Затваря заявка {number}.", "submit": "Затвори" } },
              "t": { "appDescription": "Заявки и обратните обаждания по тях", "%s": "Номерът на заявката, < 20 знака" } } }
            """;

    /** The visible help lines of the fields, on the page and in the same-origin frames it hosts. */
    private static final String FIELD_HELP =
            """
                    var docs = [document].concat([...document.querySelectorAll('iframe')].map(f => { try { return f.contentDocument; } catch (e) { return null; } }));
                    var lines = docs.filter(d => d).flatMap(d => [...d.querySelectorAll('[x-h-field-description]')])
                        .filter(p => p.offsetParent !== null && p.innerText.trim()).map(p => p.innerText.trim());
                    return lines.length ? lines.join('|') : 'pending';
                    """;

    /** The application's description, under its title in the shell's sidebar header. */
    private static final String APP_DESCRIPTION = """
            var line = [...document.querySelectorAll('.text-muted-foreground')].find(s => s.closest('[x-h-sidebar-header]'));
            return line && line.innerText.trim() ? line.innerText.trim() : 'pending';
            """;

    /**
     * The texts of the open prompt dialog: its description, the visible help lines and the run button's
     * caption, joined by {@code |}.
     */
    private static final String PROMPT_TEXTS = """
            var s = window.Alpine && Alpine.store('customActions');
            if (!s || !s.promptOpen) return 'pending';
            var dialog = document.querySelector('[data-prompt-dialog]');
            var visible = (e) => e.offsetParent !== null;
            var description = [...dialog.querySelectorAll('[x-h-dialog-description]')].filter(visible).map(e => e.innerText.trim());
            var help = [...dialog.querySelectorAll('p[x-h-field-description]')].filter(visible).map(e => e.innerText.trim());
            var buttons = [...dialog.querySelectorAll('[x-h-dialog-footer] button')];
            return description.concat(help, [buttons[buttons.length - 1].innerText.trim()]).join('|');
            """;

    /**
     * Opens the dialog of the action ending in {@code %1$s} on the record {@code %2$s} through the
     * store, as a page's button does.
     */
    private static final String TRIGGER = """
            var s = window.Alpine && Alpine.store('customActions');
            var a = s && (s.actions || []).find(x => x.id.endsWith('-%1$s'));
            if (!a) return 'pending';
            if (!s.promptOpen && !s.confirmOpen) s.trigger(a, %2$s);
            return 'triggered';
            """;

    /**
     * The texts of the open confirm dialog: its description and the run button's caption, joined by
     * {@code |}.
     */
    private static final String CONFIRM_TEXTS = """
            var s = window.Alpine && Alpine.store('customActions');
            if (!s || !s.confirmOpen) return 'pending';
            var description = [...document.querySelectorAll('[x-h-dialog-description]')]
                .find(p => p.offsetParent !== null && !p.closest('[data-prompt-dialog]'));
            if (!description) return 'pending';
            var dialog = description.parentElement.parentElement;
            var buttons = [...dialog.querySelectorAll('[x-h-dialog-footer] button')];
            return description.innerText.trim() + '|' + buttons[buttons.length - 1].innerText.trim();
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Test
    void the_dialog_says_what_the_action_does_in_the_language_the_user_picked() {
        generate();

        // The generated en-US catalog carries the texts beside the action's label, as authored.
        JsonPath catalog = JsonPath.from(read("i18n/en-US/" + PROJECT + ".model.json"));
        assertEquals("Record", catalog.getString("'gdtexts-model'.actionTexts.'record-callback'.submit"));
        assertEquals("What the customer said, in a sentence.",
                catalog.getString("'gdtexts-model'.actionTexts.'record-callback'.help.Outcome"));
        assertEquals("Logs a visit for ticket {number}.", catalog.getString("'gdtexts-model'.actionTexts.'log-visit'.description"));

        // #9495: the call actions' texts, the field's help line and the application's description are
        // catalog entries too.
        assertEquals("Sends ticket {number} to the second line.",
                catalog.getString("'gdtexts-model'.actionTexts.EscalateTicket.description"));
        assertEquals("Why it cannot wait.", catalog.getString("'gdtexts-model'.actionTexts.EscalateTicket.help.reason"));
        assertEquals("Tickets and their callbacks", catalog.getString("'gdtexts-model'.t.appDescription"));
        Map<String, String> labels = catalog.getMap("'gdtexts-model'.t");
        String helpKey = labels.entrySet()
                               .stream()
                               .filter(entry -> "The ticket's number, < 20 characters".equals(entry.getValue()))
                               .map(Map.Entry::getKey)
                               .findFirst()
                               .orElseThrow(() -> new AssertionError("no catalog entry for the field's help line: " + labels));

        // A translator's bg-BG catalog, and the locale a deployment that speaks Bulgarian registers.
        write("i18n/bg-BG/" + PROJECT + ".model.json", BG_CATALOG.formatted(helpKey));
        write("configs/bg-BG.json",
                "{ \"id\": \"bg-BG\", \"label\": \"Български\", \"common\": \"/" + PROJECT + "/i18n/bg-BG/common.json\" }");
        write("i18n/bg-BG/common.json", "{}");
        write("extensions/bg-BG.extension",
                "{ \"extensionPoint\": \"application-locales\", \"module\": \"" + PROJECT + "/configs/bg-BG.json\" }");
        publish();
        synchronizationProcessor.forceProcessSynchronizers();
        int customerId = create("/customer/CustomerController", Map.of("Name", "Acme"));
        int ticketId = create("/ticket/TicketController", Map.of("Number", "T-001", "Customer", customerId));

        ide.openHomePage();

        // The ticket list; selecting the row opens its record sheet, whose overflow menu offers the
        // create-from - the page hands the dialog the record it shows.
        browser.openPath(APP + "/Ticket");
        browser.clickOnElementContainingText("td", "T-001");
        Selenide.$("[x-h-sheet] button[aria-label='More actions']")
                .shouldBe(Condition.visible)
                .click();
        browser.clickOnElementContainingText(HtmlElementType.LI, "Record Callback");
        browser.assertElementExistsByTypeAndText(HtmlElementType.HEADER2, "Record Callback");
        Selenide.switchTo()
                .defaultContent();

        String english =
                "Records that Acme was called back about ticket T-001. No e-mail is sent.|What the customer said, in a sentence.|Record";
        assertEquals(english, poll(PROMPT_TEXTS, english::equals),
                "the prompt must show the description filled from the ticket, the help line under its input and the run caption");

        // Run it: the create-from itself is unchanged by its texts.
        Selenide.executeJavaScript("var s = Alpine.store('customActions'); s.promptValues.Outcome = 'Will call again'; s.promptRun();");
        restAssuredExecutor.execute(() -> assertEquals(List.of("Will call again"), given().when()
                                                                                          .get(API + "/callback/CallbackController")
                                                                                          .then()
                                                                                          .statusCode(200)
                                                                                          .extract()
                                                                                          .jsonPath()
                                                                                          .getList("findAll { it.Ticket == " + ticketId
                                                                                                  + " }.Outcome"),
                "the prompted callback must be recorded for the ticket"), 30);

        // A create-from without a prompt: its plain confirm shows the description and the caption.
        String ticket = "{ Id: " + ticketId + ", Number: 'T-001', Customer: " + customerId + " }";
        poll("var s = window.Alpine && Alpine.store('customActions'); return s && !s.promptOpen ? 'closed' : 'pending';", "closed"::equals);
        poll(TRIGGER.formatted("log-visit", ticketId + ", " + ticket), "triggered"::equals);
        assertEquals("Logs a visit for ticket T-001.|Log", poll(CONFIRM_TEXTS, texts -> texts.endsWith("|Log")),
                "the confirm dialog must show the description and the run caption");
        Selenide.executeJavaScript("Alpine.store('customActions').cancelConfirm();");

        // The call actions' dialogs (#9495).
        poll(TRIGGER.formatted("EscalateTicket", ticketId + ", " + ticket), "triggered"::equals);
        String escalate = "Sends ticket T-001 to the second line.|Why it cannot wait.|Send";
        assertEquals(escalate, poll(PROMPT_TEXTS, escalate::equals), "a call's prompt shows its description, help and run caption");
        Selenide.executeJavaScript("Alpine.store('customActions').cancelPrompt();");
        poll(TRIGGER.formatted("CloseTicket", ticketId + ", " + ticket), "triggered"::equals);
        assertEquals("Closes ticket T-001.|Close it", poll(CONFIRM_TEXTS, texts -> texts.endsWith("|Close it")));
        Selenide.executeJavaScript("Alpine.store('customActions').cancelConfirm();");

        // The field's help line renders as text - its "<" included - and the header carries the
        // application's description.
        browser.openPath(APP + "/Ticket/" + ticketId + "/edit");
        String help = poll(FIELD_HELP, line -> line.contains("ticket's number"));
        assertTrue(help.contains("The ticket's number, < 20 characters"), help);
        assertEquals("Tickets and their callbacks", poll(APP_DESCRIPTION, "Tickets and their callbacks"::equals));

        // The same dialogs in Bulgarian, from the translator's catalog.
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
        Selenide.executeJavaScript("localStorage.setItem('codbex.harmonia.language', 'bg');");
        browser.openPath(APP + "/Ticket/" + ticketId + "/edit");
        Selenide.refresh();

        poll(TRIGGER.formatted("record-callback", ticketId + ", " + ticket), "triggered"::equals);
        String bulgarian = "Записва, че на Acme е върнато обаждане по заявка T-001. Не се изпраща имейл."
                + "|Какво каза клиентът, с едно изречение.|Запиши";
        assertEquals(bulgarian, poll(PROMPT_TEXTS, bulgarian::equals), "the prompt's texts must be translated from the model's catalog");
        Selenide.executeJavaScript("Alpine.store('customActions').cancelPrompt();");

        poll(TRIGGER.formatted("log-visit", ticketId + ", " + ticket), "triggered"::equals);
        assertEquals("Отбелязва посещение по заявка T-001.|Отбележи", poll(CONFIRM_TEXTS, texts -> texts.endsWith("|Отбележи")),
                "the confirm's texts must be translated from the model's catalog");
        Selenide.executeJavaScript("Alpine.store('customActions').cancelConfirm();");

        // #9495: a call's dialog, the field's help line and the application's description in Bulgarian.
        poll(TRIGGER.formatted("EscalateTicket", ticketId + ", " + ticket), "triggered"::equals);
        String escalateBg = "Изпраща заявка T-001 към втората линия.|Защо не може да чака.|Изпрати";
        assertEquals(escalateBg, poll(PROMPT_TEXTS, escalateBg::equals), "a call's prompt must be translated from the model's catalog");
        Selenide.executeJavaScript("Alpine.store('customActions').cancelPrompt();");
        poll(TRIGGER.formatted("CloseTicket", ticketId + ", " + ticket), "triggered"::equals);
        assertEquals("Затваря заявка T-001.|Затвори", poll(CONFIRM_TEXTS, texts -> texts.endsWith("|Затвори")));
        Selenide.executeJavaScript("Alpine.store('customActions').cancelConfirm();");
        String helpBg = poll(FIELD_HELP, line -> line.contains("Номерът"));
        assertTrue(helpBg.contains("Номерът на заявката, < 20 знака"), helpBg);
        assertEquals("Заявки и обратните обаждания по тях", poll(APP_DESCRIPTION, "Заявки и обратните обаждания по тях"::equals));
    }

    private int create(String controller, Map<String, Object> body) {
        AtomicReference<Integer> id = new AtomicReference<>();
        restAssuredExecutor.execute(() -> id.set(given().contentType(ContentType.JSON)
                                                        .body(body)
                                                        .when()
                                                        .post(API + controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .jsonPath()
                                                        .getInt("Id")));
        return id.get();
    }

    private static String poll(String script, Predicate<String> settled) {
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        String value;
        do {
            value = Selenide.executeJavaScript(script);
            if (value != null && !"pending".equals(value) && settled.test(value)) {
                return value;
            }
            Selenide.sleep(POLL_INTERVAL_MILLIS);
        } while (System.currentTimeMillis() < deadline);
        return value;
    }

    private static String projectPath() {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    }

    private String read(String path) {
        return new String(repository.getResource(projectPath() + "/" + path)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }

    private void write(String path, String content) {
        String full = projectPath() + "/" + path;
        if (repository.hasResource(full)) {
            repository.getResource(full)
                      .setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(full, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    private void generate() {
        write("app.intent", INTENT);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publish() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    @AfterEach
    void cleanup() {
        Selenide.executeJavaScript("localStorage.removeItem('codbex.harmonia.language');");
        Configuration.remove(DirigibleConfig.APPLICATION_LANGUAGES.getKey());
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(projectPath())) {
            repository.removeCollection(projectPath());
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
