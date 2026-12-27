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

import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.ToolIntent;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.junit.jupiter.api.Test;

/**
 * The tools an application offers to assistants ({@code tools:}) - dirigible #9351.
 *
 * <p>
 * A generated application used to offer an assistant either nothing or - by annotating its
 * controllers by hand - whatever a developer remembered to. The intent now says it: a task-shaped
 * tool over an entity, a report or a hand-written endpoint, each with a description, and the fields
 * no tool may answer.
 */
class ToolsIntentTest {

    private static final String MODEL = """
            name: crm
            entities:
              - name: Country
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100 }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, length: 100, required: true }
                  - { name: city, type: string, length: 100 }
                  - { name: creditLimit, type: decimal }
                  - { name: taxNumber, type: string, length: 20, tools: false }
                relations:
                  - { name: country, kind: manyToOne, to: Country }
                  - { name: referrer, kind: manyToOne, to: Customer, tools: false }
                  - { name: orders, kind: oneToMany, to: Order }
              - name: Order
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: total, type: decimal }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer, required: true }
            reports:
              - name: RevenueByCity
                source: Order
                dimensions: [customer.city]
                measures: ["sum(total)"]
            actions:
              - { name: recalculate, forEntity: Order, page: /crm/recalculate.html }
            """;

    private static IntentModel parse(String tools) {
        return IntentParser.parse(MODEL + "tools:\n" + tools);
    }

    /** The model with a status, a field only a transition writes, and the transition that writes it. */
    private static final String WRITES = MODEL.replace("""
                  - { name: total, type: decimal }
                relations:
            """, """
                  - { name: total, type: decimal }
                  - { name: cancelReason, type: string, length: 200, readOnly: true }
                relations:
                  - { name: Status, kind: manyToOne, to: OrderStatus, function: EntityStatus, init: 1 }
            """)
                                              .replace("reports:\n", """
                                                        - name: OrderStatus
                                                          kind: setting
                                                          fields:
                                                            - { name: id, type: integer, primaryKey: true, generated: true }
                                                            - { name: name, type: string, length: 100 }
                                                      transitions:
                                                        - name: CancelOrder
                                                          forEntity: Order
                                                          from: [1]
                                                          setStatus: 2
                                                          prompt:
                                                            - { field: cancelReason, required: true }
                                                      reports:
                                                      """);

    private static IntentModel parseWrites(String tools) {
        return IntentParser.parse(WRITES + "tools:\n" + tools);
    }

    private static void assertWriteRefused(String tools, String... fragments) {
        List<String> issues = assertThrows(IntentValidationException.class, () -> parseWrites(tools)).getIssues();
        for (String fragment : fragments) {
            assertTrue(issues.stream()
                             .anyMatch(issue -> issue.contains(fragment)),
                    "no issue containing [" + fragment + "] in " + issues);
        }
    }

    private static List<String> issues(String tools) {
        return assertThrows(IntentValidationException.class, () -> parse(tools)).getIssues();
    }

    private static void assertRefused(String tools, String... fragments) {
        List<String> issues = issues(tools);
        for (String fragment : fragments) {
            assertTrue(issues.stream()
                             .anyMatch(issue -> issue.contains(fragment)),
                    "no issue containing [" + fragment + "] in " + issues);
        }
    }

    private static List<Map<String, Object>> entityTools(IntentModel model, String name) {
        return ToolSupport.entityTools(IntentEntities.byName(model)
                                                     .get(name),
                model, relation -> null);
    }

    private static List<Object> labelled(Map<String, Object> tool) {
        return ((List<?>) tool.getOrDefault("labels", List.of())).stream()
                                                                 .map(label -> (Object) ((Map<?, ?>) label).get("name"))
                                                                 .toList();
    }

    // --- what the model files carry ---------------------------------------------------------

    @Test
    void aReadAndASearchLandOnTheirEntityWithTheMembersTheyMayAnswer() {
        IntentModel model = parse("""
                  - { name: customer, description: Reads one customer by its id., read: Customer }
                  - name: find_customers
                    description: Finds customers by city, by country or by a part of their name.
                    search: Customer
                    by: [city, country]
                    text: [name]
                    fields: [name, city]
                """);

        List<Map<String, Object>> tools = entityTools(model, "Customer");
        assertEquals(2, tools.size());

        Map<String, Object> read = tools.get(0);
        assertEquals("customer", read.get("name"));
        assertEquals("read", read.get("kind"));
        assertEquals("Reads one customer by its id.", read.get("description"));
        // every field and to-one relation, in authored order, minus the two kept out of tools - and
        // never the collection, which is no property of the entity
        assertEquals(List.of("Id", "Name", "City", "CreditLimit", "Country"), read.get("fields"));
        assertNull(read.get("by"));
        // a to-one relation is answered with its label, unless it is kept out or not among the fields
        // (#9558)
        assertEquals(List.of(Map.of("name", "Country")), read.get("labels"));

        Map<String, Object> search = tools.get(1);
        assertEquals("search", search.get("kind"));
        // the chosen fields, led by the id a found record is handed to another tool by
        assertEquals(List.of("Id", "Name", "City"), search.get("fields"));
        assertEquals(List.of("City", "Country"), search.get("by"));
        assertEquals(List.of("Name"), search.get("text"));
        assertNull(search.get("labels"));
    }

