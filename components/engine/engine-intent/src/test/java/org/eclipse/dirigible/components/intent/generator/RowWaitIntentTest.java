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
 * A wait that waits once per row of a related entity - dirigible #9891: {@code forEach} on a
 * {@code kind: wait} step.
 */
class RowWaitIntentTest {

    private static final String QUOTES =
            "forEach: InvitedSupplier, onCreate: Quote, via: Request, match: { Supplier: Supplier }, completeWhen: { count: 3 }";
    private static final String REMIND = "timeout: { after: P3D, then: remind }";
    private static final String CLOSE = "expire: { until: answerBy, then: close }";

    private static final String YAML = """
            name: buying
            entities:
              - name: Supplier
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: Request
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string, length: 100 }
                  - { name: answerBy, type: timestamp }
                  - { name: state, type: string, length: 20 }
              - name: InvitedSupplier
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: reminded, type: string, length: 20 }
                  - { name: code, type: string, length: 20 }
                  - { name: lot, type: integer }
                relations:
                  - { name: Request, kind: manyToOne, to: Request, composition: true, required: true }
                  - { name: Supplier, kind: manyToOne, to: Supplier }
              - name: Quote
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: price, type: decimal }
                  - { name: code, type: string, length: 20 }
                  - { name: lot, type: int }
                relations:
                  - { name: Request, kind: manyToOne, to: Request }
                  - { name: Supplier, kind: manyToOne, to: Supplier }
                  - { name: Invitation, kind: manyToOne, to: InvitedSupplier }
            processes:
              - name: Tender
                trigger: { onCreate: Request }
                steps:
                  - { name: quotes, kind: wait, args: { ${QUOTES}, ${REMIND}, ${CLOSE}, next: close } }
                  - { name: remind, kind: serviceTask, args: { setField: reminded, value: yes, next: join } }
                  - { name: close, kind: decision, args: { if: "quotesResult == 'complete'", then: done, else: short } }
                  - { name: done, kind: serviceTask, args: { setField: state, value: enough, next: end } }
                  - { name: short, kind: serviceTask, args: { setField: state, value: few, next: end } }
            """.replace("${QUOTES}", QUOTES)
               .replace("${REMIND}", REMIND)
               .replace("${CLOSE}", CLOSE);

    private static final String WAIT = "process [Tender] wait [quotes] ";
    private static final String STEP = "process [Tender] step [quotes] ";

    @Test
    void theWaitIsAMultiInstanceSubProcessWithTheRuleItsAnswersAreCountedBy() {
        String bpmn = generated(YAML, "/Tender.bpmn");
        String rows = subProcess(bpmn);

        assertTrue(rows.startsWith("<subProcess id=\"quotes\""), rows);
        assertTrue(rows.contains("<flowable:property name=\"taskRows\" value=\"quotes\">"), rows);
        assertTrue(rows.contains("<flowable:property name=\"taskCompleteWhen\" value=\"*:count:3\">"), rows);
        assertTrue(rows.contains("isSequential=\"false\" flowable:collection=\"${quotesRows}\" flowable:elementVariable=\"quotesRow\">"
                + "<completionCondition>${quotesDecided}</completionCondition>"), rows);
        assertTrue(rows.contains("<receiveTask id=\"quotesAnswer\" name=\"Quotes\"></receiveTask>"), rows);
        // What follows never runs with an answer, and only the answer that decided leaves the step.
        String end = rows.substring(rows.indexOf("<endEvent id=\"quotesEnd\""));
        assertTrue(end.startsWith("<endEvent id=\"quotesEnd\" flowable:async=\"true\">"), end);
        assertTrue(end.contains("event=\"start\" expression=\"${execution.setVariable('quotesDecided', __over_quotes)}\"")
                || end.contains("expression=\"${execution.setVariable(&apos;quotesDecided&apos;, __over_quotes)}\""), end);
        // The answers are counted, so there is no message of the wait's to subscribe to.
        assertFalse(bpmn.contains("<message id=\"TenderQuotes\""), bpmn);
        int read = bpmn.indexOf("gen.events.buying.TenderQuotesRows]");
        assertTrue(read >= 0 && read < bpmn.indexOf("<subProcess "), bpmn);
        // Passed over, the step would wait for nobody it knows: an operator can only retry it.
        assertTrue(bpmn.substring(read, bpmn.indexOf("</serviceTask>", read))
                       .contains("name=\"stepRequired\" value=\"true\""),
                bpmn);
    }

