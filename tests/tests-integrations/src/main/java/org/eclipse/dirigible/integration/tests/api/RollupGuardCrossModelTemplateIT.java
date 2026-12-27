/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.engine.template.velocity.VelocityGenerationEngine;
import org.junit.jupiter.api.Test;

/**
 * The capacity guard of a roll-up whose PARENT is owned by another model, rendered through the
 * platform's {@link VelocityGenerationEngine} (dirigible #7410).
 *
 * <p>
 * The guard lives in the CHILD's repository, and on this direction the child is local - so the
 * check is generated here whichever model owns the parent. What differs is how the parent is
 * addressed: by its fully-qualified generated type out of the owner's gen folder, never through an
 * import, which could collide with a local entity of the same name. A local parent must keep
 * rendering exactly as it did, import and all.
 *
 * <p>
 * Rendering needs nothing from a running instance, so this boots no application context - the shape
 * {@code PersonalSurfaceCreateValidationTemplateIT} established.
 */
class RollupGuardCrossModelTemplateIT {

    private static final String DAO_BASE = "/META-INF/dirigible/template-application-dao-java/data/";
    private static final String OWNER_TYPE = "gen.customer_payments.data.customerpayment.CustomerPayment";

    private final VelocityGenerationEngine velocityGenerationEngine = new VelocityGenerationEngine();

    @Test
    void aForeignParentIsAddressedByItsFullyQualifiedGeneratedType() throws Exception {
        String rendered = render(context(guard("customer_payments")));

        assertTrue(rendered.contains(OWNER_TYPE + "Entity guardParent = new " + OWNER_TYPE + "Repository().lockAndFind("),
                "the guard must load the parent out of the owner's gen folder: " + rendered);
        assertTrue(rendered.contains("guardParent.Amount != null"),
                "the guard must read the foreign parent's capacity column: " + rendered);
        assertTrue(rendered.contains(
                "RecordRefusals.capacityExceeded(null, new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\"CustomerPayment\", null),"),
                "the refusal must name the parent: " + rendered);
    }

    @Test
    void aForeignParentIsNeverImported() throws Exception {
        String rendered = render(context(guard("customer_payments")));

        assertFalse(rendered.contains("import gen.sales_invoices.data.customerpayment.CustomerPaymentEntity;"),
                "a foreign parent must not be imported from THIS project's gen folder - it does not live there: " + rendered);
        assertFalse(rendered.contains("import " + OWNER_TYPE + "Entity;"),
                "the foreign parent is addressed inline, so nothing this DAO imports can collide with it: " + rendered);
    }

    /** The guard runs on both write paths, or a create or an edit could overdraw unchecked. */
    @Test
    void theForeignParentGuardRunsOnCreateAndOnUpdate() throws Exception {
        String rendered = render(context(guard("customer_payments")));

        int first = rendered.indexOf(OWNER_TYPE + "Entity guardParent");
        int second = rendered.indexOf(OWNER_TYPE + "Entity guardParent", first + 1);
        assertTrue(first >= 0 && second > first, "the guard must be emitted for both the create and the update path: " + rendered);
    }

    /**
     * The parent a row LEAVES is held to its capacity too (#8965) - by the delete, and by an update
     * that moves the row - locked and loaded out of the owner's gen folder like the one a row enters,
     * and left alone while that parent is itself being deleted.
     */
    @Test
    void theForeignParentARowLeavesIsGuardedOnDeleteAndOnAMove() throws Exception {
        Map<String, Object> parameters = context(guard("customer_payments"));
        parameters.put("groupingKeys", List.of(Map.of("key", "CustomerPayment")));
        parameters.put("groupingSourcePk", "Id");
        String rendered = render(parameters);

        assertTrue(rendered.contains("!isBeingDeleted(" + OWNER_TYPE + "Entity.class.getName(), entity.CustomerPayment)"),
                "the re-check must stand aside while the foreign parent itself is deleted: " + rendered);
        assertTrue(rendered.contains("new " + OWNER_TYPE + "Repository().lockAndFind(entity.CustomerPayment);"),
                "the parent a row leaves must be locked as the one it enters is: " + rendered);
        assertTrue(rendered.contains("requireGuardsKeptWithout(entity.Id == null ? null : findBaseById(entity.Id), null);"),
                "delete(entity) must re-check the group the row leaves: " + rendered);
        assertTrue(rendered.contains("requireGuardsKeptWithout(findBaseById(id), null);"),
                "deleteById must re-check the group the row leaves: " + rendered);
        assertTrue(rendered.contains("requireGuardsKeptWithout(groupingPrevious, entity);"),
                "an update must re-check the group a move takes the row out of: " + rendered);
    }