    /**
     * #9558: a relation is answered without a label when what it is labelled by is kept out of tools -
     * the field itself, or a part of a {@code label:} expression - and the entity says so to the models
     * that point at it.
     */
    @Test
    void aRelationIsNotLabelledByWhatIsKeptOutOfTools() {
        String tool = "tools:\n  - { name: customer, description: Reads one customer., read: Customer }\n";
        String country = "- { name: name, type: string, length: 100 }\n  - name: Customer";
        assertTrue(MODEL.contains(country));

        IntentModel keptOut = IntentParser.parse(
                MODEL.replace(country, "- { name: name, type: string, length: 100, tools: false }\n  - name: Customer") + tool);
        assertEquals(List.of(), labelled(entityTools(keptOut, "Customer").get(0)));
        assertEquals("Name", keptOut(keptOut, "Country"));

        IntentModel expression = IntentParser.parse(MODEL.replace(country,
                "- { name: title, type: string, length: 100 }\n      - { name: code, type: string, length: 9, tools: false }\n    label: \"{title} {code}\"\n  - name: Customer")
                + tool);
        assertEquals(List.of(), labelled(entityTools(expression, "Customer").get(0)));
        assertEquals("Code,Name", keptOut(expression, "Country"));

        assertEquals("", keptOut(parse(tool.substring("tools:\n".length())), "Country"));
    }

    /**
     * #9558: a {@code label:} may be built from what is one relation away - a field kept out of tools,
     * or the {@code Name} of a record labelled by one - and may name its own entity.
     */
    @Test
    void aLabelBuiltFromARelatedRecordsKeptOutFieldIsNoLabel() {
        String entities = """
                name: shop
                entities:
                  - name: Region
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string, length: 50 }
                      - { name: code, type: string, length: 9, tools: false }
                    label: "{title} {code}"
                  - name: Country
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                      - { name: title, type: string, length: 50 }
                    relations:
                      - { name: region, kind: manyToOne, to: Region }
                      - { name: parent, kind: manyToOne, to: Country }
                    label: "%s"
                  - name: Customer
                    fields:
                      - { name: id, type: integer, primaryKey: true, generated: true }
                    relations:
                      - { name: country, kind: manyToOne, to: Country }
                tools:
                  - { name: customer, description: Reads one customer., read: Customer }
                """;
        for (String label : List.of("{title} {region.code}", "{title} {region.name}")) {
            IntentModel model = IntentParser.parse(entities.formatted(label));
            assertEquals(List.of(), labelled(entityTools(model, "Customer").get(0)), label);
            assertEquals("Name", keptOut(model, "Country"), label);
        }
        for (String label : List.of("{title} {region.title}", "{title} {parent.name}")) {
            IntentModel model = IntentParser.parse(entities.formatted(label));
            assertEquals(List.of("Country"), labelled(entityTools(model, "Customer").get(0)), label);
            assertEquals("", keptOut(model, "Country"), label);
        }
    }

    private static String keptOut(IntentModel model, String entity) {
        Map<String, EntityIntent> entities = IntentEntities.byName(model);
        return ToolSupport.keptOutProperties(entities.get(entity), entities);
    }

    /**
     * #9558: this model does not hold who may read a record of another one, so the entry carries what
     * the owner's model says of it - and there is no label where the owner says nothing.
     */
    @Test
    void aRelationToAnotherModelCarriesWhoMayReadItsTarget() {
        IntentModel model = IntentParser.parse(
                "uses:\n  - { model: places, project: places }\n" + MODEL.replace("to: Country }", "to: Region, model: places }")
                        + "tools:\n  - { name: customer, description: Reads one customer., read: Customer }\n");
        EntityIntent customer = IntentEntities.byName(model)
                                              .get("Customer");

        assertEquals(List.of(Map.of("name", "Country", "roleRead", "R", "roleWrite", "W", "perspectiveRole", "P")),
                ToolSupport.entityTools(customer, model, relation -> new ToolSupport.ReadRules("R", "W", "P", false))
                           .get(0)
                           .get("labels"));
        assertNull(ToolSupport.entityTools(customer, model, relation -> new ToolSupport.ReadRules("R", "W", "P", true))
                              .get(0)
                              .get("labels"));
        assertNull(ToolSupport.entityTools(customer, model, relation -> null)
                              .get(0)
                              .get("labels"));
    }

    @Test
    void aReadAndASearchAnswerTheIdWhateverFieldsTheyChoose() {
        IntentModel model = parse("""
                  - { name: customer, description: d, read: Customer, fields: [name] }
                  - { name: find_customers, description: d, search: Customer, fields: [name, id, city] }
                  - { name: add_customer, description: d, create: Customer, fields: [name] }
                """);

        List<Map<String, Object>> tools = entityTools(model, "Customer");
        assertEquals(List.of("Id", "Name"), tools.get(0)
                                                 .get("fields"));
        // named by the author, it stays where they put it
        assertEquals(List.of("Name", "Id", "City"), tools.get(1)
                                                         .get("fields"));
        // a tool that proposes a write carries no value for the key
        assertEquals(List.of("Name"), tools.get(2)
                                           .get("fields"));
    }

    @Test
    void aSearchOfAFileChildAnswersTheIdItsModelIsGiven() {
        // a file child declares no key - the model generation gives it one
        IntentModel model = IntentParser.parse(MODEL.replace("reports:\n", """
                  - name: CustomerFile
                    function: Attachment
                    relations:
                      - { name: customer, kind: manyToOne, to: Customer, required: true, composition: true }
                reports:
                """) + "tools:\n  - { name: find_files, description: d, search: CustomerFile, fields: [customer] }\n");

        assertEquals(List.of("Id", "Customer"), entityTools(model, "CustomerFile").get(0)
                                                                                  .get("fields"));
    }

