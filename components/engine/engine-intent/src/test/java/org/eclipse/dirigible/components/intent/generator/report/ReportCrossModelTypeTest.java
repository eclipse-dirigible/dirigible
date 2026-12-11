/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.report;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.IntentGenerationContext;
import org.eclipse.dirigible.components.intent.generator.TestContexts;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;

/**
 * A report column reached through a CROSS-MODEL relation takes its type from the owner's
 * {@code .model} (dirigible #9076). It used to default to text, so a {@code period:} over another
 * model's date declared two text parameters, compared them with a date column and left the relative
 * moment of its default unresolved - the report answered 500 on every read.
 */
class ReportCrossModelTypeTest {

    private static final String YAML = """
            name: sales-invoices
            uses:
              - { model: customer-payments }
            entities:
              - name: Allocation
                fields:
                  - { name: id,     type: integer, primaryKey: true, generated: true }
                  - { name: amount, type: decimal }
                relations:
                  - { name: CustomerPayment, kind: manyToOne, to: CustomerPayment, model: customer-payments, required: true }
            reports:
            #REPORT#
            """;

    /** The owner model as the customer-payments project generated it. */
    private static final String OWNER_MODEL = """
            {
              "model": {
                "entities": [
                  {
                    "name": "CustomerPayment",
                    "perspectiveName": "CustomerPayment",
                    "dataName": "CUSTOMER_PAYMENTS_CUSTOMER_PAYMENT",
                    "properties": [
                      { "name": "Id", "dataName": "CUSTOMER_PAYMENT_ID", "dataType": "INTEGER", "dataPrimaryKey": "true" },
                      { "name": "Reference", "dataName": "CUSTOMER_PAYMENT_REFERENCE", "dataType": "VARCHAR" },
                      { "name": "Date", "dataName": "CUSTOMER_PAYMENT_DATE", "dataType": "DATE" },
                      { "name": "ReceivedAt", "dataName": "CUSTOMER_PAYMENT_RECEIVED_AT", "dataType": "TIMESTAMP" },
                      { "name": "Amount", "dataName": "CUSTOMER_PAYMENT_AMOUNT", "dataType": "DECIMAL" },
                      { "name": "Cleared", "dataName": "CUSTOMER_PAYMENT_CLEARED", "dataType": "BOOLEAN" },
                      { "name": "Shape", "dataName": "CUSTOMER_PAYMENT_SHAPE", "dataType": "GEOMETRY" }
                    ]
                  }
                ]
              }
            }
            """;

    private static final String PERIOD_REPORT = """
              - name: PaymentAllocations
                source: Allocation
                dimensions: [CustomerPayment.reference]
                measures: ["sum(amount)"]
                period: { target: CustomerPayment.date }
            """;

    private static Map<String, Object> document(String reportBlock) {
        return document(reportBlock, true);
    }

    private static Map<String, Object> document(String reportBlock, boolean ownerGenerated) {
        IntentModel model = IntentParser.parse(YAML.replace("#REPORT#", reportBlock));
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(missing.exists()).thenReturn(false);
        IResource owner = mock(IResource.class);
        when(owner.exists()).thenReturn(true);
        when(owner.getContent()).thenReturn(OWNER_MODEL.getBytes(StandardCharsets.UTF_8));
        when(repository.getResource(anyString())).thenReturn(missing);
        when(repository.getResource("/users/admin/workspace/customer-payments/customer-payments.model")).thenReturn(owner);
        IntentGenerationContext context = ownerGenerated ? TestContexts.context(model, repository, "/users/admin/workspace/sales", "app")
                : TestContexts.context(model);
        return ReportIntentGenerator.buildForTest(context, model.getReports()
                                                                .get(0));
    }