    @Test
    void aLocalParentKeepsItsImportAndItsPlainName() throws Exception {
        String rendered = render(context(guard("")));

        assertTrue(rendered.contains("import gen.sales_invoices.data.customerpayment.CustomerPaymentEntity;"),
                "a local parent is still imported from this project's gen folder: " + rendered);
        assertTrue(rendered.contains("CustomerPaymentEntity guardParent = new CustomerPaymentRepository().lockAndFind("),
                "a local parent is still addressed by its plain name: " + rendered);
        assertFalse(rendered.contains(OWNER_TYPE), "a local parent must carry no owner-model package: " + rendered);
    }


    /**
     * The row filter (#7542) narrows the re-sum AND tests the row in hand: a row the filter excludes
     * changes no sum, so its write is not guarded at all - cancelling an allocation must not be refused
     * by the very ceiling the cancellation frees.
     */
    @Test
    void aFilteredGuardNarrowsTheResumAndSkipsARowTheFilterExcludes() throws Exception {
        Map<String, Object> guard = guard("");
        guard.put("filterChain", ".ne(\"Status\", 3)");
        guard.put("incomingMatch", "!(entity.Status != null && entity.Status.longValue() == 3L)");
        String rendered = render(context(guard));

        assertTrue(
                rendered.contains(
                        "totals(Criteria.create().eq(\"CustomerPayment\", entity.CustomerPayment).ne(\"Status\", 3).ne(\"Id\", entity.Id)"),
                "the re-sum must count only the rows the roll-up counts: " + rendered);
        assertTrue(
                rendered.contains("if (entity.CustomerPayment != null && !(entity.Status != null && entity.Status.longValue() == 3L)) {"),
                "a row outside the filter is not guarded at all: " + rendered);
    }

    /**
     * The gate (#7542) moves the check to the moment the row is persisted carrying that status, which
     * is what makes the guard usable on a row whose amount is a DOCUMENT TOTAL - recomputed from the
     * lines after the header is written, so an ungated guard would only ever see the header's 0.
     */
    @Test
    void aGatedGuardRunsOnlyAtItsStatusAndOnTheTargetedWritePathToo() throws Exception {
        Map<String, Object> guard = guard("");
        guard.put("guardStatusProperty", "Status");
        guard.put("guardStatusValue", "2");
        Map<String, Object> parameters = context(guard);
        parameters.put("hasGatedRollupGuards", "true");
        String rendered = render(parameters);

        assertTrue(rendered.contains("if (entity.Status != null && entity.Status.longValue() == 2L) {"),
                "the guard must be gated on the authored status: " + rendered);
        // save, update and the targeted updateProperties - the last is how a workflow setter moves a
        // document into the gate status, and #7014/#7063 keeps that write synchronous so the refusal
        // reaches whoever pressed the button.
        assertEquals(3,
                rendered.split(java.util.regex.Pattern.quote("if (entity.Status != null && entity.Status.longValue() == 2L) {"), -1).length
                        - 1,
                "the gated guard must run wherever the row is persisted carrying the gate: " + rendered);
    }

    /**
     * The summed field may itself be calculated (#7943): the guard must read it AFTER the calculated
     * fields are assigned, on create and on update, or it reads null, counts 0 and refuses nothing.
     */
    @Test
    void theGuardRunsAfterTheCalculatedFieldsOnCreateAndOnUpdate() throws Exception {
        Map<String, Object> parameters = context(guard(""));
        Map<String, Object> amount = amount();
        amount.put("isCalculatedProperty", Boolean.TRUE);
        amount.put("calculatedPropertyExpressionCreate", "Quantity * Price");
        amount.put("calculatedPropertyExpressionUpdate", "Quantity * Price");
        parameters.put("properties", List.of(primaryKey(), amount));
        parameters.put("haveCalculatedPropertyOnCreate", Boolean.TRUE);
        parameters.put("haveCalculatedPropertyOnUpdate", Boolean.TRUE);
        String rendered = render(parameters);

        String assign = "entity.Amount = Calc.eval(\"Quantity * Price\", entity, 0);";
        String guard = "CustomerPaymentEntity guardParent = new CustomerPaymentRepository().lockAndFind(";
        int createAssign = rendered.indexOf(assign);
        int createGuard = rendered.indexOf(guard);
        int updateAssign = rendered.indexOf(assign, createAssign + 1);
        int updateGuard = rendered.indexOf(guard, createGuard + 1);
        assertTrue(createAssign >= 0 && updateAssign > createAssign, "both write paths must assign the calculated amount: " + rendered);
        assertTrue(createGuard > createAssign && createGuard < updateAssign,
                "on create the guard must read the calculated amount, not the null before it: " + rendered);
        assertTrue(updateGuard > updateAssign, "on update the guard must read the recalculated amount: " + rendered);
    }