    @Test
    void aToolIsCarriedOnlyByWhatItIsOver() {
        IntentModel model = parse("""
                  - { name: customer, description: Reads one customer by its id., read: Customer }
                  - { name: revenue_by_city, description: The revenue of each city., report: RevenueByCity }
                """);

        assertTrue(entityTools(model, "Order").isEmpty());
        assertEquals(List.of(Map.of("name", "revenue_by_city", "description", "The revenue of each city.")),
                ToolSupport.reportTools(model.getReports()
                                             .get(0),
                        model));
    }

    private static ToolIntent endpointTool(String endpoint, String name, String title, String description, List<String> roles) {
        ToolIntent tool = new ToolIntent();
        tool.setEndpoint(endpoint);
        tool.setName(name);
        tool.setTitle(title);
        tool.setDescription(description);
        tool.setRoles(roles);
        return tool;
    }

    private static String stub(String endpoint, String name, String description, List<String> roles) {
        return ToolEndpointStubGenerator.stub(endpointTool(endpoint, name, null, description, roles));
    }

    private static List<String> differences(String name, String description, List<String> roles, String endpoint, String source) {
        return ToolEndpointStubGenerator.differences(endpointTool(endpoint, name, null, description, roles), endpoint, source);
    }

    @Test
    void aTitleReachesTheModelTheReportAndTheTransitionOnlyWhenItIsDeclared() {
        IntentModel model = parse("""
                  - { name: customer, title: " Customer card ", description: Reads one customer by its id., read: Customer }
                  - { name: find_customers, description: Finds customers., search: Customer }
                  - { name: revenue_by_city, title: Revenue by city, description: The revenue of each city., report: RevenueByCity }
                """);

        assertEquals("Customer card", entityTools(model, "Customer").get(0)
                                                                    .get("title"));
        assertFalse(entityTools(model, "Customer").get(1)
                                                  .containsKey("title"));
        assertEquals("Revenue by city", ToolSupport.reportTools(model.getReports()
                                                                     .get(0),
                model)
                                                   .get(0)
                                                   .get("title"));
        assertRefused("  - { name: customer, title: ' ', description: d, read: Customer }\n", "tool [customer] declares an empty `title`");
        assertRefused("  - { name: customer, title: , description: d, read: Customer }\n", "tool [customer] declares an empty `title`");
    }

    @Test
    void anEndpointToolsTitleIsScaffoldedAndComparedWithTheClasss() {
        String endpoint = "custom.tools.OpenOrders";
        ToolIntent titled = endpointTool(endpoint, "open_orders", " \"Open\" orders ", "The orders still open.", List.of("Sales"));
        String scaffold = ToolEndpointStubGenerator.stub(titled);

        assertTrue(scaffold.contains("@Tool(name = \"open_orders\", title = \"\\\"Open\\\" orders\", value = \"The orders still open.\")"),
                scaffold);
        assertEquals(List.of(), ToolEndpointStubGenerator.differences(titled, endpoint, scaffold));

        titled.setTitle("Orders to ship");
        String other = only(ToolEndpointStubGenerator.differences(titled, endpoint, scaffold));
        assertTrue(other.contains("[Orders to ship]") && other.contains("titles it [\"Open\" orders]"), other);
        String none = only(ToolEndpointStubGenerator.differences(titled, endpoint,
                stub(endpoint, "open_orders", "The orders still open.", List.of("Sales"))));
        assertTrue(none.contains("declares no title"), none);
        // a title kept in a constant is unknown, and one the intent does not declare is the developer's own
        assertEquals(List.of(), ToolEndpointStubGenerator.differences(titled, endpoint,
                scaffold.replace("title = \"\\\"Open\\\" orders\"", "title = TITLE")));
        assertEquals(List.of(), ToolEndpointStubGenerator.differences(titled, endpoint,
                scaffold.replace("title = \"\\\"Open\\\" orders\"", "title = \"Caf\\u00e9\"")));
        assertEquals(List.of(), differences("open_orders", "The orders still open.", List.of("Sales"), endpoint, scaffold));
    }

    @Test
    void anEndpointToolIsScaffoldedOnceWithTheIntentsNameAndDescription() {
        String stub = stub("custom.tools.OpenOrders", "open_orders", "The orders \"still\" open.", null);

        assertTrue(stub.contains("package custom.tools;"), stub);
        assertTrue(stub.contains("public class OpenOrders {"), stub);
        assertTrue(stub.contains("@Controller"), stub);
        assertTrue(stub.contains("@Get"), stub);
        assertTrue(stub.contains("@Tool(name = \"open_orders\", value = \"The orders \\\"still\\\" open.\")"), stub);
        assertTrue(stub.contains("public record Result("), stub);
        // an endpoint tool that names no roles is scaffolded as it always was
        assertFalse(stub.contains("Roles;"), stub);
        assertFalse(stub.contains("@Roles("), stub);
    }

    @Test
    void anEndpointToolsRolesAreScaffoldedOnItsOperation() {
        String stub = stub("custom.tools.OpenOrders", "open_orders", "The orders still open.", List.of("Sales", "Finance \"EU\", north"));

        assertTrue(stub.contains("import org.eclipse.dirigible.sdk.security.Roles;"), stub);
        assertTrue(stub.contains("""
                    @Get
                    @Roles({"Sales", "Finance \\"EU\\", north"})
                    @Tool(name = "open_orders", value = "The orders still open.")
                """), stub);
        // and the scaffold is what the intent says, read back from its source
        assertEquals(List.of(), differences("open_orders", "The orders still open.", List.of("Finance \"EU\", north", "Sales"),
                "custom.tools.OpenOrders", stub));
    }