    private static String refusal(String reportBlock) {
        return String.join("\n", assertThrows(IntentValidationException.class, () -> document(reportBlock)).getIssues());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parameters(Map<String, Object> document) {
        return (List<Map<String, Object>>) document.get("parameters");
    }

    @SuppressWarnings("unchecked")
    private static String columnType(Map<String, Object> document, String alias) {
        return ((List<Map<String, Object>>) document.get("columns")).stream()
                                                                    .filter(column -> alias.equals(column.get("alias")))
                                                                    .map(column -> String.valueOf(column.get("type")))
                                                                    .findFirst()
                                                                    .orElseThrow(() -> new AssertionError(
                                                                            "no column [" + alias + "] in " + document.get("columns")));
    }

    @Test
    void aPeriodOverAnotherModelsDateBindsDates() {
        Map<String, Object> document = document(PERIOD_REPORT);
        assertEquals(List.of(Map.of("name", "fromDate", "type", "DATE", "initial", "CURRENT_DATE-P29D"),
                Map.of("name", "toDate", "type", "DATE", "initial", "CURRENT_DATE")), parameters(document));
        String query = String.valueOf(document.get("query"));
        assertTrue(query.contains("COALESCE(CustomerPayment.\"CUSTOMER_PAYMENT_DATE\", DATE '1900-01-01') >= :fromDate"), query);
        assertTrue(query.contains("COALESCE(CustomerPayment.\"CUSTOMER_PAYMENT_DATE\", DATE '9999-12-31') <= :toDate"), query);
        assertFalse(query.contains("''"), "a date column must not be compared with the empty text: " + query);
    }

    @Test
    void aPeriodOverAnotherModelsTimestampComparesItsDay() {
        Map<String, Object> document = document(PERIOD_REPORT.replace("CustomerPayment.date", "CustomerPayment.receivedAt")
                                                             .replace("period: {", "period: { default: custom, "));
        assertEquals(List.of(Map.of("name", "fromDate", "type", "DATE", "initial", "1900-01-01"),
                Map.of("name", "toDate", "type", "DATE", "initial", "9999-12-31")), parameters(document));
        assertTrue(String.valueOf(document.get("query"))
                         .contains("CAST(CustomerPayment.\"CUSTOMER_PAYMENT_RECEIVED_AT\" AS DATE)"),
                String.valueOf(document.get("query")));
    }

    @Test
    void aParameterOverAnotherModelsNumberBindsANumber() {
        Map<String, Object> document = document("""
                  - name: LargePayments
                    source: Allocation
                    dimensions: [CustomerPayment.reference, CustomerPayment.cleared]
                    measures: ["sum(amount)", "max(CustomerPayment.date)"]
                    parameters:
                      - { name: atLeast, target: CustomerPayment.amount, op: ge, initial: "100" }
                      - { name: reference, target: CustomerPayment.reference, op: like }
                """);
        assertEquals(List.of(Map.of("name", "atLeast", "type", "DECIMAL", "initial", "100"),
                Map.of("name", "reference", "type", "CHARACTER VARYING", "initial", "")), parameters(document));
        assertTrue(String.valueOf(document.get("query"))
                         .contains("COALESCE(CustomerPayment.\"CUSTOMER_PAYMENT_AMOUNT\", 0) >= :atLeast"),
                String.valueOf(document.get("query")));
        assertEquals("CHARACTER VARYING", columnType(document, "Customer Payment Reference"));
        assertEquals("BOOLEAN", columnType(document, "Customer Payment Cleared"));
    }

    @Test
    void aPeriodOverAColumnThatIsNoDateIsRefusedByName() {
        String refusal = refusal(PERIOD_REPORT.replace("CustomerPayment.date", "CustomerPayment.reference"));
        assertTrue(
                refusal.contains("report [PaymentAllocations] period target [CustomerPayment.reference] is a [CHARACTER VARYING] column"),
                refusal);
    }

    @Test
    void aPropertyTheOwnerDoesNotDeclareIsRefusedByName() {
        String refusal = refusal(PERIOD_REPORT.replace("CustomerPayment.date", "CustomerPayment.paidOn"));
        assertTrue(refusal.contains("[CustomerPayment.paidOn]") && refusal.contains("not a property of [CustomerPayment]")
                && refusal.contains("[customer-payments]"), refusal);
    }

    @Test
    void aParameterOverATypeNothingSaysIsRefusedWhileAShownColumnStaysText() {
        String refusal = refusal("""
                  - name: Shapes
                    source: Allocation
                    dimensions: [CustomerPayment.reference]
                    parameters:
                      - { name: shape, target: CustomerPayment.shape, op: eq, initial: "x" }
                """);
        assertTrue(refusal.contains("report [Shapes] parameter [shape] target [CustomerPayment.shape] crosses into another model"),
                refusal);

        assertEquals("CHARACTER VARYING", columnType(document("""
                  - name: Shapes
                    source: Allocation
                    dimensions: [CustomerPayment.shape]
                """), "Customer Payment Shape"));
    }

    @Test
    void theParsersParameterRulesHoldThroughTheHop() {
        String parameter = """
                  - name: Payments
                    source: Allocation
                    dimensions: [CustomerPayment.reference]
                    parameters:
                      - #PARAMETER#
                """;
        assertTrue(refusal(parameter.replace("#PARAMETER#", "{ name: day, target: CustomerPayment.date, op: like }")).contains(
                "compares with op: like"));
        assertTrue(refusal(parameter.replace("#PARAMETER#",
                "{ name: least, target: CustomerPayment.amount, op: ge, initial: CURRENT_DATE }")).contains("moment initial"));
        assertTrue(refusal(parameter.replace("#PARAMETER#", "{ name: least, target: CustomerPayment.amount, op: ge }")).contains(
                "needs an initial value"));
        assertTrue(refusal(parameter.replace("#PARAMETER#", "{ name: day, target: CustomerPayment.date, op: ge, initial: soon }")).contains(
                "neither a date"));
    }

    @Test
    void withoutTheOwnersModelAParameterTargetIsRefusedNotTypedAsText() {
        IntentValidationException refused = assertThrows(IntentValidationException.class, () -> document(PERIOD_REPORT, false));
        assertTrue(String.join("\n", refused.getIssues())
                         .contains("report [PaymentAllocations] period target [CustomerPayment.date] crosses into another model"),
                String.valueOf(refused.getIssues()));
    }
}
