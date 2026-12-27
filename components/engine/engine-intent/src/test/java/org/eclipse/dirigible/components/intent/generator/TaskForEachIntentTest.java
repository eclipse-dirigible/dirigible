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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.components.intent.generator.bpmn.BpmnIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A user task asked once per row of a related entity, with a rule over the answers - dirigible
 * #9891: an approval by several named people with a quorum.
 */
class TaskForEachIntentTest {

    private static final String YAML = """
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
                  - { name: state, type: string, length: 20 }
              - name: OrderApprover
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: decision, type: string, length: 20, readOnly: true }
                  - { name: decidedAt, type: timestamp, readOnly: true }
                relations:
                  - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }
                  - { name: Approver, kind: manyToOne, to: Employee, required: true }
            forms:
              - { name: ApproveOrder, forEntity: Order, fields: [customer], actions: [approve, reject] }
            processes:
              - name: OrderApproval
                trigger: { onCreate: Order }
                steps:
                  - name: approve
                    kind: userTask
                    args:
                      forEach: OrderApprover
                      assignee: { path: Approver, fallback: manager }
                      form: ApproveOrder
                      stamp: { at: decidedAt }
                      outcome: decision
                      completeWhen: { action: approve, count: 2 }
                      failWhen: { action: reject, count: 1 }
                  - { name: decide, kind: decision, args: { if: "approveResult == 'complete'", then: activate, else: refuse } }
                  - { name: activate, kind: serviceTask, args: { setField: state, value: approved, next: end } }
                  - { name: refuse, kind: serviceTask, args: { setField: state, value: refused, next: end } }
            """;

    private static final String STEP = "process [OrderApproval] step [approve] ";

    @Test
    void theTaskIsAMultiInstanceOneOverTheRows() {
        String bpmn = generated(YAML, "/OrderApproval.bpmn");

        assertTrue(bpmn.contains(
                "<userTask id=\"approve\" name=\"Approve\" flowable:assignee=\"${__assignees_approve[loopCounter]}\" flowable:candidateGroups=\"Manager"),
                bpmn);
        assertTrue(bpmn.contains("<flowable:property name=\"taskRows\" value=\"approve\">"), bpmn);
        assertTrue(bpmn.contains("<flowable:property name=\"taskCompleteWhen\" value=\"approve:count:2\">"), bpmn);
        assertTrue(bpmn.contains("<flowable:property name=\"taskFailWhen\" value=\"reject:count:1\">"), bpmn);
        assertTrue(
                bpmn.contains(
                        """
                                      </extensionElements>
                                      <multiInstanceLoopCharacteristics isSequential="false" flowable:collection="${approveRows}" flowable:elementVariable="approveRow">
                                        <completionCondition>${approveDecided}</completionCondition>
                                      </multiInstanceLoopCharacteristics>
                                    </userTask>
                                """),
                bpmn);
        assertTrue(bpmn.contains("approveResult == 'complete'"), bpmn);
    }

    @Test
    void theRowsAreReadRightBeforeTheTask() {
        String bpmn = generated(YAML, "/OrderApproval.bpmn");

        assertTrue(bpmn.contains("gen.events.sales.OrderApprovalApproveRows"), bpmn);
        assertTrue(bpmn.contains("sourceRef=\"orderApprovalApproveRows\" targetRef=\"approve\""), bpmn);
        assertFalse(bpmn.contains("ResolveOrderApprovalApproveAssignee"), "the record names nobody - each row does");
    }

    @Test
    void sequentialAsksOneAfterAnother() {
        assertTrue(generated(YAML.replace("outcome: decision", "outcome: decision\n          sequential: true"),
                "/OrderApproval.bpmn").contains("isSequential=\"true\""));
    }

