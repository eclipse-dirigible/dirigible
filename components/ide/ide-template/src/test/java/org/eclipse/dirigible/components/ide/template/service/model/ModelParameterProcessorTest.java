/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests the derivation pass that turns a model into generation parameters.
 */
class ModelParameterProcessorTest {

    /**
     * #7611: a check's message reaches the Java templates as the arguments of the per-language
     * resolution - the fully qualified catalog key and the default text - and the en-US catalog
     * collects every message under the same key, a model written before the key was recorded deriving
     * it the same way.
     */
    @Test
    @SuppressWarnings("unchecked")
    void checkMessagesBecomeCatalogKeysAndResolutionArguments() {
        Map<String, Object> translated = new LinkedHashMap<>();
        translated.put("kind", "compare");
        translated.put("message", "The \"discount\" is at most 50%");
        translated.put("messageKey", "Customer_discountCap");
        Map<String, Object> legacy = new LinkedHashMap<>();
        legacy.put("kind", "exactlyOne");
        legacy.put("message", "Exactly one");
        legacy.put("fields", List.of("A", "B"));
        Map<String, Object> customer = entity("Customer", "Customers", property("Id", "INTEGER"));
        customer.put("checks", List.of(translated, legacy));
        Map<String, Object> model = model(customer);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "billing.model");

        ModelParameterProcessor.process(model, parameters);

        assertEquals("bookstore:billing-model.checks.Customer_discountCap", translated.get("messageCatalogKey"));
        assertEquals("\"bookstore:billing-model.checks.Customer_discountCap\", \"The \\\"discount\\\" is at most 50%\"",
                translated.get("messageArgsJava"));
        assertEquals("bookstore:billing-model.checks.Customer_exactlyOne_1", legacy.get("messageCatalogKey"));
        assertEquals("\"bookstore:billing-model.checks.Customer_exactlyOne_1\", \"Exactly one\"", legacy.get("messageArgsJava"));