    @Test
    void anEndpointClassThatDeclaresTheToolAsTheIntentDoesIsNotReported() {
        String description = "The orders \"still\" open,\nза тази седмица \\ this week.";
        String scaffold = stub("custom.tools.OpenOrders", "open_orders", description, List.of("Sales"));

        assertEquals(List.of(),
                differences("open_orders", "  " + description + "\n", List.of("Sales"), "custom.tools.OpenOrders", scaffold), scaffold);
        // however the developer has laid the same text out - and a class that restricts a tool the intent
        // names no roles for is the developer's own decision
        assertTrue(differences("open_orders", "The orders still open.", null, "custom.tools.OpenOrders", """
                @Controller
                public class OpenOrders {
                    @Get
                    @Roles({"Sales", "Finance"})
                    @org.eclipse.dirigible.sdk.mcp.Tool(value = "The orders "
                            + "still open.", name = "open_orders")
                    public Result run(@QueryParam("city") String city) { return null; }
                }
                """).isEmpty());
    }

    @Test
    void anEndpointClassWithAnotherDescriptionThanTheIntentsIsReportedWithBothSides() {
        String source = stub("custom.tools.OpenOrders", "open_orders", "The orders still open.", List.of("Sales"));

        String advisory =
                only(differences("open_orders", "The orders nobody has shipped yet.", List.of("Sales"), "custom.tools.OpenOrders", source));

        assertTrue(advisory.contains("tool [open_orders]"), advisory);
        assertTrue(advisory.contains("[custom.tools.OpenOrders]"), advisory);
        assertTrue(advisory.contains("[The orders nobody has shipped yet.]"), advisory);
        assertTrue(advisory.contains("[The orders still open.]"), advisory);
        assertTrue(advisory.contains("@Tool"), advisory);
    }

    @Test
    void anEndpointClassWithoutTheToolsNameIsReported() {
        String advisory = only(differences("open_orders", "The orders still open.", null, "custom.tools.OpenOrders", """
                @Controller
                public class OpenOrders {
                    @Get
                    @Tool(name = "pending_orders", value = "The orders still open.")
                    public Result run() { return null; }
                }
                """));

        assertTrue(advisory.contains("tool [open_orders]"), advisory);
        assertTrue(advisory.contains("[custom.tools.OpenOrders]"), advisory);
        assertTrue(advisory.contains("declares no tool of this name"), advisory);
    }

    @Test
    void aNameOrADescriptionKeptInAConstantIsNotComparedAndNotReported() {
        assertTrue(differences("open_orders", "The orders still open.", null, "custom.tools.OpenOrders", """
                public class OpenOrders {
                    private static final String NAME = "open_orders";
                    @Get
                    @Roles("Sales")
                    @Tool(name = NAME, value = "Something else.")
                    public Result run() { return null; }
                }
                """).isEmpty());
        assertTrue(differences("open_orders", "The orders still open.", List.of("Sales"), "custom.tools.OpenOrders", """
                public class OpenOrders {
                    @Get
                    @Roles({AppRoles.SALES, "Finance"})
                    @Tool(name = "open_orders", value = Texts.OPEN_ORDERS)
                    public Result run() { return null; }
                }
                """).isEmpty());
    }

    @Test
    void anEndpointClassAdmittingOtherRolesThanTheIntentsIsReportedWithBothSides() {
        String advisory =
                only(differences("open_orders", "The orders still open.", List.of("Sales", "Finance"), "custom.tools.OpenOrders", """
                        @Controller
                        public class OpenOrders {
                            // @Roles({"Sales", "Finance"}) - what it carried before
                            @Get
                            @Roles(value = {"Sales", "Support",})
                            @Tool(name = "open_orders", value = "The orders still open.")
                            public Result run() { return null; }
                        }
                        """));

        assertTrue(advisory.contains("tool [open_orders]"), advisory);
        assertTrue(advisory.contains("[custom.tools.OpenOrders]"), advisory);
        assertTrue(advisory.contains("[Sales, Finance]"), advisory);
        assertTrue(advisory.contains("admits [Sales, Support]"), advisory);
        assertTrue(advisory.contains("@Roles"), advisory);

        // the class has lost its annotation: the intent's roles restrict nothing
        String open = only(differences("open_orders", "The orders still open.", List.of("Sales"), "custom.tools.OpenOrders",
                stub("custom.tools.OpenOrders", "open_orders", "The orders still open.", null)));
        assertTrue(open.contains("declares the roles [Sales]"), open);
        assertTrue(open.contains("carries no @Roles"), open);
    }