    @Test
    void theShortRulesCountEveryAnswer() {
        assertEquals("*:percent:100", TaskForEachSupport.rule("all"));
        assertEquals("*:count:1", TaskForEachSupport.rule("any"));
        assertEquals("approve:percent:50", TaskForEachSupport.rule(Map.of("action", "approve", "percent", 50)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGlueDescribesTheRowsAndTheAnswerWrittenOnThem() {
        Map<String, Object> glue = GsonHelper.fromJson(generated(YAML, ".glue"), Map.class);

        Map<String, Object> rows = ((List<Map<String, Object>>) glue.get("taskRows")).get(0);
        assertEquals("OrderApprovalApproveRows", rows.get("handler"));
        assertEquals("OrderApprovalApproveRowDeleted", rows.get("deletedHandler"));
        assertEquals("OrderApprover", rows.get("rowEntity"));
        assertEquals("Order", rows.get("rowFkProperty"));
        assertEquals("Approver", rows.get("firstFkProperty"));
        assertEquals("Email", rows.get("identityProperty"));
        assertTrue(((List<?>) glue.get("assignees")).isEmpty());
        Map<String, Object> stamp = ((List<Map<String, Object>>) glue.get("stampListeners")).get(0);
        assertEquals("OrderApprover", stamp.get("entity"));
        assertEquals("approve", stamp.get("rowsOf"));
        assertEquals("Decision", stamp.get("outcomeField"));
        assertEquals("DecidedAt", stamp.get("atField"));
    }

    @Test
    void anOutcomeAloneIsWrittenToo() {
        assertEquals(1, StampSupport.stamps(IntentParser.parse(YAML.replace("          stamp: { at: decidedAt }\n", "")))
                                    .size());
    }

    @Test
    void severalRelationsNeedAVia() {
        String two = YAML.replace("      - { name: Approver, kind: manyToOne, to: Employee, required: true }",
                "      - { name: Approver, kind: manyToOne, to: Employee, required: true }\n"
                        + "      - { name: Replaces, kind: manyToOne, to: Order }");
        assertIssue(two, STEP + "forEach [OrderApprover] has several to-one relations to [Order] - name the one that selects the rows");
        IntentParser.parse(two.replace("forEach: OrderApprover", "forEach: OrderApprover\n          via: Order"));
        assertIssue(two.replace("forEach: OrderApprover", "forEach: OrderApprover\n          via: Approver"),
                STEP + "via [Approver] is not a to-one relation of [OrderApprover] to [Order]");
    }

    @Test
    void theRowsMustBelongToTheRecord() {
        assertIssue(YAML.replace("forEach: OrderApprover", "forEach: Employee"),
                STEP + "forEach [Employee] has no to-one relation to [Order]");
        assertIssue(YAML.replace("forEach: OrderApprover", "forEach: Approvers"), STEP + "forEach references unknown entity [Approvers]");
    }

    @Test
    void theRulesAreRefusedWhenNobodyCouldMeetThem() {
        String complete = "completeWhen: { action: approve, count: 2 }";
        assertIssue(YAML.replace("          " + complete + "\n", ""), STEP + "declares forEach without completeWhen");
        assertIssue(YAML.replace(complete, "completeWhen: { action: approve, count: 0 }"), STEP + "completeWhen count [0] must be");
        assertIssue(YAML.replace(complete, "completeWhen: { action: approve, percent: 0 }"), STEP + "completeWhen percent [0] must be");
        assertIssue(YAML.replace(complete, "completeWhen: { action: approve, percent: 101 }"), STEP + "completeWhen percent [101] must be");
        assertIssue(YAML.replace(complete, "completeWhen: { action: approve, count: 1, percent: 50 }"),
                STEP + "completeWhen must declare one of count and percent");
        assertIssue(YAML.replace(complete, "completeWhen: { action: confirm, count: 1 }"),
                STEP + "completeWhen counts the action [confirm], which the step's form does not offer");
        assertIssue(YAML.replace(complete, "completeWhen: most"), STEP + "completeWhen [most] must be all, any, or");
        assertIssue(YAML.replace("failWhen: { action: reject, count: 1 }", "failWhen: { count: 1 }"),
                STEP + "failWhen must name the action that fails the step");
        assertIssue(YAML.replace(complete, "completeWhen: { action: approve, cuont: 2 }"),
                STEP + "completeWhen declares unknown key [cuont]");
    }

    @Test
    void theFieldsAnAnswerWritesAreTheRows() {
        assertIssue(YAML.replace("outcome: decision", "outcome: state"),
                STEP + "outcome [state] must be a string field of [OrderApprover]");
        assertIssue(YAML.replace("at: decidedAt", "at: decision"),
                STEP + "stamp at [decision] must be a timestamp field of [OrderApprover]");
        assertIssue(YAML.replace("path: Approver", "path: Customer"),
                STEP + "declares assignee path [Customer] but [OrderApprover] has no to-one relation [Customer]");
        assertIssue(YAML.replace("assignee: { path: Approver, fallback: manager }", "assignee: manager"),
                STEP + "declares forEach, so its assignee must be the person each row names");
        assertIssue(YAML.replace("fields: [customer], actions", "fields: [customer], editable: [customer], actions"),
                STEP + "declares forEach but its form [ApproveOrder] has editable fields [customer]");
    }

    @Test
    void theStepsAfterItBranchOnItsResult() {
        assertIssue(YAML.replace("approveResult == 'complete'", "action == 'approve'"),
                "process [OrderApproval] decision [decide] tests the action, which after step [approve] is only that of its last answer");
        assertIssue(YAML.replace("approveResult == 'complete'", "approveResult == 'approved'"),
                "process [OrderApproval] decision [decide] compares [approveResult] with [approved]");
        assertIssue(YAML.replace("{ name: state,", "{ name: approveResult,")
                        .replace("setField: state", "setField: approveResult"),
                STEP + "declares forEach, which publishes the process variable [approveResult]");
    }

    @Test
    void theCompanionsMeanNothingWithoutForEach() {
        String plain = YAML.replace("          forEach: OrderApprover\n", "");
        assertIssue(plain, STEP + "declares outcome without forEach");
        assertIssue(plain, STEP + "declares completeWhen without forEach");
        assertIssue(plain, STEP + "declares failWhen without forEach");
    }

    @Test
    void aRuleCountingARefusalToIsAnAdvisory() {
        IntentGenerationContext context = context(YAML.replace("completeWhen: { action: approve, count: 2 }", "completeWhen: all")
                                                      .replace("          failWhen: { action: reject, count: 1 }\n", ""),
                mock(IRepository.class));
        new BpmnIntentGenerator().generate(context);

        assertTrue(context.getAdvisories()
                          .stream()
                          .anyMatch(advisory -> advisory.contains("step [approve] completeWhen counts every answer")),
                context.getAdvisories()
                       .toString());
    }

    private static void assertIssue(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.contains(expected)),
                "expected an issue containing [" + expected + "] but got " + ex.getIssues());
    }

    private static IntentGenerationContext context(String yaml, IRepository repository) {
        IntentModel model = IntentParser.parse(yaml);
        IResource missing = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        when(missing.exists()).thenReturn(false);
        IntentGenerationContext context = new IntentGenerationContext(model, "/sales", "sales", "workspace", "app", repository);
        context.setSettings(IntentSettings.scaffold(model));
        return context;
    }

    /** The generated file whose path ends so. */
    private static String generated(String yaml, String suffix) {
        IRepository repository = mock(IRepository.class);
        IntentGenerationContext context = context(yaml, repository);

        new BpmnIntentGenerator().generate(context);
        new GlueIntentGenerator().generate(context);

        ArgumentCaptor<String> paths = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> contents = ArgumentCaptor.forClass(byte[].class);
        verify(repository, atLeastOnce()).createResource(paths.capture(), contents.capture());
        for (int i = 0; i < paths.getAllValues()
                                 .size(); i++) {
            if (paths.getAllValues()
                     .get(i)
                     .endsWith(suffix)) {
                return new String(contents.getAllValues()
                                          .get(i),
                        StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("no " + suffix + " was written; wrote " + paths.getAllValues());
    }
}