    /**
     * The aggregate guard ({@code checks: kind: guard}) reads its summed field the same way (#8743): it
     * must run after the calculated fields on create and on update, or a calculated amount is guarded
     * as null and counted 0.
     */
    @Test
    void theAggregateGuardRunsAfterTheCalculatedFieldsOnCreateAndOnUpdate() throws Exception {
        Map<String, Object> parameters = context(List.of());
        Map<String, Object> amount = amount();
        amount.put("isCalculatedProperty", Boolean.TRUE);
        amount.put("calculatedPropertyExpressionCreate", "Quantity * Price");
        amount.put("calculatedPropertyExpressionUpdate", "Quantity * Price");
        parameters.put("properties", List.of(primaryKey(), amount));
        parameters.put("haveCalculatedPropertyOnCreate", Boolean.TRUE);
        parameters.put("haveCalculatedPropertyOnUpdate", Boolean.TRUE);
        Map<String, Object> aggregateGuard = new LinkedHashMap<>();
        aggregateGuard.put("aggregate", "paymentTotal");
        aggregateGuard.put("keys", List.of(Map.of("key", "CustomerPayment")));
        aggregateGuard.put("pk", "Id");
        aggregateGuard.put("sumField", "Amount");
        aggregateGuard.put("minimum", "0");
        aggregateGuard.put("messageArgsJava", "\"key\", \"Below the minimum\"");
        parameters.put("guardChecks", List.of(aggregateGuard));
        String rendered = render(parameters);

        String assign = "entity.Amount = Calc.eval(\"Quantity * Price\", entity, 0);";
        String guard = "boolean guardKeyed = entity.CustomerPayment != null;";
        int createAssign = rendered.indexOf(assign);
        int createGuard = rendered.indexOf(guard);
        int updateAssign = rendered.indexOf(assign, createAssign + 1);
        int updateGuard = rendered.indexOf(guard, createGuard + 1);
        assertTrue(createAssign >= 0 && updateAssign > createAssign, "both write paths must assign the calculated amount: " + rendered);
        assertTrue(createGuard > createAssign && createGuard < updateAssign,
                "on create the aggregate guard must read the calculated amount, not the null before it: " + rendered);
        assertTrue(updateGuard > updateAssign, "on update the aggregate guard must read the recalculated amount: " + rendered);
    }

    /** The authored refusal, with the figures the guard has in hand spliced in where it placed them. */
    @Test
    void anAuthoredMessageReplacesTheGeneratedOne() throws Exception {
        Map<String, Object> guard = guard("");
        guard.put("messageArgsJava", "\"checks.Payment_rollupGuard\", \"Only {remaining} left.\"");
        String rendered = render(context(guard));

        assertTrue(rendered.contains("CheckMessages.fieldRefusal(\"Amount\", \"checks.Payment_rollupGuard\", \"Only {remaining} left.\","),
                "the authored message must be the refusal: " + rendered);
        assertFalse(rendered.contains("RecordRefusals.capacityExceeded("),
                "the generated wording must not be emitted beside the authored one: " + rendered);
    }