    @Test
    void theRolesOfAToolAreItsOperationsOrElseItsClasss() {
        String classLevel = """
                package custom.tools;

                import org.eclipse.dirigible.sdk.security.Roles;

                /** Offers what is {open} - it's the "open" list; see @Roles("Nobody"). */
                @Controller
                @Roles("Sales")
                public class OpenOrders {
                    private static final char QUOTE = '"';
                    private static final String HINT = "put @Roles(\"Other\") here; {";

                    @Get
                    @Tool(name = "open_orders", value = "The orders still open; @Roles(\"Shown\") is not one.")
                    public Result run(@QueryParam("city") String city) { return null; }

                    @Get("/late")
                    @Roles({})
                    @Tool(name = "late_orders", value = "The orders that are late.")
                    public Result late() { return null; }

                    @Get("/mine")
                    @Roles
                    @Tool(name = "my_orders", value = "The caller's orders.")
                    public Result mine() { return null; }
                }
                """;

        // the class's roles are the operation's when it names none of its own
        assertEquals(List.of(), differences("open_orders", "The orders still open; @Roles(\"Shown\") is not one.", List.of("Sales"),
                "custom.tools.OpenOrders", classLevel));
        // an operation that names its own - none here - is held to those, as the dispatcher holds it
        assertTrue(only(
                differences("late_orders", "The orders that are late.", List.of("Sales"), "custom.tools.OpenOrders", classLevel)).contains(
                        "carries no @Roles"));
        assertTrue(only(differences("my_orders", "The caller's orders.", null, "custom.tools.OpenOrders", classLevel)).contains(
                "declares no roles"));
    }

    @Test
    void theRolesOfAClassAreTheOnesOfTheTypeThatDeclaresTheTool() {
        // a sibling type's roles are not the controller's
        assertTrue(only(differences("open_orders", "d", List.of("Finance"), "custom.tools.OpenOrders", """
                package custom.tools;

                @Roles("Finance")
                class Helper {
                    void help() { if (true) { } }
                }

                @Controller
                public class OpenOrders {
                    @Get
                    @Tool(name = "open_orders", value = "d")
                    public Result run() { return null; }
                }
                """)).contains("carries no @Roles"));
        // nor are an enclosing type's
        assertTrue(only(differences("open_orders", "d", null, "custom.tools.OpenOrders", """
                @Controller
                @Roles("Finance")
                public class Outer {
                    @Controller
                    public static class OpenOrders {
                        @Get
                        @Tool(name = "open_orders", value = "d")
                        public Result run() { return null; }
                    }
                }
                """)).contains("declares no roles"));
        // another annotation that ends in Roles is not this one, and a unicode escape is not compared
        assertTrue(only(differences("open_orders", "d", List.of("Finance"), "custom.tools.OpenOrders", """
                public class OpenOrders {
                    @Get
                    @my.Roles.List({"Finance"})
                    @Tool(name = "open_orders", value = "d")
                    public Result run() { return null; }
                }
                """)).contains("carries no @Roles"));
        assertEquals(List.of(), differences("open_orders", "d", List.of("Café"), "custom.tools.OpenOrders", """
                public class OpenOrders {
                    @Get
                    @Roles("Caf\\u00e9")
                    @Tool(name = "open_orders", value = "d")
                    public Result run() { return null; }
                }
                """));
    }

    @Test
    void theRolesOfAToolNamedByAConstantAreComparedWhenItIsTheClasssOnlyOne() {
        String source = """
                public class OpenOrders {
                    private static final String NAME = "open_orders";
                    @Get
                    @Tool(name = NAME, value = "Something else.")
                    public Result run() { return null; }
                }
                """;

        assertTrue(only(differences("open_orders", "The orders still open.", null, "custom.tools.OpenOrders", source)).contains(
                "declares no roles"));
        assertTrue(only(differences("open_orders", "The orders still open.", List.of("Sales"), "custom.tools.OpenOrders", source)).contains(
                "declares the roles [Sales]"));
        // with two such tools, which one the intent means is not known
        assertEquals(List.of(),
                differences("open_orders", "The orders still open.", null, "custom.tools.OpenOrders",
                        source.replace("    @Get", "    @Get(\"/late\")\n    @Tool(name = LATE, value = \"Late.\")\n"
                                + "    public Result late() { return null; }\n\n    @Get")));
    }

    @Test
    void anEndpointToolNoRoleRestrictsIsReported() {
        String scaffold = stub("custom.tools.OpenOrders", "open_orders", "The orders still open.", null);

        String advisory = only(differences("open_orders", "The orders still open.", null, "custom.tools.OpenOrders", scaffold));

        assertTrue(advisory.contains("tool [open_orders] declares no roles"), advisory);
        assertTrue(advisory.contains("[custom.tools.OpenOrders] carries no @Roles"), advisory);
        assertTrue(advisory.contains("`roles:`"), advisory);
    }

    private static String only(List<String> advisories) {
        assertEquals(1, advisories.size(), advisories.toString());
        return advisories.get(0);
    }

    // --- what the parser refuses ------------------------------------------------------------

    @Test
    void aToolOverSomethingTheIntentDoesNotDeclareIsRefused() {
        assertRefused("  - { name: a, description: d, read: Custmer }\n", "tool [a] references unknown entity [Custmer]",
                "did you mean [Customer]");
        assertRefused("  - { name: a, description: d, search: Invoice }\n", "tool [a] references unknown entity [Invoice]");
        assertRefused("  - { name: a, description: d, report: RevenueByTown }\n", "tool [a] references unknown report [RevenueByTown]");
        assertRefused("  - { name: a, description: d, action: recalculte }\n", "tool [a] references unknown action [recalculte]");
    }