    @Test
    void theRulesAreThoseOfATaskPerRow() {
        for (Map.Entry<String, String> rule : Map.of("all", "*:percent:100", "any", "*:count:1", "{ percent: 60 }", "*:percent:60")
                                                 .entrySet()) {
            assertTrue(generated(YAML.replace("{ count: 3 }", rule.getKey()), "/Tender.bpmn").contains(
                    "name=\"taskCompleteWhen\" value=\"" + rule.getValue() + "\""), rule.getKey());
        }
    }

    @Test
    void theReminderIsTheRowsAndTheDeadlineTheSteps() {
        String bpmn = generated(YAML, "/Tender.bpmn");
        String rows = subProcess(bpmn);

        assertTrue(rows.contains("<boundaryEvent id=\"quotesTimeout\" attachedToRef=\"quotesAnswer\" cancelActivity=\"false\">"), rows);
        assertTrue(rows.contains("<timeDuration>P3D</timeDuration>"), rows);
        assertTrue(rows.contains("gen.events.buying.TenderQuotesRowOpen"), rows);
        assertTrue(rows.contains(" id=\"remind\""), rows);
        assertTrue(rows.contains("<endEvent id=\"quotesReminded\" flowable:async=\"true\">"), rows);
        assertFalse(rows.contains("RowFlows.completed"), "a reminder does not end the row: " + rows);

        String document = bpmn.substring(0, bpmn.indexOf("<subProcess ")) + bpmn.substring(bpmn.indexOf("</subProcess>"));
        assertFalse(document.contains("Task id=\"remind\""), document);
        assertTrue(document.contains("attachedToRef=\"quotes\" cancelActivity=\"true\""), document);
        assertTrue(document.contains("<timeDate>${"), document);
        int loader = document.indexOf("gen.events.buying.LoadTenderQuotesExpire]");
        assertTrue(loader >= 0 && loader < document.indexOf("gen.events.buying.TenderQuotesRows]"), "the rows are read last: " + document);
    }

    @Test
    void withoutAReminderARowOnlyWaits() {
        String plain = YAML.replace(REMIND + ", ", "")
                           .replaceAll("(?m)^ *- \\{ name: remind, .*\n", "");
        String rows = subProcess(generated(plain, "/Tender.bpmn"));

        assertTrue(rows.contains("quotesAnswer"), rows);
        assertFalse(rows.contains("boundaryEvent"), rows);
        assertFalse(rows.contains("serviceTask"), rows);
        assertFalse(generated(plain, ".glue").contains("rowWaitReminders"));
    }

