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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.SeedIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * The conditional blocks of a notify block's texts (#9252): every {@code {#if <condition>}} becomes
 * a boolean the generated code computes and passes to the renderer under the condition as written,
 * and a block the generator could not decide is refused at parse.
 */
class GlueNotifyConditionsTest {

    private static final String PRESENT = "org.eclipse.dirigible.sdk.mail.MailTexts.present(";

    private static final String BODY = """
            Your request {number} was declined.
            {#if declineReason}Reason: {declineReason}{/if}
            {#if Status == Approved}It is on its way.{/if}
            """;

    private static final String YAML = """
            name: requests
            entities:
              - name: RequestStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                  - { name: email, type: string }
              - name: Request
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: number, type: string }
                  - { name: declineReason, type: string }
                  - { name: urgent, type: boolean }
                relations:
                  - { name: Customer, kind: manyToOne, to: Customer }
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }

            notifications:
              - name: requestDecided
                event: { onUpdate: Request }
                to: Customer.email
                subject: "Request {number}{#if urgent == true} (urgent){/if}"
                body: |
                  Your request {number} was declined.
                  {#if declineReason}Reason: {declineReason}{/if}
                  {#if Status == Approved}It is on its way.{/if}
                html: "<p>{#if Customer.name}Dear {Customer.name},{/if}</p>"

            seeds:
              - name: request-statuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Approved }
            """;

    private static final String KEY = "requests:requests-model.mail.notifications.requestDecided.";

    @Test
    void aSetTestAndAStatusComparisonBecomeTheOutcomesTheRendererReads() {
        assertEquals(
                GlueRendering.message(KEY + "body", BODY, "number", "entity.Number", "declineReason", "entity.DeclineReason",
                        "#if declineReason", PRESENT + "entity.DeclineReason)", "#if Status == Approved",
                        "(entity.Status != null && entity.Status.longValue() == 2L)"),
                notification().get("bodyExpression"),
                "the status name is compared as its seed id, and the text keeps the name for its translators");
    }

    @Test
    void aSubjectComparesATypedFieldAsAWhenGuardDoes() {
        assertEquals(GlueRendering.message(KEY + "subject", "Request {number}{#if urgent == true} (urgent){/if}", "number", "entity.Number",
                "#if urgent == true", "java.util.Objects.equals(entity.Urgent, true)"), notification().get("subjectExpression"));
    }

    @Test
    void aConditionWrittenWithExtraSpacesIsPassedTrimmed() {
        String spaced = "Request {number}{#if   urgent == true  } (urgent){/if}";
        Map<String, Object> notification = GlueIntentGenerator.buildNotificationsForTest(
                IntentParser.parse(YAML.replace("Request {number}{#if urgent == true} (urgent){/if}", spaced)))
                                                              .get(0);
        assertEquals(
                GlueRendering.message(KEY + "subject", spaced, "number", "entity.Number", "#if urgent == true",
                        "java.util.Objects.equals(entity.Urgent, true)"),
                notification.get("subjectExpression"),
                "the renderer looks the condition up trimmed, so the generated code passes it trimmed");
    }

    @Test
    void aSeedKeyThatIsNoIntIsNoSeededId() {
        EntityIntent status = new EntityIntent();
        status.setName("RequestStatus");
        SeedIntent seed = new SeedIntent();
        seed.setEntity("RequestStatus");
        seed.setRows(List.of(Map.of("id", "99999999999", "name", "Huge"), Map.of("id", "x", "name", "Named"),
                Map.of("id", " 2 ", "name", "Approved")));
        assertEquals(Map.of("Approved", 2), IntentEntities.seededIds(List.of(seed), status));
    }

    @Test
    void aRelationPathIsTestedThroughTheLoadItsPlaceholderReads() {
        Map<String, Object> notification = notification();
        assertEquals(GlueRendering.html(KEY + "html", "<p>{#if Customer.name}Dear {Customer.name},{/if}</p>", "Customer.name",
                "(Customer == null ? null : Customer.Name)", "#if Customer.name", PRESENT + "(Customer == null ? null : Customer.Name))"),
                notification.get("htmlExpression"));
    }

    @Test
    void aBlockMustBeClosedAndNotNested() {
        assertIssue(YAML.replace("{#if Status == Approved}It is on its way.{/if}", "{#if Status == Approved}It is on its way."),
                "notification [requestDecided] body opens a block that is never closed");
        assertIssue(YAML.replace("{#if declineReason}Reason: {declineReason}{/if}", "Reason: {declineReason}{/if}"),
                "notification [requestDecided] body has a {/if} that closes no block");
        assertIssue(YAML.replace("{#if declineReason}Reason: {declineReason}{/if}", "{#if declineReason}{#if urgent}x{/if}{/if}"),
                "body opens [{#if urgent}] inside another block - blocks do not nest");
        assertIssue(YAML.replace("{#if declineReason}Reason: {declineReason}{/if}", "{#each declineReason}x{/each}"),
                "body has the tag [{#each declineReason}] - a block is {#if <condition>}...{/if}, its only directive");
    }

    @Test
    void aConditionMustReadAPropertyOfTheRecord() {
        assertIssue(YAML.replace("{#if declineReason}", "{#if declineReasn}"),
                "body block [{#if declineReasn}]: [declineReasn] is not a field or to-one relation of [Request]");
        assertIssue(YAML.replace("{#if Customer.name}", "{#if Customer.nme}"),
                "html block [{#if Customer.nme}]: [nme] is not a field of [Customer]");
        assertIssue(YAML.replace("{#if declineReason}", "{#if recordUrl}"), "tests the link [recordUrl], which is always there");
        assertIssue(YAML.replace("{#if declineReason}", "{#if declineReason > 3}"),
                "tests [declineReason > 3] - a condition is a field or relation path, set or not, or `<Property> ==|!= <literal>`");
    }

    @Test
    void aComparisonIsHeldToTheWhenGuardRules() {
        assertIssue(YAML.replace("Status == Approved", "Status == Shipped"),
                "compares [Status] with [Shipped], which is not a row of [RequestStatus] seeded in this model - known: [Open, Approved]");
        assertIssue(YAML.replace("urgent == true", "urgent == maybe"), "compares [urgent], a [boolean], with [maybe]");
    }

    @Test
    void aMultiHopConditionIsCheckedWithThePlaceholders() {
        assertIssue(YAML.replace("{#if Customer.name}", "{#if Customer.region.name}"),
                "placeholder [{Customer.region.name}]: [region] is not a to-one relation of [Customer]");
    }

    private static Map<String, Object> notification() {
        return GlueIntentGenerator.buildNotificationsForTest(IntentParser.parse(YAML))
                                  .get(0);
    }

    private static void assertIssue(String yaml, String expected) {
        String issues;
        try {
            IntentParser.parse(yaml);
            throw new AssertionError("expected the intent to be refused with [" + expected + "]");
        } catch (IntentValidationException refused) {
            issues = String.join("; ", refused.getIssues());
        }
        assertTrue(issues.contains(expected), issues);
    }
}