    @Test
    void onlyATransitionIsOfferedAsAnActionTool() {
        // an on-demand action runs a page or a job nobody could review field by field
        assertRefused("  - { name: a, description: d, action: recalculate }\n", "tool [a] offers action [recalculate], an on-demand action",
                "a tool proposes a transition of a record");
        IntentModel model = parseWrites("  - { name: cancel_order, description: Cancels an order., action: CancelOrder }\n");
        List<Map<String, Object>> tools = ToolSupport.transitionTools("CancelOrder", model);
        assertEquals(1, tools.size());
        assertEquals("cancel_order", tools.get(0)
                                          .get("name"));
        assertEquals("Cancels an order.", tools.get(0)
                                               .get("description"));
        // the tool rides its transition, never the entity's controller
        assertTrue(entityTools(model, "Order").isEmpty());
        assertTrue(ToolSupport.transitionTools("ShipOrder", model)
                              .isEmpty());
    }

    // --- tools that propose a change (#9353) ------------------------------------------------

    @Test
    void aCreateAndAnUpdateLandOnTheirEntityWithTheMembersTheyMayWrite() {
        IntentModel model = parseWrites("""
                  - { name: add_customer, description: Proposes a new customer., create: Customer, fields: [name, city, country] }
                  - { name: move_customer, description: Proposes another city for a customer., update: Customer, fields: [city] }
                """);

        List<Map<String, Object>> tools = entityTools(model, "Customer");
        assertEquals(2, tools.size());
        assertEquals("create", tools.get(0)
                                    .get("kind"));
        assertEquals(List.of("Name", "City", "Country"), tools.get(0)
                                                              .get("fields"));
        assertEquals("update", tools.get(1)
                                    .get("kind"));
        assertEquals(List.of("City"), tools.get(1)
                                           .get("fields"));
    }

    /**
     * #9728: the review is read by the person who confirms, so a relation is named there also by a
     * label no tool answers, and an update names the record it changes.
     */
    @Test
    void theReviewOfAProposalNamesItsRelationsAndItsRecord() {
        String name = "- { name: name, type: string, length: 100 }\n  - name: Customer";
        IntentModel model = IntentParser.parse(WRITES.replace(name, name.replace("100 }", "100, tools: false }")) + """
                tools:
                  - { name: add_customer, description: Proposes a new customer., create: Customer, fields: [name, country] }
                  - { name: move_customer, description: Proposes another country., update: Customer, fields: [country] }
                """);
        assertEquals("Name", keptOut(model, "Country"));

        List<Map<String, Object>> tools = entityTools(model, "Customer");
        assertEquals(List.of("Country"), labelled(tools.get(0)));
        assertFalse(tools.get(0)
                         .containsKey("recordLabel"),
                "a create has no record yet");
        assertEquals(List.of("Country"), labelled(tools.get(1)));
        assertEquals("Name", tools.get(1)
                                  .get("recordLabel"));
    }

    /**
     * #9728: a transition is generated apart from its entity, so its input carries how its target is
     * read.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aTransitionsRelationInputSaysHowItsTargetIsRead() {
        IntentModel model = IntentParser.parse(WRITES.replace("- { field: cancelReason, required: true }",
                "- { field: cancelReason, required: true }\n      - { field: customer }")
                + "tools:\n  - { name: cancel_order, description: Cancels an order., action: CancelOrder }\n");

        Map<String, Object> tool = ((List<Map<String, Object>>) GlueIntentGenerator.buildTransitionsForTest(model)
                                                                                   .get(0)
                                                                                   .get("tools")).get(0);
        assertEquals("CancelReason", tool.get("recordLabel"), "the label a picker shows an order by");
        List<Map<String, Object>> inputs = (List<Map<String, Object>>) tool.get("inputs");
        assertFalse(inputs.get(0)
                          .containsKey("target"));
        assertEquals(
                Map.of("entity", "Customer", "perspective", "Customer", "roleRead", "crm.Customer.CustomerReadOnly", "roleWrite",
                        "crm.Customer.CustomerFullAccess", "key", "Id", "keyType", "integer", "label", "Name"),
                inputs.get(1)
                      .get("target"));
    }

    /**
     * #9797: a relation input is of the type of its target's key, in the move's own reading of the
     * answer and in the argument of the tool that proposes it.
     */
    @Test
    @SuppressWarnings("unchecked")
    void aTransitionsRelationInputIsOfTheTypeOfItsTargetsKey() {
        String asking = WRITES.replace("- { field: cancelReason, required: true }",
                "- { field: cancelReason, required: true }\n      - { field: customer }")
                + "tools:\n  - { name: cancel_order, description: Cancels an order., action: CancelOrder }\n";
        String customer = "- name: Customer\n    fields:\n      - { name: id, type: ";
        assertTrue(asking.contains(customer + "integer"), "the fixture's customer");

        for (Map.Entry<String, String> read : Map.of("integer", "relation", "long", "long")
                                                 .entrySet()) {
            Map<String, Object> transition = GlueIntentGenerator
                                                                .buildTransitionsForTest(IntentParser.parse(
                                                                        asking.replace(customer + "integer", customer + read.getKey())))
                                                                .get(0);
            Map<String, Object> prompted = ((List<Map<String, Object>>) transition.get("promptFields")).get(1);
            assertEquals(Map.of("kind", "convert", "type", read.getValue()), prompted.get("reading"));
            Map<String, Object> tool = ((List<Map<String, Object>>) transition.get("tools")).get(0);
            Map<String, Object> input = ((List<Map<String, Object>>) tool.get("inputs")).get(1);
            assertEquals(read.getValue(), input.get("type"));
            assertEquals(read.getKey(), ((Map<String, Object>) input.get("target")).get("keyType"));
        }
    }

