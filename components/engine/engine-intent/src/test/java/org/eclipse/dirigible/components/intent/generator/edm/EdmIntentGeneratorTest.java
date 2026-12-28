/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator.edm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.ide.template.service.model.JavaLiterals;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * Verifies the cross-model + faithfulness output of {@link EdmIntentGenerator} against the Billing
 * example {@code .intent} files: a PROJECTION entity per cross-model target, an integer FK +
 * dropdown on the consuming side, no perspective leakage from projections, and the unique /
 * calculated / audit attributes. Drives the convention-fallback path (no repository); the
 * owner-model-reading path and the generated tables / controllers are covered by the integration
 * test.
 */
class EdmIntentGeneratorTest {

    @SuppressWarnings("unchecked")
    @Test
    void customerEmitsCrossModelProjectionsAndForeignKeys() {
        Map<String, Object> model = buildFromResource("/billing/customers.intent", "customers");
        List<Map<String, Object>> entities = entities(model);

        Map<String, Object> country = entityByName(entities, "Country");
        assertNotNull(country, "a Country projection entity must be emitted");
        assertEquals("PROJECTION", country.get("type"));
        assertEquals("/countries/countries.model", country.get("projectionReferencedModel"),
                "the projection path must name only the owner project + model - no workspace segment (#6423)");
        assertEquals("Country", country.get("projectionReferencedEntity"));
        // A projection must stay out of this app's navigation - no perspective.
        assertEquals("", country.get("perspectiveName"));
        assertEquals("false", country.get("generateDefaultRoles"));
        assertNull(country.get("roleRead"));

        Map<String, Object> customer = entityByName(entities, "Customer");
        assertEquals("true", customer.get("generateDefaultRoles"));
        Map<String, Object> countryFk = propertyByName(customer, "Country");
        assertEquals("INTEGER", countryFk.get("dataType"));
        assertEquals("DROPDOWN", countryFk.get("widgetType"));
        assertEquals("ASSOCIATION", countryFk.get("relationshipType"));
        assertEquals("Country", countryFk.get("relationshipEntityName"));
        assertEquals("Id", countryFk.get("widgetDropDownKey"));
        assertEquals("Name", countryFk.get("widgetDropDownValue"));

        // No perspective should be generated for a projection target.
        List<Map<String, Object>> perspectives = (List<Map<String, Object>>) ((Map<String, Object>) model.get("model")).get("perspectives");
        assertTrue(perspectives.stream()
                               .noneMatch(p -> "Country".equals(p.get("name"))),
                "projection targets must not create perspectives");

        // uuid carries the unique constraint and is platform-generated on create (no custom action);
        // the four audit columns are present.
        assertEquals("true", propertyByName(customer, "Uuid").get("dataUnique"));
        assertEquals("true", propertyByName(customer, "Uuid").get("generatedUuid"));
        // A plain `type: uuid` field carries no numbering marker - it may be seeded/imported (#7548).
        assertNull(propertyByName(customer, "Uuid").get("numberStampOnIssue"));
        assertEquals("CREATED_AT", propertyByName(customer, "CreatedAt").get("auditType"));
        assertEquals("UPDATED_BY", propertyByName(customer, "UpdatedBy").get("auditType"));

        // The entity's navigation group flows to perspectiveNavId (the shared-shell groupId).
        assertEquals("master-data", customer.get("perspectiveNavId"));
    }

