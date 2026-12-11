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

import org.eclipse.dirigible.components.intent.generator.bpmn.BpmnIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * A user task the outside world can overtake (#9247): {@code endOn:} ends the waiting task on an
 * entity event and continues the flow at the entry's {@code next}. Pins the parse (the refusals),
 * the glue listener that correlates the event, and the interrupting message boundary event it
 * correlates.
 */
class UserTaskEndIntentTest {

    static final String YAML = """
            name: purchasing
            entities:
              - name: RequestStatus
                kind: setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: PurchaseRequest
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string }
                relations:
                  - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
              - name: RequestNote
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: text, type: string }
                relations:
                  - { name: request, kind: manyToOne, to: PurchaseRequest, composition: true }
            seeds:
              - name: requestStatuses
                entity: RequestStatus
                rows:
                  - { id: 1, name: SUBMITTED }
                  - { id: 2, name: WITHDRAWN }
            processes:
              - name: Approval
                trigger: { onCreate: PurchaseRequest }
                steps:
                  - name: review
                    kind: userTask
                    args:
                      assignee: approver
                      endOn:
                        - { onUpdate: PurchaseRequest, when: "Status == WITHDRAWN", next: closeRequest }
                        - { onCreate: RequestNote, via: request, next: end }
                      next: approved
                  - { name: closeRequest, kind: serviceTask, args: { delegate: %s, next: end } }
                  - { name: approved,     kind: serviceTask, args: { delegate: %s, next: end } }
            """;

    private static String yaml() {
        return YAML.formatted("com.example.CloseRequest", "com.example.Approved");
    }

    @Test
    void eachEndOnEntryGetsAListenerCorrelatingItsOwnMessage() {
        List<Map<String, Object>> ends = GlueIntentGenerator.buildTaskEndsForTest(IntentParser.parse(yaml()));
        assertEquals(2, ends.size());

        Map<String, Object> withdrawn = ends.get(0);
        assertEquals("Approval", withdrawn.get("process"));
        assertEquals("review", withdrawn.get("task"));
        assertEquals("ApprovalReviewEndOn1", withdrawn.get("className"));
        assertEquals("ApprovalReviewEndOn1", withdrawn.get("messageName"));
        assertEquals("PurchaseRequest", withdrawn.get("eventEntity"));
        assertEquals("-updated", withdrawn.get("topicSuffix"));
        assertEquals("", withdrawn.get("viaFkProperty"), "the trigger record carries its own process stamp");
        // The status NAME resolves to its seed id, as a trigger's `when` does - left as a name, the
        // generated guard compared the integer FK with a string and never ended anything.
        assertEquals("java.util.Objects.equals(entity.Status, 2)", GlueRendering.eventGuard(withdrawn));

        Map<String, Object> note = ends.get(1);
        assertEquals("ApprovalReviewEndOn2", note.get("messageName"));
        assertEquals("RequestNote", note.get("eventEntity"));
        assertEquals("", note.get("topicSuffix"));
        assertEquals("Request", note.get("viaFkProperty"));
        assertEquals("PurchaseRequest", note.get("parentEntity"));
        assertEquals("true", GlueRendering.eventGuard(note));
    }

    @Test
    void anIntentWithoutEndOnGeneratesNoTaskEndListener() {
        String yaml = yaml().replaceAll("(?m)^ *endOn:\\n( *- \\{ on.*\\n)+", "");
        assertTrue(GlueIntentGenerator.buildTaskEndsForTest(IntentParser.parse(yaml))
                                      .isEmpty());
    }

    @Test
    void eachEntryIsAnInterruptingMessageBoundaryEventRoutedToItsNext() {
        String bpmn = bpmn(yaml(), "Approval");

        assertTrue(bpmn.contains("<message id=\"ApprovalReviewEndOn1\" name=\"ApprovalReviewEndOn1\"></message>"), bpmn);
        assertTrue(bpmn.contains("<message id=\"ApprovalReviewEndOn2\" name=\"ApprovalReviewEndOn2\"></message>"), bpmn);
        assertTrue(bpmn.contains("<boundaryEvent id=\"reviewEndOn1\" attachedToRef=\"review\" cancelActivity=\"true\">\n"
                + "      <messageEventDefinition messageRef=\"ApprovalReviewEndOn1\"></messageEventDefinition>"), bpmn);
        assertTrue(bpmn.contains("<boundaryEvent id=\"reviewEndOn2\" attachedToRef=\"review\" cancelActivity=\"true\">"), bpmn);
        assertTrue(bpmn.contains("sourceRef=\"reviewEndOn1\" targetRef=\"closeRequest\""), bpmn);
        assertTrue(bpmn.contains("sourceRef=\"reviewEndOn2\" targetRef=\"end\""), bpmn);
        assertTrue(bpmn.contains("bpmnElement=\"reviewEndOn1\""), "the boundary event is drawn on its task: " + bpmn);
    }

    @Test
    void endOnIsRefusedOffAUserTask() {
        assertRefused(yaml().replace("kind: serviceTask, args: { delegate: com.example.CloseRequest, next: end }",
                "kind: serviceTask, args: { delegate: com.example.CloseRequest, endOn: [ { onCreate: RequestNote, via: request, next: end } ],"
                        + " next: end }"),
                "step [closeRequest] endOn is declared on a serviceTask");
    }

    @Test
    void anUpdateEntryWithoutWhenIsRefused() {
        assertRefused(yaml().replace("{ onUpdate: PurchaseRequest, when: \"Status == WITHDRAWN\", next: closeRequest }",
                "{ onUpdate: PurchaseRequest, next: closeRequest }"), "endOn #1 on onUpdate must declare `when`");
    }

    @Test
    void anEntryWithoutNextOrWithAnUnknownOneIsRefused() {
        assertRefused(yaml().replace(", next: closeRequest }", " }"), "endOn #1 must declare `next`");
        assertRefused(yaml().replace("next: closeRequest }", "next: closeRequst }"),
                "endOn #1 `next` references unknown step [closeRequst]");
    }

    @Test
    void anEntryMustNameExactlyOneEventOnADeclaredEntity() {
        assertRefused(yaml().replace("{ onCreate: RequestNote, via: request, next: end }", "{ via: request, next: end }"),
                "endOn #2 must declare exactly one of onCreate/onUpdate/onTransition");
        assertRefused(yaml().replace("{ onCreate: RequestNote, via: request, next: end }", "{ onCreate: Memo, next: end }"),
                "endOn #2 references unknown entity [Memo]");
        assertRefused(
                yaml().replace("{ onCreate: RequestNote, via: request, next: end }", "{ onDelete: RequestNote, via: request, next: end }"),
                "endOn #2 cannot bind onDelete");
    }

    @Test
    void theViaRuleIsTheWaitsOne() {
        assertRefused(yaml().replace("{ onCreate: RequestNote, via: request, next: end }", "{ onCreate: RequestNote, next: end }"),
                "endOn #2 must declare via");
        assertRefused(yaml().replace("when: \"Status == WITHDRAWN\", next: closeRequest",
                "via: request, when: \"Status == WITHDRAWN\", next: closeRequest"), "endOn #1 must not declare via");
        assertRefused(yaml().replace("via: request, next: end", "via: text, next: end"),
                "endOn #2 via [text] is not a manyToOne/oneToOne relation of [RequestNote]");
    }

    @Test
    void aGuardOnSomethingTheRecordDoesNotCarryIsRefused() {
        assertRefused(yaml().replace("when: \"Status == WITHDRAWN\"", "when: \"Stage == 2\""), "guards [Stage]");
    }

    @Test
    void anUnknownKeyIsRefused() {
        assertRefused(yaml().replace("via: request, next: end", "via: request, then: end"), "endOn #2 declares unknown key [then]");
    }

    @Test
    void theProcessNeedsATriggerEntity() {
        assertRefused(yaml().replace("    trigger: { onCreate: PurchaseRequest }\n", ""), "endOn needs a process trigger entity");
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(refused.getMessage()
                          .contains(expected),
                () -> "expected [" + expected + "] in: " + refused.getMessage());
    }

    /**
     * The generated BPMN of one process.
     *
     * @param yaml the intent
     * @param process the process name
     * @return the BPMN XML
     */
    static String bpmn(String yaml, String process) {
        IntentModel model = IntentParser.parse(yaml);
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        when(missing.exists()).thenReturn(false);
        IntentGenerationContext context = new IntentGenerationContext(model, "/proj", "proj", "workspace", "app", repository);
        context.setSettings(IntentSettings.scaffold(model));

        new BpmnIntentGenerator().generate(context);

        ArgumentCaptor<String> paths = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> contents = ArgumentCaptor.forClass(byte[].class);
        verify(repository, atLeastOnce()).createResource(paths.capture(), contents.capture());
        for (int i = 0; i < paths.getAllValues()
                                 .size(); i++) {
            if (paths.getAllValues()
                     .get(i)
                     .endsWith("/" + process + ".bpmn")) {
                return new String(contents.getAllValues()
                                          .get(i),
                        StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("no " + process + ".bpmn was generated");
    }
}