    @Test
    void aToolThatProposesNamesEveryFieldItMayWrite() {
        assertWriteRefused("  - { name: a, description: d, create: Customer }\n", "tool [a] creates [Customer] without fields");
        assertWriteRefused("  - { name: a, description: d, update: Customer }\n", "tool [a] updates [Customer] without fields");
        assertWriteRefused("  - { name: a, description: d, create: Custmer, fields: [name] }\n",
                "tool [a] references unknown entity [Custmer]", "did you mean [Customer]");
        assertWriteRefused("  - { name: a, description: d, create: Customer, fields: [town] }\n",
                "tool [a] fields [town] is not a field or a to-one relation of [Customer]");
        assertWriteRefused("  - { name: a, description: d, create: Customer, update: Customer, fields: [name] }\n",
                "tool [a] declares create, update");
    }

    @Test
    void aToolNeverProposesAValueThePersonCouldNotEnter() {
        assertWriteRefused("  - { name: a, description: d, update: Customer, fields: [id] }\n",
                "tool [a] fields [id] is the primary key - no tool proposes a value for it");
        assertWriteRefused("  - { name: a, description: d, create: Customer, fields: [name, taxNumber] }\n",
                "tool [a] fields [taxNumber] is kept out of tools");
        assertWriteRefused("  - { name: a, description: d, update: Order, fields: [cancelReason] }\n",
                "tool [a] fields [cancelReason] is read-only - no tool proposes a value for it");
        assertWriteRefused("  - { name: a, description: d, update: Order, fields: [Status] }\n",
                "tool [a] fields [Status] is the status, which a transition or a flow moves");
    }

    @Test
    void aToolNeedsANameADescriptionAndExactlyOneThingToOffer() {
        assertRefused("  - { description: d, read: Customer }\n", "tool has no name");
        assertRefused("  - { name: FindCustomers, description: d, read: Customer }\n", "tool [FindCustomers] is not a tool name");
        assertRefused("  - { name: a, read: Customer }\n", "tool [a] has no description");
        assertRefused("  - { name: a, description: d }\n", "tool [a] offers nothing");
        assertRefused("  - { name: a, description: d, read: Customer, report: RevenueByCity }\n", "tool [a] declares read, report");
        assertRefused("""
                  - { name: a, description: d, read: Customer }
                  - { name: a, description: d, search: Customer }
                """, "duplicate tool [a]");
    }

    @Test
    void aMemberKeptOutOfToolsIsRefusedWhereverAToolWouldAnswerIt() {
        assertRefused("  - { name: a, description: d, read: Customer, fields: [name, taxNumber] }\n",
                "tool [a] fields [taxNumber] is kept out of tools");
        assertRefused("  - { name: a, description: d, search: Customer, by: [referrer] }\n", "tool [a] by [referrer] is kept out of tools");
        assertRefused("  - { name: a, description: d, search: Customer, text: [taxNumber] }\n",
                "tool [a] text [taxNumber] is kept out of tools");
    }

    @Test
    void aReportThatReadsAMemberKeptOutOfToolsIsNotOffered() {
        String model = MODEL.replace("dimensions: [customer.city]", "dimensions: [customer.taxNumber]");

        List<String> issues = assertThrows(IntentValidationException.class,
                () -> IntentParser.parse(model + "tools:\n  - { name: a, description: d, report: RevenueByCity }\n")).getIssues();

        assertTrue(issues.stream()
                         .anyMatch(issue -> issue.contains("tool [a] offers report [RevenueByCity], which reads [customer.taxNumber]")),
                issues.toString());
    }

    /**
     * What a {@code notExists:} compares decides which rows the tool answers (dirigible #9859). A bare
     * to-one is compared by its key, so a kept-out label behind it is not read.
     */
    @Test
    void aReportWhoseNotExistsComparesAMemberKeptOutOfToolsIsNotOffered() {
        assertNotOffered("match: { reference: customer.taxNumber }", "customer.taxNumber");
        assertNotOffered("match: { customer: customer.referrer }", "customer.referrer");
        assertNotOffered("match: { customer: customer }, between: { start: validFrom, end: validTo, value: placed }", "placed");

        assertEquals(1, IntentParser.parse(withNotExists("match: { customer: customer }"))
                                    .getTools()
                                    .size());
    }

    private static void assertNotOffered(String notExists, String read) {
        String model = withNotExists(notExists);
        List<String> issues = assertThrows(IntentValidationException.class, () -> IntentParser.parse(model)).getIssues();
        assertEquals(1, issues.size(), issues.toString());
        assertTrue(issues.get(0)
                         .contains("tool [a] offers report [Unbilled], which reads [" + read + "]"),
                issues.toString());
    }

    /** Orders without a contract offered as a tool; the customer's name, its label, is kept out. */
    private static String withNotExists(String notExists) {
        return MODEL.replace("- { name: name, type: string, length: 100, required: true }",
                "- { name: name, type: string, length: 100, required: true, tools: false }")
                    .replace("      - { name: total, type: decimal }\n",
                            "      - { name: total, type: decimal }\n      - { name: placed, type: date, tools: false }\n")
                    .replace("reports:\n", """
                              - name: Contract
                                fields:
                                  - { name: id, type: integer, primaryKey: true, generated: true }
                                  - { name: reference, type: string, length: 20 }
                                  - { name: validFrom, type: date }
                                  - { name: validTo, type: date }
                                relations:
                                  - { name: customer, kind: manyToOne, to: Customer }
                            reports:
                              - name: Unbilled
                                source: Order
                                dimensions: [total]
                                notExists: { entity: Contract, %s }
                            """.formatted(notExists))
                + "tools:\n  - { name: a, description: d, report: Unbilled }\n";
    }

