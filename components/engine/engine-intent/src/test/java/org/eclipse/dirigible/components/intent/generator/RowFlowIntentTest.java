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
 * A chain of steps run once per row of a related entity - dirigible #9891: {@code kind: forEach}.
 */
class RowFlowIntentTest {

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
                          - { name: priority, type: integer }
                          - { name: state, type: string, length: 20 }
                      - name: OrderLine
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: product, type: string, length: 100 }
                          - { name: quantity, type: integer }
                          - { name: outcome, type: string, length: 20 }
                        relations:
                          - { name: Order, kind: manyToOne, to: Order, composition: true, required: true }
                          - { name: Keeper, kind: manyToOne, to: Employee }
                    forms:
                      - { name: ResolveLine, forEntity: OrderLine, fields: [product, quantity], editable: [quantity], actions: [retry, skip] }
                      - { name: SeeOrder, forEntity: Order, fields: [customer], actions: [ok] }
                    processes:
                      - name: Reservation
                        trigger: { onCreate: Order }
                        steps:
                          - { name: lines, kind: forEach, args: { rows: OrderLine, step: reserve, next: decide } }
                          - { name: reserve, kind: serviceTask, args: { delegate: custom.ReserveLine, retry: { count: 1, every: PT1S }, onError: ask, next: big } }
                          - { name: ask, kind: userTask, args: { assignee: { path: Keeper, fallback: keeper }, form: ResolveLine, next: asked } }
                          - { name: asked, kind: decision, args: { if: "action == 'retry'", then: reserve, else: skipped } }
                          - { name: skipped, kind: serviceTask, args: { setField: outcome, value: skipped, next: join } }
                          - { name: big, kind: decision, args: { if: "quantity > 10 && record.priority > 1", then: urgent, else: reserved } }
                          - { name: urgent, kind: serviceTask, args: { setField: outcome, value: urgent, next: join } }
                          - { name: reserved, kind: serviceTask, args: { setField: outcome, value: reserved, next: join } }
                          - { name: decide, kind: decision, args: { if: "linesResult == 'complete'", then: done, else: nothing } }
                          - { name: done, kind: serviceTask, args: { setField: state, value: reserved, next: end } }
                          - { name: nothing, kind: serviceTask, args: { setField: state, value: empty, next: end } }
                    """;

    private static final String LINES = "process [Reservation] step [lines] ";
    private static final String RESERVED =
            "- { name: reserved, kind: serviceTask, args: { setField: outcome, value: reserved, next: join } }";
    private static final String PER_ROW = "process [Reservation] step [reserved], which step [lines] runs per row, ";

    @Test
    void theChainIsAMultiInstanceSubProcessOverTheRows() {
        String bpmn = generated(YAML, "/Reservation.bpmn");
        String chain = subProcess(bpmn);

        assertTrue(chain.contains("isSequential=\"false\" flowable:collection=\"${linesRows}\" flowable:elementVariable=\"linesRow\""),
                chain);
        for (String step : List.of("reserve", "ask", "asked", "skipped", "big", "urgent", "reserved")) {
            assertTrue(chain.contains(" id=\"" + step + "\""), step + " runs per row: " + chain);
        }
        for (String step : List.of("decide", "done", "nothing")) {
            assertFalse(chain.contains(" id=\"" + step + "\""), step + " runs once: " + chain);
        }
        assertTrue(chain.contains("gen.events.sales.ReservationLinesRowOpen"), chain);
        assertTrue(chain.contains("${RowFlows.completed(execution, 'lines')}"), chain);
        assertTrue(bpmn.indexOf("gen.events.sales.ReservationLinesRows") >= 0, bpmn);
        assertFalse(chain.contains("gen.events.sales.ReservationLinesRows<"), "the rows are read before the step, once");
    }

    @Test
    void aDeletedRowsStepsAreSkipped() {
        String chain = subProcess(generated(YAML, "/Reservation.bpmn"));

        assertTrue(chain.contains("${Id == null}"), chain);
    }

    @Test
    void everyDeclaredAutomaticStepOfARowIsAnExclusiveJob() {
        String chain = subProcess(generated(YAML, "/Reservation.bpmn"));

        assertFalse(chain.contains("flowable:exclusive=\"false\""), chain);
        for (String step : List.of("reserve", "skipped", "urgent", "reserved", "linesDone")) {
            int start = chain.indexOf("<serviceTask id=\"" + step + "\"");
            assertTrue(start >= 0, step + ": " + chain);
            assertTrue(chain.substring(start, chain.indexOf('>', start))
                            .contains("flowable:async=\"true\""),
                    step + ": " + chain);
        }
    }

    @Test
    void theDescriptorIsWellFormedWithUniqueIds() throws Exception {
        String bpmn = generated(YAML, "/Reservation.bpmn");
        javax.xml.parsers.DocumentBuilderFactory.newInstance()
                                                .newDocumentBuilder()
                                                .parse(new java.io.ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)));

        java.util.regex.Matcher ids = java.util.regex.Pattern.compile(" id=\"([^\"]+)\"")
                                                             .matcher(bpmn);
        java.util.Set<String> seen = new java.util.HashSet<>();
        while (ids.find()) {
            assertTrue(seen.add(ids.group(1)), "[" + ids.group(1) + "] is declared twice: " + bpmn);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGlueDescribesTheRowsTheirRecordAndWhatEachKeeps() {
        Map<String, Object> glue = GsonHelper.fromJson(generated(YAML, ".glue"), Map.class);

        Map<String, Object> flow = ((List<Map<String, Object>>) glue.get("rowFlows")).get(0);
        assertEquals("lines", flow.get("variablePrefix"));
        assertEquals("ReservationLinesRows", flow.get("handler"));
        assertEquals("ReservationLinesRowOpen", flow.get("openHandler"));
        assertEquals("ReservationLinesRowDeleted", flow.get("deletedHandler"));
        assertEquals("Order", flow.get("ownerEntity"));
        assertEquals("OrderLine", flow.get("rowEntity"));
        assertEquals("Order", flow.get("rowFkProperty"));
        List<String> written = (List<String>) flow.get("written");
        assertTrue(written.containsAll(List.of("Quantity", "Order_priority", "__assignee_ask")), written.toString());
        assertFalse(((List<?>) flow.get("relationLinks")).isEmpty());
        // The steps of a row write, and name the person of, the row.
        List<Map<String, Object>> setters = (List<Map<String, Object>>) glue.get("setters");
        assertEquals("OrderLine", named(setters, "ReservationReserved").get("entity"));
        assertEquals("Order", named(setters, "ReservationDone").get("entity"));
        assertEquals("OrderLine", ((List<Map<String, Object>>) glue.get("assignees")).get(0)
                                                                                     .get("ownerEntity"));
    }

    @Test
    void anIntentWithoutItGetsNoneOfIt() {
        String plain = YAML.replace("- { name: lines, kind: forEach, args: { rows: OrderLine, step: reserve, next: decide } }\n", "")
                           .replaceAll("(?m)^ *- \\{ name: (reserve|ask|asked|skipped|big|urgent|reserved|decide), .*\n", "");
        assertFalse(plain.contains("kind: forEach"));

        assertFalse(generated(plain, ".glue").contains("rowFlows"));
        String bpmn = generated(plain, "/Reservation.bpmn");
        assertFalse(bpmn.contains("subProcess"), bpmn);
        assertFalse(bpmn.contains("RowFlows"), bpmn);
    }

    @Test
    void theRowsBelongToTheDocument() {
        assertIssue(YAML.replace("rows: OrderLine", "rows: Employee"), LINES + "rows [Employee] has no to-one relation to [Order]");
        assertIssue(YAML.replace("rows: OrderLine", "rows: Lines"), LINES + "rows references unknown entity [Lines]");
        assertIssue(YAML.replace("rows: OrderLine, ", ""), LINES + "is of kind forEach and needs `rows`");
        assertIssue(YAML.replace("rows: OrderLine", "rows: OrderLine, forEach: OrderLine"), LINES + "declares arg [forEach]");
        String two =
                YAML.replace("      - { name: Keeper,", "      - { name: Replaces, kind: manyToOne, to: Order }\n      - { name: Keeper,");
        assertIssue(two, LINES + "rows [OrderLine] has several to-one relations to [Order]");
        IntentParser.parse(two.replace("rows: OrderLine", "rows: OrderLine, via: Order"));
        assertIssue(two.replace("rows: OrderLine", "rows: OrderLine, via: Keeper"), LINES + "via [Keeper] is not a to-one relation");
    }

    @Test
    void theStepNamesWhereItBeginsAndGoesOn() {
        assertIssue(YAML.replace("step: reserve, ", ""), LINES + "is of kind forEach and needs `step`");
        assertIssue(YAML.replace("step: reserve, ", "step: reserv, "), LINES + "step [reserv] is not a declared step");
        assertIssue(YAML.replace("step: reserve, next: decide", "step: reserve"), LINES + "needs a `next` step");
        assertIssue(YAML.replace("step: reserve, next: decide", "step: reserve, next: decid"),
                LINES + "next [decid] is not a declared step");
    }

    @Test
    void aRowCannotEndTheProcess() {
        assertIssue(YAML.replace("value: reserved, next: join", "value: reserved, next: end"), PER_ROW + "routes to `end`");
    }

    @Test
    void theStepKindsARowCannotRunAreRefusedByName() {
        assertIssue(YAML.replace(RESERVED, "- { name: reserved, kind: forEach, args: { rows: OrderLine, step: skipped, next: join } }"),
                PER_ROW + "is itself of kind forEach");
        assertIssue(YAML.replace(RESERVED, "- { name: reserved, kind: script, args: { script: a/b.mjs, next: join } }"),
                PER_ROW + "is a script");
        assertIssue(YAML.replace(RESERVED, "- { name: reserved, kind: serviceTask, args: { call: a/b.mjs, next: join } }"),
                PER_ROW + "calls the script [a/b.mjs]");
        assertIssue(YAML.replace(RESERVED, "- { name: reserved, kind: wait, args: { onUpdate: OrderLine, next: join } }"),
                PER_ROW + "waits for an event");
        assertIssue(YAML.replace("form: ResolveLine, next: asked", "form: ResolveLine, forEach: OrderLine, next: asked"),
                "step [ask], which step [lines] runs per row, declares forEach");
        assertIssue(YAML.replace("form: ResolveLine, next: asked", "form: SeeOrder, next: asked"),
                "opens form [SeeOrder] for [Order] - its task is about one [OrderLine]");
        assertIssue(YAML.replace(RESERVED,
                "- { name: reserved, kind: serviceTask, args: { notify: { channel: email, forEach: OrderLine, to: Keeper.email, subject: S, body: B }, next: join } }"),
                PER_ROW + "fans its notify out");
    }

    @Test
    void theOtherStepKindsRun() {
        IntentParser.parse(YAML.replace(RESERVED, "- { name: reserved, kind: wait, args: { after: PT1H, next: join } }"));
        IntentParser.parse(YAML.replace(RESERVED,
                "- { name: reserved, kind: serviceTask, args: { notify: { channel: email, to: Keeper.email, subject: \"{product}\", body: \"{record.customer}\" }, next: join } }"));
        IntentParser.parse(YAML.replace(RESERVED,
                "- { name: reserved, kind: parallel, args: { branches: [one, two], next: join } }\n"
                        + "      - { name: one, kind: serviceTask, args: { delegate: custom.One, next: join } }\n"
                        + "      - { name: two, kind: serviceTask, args: { delegate: custom.Two, next: join } }"));
    }

    @Test
    void aConditionReadsTheRowOrTheRecord() {
        assertIssue(YAML.replace("quantity > 10", "customer == 'A'"),
                "step [big] if names [customer], which is not a member of the row's entity [OrderLine]");
        assertIssue(YAML.replace("record.priority", "record.quantity"),
                "step [big] if reads [record.quantity] but [quantity] is not a field of [Order]");
        assertIssue(YAML.replace("setField: outcome, value: reserved", "setField: record.outcome, value: reserved"),
                "setField names [record.outcome] but [outcome] is not a member of the document [Order]");
    }

    /** A to-one of the document is no value a condition can compare, and the refusal says what is. */
    @Test
    void aConditionComparesFieldsOfTheDocumentOnly() {
        String withStatus = YAML.replace("      - { name: state, type: string, length: 20 }\n",
                "      - { name: state, type: string, length: 20 }\n    relations:\n"
                        + "      - { name: Owner, kind: manyToOne, to: Employee }\n");
        assertIssue(withStatus.replace("record.priority > 1", "record.Owner == 2"),
                "step [big] if compares [record.Owner], a relation of [Order] - only its fields can be compared here");
    }

    /** Where a value is written as it stands, naming the document would write the name. */
    @Test
    void aValueOfTheDocumentIsRefusedWhereItWouldBeWrittenAsText() {
        String at = "step [reserved], which step [lines] runs per row, ";
        assertIssue(
                YAML.replace(RESERVED,
                        "- { name: reserved, kind: serviceTask, args: { setField: outcome, value: record.state, next: join } }"),
                at + "value holds [record.state], which is not looked up there");
        assertIssue(
                YAML.replace(RESERVED,
                        "- { name: reserved, kind: serviceTask, args: { setField: outcome, value: \"{record.state}\", next: join } }"),
                at + "value holds [{record.state}], which is not looked up there");
        assertIssue(YAML.replace(RESERVED, "- { name: reserved, kind: serviceTask, args: { set: { outcome: record.state }, next: join } }"),
                at + "set.outcome holds [record.state]");
        assertIssue(
                YAML.replace(RESERVED,
                        "- { name: reserved, kind: serviceTask, args: { delegate: custom.One, fields: { a: record.state }, next: join } }"),
                at + "fields.a holds [record.state]");
        assertIssue(YAML.replace("{ path: Keeper, fallback: keeper }", "{ path: Keeper, fallback: record.state }"),
                "step [ask], which step [lines] runs per row, assignee.fallback holds [record.state]");
        assertIssue(YAML.replace("{ path: Keeper, fallback: keeper }", "record.state"),
                "step [ask], which step [lines] runs per row, assignee holds [record.state]");
        IntentParser.parse(
                YAML.replace(RESERVED, "- { name: reserved, kind: serviceTask, args: { set: { record.state: seen }, next: join } }"));
    }

    @Test
    void aStepOfAChainSaysWhereItGoesOn() {
        assertIssue(YAML.replace("onError: ask, next: big", "onError: ask"),
                "step [reserve], which step [lines] runs per row, needs a `next`");
        assertIssue(YAML.replace("then: reserve, else: skipped", "then: reserve"),
                "step [asked], which step [lines] runs per row, needs an `else`");
    }

    /** Passed over, they would leave the chain without rows, or on the document. */
    @Test
    void theStepsPreparingTheRowsAreMarkedAsRequired() {
        String bpmn = generated(YAML, "/Reservation.bpmn");

        for (String step : List.of("reservationLinesRows", "linesOpen")) {
            int start = bpmn.indexOf("<serviceTask id=\"" + step + "\"");
            assertTrue(start >= 0, step + ": " + bpmn);
            assertTrue(bpmn.substring(start, bpmn.indexOf("</serviceTask>", start))
                           .contains("<flowable:property name=\"stepRequired\" value=\"true\">"),
                    step + ": " + bpmn);
        }
        assertEquals(3, bpmn.split("stepRequired", -1).length, bpmn);
    }

    /**
     * Beside the row's own way a chain ends in a job too, or two rows would each wait for the other.
     */
    @Test
    void theChainOfATimeoutEndsInAJob() {
        assertTrue(subProcess(generated(YAML, "/Reservation.bpmn")).contains("<endEvent id=\"linesEnd\"></endEvent>"));
        String reminded =
                YAML.replace("form: ResolveLine, next: asked", "form: ResolveLine, timeout: { after: PT1H, then: nag }, next: asked")
                    .replace(RESERVED, RESERVED + "\n      - { name: nag, kind: serviceTask, args: { delegate: custom.Nag, next: join } }");

        String chain = subProcess(generated(reminded, "/Reservation.bpmn"));

        assertTrue(chain.contains("sourceRef=\"nag\" targetRef=\"linesEnd\""), chain);
        assertTrue(chain.contains("<endEvent id=\"linesEnd\" flowable:async=\"true\"></endEvent>"), chain);
    }

    @Test
    void aChainIsEnteredThroughItsStepOnly() {
        assertIssue(YAML.replace("value: empty, next: end", "value: empty, next: reserved"),
                "step [nothing] routes to [reserved], which step [lines] runs per row");
        assertIssue(
                YAML.replace("- { name: done, kind: serviceTask, args: { setField: state, value: reserved, next: end } }",
                        "- { name: done, kind: forEach, args: { rows: OrderLine, step: reserved, next: end } }"),
                "is reachable from both forEach steps [lines] and [done]");
    }

    @Test
    void theResultIsOneOfTwo() {
        assertIssue(YAML.replace("linesResult == 'complete'", "linesResult == 'failed'"),
                "decision [decide] compares [linesResult] with [failed]");
    }

    private static Map<String, Object> named(List<Map<String, Object>> entries, String className) {
        return entries.stream()
                      .filter(entry -> className.equals(entry.get("className")))
                      .findFirst()
                      .orElseThrow(() -> new AssertionError("no [" + className + "] in " + entries));
    }

    private static String subProcess(String bpmn) {
        assertTrue(bpmn.contains("<subProcess "), bpmn);
        return bpmn.substring(bpmn.indexOf("<subProcess "), bpmn.indexOf("</subProcess>"));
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
