/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.NotificationIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * Named mail layouts that notify blocks share (dirigible #9251): {@code mailLayouts:} declared
 * once, picked by a block's {@code layout:} or the model's {@code mailLayout:} default, with the
 * block's own {@code html} / {@code body} in the layout's {@code {content}} slot - at every call
 * site.
 */
class GlueNotifyMailLayoutTest {

    private static final String ESCAPE = "org.eclipse.dirigible.sdk.mail.Html.escape(";

    private static final String LAYOUT_HTML = "<div class=\"header\">Acme</div>{content}<div class=\"footer\">Invoice {number}</div>";
    private static final String LAYOUT_BODY = "{content}\n\n-- Acme";

    private static final String YAML = """
            name: billing
            mailLayout: standard
            mailLayouts:
              - name: standard
                html: '<div class="header">Acme</div>{content}<div class="footer">Invoice {number}</div>'
                body: "{content}\\n\\n-- Acme"
              - name: bare
                body: "[{content}]"
            entities:
              - name: InvoiceStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: email, type: string }
              - name: Invoice
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: paid, type: decimal }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }

            processes:
              - name: InvoiceIssue
                trigger: { onCreate: Invoice }
                steps:
                  - name: mailIt
                    kind: serviceTask
                    args:
                      notify:
                        layout: bare
                        to: Customer.email
                        subject: "Invoice {number}"
                        body: "Dear {Customer.name}."
                        html: "<p>Dear {Customer.name}.</p>"
                      next: end
                  - { name: end, kind: end }

            notifications:
              - name: invoiceCreated
                event: { onCreate: Invoice }
                to: Customer.email
                subject: "Invoice {number}"
                body: "Invoice created."
                html: "<p>Invoice created.</p>"

            transitions:
              - name: VoidInvoice
                forEntity: Invoice
                from: [3]
                setStatus: 8
                notify:
                  layout: none
                  to: Customer.email
                  subject: "Invoice {number} was voided"
                  body: "Voided."
                  html: "<p>Voided.</p>"

            schedules:
              - name: dunning
                cron: "0 0 8 * * ?"
                entity: Invoice
                where: [ { field: paid, op: eq, value: 0 } ]
                notify:
                  layout: standard
                  to: Customer.email
                  subject: "Reminder for invoice {number}"
                  body: "Please settle it."
            """;

    @Test
    void theDefaultLayoutWrapsBothPartsOfABlockThatNamesNone() {
        NotificationIntent notification = IntentParser.parse(YAML)
                                                      .getNotifications()
                                                      .get(0);
        assertEquals(LAYOUT_HTML.replace("{content}", "<p>Invoice created.</p>"), notification.getHtml());
        assertEquals(LAYOUT_BODY.replace("{content}", "Invoice created."), notification.getBody());
        assertEquals("Invoice {number}", notification.getSubject(), "the subject is the block's alone");
    }

    @Test
    void theLayoutsOwnPlaceholdersResolveAsTheBlocksDo() {
        Map<String, Object> n = GlueIntentGenerator.buildNotificationsForTest(IntentParser.parse(YAML))
                                                   .get(0);
        assertEquals(
                GlueRendering.message("billing:billing-model.mail.notifications.invoiceCreated.html",
                        LAYOUT_HTML.replace("{content}", "<p>Invoice created.</p>"), "number", ESCAPE + "entity.Number)"),
                n.get("htmlExpression"), "the footer's {number} is a value of the record, escaped like any in the markup");
    }

    @Test
    void aNamedLayoutWrapsOnlyThePartsItCarries() {
        Map<String, Object> args = IntentParser.parse(YAML)
                                               .getProcesses()
                                               .get(0)
                                               .getSteps()
                                               .get(0)
                                               .getArgs();
        Map<?, ?> notify = (Map<?, ?>) args.get("notify");
        assertEquals("[Dear {Customer.name}.]", notify.get("body"));
        assertEquals("<p>Dear {Customer.name}.</p>", notify.get("html"), "the bare layout carries no html, so the markup is the block's");
        assertFalse(notify.containsKey("layout"), "the generators never see the key");
        Map<String, Object> send = GlueIntentGenerator.buildSendsForTest(IntentParser.parse(YAML))
                                                      .get(0);
        assertEquals(GlueRendering.message("billing:billing-model.mail.steps.InvoiceIssue.mailIt.body", "[Dear {Customer.name}.]",
                "Customer.name", "(Customer == null ? null : Customer.Name)"), send.get("notifyBodyExpression"));
    }

    @Test
    void layoutNoneKeepsABlockOutOfTheDefault() {
        NotificationIntent notify = IntentParser.parse(YAML)
                                                .getTransitions()
                                                .get(0)
                                                .getNotify();
        assertEquals("Voided.", notify.getBody());
        assertEquals("<p>Voided.</p>", notify.getHtml());
    }

    @Test
    void aLayoutNeverInventsAnHtmlPart() {
        IntentModel model = IntentParser.parse(YAML);
        NotificationIntent notify = model.getSchedules()
                                         .get(0)
                                         .getNotify();
        assertEquals(LAYOUT_BODY.replace("{content}", "Please settle it."), notify.getBody());
        assertNull(notify.getHtml());
        assertFalse(GlueIntentGenerator.buildSchedulesForTest(model)
                                       .get(0)
                                       .containsKey("htmlExpression"));
    }

    @Test
    void withoutLayoutsNothingChanges() {
        String plain = YAML.replace("mailLayout: standard\n", "")
                           .replace("      layout: standard\n", "");
        NotificationIntent notification = IntentParser.parse(plain)
                                                      .getNotifications()
                                                      .get(0);
        assertEquals("Invoice created.", notification.getBody());
        assertEquals("<p>Invoice created.</p>", notification.getHtml());
    }

    @Test
    void anUndeclaredLayoutIsRefusedNamingTheDeclaredOnes() {
        String issues = issues(YAML.replace("layout: bare", "layout: bar"));
        assertTrue(issues.contains("process [InvoiceIssue] step [mailIt] notify layout [bar] is not declared in mailLayouts"
                + " - declared: [standard, bare]"), issues);
        assertTrue(issues.contains("did you mean [bare]"), issues);
        issues = issues(YAML.replace("mailLayout: standard", "mailLayout: fancy"));
        assertTrue(issues.contains("mailLayout [fancy] is not declared in mailLayouts"), issues);
    }

    @Test
    void aLayoutMustCarryTheSlotExactlyOnce() {
        String issues = issues(YAML.replace("body: \"[{content}]\"", "body: \"[no slot]\""));
        assertTrue(issues.contains("mail layout [bare] body carries {content} 0 times"), issues);
        issues = issues(YAML.replace("body: \"[{content}]\"", "body: \"{content} {content}\""));
        assertTrue(issues.contains("mail layout [bare] body carries {content} 2 times"), issues);
    }

    @Test
    void aMalformedLayoutListIsRefused() {
        String issues = issues(YAML.replace("  - name: bare\n    body: \"[{content}]\"\n",
                "  - name: bare\n    text: \"[{content}]\"\n  - name: standard\n    body: \"{content}\"\n  - name: none\n    body: \"{content}\"\n"));
        assertTrue(issues.contains("mail layout [bare] declares unknown key [text]"), issues);
        assertTrue(issues.contains("mail layout [bare] declares neither html nor body"), issues);
        assertTrue(issues.contains("mail layout [standard] is declared twice"), issues);
        assertTrue(issues.contains("mail layout [none] uses a reserved name"), issues);
    }

    private static String issues(String yaml) {
        try {
            IntentParser.parse(yaml);
            throw new AssertionError("expected the intent to be refused");
        } catch (IntentValidationException expected) {
            return String.join("; ", expected.getIssues());
        }
    }
}