    private String render(Map<String, Object> parameters) throws Exception {
        String location = DAO_BASE + "Repository.java.template";
        String template;
        try (InputStream in = getClass().getResourceAsStream(location)) {
            assertNotNull(in, "template resource not found on classpath: " + location);
            template = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        byte[] out = velocityGenerationEngine.generate(parameters, location, template.getBytes(StandardCharsets.UTF_8));
        return new String(out, StandardCharsets.UTF_8);
    }

    /**
     * The guard the EDM generator stamps on the link entity. An empty gen folder is the local parent -
     * the value {@code EdmIntentGenerator} writes when {@code via} carries no {@code model:}.
     */
    private static Map<String, Object> guard(String parentGenFolder) {
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("parentEntity", "CustomerPayment");
        guard.put("parentPerspective", "customerpayment");
        guard.put("parentGenFolder", parentGenFolder);
        guard.put("fkProperty", "CustomerPayment");
        guard.put("capacityField", "Amount");
        guard.put("ofField", "Amount");
        guard.put("childIdField", "Id");
        return guard;
    }

    /**
     * Both parents of the junction are capacities (#7448): the allocation may exceed neither the
     * invoice's payable nor the payment's amount, and both checks must reach the repository. Before the
     * guard became a list the second declaration was dropped with nothing in the output saying so.
     */
    @Test
    void everyCapacityBearingRollupRendersItsOwnCheck() throws Exception {
        Map<String, Object> local = guard("");
        local.put("parentEntity", "SalesInvoice");
        local.put("parentPerspective", "salesinvoice");
        local.put("fkProperty", "SalesInvoice");
        local.put("capacityField", "Total");
        String rendered = render(context(List.of(local, guard("customer_payments"))));

        assertTrue(rendered.contains("SalesInvoiceEntity guardParent = new SalesInvoiceRepository().lockAndFind(entity.SalesInvoice)"),
                "the local parent's check must be rendered: " + rendered);
        assertTrue(rendered.contains(OWNER_TYPE + "Entity guardParent = new " + OWNER_TYPE + "Repository().lockAndFind("),
                "the foreign parent's check must be rendered alongside it: " + rendered);
        assertTrue(
                rendered.contains("new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\"SalesInvoice\", null)")
                        && rendered.contains("new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\"CustomerPayment\", null)"),
                "both refusals must name their own parent: " + rendered);
        assertTrue(rendered.contains("import gen.sales_invoices.data.salesinvoice.SalesInvoiceEntity;"),
                "the local parent of the second guard is still imported: " + rendered);
    }

    /** One import pair per distinct local parent - a duplicated import does not compile. */
    @Test
    void twoGuardsOverTheSameLocalParentImportItOnce() throws Exception {
        Map<String, Object> second = guard("");
        second.put("fkProperty", "CustomerPaymentAlternate");
        String rendered = render(context(List.of(guard(""), second)));

        assertEquals(1,
                rendered.split(java.util.regex.Pattern.quote("import gen.sales_invoices.data.customerpayment.CustomerPaymentEntity;"),
                        -1).length - 1,
                "the shared local parent must be imported exactly once: " + rendered);
    }

    /** The allocation link entity: local rows, a pot that may be owned by another module. */
    private static Map<String, Object> context(Map<String, Object> rollupGuard) {
        return context(List.of(rollupGuard));
    }

    private static Map<String, Object> context(List<Map<String, Object>> rollupGuards) {
        Map<String, Object> parameters = new HashMap<>();
        parameters.put("name", "SalesInvoiceCustomerPayment");
        parameters.put("projectName", "sales-invoices");
        parameters.put("perspectiveName", "SalesInvoice");
        parameters.put("javaGenFolderName", "sales_invoices");
        parameters.put("javaPerspectiveName", "salesinvoice");
        parameters.put("tablePrefix", "SALES_INVOICES_");
        parameters.put("dataName", "SALES_INVOICE_CUSTOMER_PAYMENT");
        parameters.put("pkPropertyName", "Id");
        parameters.put("properties", List.of(primaryKey(), amount()));
        parameters.put("sensitiveProperties", List.of());
        parameters.put("rollupGuards", rollupGuards);
        return parameters;
    }

    private static Map<String, Object> primaryKey() {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", "Id");
        property.put("dataName", "SALES_INVOICE_CUSTOMER_PAYMENT_ID");
        property.put("dataType", "INTEGER");
        property.put("dataTypeJavaClass", "Integer");
        property.put("dataPrimaryKey", Boolean.TRUE);
        property.put("dataNotNull", Boolean.TRUE);
        return property;
    }

    private static Map<String, Object> amount() {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", "Amount");
        property.put("dataName", "SALES_INVOICE_CUSTOMER_PAYMENT_AMOUNT");
        property.put("dataType", "DECIMAL");
        property.put("dataTypeJavaClass", "java.math.BigDecimal");
        property.put("dataPrimaryKey", Boolean.FALSE);
        property.put("dataNotNull", Boolean.FALSE);
        return property;
    }
}
