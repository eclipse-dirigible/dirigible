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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.eclipse.dirigible.components.intent.generator.bpmn.BpmnIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A user task stamps who completed it, and when, into fields of its record - dirigible #9248.
 *
 * <p>
 * The completer of a user task was known to the engine only, so every approval that showed
 * "approved by, approved at" carried a hand-written delegate reading a platform variable.
 * {@code stamp: { by, at }} writes both through a generated {@code complete} task listener.
 */
class StampIntentTest {

    private static final String YAML =
            """
                    name: sales
                    entities:
                      - name: Employee
                        identity: email
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: email, type: string, length: 200 }
                      - name: Order
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: customer, type: string, length: 100 }
                          - { name: decidedBy, type: string, length: 200, readOnly: true }
                          - { name: decidedAt, type: timestamp, readOnly: true }
                          - { name: quantity, type: integer }
                        relations:
                          - { name: Approver, kind: manyToOne, to: Employee }
                    forms:
                      - { name: ReviewOrder, forEntity: Order, fields: [customer], actions: [confirm] }
                    processes:
                      - name: OrderApproval
                        trigger: { onCreate: Order }
                        steps:
                          - { name: review, kind: userTask, args: { assignee: ADMINISTRATOR, form: ReviewOrder, stamp: { by: decidedBy, at: decidedAt } } }
                          - { name: done, kind: end }
                    """;

    @Test
    void aLoginAndAMomentResolveToTheirProperties() {
        List<StampSupport.Stamp> stamps = StampSupport.stamps(IntentParser.parse(YAML));

        assertEquals(1, stamps.size());
        StampSupport.Stamp stamp = stamps.get(0);
        assertEquals("OrderApproval", stamp.process());
        assertEquals("review", stamp.step());
        assertEquals("OrderApprovalReviewStampListener", stamp.className());
        assertEquals("Order", stamp.entity());
        assertEquals("Id", stamp.keyProperty());
        assertEquals("intValue", stamp.keyAccessor());
        assertEquals("DecidedBy", stamp.byField());
        assertNull(stamp.byRelation());
        assertEquals("DecidedAt", stamp.atField());
    }

    @Test
    void aRelationToTheIdentityEntityIsStampedWithTheCompletersRecord() {
        StampSupport.Stamp stamp = StampSupport.stamps(IntentParser.parse(YAML.replace("by: decidedBy", "by: Approver")))
                                               .get(0);

        assertNull(stamp.byField());
        assertEquals("Approver", stamp.byRelation()
                                      .getName());
    }

    @Test
    void eitherHalfMayStandAlone() {
        StampSupport.Stamp stamp =
                StampSupport.stamps(IntentParser.parse(YAML.replace("stamp: { by: decidedBy, at: decidedAt }", "stamp: { at: decidedAt }")))
                            .get(0);

        assertNull(stamp.byField());
        assertNull(stamp.byRelation());
        assertEquals("DecidedAt", stamp.atField());
    }

    @Test
    void theUserTaskListensToItsCompletion() {
        String bpmn = bpmn(YAML);

        assertTrue(bpmn.contains(
                "<flowable:taskListener event=\"complete\" class=\"gen.events.sales.OrderApprovalReviewStampListener\"></flowable:taskListener>"),
                bpmn);
    }

    @Test
    void aTaskWithoutAStampStaysAsItWas() {
        String bpmn = bpmn(YAML.replace(", stamp: { by: decidedBy, at: decidedAt }", ""));

        assertFalse(bpmn.contains("taskListener"), bpmn);
    }

    @Test
    void anEmptyStampIsRejected() {
        assertIssue(YAML.replace("stamp: { by: decidedBy, at: decidedAt }", "stamp: {}"),
                "process [OrderApproval] step [review] stamp must name the field it writes the completer into (by), the moment (at), or both");
    }

    @Test
    void anUnknownKeyIsRejected() {
        assertIssue(YAML.replace("stamp: { by: decidedBy, at: decidedAt }", "stamp: { by: decidedBy, when: decidedAt }"),
                "process [OrderApproval] step [review] stamp declares unknown key [when]");
    }

    @Test
    void aByThatIsNoMemberIsRejected() {
        assertIssue(YAML.replace("by: decidedBy", "by: approvedBy"),
                "process [OrderApproval] step [review] stamp by [approvedBy] is neither a string field nor a manyToOne/oneToOne relation of [Order]");
    }

    @Test
    void aByOverANumberIsRejected() {
        assertIssue(YAML.replace("by: decidedBy", "by: quantity"),
                "process [OrderApproval] step [review] stamp by [quantity] is of type [integer] - the completer's login is written into a string field");
    }

    @Test
    void aByOverARelationWithoutIdentityIsRejected() {
        assertIssue(YAML.replace("by: decidedBy", "by: Approver")
                        .replace("    identity: email\n", ""),
                "process [OrderApproval] step [review] stamp by [Approver] targets [Employee], which declares no identity");
    }

    @Test
    void anAtThatIsNoTimestampIsRejected() {
        assertIssue(YAML.replace("at: decidedAt", "at: customer"),
                "process [OrderApproval] step [review] stamp at [customer] must be a timestamp field of [Order]");
    }

    @Test
    void aStampWithoutATriggerIsRejected() {
        assertIssue(YAML.replace("    trigger: { onCreate: Order }\n", ""),
                "process [OrderApproval] step [review] declares stamp but the process has no trigger entity to write it on");
    }

    @Test
    void aStampOnAServiceTaskIsRejected() {
        assertIssue(YAML.replace("{ name: done, kind: end }",
                "{ name: mark, kind: serviceTask, args: { setField: customer, value: done, stamp: { at: decidedAt } } }\n      - { name: done, kind: end }"),
                "process [OrderApproval] step [mark] declares arg [stamp] but is a serviceTask");
    }

    private static void assertIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.contains(expected)),
                "expected an issue containing [" + expected + "] but got " + ex.getIssues());
    }

    private static String bpmn(String yaml) {
        IntentModel model = IntentParser.parse(yaml);
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        when(missing.exists()).thenReturn(false);
        IntentGenerationContext context = new IntentGenerationContext(model, "/sales", "sales", "workspace", "app", repository);
        context.setSettings(IntentSettings.scaffold(model));

        new BpmnIntentGenerator().generate(context);

        ArgumentCaptor<String> paths = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> contents = ArgumentCaptor.forClass(byte[].class);
        verify(repository, atLeastOnce()).createResource(paths.capture(), contents.capture());
        for (int i = 0; i < paths.getAllValues()
                                 .size(); i++) {
            if (paths.getAllValues()
                     .get(i)
                     .endsWith("/OrderApproval.bpmn")) {
                return new String(contents.getAllValues()
                                          .get(i),
                        StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("the process BPMN was not written; wrote " + paths.getAllValues());
    }
}