    @Test
    void aSearchIsNarrowedByMembersOfItsEntityAndLooksForTextInText() {
        assertRefused("  - { name: a, description: d, search: Customer, by: [town] }\n",
                "tool [a] by [town] is not a field or a to-one relation of [Customer]");
        assertRefused("  - { name: a, description: d, search: Customer, by: [orders] }\n",
                "tool [a] by [orders] is not a field or a to-one relation of [Customer]");
        assertRefused("  - { name: a, description: d, search: Customer, text: [creditLimit] }\n",
                "tool [a] text [creditLimit] is not a string or text field of [Customer]");
        assertRefused("  - { name: a, description: d, read: Customer, by: [city] }\n", "tool [a] declares by, but only a search");
        assertRefused("  - { name: a, description: d, report: RevenueByCity, fields: [city] }\n", "tool [a] declares fields");
    }

    @Test
    void anEndpointIsAClassOfTheProjectsOwnCustomFolder() {
        assertRefused("  - { name: a, description: d, endpoint: gen.crm.api.Tools }\n",
                "tool [a] endpoint [gen.crm.api.Tools] is not a class under custom.");
        assertRefused("  - { name: a, description: d, endpoint: OpenOrders }\n",
                "tool [a] endpoint [OpenOrders] is not a class under custom.");
        assertRefused("""
                  - { name: a, description: d, endpoint: custom.tools.OpenOrders }
                  - { name: b, description: d, endpoint: custom.tools.OpenOrders }
                """, "tool [b] names the endpoint [custom.tools.OpenOrders] of tool [a]");
        assertEquals(1, parse("  - { name: a, description: d, endpoint: custom.tools.OpenOrders }\n").getTools()
                                                                                                     .size());
    }

    private static final String ROLES = """
            permissions:
              - { role: Sales, description: Sells, can: [Order:write] }
              - { role: Back office, description: Keeps the books, can: [Order:read] }
            """;

    @Test
    void anEndpointToolNamesTheRolesThatMayCallIt() {
        IntentModel model = IntentParser.parse(MODEL + ROLES + """
                tools:
                  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: [Sales, Back office] }
                  - { name: b, description: d, endpoint: custom.tools.LateOrders }
                """);

        assertEquals(List.of("Sales", "Back office"), model.getTools()
                                                           .get(0)
                                                           .getRoles());
        assertNull(model.getTools()
                        .get(1)
                        .getRoles());
    }

    @Test
    void theRolesOfAnEndpointToolAreDeclaredRolesAndOnlyAnEndpointNamesThem() {
        assertRolesRefused("  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: [Sale] }\n",
                "tool [a] roles names role [Sale], which the intent does not declare - add it to `permissions`",
                "(declared: Back office, Sales)");
        assertRolesRefused("  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: [] }\n",
                "tool [a] declares an empty `roles`");
        assertRolesRefused("  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: [Sales, Sales] }\n",
                "tool [a] roles names [Sales] more than once");
        assertRolesRefused("  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: [Sales, \"\"] }\n",
                "tool [a] roles lists a blank entry");
        assertRolesRefused("  - { name: a, description: d, read: Customer, roles: [Sales] }\n",
                "tool [a] declares roles, but only an endpoint names its own");
        assertRolesRefused("  - { name: a, description: d, report: RevenueByCity, roles: [Sales] }\n",
                "tool [a] declares roles, but only an endpoint names its own");
        // a key without a value is not an absent key: on an endpoint it would leave the tool open
        assertRolesRefused("  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: }\n",
                "tool [a] declares an empty `roles`");
        assertRolesRefused("  - { name: a, description: d, read: Customer, roles: ~ }\n", "tool [a] declares an empty `roles`");
        // an intent that declares no role at all
        assertRefused("  - { name: a, description: d, endpoint: custom.tools.OpenOrders, roles: [Sales] }\n",
                "tool [a] roles names role [Sales]", "(the intent declares no roles at all)");
    }

    private static void assertRolesRefused(String tools, String... fragments) {
        List<String> issues =
                assertThrows(IntentValidationException.class, () -> IntentParser.parse(MODEL + ROLES + "tools:\n" + tools)).getIssues();
        for (String fragment : fragments) {
            assertTrue(issues.stream()
                             .anyMatch(issue -> issue.contains(fragment)),
                    "no issue containing [" + fragment + "] in " + issues);
        }
    }

    @Test
    void theKeyOfAnEntityIsNeverKeptOutOfTools() {
        String model = MODEL.replace("- { name: total, type: decimal }", "- { name: total, type: decimal, tools: false }")
                            .replaceFirst("- \\{ name: id, type: integer, primaryKey: true, generated: true \\}",
                                    "- { name: id, type: integer, primaryKey: true, generated: true, tools: false }");

        List<String> issues = assertThrows(IntentValidationException.class, () -> IntentParser.parse(model)).getIssues();

        assertTrue(issues.stream()
                         .anyMatch(issue -> issue.contains(
                                 "entity [Country] field [id] is the primary key so it cannot be kept out of tools")),
                issues.toString());
    }

    @Test
    void anUnknownKeyOfAToolIsRefused() {
        assertRefused("  - { name: a, descripton: d, read: Customer }\n", "unknown key [descripton]", "did you mean [description]");
    }
}