    /**
     * An {@code identity:} field is stored trimmed and lower-cased - the form the login is compared in
     * - through the repository's normalize, so its plain unique key refuses the same address typed in
     * another case. A transform that leaves another form is refused.
     */
    @Test
    void anIdentityIsStoredTrimmedAndLowerCased() {
        String yaml = """
                name: staff
                entities:
                  - name: Employee
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string, length: 100, unique: true }
                      - { name: code, type: string, length: 10, unique: true }
                  - name: Contact
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string, length: 100 }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "staff"));
        Map<String, Object> email = propertyByName(entityByName(entities, "Employee"), "Email");
        assertEquals("true", email.get("dataUnique"));
        assertNull(email.get("dataUniqueIgnoreCase"));
        assertEquals("true", email.get("normalizeTrim"));
        assertEquals("lower", email.get("normalizeCase"));
        assertNull(propertyByName(entityByName(entities, "Employee"), "Code").get("normalizeCase"));
        assertEquals("lower", propertyByName(entityByName(entities, "Contact"), "Email").get("normalizeCase"));

        IntentValidationException upper = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(yaml.replace("{ name: email, type: string, length: 100 }",
                        "{ name: email, type: string, length: 100, normalize: upper }")));
        assertTrue(upper.getIssues()
                        .contains("entity [Contact] identity [email] is stored trimmed and lower-cased to match the login"
                                + " - its normalize may not list upper or strip"),
                upper.getIssues()
                     .toString());
    }

    /**
     * {@code unique: { ignoreCase: true }} (#8095) keeps the column's UNIQUE and adds the marker the
     * repository's case-insensitive check is generated from; {@code unique: true} is the same key
     * without it, and the object form is refused on a field with no letter case.
     */
    @Test
    void uniqueIgnoreCaseEmitsTheCaseInsensitiveMarker() {
        String yaml = """
                name: staff
                entities:
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: username, type: string, length: 50, unique: { ignoreCase: true } }
                      - { name: code, type: string, length: 10, unique: true }
                      - { name: badge, type: string, length: 10, unique: false }
                """;
        Map<String, Object> employee =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "staff")), "Employee");
        assertEquals("true", propertyByName(employee, "Username").get("dataUnique"));
        assertEquals("true", propertyByName(employee, "Username").get("dataUniqueIgnoreCase"));
        assertEquals("true", propertyByName(employee, "Code").get("dataUnique"));
        assertNull(propertyByName(employee, "Code").get("dataUniqueIgnoreCase"));
        assertNull(propertyByName(employee, "Badge").get("dataUnique"));

        IntentValidationException onInteger = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(yaml.replace("{ name: code, type: string, length: 10, unique: true }",
                        "{ name: code, type: integer, unique: { ignoreCase: true } }")));
        assertTrue(onInteger.getIssues()
                            .contains(
                                    "entity [Employee] field [code] unique ignoreCase applies to a string/text field - got type [integer]"),
                onInteger.getIssues()
                         .toString());
        IntentValidationException unknownKey = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(yaml.replace("ignoreCase: true", "caseInsensitive: true")));
        assertTrue(unknownKey.getIssues()
                             .stream()
                             .anyMatch(issue -> issue.contains("unknown key [caseInsensitive]")),
                unknownKey.getIssues()
                          .toString());
    }

    @Test
    void numberFieldEmitsStampMarkers() {
        String yaml = """
                name: billing
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, number: { series: SalesInvoice, stampOn: issue } }
                  - name: Proforma
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, number: { series: Proforma, stampOn: create } }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> entities = entities(model);

        // stampOn: issue -> a UUID placeholder on create (reusing the uuid auto-fill) + the series markers.
        Map<String, Object> siNumber = propertyByName(entityByName(entities, "SalesInvoice"), "Number");
        assertEquals("SalesInvoice", siNumber.get("numberSeries"));
        assertEquals("true", siNumber.get("generatedUuid"));
        assertNull(siNumber.get("numberStampOnCreate"));
        // ...and is marked apart from a plain `type: uuid` field (#7548): the generated repository must
        // discard a client-supplied placeholder value on create, which a legitimately seeded/imported
        // uuid field must not.
        assertEquals("true", siNumber.get("numberStampOnIssue"));

        // stampOn: create -> the real number is stamped on insert (numberStampOnCreate), no placeholder.
        Map<String, Object> pfNumber = propertyByName(entityByName(entities, "Proforma"), "Number");
        assertEquals("true", pfNumber.get("numberStampOnCreate"));
        assertNull(pfNumber.get("generatedUuid"));
        assertNull(pfNumber.get("numberStampOnIssue"));
        // Neither carries a documentary `numberStampOn`: an attribute no template and no generation
        // stage reads is a liability, not documentation (#6543).
        assertNull(siNumber.get("numberStampOn"));
        assertNull(pfNumber.get("numberStampOn"));
        // The model carries the series REFERENCE and (optionally) the partition - never the shape. The
        // prefix and width live in the .numbers artefact and the tenant's settings, so one application
        // serves jurisdictions with different conventions without being regenerated.
        assertEquals("Proforma", pfNumber.get("numberSeries"));
        assertNull(pfNumber.get("numberFormat"), "the model must not carry a number format");
        assertNull(pfNumber.get("numberScope"), "the model must not carry a scope/token list");
    }

    @SuppressWarnings("unchecked")
    @Test
    void processUserTasksEmitTheirLabelCatalogMap() {
        String yaml = """
                name: orders
                entities:
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                processes:
                  - name: OrderApproval
                    trigger: { onCreate: Order }
                    steps:
                      - name: managerReview
                        kind: userTask
                        args: { assignee: manager, form: ApproveOrder }
                forms:
                  - name: ApproveOrder
                    forEntity: Order
                    fields: [total]
                    actions: [approve]
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "orders");
        Map<String, Object> body = (Map<String, Object>) model.get("model");
        // Keyed by the authored step name (the customActionLabels convention); the value is the
        // humanized runtime task name, so the reverse map baked into config.js lets a view resolve
        // an inbox task's name to <project>:<model>-model.processes.<step name> by exact match.
        Map<String, String> labels = (Map<String, String>) body.get("processTaskLabels");
        assertNotNull(labels, "a process with user tasks must put processTaskLabels on the .model root");
        assertEquals("Manager Review", labels.get("managerReview"));
    }

    /**
     * A create-from dialog's texts (#9197) reach the {@code .model} root by action name, as the
     * catalog's {@code actionTexts} section nests them; a model that declares none carries no key.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aCreateFromsDialogTextsReachTheModelForTheCatalog() {
        String yaml = """
                name: support
                entities:
                  - name: Ticket
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: Callback
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: outcome, type: string }
                    relations:
                      - { name: Ticket, kind: manyToOne, to: Ticket }
                generates:
                  - name: record-callback
                    from: Ticket
                    to: Callback
                    map: { Ticket: id }
                """;
        String texts = """
                    description: "Records the call about ticket {number}."
                    submit: Record
                    prompt:
                      - { field: outcome, help: "In a sentence." }
                """;
        Map<String, Object> body = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml + texts), "proj")
                                                                           .get("model");
        assertEquals(Map.of("record-callback", Map.of("description", "Records the call about ticket {number}.", "submit", "Record", "help",
                Map.of("Outcome", "In a sentence."))), body.get("customActionTexts"));
        Map<String, Object> plain = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "proj")
                                                                            .get("model");
        assertNull(plain.get("customActionTexts"));
    }

    /**
     * A call action's dialog texts (#9495) reach the catalog's {@code actionTexts} beside a
     * create-from's: its sentences, and per prompt input its caption, help and options.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aCallActionsDialogTextsReachTheModelForTheCatalog() {
        String yaml =
                """
                        name: helpdesk
                        entities:
                          - name: Ticket
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: subject, type: string }
                        actions:
                          - name: ReopenTicket
                            forEntity: Ticket
                            confirm: "Reopen {subject}?"
                            call: { method: PUT, path: "/services/java/helpdesk/custom/api/TicketApi/tickets/{id}/reopen" }
                          - name: EscalateTicket
                            forEntity: Ticket
                            description: Sends the ticket to the second line.
                            submit: Escalate
                            success: Escalation requested
                            prompt:
                              - { name: level, type: select, label: Level, help: How urgent it is., options: [ { value: high, label: High, help: Within the hour. }, { value: low } ] }
                            call: { method: POST, path: "/services/java/helpdesk/custom/api/TicketApi/tickets/{id}/escalations" }
                          - name: OpenNotes
                            forEntity: Ticket
                            page: /services/web/helpdesk/notes.html
                        """;
        Map<String, Object> body = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "proj")
                                                                           .get("model");
        Map<String, Object> texts = (Map<String, Object>) body.get("customActionTexts");
        assertEquals(Map.of("confirm", "Reopen {subject}?"), texts.get("ReopenTicket"));
        assertEquals(Map.of("description", "Sends the ticket to the second line.", "submit", "Escalate", "success", "Escalation requested",
                "label", Map.of("level", "Level"), "help", Map.of("level", "How urgent it is."), "options",
                Map.of("level", Map.of("high", "High", "low", "low")), "optionHelp", Map.of("level", Map.of("high", "Within the hour."))),
                texts.get("EscalateTicket"));
        assertFalse(texts.containsKey("OpenNotes"), "a page action has no dialog");
    }

    /**
     * Every notify block's texts reach the catalog's mail section (#8787), nested by call site, with
     * the authored placeholders kept as the parameters a translation may move.
     */
    @SuppressWarnings("unchecked")
    @Test
    void notifyBlocksEmitTheirMailTextsByCallSite() {
        String yaml = """
                name: orders
                entities:
                  - name: OrderStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 20 }
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 20 }
                      - { name: email, type: string, length: 100 }
                    relations:
                      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                notifications:
                  - name: orderPlaced
                    event: { onCreate: Order }
                    to: email
                    subject: "Order {number}"
                    body: "Your order {number} is placed."
                    html: "<p>Order <b>{number}</b></p>"
                transitions:
                  - name: CloseOrder
                    forEntity: Order
                    from: [1]
                    setStatus: 2
                    notify: { to: email, subject: "Order {number} closed", body: "Closed." }
                schedules:
                  - name: orderReminder
                    cron: "0 0 8 * * ?"
                    entity: Order
                    notify: { to: email, subject: "Order {number} reminder", body: "Still open." }
                processes:
                  - name: Fulfil
                    trigger: { onCreate: Order }
                    steps:
                      - name: mailOrder
                        kind: serviceTask
                        args:
                          notify: { to: email, subject: "Order {number} shipped", body: "Shipped." }
                          next: done
                      - { name: done, kind: end }
                seeds:
                  - name: statuses
                    entity: OrderStatus
                    rows:
                      - { id: 1, name: Open }
                      - { id: 2, name: Closed }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "orders");
        Map<String, Object> mail = (Map<String, Object>) ((Map<String, Object>) model.get("model")).get("mailTexts");
        assertNotNull(mail, "a model with notify blocks must put mailTexts on the .model root");
        assertEquals(Map.of("subject", "Order {number}", "body", "Your order {number} is placed.", "html", "<p>Order <b>{number}</b></p>"),
                ((Map<String, Object>) mail.get("notifications")).get("orderPlaced"));
        assertEquals(Map.of("subject", "Order {number} closed", "body", "Closed."),
                ((Map<String, Object>) mail.get("transitions")).get("CloseOrder"));
        assertEquals(Map.of("subject", "Order {number} reminder", "body", "Still open."),
                ((Map<String, Object>) mail.get("schedules")).get("orderReminder"));
        Map<String, Object> steps = (Map<String, Object>) mail.get("steps");
        assertEquals(Map.of("subject", "Order {number} shipped", "body", "Shipped."),
                ((Map<String, Object>) steps.get("Fulfil")).get("mailOrder"));
    }

    @Test
    void aModelWithoutNotifyBlocksCarriesNoMailTexts() {
        String yaml = """
                name: orders
                entities:
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "orders");
        assertNull(((Map<?, ?>) model.get("model")).get("mailTexts"));
    }

    @Test
    void crossModelProjectionCellIsMarkedProjectionInTheEdmDiagram() {
        IntentModel parsed = IntentParser.parse(readResource("/billing/customers.intent"));
        String edm = EdmIntentGenerator.buildEdmXmlForTest(parsed, "customers");

        // The mxGraph diagram <Entity> cell for a cross-model reference must carry
        // entityType="PROJECTION" (+ the reference attrs) so the EDM editor renders it as a projection,
        // not as a plain owned PRIMARY entity box.
        int cell = edm.indexOf("<Entity name=\"Country\"");
        assertTrue(cell >= 0, "the Country projection cell must be present in the mxGraph diagram");
        int end = edm.indexOf("/>", cell);
        String countryCell = edm.substring(cell, end);
        assertTrue(countryCell.contains("entityType=\"PROJECTION\""),
                "the cross-model Country cell must be entityType=PROJECTION, was: " + countryCell);
        assertTrue(countryCell.contains("projectionReferencedEntity=\"Country\""), "the projection cell must carry its referenced entity");

        // The enclosing <mxCell> must carry style="projection" - the EDM editor colors an entity purely
        // from the cell style on load, so without it the projection renders as the default blue (#6333).
        assertTrue(mxCellTagFor(edm, "Country").contains("style=\"projection\""),
                "the PROJECTION cell must carry style=projection so the modeler colors it purple");

        // A locally-owned entity stays a plain cell (no entityType=PROJECTION) styled as the default blue.
        int owned = edm.indexOf("<Entity name=\"Customer\"");
        String customerCell = edm.substring(owned, edm.indexOf("/>", owned));
        assertTrue(!customerCell.contains("entityType=\"PROJECTION\""), "an owned entity must not be a projection cell");
        assertTrue(mxCellTagFor(edm, "Customer").contains("style=\"entity\""), "an owned PRIMARY entity must keep style=entity");
    }

    @Test
    void crossModelRelationDrawsAnEdgeToTheProjection() {
        IntentModel parsed = IntentParser.parse(readResource("/billing/customers.intent"));
        String edm = EdmIntentGenerator.buildEdmXmlForTest(parsed, "customers");

        // The EDM modeler draws the diagram purely from the <mxGraphModel> edges. A cross-model FK must
        // emit the same owner-FK -> projection-PK edge a same-model relation does, or the projection box
        // renders as a disconnected island with no arrow to its owning entity (#6335). Customer.Country
        // is a manyToOne into the countries model, so the FK property cell is ent_Customer_p_Country and
        // the edge targets the Country projection's primary-key cell (ent_Country_p_*).
        int edgeIdx = edm.indexOf("id=\"edge_Customer_Country\"");
        assertTrue(edgeIdx >= 0, "a diagram edge from the Customer FK to the Country projection must exist");
        String edge = edm.substring(edm.lastIndexOf("<mxCell", edgeIdx), edm.indexOf('>', edgeIdx) + 1);
        assertTrue(edge.contains("edge=\"1\""), "the cross-model link must be an mxGraph edge, was: " + edge);
        assertTrue(edge.contains("source=\"ent_Customer_p_Country\""),
                "the edge must start at the Customer Country FK property cell, was: " + edge);
        assertTrue(edge.contains("target=\"ent_Country_p_"), "the edge must point at the Country projection's PK cell, was: " + edge);
    }

    @Test
    void notNullPropertiesCarryDataNotNullSoTheModelerKeepsTheConstraint() {
        IntentModel parsed = IntentParser.parse(readResource("/billing/customers.intent"));
        String edm = EdmIntentGenerator.buildEdmXmlForTest(parsed, "customers");

        // The EDM editor's "Not null" checkbox binds to dataNotNull; a NOT NULL column must carry
        // dataNotNull="true" in its mxGraph <Property> cell exactly as a hand-modeled .edm does, or the
        // checkbox loads unchecked and a re-save drops the constraint via dataNullable="true" (#6332).
        // A required field and the primary key are both NOT NULL.
        assertTrue(propertyCell(edm, "Name").contains("dataNotNull=\"true\""),
                "a required field must carry dataNotNull=\"true\", was: " + propertyCell(edm, "Name"));
        assertTrue(propertyCell(edm, "Id").contains("dataNotNull=\"true\""),
                "a primary key must carry dataNotNull=\"true\", was: " + propertyCell(edm, "Id"));
        // A nullable field must NOT carry it, so its checkbox stays unchecked and it round-trips nullable.
        assertTrue(!propertyCell(edm, "Phone").contains("dataNotNull"),
                "a nullable field must not carry dataNotNull, was: " + propertyCell(edm, "Phone"));
    }

    private static String propertyCell(String edm, String propertyName) {
        int idx = edm.indexOf("<Property name=\"" + propertyName + "\"");
        assertTrue(idx >= 0, "the mxGraph <Property> cell for [" + propertyName + "] must be present");
        return edm.substring(idx, edm.indexOf("/>", idx));
    }

    @Test
    void entityCellsCarryTheModelerStylePerType() {
        // The EDM editor colors each entity solely from the mxCell style attribute (reconciled from
        // entityType only when the entity dialog re-saves, never on load). So an intent-generated .edm must
        // emit the same per-type style a hand-modeled one carries, or every entity loads as the default
        // blue "entity" style regardless of type (#6333). sales-invoices exercises all four types.
        IntentModel parsed = IntentParser.parse(readResource("/billing/sales-invoices.intent"));
        String edm = EdmIntentGenerator.buildEdmXmlForTest(parsed, "sales-invoices");

        assertTrue(mxCellTagFor(edm, "SalesInvoice").contains("style=\"entity\""), "a PRIMARY entity is styled entity (blue)");
        assertTrue(mxCellTagFor(edm, "SalesInvoiceItem").contains("style=\"dependent\""),
                "a composition-child DEPENDENT entity is styled dependent (darker blue)");
        assertTrue(mxCellTagFor(edm, "PaymentMethod").contains("style=\"setting\""), "a SETTING entity is styled setting (grey)");
        assertTrue(mxCellTagFor(edm, "CustomerPayment").contains("style=\"projection\""),
                "a cross-model PROJECTION entity is styled projection (purple)");

        // A PROJECTION entity's property rows carry the dedicated projectionproperty style, matching the
        // editor's own serialization; the other three types keep the default (unstyled) child cells.
        assertTrue(edm.contains("style=\"projectionproperty\""),
                "a PROJECTION entity's property cells must carry style=projectionproperty");
    }

    @Test
    void salesInvoiceModelsCrossModelNToMAndCalculatedNumber() {
        Map<String, Object> model = buildFromResource("/billing/sales-invoices.intent", "sales-invoices");
        List<Map<String, Object>> entities = entities(model);

        // The n:m intermediate is a DEPENDENT of SalesInvoice (local composition) and references
        // CustomerPayment cross-model with an Amount bridge field.
        Map<String, Object> link = entityByName(entities, "SalesInvoiceCustomerPayment");
        assertEquals("DEPENDENT", link.get("type"));
        Map<String, Object> paymentFk = propertyByName(link, "CustomerPayment");
        assertEquals("INTEGER", paymentFk.get("dataType"));
        assertEquals("DROPDOWN", paymentFk.get("widgetType"));
        assertEquals("CustomerPayment", paymentFk.get("relationshipEntityName"));
        assertNotNull(propertyByName(link, "Amount"), "the n:m bridge Amount field must be present");

        Map<String, Object> paymentProjection = entityByName(entities, "CustomerPayment");
        assertEquals("PROJECTION", paymentProjection.get("type"));
        assertEquals("/customer-payments/customer-payments.model", paymentProjection.get("projectionReferencedModel"));

        // The invoice number is a calculated property assigned on create.
        Map<String, Object> invoice = entityByName(entities, "SalesInvoice");
        Map<String, Object> number = propertyByName(invoice, "Number");
        assertEquals("true", number.get("isCalculatedProperty"));
        assertEquals("java.util.UUID.randomUUID().toString()", number.get("calculatedPropertyExpressionCreate"));

        // The local composition leg stays a normal relation (not cross-model), so the intermediate is a
        // detail of SalesInvoice and SalesInvoice itself owns a real table (PRIMARY).
        assertEquals("PRIMARY", invoice.get("type"));
        // Settings owned by this model are NOT projections (they generate their own tables here).
        assertNull(entityByName(entities, "PaymentMethod").get("projectionReferencedModel"));

        // SalesInvoice owns a composition child whose name ends in "Item" -> it renders with the document
        // (header-items) layout and names its line-items entity; the totals fields carry the aggregate
        // render hint (shown in the footer, not the header form).
        assertEquals("MANAGE_DOCUMENT", invoice.get("layoutType"), "a master with an *Item composition child uses the document layout");
        assertEquals("SalesInvoiceItem", invoice.get("documentItemsEntity"), "the document names its line-items entity");
        assertEquals("true", invoice.get("hasPrint"), "a document master gets a .print template, so it is flagged for a Print action");
        assertNull(entityByName(entities, "SalesInvoiceItem").get("hasPrint"), "a line-items child is not a document master - no Print");
        assertEquals("Sales Invoice", invoice.get("documentLabel"), "the document header label is the humanized master name");
        assertEquals("Sales Invoice Items", invoice.get("documentItemsLabel"), "the items label is the humanized + pluralized child name");
        assertEquals("true", propertyByName(invoice, "Total").get("aggregate"), "a field marked aggregate carries the footer render hint");
        assertEquals("true", propertyByName(invoice, "Net").get("aggregate"));
        assertNull(propertyByName(invoice, "Date").get("aggregate"), "a non-aggregate field must not carry the hint");
        // The items child itself stays a normal detail (its inline table + controller come from there).
        assertEquals("MANAGE_DETAILS", entityByName(entities, "SalesInvoiceItem").get("layoutType"));
    }

    /**
     * #7358: a Duplicate copied every ordinary user field, so "same invoice as last month" opened dated
     * last month, due last month, with last month's tax event. The object form of {@code duplicable}
     * says which fields the copy resets and which it assigns, and both halves have to reach the
     * document template - and survive the {@code .edm} round-trip, or an unrelated modeler save would
     * silently put the defect back.
     */
    @Test
    void duplicableObjectFormEmitsTheResetsAndTheDefaults() {
        String yaml = """
                name: sales-invoices
                entities:
                  - name: SalesInvoice
                    duplicable:
                      defaults: { date: now, note: "Copy", period: now, recordedAt: now }
                      reset: [due]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date, required: true }
                      - { name: due, type: date, calculatedActionOnCreate: custom.DueDate }
                      - { name: note, type: string }
                      - { name: period, type: month }
                      - { name: recordedAt, type: timestamp }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                """;
        IntentModel parsed = IntentParser.parse(yaml);

        Map<String, Object> invoice =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(parsed, "sales-invoices")), "SalesInvoice");
        assertEquals("true", invoice.get("duplicable"));
        assertEquals(List.of("Due"), invoice.get("duplicateReset"), "a reset is carried as the GENERATED property name");

        List<Map<String, Object>> defaults = (List<Map<String, Object>>) invoice.get("duplicateDefaults");
        assertEquals(4, defaults.size(), "every default reaches the template, in authored order");
        assertEquals("Date", defaults.get(0)
                                     .get("name"));
        assertEquals("date", defaults.get(0)
                                     .get("shape"),
                "now on a date field renders as today in that field's shape");
        assertEquals("Note", defaults.get(1)
                                     .get("name"));
        assertEquals("literal", defaults.get(1)
                                        .get("shape"));
        assertEquals("\"Copy\"", defaults.get(1)
                                         .get("js"),
                "a string literal reaches the page quoted, not bare");
        assertEquals("month", defaults.get(2)
                                      .get("shape"),
                "a month field gets the YYYY-MM shape, not a full date");
        // #7396: the shape is the AUTHORED type, not a narrowing of it - a timestamp property binds a
        // java.time.Instant, which the YYYY-MM-DD of a `date` shape does not fill.
        assertEquals("RecordedAt", defaults.get(3)
                                           .get("name"));
        assertEquals("timestamp", defaults.get(3)
                                          .get("shape"),
                "a timestamp field gets the instant shape, not a date");

        // Both keys are structured, so they must be written as JSON attributes rather than dropped -
        // what the .edm cannot say is lost on the next modeler save (#6826).
        String edm = EdmIntentGenerator.buildEdmXmlForTest(parsed, "sales-invoices");
        assertTrue(edm.contains("duplicateReset=\"[&quot;Due&quot;]\""), () -> "the .edm must carry the resets: " + edm);
        assertTrue(edm.contains("duplicateDefaults=\"["), () -> "the .edm must carry the defaults: " + edm);
    }

    /** The boolean shorthand must keep generating exactly what it always did - nothing extra. */
    @Test
    void duplicableShorthandEmitsNoRules() {
        String yaml = """
                name: sales-invoices
                entities:
                  - name: SalesInvoice
                    duplicable: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                  - name: SalesInvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                """;

        Map<String, Object> invoice = entityByName(
                entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales-invoices")), "SalesInvoice");

        assertEquals("true", invoice.get("duplicable"));
        assertNull(invoice.get("duplicateReset"));
        assertNull(invoice.get("duplicateDefaults"));
    }

    @Test
    void attachmentChildInjectsFileMetadataAndIsMarked() {
        String yaml = """
                name: docs
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: CompanyAttachment
                    function: Attachment
                    fields:
                      - { name: category, type: string, length: 50 }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company, composition: true, required: true }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "docs");
        List<Map<String, Object>> entities = entities(model);
        Map<String, Object> att = entityByName(entities, "CompanyAttachment");

        // Marked for the generated controller (upload/download verbs) + the Harmonia Attachments panel;
        // it stays a composition detail of its master (the master-detail wiring is unchanged).
        assertEquals("true", att.get("attachmentEntity"));
        assertEquals("MANAGE_DETAILS", att.get("layoutType"));

        // The standard file-metadata columns are injected (upload-set -> read-only); FileName is the
        // row's display title (shown on the list), StoragePath is the internal CMS reference.
        assertEquals("VARCHAR", propertyByName(att, "FileName").get("dataType"));
        assertEquals("true", propertyByName(att, "FileName").get("isReadOnlyProperty"));
        assertEquals("true", propertyByName(att, "FileName").get("widgetIsMajor"));
        assertEquals("BIGINT", propertyByName(att, "FileSize").get("dataType"));
        assertEquals("false", propertyByName(att, "StoragePath").get("widgetIsMajor"));
        assertNotNull(propertyByName(att, "ContentType"));
        assertNotNull(propertyByName(att, "Uuid"));
        // Implicitly audited - who uploaded when.
        assertEquals("CREATED_AT", propertyByName(att, "CreatedAt").get("auditType"));
        // Author-declared domain field preserved alongside the injected ones.
        assertNotNull(propertyByName(att, "Category"));

        // The author declares no primary key on an attachment child, so a generated integer Id is
        // synthesized (auto-increment) - otherwise the generated entity/controller would have no PK.
        Map<String, Object> id = propertyByName(att, "Id");
        assertEquals("true", id.get("dataPrimaryKey"));
        assertEquals("INTEGER", id.get("dataType"));
        assertEquals("true", id.get("dataAutoIncrement"));

        // A plain (non-attachment) entity carries no marker.
        assertNull(entityByName(entities, "Company").get("attachmentEntity"));
        // An attachment is editable (not read-only).
        assertNull(att.get("attachmentReadOnly"));
    }

    @Test
    void snapshotChildIsReadOnlyWithVersionAndFileMetadata() {
        String yaml = """
                name: docs
                entities:
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: SalesInvoiceCopy
                    function: Snapshot
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "docs");
        List<Map<String, Object>> entities = entities(model);
        Map<String, Object> snap = entityByName(entities, "SalesInvoiceCopy");

        // Marked as a file child AND read-only (copies are generated server-side, never uploaded/deleted).
        assertEquals("true", snap.get("attachmentEntity"));
        assertEquals("true", snap.get("attachmentReadOnly"));
        assertEquals("MANAGE_DETAILS", snap.get("layoutType"));

        // Same injected file metadata as an attachment...
        assertEquals("VARCHAR", propertyByName(snap, "FileName").get("dataType"));
        assertEquals("true", propertyByName(snap, "FileName").get("isReadOnlyProperty"));
        assertNotNull(propertyByName(snap, "StoragePath"));
        assertNotNull(propertyByName(snap, "Uuid"));
        // ...plus the synthesized generated Id...
        assertEquals("true", propertyByName(snap, "Id").get("dataPrimaryKey"));
        // ...plus a read-only, major Version carrying the DOCUMENT_VERSION widget.
        Map<String, Object> version = propertyByName(snap, "Version");
        assertEquals("INTEGER", version.get("dataType"));
        assertEquals("DOCUMENT_VERSION", version.get("widgetType"));
        assertEquals("true", version.get("isReadOnlyProperty"));
        assertEquals("true", version.get("widgetIsMajor"));
        // Implicitly audited.
        assertEquals("CREATED_AT", propertyByName(snap, "CreatedAt").get("auditType"));
    }

    @Test
    void dependsOnEmitsWidgetAttributesWithPrimaryKeyDefaults() {
        String yaml = """
                name: shop
                uses:
                  - { model: uoms }
                entities:
                  - name: Country
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: City
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Country, kind: manyToOne, to: Country }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: price, type: decimal }
                    relations:
                      - { name: UoM, kind: manyToOne, to: UoM, model: uoms }
                  - name: OrderItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal, dependsOn: { relation: Product, valueFrom: price } }
                    relations:
                      - { name: Product, kind: manyToOne, to: Product }
                      - { name: UoM, kind: manyToOne, to: UoM, model: uoms, dependsOn: { relation: Product, valueFrom: UoM } }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Country, kind: manyToOne, to: Country }
                      - { name: City, kind: manyToOne, to: City, dependsOn: { relation: Country, filterBy: Country } }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "shop");
        List<Map<String, Object>> entities = entities(model);

        // Cascade: City filtered by the selected Country; valueFrom defaults to the trigger's PK.
        Map<String, Object> city = propertyByName(entityByName(entities, "Customer"), "City");
        assertEquals("Country", city.get("widgetDependsOnProperty"));
        assertEquals("Country", city.get("widgetDependsOnEntity"));
        assertEquals("Id", city.get("widgetDependsOnValueFrom"), "valueFrom defaults to the trigger target's primary key");
        assertEquals("Country", city.get("widgetDependsOnFilterBy"));

        Map<String, Object> orderItem = entityByName(entities, "OrderItem");
        // Scalar auto-populate: price copied from the chosen Product; a field carries no filterBy.
        Map<String, Object> price = propertyByName(orderItem, "Price");
        assertEquals("Product", price.get("widgetDependsOnProperty"));
        assertEquals("Product", price.get("widgetDependsOnEntity"));
        assertEquals("Price", price.get("widgetDependsOnValueFrom"));
        assertNull(price.get("widgetDependsOnFilterBy"), "a scalar field has no option list to filter");

        // Narrow-to-referenced on a cross-model dependent: filterBy defaults to its own target's PK.
        Map<String, Object> uom = propertyByName(orderItem, "UoM");
        assertEquals("Product", uom.get("widgetDependsOnProperty"));
        assertEquals("UoM", uom.get("widgetDependsOnValueFrom"));
        assertEquals("Id", uom.get("widgetDependsOnFilterBy"), "filterBy defaults to the dependent's own target primary key");

        // An independent property carries none of the attributes.
        Map<String, Object> countryFk = propertyByName(entityByName(entities, "Customer"), "Country");
        assertNull(countryFk.get("widgetDependsOnProperty"));
    }

    /**
     * A City picker narrowed by the Country and by the Region when one is picked (#9619): the first
     * trigger keeps the scalar attributes a one-trigger picker has, and the rest are listed in
     * {@code widgetDependsOnMore} with their defaults resolved the same way.
     */
    @Test
    void severalDependsOnTriggersListTheOnesAfterTheFirst() {
        String yaml =
                """
                        name: places
                        entities:
                          - name: Country
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                          - name: Region
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                            relations:
                              - { name: Country, kind: manyToOne, to: Country }
                          - name: City
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                            relations:
                              - { name: Country, kind: manyToOne, to: Country }
                              - { name: Region, kind: manyToOne, to: Region }
                          - name: Address
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                            relations:
                              - { name: Country, kind: manyToOne, to: Country }
                              - { name: Region, kind: manyToOne, to: Region, dependsOn: { relation: Country, filterBy: Country } }
                              - { name: City, kind: manyToOne, to: City, dependsOn: [{ relation: Country, filterBy: Country }, { relation: Region, filterBy: Region }] }
                        """;
        Map<String, Object> address =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "places")), "Address");

        Map<String, Object> city = propertyByName(address, "City");
        assertEquals("Country", city.get("widgetDependsOnProperty"));
        assertEquals("Id", city.get("widgetDependsOnValueFrom"));
        assertEquals("Country", city.get("widgetDependsOnFilterBy"));
        assertEquals(List.of(Map.of("property", "Region", "valueFrom", "Id", "filterBy", "Region")), city.get("widgetDependsOnMore"));
        assertNull(propertyByName(address, "Region").get("widgetDependsOnMore"), "one trigger is emitted as it always was");
    }

    @Test
    void relationMajorFalseEmitsWidgetIsMajorFalseAndDefaultsTrue() {
        String yaml = """
                name: shop
                uses:
                  - { model: products }
                entities:
                  - name: Category
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: OrderItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Category, kind: manyToOne, to: Category }                             # default -> list column
                      - { name: Note, kind: manyToOne, to: Category, major: false }                   # local, off the list
                      - { name: Product, kind: manyToOne, to: Product, model: products, major: false } # cross-model, off the list
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "shop");
        Map<String, Object> item = entityByName(entities(model), "OrderItem");

        assertEquals("true", propertyByName(item, "Category").get("widgetIsMajor"), "a relation is a list column by default");
        assertEquals("false", propertyByName(item, "Note").get("widgetIsMajor"), "major:false keeps a local relation off the list table");
        assertEquals("false", propertyByName(item, "Product").get("widgetIsMajor"),
                "major:false keeps a cross-model relation off the list table");
    }

    /**
     * A to-one relation may derive its FK server-side, the counterpart of the field-level calculated
     * action: {@code init:} covers a FIXED default (a literal seed id) but never a DERIVED one - a
     * document's currency read off its company's base currency. The property must carry the same three
     * keys a calculated field emits, on BOTH the same-model and the cross-model relation builder,
     * because the DAO template's shared property loop is what turns them into
     * {@code entity.<Relation> = Beans.get(<class>.class).calculate(entity);}. A relation with no
     * action must stay untouched - the marker is what makes the template emit the call at all.
     */
    @Test
    void relationCalculatedActionEmitsTheServerSideCallOutOnBothRelationBuilders() {
        String yaml =
                """
                        name: shop
                        uses:
                          - { model: currencies }
                        entities:
                          - name: Company
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: name, type: string }
                          - name: Order
                            imports: |
                              import custom.shop.OrderCurrencyAction;
                              import custom.shop.OrderCompanyAction;
                            fields:
                              - { name: id, type: integer, primaryKey: true, generated: true }
                              - { name: name, type: string }
                            relations:
                              # cross-model: the FK is derived from another record on create
                              - { name: Currency, kind: manyToOne, to: Currency, model: currencies, calculatedActionOnCreate: OrderCurrencyAction }
                              # same-model, and the update slot as well
                              - { name: Company, kind: manyToOne, to: Company, calculatedActionOnCreate: OrderCompanyAction, calculatedActionOnUpdate: OrderCompanyAction }
                              - { name: Alternate, kind: manyToOne, to: Company }
                        """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "shop");
        Map<String, Object> order = entityByName(entities(model), "Order");

        Map<String, Object> currency = propertyByName(order, "Currency");
        assertEquals("true", currency.get("isCalculatedProperty"), "the cross-model FK must be marked calculated");
        assertEquals("OrderCurrencyAction", currency.get("calculatedActionOnCreate"));
        assertNull(currency.get("calculatedActionOnUpdate"), "only the create slot was authored");
        assertEquals("INTEGER", currency.get("dataType"), "it stays an ordinary FK property - that is what the template assigns");

        Map<String, Object> company = propertyByName(order, "Company");
        assertEquals("true", company.get("isCalculatedProperty"), "the same-model FK must be marked calculated too");
        assertEquals("OrderCompanyAction", company.get("calculatedActionOnCreate"));
        assertEquals("OrderCompanyAction", company.get("calculatedActionOnUpdate"));

        Map<String, Object> alternate = propertyByName(order, "Alternate");
        assertNull(alternate.get("isCalculatedProperty"), "a relation with no action must not be marked calculated");
        assertNull(alternate.get("calculatedActionOnCreate"));
    }

    @Test
    void documentMasterWithACalendarViewKeepsTheDocumentLayoutAndAddsTheCalendar() {
        // #6547: a calendar/range view is an ADDITIONAL page - it must NOT replace the layout. A document
        // (header-items) master browsed on a calendar keeps MANAGE_DOCUMENT (so create/edit open the
        // document editor with its line items, Print and inline process tasks) and merely carries
        // calendarView + the calendar* metadata for the extra page.
        String yaml = """
                name: leave
                entities:
                  - name: LeaveRequest
                    view: range
                    calendar: { start: fromDate, end: toDate }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: fromDate, type: date }
                      - { name: toDate, type: date }
                  - name: LeaveRequestItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date }
                    relations:
                      - { name: LeaveRequest, kind: manyToOne, to: LeaveRequest, composition: true, required: true }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "leave");
        List<Map<String, Object>> entities = entities(model);
        Map<String, Object> request = entityByName(entities, "LeaveRequest");
        assertEquals("MANAGE_DOCUMENT", request.get("layoutType"), "view: range no longer overrides the document layout");
        assertEquals("LeaveRequestItem", request.get("documentItemsEntity"));
        assertEquals("true", request.get("calendarView"), "the calendar rides alongside the layout as an additional page");
        assertEquals("FromDate", request.get("calendarStartProperty"));
        assertEquals("ToDate", request.get("calendarEndProperty"));
        assertEquals("true", request.get("calendarRange"));
        assertEquals("true", request.get("hasPrint"), "a document master keeps its Print flag");
    }

    @Test
    void monthAndWeekMapToVarcharWithTheirPickerWidgets() {
        String yaml = """
                name: planning
                entities:
                  - name: Plan
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: period, type: month }
                      - { name: sprint, type: week }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "planning");
        Map<String, Object> plan = entityByName(entities(model), "Plan");

        // Both are stored as VARCHAR (indistinguishable at the JDBC level), so the picker widget is
        // chosen from the logical type - the crux of the feature.
        Map<String, Object> period = propertyByName(plan, "Period");
        assertEquals("VARCHAR", period.get("dataType"));
        assertEquals("MONTH", period.get("widgetType"));
        assertEquals("7", period.get("dataLength"), "a month column is sized for YYYY-MM");

        Map<String, Object> sprint = propertyByName(plan, "Sprint");
        assertEquals("VARCHAR", sprint.get("dataType"));
        assertEquals("WEEK", sprint.get("widgetType"));
        assertEquals("8", sprint.get("dataLength"), "a week column is sized for YYYY-Www");
    }

    /**
     * A text field is a wide VARCHAR, not a CLOB: the generated entity declares the same length, so the
     * entity layer's Hibernate mapping agrees with the column instead of rewriting it to its own
     * default (which silently made every text column a varchar(255)). Its widget still comes from the
     * logical type, since the column type no longer tells them apart.
     */
    @Test
    void textFieldIsAWideVarcharWithATextareaWidget() {
        String yaml = """
                name: ledger
                entities:
                  - name: Note
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: body, type: text }
                      - { name: excerpt, type: text, length: 500 }
                      - { name: title, type: string }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        Map<String, Object> note = entityByName(entities(model), "Note");

        Map<String, Object> body = propertyByName(note, "Body");
        assertEquals("VARCHAR", body.get("dataType"));
        assertEquals("4000", body.get("dataLength"));
        assertEquals("TEXTAREA", body.get("widgetType"));

        // An authored length still wins over the default.
        assertEquals("500", propertyByName(note, "Excerpt").get("dataLength"));

        // A plain string keeps its own default and widget.
        Map<String, Object> title = propertyByName(note, "Title");
        assertEquals("100", title.get("dataLength"));
        assertEquals("TEXTBOX", title.get("widgetType"));
    }

    @Test
    void immutableAlwaysEmitsTheAppendOnlyAttribute() {
        String yaml = """
                name: ledger
                entities:
                  - name: InvoiceSnapshot
                    immutable: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: payload, type: text }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        Map<String, Object> entry = entityByName(entities(model), "InvoiceSnapshot");
        assertEquals("true", entry.get("immutableAlways"));
        assertNull(entry.get("immutableStatusProperty"));
    }

    /**
     * {@code systemWritten: true} (dirigible #8503) rides the entity as the attribute the controllers
     * and pages read; it is not immutability (no {@code immutableAlways}, so a master delete still
     * cascades to it), a picker targeting it offers no inline create, and a system-written child of a
     * document is never its line items - not as the sole child, not by the {@code *Item} naming.
     */
    @Test
    void systemWrittenEmitsTheAttributeAndKeepsItOutOfEveryCreateAffordance() {
        String yaml = """
                name: bank
                entities:
                  - name: Statement
                    function: Document
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: StatementLinkItem
                    systemWritten: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Statement, kind: manyToOne, to: Statement, composition: true, required: true }
                  - name: Note
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Link, kind: manyToOne, to: StatementLinkItem }
                      - { name: Statement, kind: manyToOne, to: Statement }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "bank");
        List<Map<String, Object>> entities = entities(model);
        Map<String, Object> link = entityByName(entities, "StatementLinkItem");
        assertEquals("true", link.get("systemWritten"));
        assertNull(link.get("immutableAlways"), "system-written is not immutability - the master's cascade must still reach it");

        Map<String, Object> statement = entityByName(entities, "Statement");
        assertNull(statement.get("documentItemsEntity"), "a system-written child is never a document's line items");

        Map<String, Object> note = entityByName(entities, "Note");
        assertEquals("false", propertyByName(note, "Link").get("widgetInlineCreate"), "no inline create toward a system-written entity");
        assertNull(propertyByName(note, "Statement").get("widgetInlineCreate"), "an ordinary target keeps its inline create");

        IntentValidationException asItems = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(yaml.replace("systemWritten: true", "systemWritten: true\n    function: DocumentItem")));
        assertTrue(asItems.getIssues()
                          .stream()
                          .anyMatch(issue -> issue.startsWith(
                                  "entity [StatementLinkItem] declares systemWritten: true and function: DocumentItem")),
                asItems.getIssues()
                       .toString());
    }

    /**
     * A process {@code whenDeleted: refuse} lands on its TRIGGER entity as the guard the controller
     * reads (dirigible #7074); the default ({@code abort}) is a listener and puts nothing on the
     * entity.
     */
    @Test
    void whenDeletedRefuseEmitsTheProcessDeleteGuardOnTheTriggerEntity() {
        String yaml = """
                name: sales
                entities:
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                processes:
                  - name: OrderApproval
                    trigger: { onCreate: SalesOrder }
                    whenDeleted: refuse
                    steps:
                      - { name: confirm, kind: userTask, args: { assignee: manager, form: ConfirmOrder } }
                      - { name: end, kind: end }
                  - name: CustomerReview
                    trigger: { onCreate: Customer }
                    steps:
                      - { name: review, kind: userTask, args: { assignee: manager, form: ReviewCustomer } }
                      - { name: end, kind: end }
                forms:
                  - { name: ConfirmOrder, forEntity: SalesOrder, fields: [id], actions: [confirm] }
                  - { name: ReviewCustomer, forEntity: Customer, fields: [id], actions: [review] }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        assertEquals("OrderApproval:Order Approval", entityByName(entities(model), "SalesOrder").get("processDeleteGuards"));
        assertNull(entityByName(entities(model), "Customer").get("processDeleteGuards"));
    }

    /**
     * A status a {@code processes:} step writes is the FLOW's column: the trigger entity carries the
     * guard its controllers refuse a direct create/update with, plus the one status a create may still
     * name - the relation's {@code init:} (dirigible #7339). An entity whose status no flow writes is
     * untouched.
     */
    @Test
    void aProcessDrivenStatusIsEmittedAsWorkflowOwned() {
        String yaml = """
                name: vacations
                entities:
                  - name: RequestStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: VacationRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
                processes:
                  - name: Approval
                    trigger: { onCreate: VacationRequest }
                    steps:
                      - { name: decide, kind: userTask, args: { assignee: manager, form: DecideRequest } }
                      - { name: approve, kind: serviceTask, args: { setRelationField: Status, value: 3 } }
                      - { name: end, kind: end }
                forms:
                  - { name: DecideRequest, forEntity: VacationRequest, fields: [id], actions: [decide] }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "vacations");
        Map<String, Object> request = entityByName(entities(model), "VacationRequest");
        assertEquals("Status", request.get("workflowStatusProperty"));
        assertEquals("1", request.get("workflowStatusInitial"));
        // Same status nomenclature, no flow over it - an ordinary writable column.
        assertNull(entityByName(entities(model), "Employee").get("workflowStatusProperty"));
    }

    /**
     * A {@code transitions:} button claims the VALUES it sets, not the column (#7553): the button
     * carries its target seed id itself, so a plain PUT of that same value is a bypass of the button's
     * own {@code from:}/{@code when:} guards, not a parallel legitimate write - but a Void button says
     * nothing about who moves the record to any other status, so those stay ordinary edits. The
     * button's own write (the generated {@code Transition} controller) reaches the repository through
     * the targeted {@code updateProperty} primitive, never through the entity controller this guard
     * sits on, so refusing it here costs the button nothing.
     */
    @Test
    void aTransitionTargetedStatusIsEmittedAsWorkflowOwned() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                transitions:
                  - { name: void, forEntity: JournalEntry, from: [1], setStatus: 4, label: Void }
                  - { name: reject, forEntity: JournalEntry, from: [1], setStatus: 3, label: Reject }
                  - { name: rejectAgain, forEntity: JournalEntry, from: [2], setStatus: 3, label: Reject }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        Map<String, Object> entry = entityByName(entities(model), "JournalEntry");
        assertEquals("Status", entry.get("workflowStatusProperty"));
        assertEquals("1", entry.get("workflowStatusInitial"));
        // Ascending and de-duplicated: the controllers split it on ','.
        assertEquals("3,4", entry.get("workflowStatusValues"));
    }

    /**
     * An ungated {@code requiredWhen} conditioned on a status a button sets takes that status as its
     * gate (#7553): the button is the only way into it and writes through the repository, so a
     * controller-only rule would never run when the record is posted. A condition on any other status,
     * or on no status, keeps the controller routing (no {@code status} key).
     */
    @SuppressWarnings("unchecked")
    @Test
    void anUngatedRequiredWhenOnAButtonTargetIsGatedOnThatStatus() {
        String yaml = """
                name: ledger
                entities:
                  - name: DocStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Doc
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: party, type: string }
                      - { name: note, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: DocStatus, function: EntityStatus, init: 1 }
                    checks:
                      - { kind: requiredWhen, field: party, when: "Status == POSTED", message: "posted needs a party" }
                      - { kind: requiredWhen, field: party, when: "Status == DRAFT", message: "draft needs a party" }
                      - { kind: requiredWhen, field: note, when: "party == 'x'", message: "x needs a note" }
                transitions:
                  - { name: post, forEntity: Doc, from: [1], setStatus: 2, label: Post }
                seeds:
                  - name: doc-statuses
                    entity: DocStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: POSTED }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "Doc").get("checks");
        assertEquals("2", checks.get(0)
                                .get("status"));
        assertEquals("Status", checks.get(0)
                                     .get("statusProperty"));
        assertNull(checks.get(1)
                         .get("status"));
        assertNull(checks.get(2)
                         .get("status"));
    }

    /**
     * The same derivation for a status a workflow step writes (#7595): the step's setRelationField goes
     * through the repository too, so a controller-only rule would never run at approval - the hole
     * base-sales-invoices closed by hand with an explicit gate.
     */
    @SuppressWarnings("unchecked")
    @Test
    void anUngatedRequiredWhenOnAStepWrittenStatusIsGatedOnThatStatus() {
        String yaml = """
                name: leave
                entities:
                  - name: RequestStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Request
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: approver, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
                    checks:
                      - { kind: requiredWhen, field: approver, when: "Status == 3", message: "approved needs an approver" }
                      - { kind: requiredWhen, field: approver, when: "Status == 5", message: "nobody writes 5" }
                processes:
                  - name: Approval
                    trigger: { onCreate: Request }
                    steps:
                      - { name: approve, kind: serviceTask, args: { setRelationField: Status, value: 3 } }
                      - { name: end, kind: end }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "leave");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "Request").get("checks");
        assertEquals("3", checks.get(0)
                                .get("status"));
        assertNull(checks.get(1)
                         .get("status"));
    }

    /**
     * A process or roll-up that owns the whole column wins over a button's narrower claim: no
     * {@code workflowStatusValues}, so every direct status change is refused.
     */
    @Test
    void aButtonOnAFlowOwnedStatusLeavesTheWholeColumnRefused() {
        String yaml = """
                name: vacations
                entities:
                  - name: RequestStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: VacationRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus, init: 1 }
                processes:
                  - name: Approval
                    trigger: { onCreate: VacationRequest }
                    steps:
                      - { name: approve, kind: serviceTask, args: { setRelationField: Status, value: 3 } }
                      - { name: end, kind: end }
                transitions:
                  - { name: withdraw, forEntity: VacationRequest, from: [1], setStatus: 4, label: Withdraw }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "vacations");
        Map<String, Object> request = entityByName(entities(model), "VacationRequest");
        assertEquals("Status", request.get("workflowStatusProperty"));
        assertNull(request.get("workflowStatusValues"));
    }

    /**
     * A capacity roll-up's {@code status:} is the roll-up's column, exactly as a {@code processes:}
     * step's is the flow's (#7553): the roll-up recomputes it via the targeted {@code updateDerived}
     * primitive as payments arrive, so a plain PUT that jumps the invoice straight to PAID - or omits
     * the column and nulls it - bypasses that computation entirely.
     */
    @Test
    void aRollupOwnedStatusIsEmittedAsWorkflowOwned() {
        String yaml = """
                name: sales
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                      - { name: paid, type: decimal }
                      - { name: balance, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: Payment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: invoice, kind: manyToOne, to: Invoice }
                rollups:
                  - { name: invoicePaid, entity: Payment, via: invoice, field: paid, op: sum, of: amount,
                      capacity: total, balance: balance, status: Status, statusWhenFull: 3, statusWhenPartial: 4 }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        Map<String, Object> invoice = entityByName(entities(model), "Invoice");
        assertEquals("Status", invoice.get("workflowStatusProperty"));
        assertEquals("1", invoice.get("workflowStatusInitial"));
        assertNull(invoice.get("workflowStatusValues"));
    }

    @Test
    void immutableWhenEmitsStatusGuardAttributes() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    immutableWhen: "Status == 2 || Status == 3"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        Map<String, Object> entry = entityByName(entities(model), "JournalEntry");
        assertEquals("Status", entry.get("immutableStatusProperty"));
        assertEquals("2,3", entry.get("immutableStatusValues"));
    }

    @Test
    void periodLockEmitsBothHalvesOnTheEntitiesThatDeclareThem() {
        String yaml = """
                name: ledger
                entities:
                  - name: PeriodStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: AccountingPeriod
                    period: { start: startDate, end: endDate, closedWhen: "Status == CLOSED" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: startDate, type: date }
                      - { name: endDate, type: date }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus, init: 1 }
                  - name: JournalEntry
                    immutableInPeriod: { period: AccountingPeriod, date: entryDate }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: entryDate, type: date }
                seeds:
                  - name: period-statuses
                    entity: PeriodStatus
                    rows:
                      - { id: 1, name: OPEN }
                      - { id: 2, name: CLOSED }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        // The register contributes its own shape...
        Map<String, Object> period = entityByName(entities(model), "AccountingPeriod");
        assertEquals("StartDate", period.get("periodStartProperty"));
        assertEquals("EndDate", period.get("periodEndProperty"));
        assertEquals("Status", period.get("periodStatusProperty"));
        assertEquals("2", period.get("periodClosedValues"));
        // ...the guarded entity only which register locks it and which of its dates decides.
        Map<String, Object> entry = entityByName(entities(model), "JournalEntry");
        assertEquals("AccountingPeriod", entry.get("periodLockEntity"));
        assertEquals("EntryDate", entry.get("periodLockDateProperty"));
        assertNull(entry.get("periodStartProperty"));
        assertNull(period.get("periodLockEntity"));
    }

    /** A register of another model (#8687) travels as its owner's name; nothing local is looked up. */
    @Test
    void aPeriodLockOfAnotherModelCarriesTheOwnerModel() {
        String yaml = """
                name: cashdesk
                entities:
                  - name: CashOrder
                    immutableInPeriod: { period: FiscalPeriod, model: journal, date: date }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "cashdesk");
        Map<String, Object> order = entityByName(entities(model), "CashOrder");
        assertEquals("FiscalPeriod", order.get("periodLockEntity"));
        assertEquals("Date", order.get("periodLockDateProperty"));
        assertEquals("journal", order.get("periodLockModel"));
    }

    @Test
    void lifecycleEmitsTheStateMachineTheRepositoryEnforces() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                    lifecycle:
                      edges:
                        - { from: DRAFT,  to: [POSTED, CANCELLED] }
                        - { from: POSTED, to: [VOIDED] }
                seeds:
                  - name: entry-statuses
                    entity: EntryStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: POSTED }
                      - { id: 3, name: CANCELLED }
                      - { id: 4, name: VOIDED }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        Map<String, Object> entry = entityByName(entities(model), "JournalEntry");
        assertEquals("Status", entry.get("lifecycleStatusProperty"));
        assertEquals("1>2,1>3,2>4", entry.get("lifecycleEdges"));
        // The seeded names ride along so a rejection reads "cannot move from POSTED to DRAFT" - as
        // STRUCTURED pairs, because a name is authored prose and the `id=name,` join it used to be
        // mis-parsed on a comma and broke the generated Java literal on a quote (#7295).
        List<Map<String, Object>> statusNames = (List<Map<String, Object>>) entry.get("lifecycleStatusNameList");
        assertEquals(List.of("1", "2", "3", "4"), statusNames.stream()
                                                             .map(name -> name.get("id"))
                                                             .toList());
        assertEquals(List.of("DRAFT", "POSTED", "CANCELLED", "VOIDED"), statusNames.stream()
                                                                                   .map(name -> name.get("name"))
                                                                                   .toList());
        // With a declared start, a record cannot be CREATED mid-lifecycle either.
        assertEquals("1", entry.get("lifecycleInitialStatus"));
        // An entity without a lifecycle carries none of it.
        assertNull(entityByName(entities(model), "EntryStatus").get("lifecycleEdges"));
    }

    @Test
    void declaredPhasesReachTheModelSoTheRepositoryCanAnnounceThem() {
        String yaml = """
                name: inventory
                entities:
                  - name: StockMovement
                    phases: [costed, invoiced]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: costValue, type: decimal }
                  - name: Warehouse
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "inventory");

        assertEquals("costed,invoiced", entityByName(entities(model), "StockMovement").get("phases"));
        // An entity that announces nothing carries nothing - a model that says nothing generates
        // byte-identically to one written before the axis existed.
        assertNull(entityByName(entities(model), "Warehouse").get("phases"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void guardCheckEmitsKeyedAggregateGuard() {
        String yaml = """
                name: inventory
                entities:
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Store
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: StockMovement
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: Product, kind: manyToOne, to: Product }
                      - { name: Store, kind: manyToOne, to: Store }
                    checks:
                      - kind: guard
                        aggregate: onHand
                        minimum: 0
                        message: Insufficient stock
                        enabledBy: INVENTORY_BLOCK_NEGATIVE_STOCK
                  - name: ProductAvailability
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: onHand, type: decimal }
                    relations:
                      - { name: Product, kind: manyToOne, to: Product }
                      - { name: Store, kind: manyToOne, to: Store }
                aggregates:
                  - name: onHand
                    of: StockMovement
                    op: sum
                    sum: quantity
                    by: [Product, Store]
                    into: ProductAvailability
                    field: onHand
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "inventory");
        Map<String, Object> movement = entityByName(entities(model), "StockMovement");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) movement.get("checks");
        assertEquals(1, checks.size());
        Map<String, Object> guard = checks.get(0);
        assertEquals("guard", guard.get("kind"));
        assertEquals("Quantity", guard.get("sumField"));
        assertEquals("Id", guard.get("pk"));
        assertEquals("0", guard.get("minimum"));
        assertEquals("Insufficient stock", guard.get("message"));
        assertEquals("INVENTORY_BLOCK_NEGATIVE_STOCK", guard.get("enabledBy"));
        // The guard names the aggregate it protects, so the skip it logs for a row that belongs to no
        // key-tuple can be traced back to a declaration (#7180).
        assertEquals("onHand", guard.get("aggregate"));
        List<Map<String, String>> keys = (List<Map<String, String>>) guard.get("keys");
        assertEquals(2, keys.size());
        assertEquals("Product", keys.get(0)
                                    .get("key"));
        assertEquals("Store", keys.get(1)
                                  .get("key"));
        // No authored outcome = block: the write fails. The two non-blocking outcomes are asserted below.
        assertEquals("block", guard.get("outcome"));

        // The aggregate's SOURCE entity carries its grouping keys + pk, so the DAO can detect that a
        // key moved and let the aggregate repair the tuple the row left (there is no event for it).
        List<Map<String, String>> sourceKeys = (List<Map<String, String>>) movement.get("groupingKeys");
        assertEquals(2, sourceKeys.size(), "the aggregate source must carry every grouping key");
        assertEquals("Product", sourceKeys.get(0)
                                          .get("key"));
        assertEquals("Store", sourceKeys.get(1)
                                        .get("key"));
        assertEquals("Id", movement.get("groupingSourcePk"));
        // The TARGET is not a source, so it carries no rekey metadata.
        assertNull(entityByName(entities(model), "ProductAvailability").get("groupingKeys"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void rollupChildCarriesItsParentFkAsAGroupingKey() {
        String yaml = """
                name: orders
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: orderCount, type: integer }
                    relations:
                      - { name: orders, kind: oneToMany, to: Order }
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                rollups:
                  - { name: orderCount, entity: Order, via: Customer, field: orderCount, op: count }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "orders");
        // Re-parenting a roll-up child moves its rows between parents exactly as an aggregate key does,
        // so the child must carry the `via` FK too - the DAO compares it and publishes "-rekeyed", which
        // is the only signal the parent the child moved AWAY from ever gets (#6819).
        List<Map<String, String>> keys = (List<Map<String, String>>) entityByName(entities(model), "Order").get("groupingKeys");
        assertEquals(1, keys.size(), "a roll-up child must track its parent FK");
        assertEquals("Customer", keys.get(0)
                                     .get("key"));
        assertEquals("Id", entityByName(entities(model), "Order").get("groupingSourcePk"));
        // The PARENT of a roll-up is not grouped by anything - only the child moves.
        assertNull(entityByName(entities(model), "Customer").get("groupingKeys"));
    }

    /**
     * A settlement pairs a payment and an invoice by their match columns, so a corrected match value on
     * EITHER side (the payment, or the invoice, re-filed under another Customer) moves the allocation
     * between counterparties. Both must track those columns as grouping keys - the DAO's "-rekeyed"
     * publish is the only signal that side's re-key handler ever gets (#6864, #8964).
     */
    @Test
    @SuppressWarnings("unchecked")
    void aSettlementsMatchColumnsAreGroupingKeysOfBothSides() {
        String yaml = """
                name: settle
                entities:
                  - name: Invoice
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: date,  type: date }
                      - { name: total, type: decimal, precision: 18, scale: 2 }
                      - { name: paid,  type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: Payment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: date,   type: date }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: Customer
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 100 }
                  - name: InvoicePayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                      - { name: Payment, kind: manyToOne, to: Payment, required: true }
                settlements:
                  - { name: autoSettle, junction: InvoicePayment, invoice: Invoice, payment: Payment,
                      amount: amount, total: total, paid: paid, pot: amount, order: date,
                      match: [Customer] }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "settle");
        List<Map<String, String>> keys = (List<Map<String, String>>) entityByName(entities(model), "Payment").get("groupingKeys");
        assertEquals(1, keys.size(), "the payment must track its settlement match column");
        assertEquals("Customer", keys.get(0)
                                     .get("key"));
        List<Map<String, String>> invoiceKeys = (List<Map<String, String>>) entityByName(entities(model), "Invoice").get("groupingKeys");
        assertEquals(List.of("Customer"), invoiceKeys.stream()
                                                     .map(k -> k.get("key"))
                                                     .toList(),
                "an invoice re-filed under another customer must be noticed too (#8964)");
    }

    /**
     * The two non-blocking guard outcomes. Both PERSIST the row and mark it instead of failing the
     * write: {@code task} stamps a boolean marker that the entity's process decision branches on (the
     * credit-limit shape - the order is accepted, then parked on a hold step), {@code reject} forces
     * the EntityStatus FK (the leave-request shape - the request is filed, already rejected).
     */
    @SuppressWarnings("unchecked")
    @Test
    void guardOutcomeTaskAndRejectEmitTheirMarkerAndStatusWrite() {
        String yaml = """
                name: sales
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: OrderStatus
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 40 }
                  - name: Order
                    fields:
                      - { name: id,           type: integer, primaryKey: true, generated: true }
                      - { name: amount,       type: decimal }
                      - { name: withinCredit, type: boolean }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                    checks:
                      - kind: guard
                        aggregate: exposure
                        minimum: 0
                        outcome: task
                        marker: withinCredit
                        message: Over the credit limit
                  - name: Reservation
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: days, type: decimal }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                      - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
                    checks:
                      - kind: guard
                        aggregate: remaining
                        minimum: 0
                        outcome: reject
                        setStatus: 3
                        message: No allowance left
                  - name: Exposure
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: Allowance
                    fields:
                      - { name: id,        type: integer, primaryKey: true, generated: true }
                      - { name: remaining, type: decimal }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                aggregates:
                  - name: exposure
                    of: Order
                    op: sum
                    sum: amount
                    by: [Customer]
                    into: Exposure
                    field: total
                  - name: remaining
                    of: Reservation
                    op: sum
                    sum: days
                    by: [Customer]
                    into: Allowance
                    field: remaining
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");

        Map<String, Object> taskGuard = ((List<Map<String, Object>>) entityByName(entities(model), "Order").get("checks")).get(0);
        assertEquals("task", taskGuard.get("outcome"));
        assertEquals("WithinCredit", taskGuard.get("marker"));
        assertNull(taskGuard.get("statusProperty"), "a task outcome must not carry a status write");

        Map<String, Object> rejectGuard = ((List<Map<String, Object>>) entityByName(entities(model), "Reservation").get("checks")).get(0);
        assertEquals("reject", rejectGuard.get("outcome"));
        assertEquals("Status", rejectGuard.get("statusProperty"));
        assertEquals("3", rejectGuard.get("statusValue"));
        assertNull(rejectGuard.get("marker"), "a reject outcome must not carry a marker");
    }

    @Test
    void securedByDefaultEmitsGenerateDefaultRolesAndRoleNames() {
        String yaml = """
                name: library
                entities:
                  - name: Genre
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Book
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string, required: true }
                    relations:
                      - { name: Genre, kind: manyToOne, to: Genre }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "library");
        List<Map<String, Object>> entities = entities(model);

        Map<String, Object> book = entityByName(entities, "Book");
        assertEquals("true", book.get("generateDefaultRoles"));
        assertEquals("library.Book.BookReadOnly", book.get("roleRead"));
        assertEquals("library.Book.BookFullAccess", book.get("roleWrite"));

        Map<String, Object> genre = entityByName(entities, "Genre");
        assertEquals("true", genre.get("generateDefaultRoles"));
        assertEquals("Settings", genre.get("perspectiveName"));
        assertEquals("library.Genre.GenreReadOnly", genre.get("roleRead"));
        assertEquals("library.Genre.GenreFullAccess", genre.get("roleWrite"));
    }

    @Test
    void hierarchyEmitsTreeAndLeafOnlyAttributes() {
        String yaml = """
                name: ledger
                entities:
                  - name: Account
                    hierarchy: Parent
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, required: true, length: 10 }
                    relations:
                      - { name: Parent, kind: manyToOne, to: Account }
                  - name: JournalEntryItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                    relations:
                      - { name: Account, kind: manyToOne, to: Account, required: true, leafOnly: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        List<Map<String, Object>> entities = entities(model);
        // The tree edge on the entity itself: the self-relation's FK property, PascalCased.
        assertEquals("Parent", entityByName(entities, "Account").get("hierarchyProperty"));
        // The referencing FK carries the restriction plus the TARGET's tree-edge property, so the
        // picker can compute depth/leaves and the validation can count children.
        Map<String, Object> account = propertyByName(entityByName(entities, "JournalEntryItem"), "Account");
        assertEquals("true", account.get("widgetLeafOnly"));
        assertEquals("Parent", account.get("widgetHierarchyProperty"));
        // The self-FK itself carries neither.
        assertNull(propertyByName(entityByName(entities, "Account"), "Parent").get("widgetLeafOnly"));
    }

    /**
     * A tree edge (#7988) - declared with {@code tree: true}, or the {@code hierarchy:} edge - carries
     * {@code treeEdge} and the refusal's default text; any other relation carries neither, so a model
     * without a tree is emitted as before.
     */
    @Test
    void treeEdgesCarryTheFlagAndTheirRefusal() {
        String yaml = """
                name: projects
                entities:
                  - name: Account
                    hierarchy: Parent
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Parent, kind: manyToOne, to: Account }
                  - name: ProjectTask
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Parent, kind: manyToOne, to: ProjectTask, tree: true, treeMessage: "A task cannot sit under itself" }
                      - { name: Previous, kind: manyToOne, to: ProjectTask }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "projects"));

        Map<String, Object> taskParent = propertyByName(entityByName(entities, "ProjectTask"), "Parent");
        assertEquals("true", taskParent.get("treeEdge"));
        assertEquals("A task cannot sit under itself", taskParent.get("treeEdgeMessage"));
        Map<String, Object> accountParent = propertyByName(entityByName(entities, "Account"), "Parent");
        assertEquals("true", accountParent.get("treeEdge"));
        assertEquals("'Parent' cannot be this Account itself or one of its descendants - the Account hierarchy would become a cycle",
                accountParent.get("treeEdgeMessage"));
        Map<String, Object> previous = propertyByName(entityByName(entities, "ProjectTask"), "Previous");
        assertNull(previous.get("treeEdge"));
        assertNull(previous.get("treeEdgeMessage"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void checksEmitTemplateReadyMaps() {
        String yaml = """
                name: ledger
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: JournalEntry
                    checks:
                      - { kind: itemsSumEqual, over: [debit, credit], status: 2, message: "Must balance" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: EntryStatus, function: EntityStatus, init: 1 }
                  - name: JournalEntryItem
                    checks:
                      - { kind: exactlyOne, fields: [debit, credit], message: "Debit or credit" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: debit, type: decimal }
                      - { name: credit, type: decimal }
                    relations:
                      - { name: JournalEntry, kind: manyToOne, to: JournalEntry, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "ledger");
        List<Map<String, Object>> entities = entities(model);
        List<Map<String, Object>> entryChecks = (List<Map<String, Object>>) entityByName(entities, "JournalEntry").get("checks");
        assertEquals(1, entryChecks.size());
        Map<String, Object> sumCheck = entryChecks.get(0);
        // Everything the DAO template needs, precomputed: items entity + back-FK + gate + fields.
        assertEquals("JournalEntryItem", sumCheck.get("itemsEntity"));
        assertEquals("JournalEntry", sumCheck.get("itemsFk"));
        assertEquals("Status", sumCheck.get("statusProperty"));
        assertEquals("2", sumCheck.get("status"));
        assertEquals("Debit", sumCheck.get("overA"));
        assertEquals("Credit", sumCheck.get("overB"));
        List<Map<String, Object>> itemChecks = (List<Map<String, Object>>) entityByName(entities, "JournalEntryItem").get("checks");
        assertEquals(List.of("Debit", "Credit"), itemChecks.get(0)
                                                           .get("fields"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void conditionallyRequiredValuesEmitTheirConditionAndTheHopsTheirValueIsReadThrough() {
        String yaml = """
                name: sales
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 4, name: SENT }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: email, type: string }
                  - name: SalesInvoice
                    checks:
                      - { kind: requiredWhen, field: Customer.email, when: "sentMethod == 1", status: SENT,
                          message: "Sent Method is E-mail but the customer has no e-mail address" }
                      - { kind: requiredWhen, field: reference, when: ["sentMethod == 1", "kind == 'export'"],
                          message: "An e-mailed export needs a reference" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: sentMethod, type: integer }
                      - { name: kind, type: string }
                      - { name: reference, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                      - { name: Customer, kind: manyToOne, to: Customer, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "SalesInvoice").get("checks");
        assertEquals(2, checks.size());

        Map<String, Object> overHop = checks.get(0);
        // The value is read through the relation, so the hop the reader must load rides along - the
        // .model twin cannot re-derive it, and this is what lets the check reach a related record.
        // The condition is carried as DATA (#7405) - the terms, typed, not the Java that tests them -
        // and JavaLiterals renders it in the template layer. Both halves are pinned here so the model
        // shape and the code it ends up as cannot drift apart.
        assertEquals(List.of(
                Map.of("owner", "entity", "property", "SentMethod", "equal", true, "type", "integer", "value", "1", "numericKey", false)),
                overHop.get("when"));
        assertNull(overHop.get("guard"), "the model carries no Java");
        assertEquals("java.util.Objects.equals(entity.SentMethod, 1)", guardJava(overHop));
        assertEquals("(hop0 == null ? null : hop0.Email)", overHop.get("valueExpression"));
        assertEquals("Customer.Email", overHop.get("label"));
        List<Map<String, Object>> loads = (List<Map<String, Object>>) overHop.get("pathLoads");
        assertEquals("hop0", loads.get(0)
                                  .get("local"));
        assertEquals("entity.Customer", loads.get(0)
                                             .get("sourceExpression"));
        assertEquals("Customer", loads.get(0)
                                      .get("entity"));
        // The gate: the seeded status name resolved to its id, plus the property it is read from.
        assertEquals("4", overHop.get("status"));
        assertEquals("Status", overHop.get("statusProperty"));

        Map<String, Object> ownField = checks.get(1);
        // A list condition is an implicit AND, and each comparison is rendered against its property's
        // declared type - a string literal quoted, an integer bare.
        assertEquals("java.util.Objects.equals(entity.SentMethod, 1) && java.util.Objects.equals(entity.Kind, \"export\")",
                guardJava(ownField));
        assertEquals("entity.Reference", ownField.get("valueExpression"));
        assertNull(ownField.get("pathLoads"));
        // No gate declared, so the rule holds on every user write and carries no status at all.
        assertNull(ownField.get("status"));
    }

    /**
     * A {@code requiredWhen} condition may read the record a to-one points at (dirigible #7495): the
     * value and the condition share ONE walker, so the customer is loaded once for both, and a to-one
     * compared one hop away is compared by value - its Java width is the target key's (#7237).
     */
    @Test
    @SuppressWarnings("unchecked")
    void requiredWhenConditionReadsAToOneHopLoadedOnceWithTheValue() {
        String yaml = """
                name: sales
                entities:
                  - name: CustomerKind
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: vatNumber, type: string }
                      - { name: vatRegistered, type: boolean }
                    relations:
                      - { name: Kind, kind: manyToOne, to: CustomerKind }
                  - name: SalesInvoice
                    checks:
                      - { kind: requiredWhen, field: Customer.vatNumber,
                          when: ["Customer.Kind == 1", "Customer.vatRegistered == true", "sentMethod != 2"],
                          message: "A VAT-registered business customer needs a VAT number" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: sentMethod, type: integer }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "SalesInvoice").get("checks");
        assertEquals(1, checks.size());
        Map<String, Object> check = checks.get(0);
        assertEquals(List.of(Map.of("owner", "hop0", "property", "Kind", "equal", true, "type", "long", "value", "1", "numericKey", true),
                Map.of("owner", "hop0", "property", "VatRegistered", "equal", true, "type", "boolean", "value", "true", "numericKey",
                        false),
                Map.of("owner", "entity", "property", "SentMethod", "equal", false, "type", "integer", "value", "2", "numericKey", false)),
                check.get("when"));
        assertEquals("((hop0 == null ? null : hop0.Kind) != null && (hop0 == null ? null : hop0.Kind).longValue() == 1L)"
                + " && java.util.Objects.equals((hop0 == null ? null : hop0.VatRegistered), true)"
                + " && !java.util.Objects.equals(entity.SentMethod, 2)", guardJava(check));
        assertEquals("(hop0 == null ? null : hop0.VatNumber)", check.get("valueExpression"));
        // One load: the hop the value and the condition both read through.
        List<Map<String, Object>> loads = (List<Map<String, Object>>) check.get("pathLoads");
        assertEquals(1, loads.size());
        assertEquals("entity.Customer", loads.get(0)
                                             .get("sourceExpression"));
        assertEquals("Customer", loads.get(0)
                                      .get("entity"));
    }

    /**
     * An {@code agree} check emits BOTH sides as one hop each, sharing the walker - so the two records
     * are loaded once, by foreign key, and the comparison is between two properties of records neither
     * of which is the one being written (dirigible #7409).
     */
    @Test
    @SuppressWarnings("unchecked")
    void agreeChecksEmitBothSidesAndTheirLoads() {
        String yaml = """
                name: billing
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                  - name: CustomerPayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                  - name: InvoicePayment
                    checks:
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: customer,
                          message: "This payment belongs to a different customer than the invoice" }
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: customer, whenNull: refuse }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice }
                      - { name: customerPayment, kind: manyToOne, to: CustomerPayment }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "InvoicePayment").get("checks");
        assertEquals(2, checks.size());

        Map<String, Object> agree = checks.get(0);
        assertEquals("(hop0 == null ? null : hop0.Customer)", agree.get("leftExpression"));
        assertEquals("(hop1 == null ? null : hop1.Customer)", agree.get("rightExpression"));
        assertEquals("SalesInvoice.Customer", agree.get("leftLabel"));
        assertEquals("CustomerPayment.Customer", agree.get("rightLabel"));
        assertEquals("skip", agree.get("whenNull"));
        assertEquals("This payment belongs to a different customer than the invoice", agree.get("message"));
        List<Map<String, Object>> loads = (List<Map<String, Object>>) agree.get("pathLoads");
        assertEquals(2, loads.size(), "each side is loaded once: " + loads);
        assertEquals("entity.SalesInvoice", loads.get(0)
                                                 .get("sourceExpression"));
        assertEquals("entity.CustomerPayment", loads.get(1)
                                                    .get("sourceExpression"));

        // An unauthored message still says what disagreed - only the declaration knows.
        Map<String, Object> refusing = checks.get(1);
        assertEquals("refuse", refusing.get("whenNull"));
        assertEquals("The Sales Invoice and the Customer Payment must have the same Customer", refusing.get("message"));
    }

    /**
     * One side of an {@code agree} may be the record's OWN to-one (#7631): a budget line holds the year
     * and the company it books on, and the year belongs to a company too - the rule that matters is
     * "the year's company is this company", which has one hop on the left and none on the right.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anAgreeSideMayBeTheRecordsOwnToOne() {
        String yaml = """
                name: budgeting
                entities:
                  - name: Company
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Year
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: company, kind: manyToOne, to: Company }
                  - name: Budget
                    checks:
                      - { kind: agree, relations: [year, company], onProperty: company }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: year,    kind: manyToOne, to: Year }
                      - { name: company, kind: manyToOne, to: Company }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "budgeting");
        Map<String, Object> agree = ((List<Map<String, Object>>) entityByName(entities(model), "Budget").get("checks")).get(0);

        assertEquals("(hop0 == null ? null : hop0.Company)", agree.get("leftExpression"));
        assertEquals("entity.Company", agree.get("rightExpression"), "the own side is read off the record, with no hop at all");
        assertEquals("Year.Company", agree.get("leftLabel"));
        assertEquals("Company", agree.get("rightLabel"));
        List<Map<String, Object>> loads = (List<Map<String, Object>>) agree.get("pathLoads");
        assertEquals(1, loads.size(), "only the hopped side is loaded: " + loads);
        assertEquals("entity.Year", loads.get(0)
                                         .get("sourceExpression"));
        assertEquals("The Year and the Company must have the same Company", agree.get("message"),
                "the unauthored message names both sides and the property, as it does for two hops");
        assertNull(entityByName(entities(model), "Company").get("agreeGuards"), "the own side guards nothing on its target (#7989)");
        assertEquals(1, ((List<?>) entityByName(entities(model), "Year").get("agreeGuards")).size());
    }

    /**
     * The record's own to-one side of an {@code agree} (#7631) guards nothing on its target (#7989): it
     * relies on no property of the target, so a guard keyed on the agreed property there names one the
     * target does not have - {@code ProjectEntity.Project} for a task agreeing with its parent on its
     * project, which broke the compile of the whole module. The hopped side keeps its guard - on a
     * self-reference, the entity's own repository, so a parent cannot move to another project while its
     * sub-tasks stay behind.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anOwnSideOfAnAgreeGuardsNothingOnItsTarget() {
        String yaml = """
                name: projects
                entities:
                  - name: Project
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: ProjectTask
                    checks:
                      - { kind: agree, relations: [Parent, Project], onProperty: Project,
                          message: "The parent task belongs to a different project" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Project, kind: manyToOne, to: Project, composition: true, required: true }
                      - { name: Parent, kind: manyToOne, to: ProjectTask }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "projects"));

        Map<String, Object> agree = ((List<Map<String, Object>>) entityByName(entities, "ProjectTask").get("checks")).get(0);
        assertEquals("(hop0 == null ? null : hop0.Project)", agree.get("leftExpression"));
        assertEquals("entity.Project", agree.get("rightExpression"));
        assertNull(entityByName(entities, "Project").get("agreeGuards"), "the own side relies on no property of Project");
        assertEquals(
                List.of(Map.of("referencingEntity", "ProjectTask", "fkProperty", "Parent", "property", "Project", "message",
                        "The parent task belongs to a different project")),
                entityByName(entities, "ProjectTask").get("agreeGuards"), "the parent side guards the parent task's project");
    }

    /**
     * An {@code exists} check (#8338) emits each match pair as the target property and the record's
     * value expression - the hop loaded once by FK, like requiredWhen's value - and the target in a
     * hop's coordinates, so the template layer resolves its repository as it resolves a hop's: this
     * model's own, or the {@code uses:} owner's.
     */
    @Test
    @SuppressWarnings("unchecked")
    void existsChecksEmitTheMatchTheTargetAndTheLoads() {
        String yaml = """
                name: expenses
                uses:
                  - { model: projects }
                entities:
                  - name: ClaimStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Assignment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: employee, kind: manyToOne, to: Employee }
                      - { name: project, kind: manyToOne, to: Project, model: projects }
                  - name: Claim
                    checks:
                      - { kind: exists, entity: Assignment, match: { employee: employee, project: project }, status: 2,
                          message: "Not assigned" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: employee, kind: manyToOne, to: Employee }
                      - { name: project, kind: manyToOne, to: Project, model: projects }
                      - { name: Status, kind: manyToOne, to: ClaimStatus, function: EntityStatus }
                  - name: ClaimItem
                    checks:
                      - { kind: exists, entity: EmployeeProjectAssignment, model: projects,
                          match: { project: project, employee: Claim.employee }, when: "billable == true",
                          message: "Not assigned to the project" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: billable, type: boolean }
                    relations:
                      - { name: Claim, kind: manyToOne, to: Claim, composition: true }
                      - { name: project, kind: manyToOne, to: Project, model: projects }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "expenses");

        Map<String, Object> line = ((List<Map<String, Object>>) entityByName(entities(model), "ClaimItem").get("checks")).get(0);
        assertEquals(List.of(Map.of("property", "Project", "expression", "entity.Project"),
                Map.of("property", "Employee", "expression", "(hop0 == null ? null : hop0.Employee)")), line.get("match"));
        assertEquals(Map.of("entity", "EmployeeProjectAssignment", "perspective", "EmployeeProjectAssignment", "crossModel", true,
                "targetModel", "projects"), line.get("target"), "a cross-model target is addressed in its owner's generation folder");
        List<Map<String, Object>> loads = (List<Map<String, Object>>) line.get("pathLoads");
        assertEquals(1, loads.size(), "the claim is loaded once: " + loads);
        assertEquals("entity.Claim", loads.get(0)
                                          .get("sourceExpression"));
        assertEquals(1, ((List<?>) line.get("when")).size());
        assertNull(line.get("status"), "ungated: the controllers enforce it on every user write");

        Map<String, Object> claim = ((List<Map<String, Object>>) entityByName(entities(model), "Claim").get("checks")).get(0);
        assertEquals(Map.of("entity", "Assignment", "perspective", "Assignment", "crossModel", false, "targetModel", ""),
                claim.get("target"));
        assertEquals("2", claim.get("status"));
        assertEquals("Status", claim.get("statusProperty"));
        assertNull(claim.get("pathLoads"), "both values are the record's own");
    }

    /**
     * {@code checks: notExists} (#8002, #8623): the gated check carries the target, its match and the
     * {@code where:} criteria - a literal list, paths on the record and a null test - and a target in a
     * model this one does not use is late-bound, addressed by model and entity name only.
     */
    @Test
    @SuppressWarnings("unchecked")
    void notExistsChecksEmitTheCriteriaAndTheTarget() {
        String yaml = """
                name: journal
                entities:
                  - name: PeriodStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: FiscalPeriod
                    checks:
                      - { kind: notExists, entity: JournalEntry, where: ["Status in [1, 3]", "date >= fromDate", "date <= toDate",
                          "memo != null", "amount > 0"], status: 2, message: "{count} draft entries" }
                      - { kind: notExists, entity: Quotation, model: quotations, match: { Period: id }, where: "Status == 4",
                          status: 3, message: "An ordered quotation" }
                      - { kind: notExists, entity: JournalEntry, match: { period: id }, status: 2, message: "A balance remains",
                          having: ["sum(amount) != 0", "count(*) >= 2", "sum(amount) > -1.5"] }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: fromDate, type: date }
                      - { name: toDate, type: date }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus, function: EntityStatus }
                  - name: JournalEntry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                      - { name: memo, type: string }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: PeriodStatus }
                      - { name: period, kind: manyToOne, to: FiscalPeriod }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "journal");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "FiscalPeriod").get("checks");

        Map<String, Object> drafts = checks.get(0);
        assertEquals(List.of(Map.of("property", "Status", "method", "in", "valueJava", "java.util.List.of(1, 3)"),
                Map.of("property", "Date", "method", "ge", "expression", "entity.FromDate"),
                Map.of("property", "Date", "method", "le", "expression", "entity.ToDate"),
                Map.of("property", "Memo", "method", "isNotNull"),
                Map.of("property", "Amount", "method", "gt", "valueJava", "new java.math.BigDecimal(\"0\")")), drafts.get("where"));
        assertEquals(List.of(), drafts.get("match"));
        assertEquals(Map.of("entity", "JournalEntry", "perspective", "JournalEntry", "crossModel", false, "targetModel", ""),
                drafts.get("target"));
        assertEquals("2", drafts.get("status"));
        assertEquals("Status", drafts.get("statusProperty"));

        Map<String, Object> ordered = checks.get(1);
        assertEquals(Map.of("entity", "Quotation", "lateBound", true, "targetModel", "quotations"), ordered.get("target"),
                "a model this one does not use is counted by name at runtime");
        assertEquals(List.of(Map.of("property", "Period", "expression", "entity.Id")), ordered.get("match"));
        assertEquals(List.of(Map.of("property", "Status", "method", "eq", "valueJava", "4")), ordered.get("where"));
        assertFalse(drafts.containsKey("having") || ordered.containsKey("having") || ordered.containsKey("havingSums"),
                "a check without having: keeps its .model entry as it was");

        // having: (#9106) - the terms, and the sums one statement computes for them, each once.
        Map<String, Object> balance = checks.get(2);
        assertEquals(List.of(Map.of("property", "Amount", "op", "!=", "value", "0"), Map.of("op", ">=", "value", "2"),
                Map.of("property", "Amount", "op", ">", "value", "-1.5")), balance.get("having"));
        assertEquals(List.of("Amount"), balance.get("havingSums"));
        assertEquals(List.of(Map.of("property", "Period", "expression", "entity.Id")), balance.get("match"));
    }

    /**
     * The parent side of an {@code agree} check (#7589): each record the junction links carries an
     * {@code agreeGuards} entry naming the junction, its foreign key and the agreed property, so the
     * parent's repository can refuse re-pointing that property while a junction row references it -
     * with the check's own message. A warning refuses nothing, so it guards no parent either.
     */
    @Test
    @SuppressWarnings("unchecked")
    void agreeChecksGuardBothParents() {
        String yaml = """
                name: billing
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Currency
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                      - { name: currency, kind: manyToOne, to: Currency }
                  - name: CustomerPayment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                      - { name: currency, kind: manyToOne, to: Currency }
                  - name: InvoicePayment
                    checks:
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: customer,
                          message: "This payment belongs to a different customer than the invoice" }
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: currency, severity: warn }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice }
                      - { name: customerPayment, kind: manyToOne, to: CustomerPayment }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing"));

        List<Map<String, Object>> invoiceGuards = (List<Map<String, Object>>) entityByName(entities, "SalesInvoice").get("agreeGuards");
        assertEquals(
                List.of(Map.of("referencingEntity", "InvoicePayment", "fkProperty", "SalesInvoice", "property", "Customer", "message",
                        "This payment belongs to a different customer than the invoice")),
                invoiceGuards, "the warning on currency must guard nothing");
        List<Map<String, Object>> paymentGuards = (List<Map<String, Object>>) entityByName(entities, "CustomerPayment").get("agreeGuards");
        assertEquals(List.of(Map.of("referencingEntity", "InvoicePayment", "fkProperty", "CustomerPayment", "property", "Customer",
                "message", "This payment belongs to a different customer than the invoice")), paymentGuards);
        // The agreed-on record itself is not a side of the junction - changing a customer's own fields
        // re-points nothing.
        assertNull(entityByName(entities, "Customer").get("agreeGuards"));
        assertNull(entityByName(entities, "InvoicePayment").get("agreeGuards"));
    }

    /**
     * The cross-model parent of an {@code agree} check (#7701): its repository is generated by the
     * model that owns it, so it carries no {@code agreeGuards}; instead the junction's check names it
     * in {@code crossModelParents} - the foreign key and the relied-on property - from which the
     * junction's own repository contributes the guard. The same-model parent keeps its guard and is not
     * named again; a warning names no parent.
     */
    @Test
    @SuppressWarnings("unchecked")
    void anAgreeCheckNamesItsCrossModelParents() {
        String yaml = """
                name: billing
                uses:
                  - { model: payments }
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: currency, type: string }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                  - name: InvoicePayment
                    checks:
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: customer,
                          message: "This payment belongs to a different customer than the invoice" }
                      - { kind: agree, relations: [salesInvoice, customerPayment], onProperty: currency, severity: warn }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: salesInvoice, kind: manyToOne, to: SalesInvoice }
                      - { name: customerPayment, kind: manyToOne, to: CustomerPayment, model: payments }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing"));

        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities, "InvoicePayment").get("checks");
        assertEquals(List.of(Map.of("fkProperty", "CustomerPayment", "property", "Customer")), checks.get(0)
                                                                                                     .get("crossModelParents"));
        assertNull(checks.get(1)
                         .get("crossModelParents"),
                "a warning refuses nothing, so it guards no parent");
        assertEquals(1, ((List<?>) entityByName(entities, "SalesInvoice").get("agreeGuards")).size(),
                "the same-model parent keeps its own guard");
    }

    /**
     * The soft tier (#7466) reaches the {@code .model} as data: every warning carries
     * {@code severity: warn} and the stable {@code code} a caller confirms it by, a {@code duplicate}
     * its PascalCased fields, an {@code itemsCompare} the items it reads and a literal typed by the
     * ITEM field - and a warning {@code forbidWhen} hides nothing in the master-detail panel, because
     * the write it asks about stays possible.
     */
    @Test
    @SuppressWarnings("unchecked")
    void warningChecksCarryTheirSeverityCodeAndWhatTheyRead() {
        String yaml = """
                name: billing
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Customer
                    checks:
                      - { kind: duplicate, fields: [name] }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    checks:
                      - { kind: compare, field: total, op: ge, value: 0, message: "A negative invoice" }
                      - { kind: itemsCompare, field: price, op: gt, value: 0 }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: SalesInvoiceItem
                    checks:
                      - { kind: forbidWhen, when: "SalesInvoice.Status == 2", severity: warn, message: "The invoice is issued" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");

        Map<String, Object> duplicate = ((List<Map<String, Object>>) entityByName(entities(model), "Customer").get("checks")).get(0);
        assertEquals("warn", duplicate.get("severity"));
        assertEquals("Customer_duplicate_name", duplicate.get("code"));
        assertEquals(List.of("Name"), duplicate.get("fields"));
        // #7524: a text member is compared normalised, and `{match}` names the record by its label.
        assertEquals(List.of("Name"), duplicate.get("normalizedFields"));
        assertEquals("Name", duplicate.get("matchProperty"));
        assertEquals("Another Customer with the same Name already exists", duplicate.get("message"));
        assertNull(duplicate.get("except"), "nothing is left out unless the check says so");
        // #9195: the excepted values reach the model as the text they are, trimmed.
        Map<String, Object> excepting = EdmIntentGenerator.buildModelJsonForTest(
                IntentParser.parse(yaml.replace("fields: [name] }", "fields: [name], except: [' Unknown ', 'n/a'] }")), "billing");
        assertEquals(List.of("Unknown", "n/a"),
                ((List<Map<String, Object>>) entityByName(entities(excepting), "Customer").get("checks")).get(0)
                                                                                                         .get("except"));

        List<Map<String, Object>> invoiceChecks = (List<Map<String, Object>>) entityByName(entities(model), "SalesInvoice").get("checks");
        // A refusing check stays exactly what it was - no severity, no code.
        assertFalse(invoiceChecks.get(0)
                                 .containsKey("severity"));
        assertFalse(invoiceChecks.get(0)
                                 .containsKey("code"));
        Map<String, Object> items = invoiceChecks.get(1);
        assertEquals("warn", items.get("severity"));
        assertEquals("SalesInvoice_itemsCompare_price_gt", items.get("code"));
        assertEquals("SalesInvoiceItem", items.get("itemsEntity"));
        assertEquals("SalesInvoice", items.get("itemsFk"));
        assertEquals("Price", items.get("field"));
        assertEquals(">", items.get("op"));
        assertEquals("true", items.get("numeric"));
        assertNotNull(items.get("value"));
        assertEquals("{count} line(s) where Price is not greater than 0", items.get("message"));

        Map<String, Object> forbid = ((List<Map<String, Object>>) entityByName(entities(model), "SalesInvoiceItem").get("checks")).get(0);
        assertEquals("warn", forbid.get("severity"));
        assertFalse(forbid.containsKey("masterGuard"), "a warning must not hide the panel's affordances: " + forbid);
    }

    /**
     * #9126: a warning is confirmed by the check's authored {@code id} - {@code <Entity>_<id>}, the
     * last segment of its catalog key - so adding, removing or reordering the entity's checks leaves
     * the code a client confirms with untouched. #9492: so does a check without an id, by what it is
     * about; one whose id an optional-uses strip pinned to its position keeps the positional code.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aWarningWithAnIdIsConfirmedByItsIdWhereverItStands() {
        String checks = """
                      - { id: sameName, kind: duplicate, fields: [name], message: "Same name: {match}" }
                      - { id: highDiscount, kind: compare, field: discount, op: le, value: 50, severity: warn, message: "High" }
                      - { id: noDiscount, kind: requiredWhen, field: discount, when: "name == 'x'", severity: warn, message: "None" }
                      - { id: oddName, kind: forbidWhen, when: "name == 'y'", severity: warn, message: "Odd" }
                      - { id: runningMonth, kind: compare, field: periodEnd, op: lt, value: CURRENT_DATE, status: INVOICED,
                          severity: warn, message: "Not ended" }
                      - { id: zeroLines, kind: itemsCompare, field: price, op: gt, value: 0, message: "{count} zero" }
                      - { kind: compare, field: discount, op: ge, value: 0, severity: warn, message: "Negative" }
                      - { id: compare_7, kind: compare, field: discount, op: ne, value: 13, severity: warn, message: "Unlucky" }
                """;
        Map<String, String> codes = warningCodes(checks);
        assertEquals("Month_sameName", codes.get("Same name: {match}"));
        assertEquals("Month_highDiscount", codes.get("High"));
        assertEquals("Month_noDiscount", codes.get("None"));
        assertEquals("Month_oddName", codes.get("Odd"));
        assertEquals("Month_runningMonth", codes.get("Not ended"));
        assertEquals("Month_zeroLines", codes.get("{count} zero"));
        assertEquals("Month_compare_discount_ge", codes.get("Negative"), "a check without an id is confirmed by what it is about");
        assertEquals("Month.compare.7", codes.get("Unlucky"), "an id spelling the positional key keeps the positional code");

        List<String> lines = new java.util.ArrayList<>(checks.lines()
                                                             .toList());
        // The two-line check moves as one; everything else is reversed around it.
        String gatedTail = lines.remove(5);
        List<String> reordered = new java.util.ArrayList<>(lines);
        java.util.Collections.reverse(reordered);
        reordered.add(reordered.indexOf(lines.get(4)) + 1, gatedTail);
        Map<String, String> moved = warningCodes(String.join("\n", reordered) + "\n");
        for (String id : List.of("Same name: {match}", "High", "None", "Odd", "Not ended", "{count} zero", "Unlucky", "Negative")) {
            assertEquals(codes.get(id), moved.get(id), "reordering the checks must not change the code of [" + id + "]");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> warningCodes(String checks) {
        String yaml = """
                name: billing
                entities:
                  - name: MonthStatus
                    function: Setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Month
                    checks:
                """ + checks + """
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 100 }
                      - { name: discount, type: decimal }
                      - { name: periodEnd, type: date }
                    relations:
                      - { name: Status, kind: manyToOne, to: MonthStatus, function: EntityStatus, init: 1 }
                  - name: MonthItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: price, type: decimal }
                    relations:
                      - { name: Month, kind: manyToOne, to: Month, composition: true, required: true }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Month, kind: manyToOne, to: Month }
                generates:
                  - name: generate-invoice
                    from: Month
                    to: Invoice
                    label: Generate Invoice
                    map: { Month: id }
                    sourceStatus: INVOICED
                seeds:
                  - name: month-statuses
                    entity: MonthStatus
                    rows:
                      - { id: 1, name: OPEN }
                      - { id: 2, name: INVOICED }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        Map<String, String> codes = new java.util.LinkedHashMap<>();
        for (Map<String, Object> check : (List<Map<String, Object>>) entityByName(entities(model), "Month").get("checks")) {
            codes.put((String) check.get("message"), (String) check.get("code"));
        }
        return codes;
    }

    /**
     * #7611: every check names its message's translation key - the authored {@code id}, else its kind
     * and position - next to the default-language {@code message}; nothing else, the translations live
     * in the catalogs. A picker rule names its own.
     */
    @Test
    @SuppressWarnings("unchecked")
    void checkMessagesCarryTheirTranslationKey() {
        String yaml = """
                name: billing
                languages: [en, bg]
                entities:
                  - name: Customer
                    checks:
                      - { kind: compare, field: credit, op: ge, value: 0, message: "The credit is never negative" }
                      - id: discountCap
                        kind: compare
                        field: discount
                        op: le
                        value: 50
                        message: "The discount is at most 50%"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: active, type: boolean }
                      - { name: discount, type: decimal }
                      - { name: credit, type: decimal }
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - name: customer
                        kind: manyToOne
                        to: Customer
                        pickable: { when: "active == true", message: "Inactive" }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "Customer").get("checks");
        assertEquals("Customer_compare_credit_ge", checks.get(0)
                                                         .get("messageKey"));
        assertFalse(checks.get(0)
                          .containsKey("messageTranslations"));
        assertEquals("Customer_discountCap", checks.get(1)
                                                   .get("messageKey"));
        assertEquals("The discount is at most 50%", checks.get(1)
                                                          .get("message"));
        assertFalse(checks.get(1)
                          .containsKey("messageTranslations"));

        Map<String, Object> picker = ((List<Map<String, Object>>) entityByName(entities(model), "Invoice").get("properties")).stream()
                                                                                                                             .filter(p -> p.containsKey(
                                                                                                                                     "widgetPickable"))
                                                                                                                             .findFirst()
                                                                                                                             .orElseThrow();
        String rule = String.valueOf(picker.get("widgetPickable"));
        assertTrue(rule.contains("\"messageKey\":\"Invoice_customer_pickable\""), rule);
        assertTrue(rule.contains("\"message\":\"Inactive\""), rule);
        assertFalse(rule.contains("\"messages\""), rule);
    }

    /**
     * #7524: only a {@code duplicate}'s text members are compared normalised - a to-one is its FK and a
     * number has no case - and on an entity with no label {@code {match}} names the record by its id.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aDuplicateNormalizesOnlyItsTextMembersAndMatchesByIdWithoutALabel() {
        String yaml = """
                name: stock
                entities:
                  - name: Warehouse
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Bin
                    checks:
                      - { kind: duplicate, fields: [code, note, shelf, Warehouse] }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: code, type: string }
                      - { name: note, type: text }
                      - { name: shelf, type: integer }
                    relations:
                      - { name: Warehouse, kind: manyToOne, to: Warehouse }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "stock");

        Map<String, Object> duplicate = ((List<Map<String, Object>>) entityByName(entities(model), "Bin").get("checks")).get(0);
        assertEquals(List.of("Code", "Note", "Shelf", "Warehouse"), duplicate.get("fields"));
        assertEquals(List.of("Code", "Note"), duplicate.get("normalizedFields"));
        assertEquals("Id", duplicate.get("matchProperty"));
    }

    /**
     * #7750: a gated {@code duplicate} is no warning - it carries no severity or confirmation code, but
     * the gate status, the status property it is read from and the {@code among} seed ids the
     * repository counts.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aGatedDuplicateCarriesItsGateAndAmongInsteadOfAWarningCode() {
        String yaml = """
                name: purchases
                entities:
                  - name: BillStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Bill
                    checks:
                      - { kind: duplicate, fields: [supplierNumber], status: 2, among: [2, 3], message: "Already approved: {match}" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: supplierNumber, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: BillStatus, function: EntityStatus, init: 1 }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "purchases");

        Map<String, Object> duplicate = ((List<Map<String, Object>>) entityByName(entities(model), "Bill").get("checks")).get(0);
        assertEquals("duplicate", duplicate.get("kind"));
        assertNull(duplicate.get("severity"));
        assertNull(duplicate.get("code"));
        assertEquals("2", duplicate.get("status"));
        assertEquals("Status", duplicate.get("statusProperty"));
        assertEquals(List.of("2", "3"), duplicate.get("among"));
        assertEquals(List.of("SupplierNumber"), duplicate.get("normalizedFields"));
    }

    /**
     * A guard on a TO-ONE is compared numerically, not with a boxed equality (#7237). The foreign-key
     * column is typed from the target's key, and for a cross-model target that key is only readable
     * from the owner's {@code .model}, where a {@code long} is as legal as an {@code integer} - an
     * {@code Objects.equals(Long, 1)} never holds, so the boxed form would switch the rule off while
     * looking authored. The condition's other half, a guard on the record's OWN integer field, keeps
     * the exact boxed equality: its width is declared.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aGuardOnAToOneIsComparedNumericallyBecauseItsKeyWidthIsNotKnownHere() {
        String yaml = """
                name: sales
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    checks:
                      - { kind: requiredWhen, field: reference, when: ["Status == 4", "sentMethod != 1"],
                          message: "A sent invoice needs a reference" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: sentMethod, type: integer }
                      - { name: reference, type: string }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "SalesInvoice").get("checks");
        // The key's term carries numericKey, and the renderer is what turns that into a comparison by
        // value - the model says WHY, not HOW.
        List<Map<String, Object>> when = (List<Map<String, Object>>) checks.get(0)
                                                                           .get("when");
        assertEquals("long", when.get(0)
                                 .get("type"));
        assertEquals(true, when.get(0)
                               .get("numericKey"));
        assertEquals("(entity.Status != null && entity.Status.longValue() == 4L)" + " && !java.util.Objects.equals(entity.SentMethod, 1)",
                guardJava(checks.get(0)));
    }

    /**
     * A {@code forbidWhen} reads its condition exactly as {@code requiredWhen} does (#7509): a
     * record-local to-one is compared by value, since its key width follows the target's key (#7237),
     * while the record's own integer field keeps the exact boxed equality its declared width allows.
     */
    @Test
    @SuppressWarnings("unchecked")
    void forbidWhenComparesARecordLocalToOneByValue() {
        String yaml = """
                name: sales
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    checks:
                      - { kind: forbidWhen, when: ["Status == 4", "sentMethod != 1"],
                          message: "A sent invoice cannot change its method" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: sentMethod, type: integer }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        Map<String, Object> check = ((List<Map<String, Object>>) entityByName(entities(model), "SalesInvoice").get("checks")).get(0);
        assertEquals("(entity.Status != null && entity.Status.longValue() == 4L)" + " && !java.util.Objects.equals(entity.SentMethod, 1)",
                guardJava(check));
        assertNull(check.get("pathLoads"));
    }

    /**
     * A condition can ask whether a value is there at all (#7555): {@code Payslip != null} is the only
     * way to say "this row is linked to something", and a forbidWhen reaches the delete verb, so it is
     * how a module refuses to delete a payroll entry once a payslip swept it up. A null test is
     * meaningful for a value of any type - a date one hop away included, which an ordinary comparison
     * refuses - and an EntityStatus relation's null test is not a status name to look up. A QUOTED
     * {@code 'null'} stays the four-letter text.
     */
    @Test
    @SuppressWarnings("unchecked")
    void forbidWhenTestsWhetherAValueIsSet() {
        String yaml = """
                name: payroll
                entities:
                  - name: EntryStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Payslip
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: postedOn, type: date }
                  - name: PayrollEntry
                    checks:
                      - { kind: forbidWhen, when: "Payslip != null", message: "An entry swept into a payslip is part of it" }
                      - { kind: forbidWhen, when: "Payslip.postedOn != null", message: "The payslip of this entry is posted" }
                      - { kind: forbidWhen, when: "Status != null", message: "A classified entry is fixed" }
                      - { kind: forbidWhen, when: "note == 'null'", message: "Not a placeholder" }
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string, length: 100 }
                    relations:
                      - { name: Payslip, kind: manyToOne, to: Payslip }
                      - { name: Status,  kind: manyToOne, to: EntryStatus, function: EntityStatus }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "payroll");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "PayrollEntry").get("checks");

        assertEquals("(entity.Payslip != null)", guardJava(checks.get(0)));
        String hop = guardJava(checks.get(1));
        assertTrue(hop.endsWith(".PostedOn) != null)") && hop.contains(" == null ? null : "),
                "the hop's date is null-tested through the hop's own null guard, got: " + hop);
        assertEquals("(entity.Status != null)", guardJava(checks.get(2)));
        assertEquals("java.util.Objects.equals(entity.Note, \"null\")", guardJava(checks.get(3)));
    }

    /**
     * A {@code forbidWhen} (dirigible #7275) emits its condition as the Java boolean the reject tests,
     * the hop its one-hop term reads through (a child loading its parent by FK), no value expression,
     * and - when every term reads the composition master - the UI descriptor the detail panel hides the
     * child's affordance by.
     */
    @Test
    @SuppressWarnings("unchecked")
    void forbidWhenEmitsItsConditionTheHopsItReadsThroughAndTheMasterGuard() {
        String yaml = """
                name: sales
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 7, name: PAID }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: SalesInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                  - name: SalesInvoiceCustomerPayment
                    checks:
                      - { kind: forbidWhen, when: "SalesInvoice.Status == PAID",
                          message: "Cannot add a payment to a fully paid invoice" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: SalesInvoice, kind: manyToOne, to: SalesInvoice, required: true, composition: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        List<Map<String, Object>> checks =
                (List<Map<String, Object>>) entityByName(entities(model), "SalesInvoiceCustomerPayment").get("checks");
        assertEquals(1, checks.size());
        Map<String, Object> check = checks.get(0);
        // The parent's status is loaded by FK and compared to the resolved seed id; there is no value.
        // The status is a to-one, so its key is compared by value, not boxed (#7509, the #7237 class).
        assertEquals(
                List.of(Map.of("owner", "hop0", "property", "Status", "equal", true, "type", "long", "value", "7", "numericKey", true)),
                check.get("when"));
        assertEquals("((hop0 == null ? null : hop0.Status) != null && (hop0 == null ? null : hop0.Status).longValue() == 7L)",
                guardJava(check));
        assertNull(check.get("valueExpression"));
        List<Map<String, Object>> loads = (List<Map<String, Object>>) check.get("pathLoads");
        assertEquals("hop0", loads.get(0)
                                  .get("local"));
        assertEquals("entity.SalesInvoice", loads.get(0)
                                                 .get("sourceExpression"));
        assertEquals("SalesInvoice", loads.get(0)
                                          .get("entity"));
        // Ungated, so it holds on every user write (the controller), carrying no status.
        assertNull(check.get("status"));
        // The composition master is not a field the line's form can change, so the refusal names none
        // (#8911).
        assertNull(check.get("field"));
        // The UI half: the term reads the composition master, so the panel gets a { property, ==, value }
        // it evaluates against the master record it already holds.
        List<Map<String, Object>> masterGuard = (List<Map<String, Object>>) check.get("masterGuard");
        assertEquals(1, masterGuard.size());
        assertEquals("Status", masterGuard.get(0)
                                          .get("property"));
        assertEquals(true, masterGuard.get(0)
                                      .get("equal"));
        assertEquals("7", masterGuard.get(0)
                                     .get("value"));
        // Unscoped, it covers all three verbs (#7372) and says nothing - an unscoped module's .model is
        // unchanged by #7710.
        assertNull(check.get("verbs"));
        // Scoped (#7710), the verbs ride along in canonical order; naming all three is the default again.
        assertEquals(List.of("create", "update"),
                forbidWhenVerbs(yaml.replace("message: \"Cannot", "verbs: [update, create], message: \"Cannot")));
        assertNull(forbidWhenVerbs(yaml.replace("message: \"Cannot", "verbs: [delete, create, update], message: \"Cannot")));
    }

    @SuppressWarnings("unchecked")
    private static Object forbidWhenVerbs(String yaml) {
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        return ((List<Map<String, Object>>) entityByName(entities(model), "SalesInvoiceCustomerPayment").get("checks")).get(0)
                                                                                                                       .get("verbs");
    }

    /**
     * #8911: a {@code forbidWhen} whose terms all read one property of the record - itself, or one hop
     * through it - and an {@code agree} with a side that is the record's own to-one name that property
     * as the check's {@code field}, so the refusal marks it on the form. Two properties, or two sides
     * one hop away each, name none.
     */
    @Test
    @SuppressWarnings("unchecked")
    void forbidWhenAndAgreeNameTheirSingleOwnProperty() {
        String yaml = """
                name: stock
                entities:
                  - name: Company
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Store
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: active, type: boolean }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company }
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company }
                  - name: Receipt
                    checks:
                      - { kind: forbidWhen, when: "Store.active == false", message: "This store is not active" }
                      - { kind: forbidWhen, when: ["Store != null", "Store.active == false"], message: "Still the store" }
                      - { kind: forbidWhen, when: ["Store == null", "note == 'locked'"], message: "Two properties" }
                      - { kind: agree, relations: [Store, Company], onProperty: Company, message: "Own side" }
                      - { kind: agree, relations: [Store, Order], onProperty: Company, message: "Both one hop away" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string }
                    relations:
                      - { name: Store, kind: manyToOne, to: Store }
                      - { name: Company, kind: manyToOne, to: Company }
                      - { name: Order, kind: manyToOne, to: Order }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "stock");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "Receipt").get("checks");
        assertEquals(5, checks.size());
        assertEquals("Store", checks.get(0)
                                    .get("field"));
        assertEquals("Store", checks.get(1)
                                    .get("field"));
        assertNull(checks.get(2)
                         .get("field"));
        assertEquals("Company", checks.get(3)
                                      .get("field"));
        assertNull(checks.get(4)
                         .get("field"));
        // The own side's target IS the agreed value: it has no Company of its own to guard, so it gets
        // no guard (a guard reading entity.Company did not compile); the side one hop away keeps its own.
        assertNull(entityByName(entities(model), "Company").get("agreeGuards"));
        assertEquals(2, ((List<Map<String, Object>>) entityByName(entities(model), "Store").get("agreeGuards")).size());
    }

    /**
     * A {@code compare} check reaches the REST templates as the two PascalCased properties plus the
     * Java comparison operator and the family flag - the template must not re-derive either, and the
     * flag is what decides between {@code compareTo} (temporals) and a {@code BigDecimal} comparison
     * (numbers of any width), dirigible #7095.
     */
    @Test
    @SuppressWarnings("unchecked")
    void compareChecksEmitOperatorAndFamily() {
        String yaml = """
                name: billing
                entities:
                  - name: SalesInvoice
                    checks:
                      - { kind: compare, field: due, op: ge, than: date, message: "Due cannot be before the date" }
                      - { kind: compare, field: paid, op: le, than: total, message: "Paid cannot exceed the total" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                      - { name: due, type: date }
                      - { name: total, type: decimal }
                      - { name: paid, type: decimal }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "SalesInvoice").get("checks");
        assertEquals(2, checks.size());
        Map<String, Object> dates = checks.get(0);
        assertEquals("Due", dates.get("field"));
        assertEquals("Date", dates.get("than"));
        assertEquals(">=", dates.get("op"));
        assertEquals("false", dates.get("numeric"));
        assertEquals("Due cannot be before the date", dates.get("message"));
        Map<String, Object> numbers = checks.get(1);
        assertEquals("<=", numbers.get("op"));
        assertEquals("true", numbers.get("numeric"));
    }

    /**
     * A {@code compare} check against a LITERAL (dirigible #7338) reaches the templates as a Java
     * EXPRESSION for the right-hand side, rendered in the shape the generated column carries - a
     * {@code BigDecimal} for a number, a {@code LocalDate} for a date, an {@code Instant} for a
     * timestamp - so the comparison compiles and is exact. The optional status gate reaches them as the
     * gate status and the property that carries it, which is what routes the check to the repository
     * instead of the controllers.
     */
    @Test
    @SuppressWarnings("unchecked")
    void compareChecksAgainstLiteralsEmitJavaExpressions() {
        String yaml = """
                name: leave
                seeds:
                  - name: request-statuses
                    entity: RequestStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: SUBMITTED }
                entities:
                  - name: RequestStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: VacationRequest
                    checks:
                      - { kind: compare, field: days, op: gt, value: 0, status: SUBMITTED,
                          message: "A request must cover at least one working day" }
                      - { kind: compare, field: from, op: ge, value: "CURRENT_DATE", message: "Leave cannot start in the past" }
                      - { kind: compare, field: filedAt, op: le, value: "CURRENT_TIMESTAMP+PT1H", message: "Not in the future" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: days, type: decimal }
                      - { name: from, type: date }
                      - { name: filedAt, type: timestamp }
                    relations:
                      - { name: Status, kind: manyToOne, to: RequestStatus, function: EntityStatus }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "leave");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "VacationRequest").get("checks");
        assertEquals(3, checks.size());
        Map<String, Object> positive = checks.get(0);
        assertEquals("Days", positive.get("field"));
        assertEquals(">", positive.get("op"));
        assertEquals("true", positive.get("numeric"));
        // The reading is data - the kind and the exact decimal - and the Java appears only downstream.
        assertEquals(Map.of("kind", "number", "text", "0"), positive.get("value"));
        assertNull(positive.get("literal"), "the model carries no Java");
        assertEquals("new java.math.BigDecimal(\"0\")", literalJava(positive));
        assertNull(positive.get("than"), "a literal comparison has no second property");
        assertEquals("2", positive.get("status"), "the gate routes the check to the repository");
        assertEquals("Status", positive.get("statusProperty"));
        Map<String, Object> notPast = checks.get(1);
        assertEquals("false", notPast.get("numeric"));
        assertEquals(Map.of("kind", "moment", "shape", "date"), notPast.get("value"));
        assertEquals("java.time.LocalDate.now()", literalJava(notPast));
        assertNull(notPast.get("status"), "an ungated comparison stays the controllers' - every user write");
        assertEquals(Map.of("kind", "moment", "shape", "timestamp", "offset", "PT1H", "forward", "true"), checks.get(2)
                                                                                                                .get("value"));
        assertEquals("java.time.Instant.now().plus(java.time.Duration.parse(\"PT1H\"))", literalJava(checks.get(2)),
                "a timestamp column binds java.time.Instant, so the moment renders in THAT shape");
    }

    /**
     * A {@code compare} whose {@code than} reads another record (#8494) reaches the template layer as
     * neutral data: the hop that loads the related record, the Calc formula over its properties and the
     * left field's scale - the Java is rendered downstream, as for a literal.
     */
    @Test
    @SuppressWarnings("unchecked")
    void compareChecksAgainstARelatedRecordEmitTheFormulaAndItsHop() {
        String yaml = """
                name: vat
                seeds:
                  - name: protocol-statuses
                    entity: ProtocolStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: ISSUED }
                entities:
                  - name: ProtocolStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: PurchaseInvoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: net, type: decimal }
                      - { name: credited, type: decimal }
                  - name: VatProtocol
                    checks:
                      - { kind: compare, field: base, op: eq, than: "PurchaseInvoice.net - PurchaseInvoice.credited", status: ISSUED,
                          message: "The purchase invoice changed since this protocol was drafted" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: base, type: decimal, scale: 3 }
                    relations:
                      - { name: PurchaseInvoice, kind: manyToOne, to: PurchaseInvoice }
                      - { name: Status, kind: manyToOne, to: ProtocolStatus, function: EntityStatus }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "vat");
        Map<String, Object> check = ((List<Map<String, Object>>) entityByName(entities(model), "VatProtocol").get("checks")).get(0);
        assertEquals("Base", check.get("field"));
        assertEquals("==", check.get("op"));
        assertEquals("true", check.get("numeric"));
        assertEquals("Net - Credited", check.get("thanFormula"));
        assertEquals("hop0", check.get("thanOwner"));
        assertEquals("3", check.get("thanScale"));
        assertNull(check.get("than"), "no own field on the right-hand side");
        List<Map<String, Object>> loads = (List<Map<String, Object>>) check.get("pathLoads");
        assertEquals(1, loads.size(), "both terms read the one record the relation loads");
        assertEquals("PurchaseInvoice", loads.get(0)
                                             .get("entity"));
        assertEquals("entity.PurchaseInvoice", loads.get(0)
                                                    .get("sourceExpression"));
        assertEquals("2", check.get("status"));
        assertEquals("Status", check.get("statusProperty"));
    }

    /**
     * A document check counts the document's LINES, even when the document owns several composition
     * children - a printed {@code function: Snapshot} copy, a payment allocation, a promotion. The
     * items child used to be whichever one a {@code HashMap} iteration yielded first, so an invoice's
     * "needs at least one line" guard counted printed snapshots and could never be satisfied (#7027).
     */
    @Test
    @SuppressWarnings("unchecked")
    void documentCheckBindsToTheLinesChildNotAnySibling() {
        String yaml = """
                name: billing
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Invoice
                    checks:
                      - { kind: itemsMin, count: 1, status: 2, message: "Invoice needs at least one line" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: InvoiceCopy
                    function: Snapshot
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - name: InvoiceItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> entities = entities(model);
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities, "Invoice").get("checks");
        Map<String, Object> minCheck = checks.get(0);
        // The lines, not the snapshot copy declared before them - and the same child the document
        // layout renders as the items table.
        assertEquals("InvoiceItem", minCheck.get("itemsEntity"));
        assertEquals("Invoice", minCheck.get("itemsFk"));
        assertEquals("InvoiceItem", entityByName(entities, "Invoice").get("documentItemsEntity"));
    }

    /**
     * The explicit answer wins over the naming convention: a lines child flagged
     * {@code function: DocumentItem} is the items child even when a sibling is {@code *Item}-named.
     */
    @Test
    @SuppressWarnings("unchecked")
    void documentCheckPrefersTheFlaggedItemsChild() {
        String yaml = """
                name: billing
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Invoice
                    checks:
                      - { kind: itemsMin, count: 1, status: 2, message: "Invoice needs at least one line" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: InvoiceAdjustmentItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - name: InvoiceLine
                    function: DocumentItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: Document, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "Invoice").get("checks");
        assertEquals("InvoiceLine", checks.get(0)
                                          .get("itemsEntity"));
        // The back-reference is the flagged child's own composition relation name, not the master's.
        assertEquals("Document", checks.get(0)
                                       .get("itemsFk"));
    }

    @Test
    void whereEmitsStaticOptionFilterAttributes() {
        String yaml = """
                name: shop
                uses:
                  - { model: uoms }
                entities:
                  - name: ProductType
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: Type, kind: manyToOne, to: ProductType }
                  - name: StockLine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: Product, kind: manyToOne, to: Product, where: { Type: 1 } }
                      - { name: UoM, kind: manyToOne, to: UoM, model: uoms, where: { code: KG } }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "shop");
        List<Map<String, Object>> entities = entities(model);

        Map<String, Object> stockLine = entityByName(entities, "StockLine");
        // Same-model: the chooser narrows to Type = 1; a YAML integer renders without a trailing .0.
        Map<String, Object> product = propertyByName(stockLine, "Product");
        assertEquals("Type", product.get("widgetOptionsFilterBy"));
        assertEquals("1", product.get("widgetOptionsFilterValue"));
        // Cross-model (convention fallback in tests): the authored key is PascalCased, value verbatim.
        Map<String, Object> uom = propertyByName(stockLine, "UoM");
        assertEquals("Code", uom.get("widgetOptionsFilterBy"));
        assertEquals("KG", uom.get("widgetOptionsFilterValue"));
        // An unfiltered relation carries neither attribute.
        Map<String, Object> type = propertyByName(entityByName(entities, "Product"), "Type");
        assertNull(type.get("widgetOptionsFilterBy"));
    }

    @Test
    void historyEntityCarriesTheModelAttribute() {
        String yaml = """
                name: legal
                entities:
                  - name: Contract
                    audit: true
                    history: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                  - name: Note
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: text, type: string }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(parsed, "legal"));

        assertEquals("true", entityByName(entities, "Contract").get("history"),
                "a historized entity should carry the EDM history attribute - the schema, DAO and UI templates all key on it");
        assertNull(entityByName(entities, "Note").get("history"), "an entity that did not ask for a history must not carry the attribute");
    }

    @Test
    void aRenamedFieldAndTheDroppedNamesCarryTheirFormerColumns() {
        String yaml = """
                name: billing
                entities:
                  - name: Invoice
                    dropped: [oldNote, legacyCode]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: issueDate, type: date, renamedFrom: invoiceDate }
                """;
        Map<String, Object> invoice =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing")), "Invoice");

        // #7635: the former COLUMN names, derived exactly as the current ones are, because the schema
        // template hands them to the table alter path, which matches live columns by name
        assertEquals("INVOICE_INVOICE_DATE", propertyByName(invoice, "IssueDate").get("dataRenamedFrom"));
        assertEquals("INVOICE_OLD_NOTE,INVOICE_LEGACY_CODE", invoice.get("dataDropped"));
    }

    @Test
    void anEntityWithoutSchemaChangesCarriesNeitherAttribute() {
        String yaml = """
                name: billing
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: issueDate, type: date }
                """;
        Map<String, Object> invoice =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing")), "Invoice");

        assertNull(invoice.get("dataDropped"), "a model that drops nothing must generate byte-identically");
        assertNull(propertyByName(invoice, "IssueDate").get("dataRenamedFrom"));
    }

    @Test
    void aKeyFieldOfAMultilingualEntityCarriesTheNonTranslatableMarker() {
        String yaml = """
                name: uoms
                languages: [en, bg]
                entities:
                  - name: UoM
                    kind: setting
                    multilingual: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                      - { name: iso, type: string, length: 10, translatable: false }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(parsed, "uoms"));
        Map<String, Object> uom = entityByName(entities, "UoM");

        // The ISO code is a KEY: a determination rule matches on it, so it must not be translated. The
        // schema template keys the language table's columns on this attribute, so the column is simply
        // never emitted and there is no translation to overlay on a read (#6545).
        assertEquals("false", propertyByName(uom, "Iso").get("translatable"),
                "a field marked translatable: false must carry the attribute the schema template excludes it by");
        assertNull(propertyByName(uom, "Name").get("translatable"),
                "an ordinary translatable property must not carry the attribute - the default is translated");
    }

    @Test
    void multilingualEntityAndLanguagesFlowIntoTheModel() {
        String yaml = """
                name: uoms
                languages: [en, bg]
                entities:
                  - name: UoM
                    kind: setting
                    multilingual: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 100 }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "uoms");
        List<Map<String, Object>> entities = entities(model);

        assertEquals("true", entityByName(entities, "UoM").get("multilingual"),
                "a multilingual entity should carry the EDM multilingual attribute");
        assertNull(entityByName(entities, "Product").get("multilingual"), "a regular entity must not carry the attribute");

        @SuppressWarnings("unchecked")
        List<String> languages = (List<String>) ((Map<String, Object>) model.get("model")).get("languages");
        assertEquals(List.of("en", "bg"), languages, "the intent's languages should land on the .model root");
    }

    @Test
    void dashboardWidgetsFlowIntoTheModelRoot() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal }
                reports:
                  - name: OverdueInvoices
                    source: Invoice
                    widget: { kind: count, label: Overdue Invoices }
                widgets:
                  - name: SystemHealth
                    url: /services/js/sales/custom/health.js
                  - name: SalesFunnel
                    kind: page
                    url: /services/web/sales/custom/funnel/index.html
                    label: Sales Funnel
                    icon: chart-column
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "sales");
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) model.get("model");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> widgets = (List<Map<String, Object>>) root.get("widgets");
        assertEquals(2, widgets.size(), "both custom widgets should land on the .model root");
        Map<String, Object> health = widgets.get(0);
        assertEquals("kpi", health.get("kind"), "kind should default to kpi");
        assertEquals("System Health", health.get("label"), "label should default to the humanized name");
        assertEquals("widgetSystemHealth", health.get("tId"));
        assertEquals("gauge", health.get("icon"), "icon should default to gauge");
        Map<String, Object> funnel = widgets.get(1);
        assertEquals("page", funnel.get("kind"));
        assertEquals("/services/web/sales/custom/funnel/index.html", funnel.get("url"));
    }

    @Test
    void reportWidgetAloneAddsNoCustomWidgetsArray() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                reports:
                  - name: OverdueInvoices
                    source: Invoice
                    widget: { kind: count }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) EdmIntentGenerator.buildModelJsonForTest(parsed, "sales")
                                                                           .get("model");
        assertNull(root.get("widgets"), "no custom widgets - the .model root must not carry an empty array");
    }

    @Test
    @SuppressWarnings("unchecked")
    void explicitOrderInterleavesFieldsAndRelations() {
        String yaml = """
                name: sales
                entities:
                  - name: Header
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Line
                    order: [Id, Header, Product, Name]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: quantity, type: decimal }
                    relations:
                      - { name: Header, kind: manyToOne, to: Header, composition: true, required: true }
                      - { name: Product, kind: manyToOne, to: Product }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        Map<String, Object> line = entityByName(entities(model), "Line");
        List<String> names = ((List<Map<String, Object>>) line.get("properties")).stream()
                                                                                 .map(p -> String.valueOf(p.get("name")))
                                                                                 .toList();
        // The four listed properties come first in the given order (relations interleaved, no longer
        // pushed last); the unlisted Quantity keeps its default position and is appended after.
        assertEquals(List.of("Id", "Header", "Product", "Name", "Quantity"), names,
                "properties should follow the explicit order, with unlisted ones appended");
    }

    /**
     * {@code orderBy:} (#7727) is the entity's default ROW order: the terms ride the entity as one
     * scalar, in the authored sequence and in the model's own property names, and every picker
     * targeting it is told to keep the order its controller lists the rows in rather than re-sorting
     * them by display text (#7464's default).
     */
    @Test
    void orderByEmitsTheDefaultRowOrderAndTellsEveryPickerToKeepIt() {
        String yaml = """
                name: sales
                entities:
                  - name: Account
                    orderBy: [number]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: name, type: string }
                  - name: Entry
                    orderBy: [{ field: date, dir: desc }, number]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: date, type: date }
                    relations:
                      - { name: account, kind: manyToOne, to: Account }
                      - { name: counter, kind: manyToOne, to: Entry }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales"));

        assertEquals("Number asc", entityByName(entities, "Account").get("orderBy"), "a bare property name is ascending");
        Map<String, Object> entry = entityByName(entities, "Entry");
        assertEquals("Date desc,Number asc", entry.get("orderBy"), "the authored sequence, in the model's property names");
        assertEquals("true", propertyByName(entry, "Account").get("widgetOptionsOrdered"),
                "the picker of a target declaring an order keeps it");
        assertEquals("true", propertyByName(entry, "Counter").get("widgetOptionsOrdered"));
    }

    /** An entity that declares none leaves no attribute, so its list and its pickers read as before. */
    @Test
    void noOrderByLeavesNoAttributeAndNoPickerFlag() {
        String yaml = """
                name: sales
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Entry
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: account, kind: manyToOne, to: Account }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales"));

        assertNull(entityByName(entities, "Account").get("orderBy"));
        assertNull(propertyByName(entityByName(entities, "Entry"), "Account").get("widgetOptionsOrdered"));
    }

    /**
     * {@code list:} (#7614) is the list's exact column set and order: the named properties turn major
     * and every other one stops being major, their sequence rides the entity as {@code listOrder}, and
     * the property sequence - the form's - still follows {@code order:}.
     */
    @Test
    @SuppressWarnings("unchecked")
    void listSetsTheListColumnsWithoutReorderingTheForm() {
        String yaml = """
                name: sales
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Invoice
                    order: [Id, Number, Date, Due, Customer, Notes]
                    list: [Number, date, Customer, Total, Due]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: date, type: date }
                      - { name: due, type: date }
                      - { name: notes, type: string }
                      - { name: total, type: decimal }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        Map<String, Object> invoice = entityByName(entities(model), "Invoice");
        List<Map<String, Object>> properties = (List<Map<String, Object>>) invoice.get("properties");

        assertEquals(List.of("Id", "Number", "Date", "Due", "Customer", "Notes", "Total"), properties.stream()
                                                                                                     .map(p -> String.valueOf(
                                                                                                             p.get("name")))
                                                                                                     .toList(),
                "the form keeps the order: sequence");
        assertEquals("Number,Date,Customer,Total,Due", invoice.get("listOrder"), "the list order, in the properties' own names");
        assertEquals("true", propertyByName(invoice, "Customer").get("widgetIsMajor"));
        assertEquals("true", propertyByName(invoice, "Total").get("widgetIsMajor"));
        assertEquals("false", propertyByName(invoice, "Notes").get("widgetIsMajor"), "an unlisted field leaves the list");
        assertEquals("false", propertyByName(invoice, "Id").get("widgetIsMajor"));
    }

    /**
     * The audit columns of an {@code audit: true} entity are list columns like any property (#8376):
     * {@code listOrder} names them in the authored sequence, in the properties' own names, and they
     * turn major.
     */
    @Test
    void anAuditedListShowsItsAuditColumns() {
        String yaml = """
                name: helpdesk
                entities:
                  - name: SupportTicket
                    audit: true
                    list: [subject, createdAt, CreatedBy]
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: subject, type: string }
                """;
        Map<String, Object> ticket =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "helpdesk")), "SupportTicket");

        assertEquals("Subject,CreatedAt,CreatedBy", ticket.get("listOrder"));
        assertEquals("true", propertyByName(ticket, "CreatedAt").get("widgetIsMajor"));
        assertEquals("true", propertyByName(ticket, "CreatedBy").get("widgetIsMajor"));
        assertEquals("false", propertyByName(ticket, "UpdatedAt").get("widgetIsMajor"), "an unlisted audit column stays off the list");
    }

    /** Without {@code list:} nothing changes: no {@code listOrder}, and {@code major} decides alone. */
    @Test
    void noListLeavesMajorAndEmitsNoListOrder() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: notes, type: string, major: false }
                """;
        Map<String, Object> invoice =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales")), "Invoice");

        assertNull(invoice.get("listOrder"));
        assertEquals("true", propertyByName(invoice, "Number").get("widgetIsMajor"));
        assertEquals("false", propertyByName(invoice, "Notes").get("widgetIsMajor"));
    }

    /**
     * A {@code list:} collection path (#8295) is a column of its own: its name stands where the author
     * wrote it in {@code listOrder}, and {@code collectionColumns} carries the facts the controller
     * reads the child rows by - the child and its perspective, its foreign key back, the property shown
     * and, for a to-one, its target's display property. A register reproducing the entity's list
     * reproduces it too.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aCollectionPathEmitsACollectionColumn() {
        String yaml = """
                name: team
                entities:
                  - name: Skill
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Team
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                    relations:
                      - { name: members, kind: oneToMany, to: TeamMember }
                  - name: Office
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                    related:
                      - entity: TeamMember
                  - name: TeamMember
                    list: [email, skills.skill, skills.grantedBy, joinedOn]
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: email,    type: string }
                      - { name: joinedOn, type: date }
                    relations:
                      - { name: Team,   kind: manyToOne, to: Team, composition: true }
                      - { name: office, kind: manyToOne, to: Office }
                      - { name: skills, kind: oneToMany, to: TeamMemberSkill, label: Skills held }
                  - name: TeamMemberSkill
                    fields:
                      - { name: id,        type: integer, primaryKey: true, generated: true }
                      - { name: grantedBy, type: string }
                    relations:
                      - { name: TeamMember, kind: manyToOne, to: TeamMember, composition: true }
                      - { name: skill,      kind: manyToOne, to: Skill }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "team");
        Map<String, Object> member = entityByName(entities(model), "TeamMember");

        assertEquals("Email,SkillsSkill,SkillsGrantedBy,JoinedOn", member.get("listOrder"));
        List<Map<String, Object>> columns = (List<Map<String, Object>>) member.get("collectionColumns");
        Map<String, Object> skill = columns.get(0);
        assertEquals("SkillsSkill", skill.get("name"));
        assertEquals("Skills held", skill.get("widgetLabel"), "the collection's label heads the column");
        assertEquals("TEAM_MEMBER_SKILLS_SKILL", skill.get("dataName"));
        assertEquals("true", skill.get("collectionColumn"));
        assertEquals("true", skill.get("widgetIsMajor"));
        assertEquals("TeamMemberSkill", skill.get("collectionEntity"));
        assertEquals(entityByName(entities(model), "TeamMemberSkill").get("perspectiveName"), skill.get("collectionEntityPerspectiveName"));
        assertEquals("TeamMember", skill.get("collectionForeignKey"));
        assertEquals("Skill", skill.get("collectionProperty"));
        assertEquals("true", skill.get("collectionToOne"));
        assertEquals("Name", skill.get("collectionDisplayProperty"), "the text the Skill dropdown shows");
        Map<String, Object> granted = columns.get(1);
        assertEquals("SkillsGrantedBy", granted.get("name"));
        assertEquals("GrantedBy", granted.get("collectionProperty"));
        assertNull(granted.get("collectionToOne"), "a field renders as its value");

        Map<String, Object> register = ((List<Map<String, Object>>) entityByName(entities(model), "Office").get("relatedEntities")).get(0);
        assertEquals(List.of("Email", "SkillsSkill", "SkillsGrantedBy", "JoinedOn"),
                ((List<Map<String, Object>>) register.get("properties")).stream()
                                                                        .map(c -> String.valueOf(c.get("name")))
                                                                        .toList(),
                "the register reproduces the list, its collection columns where they stand");
    }

    /**
     * {@code whenMasterDeleted: refuse} rides the composition FK property; the default (cascade) emits
     * no attribute at all, so a model that says nothing about it stays byte-identical.
     */
    @Test
    void whenMasterDeletedRefuseMarksTheCompositionProperty() {
        String yaml = """
                name: sales
                entities:
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: OrderItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: order, kind: manyToOne, to: Order, composition: true, required: true, whenMasterDeleted: refuse }
                """;
        Map<String, Object> refusing = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        Map<String, Object> fk = propertyByName(entityByName(entities(refusing), "OrderItem"), "Order");
        assertEquals("COMPOSITION", fk.get("relationshipType"));
        assertEquals("true", fk.get("relationshipMasterDeleteRefused"));

        Map<String, Object> cascading =
                EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml.replace(", whenMasterDeleted: refuse", "")), "sales");
        assertNull(propertyByName(entityByName(entities(cascading), "OrderItem"), "Order").get("relationshipMasterDeleteRefused"),
                "the default cascade must emit no attribute");
    }

    private static Map<String, Object> buildFromResource(String resource, String intentName) {
        IntentModel parsed = IntentParser.parse(readResource(resource));
        return EdmIntentGenerator.buildModelJsonForTest(parsed, intentName);
    }

    @SuppressWarnings("unchecked")
    @Test
    void dependentCalendarChildKeepsTheDetailLayoutAndCarriesTheCalendarMeta() {
        String yaml = """
                name: work
                entities:
                  - name: Timesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: month, type: date }
                    relations:
                      - { name: days, kind: oneToMany, to: DayAllocation }
                  - name: DayAllocation
                    view: calendar
                    calendar: { start: day, title: note }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date }
                      - { name: note, type: string }
                    relations:
                      - { name: Timesheet, kind: manyToOne, to: Timesheet, composition: true, required: true }
                  - name: Meeting
                    view: calendar
                    calendar: { start: at }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: at, type: timestamp }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "work");
        List<Map<String, Object>> entities = entities(model);

        // A COMPOSITION CHILD with view: calendar stays a detail of its master (registry, filtered
        // controller, form pages) - the calendar is HOW the master renders its panel.
        Map<String, Object> child = entityByName(entities, "DayAllocation");
        assertEquals("MANAGE_DETAILS", child.get("layoutType"));
        assertEquals("true", child.get("detailCalendar"));
        assertEquals("Day", child.get("calendarStartProperty"));
        assertEquals("Note", child.get("calendarTitleProperty"));

        // A PRIMARY calendar entity gets the standalone calendar page as an ADDITIONAL page (#6547): its
        // own layout stays (here MANAGE - no composition children of its own), so the create/edit form
        // and the table browse page it brings are all still generated.
        Map<String, Object> primary = entityByName(entities, "Meeting");
        assertEquals("MANAGE", primary.get("layoutType"));
        assertEquals("true", primary.get("calendarView"));
        assertEquals(null, primary.get("detailCalendar"));
    }

    @Test
    void documentMasterWithASlotsViewKeepsTheDocumentLayoutAndAddsThePicker() {
        // #6547, same rule as the calendar: a slot picker is how a booking is CREATED, the document page
        // is how it is worked with afterwards - so the picker rides alongside the layout instead of
        // replacing it, and slot-click lands on the document editor.
        String yaml = """
                name: clinic
                entities:
                  - name: Appointment
                    function: Document
                    view: slots
                    slots: { start: startsAt, open: "09:00", close: "17:00", step: 15 }
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: startsAt, type: timestamp, required: true }
                  - name: AppointmentItem
                    function: DocumentItem
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 100 }
                    relations:
                      - { name: Appointment, kind: manyToOne, to: Appointment, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "clinic");
        Map<String, Object> appointment = entityByName(entities(model), "Appointment");
        assertEquals("MANAGE_DOCUMENT", appointment.get("layoutType"), "view: slots no longer overrides the document layout");
        assertEquals("true", appointment.get("slotsView"), "the picker rides alongside the layout as an additional page");
        assertEquals("StartsAt", appointment.get("slotStartProperty"));
        assertEquals("09:00", appointment.get("slotOpen"));
        assertEquals("17:00", appointment.get("slotClose"));
        assertEquals("15", appointment.get("slotStep"));
        assertNull(appointment.get("slotTitleProperty"), "no title and no to-one: the picker keeps <Entity> #<id>");
    }

    @Test
    void slotsTitleNamesWhatABookedSlotReadsAs() {
        // #8936: the picker labelled every booking "Appointment #11". slots.title names a field or a
        // to-one (whose referenced label the page resolves), like calendar.title; unset, the one
        // required to-one other than the resource is used, and with two candidates there is no default.
        String yaml = """
                name: clinic
                entities:
                  - name: Customer
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 100 }
                  - name: Employee
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 100 }
                  - name: Appointment
                    view: slots
                    slots: { start: startsAt, title: Customer }
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: startsAt, type: timestamp, required: true }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer, required: true }
                  - name: Visit
                    view: slots
                    slots: { start: startsAt, title: note }
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: startsAt, type: timestamp, required: true }
                      - { name: note,     type: string, length: 100 }
                  - name: Session
                    view: slots
                    slots: { start: startsAt, resource: employee }
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: startsAt, type: timestamp, required: true }
                    relations:
                      - { name: employee, kind: manyToOne, to: Employee, required: true }
                      - { name: customer, kind: manyToOne, to: Customer, required: true }
                  - name: Consult
                    view: slots
                    slots: { start: startsAt }
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: startsAt, type: timestamp, required: true }
                    relations:
                      - { name: employee, kind: manyToOne, to: Employee, required: true }
                      - { name: customer, kind: manyToOne, to: Customer, required: true }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "clinic"));

        assertEquals("Customer", entityByName(entities, "Appointment").get("slotTitleProperty"), "an explicit to-one, as declared");
        assertEquals("Note", entityByName(entities, "Visit").get("slotTitleProperty"), "an explicit field");
        assertEquals("Customer", entityByName(entities, "Session").get("slotTitleProperty"),
                "unset: the one required to-one besides the resource");
        assertNull(entityByName(entities, "Consult").get("slotTitleProperty"), "two candidates: no default");
    }

    @SuppressWarnings("unchecked")
    @Test
    void documentWhoseItemsChildIsACalendarRendersTheItemsPaneAsACalendar() {
        // #6482: the line-items child declaring `view: calendar` used to emit its calendar metadata and
        // then be filtered out of the document's secondary panels, so nothing rendered. The master now
        // carries documentItemsLayout: calendar, which is what makes the items PANE the calendar.
        String yaml = """
                name: booking
                entities:
                  - name: Booking
                    function: Document
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: reference, type: string }
                  - name: BookingItem
                    view: calendar
                    calendar: { start: day, title: note, initialView: month }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date, required: true }
                      - { name: note, type: string }
                    relations:
                      - { name: Booking, kind: manyToOne, to: Booking, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "booking");
        List<Map<String, Object>> entities = entities(model);

        Map<String, Object> master = entityByName(entities, "Booking");
        assertEquals("MANAGE_DOCUMENT", master.get("layoutType"));
        assertEquals("BookingItem", master.get("documentItemsEntity"));
        assertEquals("calendar", master.get("documentItemsLayout"), "the items pane renders as a calendar");

        // The child stays an ordinary detail: its registration is what carries the calendar's own
        // configuration (start / title / view) to the document page at runtime.
        Map<String, Object> child = entityByName(entities, "BookingItem");
        assertEquals("MANAGE_DETAILS", child.get("layoutType"));
        assertEquals("true", child.get("detailCalendar"));
        assertEquals("Day", child.get("calendarStartProperty"));
        assertEquals("Note", child.get("calendarTitleProperty"));
        assertEquals("month", child.get("calendarInitialView"));
    }

    @Test
    void chatDocumentMasterCarriesTheChatLayoutAndResolvedMessageProperties() {
        String yaml = """
                name: services
                entities:
                  - name: Case
                    function: Document
                    documentItemsLayout: chat
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: subject, type: string }
                  - name: CaseMessage
                    function: DocumentItem
                    audit: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: body, type: text, messageBody: true }
                      - { name: internal, type: boolean, messageInternal: true }
                    relations:
                      - { name: Case, kind: manyToOne, to: Case, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "services");
        Map<String, Object> master = entityByName(entities(model), "Case");

        assertEquals("MANAGE_DOCUMENT", master.get("layoutType"));
        assertEquals("CaseMessage", master.get("documentItemsEntity"));
        assertEquals("chat", master.get("documentItemsLayout"));
        assertEquals("Body", master.get("chatBodyProperty"));
        assertEquals("Internal", master.get("chatInternalProperty"));
    }

    @Test
    // A scoped calendar is reachable only through /<Calendar>?<Scope>=<id>; the scope target carries
    // the facts its record surfaces render that link from.
    void scopedCalendarEmitsTheLinkOnItsScopeTarget() {
        String yaml = """
                name: timesheets
                entities:
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: period, type: string }
                  - name: EmployeeDayAllocation
                    view: calendar
                    calendar: { start: day, title: hours, scope: timesheet }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date, required: true }
                      - { name: hours, type: decimal }
                    relations:
                      - { name: timesheet, kind: manyToOne, to: EmployeeTimesheet, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "timesheets");
        List<Map<String, Object>> entities = entities(model);

        List<Map<String, Object>> links = (List<Map<String, Object>>) entityByName(entities, "EmployeeTimesheet").get("scopedCalendars");
        assertEquals(1, links.size(), "the scope target links to the calendar it scopes");
        Map<String, Object> link = links.get(0);
        assertEquals("EmployeeDayAllocation", link.get("entity"));
        assertEquals("Employee Day Allocations", link.get("label"));
        assertEquals("TIMESHEETS_EMPLOYEE_DAY_ALLOCATION", link.get("dataName"));
        assertEquals("Timesheet", link.get("scopeProperty"), "the FK the calendar filters by, as the REST row names it");

        // Nothing is stamped on the calendar entity itself - it already carries calendarScopeProperty.
        assertNull(entityByName(entities, "EmployeeDayAllocation").get("scopedCalendars"));
    }

    @Test
    // A calendar with no scope filters nothing, so there is no per-record link to offer.
    void unscopedCalendarLinksNowhere() {
        String yaml = """
                name: timesheets
                entities:
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: EmployeeDayAllocation
                    view: calendar
                    calendar: { start: day }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date, required: true }
                    relations:
                      - { name: timesheet, kind: manyToOne, to: EmployeeTimesheet, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "timesheets");
        assertNull(entityByName(entities(model), "EmployeeTimesheet").get("scopedCalendars"));
    }

    @Test
    // A composition child's calendar renders as its master's embedded panel - it has no page of its
    // own, so there is nothing for a link to open.
    void embeddedDetailCalendarLinksNowhere() {
        String yaml = """
                name: timesheets
                entities:
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: EmployeeDayAllocation
                    view: calendar
                    calendar: { start: day, scope: timesheet }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date, required: true }
                    relations:
                      - { name: timesheet, kind: manyToOne, to: EmployeeTimesheet, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "timesheets");
        List<Map<String, Object>> entities = entities(model);
        assertEquals("true", entityByName(entities, "EmployeeDayAllocation").get("detailCalendar"));
        assertNull(entityByName(entities, "EmployeeTimesheet").get("scopedCalendars"));
    }

    /**
     * whenTargetDeleted (#7547) is applied from the REFERENCING side, so it rides the referencing FK
     * property - same-model and cross-model alike, the default included: an unauthored relation is
     * written as {@code restrict}, so the {@code .model} says what the repository enforces. A
     * composition is whenMasterDeleted's question and carries no rule.
     */
    @Test
    void everyPlainToOneCarriesItsTargetDeleteRule() {
        String yaml = """
                name: expenses
                uses:
                  - { model: hr, project: hr-app }
                entities:
                  - name: ExpenseCategory
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: ExpenseClaim
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: category, kind: manyToOne, to: ExpenseCategory }
                      - { name: employee, kind: manyToOne, model: hr, to: Employee, required: true, whenTargetDeleted: cascade }
                      - { name: approver, kind: manyToOne, model: hr, to: Employee, whenTargetDeleted: nullify }
                  - name: ExpenseLine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: claim, kind: manyToOne, to: ExpenseClaim, composition: true, required: true }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "expenses"));
        Map<String, Object> claim = entityByName(entities, "ExpenseClaim");
        assertEquals("restrict", propertyByName(claim, "Category").get("whenTargetDeleted"), "unauthored is restrict");
        assertEquals("cascade", propertyByName(claim, "Employee").get("whenTargetDeleted"));
        assertEquals("nullify", propertyByName(claim, "Approver").get("whenTargetDeleted"));
        assertNull(propertyByName(entityByName(entities, "ExpenseLine"), "Claim").get("whenTargetDeleted"),
                "a composition is whenMasterDeleted's question");
    }

    @Test
    // `related:` emits a read-only register carrying the source's key, its back-reference and the
    // metadata its columns render from - and no URL, which belongs to the generation parameters.
    void relatedEmitsTheReverseOfTheIncomingAssociation() {
        String yaml = """
                name: timesheets
                entities:
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: ProjectTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: period, type: string }
                    related:
                      - entity: EmployeeTimesheet
                        label: Employee Timesheets
                  - name: EmployeeTimesheet
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: totalHours, type: decimal }
                      - { name: comment, type: string, major: false }
                    relations:
                      - { name: projectTimesheet, kind: manyToOne, to: ProjectTimesheet, required: true }
                      - { name: employee, kind: manyToOne, to: Employee }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "timesheets");
        Map<String, Object> project = entityByName(entities(model), "ProjectTimesheet");
        List<Map<String, Object>> registers = (List<Map<String, Object>>) project.get("relatedEntities");
        assertEquals(1, registers.size());
        Map<String, Object> register = registers.get(0);
        assertEquals("EmployeeTimesheet", register.get("entity"));
        assertEquals("Employee Timesheets", register.get("label"));
        assertEquals("EmployeeTimesheet", register.get("perspectiveName"));
        assertEquals("TIMESHEETS_EMPLOYEE_TIMESHEET", register.get("dataName"));
        assertEquals("Id", register.get("primaryKey"));
        // The single relation pointing back here needs no via:, and it is what the register filters by.
        assertEquals("ProjectTimesheet", register.get("fkProperty"));
        // A same-model source is resolved from this model, so nothing is read from another one.
        assertNull(register.get("referencedModel"));

        // The default columns are the source's own list columns: not its generated identifier, not the
        // foreign key back to the record the register already belongs to, not a `major: false` field.
        List<Map<String, Object>> columns = (List<Map<String, Object>>) register.get("properties");
        List<String> names = columns.stream()
                                    .map(c -> String.valueOf(c.get("name")))
                                    .toList();
        assertEquals(List.of("Number", "TotalHours", "Employee"), names);
        // A relation column carries the lookup facts its label resolves through - the URL itself is
        // built by the generation parameters, never here.
        Map<String, Object> employee = columns.get(2);
        assertEquals("Employee", employee.get("relationshipEntityName"));
        assertEquals("Employee", employee.get("relationshipEntityPerspectiveName"));
        assertEquals("Id", employee.get("widgetDropDownKey"));
        assertNull(employee.get("apiPath"), "a register entry carries facts, never a template-owned URL");
    }

    @Test
    // `show:` picks the register's columns and their order; an unnamed register is titled by the
    // pluralized entity name.
    void relatedShowSelectsAndOrdersTheColumns() {
        String yaml = """
                name: sales
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    related:
                      - entity: Invoice
                        show: [total, number]
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                      - { name: total, type: decimal }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        Map<String, Object> register =
                ((List<Map<String, Object>>) entityByName(entities(model), "Customer").get("relatedEntities")).get(0);
        assertEquals("Invoices", register.get("label"), "an unnamed register is titled by the pluralized entity");
        List<Map<String, Object>> columns = (List<Map<String, Object>>) register.get("properties");
        assertEquals(List.of("Total", "Number"), columns.stream()
                                                        .map(c -> String.valueOf(c.get("name")))
                                                        .toList());
    }

    @Test
    // An audit source's CreatedAt / CreatedBy are ordinary properties of it, so a register naming them
    // gets their metadata: a timestamp the register renders as a date-time, a user name as text
    // (#8062).
    void relatedShowCarriesTheAuditColumnsOfAnAuditSource() {
        String yaml = """
                name: support
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    related:
                      - entity: SupportTicket
                        show: [subject, CreatedAt, createdBy]
                  - name: SupportTicket
                    audit: true
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: subject, type: string }
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "support");
        Map<String, Object> register =
                ((List<Map<String, Object>>) entityByName(entities(model), "Customer").get("relatedEntities")).get(0);
        List<Map<String, Object>> columns = (List<Map<String, Object>>) register.get("properties");
        assertEquals(List.of("Subject", "CreatedAt", "CreatedBy"), columns.stream()
                                                                          .map(c -> String.valueOf(c.get("name")))
                                                                          .toList());
        assertEquals("TIMESTAMP", columns.get(1)
                                         .get("dataType"));
        assertEquals("DATETIME-LOCAL", columns.get(1)
                                              .get("widgetType"));
        assertEquals("SUPPORT_TICKET_CREATED_AT", columns.get(1)
                                                         .get("dataName"));
        assertEquals("VARCHAR", columns.get(2)
                                       .get("dataType"));
        assertEquals("TEXTBOX", columns.get(2)
                                       .get("widgetType"));
    }

    /**
     * Only the FIRST composition an entity declares gets the implicit NOT NULL FK; a second one is a
     * plain nullable association unless {@code required: true} says otherwise. The report generator
     * mirrors this rule to pick INNER vs LEFT for the hop, so it is asserted here as the rule's own
     * statement - reading {@code composition: true} as "always NOT NULL" made a report INNER JOIN a
     * nullable FK and drop every row that left it unset (dirigible #7140).
     */
    @SuppressWarnings("unchecked")
    @Test
    void onlyTheFirstCompositionGetsTheImplicitNotNullForeignKey() {
        String yaml = """
                name: shipping
                entities:
                  - name: Order
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Batch
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Crate
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Shipment
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: order, kind: manyToOne, to: Order, composition: true }
                      - { name: batch, kind: manyToOne, to: Batch, composition: true }
                      - { name: crate, kind: manyToOne, to: Crate, composition: true, required: true }
                """;
        Map<String, Object> shipment =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "shipping")), "Shipment");

        // The first composition: NOT NULL without anyone asking - a detail cannot exist without its
        // master, and this is the master the entity is a detail OF.
        assertEquals("false", propertyByName(shipment, "Order").get("dataNullable"));
        // The second: nothing declares it required, so the column is nullable - the row can exist
        // without it, which is exactly why a report must LEFT JOIN this hop.
        assertEquals("true", propertyByName(shipment, "Batch").get("dataNullable"));
        // ...and `required: true` still makes any of them NOT NULL, ordering notwithstanding.
        assertEquals("false", propertyByName(shipment, "Crate").get("dataNullable"));
    }

    private static List<Map<String, Object>> entities(Map<String, Object> modelJson) {
        return (List<Map<String, Object>>) ((Map<String, Object>) modelJson.get("model")).get("entities");
    }

    private static Map<String, Object> entityByName(List<Map<String, Object>> entities, String name) {
        return entities.stream()
                       .filter(e -> name.equals(e.get("name")))
                       .findFirst()
                       .orElse(null);
    }

    /**
     * The opening {@code <mxCell ...>} tag that wraps the {@code <Entity name="<name>">} value cell in
     * the emitted EDM diagram - the tag carrying the {@code style} attribute the modeler colors the
     * entity by.
     */
    private static String mxCellTagFor(String edm, String name) {
        int entityIdx = edm.indexOf("<Entity name=\"" + name + "\"");
        assertTrue(entityIdx >= 0, "the diagram cell for entity [" + name + "] must be present");
        int cellStart = edm.lastIndexOf("<mxCell", entityIdx);
        return edm.substring(cellStart, edm.indexOf('>', cellStart) + 1);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> propertyByName(Map<String, Object> entity, String name) {
        List<Map<String, Object>> properties = (List<Map<String, Object>>) entity.get("properties");
        return properties.stream()
                         .filter(p -> name.equals(p.get("name")))
                         .findFirst()
                         .orElseThrow(() -> new AssertionError("property [" + name + "] not found on entity [" + entity.get("name") + "]"));
    }

    private static String readResource(String resource) {
        try (InputStream in = EdmIntentGeneratorTest.class.getResourceAsStream(resource)) {
            assertNotNull(in, "missing test resource " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError("failed to read " + resource, e);
        }
    }

    @Test
    void identityPersonalAndSensitiveFlowIntoTheModel() {
        String yaml = """
                name: hr
                entities:
                  - name: Employee
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 200 }
                      - { name: email, type: string, required: true, unique: true, length: 320 }
                  - name: VacationRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string, length: 400 }
                      - { name: dailyRate, type: decimal, sensitive: true }
                    relations:
                      - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "hr");
        List<Map<String, Object>> entities = entities(model);
        // The mapping entity advertises which property identifies the current user - consumers
        // (incl. cross-model, via TargetInfo) read it off the model.
        assertEquals("Email", entityByName(entities, "Employee").get("identityProperty"));
        // The owner FK carries the personal marker plus the target's identity property, which the
        // generated personal controller matches against the logged-in username.
        Map<String, Object> owner = propertyByName(entityByName(entities, "VacationRequest"), "Employee");
        assertEquals("true", owner.get("relationshipPersonal"));
        assertEquals("Email", owner.get("relationshipIdentityProperty"));
        // The confidential field is flagged for the personal-surface scrub; a plain one is not.
        assertEquals("true", propertyByName(entityByName(entities, "VacationRequest"), "DailyRate").get("sensitiveProperty"));
        assertNull(propertyByName(entityByName(entities, "VacationRequest"), "Note").get("sensitiveProperty"));
    }

    /**
     * {@code owner: true} (dirigible #8499) marks the FK the standard list's Mine filter compares with
     * the caller's identity record: the marker plus the target's identity property, and nothing of the
     * personal surface. A target without an identity, a second owner, and a relation kind that is no
     * to-one FK are refused at parse.
     */
    @Test
    void ownerMarksTheStandardListsMineFilter() {
        String entities = """
                name: crm
                entities:
                  - name: Employee
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string, required: true, unique: true, length: 320 }
                  - name: Region
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                  - name: Quotation
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                """;
        Map<String, Object> owner = propertyByName(entityByName(
                entities(EdmIntentGenerator.buildModelJsonForTest(
                        IntentParser.parse(entities + "      - { name: SalesRep, kind: manyToOne, to: Employee, owner: true }\n"), "crm")),
                "Quotation"), "SalesRep");
        assertEquals("true", owner.get("relationshipOwner"));
        assertEquals("Email", owner.get("relationshipIdentityProperty"));
        assertNull(owner.get("relationshipPersonal"), "owner opens no personal surface");

        assertOwnerRefused(entities + "      - { name: Region, kind: manyToOne, to: Region, owner: true }\n",
                "relation [Region] declares owner but its target [Region] declares no identity");
        assertOwnerRefused(entities + "      - { name: SalesRep, kind: manyToOne, to: Employee, owner: true }\n"
                + "      - { name: Approver, kind: manyToOne, to: Employee, owner: true }\n", "declares 2 owner relations");
        assertOwnerRefused(entities + "      - { name: Reps, kind: subset, to: Employee, owner: true }\n", "cannot declare [owner]");
        assertOwnerRefused(entities + "      - { name: Reps, kind: manyToMany, to: Employee, owner: true }\n", "cannot declare [owner]");
    }

    private static void assertOwnerRefused(String yaml, String fragment) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.contains(fragment)),
                "expected an issue containing [" + fragment + "], got: " + ex.getIssues());
    }

    /**
     * {@code personalReadOnly: true} on the composition edge a child inherits its personal scope
     * through (dirigible #7340) marks that edge see-only - the child's generated MyController refuses
     * every write and its personal pages offer none - while the master's own personal surface, whose
     * header the person really does author, stays writable.
     */
    @Test
    void aCompositionChildCanBeSeeOnlyWhileItsMasterStaysWritable() {
        String yaml = """
                name: hr
                entities:
                  - name: Employee
                    identity: email
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 200 }
                      - { name: email, type: string, required: true, unique: true, length: 320 }
                  - name: VacationRequest
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: note, type: string, length: 400 }
                    relations:
                      - { name: Employee, kind: manyToOne, to: Employee, required: true, personal: true }
                  - name: VacationRequestItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: day, type: date }
                    relations:
                      - { name: Request, kind: manyToOne, to: VacationRequest, composition: true, required: true,
                          personalReadOnly: true }
                """;
        List<Map<String, Object>> entities = entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "hr"));

        Map<String, Object> child = propertyByName(entityByName(entities, "VacationRequestItem"), "Request");
        assertEquals("true", child.get("relationshipPersonalReadOnly"), "the owning composition edge carries the see-only marker");
        assertNull(child.get("relationshipPersonal"), "the child owns no personal relation - the scope still comes from the master");
        // The master's own surface is untouched: it declares personal without personalReadOnly.
        Map<String, Object> owner = propertyByName(entityByName(entities, "VacationRequest"), "Employee");
        assertEquals("true", owner.get("relationshipPersonal"));
        assertNull(owner.get("relationshipPersonalReadOnly"));
    }

    /**
     * {@code visibleTo:} is emitted as the model's own per-property read AND write roles - the pair the
     * generated controllers already enforce - so the allow-list reaches the runtime through the same
     * attributes a hand-modeled EDM would carry. Both sides get the same comma-separated list: a caller
     * who may not see the value must not be able to set it either.
     */
    @Test
    void visibleToBecomesThePropertyReadAndWriteRoles() {
        String yaml = """
                name: hr
                permissions:
                  - { role: Payroll }
                  - { role: Administrator }
                entities:
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 200 }
                      - { name: dailyRate, type: decimal, visibleTo: [Payroll, Administrator] }
                """;
        Map<String, Object> employee =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "hr")), "Employee");

        Map<String, Object> rate = propertyByName(employee, "DailyRate");
        assertEquals("Payroll,Administrator", rate.get("roleRead"));
        assertEquals("Payroll,Administrator", rate.get("roleWrite"));
        assertNull(propertyByName(employee, "Name").get("roleRead"));
        assertNull(propertyByName(employee, "Name").get("roleWrite"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void labelSynthesizesTheStoredNameAndTheTemplateParts() {
        String yaml = """
                name: sales
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 200 }
                  - name: SalesInvoice
                    label: "{number} - {date|yyyy MMMM} - {Customer.name}"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string, length: 40 }
                      - { name: date, type: date, required: true }
                    relations:
                      - { name: Customer, kind: manyToOne, to: SalesInvoice }
                """;
        // (relation target kept same-model for the unit scope)
        yaml = yaml.replace("to: SalesInvoice", "to: Customer");
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "sales");
        List<Map<String, Object>> entities = entities(model);
        Map<String, Object> invoice = entityByName(entities, "SalesInvoice");
        // The synthesized stored Name: read-only, on the list, 512 chars.
        Map<String, Object> nameProperty = propertyByName(invoice, "Name");
        assertEquals("SALES_INVOICE_NAME", nameProperty.get("dataName"));
        assertEquals("true", nameProperty.get("isReadOnlyProperty"));
        // The template-ready parts: field, formatted field, one-hop relation, literals between.
        List<Map<String, Object>> parts = (List<Map<String, Object>>) invoice.get("labelParts");
        assertEquals("field", parts.get(0)
                                   .get("kind"));
        assertEquals("Number", parts.get(0)
                                    .get("property"));
        assertEquals("yyyy MMMM", parts.get(2)
                                       .get("format"));
        Map<String, Object> relationPart = parts.get(4);
        assertEquals("relation", relationPart.get("kind"));
        assertEquals("Customer", relationPart.get("relation"));
        assertEquals("Name", relationPart.get("property"));
        // A dropdown pointing at a label-bearing entity resolves to its generated Name.
        assertEquals("Name", propertyByName(invoice, "Customer").get("widgetDropDownValue")
                                                                .toString()
                                                                .replace("Name", "Name"));
    }

    @Test
    void partnerRelationEmitsThePartnerOwnerAttributesFromTheTargetIdentity() {
        String yaml = """
                name: services
                entities:
                  - name: Customer
                    identity: email
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: name,  type: string, required: true, length: 200 }
                      - { name: email, type: string, required: true, unique: true, length: 320 }
                  - name: Case
                    fields:
                      - { name: id,      type: integer, primaryKey: true, generated: true }
                      - { name: subject, type: string, length: 200 }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer, required: true, partner: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "services");
        Map<String, Object> fk = propertyByName(entityByName(entities(model), "Case"), "Customer");

        assertEquals("true", fk.get("relationshipPartner"));
        assertEquals("Email", fk.get("relationshipPartnerIdentityProperty"));
        assertEquals("Name", fk.get("relationshipPartnerIdentityLabel"));
    }

    @Test
    void extendsMarksExtensionEntityWithBaseReferenceAndNoPerspective() {
        String yaml = """
                name: employees-bg
                uses:
                  - { model: employees }
                entities:
                  - name: EmployeeBg
                    extends: { model: employees, entity: Employee }
                    fields:
                      - { name: egn, type: string, length: 10 }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "employees-bg");
        Map<String, Object> ext = entityByName(entities(model), "EmployeeBg");

        // Marked EXTENSION with the base reference the model-to-code merge keys on; owns no UI.
        assertEquals("EXTENSION", ext.get("type"));
        assertEquals("employees", ext.get("extensionReferencedModel"));
        assertEquals("Employee", ext.get("extensionReferencedEntity"));
        assertEquals("", ext.get("layoutType"));
        assertEquals("", ext.get("perspectiveName"));
        // Its contributed field is emitted as a normal property (folded into the base table later).
        assertEquals("VARCHAR", propertyByName(ext, "Egn").get("dataType"));
    }

    /**
     * The conditional valueFrom form (#6358): the classifier by-path, the header-start coordinates, the
     * hop entity (whose record is fetched), the cases map as JSON with PascalCased properties, and the
     * no-match default - with NO plain widgetDependsOnValueFrom emitted.
     */
    @org.junit.jupiter.api.Test
    void conditionalDependsOnEmitsClassifierAttributes() {
        String yaml = """
                name: shop
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: priceLevel, type: integer }
                  - name: Product
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: wholesalePrice, type: decimal }
                      - { name: retailPrice, type: decimal }
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: SalesOrderItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - name: price
                        type: decimal
                        dependsOn:
                          relation: Product
                          valueFrom:
                            by: SalesOrder.Customer.priceLevel
                            cases: { 1: wholesalePrice, 2: retailPrice }
                            default: retailPrice
                    relations:
                      - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }
                      - { name: Product, kind: manyToOne, to: Product }
                    """;
        java.util.Map<String, Object> model =
                EdmIntentGenerator.buildModelJsonForTest(org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml), "shop");
        java.util.Map<String, Object> price = propertyByName(entityByName(entities(model), "SalesOrderItem"), "Price");
        assertEquals("Product", price.get("widgetDependsOnProperty"));
        assertEquals("SalesOrder.Customer.PriceLevel", price.get("widgetDependsOnValueBy"));
        assertEquals("true", price.get("widgetDependsOnValueByHeader"));
        assertEquals("SalesOrder", price.get("widgetDependsOnValueByHeaderEntity"));
        assertEquals("Customer", price.get("widgetDependsOnValueByEntity"));
        assertEquals("{\"1\":\"WholesalePrice\",\"2\":\"RetailPrice\"}", price.get("widgetDependsOnValueCases"));
        assertEquals("RetailPrice", price.get("widgetDependsOnValueDefault"));
        assertNull(price.get("widgetDependsOnValueFrom"), "the conditional form replaces the fixed valueFrom");
    }

    /**
     * Reproducibility (#6423): generated model files are committed, so the projection reference must
     * depend only on the sources - generating the same intent in a differently-named IDE workspace must
     * not rewrite it.
     */
    @org.junit.jupiter.api.Test
    void projectionPathIsIndependentOfTheGeneratingWorkspace() {
        String yaml = """
                name: invoices
                uses:
                  - { model: companies, project: companies }
                entities:
                  - name: Invoice
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Company, kind: manyToOne, to: Company, model: companies }
                    """;
        org.eclipse.dirigible.components.intent.model.IntentModel intent =
                org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml);
        java.util.Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(intent, "invoices");
        assertEquals("/companies/companies.model", entityByName(entities(model), "Company").get("projectionReferencedModel"),
                "the path must carry no environment detail - only the owner project and its model");
    }

    /** A field's input-format regex (#6336) becomes the property's widgetPattern, XML-escaped. */
    @org.junit.jupiter.api.Test
    void fieldPatternEmitsWidgetPattern() {
        String yaml = """
                name: banking
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: iban, type: string, length: 34, pattern: '^[A-Z]{2}<[0-9]{2}$' }
                      - { name: label, type: string }
                    """;
        java.util.Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(
                org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml), "banking");
        java.util.Map<String, Object> account = entityByName(entities(model), "Account");
        assertEquals("^[A-Z]{2}<[0-9]{2}$", propertyByName(account, "Iban").get("widgetPattern"));
        assertNull(propertyByName(account, "Label").get("widgetPattern"), "a field without a pattern must not carry the attribute");
    }

    /**
     * A field's {@code normalize:} (#7726) (and #8492 emptyToNull) becomes scalar properties, so it
     * survives the scalar-only .edm; a field without it carries none of them.
     */
    @org.junit.jupiter.api.Test
    void fieldNormalizeEmitsScalarProperties() {
        String yaml = """
                name: banking
                entities:
                  - name: Account
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: iban, type: string, length: 34, normalize: [upper, strip: " ", trim] }
                      - { name: phone, type: string, length: 20, normalize: [strip: " -()"] }
                      - { name: vat, type: string, length: 20, normalize: [trim, emptyToNull] }
                      - { name: mobile, type: string, length: 20, normalize: [strip: " -.()", { phone: { default: "+359" } }] }
                      - { name: label, type: string }
                    """;
        java.util.Map<String, Object> account = entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(
                org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml), "banking")), "Account");
        java.util.Map<String, Object> iban = propertyByName(account, "Iban");
        assertEquals("true", iban.get("normalizeTrim"));
        assertEquals(" ", iban.get("normalizeStrip"));
        assertEquals("upper", iban.get("normalizeCase"));
        java.util.Map<String, Object> phone = propertyByName(account, "Phone");
        assertNull(phone.get("normalizeTrim"));
        assertEquals(" -()", phone.get("normalizeStrip"));
        assertNull(phone.get("normalizeCase"));
        assertNull(phone.get("normalizeEmptyToNull"));
        assertNull(phone.get("normalizePhone"));
        assertEquals("true", propertyByName(account, "Vat").get("normalizeEmptyToNull"));
        assertEquals("+359", propertyByName(account, "Mobile").get("normalizePhone"));
        java.util.Map<String, Object> label = propertyByName(account, "Label");
        assertFalse(
                label.containsKey("normalizeTrim") || label.containsKey("normalizeStrip") || label.containsKey("normalizeCase")
                        || label.containsKey("normalizeEmptyToNull") || label.containsKey("normalizePhone"),
                "a field without normalize must generate exactly as before");
    }

    /**
     * The header-mediated trigger (#6358): the trigger property is resolved on the DOCUMENT header, so
     * the runtime watches the header form rather than a sibling of the row.
     */
    @org.junit.jupiter.api.Test
    void headerMediatedDependsOnEmitsHeaderTriggerAttributes() {
        String yaml = """
                name: shop
                entities:
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                      - { name: standardDiscount, type: decimal }
                  - name: SalesOrder
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: date, type: date }
                    relations:
                      - { name: Customer, kind: manyToOne, to: Customer }
                  - name: SalesOrderItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: discount, type: decimal, dependsOn: { relation: SalesOrder.Customer, valueFrom: standardDiscount } }
                    relations:
                      - { name: SalesOrder, kind: manyToOne, to: SalesOrder, composition: true, required: true }
                    """;
        java.util.Map<String, Object> model =
                EdmIntentGenerator.buildModelJsonForTest(org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml), "shop");
        java.util.Map<String, Object> discount = propertyByName(entityByName(entities(model), "SalesOrderItem"), "Discount");
        // The trigger is the HEADER's Customer relation, not anything on the row.
        assertEquals("Customer", discount.get("widgetDependsOnProperty"));
        assertEquals("Customer", discount.get("widgetDependsOnEntity"));
        assertEquals("true", discount.get("widgetDependsOnHeader"));
        assertEquals("SalesOrder", discount.get("widgetDependsOnHeaderEntity"));
        assertEquals("StandardDiscount", discount.get("widgetDependsOnValueFrom"));
        assertNull(discount.get("widgetDependsOnFilterBy"), "a field has no option list to filter");
    }

    /**
     * `format: email` (#6463) selects the EMAIL widget - the only way to reach a type="email" control
     * from the DSL - and supplies the canonical regex through the SAME widgetPattern attribute a raw
     * pattern uses, so the server-side 400 and the client-side feedback come from one path, not two.
     */
    @org.junit.jupiter.api.Test
    void fieldFormatEmailEmitsTheEmailWidgetAndTheCanonicalPattern() {
        String yaml = """
                name: crm
                entities:
                  - name: Contact
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: email, type: string, length: 320, format: email }
                      - { name: note, type: string }
                    """;
        java.util.Map<String, Object> model =
                EdmIntentGenerator.buildModelJsonForTest(org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml), "crm");
        java.util.Map<String, Object> contact = entityByName(entities(model), "Contact");
        java.util.Map<String, Object> email = propertyByName(contact, "Email");
        assertEquals("EMAIL", email.get("widgetType"));
        String pattern = (String) email.get("widgetPattern");
        assertNotNull(pattern, "format: email must supply the canonical regex via widgetPattern");
        // The emitted regex must be valid where it is USED: a Java regex in the generated controller's
        // matches(), and an HTML pattern in the form input. Compiling it here covers the Java half.
        java.util.regex.Pattern compiled = java.util.regex.Pattern.compile(pattern);
        assertTrue(compiled.matcher("a.b@example.com")
                           .matches(),
                "a normal address must match: " + pattern);
        assertTrue(!compiled.matcher("not-an-email")
                            .matches(),
                "a bare word must not match: " + pattern);
        assertTrue(!compiled.matcher("a b@example.com")
                            .matches(),
                "whitespace must not match: " + pattern);
        assertTrue(!compiled.matcher("a@b")
                            .matches(),
                "a dotless domain must not match: " + pattern);
        // An untouched string field stays a plain textbox with no pattern.
        assertEquals("TEXTBOX", propertyByName(contact, "Note").get("widgetType"));
        assertNull(propertyByName(contact, "Note").get("widgetPattern"));
    }

    /**
     * `format: iban` (#8302) supplies the IBAN shape through widgetPattern, for the form, and marks the
     * property `inputFormat: IBAN`, so the controllers check the check digits as well; it keeps the
     * plain textbox. A field without the format carries neither.
     */
    @org.junit.jupiter.api.Test
    void fieldFormatIbanEmitsTheShapeAndTheInputFormat() {
        String yaml = """
                name: hr
                entities:
                  - name: Employee
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: iban, type: string, length: 34, format: iban }
                      - { name: note, type: string }
                    """;
        java.util.Map<String, Object> employee = entityByName(entities(
                EdmIntentGenerator.buildModelJsonForTest(org.eclipse.dirigible.components.intent.parser.IntentParser.parse(yaml), "hr")),
                "Employee");
        java.util.Map<String, Object> iban = propertyByName(employee, "Iban");
        assertEquals("TEXTBOX", iban.get("widgetType"));
        assertEquals("IBAN", iban.get("inputFormat"));
        java.util.regex.Pattern shape = java.util.regex.Pattern.compile((String) iban.get("widgetPattern"));
        assertTrue(shape.matcher("BG80BNBG96611020345678")
                        .matches());
        assertTrue(!shape.matcher("BG80 BNBG 9661 1020 3456 78")
                         .matches(),
                "the shape is the electronic form: " + shape);
        assertNull(propertyByName(employee, "Note").get("inputFormat"));
    }

    /**
     * `format: url` (#9249) selects the URL widget - the generated pages show the value as a link - and
     * supplies the address shape through widgetPattern with a refusal that says what is expected, so a
     * value that is no absolute http(s) address is refused on write without quoting the regex.
     */
    @Test
    void fieldFormatUrlEmitsTheUrlWidgetTheShapeAndItsMessage() {
        String yaml = """
                name: review
                entities:
                  - name: Request
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: requestUrl, type: string, length: 2000, format: url }
                      - { name: note, type: string }
                    """;
        Map<String, Object> request =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "review")), "Request");
        Map<String, Object> url = propertyByName(request, "RequestUrl");
        assertEquals("URL", url.get("widgetType"));
        assertEquals("Enter a web address that starts with http:// or https://", url.get("widgetPatternMessage"));
        java.util.regex.Pattern shape = java.util.regex.Pattern.compile((String) url.get("widgetPattern"));
        for (String accepted : List.of("https://github.com/eclipse-dirigible/dirigible/pull/1", "http://intranet:8080/a?b=c#d")) {
            assertTrue(shape.matcher(accepted)
                            .matches(),
                    "must accept [" + accepted + "]: " + shape);
        }
        for (String refused : List.of("github.com/x", "https://", "ftp://host/file", "javascript:alert(1)", "https://a b")) {
            assertFalse(shape.matcher(refused)
                             .matches(),
                    "must refuse [" + refused + "]: " + shape);
        }
        assertEquals("TEXTBOX", propertyByName(request, "Note").get("widgetType"));
        assertNull(propertyByName(request, "Note").get("widgetPatternMessage"));
    }

    /**
     * A child collection that does not freeze with its master carries the marker the detail
     * registration reads; every other entity keeps byte-identical output (the attribute is emitted only
     * when declared false).
     */
    @Test
    void locksWithMasterFalseMarksTheChildThatOutlivesItsMastersLock() {
        String yaml = """
                name: sales
                entities:
                  - name: Invoice
                    function: Document
                    immutableWhen: "Status == 3"
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: 1 }
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string, length: 50 }
                  - name: InvoiceItem
                    function: DocumentItem
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                  - name: InvoiceAllocation
                    locksWithMaster: false
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        IntentModel parsed = IntentParser.parse(yaml);
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(parsed, "sales");
        List<Map<String, Object>> entities = entities(model);

        assertEquals("false", entityByName(entities, "InvoiceAllocation").get("locksWithMaster"));
        // The document's own line items keep freezing with it - that is what immutability is for.
        assertNull(entityByName(entities, "InvoiceItem").get("locksWithMaster"));
        assertNull(entityByName(entities, "Invoice").get("locksWithMaster"));
    }

    /**
     * A trigger-target entity carries TWO process columns, and they answer different questions.
     *
     * <p>
     * {@code ProcessId} is the most recent instance - what the UI correlates the record's actionable
     * tasks on, and all there was. Reading it as "has this process already run for this record" made
     * every process indistinguishable from every other, so a record an earlier flow had stamped
     * silently skipped its follow-up - the composition an {@code onTransition} trigger invites. The
     * per-process answer, and the instance each process was started with (what a wait or an abort has
     * to correlate on), lives in {@code ProcessIds}.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aTriggerTargetCarriesThePerProcessStampBesideProcessId() {
        String yaml = """
                name: fines
                entities:
                  - name: Fine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: number, type: string }
                  - name: Driver
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                processes:
                  - name: Identify
                    trigger: { onCreate: Fine }
                    steps:
                      - { name: done, kind: end }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "fines");
        List<Map<String, Object>> entities = entities(model);

        Map<String, Object> fine = entityByName(entities, "Fine");
        Map<String, Object> processId = propertyByName(fine, "ProcessId");
        Map<String, Object> stamps = propertyByName(fine, "ProcessIds");
        assertNotNull(processId, "the trigger target keeps its ProcessId back-reference");
        assertNotNull(stamps, "the trigger target must also carry the per-process stamps");
        assertEquals("VARCHAR", stamps.get("dataType"));
        assertEquals("FINE_PROCESS_IDS", stamps.get("dataName"));
        assertEquals("true", stamps.get("dataNullable"));
        // Several ids, so wider than the single one - and system-managed the same way: never editable,
        // never a major column, and excluded from the generated forms and lists.
        assertEquals("1000", stamps.get("dataLength"));
        assertEquals("true", stamps.get("isReadOnlyProperty"));
        assertEquals("false", stamps.get("widgetIsMajor"));
        assertEquals("NONE", stamps.get("auditType"));

        // Only the entity a process starts on: nothing else pays for the column.
        Map<String, Object> driver = entityByName(entities, "Driver");
        List<String> driverProperties = ((List<Map<String, Object>>) driver.get("properties")).stream()
                                                                                              .map(p -> String.valueOf(p.get("name")))
                                                                                              .toList();
        assertFalse(driverProperties.contains("ProcessIds"), "an entity no process triggers on must not carry the stamps");
        assertFalse(driverProperties.contains("ProcessId"));
    }

    /**
     * A capacity roll-up that drives a status (#7016) needs somewhere to keep the status it displaced,
     * so a sum back at zero can restore it: a hidden, read-only integer column on the PARENT, named
     * after the status relation. The child and the nomenclature carry nothing.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aStatusRollupParentCarriesTheDisplacedStatusColumn() {
        String yaml = """
                name: billing
                entities:
                  - name: Bill
                    fields:
                      - { name: id,      type: integer, primaryKey: true, generated: true }
                      - { name: total,   type: decimal, precision: 18, scale: 2 }
                      - { name: paid,    type: decimal, precision: 18, scale: 2 }
                      - { name: balance, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: BillStatus }
                  - name: BillStatus
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 50 }
                  - name: BillPayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                rollups:
                  - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                      capacity: total, balance: balance, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> entities = entities(model);

        Map<String, Object> displaced = propertyByName(entityByName(entities, "Bill"), "DisplacedStatus");
        assertNotNull(displaced, "the parent of a status roll-up must remember the status the roll-up displaced");
        assertEquals("INTEGER", displaced.get("dataType"));
        assertEquals("BILL_DISPLACED_STATUS", displaced.get("dataName"));
        assertEquals("true", displaced.get("dataNullable"));
        // Read-only so a full-row form save preserves it, never a major column, and hidden outright: it is
        // bookkeeping only the roll-up handler reads.
        assertEquals("true", displaced.get("isReadOnlyProperty"));
        assertEquals("true", displaced.get("isHiddenProperty"));
        assertEquals("false", displaced.get("widgetIsMajor"));

        for (String other : List.of("BillPayment", "BillStatus")) {
            List<String> names = ((List<Map<String, Object>>) entityByName(entities, other).get("properties")).stream()
                                                                                                              .map(p -> String.valueOf(
                                                                                                                      p.get("name")))
                                                                                                              .toList();
            assertFalse(names.contains("DisplacedStatus"), other + " is not the parent of the roll-up");
        }
    }

    /**
     * The displaced-status column holds the status's key (#9897): a status entity keyed by {@code long}
     * needs a {@code BIGINT} column, or the roll-up handler copying the status into it does not
     * compile.
     */
    @Test
    void aLongKeyedStatusIsDisplacedIntoABigintColumn() {
        String yaml = """
                name: billing
                entities:
                  - name: Bill
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal, precision: 18, scale: 2 }
                      - { name: paid,  type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: Bill_Status }
                  - name: Bill_Status
                    kind: setting
                    fields:
                      - { name: id,   type: long,   primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 50 }
                  - name: BillPayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                rollups:
                  - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                      capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1 }
                """;
        Map<String, Object> bill =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing")), "Bill");

        assertEquals("BIGINT", propertyByName(bill, "Status").get("dataType"));
        assertEquals("BIGINT", propertyByName(bill, "DisplacedStatus").get("dataType"));
    }

    /**
     * An aggregate guard's {@code outcome: reject} assigns its status seed to the status property
     * (#9897): over a status entity keyed by {@code long} the seed is a long literal, or the repository
     * does not compile.
     */
    @SuppressWarnings("unchecked")
    @Test
    void aRejectOutcomeOverALongKeyedStatusWritesALongSeed() {
        String yaml = """
                name: bookings
                entities:
                  - name: BookingStatus
                    kind: setting
                    fields:
                      - { name: id,   type: %s, primaryKey: true, generated: true }
                      - { name: name, type: string, required: true, length: 50 }
                  - name: Booking
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: days,   type: decimal }
                      - { name: member, type: string, length: 50 }
                    relations:
                      - { name: Status, kind: manyToOne, to: BookingStatus, function: EntityStatus, init: 1 }
                    checks:
                      - { kind: guard, aggregate: memberDays, minimum: 0, outcome: reject, setStatus: 3, message: No days left }
                  - name: MemberDays
                    fields:
                      - { name: id,        type: integer, primaryKey: true, generated: true }
                      - { name: member,    type: string, length: 50 }
                      - { name: remaining, type: decimal }
                aggregates:
                  - { name: memberDays, of: Booking, op: sum, sum: days, by: [member], into: MemberDays, field: remaining }
                """;
        for (String[] keyAndSeed : new String[][] {{"long", "3L"}, {"integer", "3"}}) {
            Map<String, Object> booking = entityByName(
                    entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml.formatted(keyAndSeed[0])), "bookings")),
                    "Booking");
            Map<String, Object> reject = ((List<Map<String, Object>>) booking.get("checks")).stream()
                                                                                            .filter(check -> "reject".equals(
                                                                                                    check.get("outcome")))
                                                                                            .findFirst()
                                                                                            .orElseThrow();
            assertEquals(keyAndSeed[1], reject.get("statusValue"), "a " + keyAndSeed[0] + " status key");
        }
    }

    /**
     * A parent whose roll-up keeps a status names that status to its repository (#9896), which then
     * announces every authored move of it with the row as it stood before; a roll-up that keeps nothing
     * leaves the parent's repository as it was.
     */
    @Test
    void aParentWhoseRollupKeepsAStatusNamesItToTheRepository() {
        String yaml = """
                name: billing
                entities:
                  - name: Bill
                    fields:
                      - { name: id,    type: integer, primaryKey: true, generated: true }
                      - { name: total, type: decimal, precision: 18, scale: 2 }
                      - { name: paid,  type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: BillStatus }
                  - name: BillStatus
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 50 }
                  - name: BillPayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, composition: true, required: true }
                rollups:
                  - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                      capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1%s }
                """;
        Map<String, Object> keeping = entityByName(
                entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml.formatted(", statusKeeps: [5]")), "billing")),
                "Bill");
        Map<String, Object> keepingNothing =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml.formatted("")), "billing")), "Bill");

        assertEquals("Status", keeping.get("rollupStatuses"));
        assertFalse(keepingNothing.containsKey("rollupStatuses"));
    }

    /**
     * A status two roll-ups move is named to the repository as shared (#9978), which then announces the
     * roll-ups' own derived moves of it too; a status one roll-up moves is not, so its repository stays
     * as it was.
     */
    @Test
    void aStatusTwoRollupsMoveIsNamedAsSharedAndOneRollupsIsNot() {
        String yaml = """
                name: billing
                entities:
                  - name: Bill
                    fields:
                      - { name: id,       type: integer, primaryKey: true, generated: true }
                      - { name: total,    type: decimal, precision: 18, scale: 2 }
                      - { name: paid,     type: decimal, precision: 18, scale: 2 }
                      - { name: credited, type: decimal, precision: 18, scale: 2 }
                    relations:
                      - { name: Status, kind: manyToOne, to: BillStatus }
                  - name: BillStatus
                    kind: setting
                    fields:
                      - { name: id,   type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string,  required: true, length: 50 }
                  - name: BillPayment
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, required: true }
                  - name: Bill_Credit
                    fields:
                      - { name: id,     type: integer, primaryKey: true, generated: true }
                      - { name: amount, type: decimal, precision: 18, scale: 2, required: true }
                    relations:
                      - { name: Bill, kind: manyToOne, to: Bill, required: true }
                rollups:
                  - { name: billPaid, entity: BillPayment, via: Bill, field: paid, op: sum, of: amount,
                      capacity: total, status: Status, statusWhenFull: 2, statusWhenPartial: 1, statusKeeps: [5] }
                %s
                """;
        Map<String, Object> shared = entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml.formatted(
                "  - { name: billCredited, entity: Bill_Credit, via: Bill, field: credited, op: sum, of: amount, capacity: total, status: Status, statusWhenFull: 7 }")),
                "billing")), "Bill");
        Map<String, Object> single =
                entityByName(entities(EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml.formatted("")), "billing")), "Bill");

        assertEquals("Status", shared.get("rollupStatuses"));
        assertEquals("Status", shared.get("rollupSharedStatuses"));
        assertEquals("Status", single.get("rollupStatuses"));
        assertFalse(single.containsKey("rollupSharedStatuses"));
    }

    /** The Java a check's neutral condition renders as - the template layer's half of #7405. */
    @SuppressWarnings("unchecked")
    private static String guardJava(Map<String, Object> check) {
        return JavaLiterals.conditionExpression((List<Map<String, Object>>) check.get("when"));
    }

    /** The Java a check's neutral literal reading renders as - the template layer's half of #7405. */
    @SuppressWarnings("unchecked")
    private static String literalJava(Map<String, Object> check) {
        return JavaLiterals.compareLiteralExpression((Map<String, Object>) check.get("value"));
    }

    /**
     * A {@code requiredWhen} over the LINES (#7560) carries the items coordinates and its item terms as
     * data - an amount or a rate typed {@code decimal}, compared by value in the template layer.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aRequiredWhenOverTheLinesEmitsTheItemsAndTheirTypedTerms() {
        String yaml = """
                name: billing
                seeds:
                  - name: invoice-statuses
                    entity: InvoiceStatus
                    rows:
                      - { id: 1, name: DRAFT }
                      - { id: 2, name: ISSUED }
                entities:
                  - name: InvoiceStatus
                    kind: setting
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: name, type: string }
                  - name: Invoice
                    checks:
                      - { kind: requiredWhen, field: vatGround, whenAnyItem: "vatRate == 0", status: ISSUED,
                          message: "A zero-rated line needs its legal ground (VAT Act art. 114)" }
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: vatGround, type: string, length: 200 }
                    relations:
                      - { name: Status, kind: manyToOne, to: InvoiceStatus, function: EntityStatus, init: DRAFT }
                      - { name: lines, kind: oneToMany, to: InvoiceLine }
                  - name: InvoiceLine
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: vatRate, type: decimal }
                    relations:
                      - { name: Invoice, kind: manyToOne, to: Invoice, composition: true, required: true }
                """;
        Map<String, Object> model = EdmIntentGenerator.buildModelJsonForTest(IntentParser.parse(yaml), "billing");
        List<Map<String, Object>> checks = (List<Map<String, Object>>) entityByName(entities(model), "Invoice").get("checks");
        assertEquals(1, checks.size());
        Map<String, Object> check = checks.get(0);
        assertEquals("InvoiceLine", check.get("itemsEntity"));
        assertEquals("Invoice", check.get("itemsFk"));
        assertEquals("2", check.get("status"));
        assertEquals("Status", check.get("statusProperty"));
        assertNull(check.get("when"), "no record-local condition was authored");
        assertEquals(List.of(
                Map.of("owner", "item", "property", "VatRate", "equal", true, "type", "decimal", "value", "0", "numericKey", false)),
                check.get("whenAnyItem"));
    }
}