        Map<String, Object> catalog = ModelTranslations.checkMessages(model);
        assertEquals("The \"discount\" is at most 50%", catalog.get("Customer_discountCap"));
        assertEquals("Exactly one", catalog.get("Customer_exactlyOne_1"));
    }

    /**
     * #9634: a relation read through another that follows a path itself is read after it, however the
     * two are declared, and relations following each other in a circle are still each read once.
     */
    @Test
    void theRecordsOfFollowedPathsAreLoadedInTheOrderTheyReadEachOther() {
        assertEquals(List.of("Account", "Class", "Country"),
                followsOrder(followsPath("Team", "Class"), followsPath("Class", "Account"), followsPath("Region", "Country")));
        assertEquals(List.of("A", "B"), followsOrder(followsPath("A", "B"), followsPath("B", "A")));
    }

    /** #9709: a date that follows another following date is computed after it, however declared. */
    @Test
    void theFollowingDatesAreComputedInTheOrderTheyFollowEachOther() {
        Map<String, Object> invoice = entity("Invoice", "Invoices", followsDate("Dunning", "Due", null),
                followsDate("Due", "Date", "Customer"), followsDate("Reminder", "Date", null));

        ModelParameterProcessor.process(model(invoice), parameters());

        assertEquals(List.of("Due", "Dunning", "Reminder"), invoice.get("followsDates"));
    }

    /** #9708, #9709: the forms are told which values follow which properties. */
    @Test
    void theValuesThatFollowOtherPropertiesAreListedForTheForms() {
        Map<String, Object> account = property("Account", "INTEGER");
        account.put("followsKind", "lookup");
        account.put("followsInput", "Code");
        Map<String, Object> derived = followsPath("Class", "Account");
        derived.put("followsDerived", "true");
        Map<String, Object> receipt = entity("Receipt", "Receipts", property("Code", "VARCHAR"), account, derived,
                followsDate("Due", "Date", "Customer"), followsDate("Dunning", "Due", null));
        Map<String, Object> plain = entity("Bill", "Bills", property("Date", "DATE"));

        ModelParameterProcessor.process(model(receipt, plain), parameters());

        assertEquals(
                "[{ name: 'Account', by: ['Code'] }, { name: 'Class', by: ['Account'], derived: true }, "
                        + "{ name: 'Due', by: ['Date', 'Customer'], date: true }, { name: 'Dunning', by: ['Due', 'Days'], date: true }]",
                receipt.get("followedPropertiesJs"));
        assertNull(plain.get("followedPropertiesJs"));
    }

    /** A date that adds its days, held by the record itself or by the given relation's target. */
    private static Map<String, Object> followsDate(String name, String date, String daysRelation) {
        Map<String, Object> property = property(name, "DATE");
        property.put("followsKind", "addDays");
        property.put("followsDate", date);
        property.put("followsDaysProperty", "Days");
        if (daysRelation != null) {
            property.put("followsDaysRelation", daysRelation);
        }
        return property;
    }

    private static Map<String, Object> followsPath(String name, String through) {
        Map<String, Object> property = property(name, "INTEGER");
        property.put("followsKind", "path");
        property.put("followsPathRelation", through);
        return property;
    }

    /** The relations read through, in load order, of an entity whose loads are declared as given. */
    @SuppressWarnings("unchecked")
    private static List<Object> followsOrder(Map<String, Object>... followers) {
        Map<String, Object> receipt = entity("Receipt", "Receipts", followers);
        List<Map<String, Object>> loads = new ArrayList<>();
        for (Map<String, Object> follower : followers) {
            Map<String, Object> load = new LinkedHashMap<>();
            load.put("local", "hop" + loads.size());
            load.put("sourceExpression", "entity." + follower.get("followsPathRelation"));
            load.put("entity", "Target");
            load.put("perspective", "Target");
            load.put("crossModel", false);
            load.put("targetModel", "");
            loads.add(load);
        }
        receipt.put("followsLoads", loads);
        ModelParameterProcessor.process(model(receipt), parameters());
        return ((List<Map<String, Object>>) receipt.get("followsLoads")).stream()
                                                                        .map(load -> load.get("source"))
                                                                        .toList();
    }

    /**
     * #8665: the record's values a check message names are appended to the resolution arguments as
     * name/value pairs - an own value read off {@code entity}, a value one hop away read off the record
     * the foreign key loads through its generated repository.
     */
    @Test
    void checkMessageParamsAreAppendedAsNameValuePairs() {
        Map<String, Object> hop = new LinkedHashMap<>();
        hop.put("sourceExpression", "entity.Category");
        hop.put("entity", "Category");
        hop.put("perspective", "Category");
        hop.put("crossModel", false);
        hop.put("targetModel", "");
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("kind", "compare");
        check.put("message", "At most {taxRateCap}% for {Category.code}");
        check.put("messageKey", "Asset_compare_0");
        check.put("messageParams", List.of(Map.of("name", "taxRateCap", "property", "TaxRateCap"),
                Map.of("name", "Category.code", "property", "Code", "hop", hop)));
        Map<String, Object> asset = entity("Asset", "Assets", property("Id", "INTEGER"));
        asset.put("checks", List.of(check));
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "assets.model");

        ModelParameterProcessor.process(model(asset), parameters);

        String args = (String) check.get("messageArgsJava");
        assertTrue(args.endsWith(
                ", \"taxRateCap\", entity.TaxRateCap, \"Category.code\", java.util.Optional.ofNullable((Object) entity.Category)"
                        + ".flatMap(messageFk -> new gen.sales_order.data.category.CategoryRepository().findOne(messageFk))"
                        + ".map(messageHop -> (Object) messageHop.Code).orElse(null)"),
                args);
    }

    /**
     * #7749: a pattern carrying the author's message refuses with it - the controllers get its catalog
     * key and default text, the forms the key and the JS-escaped text - and the message seeds the en-US
     * catalog under {@code checks}. A pattern without a message gets none of them.
     */
    @Test
    void aPatternMessageIsHandedToTheControllersTheFormsAndTheCatalog() {
        Map<String, Object> registration = property("RegistrationNumber", "VARCHAR");
        registration.put("widgetPattern", "^([0-9]{9}|[0-9]{10}|[0-9]{13})$");
        registration.put("widgetPatternMessage", "EIK: 9, 10 or 13 digits - the \"Bulstat\" isn't optional");
        Map<String, Object> code = property("Code", "VARCHAR");
        code.put("widgetPattern", "^[A-Z]{3}$");
        Map<String, Object> customer = entity("Customer", "Customers", property("Id", "INTEGER"), registration, code);
        Map<String, Object> model = model(customer);
        Map<String, Object> parameters = javaParameters();
        parameters.put("filePath", "customers.model");

        ModelParameterProcessor.process(model, parameters);

        assertEquals("\"bookstore:customers-model.checks.Customer_pattern_RegistrationNumber\", "
                + "\"EIK: 9, 10 or 13 digits - the \\\"Bulstat\\\" isn't optional\"", registration.get("patternMessageArgsJava"));
        assertEquals("bookstore:customers-model.checks.Customer_pattern_RegistrationNumber", registration.get("patternMessageTkey"));
        assertEquals("EIK: 9, 10 or 13 digits - the \"Bulstat\" isn\\'t optional", registration.get("widgetPatternMessageJs"));
        assertFalse(code.containsKey("patternMessageArgsJava"), "a pattern without a message keeps the generic refusal");
        assertFalse(code.containsKey("patternMessageTkey"));

        Map<String, Object> catalog = ModelTranslations.checkMessages(model);
        assertEquals("EIK: 9, 10 or 13 digits - the \"Bulstat\" isn't optional", catalog.get("Customer_pattern_RegistrationNumber"));
        assertFalse(catalog.containsKey("Customer_pattern_Code"));
    }

    /**
     * #8096: a bounded derived total refuses in the reader's language. #9491: through the shared
     * {@code fieldOverflow} sentence, which names the field by its label and carries the column's
     * largest value as a value - no technical name, no number baked into the text. An unmarked decimal
     * is not bounded.
     */
    @Test
    void aBoundedTotalRefusesWithTheSharedSentenceAndTheColumnsLargestValue() {
        Map<String, Object> net = property("Net", "DECIMAL");
        net.put("dataPrecision", "6");
        net.put("dataScale", "2");
        net.put("overflowChecked", "true");
        Map<String, Object> rate = property("Rate", "DECIMAL");
        rate.put("dataPrecision", "6");
        rate.put("dataScale", "2");
        Map<String, Object> order = entity("SalesOrder", "SalesOrder", property("Id", "INTEGER"), net, rate);
        Map<String, Object> model = model(order);

        ModelParameterProcessor.resolveOverflowChecks(order);

        assertEquals("9999.99", net.get("overflowMax"));
        assertEquals(Boolean.TRUE, order.get("hasOverflowChecks"));
        assertFalse(rate.containsKey("overflowMax"));
        Map<String, Object> catalog = ModelTranslations.checkMessages(model);
        assertEquals("'{label}' would become {value}, more than the {max} it can hold", catalog.get("fieldOverflow"));
        assertFalse(catalog.keySet()
                           .stream()
                           .anyMatch(key -> key.contains("_overflow_")),
                "no sentence of the model's own: " + catalog.keySet());
    }

    /**
     * #8097: a slots view on a timestamp start hands its repository the window in minutes, read as the
     * picker reads it; a date start, which the picker never marks booked, gets nothing. #9491: the
     * refusals are the shared sentences, the resource named by its label ("Physician"), never by its
     * property name.
     */
    @Test
    void slotRulesUseTheSharedSentencesOnATimestampStartOnly() {
        Map<String, Object> employee = property("Employee", "INTEGER");
        employee.put("dataName", "APPOINTMENT_EMPLOYEE");
        employee.put("widgetLabel", "Physician");
        Map<String, Object> appointment =
                entity("Appointment", "Appointment", property("Id", "INTEGER"), property("At", "TIMESTAMP"), employee);
        appointment.put("entityLabel", "Appointment");
        appointment.put("slotsView", "true");
        appointment.put("slotStartProperty", "At");
        appointment.put("slotOpen", "9:00");
        appointment.put("slotClose", "18:00");
        appointment.put("slotStep", "30");
        appointment.put("slotResourceProperty", "Employee");
        appointment.put("slotTitleProperty", "Customer");
        Map<String, Object> visit = entity("Visit", "Visit", property("Id", "INTEGER"), property("Day", "DATE"));
        visit.put("slotsView", "true");
        visit.put("slotStartProperty", "Day");
        Map<String, Object> model = model(appointment, visit);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "clinic.model");

        ModelParameterProcessor.process(model, parameters);

        assertEquals(Boolean.TRUE, appointment.get("slotRules"));
        assertEquals(540, appointment.get("slotOpenMinute"));
        assertEquals(1080, appointment.get("slotCloseMinute"));
        assertEquals(30, appointment.get("slotStepMinutes"));
        // #8936: the picker's title reaches the slots page as authored - the page resolves the FK.
        assertEquals("Customer", appointment.get("slotTitleProperty"));
        assertEquals("new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\"Physician\", "
                + "\"bookstore:clinic-model.t.APPOINTMENT_EMPLOYEE\")", appointment.get("slotResourceLabelJava"));
        assertNull(visit.get("slotRules"));
        Map<String, Object> catalog = ModelTranslations.checkMessages(model);
        assertEquals("{entity} slots are closed on this day", catalog.get("slotsClosed"));
        assertEquals("{entity} slots run from {open} to {close}", catalog.get("slotsHours"));
        assertEquals("{entity} slots start every {step} minutes from {open}", catalog.get("slotsGrid"));
        assertEquals("This {entity} slot is already booked for this {resource}", catalog.get("slotsBookedFor"));
        assertFalse(catalog.containsKey("slotsBooked"), "only the sentence of the model's shape");
    }

    /**
     * #8646: the en-US catalog carries a create-from's refusals - the default sentences every model
     * gets, and the authored refuse: sentences the intent hands its model - under the keys the
     * generated run resolves.
     */
    @Test
    void createFromRefusalsAreCatalogEntries() {
        Map<String, Object> model = model(entity("Stay", "Stays", property("Id", "INTEGER")));
        model.put("generateRefusals", Map.of("billFromStayItemsRefused", "A night carries no amount"));

        Map<String, Object> catalog = ModelTranslations.checkMessages(model);

        assertEquals("no {item} row of the {entity} qualifies for {action}, so the {target} would have no lines",
                catalog.get("generateNoItemQualifies"));
        assertEquals("{message} (from {item} [{id}])", catalog.get("generateFromItem"));
        assertEquals("A night carries no amount", catalog.get("billFromStayItemsRefused"));
    }

    /**
     * #8302: the IBAN refusal is a catalog entry only in a model with a {@code format: iban} field, so
     * every other model's catalog stays as it was.
     */
    @Test
    void ibanRefusalIsACatalogEntryOnlyWhereAFieldIsAnIban() {
        Map<String, Object> iban = property("Iban", "VARCHAR");
        iban.put("inputFormat", "IBAN");
        Map<String, Object> catalog =
                ModelTranslations.checkMessages(model(entity("Employee", "Employees", property("Id", "INTEGER"), iban)));

        assertEquals("The value of '{label}' is not a valid IBAN", catalog.get("fieldIban"));
        assertFalse(ModelTranslations.checkMessages(model(entity("Stay", "Stays", property("Id", "INTEGER"))))
                                     .containsKey("fieldIban"));
    }

    /**
     * #8328: the month and week refusals are catalog entries only in a model with such a field, so
     * every other model's catalog stays as it was.
     */
    @Test
    void monthAndWeekRefusalsAreCatalogEntriesOnlyWhereAFieldIsAMonthOrAWeek() {
        Map<String, Object> period = property("Period", "VARCHAR");
        period.put("widgetType", "MONTH");
        Map<String, Object> sprint = property("Sprint", "VARCHAR");
        sprint.put("widgetType", "WEEK");
        Map<String, Object> catalog =
                ModelTranslations.checkMessages(model(entity("Timesheet", "Timesheets", property("Id", "INTEGER"), period, sprint)));

        assertEquals("The value of '{label}' is not a month of the form YYYY-MM", catalog.get("fieldMonth"));
        assertEquals("The value of '{label}' is not a week of the form YYYY-Www", catalog.get("fieldWeek"));
        Map<String, Object> plain = ModelTranslations.checkMessages(model(entity("Stay", "Stays", property("Id", "INTEGER"))));
        assertFalse(plain.containsKey("fieldMonth"));
        assertFalse(plain.containsKey("fieldWeek"));
    }

    /**
     * #8101 / #8700: a refusing single flag's conflict is the shared {@code fieldSingleTaken} sentence
     * - {@code fieldSingleTakenInScope} for a scoped flag, naming the scope by its relation's label -
     * so the flag and the scope are named by their labels' catalog keys like the other field refusals.
     * A demoting flag refuses nothing, and the sentences reach the en-US catalog only for a model
     * declaring a refusing flag.
     */
    @Test
    void refusingSingleFlagRefusalNamesTheFlagAndItsScopeByTheirLabels() {
        Map<String, Object> refusing = new LinkedHashMap<>();
        refusing.put("property", "Preferred");
        refusing.put("per", "Owner");
        refusing.put("refuse", "true");
        Map<String, Object> demoting = new LinkedHashMap<>();
        demoting.put("property", "Base");
        Map<String, Object> preferred = property("Preferred", "BOOLEAN");
        preferred.put("dataName", "WALLET_PREFERRED");
        Map<String, Object> owner = property("Owner", "INTEGER");
        owner.put("dataName", "WALLET_OWNER");
        Map<String, Object> wallet = entity("Wallet", "Wallets", property("Id", "INTEGER"), preferred, owner);
        wallet.put("singleFlags", List.of(refusing, demoting));
        Map<String, Object> model = model(wallet);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "billing.model");

        ModelParameterProcessor.process(model, parameters);

        assertEquals("\"Preferred\", \"Preferred\", \"bookstore:billing-model.t.WALLET_PREFERRED\", \"Owner\", "
                + "\"bookstore:billing-model.t.WALLET_OWNER\"", refusing.get("takenRefusalArgsJava"));
        assertFalse(demoting.containsKey("takenRefusalArgsJava"));
        Map<String, Object> catalog = ModelTranslations.checkMessages(model);
        assertEquals("Another {entity} is already '{label}'", catalog.get("fieldSingleTaken"));
        assertEquals("Another {entity} is already '{label}' for this {scope}", catalog.get("fieldSingleTakenInScope"));
        assertFalse(catalog.containsKey("Wallet_single_Preferred"));
        demoting.remove("refuse");
        refusing.remove("refuse");
        assertFalse(ModelTranslations.checkMessages(model)
                                     .containsKey("fieldSingleTaken"));
    }

    /**
     * #8775: an entity with a status names it in a refusal by the status row's label - its repository
     * is handed the status entity's repository and label property - and the entity itself by its label
     * and catalog key.
     */
    @Test
    void anEntityWithAStatusNamesItByTheStatusRowsLabel() {
        Map<String, Object> status = property("Status", "INTEGER");
        status.put("widgetType", "DOCUMENT_STATUS");
        status.put("relationshipEntityName", "InvoiceStatus");
        status.put("relationshipEntityPerspectiveName", "Settings");
        status.put("widgetDropDownValue", "Name");
        Map<String, Object> invoice = entity("Invoice", "Invoices", property("Id", "INTEGER"), status);
        invoice.put("dataName", "INVOICES_INVOICE");
        Map<String, Object> parameters = javaParameters();
        parameters.put("filePath", "invoices.model");

        ModelParameterProcessor.process(model(invoice), parameters);

        assertEquals(Boolean.TRUE, invoice.get("hasStatusLabel"));
        assertEquals("gen.sales_order.data.settings.InvoiceStatusRepository", invoice.get("statusLabelRepositoryClass"));
        assertEquals("gen.sales_order.data.settings.InvoiceStatusEntity", invoice.get("statusLabelEntityClass"));
        assertEquals("Name", invoice.get("statusLabelProperty"));
        assertEquals(
                "new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\"Invoice\", \"bookstore:invoices-model.t.INVOICES_INVOICE\")",
                invoice.get("entityRefusalLabelJava"));
    }

    /**
     * #8775: the shared record refusals reach the en-US catalog only for a model declaring the feature
     * they refuse - the lifecycle's moves for a lifecycle, the locks for a locked entity - so every
     * other model's catalog stays as it was.
     */
    @Test
    void theRecordRefusalsReachTheCatalogOnlyForTheFeaturesTheModelDeclares() {
        Map<String, Object> invoice = entity("Invoice", "Invoices", property("Id", "INTEGER"));

        Map<String, Object> plain = ModelTranslations.checkMessages(model(invoice));
        assertFalse(plain.containsKey("lifecycleMove"));
        assertFalse(plain.containsKey("recordImmutable"));
        assertFalse(plain.containsKey("actionStatusNotAllowed"));

        invoice.put("lifecycleEdges", "1>2");
        invoice.put("immutableStatusProperty", "Status");
        Map<String, Object> declared = ModelTranslations.checkMessages(model(invoice));
        assertEquals("This {entity} cannot move from {from} to {to} - that is not a step its lifecycle allows",
                declared.get("lifecycleMove"));
        assertEquals("This {entity} is immutable in its current status - corrections go through the workflow",
                declared.get("recordImmutable"));
        assertFalse(declared.containsKey("shareSwitchedOff"));
    }

    /**
     * #8700: a required single flag's refusal is the shared {@code fieldSingleRequired} sentence,
     * naming the flag by its label's catalog key like the other field refusals; the entity is marked,
     * so the repository and the REST deletes render the guard. The sentence reaches the en-US catalog
     * only for a model declaring such a flag.
     */
    @Test
    void requiredSingleFlagRefusalNamesTheFlagByItsLabel() {
        Map<String, Object> required = new LinkedHashMap<>();
        required.put("property", "Base");
        required.put("required", "true");
        Map<String, Object> base = property("Base", "BOOLEAN");
        base.put("dataName", "CURRENCY_BASE");
        Map<String, Object> currency = entity("Currency", "Currencies", property("Id", "INTEGER"), base);
        currency.put("singleFlags", List.of(required));
        Map<String, Object> plain = entity("Country", "Countries", property("Id", "INTEGER"));
        plain.put("singleFlags", List.of(new LinkedHashMap<>(Map.of("property", "Base"))));
        Map<String, Object> model = model(currency, plain);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "billing.model");

        ModelParameterProcessor.process(model, parameters);

        assertEquals("\"Base\", \"Base\", \"bookstore:billing-model.t.CURRENCY_BASE\"", required.get("requiredRefusalArgsJava"));
        assertEquals(Boolean.TRUE, currency.get("hasRequiredSingleFlags"));
        assertFalse(plain.containsKey("hasRequiredSingleFlags"));
        assertEquals("One {entity} must stay '{label}' - mark another one '{label}' first", ModelTranslations.checkMessages(model)
                                                                                                             .get("fieldSingleRequired"));
        assertFalse(ModelTranslations.checkMessages(model(plain))
                                     .containsKey("fieldSingleRequired"));
    }

    /**
     * A relation fixed after create (#7903): every controller refuses a changed value with the message
     * the en-US catalog carries under {@code checks.<Entity>_fixed_<Relation>}, so the arguments it
     * hands {@code CheckMessages} name that key and the default text. A flag spelled out as false fixes
     * nothing.
     */
    @SuppressWarnings("unchecked")
    @Test
    void resolvesTheRefusalOfARelationFixedAfterCreate() {
        Map<String, Object> project = property("Project", "INTEGER");
        project.put("fixedAfterCreate", "true");
        project.put("fixedAfterCreateMessage", "'Project' cannot change once the \"Timesheet\" is created");
        Map<String, Object> reviewer = property("Reviewer", "INTEGER");
        reviewer.put("fixedAfterCreate", "false");
        reviewer.put("fixedAfterCreateMessage", "unused");
        Map<String, Object> timesheet = entity("Timesheet", "Timesheets", property("Id", "INTEGER"), project, reviewer);
        Map<String, Object> model = model(timesheet);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "timesheets.model");

        ModelParameterProcessor.process(model, parameters);

        List<Map<String, Object>> fixed = (List<Map<String, Object>>) timesheet.get("fixedAfterCreateProperties");
        assertEquals(1, fixed.size());
        assertEquals("Project", fixed.get(0)
                                     .get("name"));
        assertEquals(
                "\"bookstore:timesheets-model.checks.Timesheet_fixed_Project\", "
                        + "\"'Project' cannot change once the \\\"Timesheet\\\" is created\"",
                fixed.get(0)
                     .get("messageArgsJava"));

        Map<String, Object> catalog = ModelTranslations.checkMessages(model);
        assertEquals("'Project' cannot change once the \"Timesheet\" is created", catalog.get("Timesheet_fixed_Project"));
        assertFalse(catalog.containsKey("Timesheet_fixed_Reviewer"));
        // A relation is neither decimal nor normalized, so its generated comparison is the #7903 one.
        assertNull(fixed.get(0)
                        .get("decimal"));
        assertNull(fixed.get(0)
                        .get("normalized"));
    }

    /**
     * A fixed field (#8363) is compared as it is stored: a decimal by value ({@code 100} against a
     * stored {@code 100.00} is no change), a {@code normalize:} field after its normalization.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aFixedDecimalFieldIsComparedByValue() {
        Map<String, Object> rate = property("Rate", "DECIMAL");
        rate.put("fixedAfterCreate", "true");
        rate.put("fixedAfterCreateMessage", "'Rate' cannot change once the Timesheet is created");
        Map<String, Object> reference = property("Reference", "VARCHAR");
        reference.put("fixedAfterCreate", "true");
        reference.put("fixedAfterCreateMessage", "'Reference' cannot change once the Timesheet is created");
        reference.put("normalizeCase", "upper");
        Map<String, Object> timesheet = entity("Timesheet", "Timesheets", property("Id", "INTEGER"), rate, reference);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "timesheets.model");

        ModelParameterProcessor.process(model(timesheet), parameters);

        List<Map<String, Object>> fixed = (List<Map<String, Object>>) timesheet.get("fixedAfterCreateProperties");
        assertEquals(2, fixed.size());
        assertEquals("Rate", fixed.get(0)
                                  .get("name"));
        assertEquals(Boolean.TRUE, fixed.get(0)
                                        .get("decimal"));
        assertNull(fixed.get(0)
                        .get("normalized"));
        assertEquals("Reference", fixed.get(1)
                                       .get("name"));
        assertNull(fixed.get(1)
                        .get("decimal"));
        assertEquals(Boolean.TRUE, fixed.get(1)
                                        .get("normalized"));
        assertTrue(Boolean.TRUE.equals(timesheet.get("hasNormalize")), "the repository's normalize the controller calls is generated");
    }

    /**
     * A field fixed while referenced (#8194) is resolved like a fixed one, into its own list and under
     * its own catalog key, so the controllers ask whether the row is referenced only for it.
     */
    @SuppressWarnings("unchecked")
    @Test
    void resolvesTheRefusalOfAFieldFixedWhenReferenced() {
        Map<String, Object> code = property("Code", "VARCHAR");
        code.put("fixedWhenReferenced", "true");
        code.put("fixedWhenReferencedMessage", "'Code' cannot change while other records reference this Currency");
        Map<String, Object> rounding = property("Rounding", "DECIMAL");
        rounding.put("fixedWhenReferenced", "true");
        rounding.put("fixedWhenReferencedMessage", "'Rounding' cannot change while other records reference this Currency");
        Map<String, Object> currency = entity("Currency", "Currencies", property("Id", "INTEGER"), code, rounding);
        Map<String, Object> model = model(currency);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "currencies.model");

        ModelParameterProcessor.process(model, parameters);

        assertTrue(((List<Map<String, Object>>) currency.get("fixedAfterCreateProperties")).isEmpty());
        List<Map<String, Object>> fixed = (List<Map<String, Object>>) currency.get("fixedWhenReferencedProperties");
        assertEquals(2, fixed.size());
        assertEquals(
                "\"bookstore:currencies-model.checks.Currency_fixedWhenReferenced_Code\", "
                        + "\"'Code' cannot change while other records reference this Currency\"",
                fixed.get(0)
                     .get("messageArgsJava"));
        assertEquals(Boolean.TRUE, fixed.get(1)
                                        .get("decimal"));
        assertEquals("'Code' cannot change while other records reference this Currency", ModelTranslations.checkMessages(model)
                                                                                                          .get("Currency_fixedWhenReferenced_Code"));
    }

    @Test
    void coercesTheModelsStringFlagsToBooleans() {
        Map<String, Object> property = property("Id", "INTEGER");
        property.put("dataPrimaryKey", "true");
        property.put("dataAutoIncrement", "true");
        property.put("dataNullable", "false");
        property.put("isRequiredProperty", "false");
        Map<String, Object> model = model(entity("Book", "Books", property));

        ModelParameterProcessor.process(model, parameters());

        assertEquals(Boolean.TRUE, property.get("dataPrimaryKey"));
        assertEquals(Boolean.TRUE, property.get("dataAutoIncrement"));
        assertEquals(Boolean.FALSE, property.get("dataNullable"));
        assertEquals(Boolean.FALSE, property.get("isRequiredProperty"));
        // Derived from the original string, before it was replaced by its boolean.
        assertEquals(Boolean.TRUE, property.get("dataNotNull"));
    }

    /**
     * A details layout on an entity that composes into no master - an AngularJS-era model gave one to
     * settings registers - is generated as the plain layout, not as a list filtering by a master key
     * that does not exist (#8051).
     */
    @Test
    void aDetailsLayoutWithoutAMasterBecomesThePlainLayout() {
        Map<String, Object> status = entity("SalaryStatus", "Settings", property("Id", "INTEGER"));
        status.put("layoutType", "MANAGE_DETAILS");
        Map<String, Object> type = entity("SalaryItemType", "Settings", property("Id", "INTEGER"));
        type.put("layoutType", "LIST_DETAILS");

        ModelParameterProcessor.process(model(status, type), parameters());

        assertEquals("MANAGE", status.get("layoutType"));
        assertEquals("LIST", type.get("layoutType"));
    }

    /** A details layout with its master keeps it, and filters by the master's key. */
    @Test
    void aDetailsLayoutWithAMasterIsKept() {
        Map<String, Object> salary = property("Salary", "INTEGER");
        salary.put("relationshipType", "COMPOSITION");
        salary.put("relationshipCardinality", "1_n");
        salary.put("relationshipEntityName", "Salary");
        Map<String, Object> item = entity("SalaryItem", "Salaries", property("Id", "INTEGER"), salary);
        item.put("type", "DEPENDENT");
        item.put("layoutType", "MANAGE_DETAILS");

        ModelParameterProcessor.process(model(entity("Salary", "Salaries", property("Id", "INTEGER")), item), parameters());

        assertEquals("MANAGE_DETAILS", item.get("layoutType"));
        assertEquals("Salary", item.get("masterEntityId"));
    }

    @Test
    void aFlagTheModelOmitsBecomesFalse() {
        Map<String, Object> property = property("Name", "VARCHAR");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals(Boolean.FALSE, property.get("dataPrimaryKey"));
        assertEquals(Boolean.FALSE, property.get("widgetIsMajor"));
    }

    /**
     * The list templates iterate {@code listProperties}: the {@code listOrder} names first, in that
     * order (dirigible #7614), the rest after; the property maps are the same ones the form iterates.
     */
    @Test
    @SuppressWarnings("unchecked")
    void listPropertiesFollowTheListOrder() {
        Map<String, Object> number = property("Number", "VARCHAR");
        Map<String, Object> due = property("Due", "DATE");
        Map<String, Object> customer = property("Customer", "INTEGER");
        Map<String, Object> total = property("Total", "DECIMAL");
        Map<String, Object> entity = entity("Invoice", "Invoices", number, due, customer, total);
        entity.put("listOrder", "Number,customer,Total");

        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> listed = (List<Map<String, Object>>) entity.get("listProperties");
        assertEquals(4, listed.size());
        assertSame(number, listed.get(0));
        assertSame(customer, listed.get(1));
        assertSame(total, listed.get(2));
        assertSame(due, listed.get(3));
    }

    /**
     * A collection column (a {@code list:} collection path, dirigible #8295) takes its place in
     * {@code listProperties} as the {@code listOrder} gives it, and is resolved into what the
     * controller reads the child rows by: the child's entity and repository, its order, and - for a
     * to-one - the target the to-one's dropdown reads. Every entity of the model is then marked to
     * render the cell.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aCollectionColumnIsListedAndResolvedForTheController() {
        Map<String, Object> memberId = property("Id", "INTEGER");
        memberId.put("dataPrimaryKey", "true");
        Map<String, Object> email = property("Email", "VARCHAR");
        Map<String, Object> skills = new LinkedHashMap<>();
        skills.put("name", "SkillsSkill");
        skills.put("widgetLabel", "Skill's held");
        skills.put("dataName", "TEAM_MEMBER_SKILLS_SKILL");
        skills.put("widgetIsMajor", "true");
        skills.put("collectionColumn", "true");
        skills.put("collectionEntity", "TeamMemberSkill");
        skills.put("collectionEntityPerspectiveName", "team");
        skills.put("collectionForeignKey", "TeamMember");
        skills.put("collectionProperty", "Skill");
        skills.put("collectionToOne", "true");
        skills.put("collectionDisplayProperty", "Name");
        Map<String, Object> member = entity("TeamMember", "team", memberId, email);
        member.put("listOrder", "SkillsSkill,Email");
        member.put("collectionColumns", List.of(skills));

        Map<String, Object> childId = property("Id", "INTEGER");
        childId.put("dataPrimaryKey", "true");
        Map<String, Object> skill = property("Skill", "INTEGER");
        skill.put("widgetType", "DROPDOWN");
        skill.put("relationshipEntityName", "Skill");
        skill.put("relationshipEntityPerspectiveName", "Settings");
        skill.put("widgetDropDownKey", "Id");
        skill.put("widgetDropDownValue", "Name");
        Map<String, Object> child = entity("TeamMemberSkill", "team", childId, skill);
        child.put("roleRead", "app.Team.TeamMemberSkillReadOnly");
        child.put("roleWrite", "app.Team.TeamMemberSkillFullAccess");
        Map<String, Object> other = entity("Skill", "Settings", property("Id", "INTEGER"));
        other.put("perspectiveRole", "Settings");
        other.put("roleRead", "app.Skill.SkillReadOnly");
        Map<String, Object> parameters = javaParameters();

        ModelParameterProcessor.process(model(member, child, other), parameters);

        assertEquals(List.of("app.Team.TeamMemberSkillReadOnly,app.Team.TeamMemberSkillFullAccess", "Settings", "app.Skill.SkillReadOnly"),
                skills.get("readGatesJava"), "who reads the child rows, and the target they point at");
        List<Map<String, Object>> listed = (List<Map<String, Object>>) member.get("listProperties");
        assertSame(skills, listed.get(0), "the column stands where listOrder puts it");
        assertSame(email, listed.get(1));
        assertEquals("Skill\\'s held", skills.get("widgetLabelJs"), "the header is printed into a JS string");
        String data = "gen." + parameters.get("javaGenFolderName") + ".data.";
        assertEquals("skillsSkill", skills.get("variable"));
        assertEquals(data + "team.TeamMemberSkillEntity", skills.get("childEntityClass"));
        assertEquals("teamMemberSkillRepository", skills.get("childRepository"));
        assertEquals(".orderByAsc(\"Id\")", skills.get("childOrderCriteria"), "without an orderBy: the child's primary key");
        assertEquals(data + "settings.SkillEntity", skills.get("targetEntityClass"));
        assertEquals("skillRepository", skills.get("targetRepository"));
        assertEquals("Id", skills.get("targetKey"));
        assertEquals("Name", skills.get("targetText"));
        assertEquals(
                List.of(Map.of("className", data + "team.TeamMemberSkillRepository", "field", "teamMemberSkillRepository"),
                        Map.of("className", data + "settings.SkillRepository", "field", "skillRepository")),
                member.get("collectionRepositories"));
        assertEquals(Boolean.TRUE, child.get("rendersCollectionColumns"), "a master page renders its child's panel");
    }

    /**
     * A collection column showing a to-one of another model is gated by the roles the intent put on it
     * (#9825): the projection standing for the target here has none. A model generated before they were
     * carried is refused, rather than answering the column to everybody.
     */
    @Test
    void aCollectionColumnOfAnotherModelsTargetIsGatedByItsRoles() {
        Map<String, Object> countries = new LinkedHashMap<>(Map.of("name", "StaysCountry", "collectionColumn", "true", "collectionEntity",
                "Stay", "collectionEntityPerspectiveName", "stay", "collectionForeignKey", "Guest", "collectionProperty", "Country",
                "collectionToOne", "true", "collectionDisplayProperty", "Name"));
        Map<String, Object> guestId = property("Id", "INTEGER");
        guestId.put("dataPrimaryKey", "true");
        Map<String, Object> guest = entity("Guest", "guest", guestId);
        guest.put("collectionColumns", List.of(countries));
        Map<String, Object> stay = entity("Stay", "stay", property("Id", "INTEGER"), dropdown("Country"));
        Map<String, Object> projection = entity("Country", "", property("Id", "INTEGER"));
        projection.put("type", "PROJECTION");
        projection.put("projectionReferencedModel", "/places/places.model");

        IllegalArgumentException refusal = assertThrows(IllegalArgumentException.class,
                () -> ModelParameterProcessor.process(model(guest, stay, projection), javaParameters()));
        assertTrue(refusal.getMessage()
                          .contains("Guest.StaysCountry"),
                refusal.getMessage());

        countries.put("collectionTargetGate", Map.of("roleRead", "places.Country.CountryReadOnly", "roleWrite", "", "perspectiveRole", ""));
        ModelParameterProcessor.process(model(guest, stay, projection), javaParameters());
        assertEquals(List.of("places.Country.CountryReadOnly"), countries.get("readGatesJava"));
    }

    /**
     * A City picker narrowed by the Country and, when one is picked, by the Region (#9619): the pages
     * read every trigger's record from that trigger's own lookup, so each one is listed with its URL,
     * the first one too. A picker with one trigger gets no list.
     */
    @Test
    void aPickerNarrowedBySeveralTriggersListsEachWithTheUrlItsRecordIsReadFrom() {
        Map<String, Object> country = dropdown("Country");
        Map<String, Object> region = dropdown("Region");
        region.put("widgetDependsOnProperty", "Country");
        region.put("widgetDependsOnValueFrom", "Id");
        region.put("widgetDependsOnFilterBy", "Country");
        Map<String, Object> city = dropdown("City");
        city.put("widgetDependsOnProperty", "Country");
        city.put("widgetDependsOnValueFrom", "Id");
        city.put("widgetDependsOnFilterBy", "Country");
        city.put("widgetDependsOnMore", List.of(Map.of("property", "Region", "valueFrom", "Id", "filterBy", "Region")));
        Map<String, Object> address = entity("Address", "Places", property("Id", "INTEGER"), country, region, city);

        ModelParameterProcessor.process(model(address), javaParameters());

        String api = "/services/java/bookstore/gen/sales_order/api/places/";
        assertEquals(
                "[{ property: 'Country', url: '" + api + "CountryController', valueFrom: 'Id', filterBy: 'Country' }, "
                        + "{ property: 'Region', url: '" + api + "RegionController', valueFrom: 'Id', filterBy: 'Region' }]",
                city.get("widgetDependsOnTriggers"));
        assertNull(region.get("widgetDependsOnTriggers"), "one trigger keeps the attributes it always had");
    }

    private static Map<String, Object> dropdown(String name) {
        Map<String, Object> property = property(name, "INTEGER");
        property.put("widgetType", "DROPDOWN");
        property.put("relationshipEntityName", name);
        property.put("relationshipEntityPerspectiveName", "Places");
        property.put("widgetDropDownKey", "Id");
        property.put("widgetDropDownValue", "Name");
        return property;
    }

    /**
     * The entity's default row order (intent {@code orderBy:}, dirigible #7727) reaches the generated
     * list endpoint twice, because the two paths query differently: as the HQL fragment the paged and
     * filtered queries append, and as the Criteria chain the scoped (my / partner) surfaces list
     * through. Both say the same thing, so they are derived from the one attribute.
     */
    @Test
    void anOrderByReachesBothQueryShapes() {
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Number", "VARCHAR"), property("Date", "DATE"));
        entity.put("orderBy", "Date desc,Number");

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals("e.Date desc, e.Number asc", entity.get("orderByHql"), "a term without a direction is ascending");
        assertEquals(".orderByDesc(\"Date\").orderByAsc(\"Number\")", entity.get("orderByCriteria"));
    }

    /**
     * A hand-modeled entity says the same thing through the entity editor's per-property
     * {@code dataOrderBy}, so its list is ordered too - one clause, whichever way it was authored.
     */
    @Test
    void theEntityEditorsOwnOrderingDrivesTheSameClause() {
        Map<String, Object> number = property("Number", "VARCHAR");
        Map<String, Object> date = property("Date", "DATE");
        date.put("dataOrderBy", "DESC");
        number.put("dataOrderBy", "ASC");

        Map<String, Object> entity = entity("Invoice", "Invoices", number, date);
        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals("e.Number asc, e.Date desc", entity.get("orderByHql"), "in the properties' own order");
    }

    /**
     * The primary key ends a declared order (#9890), so that rows with equal values keep their place
     * and a page means the same rows on every call - in both query shapes, whichever way it was
     * authored.
     */
    @Test
    void aDeclaredOrderEndsWithThePrimaryKey() {
        Map<String, Object> declared = entity("Invoice", "Invoices", primaryKey("Id"), property("Date", "DATE"));
        declared.put("orderBy", "Date desc");
        Map<String, Object> date = property("Date", "DATE");
        date.put("dataOrderBy", "DESC");
        Map<String, Object> modeled = entity("Bill", "Bills", primaryKey("Id"), date);

        ModelParameterProcessor.process(model(declared, modeled), parameters());

        for (Map<String, Object> entity : List.of(declared, modeled)) {
            assertEquals("e.Date desc, e.Id asc", entity.get("orderByHql"));
            assertEquals(".orderByDesc(\"Date\").orderByAsc(\"Id\")", entity.get("orderByCriteria"));
        }
    }

    /** An order that names the key keeps the author's place and direction for it (#9890). */
    @Test
    void aDeclaredOrderByThePrimaryKeyDoesNotRepeatIt() {
        Map<String, Object> entity = entity("Invoice", "Invoices", primaryKey("Id"), property("IdNumber", "VARCHAR"));
        entity.put("orderBy", "Id desc,IdNumber asc");
        Map<String, Object> prefixed = entity("Bill", "Bills", primaryKey("Id"), property("IdNumber", "VARCHAR"));
        prefixed.put("orderBy", "IdNumber asc");

        ModelParameterProcessor.process(model(entity, prefixed), parameters());

        assertEquals("e.Id desc, e.IdNumber asc", entity.get("orderByHql"));
        assertEquals("e.IdNumber asc, e.Id asc", prefixed.get("orderByHql"), "a name that only starts like the key is not the key");
    }

    private static Map<String, Object> primaryKey(String name) {
        Map<String, Object> key = property(name, "INTEGER");
        key.put("dataPrimaryKey", "true");
        return key;
    }

    /** An entity declaring neither leaves no clause; the templates order its rows by the key. */
    @Test
    void noDeclaredOrderLeavesTheQueriesAlone() {
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Number", "VARCHAR"));

        ModelParameterProcessor.process(model(entity), parameters());

        assertNull(entity.get("orderByHql"));
        assertNull(entity.get("orderByCriteria"));
    }

    /**
     * The record page prints the line under its title from {@code subtitleProperties} (dirigible
     * #8370): the properties the {@code subtitleOrder} names, in that order, matched case-insensitively
     * - the same maps the form iterates, and nothing else.
     */
    @Test
    @SuppressWarnings("unchecked")
    void subtitlePropertiesFollowTheSubtitleOrder() {
        Map<String, Object> number = property("Number", "VARCHAR");
        Map<String, Object> due = property("DueDate", "DATE");
        Map<String, Object> customer = property("Customer", "INTEGER");
        Map<String, Object> entity = entity("Order", "Orders", number, due, customer);
        entity.put("subtitleOrder", "dueDate,Customer");

        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> subtitle = (List<Map<String, Object>>) entity.get("subtitleProperties");
        assertEquals(2, subtitle.size());
        assertSame(due, subtitle.get(0));
        assertSame(customer, subtitle.get(1));
    }

    /**
     * Without a {@code subtitleOrder} there is no subtitle line - the major columns no longer stand in.
     */
    @Test
    @SuppressWarnings("unchecked")
    void noSubtitleOrderMeansNoSubtitleProperties() {
        Map<String, Object> entity = entity("Order", "Orders", property("Number", "VARCHAR"), property("DueDate", "DATE"));

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(List.of(), entity.get("subtitleProperties"));
    }

    /** Without a {@code listOrder} the list follows the control order, as before #7614. */
    @Test
    @SuppressWarnings("unchecked")
    void listPropertiesDefaultToTheControlOrder() {
        Map<String, Object> number = property("Number", "VARCHAR");
        Map<String, Object> due = property("Due", "DATE");
        Map<String, Object> entity = entity("Invoice", "Invoices", number, due);

        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> listed = (List<Map<String, Object>>) entity.get("listProperties");
        assertEquals(2, listed.size());
        assertSame(number, listed.get(0));
        assertSame(due, listed.get(1));
    }

    /**
     * The one flag the generated forms, lists and details blocks consult to leave bookkeeping out: the
     * model may set it (a roll-up's displaced status), and the per-process stamps carry it by name, so
     * a model written before the flag existed still hides them.
     */
    @Test
    void hidesFlaggedBookkeepingAndTheProcessStamps() {
        Map<String, Object> flagged = property("DisplacedStatus", "INTEGER");
        flagged.put("isHiddenProperty", "true");
        Map<String, Object> stamps = property("ProcessIds", "VARCHAR");
        Map<String, Object> plain = property("Name", "VARCHAR");
        ModelParameterProcessor.process(model(entity("Invoice", "Invoices", flagged, stamps, plain)), parameters());

        assertEquals(Boolean.TRUE, flagged.get("isHiddenProperty"));
        assertEquals(Boolean.TRUE, stamps.get("isHiddenProperty"));
        assertEquals(Boolean.FALSE, plain.get("isHiddenProperty"));
    }

    /**
     * The generated repository applies the authored default itself, before the create-time calculations
     * read the column (#7104), so the parameter graph carries it as a Java expression - resolved here
     * rather than assembled in the template, which used to interpolate the value unescaped and fail the
     * compile of the whole generated module on an authored quote (#7154).
     */
    @Test
    void carriesTheAuthoredDefaultAsAnEscapedJavaExpression() {
        Map<String, Object> quoted = property("Size", "VARCHAR");
        quoted.put("dataDefaultValue", "6\"");
        Map<String, Object> status = property("Status", "VARCHAR");
        status.put("dataDefaultValue", "'DRAFT'");
        Map<String, Object> rate = property("VatRate", "DECIMAL");
        rate.put("dataDefaultValue", "20");
        ModelParameterProcessor.process(model(entity("Line", "Lines", quoted, status, rate)), parameters());

        assertEquals("\"6\\\"\"", quoted.get("dataDefaultValueJavaLiteral"));
        assertEquals("\"DRAFT\"", status.get("dataDefaultValueJavaLiteral"));
        assertEquals("new java.math.BigDecimal(\"20\")", rate.get("dataDefaultValueJavaLiteral"));
    }

    /**
     * {@code defaultValue: now} (#7603) is the moment of the create in the field's own shape: the
     * repository fills it in the column's Java type, the pages compute it from the shape, and the
     * column gets no DEFAULT - {@code now} is not SQL. On a property that holds no moment it stays a
     * literal.
     */
    @Test
    void aNowDefaultIsTheCreateMomentInTheFieldsShape() {
        Map<String, Object> date = property("OrderedOn", "DATE");
        date.put("dataDefaultValue", "now");
        Map<String, Object> timestamp = property("RecordedAt", "TIMESTAMP");
        timestamp.put("dataDefaultValue", "now");
        Map<String, Object> month = property("Period", "VARCHAR");
        month.put("widgetType", "MONTH");
        month.put("dataDefaultValue", "now");
        Map<String, Object> week = property("Week", "VARCHAR");
        week.put("widgetType", "WEEK");
        week.put("dataDefaultValue", " now ");
        Map<String, Object> text = property("Word", "VARCHAR");
        text.put("dataDefaultValue", "now");
        ModelParameterProcessor.process(model(entity("Reorder", "Reorders", date, timestamp, month, week, text)), parameters());

        assertEquals("date", date.get("dataDefaultNowShape"));
        assertEquals("java.time.LocalDate.now()", date.get("dataDefaultValueJavaLiteral"));
        assertEquals("timestamp", timestamp.get("dataDefaultNowShape"));
        assertEquals("java.time.Instant.now()", timestamp.get("dataDefaultValueJavaLiteral"));
        assertEquals("month", month.get("dataDefaultNowShape"));
        assertEquals("java.time.YearMonth.now().toString()", month.get("dataDefaultValueJavaLiteral"));
        assertEquals("week", week.get("dataDefaultNowShape"));
        for (Map<String, Object> moment : List.of(date, timestamp, month, week)) {
            assertFalse(moment.containsKey("dataDefaultValueJsonLiteral"), "now must never reach the DDL: " + moment);
            assertFalse(moment.containsKey("dataDefaultValueJsLiteral"), "the page computes now, it is no literal seed: " + moment);
        }
        assertNull(text.get("dataDefaultNowShape"), "on a string column `now` is the text it says");
        assertEquals("\"now\"", text.get("dataDefaultValueJavaLiteral"));
    }

    /**
     * The key's presence is what the template reads as "this property has a default to apply", so a
     * property with none must leave it absent rather than null.
     */
    @Test
    void leavesTheDefaultExpressionAbsentWhereThereIsNothingToApply() {
        Map<String, Object> none = property("Name", "VARCHAR");
        Map<String, Object> sqlExpression = property("Issued", "DATE");
        sqlExpression.put("dataDefaultValue", "CURRENT_DATE");
        Map<String, Object> generatedKey = property("Id", "INTEGER");
        generatedKey.put("dataPrimaryKey", "true");
        generatedKey.put("dataAutoIncrement", "true");
        generatedKey.put("dataDefaultValue", "1");
        ModelParameterProcessor.process(model(entity("Invoice", "Invoices", none, sqlExpression, generatedKey)), parameters());

        assertFalse(none.containsKey("dataDefaultValueJavaLiteral"));
        assertFalse(sqlExpression.containsKey("dataDefaultValueJavaLiteral"));
        assertFalse(generatedKey.containsKey("dataDefaultValueJavaLiteral"));
    }

    /**
     * The .schema declares the same default as the column's DB DEFAULT, in a JSON string - so the
     * parameter graph carries it escaped for one too, as authored (the value reaches the DDL verbatim
     * by design) and quotes included. It used to be interpolated unescaped, and an authored quote left
     * the whole schema artefact unparseable, so the synchronizer created no table for ANY entity of the
     * project (#7206).
     */
    @Test
    void carriesTheAuthoredDefaultAsAnEscapedJsonLiteralToo() {
        Map<String, Object> quoted = property("Size", "VARCHAR");
        quoted.put("dataDefaultValue", "6\" \\ wide");
        Map<String, Object> status = property("Status", "VARCHAR");
        status.put("dataDefaultValue", "'DRAFT'");
        Map<String, Object> issued = property("Issued", "DATE");
        issued.put("dataDefaultValue", "CURRENT_DATE");
        // The database assigns the generated key, so it carries no Java literal - but the schema still
        // declares whatever was authored on it.
        Map<String, Object> generatedKey = property("Id", "INTEGER");
        generatedKey.put("dataPrimaryKey", "true");
        generatedKey.put("dataAutoIncrement", "true");
        generatedKey.put("dataDefaultValue", "1");
        Map<String, Object> none = property("Name", "VARCHAR");
        ModelParameterProcessor.process(model(entity("Line", "Lines", quoted, status, issued, generatedKey, none)), parameters());

        assertEquals("\"6\\\" \\\\ wide\"", quoted.get("dataDefaultValueJsonLiteral"));
        assertEquals("\"'DRAFT'\"", status.get("dataDefaultValueJsonLiteral"),
                "the SQL quotes are the DDL's, so the schema keeps the value as authored");
        assertEquals("\"CURRENT_DATE\"", issued.get("dataDefaultValueJsonLiteral"));
        assertEquals("\"1\"", generatedKey.get("dataDefaultValueJsonLiteral"));
        assertFalse(none.containsKey("dataDefaultValueJsonLiteral"), "a property with no default must leave the key absent");
    }

    /**
     * The item dialog seeds a new line with the authored default, in the shape the draft holds - and
     * the seed is resolved here rather than assembled in the template, which used to interpolate the
     * value unescaped and make the whole generated register a syntax error on an authored apostrophe
     * (#7207).
     */
    @Test
    void carriesTheAuthoredDefaultAsAnEscapedJavaScriptSeed() {
        Map<String, Object> possessive = property("Copy", "VARCHAR");
        possessive.put("dataDefaultValue", "Owner's copy");
        Map<String, Object> billable = property("Billable", "BOOLEAN");
        billable.put("widgetType", "CHECKBOX");
        billable.put("dataDefaultValue", "true");
        Map<String, Object> rate = property("VatRate", "DECIMAL");
        rate.put("dataDefaultValue", "20");
        ModelParameterProcessor.process(model(entity("Line", "Lines", possessive, billable, rate)), parameters());

        assertEquals("'Owner\\'s copy'", possessive.get("dataDefaultValueJsLiteral"));
        assertEquals("true", billable.get("dataDefaultValueJsLiteral"));
        assertEquals("20", rate.get("dataDefaultValueJsLiteral"));
    }

    /**
     * The defect: one authored default reaches several generated languages, and the SQL-quoted shape
     * was read in the Java String arm only - so an integer column's {@code '20'} seeded 20 in the item
     * dialog and emitted {@code Integer.valueOf("'20'")} in the repository, a NumberFormatException on
     * every create that relied on it (#7293). The two literals are asserted together because agreeing
     * is the whole invariant.
     */
    @Test
    void readsAQuotedNumericDefaultTheSameWayInBothLanguages() {
        Map<String, Object> quantity = property("Quantity", "INTEGER");
        quantity.put("dataDefaultValue", "'20'");
        Map<String, Object> rate = property("VatRate", "DECIMAL");
        rate.put("dataDefaultValue", "'20.00'");
        Map<String, Object> billable = property("Billable", "BOOLEAN");
        billable.put("widgetType", "CHECKBOX");
        billable.put("dataDefaultValue", "'true'");
        ModelParameterProcessor.process(model(entity("Line", "Lines", quantity, rate, billable)), parameters());

        assertEquals("Integer.valueOf(\"20\")", quantity.get("dataDefaultValueJavaLiteral"));
        assertEquals("20", quantity.get("dataDefaultValueJsLiteral"));
        assertEquals("new java.math.BigDecimal(\"20.00\")", rate.get("dataDefaultValueJavaLiteral"));
        assertEquals("20.00", rate.get("dataDefaultValueJsLiteral"));
        assertEquals("Boolean.TRUE", billable.get("dataDefaultValueJavaLiteral"));
        assertEquals("true", billable.get("dataDefaultValueJsLiteral"));
    }

    /**
     * A numeric default the property's own type cannot read is refused while the author is generating,
     * naming the property - it used to compile into an expression that threw on every create.
     */
    @Test
    void refusesANumericDefaultThatIsNotAValueOfItsType() {
        Map<String, Object> quantity = property("Quantity", "INTEGER");
        quantity.put("dataDefaultValue", "8.0");
        Map<String, Object> model = model(entity("Line", "Lines", quantity));

        IllegalArgumentException refusal =
                assertThrows(IllegalArgumentException.class, () -> ModelParameterProcessor.process(model, parameters()));

        assertTrue(refusal.getMessage()
                          .contains("Line.Quantity"),
                "the refusal must name the property, got: " + refusal.getMessage());
    }

    /**
     * The key's presence is what the template reads as "this property has a default to seed", so a
     * property with none must leave it absent rather than null.
     */
    @Test
    void leavesTheJavaScriptSeedAbsentWhereThereIsNothingToSeed() {
        Map<String, Object> none = property("Name", "VARCHAR");
        ModelParameterProcessor.process(model(entity("Invoice", "Invoices", none)), parameters());

        assertFalse(none.containsKey("dataDefaultValueJsLiteral"));
    }

    @Test
    void defaultsTheWidgetLabelFromThePropertyName() {
        Map<String, Object> property = property("TaxEventDate", "DATE");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals("Tax Event Date", property.get("widgetLabel"));
    }

    @Test
    void keepsAnAuthoredWidgetLabel() {
        Map<String, Object> property = property("TaxEventDate", "DATE");
        property.put("widgetLabel", "Tax point");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals("Tax point", property.get("widgetLabel"));
    }

    @Test
    void marksTemporalAndNumericPropertiesForTheirWidgets() {
        Map<String, Object> date = property("Issued", "DATE");
        Map<String, Object> amount = property("Amount", "DECIMAL");
        Map<String, Object> entity = entity("Invoice", "Invoices", date, amount);
        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(Boolean.TRUE, date.get("isDateType"));
        assertEquals(Boolean.TRUE, entity.get("hasDates"));
        assertEquals(Boolean.TRUE, amount.get("isNumberType"));
        assertEquals(Boolean.TRUE, amount.get("isFloatType"));
        assertEquals(Boolean.TRUE, entity.get("hasFloats"));
        assertEquals("### ### ### ##0.00", amount.get("formatPattern"));
    }

    /**
     * A float without an authored pattern shows as many decimals as it stores (#8701), the ones past
     * two only when the value has them (#8878).
     */
    @Test
    void derivesTheFloatDisplayPatternFromTheScale() {
        Map<String, Object> rate = property("Rate", "DECIMAL");
        rate.put("dataScale", "6");
        Map<String, Object> quantity = property("Quantity", "DECIMAL");
        quantity.put("dataScale", 3.0);
        Map<String, Object> amount = property("Amount", "DECIMAL");
        amount.put("dataScale", "2");
        Map<String, Object> whole = property("Whole", "DECIMAL");
        whole.put("dataScale", "0");
        Map<String, Object> tenths = property("Tenths", "DECIMAL");
        tenths.put("dataScale", "1");
        Map<String, Object> authored = property("Price", "DECIMAL");
        authored.put("dataScale", "4");
        authored.put("widgetPattern", "#,##0.0");
        Map<String, Object> unscaled = property("Ratio", "DOUBLE");
        ModelParameterProcessor.process(model(entity("Currency", "Currencies", rate, quantity, amount, whole, tenths, authored, unscaled)),
                parameters());

        assertEquals("### ### ### ##0.00####", rate.get("formatPattern"));
        assertEquals("### ### ### ##0.00#", quantity.get("formatPattern"));
        assertEquals("### ### ### ##0.00", amount.get("formatPattern"));
        assertEquals("### ### ### ##0", whole.get("formatPattern"));
        assertEquals("### ### ### ##0.0", tenths.get("formatPattern"));
        assertEquals("#,##0.0", authored.get("formatPattern"));
        assertEquals("### ### ### ##0.00", unscaled.get("formatPattern"));
    }

    @Test
    void everyDerivedNumberIsADoubleSoTheTemplatesSeeWhatTheyAlwaysSaw() {
        Map<String, Object> property = property("Name", "VARCHAR");
        property.put("dataLength", "40");
        property.put("widgetLength", "20");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals(Double.valueOf(0), property.get("minLength"));
        assertEquals(Double.valueOf(20), property.get("maxLength"));
    }

    @Test
    void buildsTheJavaLookupUrlForARelationRenderedAsADropdown() {
        Map<String, Object> property = property("Author", "INTEGER");
        property.put("widgetType", "DROPDOWN");
        property.put("relationshipEntityName", "Author");
        property.put("relationshipEntityPerspectiveName", "Authors");
        Map<String, Object> entity = entity("Book", "Books", property);
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", Boolean.TRUE);

        ModelParameterProcessor.process(model(entity), parameters);

        assertEquals("/services/java/bookstore/gen/sales_order/api/authors/AuthorController", property.get("widgetDropdownUrl"));
        assertEquals("/services/java/bookstore/gen/sales_order/api/authors/AuthorController", property.get("widgetDropdownControllerUrl"));
        // The application's own assets live under the raw folder name, not the sanitized one.
        assertEquals("/services/web/bookstore/gen/sales-order/index.html", property.get("widgetDropdownAppUrl"));
        assertEquals(Boolean.TRUE, entity.get("hasDropdowns"));
    }

    @Test
    void leavesTheLookupUrlEmptyForAPlainProperty() {
        Map<String, Object> property = property("Name", "VARCHAR");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals("", property.get("widgetDropdownUrl"));
        assertEquals("", property.get("widgetDropdownControllerUrl"));
    }

    /**
     * A perspective key the entity does not carry is left out rather than set to null - the original
     * assigns an absent value, which drops the key from the serialized parameters entirely.
     */
    @Test
    void aPerspectiveOmitsTheKeysTheEntityDoesNotCarry() {
        Map<String, Object> entity = entity("Book", "Books", property("Name", "VARCHAR"));
        entity.put("perspectiveOrder", "100");
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(entity), parameters);

        Map<String, Object> perspective = ModelValues.asMap(ModelValues.asMap(parameters.get("perspectives"))
                                                                       .get("Books"));
        assertEquals("100", perspective.get("order"));
        assertFalse(perspective.containsKey("header"), "an absent perspective header must not become a null one");
        assertFalse(perspective.containsKey("navId"), "an absent navigation id must not become a null one");
        assertEquals(List.of("Book"), perspective.get("views"));
    }

    /**
     * The flag the generated pages gate on: only an entity with a read-scoped property asks its
     * controller which fields the caller may not see, so an application using none of this issues no
     * such request at all.
     */
    @Test
    void flagsOnlyTheEntitiesCarryingAReadScopedProperty() {
        Map<String, Object> restricted = property("DailyRate", "DECIMAL");
        restricted.put("roleRead", "Payroll,Administrator");
        Map<String, Object> scoped = entity("Employee", "People", restricted);
        Map<String, Object> plain = entity("Author", "Authors", property("Name", "VARCHAR"));

        ModelParameterProcessor.process(model(scoped, plain), parameters());

        assertEquals(Boolean.TRUE, scoped.get("hasRestrictedFields"));
        assertFalse(plain.containsKey("hasRestrictedFields"), "an entity with no read-scoped property must not carry the flag");
    }

    @Test
    void collectsTheDefaultRolesOnlyWhereTheModelAsksForThem() {
        Map<String, Object> asking = entity("Book", "Books", property("Name", "VARCHAR"));
        asking.put("generateDefaultRoles", "true");
        asking.put("roleRead", "book-read");
        asking.put("roleWrite", "book-write");
        Map<String, Object> silent = entity("Author", "Authors", property("Name", "VARCHAR"));
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(asking, silent), parameters);

        List<Object> roles = ModelValues.asList(parameters.get("roles"));
        assertEquals(1, roles.size());
        Map<String, Object> role = ModelValues.asMap(roles.get(0));
        assertEquals("Book", role.get("entityName"));
        assertEquals("book-read", role.get("roleRead"));
        assertEquals("book-write", role.get("roleWrite"));
    }

    /**
     * A gate admitting further roles after its own (an intent's {@code .settings}
     * {@code access.extraRoles}) still declares only its own role as the default one - the whole list
     * as one name would publish a role no caller can hold (dirigible #7652).
     */
    @Test
    void aGateAdmittingFurtherRolesDeclaresOnlyItsOwn() {
        Map<String, Object> entity = entity("Book", "Books", property("Name", "VARCHAR"));
        entity.put("generateDefaultRoles", "true");
        entity.put("roleRead", "library.Book.BookReadOnly,Owner,User");
        entity.put("roleWrite", "library.Book.BookFullAccess,Owner,User");
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(entity), parameters);

        Map<String, Object> role = ModelValues.asMap(ModelValues.asList(parameters.get("roles"))
                                                                .get(0));
        assertEquals("library.Book.BookReadOnly", role.get("roleRead"));
        assertEquals("library.Book.BookFullAccess", role.get("roleWrite"));
        assertEquals("library.Book.BookReadOnly,Owner,User", entity.get("roleRead"), "the gate itself keeps every role it admits");
    }

    /**
     * The gate an intent's {@code additive: true} permission produces (dirigible #8852): the convention
     * roles first, then the role added for people, then the deployment's extras. Each gate's first role
     * is the one declared, so the convention pair stays declared and the added role - which the
     * intent's own {@code .roles} declares - is never declared a second time here.
     */
    @Test
    void aConventionGateARoleWasAddedToDeclaresTheConventionRolesOnly() {
        Map<String, Object> entity = entity("LeaveType", "LeaveTypes", property("Name", "VARCHAR"));
        entity.put("generateDefaultRoles", "true");
        entity.put("roleRead", "hr.LeaveType.LeaveTypeReadOnly,hr.LeaveType.LeaveTypeFullAccess,Employee,Owner,User");
        entity.put("roleWrite", "hr.LeaveType.LeaveTypeFullAccess,Owner,User");
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(entity), parameters);

        List<Object> roles = ModelValues.asList(parameters.get("roles"));
        assertEquals(1, roles.size());
        Map<String, Object> role = ModelValues.asMap(roles.get(0));
        assertEquals("hr.LeaveType.LeaveTypeReadOnly", role.get("roleRead"));
        assertEquals("hr.LeaveType.LeaveTypeFullAccess", role.get("roleWrite"));
        assertFalse(role.containsValue("Employee"), "the added role is the intent's to declare: " + role);
    }

    @Test
    void aReportContributesNoWriteRole() {
        Map<String, Object> report = entity("Revenue", "Reports", property("Total", "DECIMAL"));
        report.put("type", "REPORT");
        report.put("generateDefaultRoles", "true");
        report.put("roleRead", "revenue-read");
        report.put("roleWrite", "revenue-write");
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(report), parameters);

        Map<String, Object> role = ModelValues.asMap(ModelValues.asList(parameters.get("roles"))
                                                                .get(0));
        assertEquals("revenue-read", role.get("roleRead"));
        assertNull(role.get("roleWrite"));
    }

    @Test
    void marksTheEntityCarryingAProcessIdentifier() {
        Map<String, Object> entity = entity("Loan", "Loans", property("ProcessId", "VARCHAR"));
        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(Boolean.TRUE, entity.get("hasProcess"));
    }

    @Test
    void splitsTheDeclarativeChecksByTheScopeThatEnforcesThem() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("kind", "exactlyOne");
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("kind", "guard");
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("kind", "itemsMin");
        Map<String, Object> conditional = new LinkedHashMap<>();
        conditional.put("kind", "requiredWhen");
        Map<String, Object> gated = new LinkedHashMap<>();
        gated.put("kind", "requiredWhen");
        gated.put("status", "4");
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Total", "DECIMAL"));
        entity.put("checks", List.of(row, guard, document, conditional, gated));

        ModelParameterProcessor.process(model(entity), parameters());

        // An ungated requiredWhen holds on every user write, so it joins the row checks the REST
        // surfaces enforce; one naming a status is the repository's, like every other gated check.
        assertEquals(2, ModelValues.asList(entity.get("rowChecks"))
                                   .size());
        assertEquals(1, ModelValues.asList(entity.get("guardChecks"))
                                   .size());
        assertEquals(2, ModelValues.asList(entity.get("documentChecks"))
                                   .size());
    }

    @Test
    void aCompareSplitsByItsGateToo() {
        Map<String, Object> ungated = new LinkedHashMap<>();
        ungated.put("kind", "compare");
        Map<String, Object> gated = new LinkedHashMap<>();
        gated.put("kind", "compare");
        gated.put("status", "2");
        Map<String, Object> entity = entity("VacationRequest", "Requests", property("Days", "DECIMAL"));
        entity.put("checks", List.of(ungated, gated));

        ModelParameterProcessor.process(model(entity), parameters());

        // A comparison holds on every user write unless it names the status it is enforced at (#7338):
        // "days > 0 before SUBMITTED" is the repository's, so the draft being filled in is not refused.
        assertEquals(1, ModelValues.asList(entity.get("rowChecks"))
                                   .size());
        assertEquals(1, ModelValues.asList(entity.get("documentChecks"))
                                   .size());
    }

    @Test
    void carriesEveryAuthoredMessageAsAnEscapedJavaLiteralToo() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("kind", "compare");
        row.put("message", "A \"due\" date is never before the invoice date");
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("kind", "guard");
        guard.put("message", "Insufficient balance in C:\\ledger");
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("kind", "itemsMin");
        document.put("message", "An invoice needs at least one \"line\"");
        Map<String, Object> unique = new LinkedHashMap<>();
        unique.put("name", "INVOICE_\"NUMBER\"");
        unique.put("message", "This \"number\" is already registered");
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Total", "DECIMAL"));
        entity.put("checks", List.of(row, guard, document));
        entity.put("uniqueConstraints", List.of(unique));

        ModelParameterProcessor.process(model(entity), parameters());

        // The raw value stays for the surfaces that render it as text; only the Java sites read the
        // twin, whose quote is escaped rather than ending the literal it is written into (#7241).
        assertEquals("A \"due\" date is never before the invoice date", row.get("message"));
        assertEquals("A \\\"due\\\" date is never before the invoice date", row.get("messageJavaLiteral"));
        assertEquals("Insufficient balance in C:\\\\ledger", guard.get("messageJavaLiteral"));
        assertEquals("An invoice needs at least one \\\"line\\\"", document.get("messageJavaLiteral"));
        assertEquals("This \\\"number\\\" is already registered", unique.get("messageJavaLiteral"));
        assertEquals("INVOICE_\\\"NUMBER\\\"", unique.get("nameJavaLiteral"));
    }

    /**
     * The model carries a check's literal and its condition as DATA (#7405); the Java twin is derived
     * HERE, next to the message twin and the default-value twin, so an artefact an author opens in the
     * modeler never holds a java.math.BigDecimal.
     */
    @Test
    void derivesTheJavaTwinsOfACheckSNeutralLiteralAndCondition() {
        Map<String, Object> compare = new LinkedHashMap<>();
        compare.put("kind", "compare");
        compare.put("field", "Days");
        compare.put("op", ">");
        compare.put("value", Map.of("kind", "number", "text", "0"));
        Map<String, Object> forbid = new LinkedHashMap<>();
        forbid.put("kind", "forbidWhen");
        forbid.put("when", List.of(
                Map.of("owner", "hop0", "property", "Status", "equal", true, "type", "integer", "value", "7", "numericKey", false)));
        Map<String, Object> entity = entity("VacationRequest", "VacationRequests", property("Days", "DECIMAL"));
        entity.put("checks", List.of(compare, forbid));

        ModelParameterProcessor.process(model(entity), parameters());

        // The neutral halves stay - they are what a non-Java template reads - and the Java rides
        // alongside them rather than replacing them.
        assertEquals(Map.of("kind", "number", "text", "0"), compare.get("value"));
        assertEquals("new java.math.BigDecimal(\"0\")", compare.get("literalJavaExpression"));
        assertEquals("java.util.Objects.equals((hop0 == null ? null : hop0.Status), 7)", forbid.get("guardJavaExpression"));
    }

    /**
     * A half that does not render is left ABSENT, as the default value literal is: the key's presence
     * is what a template reads.
     */
    @Test
    void leavesACheckSJavaTwinAbsentWhereThereIsNothingToRender() {
        Map<String, Object> compare = new LinkedHashMap<>();
        compare.put("kind", "compare");
        compare.put("field", "Days");
        compare.put("than", "Allowed");
        Map<String, Object> entity = entity("VacationRequest", "VacationRequests", property("Days", "DECIMAL"));
        entity.put("checks", List.of(compare));

        ModelParameterProcessor.process(model(entity), parameters());

        assertFalse(compare.containsKey("literalJavaExpression"));
        assertFalse(compare.containsKey("guardJavaExpression"));
    }

    @Test
    void leavesTheMessageLiteralAbsentWhereNoMessageIsAuthored() {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("kind", "exactlyOne");
        Map<String, Object> unique = new LinkedHashMap<>();
        unique.put("name", "INVOICE_NUMBER");
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Total", "DECIMAL"));
        entity.put("checks", List.of(check));
        entity.put("uniqueConstraints", List.of(unique));

        ModelParameterProcessor.process(model(entity), parameters());

        assertFalse(check.containsKey("messageJavaLiteral"));
        assertFalse(unique.containsKey("messageJavaLiteral"));
        assertEquals("INVOICE_NUMBER", unique.get("nameJavaLiteral"));
    }

    @Test
    void aForbidWhenSplitsByItsGateAndCollectsItsMasterGuard() {
        Map<String, Object> term = new LinkedHashMap<>();
        term.put("property", "Status");
        term.put("equal", Boolean.TRUE);
        term.put("value", "7");
        Map<String, Object> ungated = new LinkedHashMap<>();
        ungated.put("kind", "forbidWhen");
        ungated.put("masterGuard", List.of(term));
        Map<String, Object> gated = new LinkedHashMap<>();
        gated.put("kind", "forbidWhen");
        gated.put("status", "7");
        Map<String, Object> entity = entity("SalesInvoiceCustomerPayment", "Payments", property("Amount", "DECIMAL"));
        entity.put("checks", List.of(ungated, gated));

        ModelParameterProcessor.process(model(entity), parameters());

        // Like requiredWhen, an ungated forbidWhen holds on every user write (row checks) and a gated one
        // is the repository's business.
        assertEquals(1, ModelValues.asList(entity.get("rowChecks"))
                                   .size());
        assertEquals(1, ModelValues.asList(entity.get("documentChecks"))
                                   .size());
        // Only the one whose condition reads the composition master carries a UI guard the detail-register
        // template emits so the master-detail panel hides the child's Add/edit/delete affordance.
        List<Object> guards = ModelValues.asList(entity.get("forbidWhenGuards"));
        assertEquals(1, guards.size());
        assertEquals("Status", ModelValues.asMaps(ModelValues.asMap(guards.get(0))
                                                             .get("terms"))
                                          .get(0)
                                          .get("property"));
        assertNull(ModelValues.asMap(guards.get(0))
                              .get("verbs"),
                "an unscoped forbidWhen hides all three affordances");
        // ...and BOTH reach the delete list, whatever the gate says about the write half (#7372): a
        // delete is nobody's transition, so there is no repository-side write for a gated check to sit
        // on, and the removal of a guarded row is the largest of the three changes the panel hides.
        assertEquals(2, ModelValues.asList(entity.get("deleteChecks"))
                                   .size());
    }

    /**
     * A forbidWhen scoped by {@code verbs:} reaches only the verbs it names (#7710): "no new allocation
     * onto a PAID invoice" ({@code [create, update]}) stays off the delete verb and its UI guard says
     * so, and a {@code [delete]}-only rule stays out of validate() and the repository.
     */
    @Test
    void aForbidWhenScopedByVerbsReachesOnlyThoseVerbs() {
        Map<String, Object> term = new LinkedHashMap<>();
        term.put("property", "Status");
        term.put("equal", Boolean.TRUE);
        term.put("value", "7");
        Map<String, Object> writesOnly = new LinkedHashMap<>();
        writesOnly.put("kind", "forbidWhen");
        writesOnly.put("verbs", List.of("create", "update"));
        writesOnly.put("masterGuard", List.of(term));
        Map<String, Object> gatedWritesOnly = new LinkedHashMap<>();
        gatedWritesOnly.put("kind", "forbidWhen");
        gatedWritesOnly.put("status", "7");
        gatedWritesOnly.put("verbs", List.of("create", "update"));
        Map<String, Object> deleteOnly = new LinkedHashMap<>();
        deleteOnly.put("kind", "forbidWhen");
        deleteOnly.put("verbs", List.of("delete"));
        Map<String, Object> entity = entity("SalesInvoiceCustomerPayment", "Payments", property("Amount", "DECIMAL"));
        entity.put("checks", List.of(writesOnly, gatedWritesOnly, deleteOnly));

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(List.of(writesOnly), ModelValues.asList(entity.get("rowChecks")));
        assertEquals(List.of(gatedWritesOnly), ModelValues.asList(entity.get("documentChecks")));
        assertEquals(List.of(deleteOnly), ModelValues.asList(entity.get("deleteChecks")));
        List<Object> guards = ModelValues.asList(entity.get("forbidWhenGuards"));
        assertEquals(1, guards.size());
        assertEquals(List.of("create", "update"), ModelValues.asMap(guards.get(0))
                                                             .get("verbs"));
    }

    /**
     * A check kind that is about the VALUES a write carries has nothing to say about a delete, so only
     * forbidWhen lands in the delete list - an unguarded entity generates byte-identically (#7372).
     */
    @Test
    void noOtherCheckKindReachesTheDeleteList() {
        Map<String, Object> exactlyOne = new LinkedHashMap<>();
        exactlyOne.put("kind", "exactlyOne");
        Map<String, Object> required = new LinkedHashMap<>();
        required.put("kind", "requiredWhen");
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("kind", "itemsMin");
        items.put("status", "2");
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Total", "DECIMAL"));
        entity.put("checks", List.of(exactlyOne, required, items));

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(0, ModelValues.asList(entity.get("deleteChecks"))
                                   .size());
    }

    /**
     * An entity whose own delete is refused - a forbidWhen over the delete, a status lock - is flagged
     * so a cascade asks it first; an entity with nothing to refuse is not (#8114).
     */
    @Test
    void aRefusedDeleteIsFlaggedForTheCascades() {
        Map<String, Object> forbid = new LinkedHashMap<>();
        forbid.put("kind", "forbidWhen");
        forbid.put("verbs", List.of("delete"));
        Map<String, Object> guarded = entity("Note", "Notes", property("Text", "VARCHAR"));
        guarded.put("checks", List.of(forbid));
        Map<String, Object> frozen = entity("Payout", "Payouts", property("Amount", "DECIMAL"));
        frozen.put("immutableStatusProperty", "Status");
        Map<String, Object> plain = entity("Tag", "Tags", property("Label", "VARCHAR"));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", Boolean.TRUE);

        ModelParameterProcessor.process(model(guarded, frozen, plain), parameters);

        assertEquals(Boolean.TRUE, guarded.get("hasDeleteRefusals"));
        assertEquals(Boolean.TRUE, frozen.get("hasDeleteRefusals"));
        assertNull(plain.get("hasDeleteRefusals"));
    }

    /**
     * A warning (#7466) is asked of the person saving and refuses nothing, so it reaches the
     * repository's {@code warnings()} list alone - not {@code validate()}, not the delete verb, not the
     * master-detail guard - whatever its kind; its code gets the escaped twin the Java sites read.
     */
    @Test
    void aWarningReachesOnlyTheWarningList() {
        Map<String, Object> forbid = new LinkedHashMap<>();
        forbid.put("kind", "forbidWhen");
        forbid.put("severity", "warn");
        forbid.put("code", "Invoice.forbidWhen.0");
        forbid.put("message", "The \"invoice\" is issued");
        Map<String, Object> duplicate = new LinkedHashMap<>();
        duplicate.put("kind", "duplicate");
        duplicate.put("severity", "warn");
        duplicate.put("code", "Invoice.duplicate.1");
        Map<String, Object> refusing = new LinkedHashMap<>();
        refusing.put("kind", "exactlyOne");
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Total", "DECIMAL"));
        entity.put("checks", List.of(forbid, duplicate, refusing));

        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> warnings = ModelValues.asMaps(entity.get("warningChecks"));
        assertEquals(2, warnings.size());
        assertEquals("Invoice.forbidWhen.0", warnings.get(0)
                                                     .get("codeJavaLiteral"));
        assertEquals("The \\\"invoice\\\" is issued", warnings.get(0)
                                                              .get("messageJavaLiteral"));
        assertEquals(1, ModelValues.asList(entity.get("rowChecks"))
                                   .size(),
                "only the refusing check is validate()'s");
        assertEquals(0, ModelValues.asList(entity.get("deleteChecks"))
                                   .size());
        assertEquals(0, ModelValues.asList(entity.get("forbidWhenGuards"))
                                   .size());
    }

    /**
     * A warning gated on a status (#9050) is asked by the create-from button writing that status, so it
     * is kept apart from the warnings the controllers ask on a save - and refuses nothing.
     */
    @Test
    void aGatedWarningIsNotAskedOnASave() {
        Map<String, Object> onSave = new LinkedHashMap<>();
        onSave.put("kind", "exactlyOne");
        onSave.put("severity", "warn");
        onSave.put("code", "Month.exactlyOne.0");
        Map<String, Object> gated = new LinkedHashMap<>();
        gated.put("kind", "compare");
        gated.put("severity", "warn");
        gated.put("code", "Month.compare.1");
        gated.put("status", "2");
        gated.put("statusProperty", "Status");
        Map<String, Object> entity = entity("Month", "Months", property("Total", "DECIMAL"));
        entity.put("checks", List.of(onSave, gated));

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(1, ModelValues.asList(entity.get("warningChecks"))
                                   .size());
        List<Map<String, Object>> gatedWarnings = ModelValues.asMaps(entity.get("gatedWarningChecks"));
        assertEquals(1, gatedWarnings.size());
        assertEquals("Month.compare.1", gatedWarnings.get(0)
                                                     .get("codeJavaLiteral"));
        assertEquals(0, ModelValues.asList(entity.get("documentChecks"))
                                   .size());
        assertEquals(0, ModelValues.asList(entity.get("rowChecks"))
                                   .size());
    }

    /**
     * A gated duplicate (#7750) refuses the move into its status, so it is the repository's document
     * check, beside the ungated warning on the same values - never a warning itself.
     */
    @Test
    void aGatedDuplicateIsADocumentCheckNotAWarning() {
        Map<String, Object> warning = new LinkedHashMap<>();
        warning.put("kind", "duplicate");
        warning.put("severity", "warn");
        warning.put("code", "Bill.duplicate.0");
        Map<String, Object> gated = new LinkedHashMap<>();
        gated.put("kind", "duplicate");
        gated.put("status", "2");
        gated.put("statusProperty", "Status");
        gated.put("among", List.of("2", "3"));
        Map<String, Object> entity = entity("Bill", "Bills", property("Total", "DECIMAL"));
        entity.put("checks", List.of(warning, gated));

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(1, ModelValues.asList(entity.get("warningChecks"))
                                   .size());
        List<Map<String, Object>> documentChecks = ModelValues.asMaps(entity.get("documentChecks"));
        assertEquals(1, documentChecks.size());
        assertEquals(List.of("2", "3"), documentChecks.get(0)
                                                      .get("among"));
        assertEquals(0, ModelValues.asList(entity.get("rowChecks"))
                                   .size());
    }

    /** #9195: a duplicate's excepted values become Java string literal bodies, escaped. */
    @Test
    void aDuplicatesExceptedValuesAreEscapedForJava() {
        Map<String, Object> warning = new LinkedHashMap<>();
        warning.put("kind", "duplicate");
        warning.put("severity", "warn");
        warning.put("code", "Customer.duplicate.0");
        warning.put("fields", List.of("VatNumber"));
        warning.put("except", List.of("999999999999999", "n\\a \"none\""));
        Map<String, Object> entity = entity("Customer", "Customers", property("VatNumber", "VARCHAR"));
        entity.put("checks", List.of(warning));

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(List.of("999999999999999", "n\\\\a \\\"none\\\""), ModelValues.asMaps(entity.get("warningChecks"))
                                                                                   .get(0)
                                                                                   .get("exceptJavaLiterals"));
    }

    @Test
    void resolvesTheHopsAConditionalRequirementReadsItsValueThrough() {
        Map<String, Object> hop = new LinkedHashMap<>();
        hop.put("local", "hop0");
        hop.put("sourceExpression", "entity.Customer");
        hop.put("entity", "Customer");
        hop.put("perspective", "Customers");
        hop.put("crossModel", Boolean.TRUE);
        hop.put("targetModel", "base-customers");
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("kind", "requiredWhen");
        check.put("pathLoads", List.of(hop));
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Total", "DECIMAL"));
        entity.put("checks", List.of(check));

        ModelParameterProcessor.process(model(entity), parameters());

        Map<String, Object> resolved = ModelValues.asMaps(ModelValues.asMaps(entity.get("rowChecks"))
                                                                     .get(0)
                                                                     .get("pathLoads"))
                                                  .get(0);
        assertEquals("gen.base_customers.data.customers.CustomerEntity", resolved.get("entityClass"));
        assertEquals("gen.base_customers.data.customers.CustomerRepository", resolved.get("repositoryClass"));
    }

    @Test
    void resolvesAProjectionOwnerFromEitherReferenceForm() {
        Map<String, Object> foreignKey = property("Currency", "INTEGER");
        foreignKey.put("relationshipEntityName", "Currency");
        Map<String, Object> child = entity("InvoiceItem", "Invoices", foreignKey);
        Map<String, Object> projection = entity("Currency", "Currencies", property("Code", "VARCHAR"));
        projection.put("type", "PROJECTION");
        projection.put("projectionReferencedModel", "/codbex-currencies/currencies.model");
        ModelParameterProcessor.process(model(child, projection), parameters());

        Map<String, Object> referenced = ModelValues.asMap(ModelValues.asList(child.get("referencedProjections"))
                                                                      .get(0));
        assertEquals("codbex-currencies", referenced.get("project"));
        assertEquals("currencies", referenced.get("genFolderName"));
    }

    /**
     * whenTargetDeleted (#7547): every relation carrying a rule learns the target's generated entity
     * class - the package its repository class is resolved into, the owner model's for a cross-model
     * target - and the entity is flagged, so its repository contributes the rule the target's delete
     * applies. A relation carrying no rule (a hand-authored {@code .model} without the key) still
     * learns the class, which its writes check the reference against (#8100).
     */
    @Test
    void aTargetDeleteRuleResolvesTheTargetsEntityClass() {
        Map<String, Object> employee = property("Employee", "INTEGER");
        employee.put("relationshipEntityName", "Employee");
        employee.put("relationshipEntityPerspectiveName", "Employees");
        employee.put("widgetType", "DROPDOWN");
        employee.put("whenTargetDeleted", "restrict");
        Map<String, Object> category = property("Category", "INTEGER");
        category.put("relationshipEntityName", "ExpenseCategory");
        category.put("relationshipEntityPerspectiveName", "Claims");
        category.put("widgetType", "DROPDOWN");
        category.put("whenTargetDeleted", "cascade");
        Map<String, Object> approver = property("Approver", "INTEGER");
        approver.put("relationshipEntityName", "Employee");
        approver.put("relationshipEntityPerspectiveName", "Employees");
        approver.put("widgetType", "DROPDOWN");
        Map<String, Object> claim = entity("ExpenseClaim", "Claims", property("Id", "INTEGER"), employee, category, approver);
        Map<String, Object> projection = entity("Employee", "Employees", property("Name", "VARCHAR"));
        projection.put("type", "PROJECTION");
        projection.put("projectionReferencedModel", "/hr-app/hr.model");

        ModelParameterProcessor.process(model(claim, projection), javaParameters());

        assertEquals("gen.hr.data.employees.EmployeeEntity", employee.get("targetEntityClass"),
                "a cross-model target resolves to its owner");
        assertEquals("gen.sales_order.data.claims.ExpenseCategoryEntity", category.get("targetEntityClass"));
        assertEquals(Boolean.TRUE, claim.get("hasTargetDeleteRules"));
        assertEquals("gen.hr.data.employees.EmployeeEntity", approver.get("targetEntityClass"));
    }

    /**
     * A to-one is checked on write (#8100) whether or not it declares a delete rule - except a
     * {@code keep}, whose reference outlives its target by declaration: a reversal posts the storno of
     * a deleted source naming the source it reverses, so it is held to neither the check nor a rule.
     */
    @Test
    void everyToOneButAKeepIsCheckedOnWrite() {
        Map<String, Object> manager = property("Manager", "INTEGER");
        manager.put("relationshipEntityName", "Employee");
        manager.put("relationshipEntityPerspectiveName", "Employees");
        manager.put("widgetType", "DROPDOWN");
        Map<String, Object> payment = property("Payment", "INTEGER");
        payment.put("relationshipEntityName", "Payment");
        payment.put("relationshipEntityPerspectiveName", "Payments");
        payment.put("widgetType", "DROPDOWN");
        payment.put("whenTargetDeleted", "keep");
        Map<String, Object> employee = entity("Employee", "Employees", property("Id", "INTEGER"), manager, payment);

        ModelParameterProcessor.process(model(employee), javaParameters());

        assertEquals("gen.sales_order.data.employees.EmployeeEntity", manager.get("targetEntityClass"));
        assertEquals(Boolean.TRUE, employee.get("hasReferenceChecks"));
        assertNull(payment.get("targetEntityClass"), "a keep reference is not checked against its target");
        assertNull(employee.get("hasTargetDeleteRules"), "neither relation contributes a delete rule");
    }

    /**
     * The cross-model parent of a junction's {@code checks: agree} (#7701): the check names the
     * junction's foreign key and the parent's relied-on property, and this pass resolves the parent's
     * generated entity class in its OWNER model's package - what the parent's repository names itself
     * by when it asks every {@code TargetAgreementRule} - plus the check's catalog key and message. A
     * warning contributes nothing, and a foreign key that resolved no repository is dropped.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aCrossModelAgreeParentResolvesToATargetAgreementRule() {
        Map<String, Object> payment = property("CustomerPayment", "INTEGER");
        payment.put("relationshipEntityName", "CustomerPayment");
        payment.put("relationshipEntityPerspectiveName", "CustomerPayment");
        payment.put("widgetType", "DROPDOWN");
        Map<String, Object> refusing = new LinkedHashMap<>();
        refusing.put("kind", "agree");
        refusing.put("message", "The \"customer\" must match the invoice's");
        refusing.put("crossModelParents", new java.util.ArrayList<>(List.of(Map.of("fkProperty", "CustomerPayment", "property", "Customer"),
                Map.of("fkProperty", "Ghost", "property", "Customer"))));
        Map<String, Object> warning = new LinkedHashMap<>(refusing);
        warning.put("severity", "warn");
        Map<String, Object> allocation = entity("InvoicePayment", "allocations", property("Id", "INTEGER"), payment);
        allocation.put("checks", new java.util.ArrayList<>(List.of(refusing, warning)));
        Map<String, Object> projection = entity("CustomerPayment", "CustomerPayment", property("Amount", "DECIMAL"));
        projection.put("type", "PROJECTION");
        projection.put("projectionReferencedModel", "/customer-payments/payments.model");

        ModelParameterProcessor.process(model(allocation, projection), javaParameters());

        List<Map<String, Object>> rules = (List<Map<String, Object>>) allocation.get("targetAgreementRules");
        assertEquals(1, rules.size(), "the warning and the unresolved foreign key must contribute nothing: " + rules);
        assertEquals("gen.payments.data.customerpayment.CustomerPaymentEntity", rules.get(0)
                                                                                     .get("targetEntityClass"));
        assertEquals("CustomerPayment", rules.get(0)
                                             .get("fkProperty"));
        assertEquals("Customer", rules.get(0)
                                      .get("property"));
        // the junction check's own catalog entry, the one its own write is refused with (#9359)
        String messageArgs = (String) rules.get(0)
                                           .get("messageArgsJava");
        assertTrue(messageArgs.endsWith("checks.InvoicePayment_agree_0\", \"The \\\"customer\\\" must match the invoice's\""), messageArgs);
        assertEquals(Boolean.TRUE, allocation.get("hasTargetAgreementRules"));
    }

    @Test
    void resolvesAProjectionOwnerFromTheOlderThreeSegmentReferenceToo() {
        Map<String, Object> foreignKey = property("Currency", "INTEGER");
        foreignKey.put("relationshipEntityName", "Currency");
        Map<String, Object> child = entity("InvoiceItem", "Invoices", foreignKey);
        Map<String, Object> projection = entity("Currency", "Currencies", property("Code", "VARCHAR"));
        projection.put("type", "PROJECTION");
        projection.put("projectionReferencedModel", "/workspace/codbex-currencies/currencies.model");
        ModelParameterProcessor.process(model(child, projection), parameters());

        Map<String, Object> referenced = ModelValues.asMap(ModelValues.asList(child.get("referencedProjections"))
                                                                      .get(0));
        assertEquals("codbex-currencies", referenced.get("project"));
        assertEquals("currencies", referenced.get("genFolderName"));
    }

    @Test
    void sanitizesTheGenerationFolderAndThePerspectiveIntoJavaIdentifiers() {
        Map<String, Object> entity = entity("Book", "Sales Orders", property("Name", "VARCHAR"));
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(entity), parameters);

        assertEquals("sales_order", parameters.get("javaGenFolderName"));
        assertEquals("sales_orders", entity.get("javaPerspectiveName"));
    }

    @Test
    void normalizesTheTablePrefixWithItsSeparator() {
        Map<String, Object> parameters = parameters();
        parameters.put("tablePrefix", "CODBEX");

        ModelParameterProcessor.process(model(entity("Book", "Books", property("Name", "VARCHAR"))), parameters);

        assertEquals("CODBEX_", parameters.get("tablePrefix"));
    }

    @Test
    void recordsThePrimaryKeys() {
        Map<String, Object> first = property("Id", "INTEGER");
        first.put("dataPrimaryKey", "true");
        Map<String, Object> second = property("Version", "INTEGER");
        second.put("dataPrimaryKey", "true");
        Map<String, Object> entity = entity("Book", "Books", first, second);

        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(List.of("Id", "Version"), entity.get("primaryKeys"));
        assertEquals("Id, Version", entity.get("primaryKeysString"));
    }

    @Test
    void preRendersAnInputPatternForBothATemplateLanguageAndJava() {
        Map<String, Object> property = property("Code", "VARCHAR");
        property.put("widgetPattern", "^\\d{3}\\.\\d{2}$");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals("'^\\\\d{3}\\\\.\\\\d{2}$'", property.get("widgetPatternJs"));
        assertEquals("^\\\\d{3}\\\\.\\\\d{2}$", property.get("widgetPatternJava"));
    }

    /**
     * A field's {@code normalize:} (#7726): the strip set as a Java string body, the whole step as a JS
     * function that is safe verbatim inside a double-quoted HTML attribute, and the entity flagged.
     */
    @Test
    void preRendersANormalizeStepForJavaAndTheForm() {
        Map<String, Object> iban = property("Iban", "VARCHAR");
        iban.put("normalizeTrim", "true");
        iban.put("normalizeStrip", " \"'\\<&");
        iban.put("normalizeCase", "upper");
        Map<String, Object> label = property("Label", "VARCHAR");
        Map<String, Object> entity = entity("Account", "Accounts", iban, label);
        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(" \\\"'\\\\<&", iban.get("normalizeStripJava"));
        String js = (String) iban.get("normalizeJs");
        assertEquals("((v) => typeof v === 'string' ? v.trim().split('').filter((c) => !' \\u0022\\u0027\\u005c\\u003c\\u0026'.includes(c))"
                + ".join('').toUpperCase() : v)", js);
        assertFalse(js.contains("\"") || js.contains("&") || js.contains("<"), "the function must survive an HTML attribute: " + js);
        assertNull(label.get("normalizeJs"), "a property without normalize gets no function");
        assertTrue(Boolean.TRUE.equals(entity.get("hasNormalize")));
    }

    /**
     * {@code normalize: [phone: {default: "+359"}]} (#8920): the dial prefix as a Java string body, and
     * the form's function rewrites {@code 00} to {@code +} before a national {@code 0}, after the
     * strip.
     */
    @Test
    void preRendersAPhoneDialPrefixForJavaAndTheForm() {
        Map<String, Object> mobile = property("Mobile", "VARCHAR");
        mobile.put("normalizeStrip", " -");
        mobile.put("normalizePhone", "+359");
        Map<String, Object> entity = entity("Contact", "Contacts", mobile);
        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals("+359", mobile.get("normalizePhoneJava"));
        assertEquals("((v) => typeof v === 'string' ? v.split('').filter((c) => !' -'.includes(c)).join('')"
                + ".replace(/^00/, '+').replace(/^0/, '+359') : v)", mobile.get("normalizeJs"));
        assertTrue(Boolean.TRUE.equals(entity.get("hasNormalize")));
    }

    /**
     * {@code normalize: emptyToNull} alone (#8492) is a server step: the entity's normalize is
     * generated, the form gets no function (it already sends an emptied field as null).
     */
    @Test
    void anEmptyToNullAloneFlagsTheEntityButRendersNoFormFunction() {
        Map<String, Object> vat = property("VatNumber", "VARCHAR");
        vat.put("normalizeEmptyToNull", "true");
        Map<String, Object> entity = entity("Company", "Companies", vat);
        ModelParameterProcessor.process(model(entity), parameters());

        assertTrue(Boolean.TRUE.equals(entity.get("hasNormalize")));
        assertNull(vat.get("normalizeJs"));
    }

    @Test
    void anEntityWithoutNormalizeIsNotFlagged() {
        Map<String, Object> entity = entity("Book", "Books", property("Code", "VARCHAR"));
        ModelParameterProcessor.process(model(entity), parameters());

        assertNull(entity.get("hasNormalize"));
    }

    /**
     * A tree edge (#7988) hands the repository its refusal through the catalog, the authored message as
     * the default-language text; the en-US catalog carries it under {@code <Entity>_tree_<Edge>}.
     */
    @Test
    @SuppressWarnings("unchecked")
    void collectsATreeEdgeWithItsRefusal() {
        Map<String, Object> parent = property("Parent", "INTEGER");
        parent.put("treeEdge", "true");
        parent.put("treeEdgeMessage", "A task cannot sit under itself");
        Map<String, Object> task = entity("Task", "Tasks", property("Id", "INTEGER"), property("Name", "VARCHAR"), parent);
        Map<String, Object> model = model(task);
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "projects.model");

        ModelParameterProcessor.process(model, parameters);

        assertEquals(Boolean.TRUE, task.get("hasTreeEdges"));
        List<Map<String, Object>> edges = (List<Map<String, Object>>) task.get("treeEdges");
        assertEquals(1, edges.size());
        assertEquals("Parent", edges.get(0)
                                    .get("name"));
        assertEquals("\"bookstore:projects-model.checks.Task_tree_Parent\", \"A task cannot sit under itself\"", edges.get(0)
                                                                                                                      .get("messageArgsJava"));
        assertEquals("A task cannot sit under itself", ModelTranslations.checkMessages(model)
                                                                        .get("Task_tree_Parent"));
    }

    /**
     * A {@code hierarchy:} edge is a tree edge even in a model generated before the flag existed: it
     * keeps the cycle guard its controllers used to carry, now in the repository - and it no longer
     * needs the controllers' reference validator for it.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aHierarchyEdgeIsATreeEdgeWithoutTheFlag() {
        Map<String, Object> entity = entity("Category", "Categories", property("Id", "INTEGER"), property("Parent", "INTEGER"));
        entity.put("hierarchyProperty", "Parent");
        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> edges = (List<Map<String, Object>>) entity.get("treeEdges");
        assertEquals(1, edges.size());
        assertTrue(((String) edges.get(0)
                                  .get("messageArgsJava")).contains("'Parent' cannot be this Category itself or one of its descendants"));
        assertNull(entity.get("hasReferenceValidations"));
    }

    @Test
    void anEntityWithoutATreeHasNoTreeEdges() {
        Map<String, Object> entity = entity("Book", "Books", property("Id", "INTEGER"), property("Name", "VARCHAR"));
        ModelParameterProcessor.process(model(entity), parameters());

        assertEquals(List.of(), entity.get("treeEdges"));
        assertEquals(Boolean.FALSE, entity.get("hasTreeEdges"));
    }

    /**
     * The line of a locked document must inherit the lock: its writes recompute the master's totals, so
     * leaving the child unguarded leaves the master's own guard with an open back door.
     */
    @Test
    void aCompositionChildInheritsItsMastersStatusLock() {
        Map<String, Object> master = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        master.put("immutableStatusProperty", "Status");
        master.put("immutableStatusValues", "2,3");
        Map<String, Object> child = entity("InvoiceItem", "Invoices", compositionTo("Invoice", "Invoices"));

        ModelParameterProcessor.process(model(master, child), javaParameters());

        Map<String, Object> lock = masterLock(child);
        assertEquals("Invoice", lock.get("fkProperty"));
        assertEquals("Invoice", lock.get("entity"));
        assertEquals("gen.sales_order.data.invoices.InvoiceEntity", lock.get("entityClass"));
        assertEquals("gen.sales_order.data.invoices.InvoiceRepository", lock.get("repositoryClass"));
        assertEquals("Status", lock.get("statusProperty"));
        assertEquals("2,3", lock.get("statusValues"));
        assertEquals(Boolean.FALSE, lock.get("always"));
    }

    /**
     * The master filter of the generated list is bound with the FK's own Java class, so a non-numeric
     * value is a 400 from the controller invoker instead of a 500 out of Hibernate (dirigible #8237).
     */
    @Test
    void aCompositionChildCarriesItsMasterFilterJavaClass() {
        Map<String, Object> master = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        Map<String, Object> child = entity("InvoiceItem", "Invoices", compositionTo("Invoice", "Invoices"));

        ModelParameterProcessor.process(model(master, child), javaParameters());

        assertEquals("Invoice", child.get("masterEntityId"));
        assertEquals("Integer", child.get("masterEntityIdJavaClass"));
    }

    @Test
    void aCompositionChildInheritsAnAppendOnlyMaster() {
        Map<String, Object> master = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        master.put("immutableAlways", "true");
        Map<String, Object> child = entity("InvoiceItem", "Invoices", compositionTo("Invoice", "Invoices"));

        ModelParameterProcessor.process(model(master, child), javaParameters());

        assertEquals(Boolean.TRUE, masterLock(child).get("always"));
    }

    /**
     * The deliberate post-lock collection (intent {@code locksWithMaster: false}) - money keeps
     * arriving against an issued invoice long after its content is frozen.
     */
    @Test
    void aChildOptedOutOfTheLockCarriesNoGuard() {
        Map<String, Object> master = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        master.put("immutableStatusProperty", "Status");
        master.put("immutableStatusValues", "2");
        Map<String, Object> child = entity("InvoicePayment", "Invoices", compositionTo("Invoice", "Invoices"));
        child.put("locksWithMaster", "false");

        ModelParameterProcessor.process(model(master, child), javaParameters());

        assertNull(child.get("masterLock"));
    }

    /**
     * The parent side of a junction's {@code checks: agree} (#7589): the guard carries facts only and
     * this pass resolves the junction's repository FQN and the message's catalog entry (#8775) - a
     * quoted field name in the message must not end the literal it is written into. A guard naming a
     * junction that was not generated is dropped.
     */
    @Test
    void anAgreeGuardResolvesToTheJunctionsRepositoryAndItsMessageToACatalogEntry() {
        Map<String, Object> payment = entity("CustomerPayment", "payments", property("Id", "INTEGER"));
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("referencingEntity", "InvoicePayment");
        guard.put("fkProperty", "CustomerPayment");
        guard.put("property", "Customer");
        guard.put("message", "The \"customer\" must match the invoice's");
        Map<String, Object> ghost = new LinkedHashMap<>(guard);
        ghost.put("referencingEntity", "Ghost");
        payment.put("agreeGuards", new java.util.ArrayList<>(List.of(guard, ghost)));
        Map<String, Object> allocation = entity("InvoicePayment", "allocations", property("Id", "INTEGER"));

        ModelParameterProcessor.process(model(payment, allocation), javaParameters());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> guards = (List<Map<String, Object>>) payment.get("agreeGuards");
        assertEquals(1, guards.size(), "the guard naming an ungenerated junction must be dropped: " + guards);
        assertEquals("gen.sales_order.data.allocations.InvoicePaymentRepository", guards.get(0)
                                                                                        .get("repositoryClass"));
        assertEquals(
                "\"checks.CustomerPayment_agreeGuard_InvoicePayment_CustomerPayment\", \"The \\\"customer\\\" must match the invoice's\"",
                guards.get(0)
                      .get("messageArgsJava"));
    }

    /**
     * Date-based immutability (intent {@code immutableInPeriod:}): the guarded entity names the
     * register and its own date, the register carries its bounds and closed statuses, and only this
     * pass knows both plus the package each one is generated into.
     */
    @Test
    void aGuardedEntityJoinsItsPeriodRegister() {
        Map<String, Object> register = entity("AccountingPeriod", "Periods", property("Id", "INTEGER"));
        register.put("periodStartProperty", "StartDate");
        register.put("periodEndProperty", "EndDate");
        register.put("periodStatusProperty", "Status");
        register.put("periodClosedValues", "2");
        Map<String, Object> entry = entity("JournalEntry", "Ledger", property("EntryDate", "DATE"));
        entry.put("periodLockEntity", "AccountingPeriod");
        entry.put("periodLockDateProperty", "EntryDate");

        ModelParameterProcessor.process(model(register, entry), javaParameters());

        Map<String, Object> lock = (Map<String, Object>) entry.get("periodLock");
        assertEquals("EntryDate", lock.get("dateProperty"));
        assertEquals("java.time.LocalDate", lock.get("dateJavaClass"));
        assertEquals("AccountingPeriod", lock.get("entity"));
        assertEquals("gen.sales_order.data.periods.AccountingPeriodEntity", lock.get("entityClass"));
        assertEquals("gen.sales_order.data.periods.AccountingPeriodRepository", lock.get("repositoryClass"));
        assertEquals("StartDate", lock.get("startProperty"));
        assertEquals("EndDate", lock.get("endProperty"));
        assertEquals("Status", lock.get("statusProperty"));
        assertEquals("2", lock.get("closedValues"));
        // The register itself is not guarded by anything - closing a period is a write to the register.
        assertNull(register.get("periodLock"));
    }

    /**
     * A register of ANOTHER model (#8687): nothing of it is local - not even a same-named entity of
     * this model is taken for it - so the lock carries the owner's generated folder and the register's
     * name, which the templates ask {@code PeriodRegisters} with at runtime.
     */
    @Test
    void aGuardedEntityLockedByAnotherModelsRegisterCarriesItsOwner() {
        Map<String, Object> decoy = entity("FiscalPeriod", "Periods", property("Id", "INTEGER"));
        decoy.put("periodStartProperty", "StartDate");
        decoy.put("periodEndProperty", "EndDate");
        decoy.put("periodStatusProperty", "Status");
        decoy.put("periodClosedValues", "2");
        Map<String, Object> order = entity("CashOrder", "CashOrders", property("Date", "DATE"));
        order.put("periodLockEntity", "FiscalPeriod");
        order.put("periodLockDateProperty", "Date");
        order.put("periodLockModel", "journal-entries");

        ModelParameterProcessor.process(model(decoy, order), javaParameters());

        Map<String, Object> lock = (Map<String, Object>) order.get("periodLock");
        assertEquals("Date", lock.get("dateProperty"));
        assertEquals("java.time.LocalDate", lock.get("dateJavaClass"));
        assertEquals("FiscalPeriod", lock.get("entity"));
        assertEquals("journal_entries", lock.get("foreignModel"));
        assertNull(lock.get("entityClass"), "a foreign register is never addressed by a generated type");
        assertNull(lock.get("repositoryClass"));
    }

    /**
     * A line's writes recompute its master's totals, so a document dated in a closed period freezes its
     * lines with it - the same argument that made the status lock reach the children.
     */
    @Test
    void aCompositionChildInheritsItsMastersPeriodLock() {
        Map<String, Object> register = entity("AccountingPeriod", "Periods", property("Id", "INTEGER"));
        register.put("periodStartProperty", "StartDate");
        register.put("periodEndProperty", "EndDate");
        register.put("periodStatusProperty", "Status");
        register.put("periodClosedValues", "2");
        Map<String, Object> master = entity("Invoice", "Invoices", property("IssueDate", "DATE"));
        master.put("periodLockEntity", "AccountingPeriod");
        master.put("periodLockDateProperty", "IssueDate");
        Map<String, Object> child = entity("InvoiceItem", "Invoices", compositionTo("Invoice", "Invoices"));

        ModelParameterProcessor.process(model(register, master, child), javaParameters());

        Map<String, Object> lock = masterLock(child);
        // A master locked only by its period carries no status half at all - the guard's status branch
        // keys on exactly that, rather than on a flag that would have to be kept in step with it.
        assertEquals(Boolean.FALSE, lock.get("always"));
        assertNull(lock.get("statusProperty"));
        Map<String, Object> period = (Map<String, Object>) lock.get("period");
        assertEquals("IssueDate", period.get("dateProperty"));
        assertEquals("gen.sales_order.data.periods.AccountingPeriodRepository", period.get("repositoryClass"));
    }

    @Test
    void aChildOfAnUnlockedMasterCarriesNoGuard() {
        Map<String, Object> master = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        Map<String, Object> child = entity("InvoiceItem", "Invoices", compositionTo("Invoice", "Invoices"));

        ModelParameterProcessor.process(model(master, child), javaParameters());

        assertNull(child.get("masterLock"));
    }

    /**
     * A lock reaches down the whole composition chain (#7550): a posted payroll run freezes the lines
     * of its payslips too, although the payslip between them declares no lock of its own - the
     * grandchild walks to the run through its payslip.
     */
    @Test
    void aGrandchildInheritsTheLockOfAnAncestorThroughAnUnlockedMaster() {
        Map<String, Object> run = entity("PayrollRun", "Payroll", property("Id", "INTEGER"));
        run.put("immutableStatusProperty", "Status");
        run.put("immutableStatusValues", "3");
        Map<String, Object> payslip = entity("Payslip", "Payroll", compositionTo("PayrollRun", "Payroll"));
        Map<String, Object> line = entity("PayslipLine", "Payroll", compositionTo("Payslip", "Payroll"));

        ModelParameterProcessor.process(model(run, payslip, line), javaParameters());

        Map<String, Object> lock = masterLock(line);
        assertEquals("Payslip", lock.get("fkProperty"));
        assertEquals("gen.sales_order.data.payroll.PayslipRepository", lock.get("repositoryClass"));
        assertEquals(Boolean.FALSE, lock.get("always"), "the payslip itself does not lock");
        assertNull(lock.get("statusProperty"), "the payslip itself does not lock");
        List<Map<String, Object>> ancestors = (List<Map<String, Object>>) lock.get("ancestors");
        assertEquals(1, ancestors.size());
        Map<String, Object> ancestor = ancestors.get(0);
        assertEquals("PayrollRun", ancestor.get("fkProperty"), "the FK on the payslip leading to the run");
        assertEquals("PayrollRun", ancestor.get("entity"));
        assertEquals("gen.sales_order.data.payroll.PayrollRunRepository", ancestor.get("repositoryClass"));
        assertEquals("Status", ancestor.get("statusProperty"));
        assertEquals("3", ancestor.get("statusValues"));
        // the direct child keeps its one-hop lock, with nothing above the run to walk to
        assertEquals("PayrollRun", masterLock(payslip).get("entity"));
        assertEquals(List.of(), masterLock(payslip).get("ancestors"));
    }

    /**
     * A master that outlives its own master's lock ({@code locksWithMaster: false}) stops the climb:
     * its children are as writable as it is.
     */
    @Test
    void theChainStopsAtAMasterOptedOutOfTheLockAboveIt() {
        Map<String, Object> run = entity("PayrollRun", "Payroll", property("Id", "INTEGER"));
        run.put("immutableStatusProperty", "Status");
        run.put("immutableStatusValues", "3");
        Map<String, Object> payslip = entity("Payslip", "Payroll", compositionTo("PayrollRun", "Payroll"));
        payslip.put("locksWithMaster", "false");
        Map<String, Object> line = entity("PayslipLine", "Payroll", compositionTo("Payslip", "Payroll"));

        ModelParameterProcessor.process(model(run, payslip, line), javaParameters());

        assertNull(payslip.get("masterLock"));
        assertNull(line.get("masterLock"));
    }

    /** Every locking level counts: the direct master's own lock and the one above it are both kept. */
    @Test
    void aGrandchildKeepsItsMastersOwnLockAndTheOneAboveIt() {
        Map<String, Object> run = entity("PayrollRun", "Payroll", property("Id", "INTEGER"));
        run.put("immutableAlways", "true");
        Map<String, Object> payslip = entity("Payslip", "Payroll", compositionTo("PayrollRun", "Payroll"));
        payslip.put("immutableStatusProperty", "Status");
        payslip.put("immutableStatusValues", "2");
        Map<String, Object> line = entity("PayslipLine", "Payroll", compositionTo("Payslip", "Payroll"));

        ModelParameterProcessor.process(model(run, payslip, line), javaParameters());

        Map<String, Object> lock = masterLock(line);
        assertEquals("Status", lock.get("statusProperty"));
        List<Map<String, Object>> ancestors = (List<Map<String, Object>>) lock.get("ancestors");
        assertEquals(1, ancestors.size());
        assertEquals(Boolean.TRUE, ancestors.get(0)
                                            .get("always"));
    }

    /**
     * A multi-select (intent {@code kind: subset}) carries its option source as the dedicated
     * {@code widgetOptionsEntityName}, never as relationship metadata - so the lookup URLs are built
     * from that entity's own perspective.
     */
    @Test
    void aMultiselectResolvesItsOptionSourceFromTheOptionsEntity() {
        Map<String, Object> channels = property("Channels", "VARCHAR");
        channels.put("widgetType", "MULTISELECT");
        channels.put("widgetOptionsEntityName", "Channel");
        channels.put("widgetDropDownKey", "Id");
        channels.put("widgetDropDownValue", "Name");
        Map<String, Object> lookupEntity = entity("Channel", "Channels", property("Id", "INTEGER"));
        lookupEntity.put("type", "SETTING");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", channels);

        ModelParameterProcessor.process(model(campaign, lookupEntity), javaParameters());

        // A SETTING target publishes under the shared Settings perspective, not its own name (as the
        // sanitized Java package segment it becomes).
        assertEquals("/services/java/bookstore/gen/sales_order/api/settings/ChannelController",
                channels.get("widgetDropdownControllerUrl"));
        assertEquals(Boolean.TRUE, campaign.get("hasDropdowns"));
    }

    /**
     * The dead-widget failure the guard exists for: the view block is gated on the widget TYPE while
     * its option loading is gated on the entity carrying any option source at all, so an unresolvable
     * target used to generate a Refresh button calling a method that was never emitted.
     */
    @Test
    void aMultiselectWithoutAnOptionsEntityFailsTheGeneration() {
        Map<String, Object> channels = property("Channels", "VARCHAR");
        channels.put("widgetType", "MULTISELECT");
        Map<String, Object> model = model(entity("Campaign", "Campaigns", channels));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> ModelParameterProcessor.process(model, javaParameters()));
        assertTrue(ex.getMessage()
                     .contains("[Campaign.Channels] is a multi-select but names no options entity"),
                ex.getMessage());
    }

    @Test
    void aMultiselectOverAnUnknownOptionsEntityFailsTheGeneration() {
        Map<String, Object> channels = property("Channels", "VARCHAR");
        channels.put("widgetType", "MULTISELECT");
        channels.put("widgetOptionsEntityName", "Chanel");
        Map<String, Object> model = model(entity("Campaign", "Campaigns", channels));

        IllegalArgumentException ex =
                assertThrows(IllegalArgumentException.class, () -> ModelParameterProcessor.process(model, javaParameters()));
        assertTrue(ex.getMessage()
                     .contains("[Campaign.Channels] is a multi-select over [Chanel]"),
                ex.getMessage());
    }

    /**
     * A register column over a subset resolves EACH key through the options entity's rows, so it
     * carries the {@code multi} flag beside the same lookup a foreign key gets - without it the
     * register renders the raw key list.
     */
    @Test
    void aRegisterColumnOverASubsetCarriesTheMultiLookup() {
        Map<String, Object> column = property("Channels", "VARCHAR");
        column.put("widgetType", "MULTISELECT");
        column.put("widgetOptionsEntityName", "Channel");
        column.put("widgetOptionsEntityPerspectiveName", "Settings");
        column.put("widgetDropDownKey", "Id");
        column.put("widgetDropDownValue", "Name");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("CampaignCost", "Costs", column)));

        ModelParameterProcessor.process(model(campaign), javaParameters());

        Map<String, Object> resolved = registerColumn(campaign);
        assertEquals(Boolean.TRUE, resolved.get("multi"));
        assertEquals("/services/java/bookstore/gen/sales_order/api/settings/ChannelController", lookup(resolved).get("url"));
        assertEquals("Id", lookup(resolved).get("key"));
        assertEquals("Name", lookup(resolved).get("text"));
    }

    /** A register's decimal column shows its source property's scale, as the entity's own list does. */
    @Test
    void aRegisterDecimalColumnFollowsItsScale() {
        Map<String, Object> column = property("Rate", "DECIMAL");
        column.put("dataScale", "6");
        Map<String, Object> currency = entity("Currency", "Currencies", property("Id", "INTEGER"));
        currency.put("relatedEntities", List.of(register("CurrencyRate", "Rates", column)));

        ModelParameterProcessor.process(model(currency), javaParameters());

        Map<String, Object> resolved = registerColumn(currency);
        assertEquals(Boolean.TRUE, resolved.get("float"));
        assertEquals("### ### ### ##0.00####", resolved.get("pattern"));
    }

    /**
     * A record-page banner's conditions (dirigible #8371) render as the term lists
     * {@code basePage.bannerSubject} reads - the {@code visibleWhen} shape - and a related banner is
     * pointed at the controller its register searches and the key its rows are read under, with the
     * subject's date placeholders and the action descriptor's id.
     */
    @Test
    @SuppressWarnings("unchecked")
    void bannerConditionsRenderAsTermLists() {
        Map<String, Object> finishedAt = property("FinishedAt", "TIMESTAMP");
        Map<String, Object> shipment =
                entity("Shipment", "Shipments", property("Id", "INTEGER"), property("Failure", "VARCHAR"), finishedAt);
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("Shipment", "Shipments")));
        Map<String, Object> related = new LinkedHashMap<>();
        related.put("entity", "Shipment");
        related.put("fkProperty", "Campaign");
        related.put("primaryKey", "Id");
        related.put("row", "latest");
        related.put("when", "Status == 3");
        Map<String, Object> failed = new LinkedHashMap<>();
        failed.put("key", "Campaign1");
        failed.put("text", "Failed at {FinishedAt}: {Failure}");
        failed.put("variant", "negative");
        failed.put("related", related);
        failed.put("subject", "Shipment");
        failed.put("action", "RetryShipment");
        Map<String, Object> hold = new LinkedHashMap<>();
        hold.put("key", "Campaign2");
        hold.put("text", "It's on hold.");
        hold.put("variant", "warning");
        hold.put("when", "Status == 2 && Paid != true");
        hold.put("subject", "Campaign");
        campaign.put("banners", List.of(failed, hold));

        ModelParameterProcessor.process(model(campaign, shipment), javaParameters());

        assertEquals("[]", failed.get("whenTermsJs"), "a related-only banner reads nothing off the record");
        Map<String, Object> resolved = (Map<String, Object>) failed.get("related");
        assertEquals("[{ property: 'Status', equal: true, value: '3' }]", resolved.get("whenTermsJs"));
        assertEquals("/services/java/bookstore/gen/sales_order/api/shipments/ShipmentController", resolved.get("apiPath"));
        assertEquals("/services/java/bookstore/gen/sales_order/api/shipments/ShipmentController|Campaign", resolved.get("register"));
        assertEquals("['FinishedAt']", failed.get("datesJs"));
        assertEquals("bookstore-Shipment-RetryShipment", failed.get("actionId"));
        assertEquals("[{ property: 'Status', equal: true, value: '2' }, { property: 'Paid', equal: false, value: 'true' }]",
                hold.get("whenTermsJs"));
        assertEquals("It\\'s on hold.", hold.get("textJs"));
        assertNull(hold.get("actionId"));
    }

    /**
     * A register source generated before the perspective travelled on the property: the options entity
     * is resolved in this model instead, which is where a same-model register's target always lives.
     */
    @Test
    void aRegisterColumnOverASubsetFallsBackToThisModelsPerspective() {
        Map<String, Object> column = property("Channels", "VARCHAR");
        column.put("widgetType", "MULTISELECT");
        column.put("widgetOptionsEntityName", "Channel");
        Map<String, Object> lookupEntity = entity("Channel", "Channels", property("Id", "INTEGER"));
        lookupEntity.put("type", "SETTING");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("CampaignCost", "Costs", column)));

        ModelParameterProcessor.process(model(campaign, lookupEntity), javaParameters());

        Map<String, Object> resolved = registerColumn(campaign);
        assertEquals(Boolean.TRUE, resolved.get("multi"));
        assertEquals("/services/java/bookstore/gen/sales_order/api/settings/ChannelController", lookup(resolved).get("url"));
    }

    /**
     * An options entity this model cannot resolve at all (a register source owned by another model,
     * generated before the perspective travelled): the column renders the raw keys rather than a URL
     * built on a guess.
     */
    @Test
    void aRegisterColumnWhoseOptionsEntityIsUnresolvableCarriesNoLookup() {
        Map<String, Object> column = property("Channels", "VARCHAR");
        column.put("widgetType", "MULTISELECT");
        column.put("widgetOptionsEntityName", "Channel");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("CampaignCost", "Costs", column)));

        ModelParameterProcessor.process(model(campaign), javaParameters());

        Map<String, Object> resolved = registerColumn(campaign);
        assertNull(resolved.get("multi"));
        assertNull(resolved.get("lookup"));
    }

    /**
     * An audit source's {@code CreatedAt} / {@code CreatedBy}, shown in a register (#8062): the
     * timestamp renders as a date-time, keyed on its type like any timestamp column, and the user name
     * as plain text.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aRegisterColumnOverAnAuditTimestampRendersAsADate() {
        Map<String, Object> createdAt = property("CreatedAt", "TIMESTAMP");
        createdAt.put("auditType", "CREATED_AT");
        createdAt.put("widgetType", "DATETIME-LOCAL");
        Map<String, Object> createdBy = property("CreatedBy", "VARCHAR");
        createdBy.put("auditType", "CREATED_BY");
        createdBy.put("widgetType", "TEXTBOX");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("CampaignCost", "Costs", createdAt, createdBy)));

        ModelParameterProcessor.process(model(campaign), javaParameters());

        List<Map<String, Object>> columns = (List<Map<String, Object>>) ((List<Map<String, Object>>) campaign.get("relatedEntities")).get(0)
                                                                                                                                     .get("columns");
        assertEquals(Boolean.TRUE, columns.get(0)
                                          .get("date"));
        assertNull(columns.get(1)
                          .get("date"));
        assertNull(columns.get(1)
                          .get("number"));
        assertNull(columns.get(1)
                          .get("lookup"));
    }

    /**
     * Builds a related-records register declaration, as the model carries it.
     *
     * @param sourceEntity the referencing entity
     * @param perspectiveName its perspective
     * @param columns the property metadata of the columns it shows
     * @return the register
     */
    @SafeVarargs
    private static Map<String, Object> register(String sourceEntity, String perspectiveName, Map<String, Object>... columns) {
        Map<String, Object> register = new LinkedHashMap<>();
        register.put("entity", sourceEntity);
        register.put("label", sourceEntity);
        register.put("perspectiveName", perspectiveName);
        register.put("primaryKey", "Id");
        register.put("fkProperty", "Campaign");
        register.put("properties", List.of(columns));
        return register;
    }

    /**
     * The single column of the single register of an entity.
     *
     * @param entity the entity carrying the register
     * @return the resolved column descriptor
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> registerColumn(Map<String, Object> entity) {
        Map<String, Object> register = ((List<Map<String, Object>>) entity.get("relatedEntities")).get(0);
        return ((List<Map<String, Object>>) register.get("columns")).get(0);
    }

    /**
     * A resolved column's lookup descriptor.
     *
     * @param column the column
     * @return the lookup
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> lookup(Map<String, Object> column) {
        return (Map<String, Object>) column.get("lookup");
    }

    /**
     * The authored prose a generated class writes into a Java string literal, escaped once here so no
     * template has to re-derive it - and so a quote in it mis-values one field instead of failing the
     * compile of the whole generated module (#7295).
     */
    @Test
    void escapesTheAuthoredProseTheGeneratedJavaWritesIntoALiteral() {
        Map<String, Object> property = property("Name", "VARCHAR");
        property.put("description", "Customer's \"trade\" name");
        property.put("numberSeries", "Sales \"Invoice\"");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertEquals("Customer's \\\"trade\\\" name", property.get("descriptionJavaLiteral"));
        assertEquals("Sales \\\"Invoice\\\"", property.get("numberSeriesJavaLiteral"));
        // The raw values stay for the surfaces that render them as text.
        assertEquals("Customer's \"trade\" name", property.get("description"));
    }

    /**
     * A property carrying neither gets no twin: a template reads the key's absence.
     */
    @Test
    void aPropertyWithNoProseCarriesNoLiteralTwin() {
        Map<String, Object> property = property("Name", "VARCHAR");
        ModelParameterProcessor.process(model(entity("Book", "Books", property)), parameters());

        assertNull(property.get("descriptionJavaLiteral"));
        assertNull(property.get("numberSeriesJavaLiteral"));
    }

    /**
     * A label pattern is authored around the fields it interpolates, and its literal segments and
     * formats are written into the generated name computation as Java literals.
     */
    @Test
    void escapesTheLiteralSegmentsAndFormatsOfALabelPattern() {
        Map<String, Object> property = property("Code", "VARCHAR");
        Map<String, Object> entity = entity("Book", "Books", property);
        Map<String, Object> literal = new LinkedHashMap<>();
        literal.put("kind", "literal");
        literal.put("text", "the \"good\" one - ");
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("kind", "field");
        field.put("property", "Code");
        field.put("format", "dd\\MM");
        entity.put("labelParts", List.of(literal, field));
        Map<String, Object> parameters = parameters();
        // The label computation is a client-Java surface, so the pass that resolves it runs there.
        parameters.put("javaRuntime", "true");
        ModelParameterProcessor.process(model(entity), parameters);

        assertEquals("the \\\"good\\\" one - ", literal.get("textJavaLiteral"));
        assertEquals("dd\\\\MM", field.get("formatJavaLiteral"));
    }

    /**
     * The seeded status names a lifecycle refusal quotes travel structurally, escaped per entry - a
     * comma in a name used to shift every entry after it, a quote broke the literal.
     */
    @Test
    void readsTheSeededStatusNamesStructurally() {
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        entity.put("lifecycleStatusNameList",
                List.of(Map.of("id", "1", "name", "Sent, awaiting reply"), Map.of("id", "2", "name", "\"P\"")));
        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> entries = (List<Map<String, Object>>) entity.get("lifecycleStatusNameEntries");
        assertEquals(2, entries.size());
        assertEquals("1", entries.get(0)
                                 .get("idJavaLiteral"));
        assertEquals("Sent, awaiting reply", entries.get(0)
                                                    .get("nameJavaLiteral"));
        assertEquals("\\\"P\\\"", entries.get(1)
                                         .get("nameJavaLiteral"));
    }

    /**
     * A model written before the structured list still carries the {@code id=name,} join, and the pass
     * reads it back so nothing regenerates differently for a name that never held a separator.
     */
    @Test
    void fallsBackToTheJoinedSeededStatusNames() {
        Map<String, Object> entity = entity("Invoice", "Invoices", property("Id", "INTEGER"));
        entity.put("lifecycleStatusNames", "1=DRAFT,2=POSTED");
        ModelParameterProcessor.process(model(entity), parameters());

        List<Map<String, Object>> entries = (List<Map<String, Object>>) entity.get("lifecycleStatusNameEntries");
        assertEquals(2, entries.size());
        assertEquals("DRAFT", entries.get(0)
                                     .get("nameJavaLiteral"));
        assertEquals("2", entries.get(1)
                                 .get("idJavaLiteral"));
    }

    /**
     * Builds a model around the given entities.
     *
     * @param entities the entities
     * @return the model
     */
    /**
     * #8778: a page names the entity a relation references inside one translated sentence ("New
     * {{name}}"), so every relation carries that entity's catalog key and label - and a target of
     * another model, whose label this catalog does not carry, its humanized name.
     */
    @Test
    void aRelationCarriesTheLabelOfTheEntityItReferences() {
        Map<String, Object> local = property("Currency", "INTEGER");
        local.put("relationshipEntityName", "Currency");
        Map<String, Object> foreign = property("Country", "INTEGER");
        foreign.put("relationshipEntityName", "TaxCountry");
        Map<String, Object> invoice = entity("Invoice", "Invoices", property("Id", "INTEGER"), local, foreign);
        Map<String, Object> currency = entity("Currency", "Settings", property("Id", "INTEGER"));
        currency.put("dataName", "BILLING_CURRENCY");
        currency.put("entityLabel", "Currency's code");
        Map<String, Object> parameters = parameters();
        parameters.put("filePath", "billing.model");

        ModelParameterProcessor.process(model(invoice, currency), parameters);

        assertEquals("bookstore:billing-model.t.BILLING_CURRENCY", local.get("relationshipEntityLabelKeyJs"));
        assertEquals("Currency\\'s code", local.get("relationshipEntityLabelJs"), "the label is escaped for a JS string");
        assertEquals("bookstore:billing-model.t.TaxCountry", foreign.get("relationshipEntityLabelKeyJs"),
                "a foreign target's key resolves to nothing, so its fallback shows");
        assertEquals("Tax Country", foreign.get("relationshipEntityLabelJs"));
    }

    /**
     * An entity's own label reaches the pages inside single-quoted JavaScript strings - in a script and
     * in a double-quoted HTML attribute alike - and the repository inside a Java string, so it is
     * escaped for both (#10007): a quote in it no longer ends the literal it sits in.
     */
    @Test
    void anEntityLabelIsEscapedForTheScriptsAndTheJavaItLandsIn() {
        Map<String, Object> currency = entity("Currency", "Settings", property("Id", "INTEGER"));
        currency.put("entityLabel", "Currency's \"main\" code, A&B");
        Map<String, Object> parameters = parameters();

        ModelParameterProcessor.process(model(currency), parameters);

        assertEquals("Currency\\u0027s \\u0022main\\u0022 code, A\\u0026B", currency.get("entityLabelJs"),
                "safe in a single-quoted JS string inside a double-quoted attribute");
        assertEquals("Currency's \\\"main\\\" code, A&B", currency.get("entityLabelJavaLiteral"), "safe in a Java string");
        assertEquals("Currency's \"main\" code, A&B", currency.get("entityLabel"), "the label itself is kept as authored");
    }

    /**
     * The other authored labels a page writes into JavaScript strings - a register's heading (the
     * intent's {@code related: { label }}) and its columns, a document's and its items' labels, a
     * scoped calendar's - are escaped alike (#10007).
     */
    @Test
    @SuppressWarnings("unchecked")
    void everyAuthoredLabelAPageWritesIntoAScriptIsEscaped() {
        Map<String, Object> cost = property("Amount", "DECIMAL");
        cost.put("widgetLabel", "Owner's \"net\" amount");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        Map<String, Object> register = register("CampaignCost", "Costs", cost);
        register.put("label", "Owner's costs");
        campaign.put("relatedEntities", List.of(register));
        campaign.put("documentLabel", "Owner's campaign");
        campaign.put("documentItemsLabel", "Owner's lines");
        campaign.put("scopedCalendars", List.of(new LinkedHashMap<>(Map.of("entity", "Shift", "label", "Owner's shifts"))));

        ModelParameterProcessor.process(model(campaign), javaParameters());

        assertEquals("Owner\\u0027s costs", register.get("labelJs"));
        assertEquals("Owner\\u0027s \\u0022net\\u0022 amount", ((List<Map<String, Object>>) register.get("columns")).get(0)
                                                                                                                    .get("labelJs"));
        assertEquals("Owner\\u0027s campaign", campaign.get("documentLabelJs"));
        assertEquals("Owner\\u0027s lines", campaign.get("documentItemsLabelJs"));
        assertEquals("Owner\\u0027s shifts", ((List<Map<String, Object>>) campaign.get("scopedCalendars")).get(0)
                                                                                                          .get("labelJs"));
    }

    private static Map<String, Object> model(Map<String, Object>... entities) {
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("entities", List.of(entities));
        return model;
    }

    /**
     * Builds an entity with the given properties.
     *
     * @param name the entity name
     * @param perspectiveName the perspective it belongs to
     * @param properties the properties
     * @return the entity
     */
    private static Map<String, Object> entity(String name, String perspectiveName, Map<String, Object>... properties) {
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("name", name);
        entity.put("type", "PRIMARY");
        entity.put("perspectiveName", perspectiveName);
        entity.put("properties", List.of(properties));
        return entity;
    }

    /**
     * Builds a property.
     *
     * @param name the property name
     * @param dataType the SQL type
     * @return the property
     */
    private static Map<String, Object> property(String name, String dataType) {
        Map<String, Object> property = new LinkedHashMap<>();
        property.put("name", name);
        property.put("dataType", dataType);
        return property;
    }

    /**
     * A composition child inherits its master's personal scope, and with dirigible #7340 it may opt
     * that inherited surface out of WRITES on its own edge - the shape of a user-authored header whose
     * lines only an engine writes. The master's own surface stays writable.
     */
    @Test
    void aCompositionChildsOwnEdgeCanMakeTheInheritedPersonalSurfaceSeeOnly() {
        Map<String, Object> owner = property("Employee", "INTEGER");
        owner.put("widgetType", "DROPDOWN");
        owner.put("relationshipEntityName", "Employee");
        owner.put("relationshipEntityPerspectiveName", "hr");
        owner.put("relationshipPersonal", "true");
        owner.put("relationshipIdentityProperty", "Email");
        Map<String, Object> request = entity("VacationRequest", "hr", property("Id", "INTEGER"), owner);

        Map<String, Object> parentFk = compositionTo("VacationRequest", "hr");
        parentFk.put("relationshipPersonalReadOnly", "true");
        Map<String, Object> day = entity("VacationDay", "hr", property("Id", "INTEGER"), parentFk);

        ModelParameterProcessor.process(model(request, day), javaParameters());

        assertEquals(Boolean.TRUE, day.get("personalReadOnly"), "the child's own edge makes its personal surface see-only");
        assertEquals(Boolean.FALSE, request.get("personalReadOnly"), "the master it inherits the scope from stays writable");
    }

    /**
     * {@code owner: true} (dirigible #8499) hands the power controller what its Mine filter needs - the
     * FK, its type and the identity entity's repository and property - and opens no personal surface.
     */
    @Test
    void anOwnerRelationFeedsTheStandardListsMineFilter() {
        Map<String, Object> owner = property("SalesRep", "INTEGER");
        owner.put("widgetType", "DROPDOWN");
        owner.put("relationshipEntityName", "Employee");
        owner.put("relationshipEntityPerspectiveName", "hr");
        owner.put("relationshipOwner", "true");
        owner.put("relationshipIdentityProperty", "Email");
        Map<String, Object> quotation = entity("Quotation", "sales", property("Id", "INTEGER"), owner);

        ModelParameterProcessor.process(model(quotation), javaParameters());

        assertEquals("SalesRep", quotation.get("ownerProperty"));
        assertEquals("Email", quotation.get("ownerIdentityProperty"));
        assertTrue(String.valueOf(quotation.get("ownerIdentityRepositoryClass"))
                         .endsWith(".hr.EmployeeRepository"),
                String.valueOf(quotation.get("ownerIdentityRepositoryClass")));
        assertNull(quotation.get("personalProperty"), "owner opens no personal surface");
    }

    /** Without the marker the child inherits the master's writable personal surface, as before. */
    @Test
    void withoutTheMarkerTheChildInheritsTheMastersWritableSurface() {
        Map<String, Object> owner = property("Employee", "INTEGER");
        owner.put("widgetType", "DROPDOWN");
        owner.put("relationshipEntityName", "Employee");
        owner.put("relationshipEntityPerspectiveName", "hr");
        owner.put("relationshipPersonal", "true");
        owner.put("relationshipIdentityProperty", "Email");
        Map<String, Object> request = entity("VacationRequest", "hr", property("Id", "INTEGER"), owner);
        Map<String, Object> day = entity("VacationDay", "hr", property("Id", "INTEGER"), compositionTo("VacationRequest", "hr"));

        ModelParameterProcessor.process(model(request, day), javaParameters());

        assertEquals(Boolean.FALSE, day.get("personalReadOnly"));
    }

    /**
     * The items panel lives on the MASTER's document page, so the flag the document template gates Add
     * / Fill Month / row delete on is the master's - derived from the items child, which is what
     * actually refuses the write.
     */
    @Test
    void aSeeOnlyItemsChildMakesTheDocumentsItemsPanelSeeOnly() {
        Map<String, Object> owner = property("Employee", "INTEGER");
        owner.put("widgetType", "DROPDOWN");
        owner.put("relationshipEntityName", "Employee");
        owner.put("relationshipEntityPerspectiveName", "hr");
        owner.put("relationshipPersonal", "true");
        owner.put("relationshipIdentityProperty", "Email");
        Map<String, Object> request = entity("VacationRequest", "hr", property("Id", "INTEGER"), owner);
        request.put("layoutType", "MANAGE_DOCUMENT");
        request.put("documentItemsEntity", "VacationDay");

        Map<String, Object> parentFk = compositionTo("VacationRequest", "hr");
        parentFk.put("relationshipPersonalReadOnly", "true");
        Map<String, Object> day = entity("VacationDay", "hr", property("Id", "INTEGER"), parentFk);

        ModelParameterProcessor.process(model(request, day), javaParameters());

        assertEquals(Boolean.TRUE, request.get("documentItemsReadOnly"));
        // ... and the panel the master renders for it carries the same refusal, so it offers no Add.
        assertEquals(Boolean.TRUE, ((Map<String, Object>) ((List<Object>) request.get("myChildren")).get(0)).get("readOnly"));
    }

    /**
     * A scoped child panel carries the data names its title and column keys are minted from (#8634), so
     * the my / partner pages translate them like the power pages do.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aScopedChildPanelCarriesTheDataNamesOfItsTranslationKeys() {
        Map<String, Object> owner = property("Employee", "INTEGER");
        owner.put("widgetType", "DROPDOWN");
        owner.put("relationshipEntityName", "Employee");
        owner.put("relationshipEntityPerspectiveName", "hr");
        owner.put("relationshipPersonal", "true");
        owner.put("relationshipIdentityProperty", "Email");
        Map<String, Object> request = entity("VacationRequest", "hr", property("Id", "INTEGER"), owner);
        Map<String, Object> note = property("Note", "VARCHAR");
        note.put("dataName", "VACATION_DAY_NOTE");
        Map<String, Object> day = entity("VacationDay", "hr", property("Id", "INTEGER"), note, compositionTo("VacationRequest", "hr"));
        day.put("dataName", "HR_VACATION_DAY");

        ModelParameterProcessor.process(model(request, day), javaParameters());

        Map<String, Object> panel = (Map<String, Object>) ((List<Object>) request.get("myChildren")).get(0);
        assertEquals("HR_VACATION_DAY", panel.get("dataName"));
        assertEquals(ModelTranslations.entityLabel(day), panel.get("rowLabel"),
                "a panel names one of its rows by the child's singular label");
        Map<String, Object> column = ((List<Map<String, Object>>) panel.get("columns")).stream()
                                                                                       .filter(c -> "Note".equals(c.get("name")))
                                                                                       .findFirst()
                                                                                       .orElseThrow();
        assertEquals("VACATION_DAY_NOTE", column.get("dataName"));
    }

    /**
     * A URL field (intent {@code format: url}, #9249) shown in a related register or a scoped child
     * panel is flagged {@code link}, so the cell renders the address as a link; a plain text column is
     * not.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aUrlColumnOfARegisterAndOfAScopedChildPanelIsALink() {
        Map<String, Object> url = property("RequestUrl", "VARCHAR");
        url.put("widgetType", "URL");
        Map<String, Object> note = property("Note", "VARCHAR");
        note.put("widgetType", "TEXTBOX");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("CampaignCost", "Costs", url, note)));

        ModelParameterProcessor.process(model(campaign), javaParameters());

        List<Map<String, Object>> columns = (List<Map<String, Object>>) ((List<Map<String, Object>>) campaign.get("relatedEntities")).get(0)
                                                                                                                                     .get("columns");
        assertEquals(Boolean.TRUE, columns.get(0)
                                          .get("link"));
        assertNull(columns.get(1)
                          .get("link"));

        Map<String, Object> owner = property("Employee", "INTEGER");
        owner.put("widgetType", "DROPDOWN");
        owner.put("relationshipEntityName", "Employee");
        owner.put("relationshipEntityPerspectiveName", "hr");
        owner.put("relationshipPersonal", "true");
        owner.put("relationshipIdentityProperty", "Email");
        Map<String, Object> request = entity("VacationRequest", "hr", property("Id", "INTEGER"), owner);
        Map<String, Object> evidence = property("Evidence", "VARCHAR");
        evidence.put("widgetType", "URL");
        Map<String, Object> day = entity("VacationDay", "hr", property("Id", "INTEGER"), evidence, compositionTo("VacationRequest", "hr"));

        ModelParameterProcessor.process(model(request, day), javaParameters());

        Map<String, Object> panel = (Map<String, Object>) ((List<Object>) request.get("myChildren")).get(0);
        Map<String, Object> column = ((List<Map<String, Object>>) panel.get("columns")).stream()
                                                                                       .filter(c -> "Evidence".equals(c.get("name")))
                                                                                       .findFirst()
                                                                                       .orElseThrow();
        assertEquals(Boolean.TRUE, column.get("link"));
    }

    /**
     * The inherited-lock metadata of a child entity.
     *
     * @param entity the child entity
     * @return the metadata
     */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> masterLock(Map<String, Object> entity) {
        return (Map<String, Object>) entity.get("masterLock");
    }

    /**
     * Builds the composition FK a child carries to its master - the property the whole master-detail
     * derivation keys on.
     *
     * @param master the master entity name
     * @param masterPerspective the master's perspective
     * @return the property
     */
    private static Map<String, Object> compositionTo(String master, String masterPerspective) {
        Map<String, Object> property = property(master, "INTEGER");
        property.put("relationshipType", "COMPOSITION");
        property.put("relationshipCardinality", "1_n");
        property.put("relationshipEntityName", master);
        property.put("relationshipEntityPerspectiveName", masterPerspective);
        return property;
    }

    /**
     * The parameters of a generation targeting the Java runtime - the only one the cross-entity
     * derivations run for.
     *
     * @return the parameters
     */
    private static Map<String, Object> javaParameters() {
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", Boolean.TRUE);
        return parameters;
    }

    /**
     * Builds the parameters a request would carry.
     *
     * @return the parameters
     */

    /**
     * A roll-up's capacity guard carries WHICH rows count and WHEN it runs (#7542). Both halves are
     * rendered here, where the property's own Java shape is known: a boxed equality against a bare
     * literal is the #7237 class of guard that reads as authored and is never true.
     */
    @Test
    void aFilteredAndGatedCapacityGuardRendersItsQueryItsRowTestAndItsMessage() {
        Map<String, Object> status = property("Status", "INTEGER");
        Map<String, Object> total = property("Total", "DECIMAL");
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("parentEntity", "Contract");
        guard.put("fkProperty", "Contract");
        guard.put("capacityField", "Ceiling");
        guard.put("filter", List.of(clause("ne", "Status", "number", "3")));
        guard.put("guardStatusProperty", "Status");
        guard.put("guardStatusValue", "2");
        guard.put("message", "Only {remaining} of {capacity} left; asked {requested}.");
        Map<String, Object> entity = entity("CallOff", "CallOffs", status, total);
        entity.put("rollupGuards", List.of(guard));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", Boolean.TRUE);

        ModelParameterProcessor.process(model(entity), parameters);

        assertEquals(".ne(\"Status\", 3)", guard.get("filterChain"));
        assertEquals("!(entity.Status != null && entity.Status.longValue() == 3L)", guard.get("incomingMatch"),
                "the row in hand is tested by VALUE - a boxed equality across two widths is never true");
        assertEquals("\"checks.CallOff_rollupGuard_Contract_Ceiling\", \"Only {remaining} of {capacity} left; asked {requested}.\"",
                guard.get("messageArgsJava"), "the authored message is a catalog entry, its figures ordinary placeholders (#8775)");
        assertEquals("true", entity.get("hasGatedRollupGuards"),
                "the targeted write path has to run the gated guards too - a workflow setter is how a document reaches the gate");
    }

    /** A guard declaring neither key renders exactly as it did before #7542. */
    @Test
    void anUnfilteredUngatedCapacityGuardRendersNothingExtra() {
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("parentEntity", "Contract");
        guard.put("capacityField", "Ceiling");
        Map<String, Object> entity = entity("CallOff", "CallOffs", property("Total", "DECIMAL"));
        entity.put("rollupGuards", List.of(guard));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", Boolean.TRUE);

        ModelParameterProcessor.process(model(entity), parameters);

        assertNull(guard.get("filterChain"));
        assertNull(guard.get("incomingMatch"));
        assertNull(guard.get("messageArgsJava"));
        assertEquals("new org.eclipse.dirigible.sdk.db.GenerateRefusals.Label(\"Contract\", null)", guard.get("parentLabelJava"),
                "a parent this model does not generate is named by its humanized name (#8775)");
        assertNull(entity.get("hasGatedRollupGuards"));
    }

    /**
     * A {@code value: null} term (#7984) tests whether the property is set, in every Java shape - the
     * by-value comparison of a number would render {@code longValue() == nullL}, which does not
     * compile.
     */
    @Test
    void aNullFilterTermTestsTheRowInHandForPresence() {
        Map<String, Object> guard = new LinkedHashMap<>();
        guard.put("parentEntity", "Payment");
        guard.put("fitField", "PostedTotal");
        guard.put("filter", List.of(clause("eq", "Storno", "null", null), clause("ne", "Note", "null", null)));
        Map<String, Object> entity = entity("Entry", "Entries", property("Storno", "INTEGER"), property("Note", "VARCHAR"));
        entity.put("rollupGuards", List.of(guard));

        ModelParameterProcessor.process(model(entity), javaParameters());

        assertEquals(".eq(\"Storno\", null).ne(\"Note\", null)", guard.get("filterChain"));
        assertEquals("(entity.Storno == null) && (entity.Note != null)", guard.get("incomingMatch"));
    }

    private static Map<String, Object> clause(String op, String property, String kind, String text) {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("kind", kind);
        value.put("text", text);
        Map<String, Object> clause = new LinkedHashMap<>();
        clause.put("op", op);
        clause.put("property", property);
        clause.put("value", value);
        return clause;
    }

    private static Map<String, Object> parameters() {
        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("projectName", "bookstore");
        parameters.put("genFolderName", "sales-order");
        return parameters;
    }

    /**
     * A proposing tool's property only some roles may write (the intent's {@code visibleTo:}) reaches
     * the controller with those roles, so a proposal carrying a value for it is refused for a person
     * holding none; the sentence of that refusal reaches the catalog only for such a model.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aProposingToolsRoleScopedPropertyCarriesItsWriteRoles() {
        Map<String, Object> rating = property("Rating", "VARCHAR");
        rating.put("roleRead", "Finance,Risk \"A\"");
        rating.put("roleWrite", "Finance,Risk \"A\"");
        Map<String, Object> customer = entity("Customer", "Customers", property("Id", "INTEGER"), property("Name", "VARCHAR"), rating);
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "change_customer");
        tool.put("description", "Changes a customer.");
        tool.put("kind", "update");
        tool.put("fields", List.of("Name"));
        customer.put("tools", List.of(tool));
        assertFalse(ModelTranslations.checkMessages(model(customer))
                                     .containsKey("fieldProposalNotAllowed"));

        tool.put("fields", List.of("Name", "Rating"));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", "true");
        ModelParameterProcessor.process(model(customer), parameters);

        List<Map<String, Object>> fields = (List<Map<String, Object>>) tool.get("fieldProperties");
        assertFalse(fields.get(0)
                          .containsKey("roleWriteJava"));
        assertEquals("Finance,Risk \\\"A\\\"", fields.get(1)
                                                     .get("roleWriteJava"));
        assertEquals("This proposal sets '{label}', which you are not allowed to change, so nothing of it was written",
                ModelTranslations.checkMessages(model(customer))
                                 .get("fieldProposalNotAllowed"));
    }

    /**
     * #9351: a tool an entity offers to assistants reaches the controller with its Java names, its
     * description as a string literal, the roles of the entity's read (a writer may read) and each
     * property it answers or is narrowed by with the type the entity declares for it - an argument a
     * controller cannot bind as that type arriving as text.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aToolReachesTheControllerWithItsJavaNamesItsRolesAndItsTypedProperties() {
        Map<String, Object> customer = entity("Customer", "Customers", property("Id", "INTEGER"), property("Name", "VARCHAR"),
                property("Since", "DATE"), property("TaxNumber", "VARCHAR"));
        customer.put("roleRead", "bookstore.Customers.CustomerReadOnly,Sales");
        customer.put("roleWrite", "bookstore.Customers.CustomerFullAccess,Sales");
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "find_customers");
        tool.put("title", "Find \"good\" customers");
        tool.put("description", "Finds \"good\" customers.");
        tool.put("kind", "search");
        tool.put("fields", List.of("Id", "Name", "Since"));
        tool.put("by", List.of("Id", "Since"));
        tool.put("text", List.of("Name"));
        customer.put("tools", List.of(tool));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", "true");

        ModelParameterProcessor.process(model(customer), parameters);

        assertEquals("FindCustomers", tool.get("javaName"));
        assertEquals("find_customers", tool.get("nameJava"));
        assertEquals("Find \\\"good\\\" customers", tool.get("titleJava"));
        assertEquals("Finds \\\"good\\\" customers.", tool.get("descriptionJava"));
        assertEquals("\"bookstore.Customers.CustomerReadOnly\", \"Sales\", \"bookstore.Customers.CustomerFullAccess\"",
                tool.get("rolesJava"));
        List<Map<String, Object>> fields = (List<Map<String, Object>>) tool.get("fieldProperties");
        assertEquals(List.of("Id", "Name", "Since"), fields.stream()
                                                           .map(field -> field.get("name"))
                                                           .toList());
        assertEquals("java.time.LocalDate", fields.get(2)
                                                  .get("javaClass"));
        List<Map<String, Object>> by = (List<Map<String, Object>>) tool.get("byProperties");
        assertEquals("Integer", by.get(0)
                                  .get("argumentJavaClass"));
        assertEquals("String", by.get(1)
                                 .get("argumentJavaClass"));
        assertEquals(List.of("Name"), ((List<Map<String, Object>>) tool.get("textProperties")).stream()
                                                                                              .map(text -> text.get("name"))
                                                                                              .toList());
    }

    /**
     * #9352: an aggregate reaches the controller with what its template cannot work out itself - a
     * result name per measure that no dimension already has, whether a call may choose a period,
     * whether the window's date carries a time of day, the minimum group size and the lifecycle scope
     * as literals - and a measure over something that is not a number is refused rather than rendered.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anAggregateReachesTheControllerWithItsMeasureNamesItsWindowAndItsScope() {
        Map<String, Object> sale = entity("Sale", "Sales", property("Id", "INTEGER"), property("SoldOn", "DATE"),
                property("PaidAt", "TIMESTAMP"), property("City", "VARCHAR"), property("Total", "DECIMAL"), property("Status", "INTEGER"),
                property("Count", "INTEGER"));
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "sales_analysis");
        tool.put("description", "Counts sales.");
        tool.put("kind", "aggregate");
        tool.put("dimensions", List.of(dimension("SoldOn", "period"), dimension("City", "value"), dimension("Count", "value")));
        tool.put("measures", List.of(measure("SumTotal", "sum", "Total"), measure("AvgTotal", "avg", "Total")));
        tool.put("date", "PaidAt");
        tool.put("minGroup", 3);
        tool.put("scopeProperty", "Status");
        tool.put("scopeValues", List.of(2, 3));
        sale.put("tools", List.of(tool));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", "true");

        ModelParameterProcessor.process(model(sale), parameters);

        assertEquals("SalesAnalysis", tool.get("javaName"));
        assertEquals(Boolean.TRUE, tool.get("hasPeriods"));
        assertEquals(Boolean.FALSE, tool.get("hasLabels"));
        // a dimension is called Count, so the number of records takes another name
        assertNotEquals("Count", tool.get("countName"));
        List<Map<String, Object>> measures = (List<Map<String, Object>>) tool.get("measures");
        assertEquals(List.of("SumTotal", "AvgTotal"), measures.stream()
                                                              .map(measure -> measure.get("name"))
                                                              .toList());
        assertEquals(List.of(false, true), measures.stream()
                                                   .map(measure -> measure.get("average"))
                                                   .toList());
        assertEquals(Boolean.TRUE, tool.get("dateTimestamp"));
        assertEquals("Integer.valueOf(3)", tool.get("minGroupJava"));
        assertEquals("2, 3", tool.get("scopeValuesJava"));
        assertEquals(Boolean.FALSE, tool.get("scopeIsDimension"));

        tool.put("date", "SoldOn");
        tool.remove("minGroup");
        tool.put("scopeValues", List.of());
        Map<String, Object> again = parameters();
        again.put("javaRuntime", "true");
        ModelParameterProcessor.process(model(sale), again);
        assertEquals(Boolean.FALSE, tool.get("dateTimestamp"));
        assertEquals("null", tool.get("minGroupJava"));
        assertFalse(tool.containsKey("scopeProperty"));

        tool.put("measures", List.of(measure("SumCity", "sum", "City")));
        Map<String, Object> refused = parameters();
        refused.put("javaRuntime", "true");
        IllegalStateException refusal =
                assertThrows(IllegalStateException.class, () -> ModelParameterProcessor.process(model(sale), refused));
        assertTrue(refusal.getMessage()
                          .contains("[City]"),
                refusal.getMessage());
    }

    /**
     * #9558: a relation a tool answers brings the repository its label is read through and the roles
     * that may read it - those of its target here, or those the entry carries for a target of another
     * model - under a result name the entity has no property of.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aToolNamesItsRelationsThroughTheirTargetsRepositoryAndReadGate() {
        Map<String, Object> country = property("Country", "INTEGER");
        country.put("widgetType", "DROPDOWN");
        country.put("relationshipEntityName", "Country");
        country.put("relationshipEntityPerspectiveName", "Settings");
        country.put("widgetDropDownKey", "Id");
        country.put("widgetDropDownValue", "Name");
        Map<String, Object> region = property("Region", "INTEGER");
        region.put("widgetType", "DROPDOWN");
        region.put("relationshipEntityName", "Region");
        region.put("relationshipEntityPerspectiveName", "Settings");
        region.put("widgetDropDownKey", "Id");
        region.put("widgetDropDownValue", "Id");
        Map<String, Object> customer =
                entity("Customer", "Customers", property("Id", "INTEGER"), country, region, property("CountryLabel", "VARCHAR"));
        Map<String, Object> read =
                readTool("customer", List.of("Id", "Country", "Region"), Map.of("name", "Country"), Map.of("name", "Region"));
        Map<String, Object> search = readTool("find_customers", List.of("Country"), Map.of("name", "Country"));
        Map<String, Object> bare = readTool("customer_ids", List.of("Id"));
        customer.put("tools", List.of(read, search, bare));
        Map<String, Object> target = entity("Country", "Settings", property("Id", "INTEGER"), property("Name", "VARCHAR"));
        target.put("roleRead", "crm.Country.ReadOnly");
        target.put("roleWrite", "crm.Country.FullAccess");
        target.put("perspectiveRole", "Geography");
        Map<String, Object> parameters = javaParameters();

        ModelParameterProcessor.process(model(customer, target, entity("Region", "Settings", property("Id", "INTEGER"))), parameters);

        String data = "gen." + parameters.get("javaGenFolderName") + ".data.settings.";
        // one method for the two tools, and none for the relation its dropdown can only show by its key
        List<Map<String, Object>> labels = (List<Map<String, Object>>) customer.get("toolLabels");
        assertEquals(List.of(Map.of("name", "Country", "targetRepository", "countryRepository", "targetKey", "Id", "targetText", "Name",
                "readRolesJava", "crm.Country.ReadOnly,crm.Country.FullAccess", "perspectiveRoleJava", "Geography")), labels);
        assertEquals(List.of(Map.of("className", data + "CountryRepository", "field", "countryRepository")),
                customer.get("collectionRepositories"));
        String labelName = (String) ((List<Map<String, Object>>) read.get("fieldProperties")).get(1)
                                                                                             .get("labelName");
        assertTrue(labelName.startsWith("CountryLabel") && !"CountryLabel".equals(labelName), "the entity has that property: " + labelName);
        assertFalse(((List<Map<String, Object>>) read.get("fieldProperties")).get(2)
                                                                             .containsKey("labelName"));
        assertEquals(Boolean.TRUE, search.get("hasLabels"));
        assertEquals(Boolean.FALSE, bare.get("hasLabels"));

        Map<String, Object> elsewhere = new LinkedHashMap<>(Map.of("name", "Country", "roleRead", "geo.ReadOnly"));
        elsewhere.put("roleWrite", "");
        elsewhere.put("perspectiveRole", "");
        customer.put("tools", List.of(readTool("customer", List.of("Id", "Country"), elsewhere)));
        ModelParameterProcessor.process(model(customer, target), javaParameters());
        labels = (List<Map<String, Object>>) customer.get("toolLabels");
        assertEquals("geo.ReadOnly", labels.get(0)
                                           .get("readRolesJava"));
        assertEquals("", labels.get(0)
                               .get("perspectiveRoleJava"));
    }

    /**
     * #9794: an aggregate grouped by a relation names its groups through the same label method, so with
     * the target's read gate, as a read or a search of the entity does - and a relation its dropdown
     * can only show by its key has no label to ask for.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anAggregateNamesItsGroupsThroughTheTargetsReadGate() {
        Map<String, Object> country = toOne("Country", "Name");
        Map<String, Object> region = toOne("Region", "Id");
        Map<String, Object> customer =
                entity("Customer", "Customers", property("Id", "INTEGER"), property("City", "VARCHAR"), country, region);
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "customers_by");
        tool.put("description", "Counts customers.");
        tool.put("kind", "aggregate");
        tool.put("dimensions", List.of(dimension("City", "value"), dimension("Country", "relation"), dimension("Region", "relation")));
        customer.put("tools", List.of(tool));
        Map<String, Object> target = entity("Country", "Settings", property("Id", "INTEGER"), property("Name", "VARCHAR"));
        target.put("roleRead", "crm.Country.ReadOnly");
        target.put("roleWrite", "crm.Country.FullAccess");
        target.put("perspectiveRole", "Geography");

        ModelParameterProcessor.process(model(customer, target, entity("Region", "Settings", property("Id", "INTEGER"))), javaParameters());

        assertEquals(
                List.of(Map.of("name", "Country", "targetRepository", "countryRepository", "targetKey", "Id", "targetText", "Name",
                        "readRolesJava", "crm.Country.ReadOnly,crm.Country.FullAccess", "perspectiveRoleJava", "Geography")),
                customer.get("toolLabels"));
        List<Map<String, Object>> dimensions = (List<Map<String, Object>>) tool.get("dimensions");
        assertEquals(Boolean.TRUE, tool.get("hasLabels"));
        assertFalse(dimensions.get(0)
                              .containsKey("labelled"));
        assertEquals(Boolean.TRUE, dimensions.get(1)
                                             .get("labelled"));
        assertEquals(Boolean.FALSE, dimensions.get(2)
                                              .get("labelled"));
    }

    private static Map<String, Object> toOne(String target, String shown) {
        Map<String, Object> relation = property(target, "INTEGER");
        relation.put("widgetType", "DROPDOWN");
        relation.put("relationshipEntityName", target);
        relation.put("relationshipEntityPerspectiveName", "Settings");
        relation.put("widgetDropDownKey", "Id");
        relation.put("widgetDropDownValue", shown);
        return relation;
    }

    @SafeVarargs
    private static Map<String, Object> readTool(String name, List<String> fields, Map<String, Object>... labels) {
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", name);
        tool.put("description", "Answers customers.");
        tool.put("kind", "read");
        tool.put("fields", fields);
        if (labels.length > 0) {
            tool.put("labels", List.of(labels));
        }
        return tool;
    }

    private static Map<String, Object> dimension(String name, String grouping) {
        Map<String, Object> dimension = new LinkedHashMap<>();
        dimension.put("name", name);
        dimension.put("grouping", grouping);
        return dimension;
    }

    private static Map<String, Object> measure(String name, String function, String property) {
        Map<String, Object> measure = new LinkedHashMap<>();
        measure.put("name", name);
        measure.put("function", function);
        measure.put("property", property);
        return measure;
    }

    /**
     * #9351: a tool over an entity nothing gates carries no roles, and one naming a property the entity
     * does not have is refused rather than rendered into a controller that does not compile.
     */
    @Test
    void aToolOfAnUngatedEntityHasNoRolesAndAnUnknownPropertyIsRefused() {
        Map<String, Object> customer = entity("Customer", "Customers", property("Id", "INTEGER"));
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "customer");
        tool.put("description", "Reads one customer.");
        tool.put("kind", "read");
        tool.put("fields", List.of("Id"));
        customer.put("tools", List.of(tool));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", "true");

        ModelParameterProcessor.process(model(customer), parameters);

        assertFalse(tool.containsKey("rolesJava"));

        tool.put("fields", List.of("Id", "Gone"));
        Map<String, Object> again = parameters();
        again.put("javaRuntime", "true");
        IllegalStateException refusal =
                assertThrows(IllegalStateException.class, () -> ModelParameterProcessor.process(model(customer), again));
        assertTrue(refusal.getMessage()
                          .contains("[Gone]"),
                refusal.getMessage());
    }

    /**
     * #8784: a page names an entity by its menu label inside a single-quoted JavaScript string, so the
     * label arrives escaped for one - and for the double-quoted attribute the string may sit in
     * (#10007). #9494: an entity without a menu label is named by the plural its catalog writes, in the
     * pages and in its perspective descriptor alike.
     */
    @Test
    void theMenuLabelIsEscapedForAJavaScriptString() {
        Map<String, Object> report = entity("SalesByOwner", "Reports");
        report.put("menuLabel", "Owner's sales");
        Map<String, Object> plain = entity("PurchaseOrder", "PurchaseOrders");

        ModelParameterProcessor.process(model(report, plain), parameters());

        assertEquals("Owner\\u0027s sales", report.get("menuLabelJs"));
        assertEquals("Purchase Orders", plain.get("menuLabel"));
        assertEquals("Purchase Orders", plain.get("menuLabelJs"));
        assertEquals("Purchase Orders", plain.get("menuLabelJson"));
    }

    /** The condition over the lines (#7560) renders against the loop's `item`, a decimal by value. */
    @Test
    void aRequiredWhenOverTheLinesRendersItsItemConditionByValue() {
        Map<String, Object> check = new LinkedHashMap<>();
        check.put("kind", "requiredWhen");
        check.put("status", "2");
        check.put("statusProperty", "Status");
        check.put("valueExpression", "entity.VatGround");
        check.put("message", "needs a ground");
        Map<String, Object> term = new LinkedHashMap<>();
        term.put("owner", "item");
        term.put("property", "VatRate");
        term.put("equal", Boolean.TRUE);
        term.put("type", "decimal");
        term.put("value", "0");
        term.put("numericKey", Boolean.FALSE);
        check.put("whenAnyItem", List.of(term));
        Map<String, Object> entity = entity("Invoice", "Invoices", property("VatGround", "VARCHAR"));
        entity.put("checks", List.of(check));
        Map<String, Object> parameters = parameters();
        parameters.put("javaRuntime", Boolean.TRUE);

        ModelParameterProcessor.process(model(entity), parameters);

        assertEquals(
                "((item == null ? null : item.VatRate) != null && new java.math.BigDecimal(String.valueOf((item == null ? null : item.VatRate)))"
                        + ".compareTo(new java.math.BigDecimal(\"0\")) == 0)",
                check.get("anyItemJavaExpression"));
        assertNull(check.get("guardJavaExpression"), "no record-local condition was authored");
        assertEquals(List.of(check), entity.get("documentChecks"), "gated, so the repository's");
    }

    /**
     * A field's {@code emptyText} (dirigible #8605) is printed inside single-quoted JS literals and T()
     * arguments, so an apostrophe in it must not close the literal; a property without it gets no
     * escaped twin.
     */
    @Test
    void anEmptyTextIsEscapedForTheTemplates() {
        Map<String, Object> expiresOn = property("ExpiresOn", "DATE");
        expiresOn.put("widgetEmptyText", "Doesn't expire");
        Map<String, Object> name = property("Name", "VARCHAR");
        Map<String, Object> member = entity("Member", "Members", property("Id", "INTEGER"), expiresOn, name);

        ModelParameterProcessor.process(model(member), javaParameters());

        assertEquals("Doesn\\'t expire", expiresOn.get("widgetEmptyTextJs"));
        assertFalse(name.containsKey("widgetEmptyTextJs"), "nothing is emitted for a field without emptyText");
    }

    /**
     * The text seeds its own en-US catalog entry beside the label's, under the {@code _empty} suffix,
     * so a language catalog translates it like any label (dirigible #8605); a property without it seeds
     * nothing.
     */
    @Test
    void anEmptyTextSeedsItsCatalogEntryBesideTheLabel() {
        Map<String, Object> maxLoans = property("MaxLoans", "INTEGER");
        maxLoans.put("dataName", "MEMBER_MAX_LOANS");
        maxLoans.put("widgetLabel", "Loan limit");
        maxLoans.put("widgetEmptyText", "No limit");
        Map<String, Object> nickname = property("Nickname", "VARCHAR");
        nickname.put("dataName", "MEMBER_NICKNAME");
        Map<String, Object> member = entity("Member", "Members", property("Id", "INTEGER"), maxLoans, nickname);
        member.put("dataName", "MEMBER");
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model(member), catalog);

        @SuppressWarnings("unchecked")
        Map<String, Object> texts = (Map<String, Object>) catalog.get("t");
        assertEquals("Loan limit", texts.get("MEMBER_MAX_LOANS"));
        assertEquals("No limit", texts.get("MEMBER_MAX_LOANS_empty"));
        assertTrue(texts.containsKey("MEMBER_NICKNAME"));
        assertFalse(texts.containsKey("MEMBER_NICKNAME_empty"), "no _empty entry for a property without emptyText");
    }

    /**
     * A create-from dialog's texts the intent writes onto the model land in the catalog's
     * {@code actionTexts} section as they are nested (#9197), beside the action labels, so a language
     * catalog translates the dialog under the key its descriptor names; a model without them gets no
     * section.
     */
    @Test
    void theCustomActionTextsSeedTheCatalogsActionTextsSection() {
        Map<String, Object> texts = Map.of("record-callback", Map.of("description", "Records the call about ticket {number}.", "submit",
                "Record", "help", Map.of("Outcome", "In a sentence.")));
        Map<String, Object> model = model(entity("Ticket", "Tickets", property("Id", "INTEGER")));
        model.put("customActionTexts", texts);
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model, catalog);

        assertEquals(texts, catalog.get("actionTexts"));
        Map<String, Object> plain = new LinkedHashMap<>();
        ModelTranslations.fillEntityCatalog(model(entity("Ticket", "Tickets", property("Id", "INTEGER"))), plain);
        assertFalse(plain.containsKey("actionTexts"));
    }

    /**
     * The notify blocks' texts the intent writes onto the model land in the catalog's {@code mail}
     * section as they are nested (#8787), so a language catalog translates a mail under the key its
     * generated sender resolves; a model without them gets no section.
     */
    @Test
    void theMailTextsSeedTheCatalogsMailSection() {
        Map<String, Object> mailTexts = Map.of("transitions", Map.of("VoidInvoice", Map.of("subject", "Invoice {number} was voided")));
        Map<String, Object> model = model(entity("Invoice", "Invoices", property("Id", "INTEGER")));
        model.put("mailTexts", mailTexts);
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model, catalog);

        assertEquals(mailTexts, catalog.get("mail"));
        Map<String, Object> plain = new LinkedHashMap<>();
        ModelTranslations.fillEntityCatalog(model(entity("Invoice", "Invoices", property("Id", "INTEGER"))), plain);
        assertFalse(plain.containsKey("mail"));
    }

    /**
     * The texts the postings and create-froms write into records land in the catalog's {@code postings}
     * and {@code generates} sections as they are nested (#9697), so a language catalog translates a
     * written text under the key its generated code resolves.
     */
    @Test
    void theWrittenTextsSeedTheCatalogsPostingsAndGeneratesSections() {
        Map<String, Object> postings = Map.of("salesInvoicePosting", Map.of("note", "Sales invoice {number}"));
        Map<String, Object> generates =
                Map.of("invoiceFromTimesheet", Map.of("lines", Map.of("1", Map.of("name", "Services for {period}"))));
        Map<String, Object> model = model(entity("Invoice", "Invoices", property("Id", "INTEGER")));
        model.put("writtenTexts", Map.of("postings", postings, "generates", generates));
        Map<String, Object> catalog = new LinkedHashMap<>();

        ModelTranslations.fillEntityCatalog(model, catalog);

        assertEquals(postings, catalog.get("postings"));
        assertEquals(generates, catalog.get("generates"));
    }

    /**
     * A {@code related:} register column over a field declaring {@code emptyText} carries the text, raw
     * and JS-escaped, so the register's cell prints it instead of the em dash (dirigible #8605).
     */
    @Test
    void aRelatedColumnCarriesTheEmptyText() {
        Map<String, Object> column = property("ReturnedOn", "DATE");
        column.put("widgetEmptyText", "Isn't back");
        column.put("dataName", "LOAN_RETURNED_ON");
        Map<String, Object> campaign = entity("Campaign", "Campaigns", property("Id", "INTEGER"));
        campaign.put("relatedEntities", List.of(register("CampaignCost", "Costs", column)));

        ModelParameterProcessor.process(model(campaign), javaParameters());

        Map<String, Object> resolved = registerColumn(campaign);
        assertEquals("Isn't back", resolved.get("emptyText"));
        assertEquals("Isn\\'t back", resolved.get("emptyTextJs"));
        assertEquals(Boolean.TRUE, resolved.get("date"));
    }
}