    @Test
    void theDescriptorIsWellFormedWithUniqueIdsAndAShapeForEach() throws Exception {
        String bpmn = generated(YAML, "/Tender.bpmn");
        javax.xml.parsers.DocumentBuilderFactory.newInstance()
                                                .newDocumentBuilder()
                                                .parse(new java.io.ByteArrayInputStream(bpmn.getBytes(StandardCharsets.UTF_8)));

        java.util.regex.Matcher ids = java.util.regex.Pattern.compile(" id=\"([^\"]+)\"")
                                                             .matcher(bpmn);
        java.util.Set<String> seen = new java.util.HashSet<>();
        while (ids.find()) {
            assertTrue(seen.add(ids.group(1)), "[" + ids.group(1) + "] is declared twice: " + bpmn);
        }
        for (String node : List.of("quotes", "quotesStart", "quotesAnswer", "quotesTimeout", "remind", "quotesReminded", "quotesEnd")) {
            assertTrue(seen.contains("BPMNShape_" + node), node + " has a shape: " + bpmn);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void theGlueDescribesTheAnswersAndTheRows() {
        Map<String, Object> glue = GsonHelper.fromJson(generated(YAML, ".glue"), Map.class);

        assertTrue(((List<?>) glue.get("waits")).isEmpty(), "the answers have a listener of their own");
        Map<String, Object> wait = ((List<Map<String, Object>>) glue.get("rowWaits")).get(0);
        assertEquals("quotes", wait.get("variablePrefix"));
        assertEquals("TenderQuotes", wait.get("className"));
        assertEquals("TenderQuotesRows", wait.get("handler"));
        assertEquals("TenderQuotesRowDeleted", wait.get("deletedHandler"));
        assertEquals("Quote", wait.get("eventEntity"));
        assertEquals("Request", wait.get("viaFkProperty"));
        assertEquals("Request", wait.get("ownerEntity"));
        assertEquals("InvitedSupplier", wait.get("rowEntity"));
        assertEquals("Request", wait.get("rowFkProperty"));
        assertEquals(List.of(Map.of("eventProperty", "Supplier", "rowProperty", "Supplier")), wait.get("matches"));
        assertEquals("TenderQuotesRowOpen", ((List<Map<String, Object>>) glue.get("rowWaitReminders")).get(0)
                                                                                                      .get("openHandler"));
        List<Map<String, Object>> setters = (List<Map<String, Object>>) glue.get("setters");
        assertEquals("InvitedSupplier", named(setters, "TenderRemind").get("entity"));
        assertEquals("Request", named(setters, "TenderDone").get("entity"));
        assertEquals("Request", ((List<Map<String, Object>>) glue.get("timerLoaders")).get(0)
                                                                                      .get("ownerEntity"));
    }

    @Test
    void anOrdinaryWaitGetsNoneOfIt() {
        String plain = YAML.replace(QUOTES + ", " + REMIND + ", " + CLOSE, "onCreate: Quote, via: Request")
                           .replace("quotesResult == 'complete'", "state == 'x'")
                           .replaceAll("(?m)^ *- \\{ name: remind, .*\n", "");
        String bpmn = generated(plain, "/Tender.bpmn");

        assertFalse(bpmn.contains("subProcess"), bpmn);
        assertTrue(bpmn.contains("<message id=\"TenderQuotes\""), bpmn);
        assertFalse(generated(plain, ".glue").contains("rowWait"));
    }

    @Test
    void theRowsBelongToTheDocument() {
        assertIssue(YAML.replace("forEach: InvitedSupplier", "forEach: Supplier"),
                STEP + "forEach [Supplier] has no to-one relation to [Request]");
        assertIssue(YAML.replace("forEach: InvitedSupplier", "forEach: Invited"), STEP + "forEach references unknown entity [Invited]");
        assertIssue(YAML.replace("forEach: InvitedSupplier", "forEach: ''"), WAIT + "forEach must name an entity");
        assertIssue(
                YAML.replace("- { name: Request, kind: manyToOne, to: Request, composition: true, required: true }",
                        "- { name: Request, kind: manyToOne, to: Request, composition: true, required: true }\n"
                                + "      - { name: Replaces, kind: manyToOne, to: Request }"),
                STEP + "forEach [InvitedSupplier] has several to-one relations to [Request]");
    }

    @Test
    void theMatchComparesValuesOfOneKind() {
        assertIssue(YAML.replace("match: { Supplier: Supplier }, ", ""), WAIT + "declares forEach and needs `match`");
        assertIssue(YAML.replace("match: { Supplier: Supplier }", "match: Supplier"), WAIT + "declares forEach and needs `match`");
        assertIssue(match("{ Vendor: Supplier }"), WAIT + "match [Vendor: Supplier] - [Vendor] is not a to-one relation of [Quote]");
        assertIssue(match("{ Supplier: Vendor }"),
                WAIT + "match [Supplier: Vendor] - [Vendor] is not a to-one relation of [InvitedSupplier]");
        assertIssue(match("{ price: lot }"), WAIT + "match [price: lot] - [price] is not a to-one relation of [Quote]");
        assertIssue(match("{ Supplier: id }"),
                WAIT + "match [Supplier: id] compares the key of [Supplier] with the key of [InvitedSupplier]");
        assertIssue(match("{ Supplier: lot }"), WAIT + "match [Supplier: lot] compares the key of [Supplier] with an integer");
        assertIssue(match("{ code: code }").replace("- name: InvitedSupplier\n", "- name: InvitedSupplier\n    multilingual: true\n"),
                WAIT + "match [code: code] - [code] is not a to-one relation of [InvitedSupplier]");
        IntentParser.parse(match("{ Invitation: id }"));
        IntentParser.parse(match("{ Supplier: Supplier, code: code, lot: lot }"));
        // The row itself is what changes.
        IntentParser.parse(match("{ id: id }").replace("onCreate: Quote", "onUpdate: InvitedSupplier, when: \"code != null\""));
    }

    @Test
    void aMatchTellsOnePartyFromAnother() {
        assertIssue(match("{ Request: Request }"),
                WAIT + "match names only the [Request] the rows belong to - all of them would be one party");
        IntentParser.parse(match("{ Request: Request, Supplier: Supplier }"));
    }

    /** The server issues a uuid for every record, so an event never carries that of a row. */
    @Test
    void aUuidIsNotMatched() {
        String uuids = match("{ token: token }").replace("name: lot, type: integer }", "name: token, type: uuid }")
                                                .replace("name: lot, type: int }", "name: token, type: uuid }");
        assertIssue(uuids, WAIT + "match [token: token] compares a uuid - the server issues one of its own for every record");
        assertIssue(uuids.replace("token: token", "code: token"), WAIT + "match [code: token] compares a uuid");
    }

    /** What does not read would make every event an answer. */
    @Test
    void aConditionThatDoesNotReadIsRefused() {
        assertIssue(answeredWhen("\"price > 3\""), WAIT + "when [price > 3] must be `<Property> ==|!= <literal>`");
        assertIssue(answeredWhen("\"lot == 1 && lot == 2\""), WAIT + "when [lot == 1 && lot == 2] must be");
        assertIssue(answeredWhen("[\"lot == 1\", \"price > 3\"]"), WAIT + "when [price > 3] must be");
        assertIssue(answeredWhen("{ lot: 1 }"), WAIT + "when [{lot=1}] must be");
        assertIssue(answeredWhen("true"), WAIT + "when [true] must be");
        assertIssue(answeredWhen("\"\""), WAIT + "when [] must be");
        assertIssue(answeredWhen("[null]"), WAIT + "when [] must be");
        assertIssue(answeredWhen("[]"), WAIT + "when must not be empty");
        assertIssue(answeredWhen(""), WAIT + "when must not be empty");
        assertIssue(answeredWhen("\"prize == 1\""),
                WAIT + "when [prize == 1] guards [prize], which is not a field or to-one relation of [Quote]");
        assertIssue(answeredWhen("\"prize != null\""), WAIT + "when [prize != null] guards [prize]");
        assertIssue(answeredWhen("\"Supplier.name == 'x'\""), WAIT + "when [Supplier.name == 'x'] guards [Supplier.name]");
        assertIssue(answeredWhen("\"price == 3\""), WAIT + "when [price == 3] compares [price], which is a [decimal] field");
        assertIssue(answeredWhen("\"lot == many\""), WAIT + "when [lot == many] compares [lot], a [int");
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyComparisonOfTheConditionIsGeneratedInTheTypeItReads() {
        Map<String, Object> glue = GsonHelper.fromJson(
                generated(answeredWhen("[\"code == 7\", \"lot != 2\", \"Supplier == 3\", \"price != null\"]"), ".glue"), Map.class);

        List<Map<String, Object>> terms = (List<Map<String, Object>>) ((List<Map<String, Object>>) glue.get("rowWaits")).get(0)
                                                                                                                        .get("guardTerms");
        assertEquals(List.of("Code", "Lot", "Supplier", "Price"), terms.stream()
                                                                       .map(term -> term.get("property"))
                                                                       .toList());
        assertEquals("string", terms.get(0)
                                    .get("type"),
                "a text is compared with a text: " + terms);
        assertEquals(true, terms.get(2)
                                .get("numericKey"),
                terms.toString());
    }

    /** The steps of a reminder write the row, and that is an event of it like any other. */
    @Test
    void anEventOnTheRowsThemselvesSaysWhichWriteAnswers() {
        String onRow = match("{ id: id }").replace("onCreate: Quote", "onTransition: InvitedSupplier");
        assertIssue(onRow, WAIT + "waits for an event on its own rows [InvitedSupplier] without `when`");
        IntentParser.parse(onRow.replace("completeWhen:", "when: \"code != null\", completeWhen:"));
    }

    private static String answeredWhen(String when) {
        return YAML.replace("completeWhen:", "when: " + when + ", completeWhen:");
    }

    private static String match(String match) {
        return YAML.replace("match: { Supplier: Supplier }", "match: " + match);
    }

    @Test
    void theRuleCountsAnswers() {
        assertIssue(YAML.replace(", completeWhen: { count: 3 }", ""), WAIT + "declares forEach without completeWhen");
        assertIssue(YAML.replace("{ count: 3 }", "{ count: 0 }"), WAIT + "completeWhen count [0] must be a whole number, 1 or more");
        assertIssue(YAML.replace("{ count: 3 }", "{ percent: 101 }"), WAIT + "completeWhen percent [101] must be");
        assertIssue(YAML.replace("{ count: 3 }", "{ count: 3, percent: 50 }"), WAIT + "completeWhen must declare one of count and percent");
        assertIssue(YAML.replace("{ count: 3 }", "most"),
                WAIT + "completeWhen [most] must be all, any, { count: <n> } or { percent: <n> }");
        assertIssue(YAML.replace("{ count: 3 }", "{ action: ok, count: 3 }"), WAIT + "completeWhen names an action");
        assertIssue(YAML.replace("{ count: 3 }", "{ number: 3 }"), "completeWhen declares unknown key [number]");
    }

    @Test
    void whatOnlyATaskPerRowHasIsRefused() {
        for (String arg : List.of("failWhen: { count: 1 }", "sequential: true", "outcome: code", "stamp: { by: code }")) {
            String key = arg.substring(0, arg.indexOf(':'));
            assertIssue(YAML.replace("completeWhen:", arg + ", completeWhen:"), STEP + "declares arg [" + key + "] but is a wait");
        }
    }

    @Test
    void anOrdinaryWaitDeclaresNothingOfIt() {
        String plain = YAML.replace("forEach: InvitedSupplier, ", "");
        assertIssue(plain, WAIT + "declares match without forEach");
        assertIssue(plain, WAIT + "declares completeWhen without forEach");
        assertIssue(plain, STEP + "declares timeout but is not a userTask");
        assertIssue(plain, STEP + "declares expire but is not a userTask");
        assertIssue(YAML.replace("onCreate: Quote, via: Request", "after: P1D"), WAIT + "declares forEach with `after`");
    }

    @Test
    void theEventIsAnotherRecordThanTheDocument() {
        assertIssue(YAML.replace("onCreate: Quote, via: Request", "onUpdate: Request"),
                WAIT + "declares forEach but its event is on the document [Request] itself");
        assertIssue(YAML.replace("via: Request, ", ""), WAIT + "must declare via");
        assertIssue(YAML.replace("onCreate: Quote", "onDelete: Quote"), WAIT + "cannot bind onDelete");
    }

    @Test
    void theStepSaysWhereItGoesOn() {
        assertIssue(YAML.replace(CLOSE + ", next: close", CLOSE), STEP + "needs a `next` step");
        assertIssue(YAML.replace("then: remind", "then: join"), STEP + "timeout `then` [join] is not a declared step");
        assertIssue(YAML.replace("then: remind", "then: end"), STEP + "timeout `then` [end] is not a declared step");
        assertIssue(YAML.replace("P3D", "soon"), STEP + "timeout `after` [soon] is not an ISO-8601 duration");
        assertIssue(YAML.replace("timeout: { after: P3D, then: remind }", "timeout: { after: P3D }"), STEP + "timeout must declare `then`");
        assertIssue(YAML.replace("until: answerBy", "until: subject"), STEP + "expire `until` [subject] must be a date/timestamp field");
        assertIssue(YAML.replace("next: close }", "next: remind }"), STEP + "routes to [remind], which step [quotes] runs per row");
        assertIssue(YAML.replace("expire: { until: answerBy, then: close }", "expire: { until: answerBy, then: remind }"),
                STEP + "routes to [remind], which step [quotes] runs per row");
        assertIssue(YAML.replace("then: close", "then: quotes"), WAIT + "expire `then` leads back to the step itself");
        assertIssue(YAML.replace("name: quotes,", "name: end,"), "process [Tender] wait [end] uses the reserved name `end`");
    }

    @Test
    void theReminderIsHeldToTheRulesOfARow() {
        String remind = "process [Tender] step [remind]";
        assertIssue(YAML.replace("value: yes, next: join", "value: yes, next: end"),
                remind + ", which step [quotes] runs per row, routes to `end`");
        assertIssue(YAML.replace("value: yes, next: join", "value: yes"), remind + ", which step [quotes] runs per row, needs a `next`");
        assertIssue(YAML.replace("setField: reminded", "setField: subject"), "subject");
        assertIssue(
                YAML.replace("kind: serviceTask, args: { setField: reminded, value: yes, next: join }",
                        "kind: wait, args: { onCreate: Quote, via: Request, next: join }"),
                remind + ", which step [quotes] runs per row, waits for an event");
        assertIssue(
                YAML.replace("kind: serviceTask, args: { setField: reminded, value: yes, next: join }",
                        "kind: wait, args: { " + QUOTES + ", next: join }"),
                remind + ", which step [quotes] runs per row, waits for an event");
    }

    @Test
    void whatTheStepPublishesIsItsOwn() {
        assertIssue(YAML.replace("name: subject,", "name: quotesDecided,"),
                STEP + "declares forEach, which publishes the process variable");
        assertIssue(YAML.replace("quotesResult == 'complete'", "quotesResult == 'failed'"), "it is one of complete, exhausted");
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
