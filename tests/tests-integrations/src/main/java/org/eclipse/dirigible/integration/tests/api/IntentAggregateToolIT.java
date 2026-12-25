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

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.database.DatabaseSystem;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.components.security.domain.Role;
import org.eclipse.dirigible.components.security.service.RoleService;
import org.eclipse.dirigible.components.tenants.service.UserService;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import io.modelcontextprotocol.json.schema.jackson3.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

/**
 * An aggregate an intent declares among its tools ({@code aggregate:}) answers grouped counts, sums
 * and averages computed in the database (#9352).
 *
 * <p>
 * An intent with two aggregates over one entity is generated and published, and the protocol's
 * reference client calls them as the administrator, a reader of the entity, a holder of the role
 * two of its fields are visible to, readers of what the entity points at, and a user with no role.
 * One call answers revenue by month for a year; a period follows the calendar across the year's end
 * and a timestamp across midnight; a group by a relation is named by its target only for a caller
 * who may read the target and by its key for another (#9794), and two targets of one name stay two
 * groups either way; draft and cancelled records are in no group unless the groups are by the
 * status. A group of fewer records than the minimum is not answered, a dimension or a measure over
 * a field the caller may not see is refused, and a user without the entity's read permission is
 * neither shown the tools nor answered by them.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentAggregateToolIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "salesdesk";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String SALES = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/sale/SaleController";
    private static final String CUSTOMERS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/customer/CustomerController";
    private static final String MCP = "/services/mcp/" + PROJECT;
    private static final String PASSWORD = "intent-aggregate-it-password";
    private static final String ADMIN = "admin";
    private static final String SALE_READER = "sale-reader";
    private static final String FINANCE = "finance-holder";
    private static final String STRANGER = "no-role-holder";
    private static final String CUSTOMER_READER = "sale-and-customer-reader";
    private static final String CUSTOMER_WRITER = "sale-and-customer-writer";
    private static final String REGION_READER = "sale-and-region-reader";
    private static final String REGION_PERSPECTIVE_ROLE = "Geography";
    private static final String REGION_NAME = "Old_Town, North";
    private static final String GENERATE =
            "/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent";
    private static final String ANALYSIS = "sales_analysis";
    private static final String OVERVIEW = "sales_overview";
    private static final String PAID = "paid_sales";
    private static final int CONFIRMED = 2;
    private static final int CANCELLED = 9;
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: salesdesk
            description: sales offered to assistants as grouped numbers

            entities:
              - name: SaleStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 40 }
              - name: Customer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Region
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Sale
                fields:
                  - { name: id,      type: integer, primaryKey: true, generated: true }
                  - { name: soldOn,  type: date, required: true, description: The day of the sale }
                  - { name: paidAt,  type: timestamp }
                  - { name: city,    type: string, length: 80 }
                  - { name: channel, type: string, length: 40, visibleTo: [Finance] }
                  - { name: total,   type: decimal, precision: 18, scale: 2, description: What the customer paid }
                  - { name: margin,  type: decimal, precision: 18, scale: 2, visibleTo: [Finance] }
                relations:
                  - { name: customer, kind: manyToOne, to: Customer }
                  - { name: region,   kind: manyToOne, to: Region }
                  - { name: Status, kind: manyToOne, to: SaleStatus, function: EntityStatus, init: 1 }

            permissions:
              - { role: Finance, description: Reads what a sale earns, can: [Sale:write], additive: true }

            seeds:
              - name: sale-statuses
                entity: SaleStatus
                rows:
                  - { id: 1, name: DRAFT,     stage: draft }
                  - { id: 2, name: CONFIRMED, stage: live }
                  - { id: 9, name: CANCELLED, stage: cancelled }
              - name: regions
                entity: Region
                rows:
                  - { id: 1, name: "Old_Town, North" }

            tools:
              - name: sales_analysis
                title: Sales in numbers
                description: Counts sales and sums and averages what they brought, by period, customer, city, channel or status.
                aggregate: Sale
                dimensions: [soldOn, paidAt, customer, region, city, channel, Status]
                measures: ["sum(total)", "avg(total)", "sum(margin)"]
                date: soldOn
                minGroup: 2
              - name: sales_overview
                description: Counts sales by city.
                aggregate: Sale
                dimensions: [city]
                measures: ["sum(total)"]
              - name: paid_sales
                description: Counts the sales paid in a window of days.
                aggregate: Sale
                dimensions: [city]
                date: paidAt
                minGroup: 1
            """;

    /** What Generate ran: the template and the parameters of each model file. */
    private List<Map<String, Object>> codeGenerations;

    @LocalServerPort
    private int port;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private McpTenantAccessService assistantAccess;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private RoleService roleService;

    @Autowired
    private UserService userService;

    @Autowired
    private DataSourcesManager dataSourcesManager;

    @BeforeEach
    void turnAssistantAccessOn() {
        // assistant access is off until a tenant turns it on (#9354)
        assistantAccess.set(DirigibleTestTenant.createDefaultTenant()
                                               .getId(),
                true, List.of(), "mcp-it");
    }

    @Test
    void an_aggregate_answers_grouped_numbers_to_the_users_who_may_read_them() throws Exception {
        generateProject();
        requirePerspectiveRoleOfRegion();
        // an aggregate is an operation of its entity's own generated controller
        assertThat(generated("gen/" + PROJECT + "/api/sale/SaleController.java"))
                                                                                 .contains("@Tool(name = \"" + ANALYSIS
                                                                                         + "\", title = \"Sales in numbers\", value")
                                                                                 // a tool without a title is generated as before there was
                                                                                 // one
                                                                                 .contains("@Tool(name = \"" + OVERVIEW
                                                                                         + "\", value = \"Counts sales by city.\")")
                                                                                 .contains("@Get(\"/tools/" + ANALYSIS + "\")")
                                                                                 .contains("@Get(\"/tools/" + OVERVIEW + "\")")
                                                                                 .contains("@Get(\"/tools/" + PAID + "\")");
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        // the generated code compiles and every tool tells the shape of its answer, so publish reports none
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));

        securityUtil.createUserInDefaultTenant(SALE_READER, PASSWORD, PROJECT + ".Sale.SaleReadOnly");
        securityUtil.createUserInDefaultTenant(FINANCE, PASSWORD, "Finance");
        securityUtil.createUserInDefaultTenant(STRANGER, PASSWORD);
        securityUtil.ensureRole(REGION_PERSPECTIVE_ROLE);
        user(CUSTOMER_READER, PROJECT + ".Sale.SaleReadOnly", PROJECT + ".Customer.CustomerReadOnly",
                PROJECT + ".SaleStatus.SaleStatusReadOnly", PROJECT + ".Region.RegionReadOnly");
        user(CUSTOMER_WRITER, PROJECT + ".Sale.SaleReadOnly", PROJECT + ".Customer.CustomerFullAccess");
        user(REGION_READER, PROJECT + ".Sale.SaleReadOnly", PROJECT + ".Region.RegionReadOnly", REGION_PERSPECTIVE_ROLE);

        // two customers of one name, and a third
        int acme = create(CUSTOMERS, ADMIN, ADMIN, "{\"Name\":\"Acme\"}");
        int otherAcme = create(CUSTOMERS, ADMIN, ADMIN, "{\"Name\":\"Acme\"}");
        int borealis = create(CUSTOMERS, ADMIN, ADMIN, "{\"Name\":\"Borealis\"}");

        // Six confirmed sales, written by the role that may write the channel and the margin. Two were
        // paid a second apart, on the two sides of a midnight that is also the end of a month - the
        // midnight of the day the database stores: PostgreSQL keeps a timestamp's UTC value, H2 its
        // value in the server's zone.
        ZoneId zone = dataSourcesManager.getDefaultDataSource()
                                        .isOfType(DatabaseSystem.POSTGRESQL) ? ZoneOffset.UTC : ZoneId.systemDefault();
        String beforeMidnight = LocalDate.of(2026, 2, 1)
                                         .atStartOfDay(zone)
                                         .minusSeconds(1)
                                         .toInstant()
                                         .toString();
        String atMidnight = LocalDate.of(2026, 2, 1)
                                     .atStartOfDay(zone)
                                     .toInstant()
                                     .toString();
        sale("2025-11-30", null, "Varna", "web", "999", "99", borealis, CONFIRMED);
        sale("2025-12-29", noon("2026-01-10", zone), "Sofia", "web", "100", "10", acme, CONFIRMED);
        sale("2025-12-31", noon("2026-02-10", zone), "Sofia", "web", "200", "20", acme, CONFIRMED);
        sale("2026-01-02", beforeMidnight, "Sofia", "shop", "50", "5", otherAcme, CONFIRMED);
        // a sale whose margin is not known yet: the shop's two sales have one margin between them
        sale("2026-01-15", atMidnight, "Varna", "shop", "150", null, otherAcme, CONFIRMED);
        sale("2026-03-10", null, "Varna", "phone", "500", "50", borealis, CONFIRMED);
        // and three that are no revenue: two drafts (the status a sale is created in) and a cancelled one
        sale("2026-01-20", null, "Sofia", "web", "10000", "1000", acme, null);
        sale("2026-01-22", null, "Sofia", "web", "1", "0", acme, null);
        sale("2026-01-21", null, "Sofia", "web", "7000", "700", acme, CANCELLED);

        // --- the tools are listed with what a call may choose
        McpSyncClient admin = assistant(ADMIN, ADMIN);
        Map<String, Tool> tools = toolsOf(admin);
        assertThat(tools).containsOnlyKeys(ANALYSIS, OVERVIEW, PAID);
        Tool analysis = tools.get(ANALYSIS);
        assertThat(analysis.title()).isEqualTo("Sales in numbers");
        assertThat(analysis.description()).isEqualTo(
                "Counts sales and sums and averages what they brought, by period, customer, city, channel or status.");
        Map<String, Map<String, Object>> arguments = properties(analysis.inputSchema());
        assertThat(arguments).containsOnlyKeys("groupBy", "thenBy", "period", "from", "to", "measure", "limit");
        assertThat(arguments.get("groupBy")).containsEntry("enum",
                List.of("SoldOn", "PaidAt", "Customer", "Region", "City", "Channel", "Status"));
        assertThat(arguments.get("period")).containsEntry("enum", List.of("DAY", "WEEK", "MONTH", "QUARTER", "YEAR"));
        assertThat(arguments.get("measure")).containsEntry("enum", List.of("SumTotal", "AvgTotal", "SumMargin"));
        assertThat(arguments.get("from")).containsEntry("type", "string")
                                         .containsEntry("format", "date");
        assertThat(groupProperties(analysis.outputSchema())).containsOnlyKeys("SoldOn", "PaidAt", "Customer", "Region", "City", "Channel",
                "Status", "Count", "SumTotal", "AvgTotal", "SumMargin");
        assertThat(properties(analysis.outputSchema())).containsOnlyKeys("groups", "smallGroupsLeftOut", "moreGroups");
        // an aggregate without a date groups by no period and has no window
        assertThat(properties(tools.get(OVERVIEW)
                                   .inputSchema())).containsOnlyKeys("groupBy", "thenBy", "measure", "limit");

        McpSyncClient finance = assistant(FINANCE, PASSWORD);

        // --- revenue by month for a year, in one call: the months in order, each a count and a sum
        CallToolResult byMonth = finance.tool(ANALYSIS)
                                        .arguments(Map.of("groupBy", "SoldOn", "period", "MONTH", "from", "2025-12-01", "to", "2026-11-30",
                                                "measure", "SumTotal"))
                                        .call();
        List<Map<String, Object>> months = groups(byMonth);
        assertThat(months).extracting(group -> group.get("SoldOn"))
                          .containsExactly("2025-12", "2026-01");
        assertGroup(months.get(0), 2, "300");
        // the drafts and the cancelled sale of January are not revenue
        assertGroup(months.get(1), 2, "200");
        // only the measure asked for is computed, and no other dimension is answered
        assertThat(months.get(0)).containsEntry("AvgTotal", null)
                                 .containsEntry("City", null);
        // March has one sale: it is not answered, and the answer says some group was left out
        assertThat(structured(byMonth)).containsEntry("smallGroupsLeftOut", true)
                                       .containsEntry("moreGroups", false);
        ValidationResponse conforms = new DefaultJsonSchemaValidator().validate(analysis.outputSchema(), byMonth.structuredContent());
        assertThat(conforms.valid()).as(conforms.errorMessage())
                                    .isTrue();
        // the window's last day is in it
        List<Map<String, Object>> lastDays = groups(finance, ANALYSIS, Map.of("from", "2025-12-29", "to", "2025-12-31"));
        assertThat(lastDays).hasSize(1);
        assertGroup(lastDays.get(0), 2, "300");

        // --- a period follows the calendar: the week of the new year holds the last days of December
        List<Map<String, Object>> weeks = groups(finance, ANALYSIS, Map.of("groupBy", "SoldOn", "period", "WEEK"));
        assertThat(weeks).extracting(group -> group.get("SoldOn"))
                         .containsExactly("2026-W01");
        assertGroup(weeks.get(0), 3, "350");
        List<Map<String, Object>> quarters = groups(finance, ANALYSIS, Map.of("groupBy", "SoldOn", "period", "QUARTER"));
        assertThat(quarters).extracting(group -> group.get("SoldOn"))
                            .containsExactly("2025-Q4", "2026-Q1");
        assertGroup(quarters.get(0), 3, "1299");
        assertGroup(quarters.get(1), 3, "700");
        assertThat(groups(finance, ANALYSIS, Map.of("groupBy", "SoldOn", "period", "YEAR"))).extracting(group -> group.get("SoldOn"))
                                                                                            .containsExactly("2025", "2026");
        // no day has two sales
        assertThat(groups(finance, ANALYSIS, Map.of("groupBy", "SoldOn", "period", "DAY"))).isEmpty();
        // the month is the default, and a timestamp's month ends at midnight; sales never paid are a group
        // of their own, the last
        List<Map<String, Object>> paid = groups(finance, ANALYSIS, Map.of("groupBy", "PaidAt"));
        assertThat(paid).extracting(group -> group.get("PaidAt"))
                        .containsExactly("2026-01", "2026-02", null);
        assertGroup(paid.get(0), 2, "150");
        assertGroup(paid.get(1), 2, "350");
        assertGroup(paid.get(2), 2, "1499");

        // --- a relation is named by its target for who may read the target, and two customers of one name
        // stay two groups
        McpSyncClient customerReader = assistant(CUSTOMER_READER, PASSWORD);
        Map<String, Object> byCustomer = Map.of("groupBy", "Customer", "measure", "SumTotal");
        List<Map<String, Object>> customers = groups(customerReader, ANALYSIS, byCustomer);
        assertThat(customers).extracting(group -> group.get("Customer"))
                             .containsExactly("Borealis", "Acme", "Acme");
        assertGroup(customers.get(0), 2, "1499");
        assertGroup(customers.get(1), 2, "300");
        assertGroup(customers.get(2), 2, "200");
        // the write role of the target reads it too, and the administrator reads everything
        assertThat(groups(assistant(CUSTOMER_WRITER, PASSWORD), ANALYSIS, byCustomer)).isEqualTo(customers);
        assertThat(groups(admin, ANALYSIS, byCustomer)).isEqualTo(customers);
        // who may read the sales and not the customers gets the same groups by their keys (#9794)
        CallToolResult unnamed = finance.tool(ANALYSIS)
                                        .arguments(byCustomer)
                                        .call();
        assertThat(textOf(unnamed)).doesNotContain("Acme")
                                   .doesNotContain("Borealis");
        List<Map<String, Object>> customerKeys = groups(unnamed);
        assertThat(customerKeys).extracting(group -> group.get("Customer"))
                                .containsExactly(String.valueOf(borealis), String.valueOf(acme), String.valueOf(otherAcme));
        assertGroup(customerKeys.get(0), 2, "1499");
        assertGroup(customerKeys.get(1), 2, "300");
        assertGroup(customerKeys.get(2), 2, "200");
        CallToolResult firstTwo = finance.tool(ANALYSIS)
                                         .arguments(Map.of("groupBy", "Customer", "limit", 2))
                                         .call();
        assertThat(groups(firstTwo)).hasSize(2);
        assertThat(structured(firstTwo)).containsEntry("moreGroups", true);
        // two dimensions: the pairs with two sales
        Map<String, Object> byCityAndCustomer = Map.of("groupBy", "City", "thenBy", "Customer");
        assertThat(groups(customerReader, ANALYSIS, byCityAndCustomer)).extracting(group -> group.get("City") + "/" + group.get("Customer"))
                                                                       .containsExactlyInAnyOrder("Sofia/Acme", "Varna/Borealis");
        assertThat(groups(finance, ANALYSIS, byCityAndCustomer)).extracting(group -> group.get("City") + "/" + group.get("Customer"))
                                                                .containsExactlyInAnyOrder("Sofia/" + acme, "Varna/" + borealis);
        // each relation asks its own target: the reader of the customers has the read role of the regions
        // and not the role of their perspective
        Map<String, Object> byRegion = Map.of("groupBy", "Region");
        assertThat(groups(customerReader, ANALYSIS, byRegion)).extracting(group -> group.get("Region"))
                                                              .containsExactly("1");
        McpSyncClient regionReader = assistant(REGION_READER, PASSWORD);
        assertThat(groups(regionReader, ANALYSIS, byRegion)).extracting(group -> group.get("Region"))
                                                            .containsExactly(REGION_NAME);
        assertThat(groups(regionReader, ANALYSIS, Map.of("groupBy", "Region", "thenBy", "Customer"))).extracting(
                group -> group.get("Region"), group -> group.get("Customer"))
                                                                                                     .containsExactlyInAnyOrder(
                                                                                                             tuple(REGION_NAME,
                                                                                                                     String.valueOf(acme)),
                                                                                                             tuple(REGION_NAME,
                                                                                                                     String.valueOf(
                                                                                                                             otherAcme)),
                                                                                                             tuple(REGION_NAME,
                                                                                                                     String.valueOf(
                                                                                                                             borealis)));

        // --- by the status itself the drafts are a group: that is the breakdown asked for
        List<Map<String, Object>> statuses = groups(customerReader, ANALYSIS, Map.of("groupBy", "Status"));
        assertThat(statuses).extracting(group -> group.get("Status"))
                            .containsExactly("CONFIRMED", "DRAFT");
        assertThat(statuses.get(0)).containsEntry("Count", 6);
        assertThat(statuses.get(1)).containsEntry("Count", 2);
        assertThat(groups(finance, ANALYSIS, Map.of("groupBy", "Status"))).extracting(group -> group.get("Status"))
                                                                          .containsExactly("2", "1");

        // --- without a dimension: every confirmed sale as one group, every measure computed
        Map<String, Object> all = groups(finance, ANALYSIS, Map.of()).get(0);
        assertGroup(all, 6, "1999");
        assertThat(decimal(all.get("AvgTotal"))).isEqualByComparingTo("333.166667");
        assertThat(decimal(all.get("SumMargin"))).isEqualByComparingTo("184");

        // --- an aggregate that declares no minimum has the platform's: no city has five sales
        CallToolResult byCity = finance.tool(OVERVIEW)
                                       .arguments(Map.of("groupBy", "City"))
                                       .call();
        assertThat(groups(byCity)).isEmpty();
        assertThat(structured(byCity)).containsEntry("smallGroupsLeftOut", true);
        assertGroup(groups(finance, OVERVIEW, Map.of()).get(0), 6, "1999");

        // --- a window over a timestamp ends where a day's group does: the sale paid at midnight is the
        // only one of its day; the last day is in the window; and a minimum of one answers a group of one
        assertThat(groups(finance, PAID, Map.of("from", "2026-02-01", "to", "2026-02-01")).get(0)).containsEntry("Count", 1);
        assertThat(groups(finance, PAID, Map.of("from", "2026-01-31", "to", "2026-01-31")).get(0)).containsEntry("Count", 1);
        assertThat(groups(finance, PAID, Map.of("from", "2026-01-05", "to", "2026-02-10")).get(0)).containsEntry("Count", 4);
        assertThat(groups(finance, PAID, Map.of("from", "2026-01-11", "to", "2026-02-09")).get(0)).containsEntry("Count", 2);
        List<Map<String, Object>> paidEarly = groups(finance, PAID, Map.of("groupBy", "City", "from", "2026-01-05", "to", "2026-01-20"));
        assertThat(paidEarly).hasSize(1);
        assertThat(paidEarly.get(0)).containsEntry("City", "Sofia")
                                    .containsEntry("Count", 1);
        // an aggregate without measures answers the count alone, and its arguments have no measure
        assertThat(properties(tools.get(PAID)
                                   .inputSchema())).containsOnlyKeys("groupBy", "thenBy", "from", "to", "limit");

        // --- the holder of the role groups by the channel and sums the margin; one sale by phone is left
        // out
        List<Map<String, Object>> channels = groups(finance, ANALYSIS, Map.of("groupBy", "Channel", "measure", "SumMargin"));
        assertThat(channels).extracting(group -> group.get("Channel"))
                            .containsExactly("web", "shop");
        assertThat(decimal(channels.get(0)
                                   .get("SumMargin"))).isEqualByComparingTo("129");
        // the minimum holds for the values a measure is computed from, not only for the rows: the shop
        // has two sales and is answered, but the sum of its one known margin would be that sale's margin
        assertThat(channels.get(1)).containsEntry("Count", 2)
                                   .containsEntry("SumMargin", null);

        // --- a reader of the entity is answered what it may see: the margin is computed for nobody else
        McpSyncClient reader = assistant(SALE_READER, PASSWORD);
        assertThat(toolsOf(reader)).containsOnlyKeys(ANALYSIS, OVERVIEW, PAID);
        List<Map<String, Object>> cities = groups(reader, ANALYSIS, Map.of("groupBy", "City"));
        assertThat(cities).extracting(group -> group.get("City"))
                          .containsExactlyInAnyOrder("Sofia", "Varna");
        assertThat(cities).allSatisfy(group -> assertThat(group).containsEntry("Count", 3)
                                                                .containsEntry("SumMargin", null));
        assertThat(cities).anySatisfy(group -> assertGroup(group, 3, "350"));
        // a dimension and a measure over a field the reader may not see are refused
        CallToolResult refusedDimension = reader.tool(ANALYSIS)
                                                .arguments(Map.of("groupBy", "Channel"))
                                                .call();
        assertThat(refusedDimension.isError()).isTrue();
        assertThat(textOf(refusedDimension)).doesNotContain("shop");
        assertThat(reader.tool(ANALYSIS)
                         .arguments(Map.of("groupBy", "City", "thenBy", "Channel"))
                         .call()
                         .isError()).isTrue();
        CallToolResult refusedMeasure = reader.tool(ANALYSIS)
                                              .arguments(Map.of("groupBy", "City", "measure", "SumMargin"))
                                              .call();
        assertThat(refusedMeasure.isError()).isTrue();
        // a day that is not a date is refused, not read as no window
        assertThat(reader.tool(ANALYSIS)
                         .arguments(Map.of("from", "01.12.2025"))
                         .call()
                         .isError()).isTrue();

        // --- a user with no role is shown neither aggregate and answered by neither
        McpSyncClient stranger = assistant(STRANGER, PASSWORD);
        assertThat(toolsOf(stranger)).isEmpty();
        CallToolResult refused = stranger.tool(unlisted(ANALYSIS))
                                         .arguments(Map.of("groupBy", "City"))
                                         .call();
        assertThat(refused.isError()).isTrue();
        assertThat(textOf(refused)).doesNotContain("Sofia");
        assertThat(stranger.tool(unlisted(OVERVIEW))
                           .call()
                           .isError()).isTrue();
    }

    private void user(String name, String... roles) {
        userService.assignUserRoles(securityUtil.createUserInDefaultTenant(name, PASSWORD), Stream.of(roles)
                                                                                                  .map(roleService::findByName)
                                                                                                  .toArray(Role[]::new));
    }

    /**
     * Gives the perspective of the regions a role of its own, as the entity modeler does - the intent
     * declares none - and generates the code from the model again.
     */
    private void requirePerspectiveRoleOfRegion() {
        String modelFile = PROJECT + ".model";
        JsonObject model = JsonParser.parseString(generated(modelFile))
                                     .getAsJsonObject();
        for (JsonElement entity : model.getAsJsonObject("model")
                                       .getAsJsonArray("entities")) {
            if ("Region".equals(entity.getAsJsonObject()
                                      .get("name")
                                      .getAsString())) {
                entity.getAsJsonObject()
                      .addProperty("perspectiveRole", REGION_PERSPECTIVE_ROLE);
            }
        }
        writeProjectFile(modelFile, model.toString());
        Map<String, Object> generation = codeGenerations.stream()
                                                        .filter(entry -> modelFile.equals(entry.get("path")))
                                                        .findFirst()
                                                        .orElseThrow();
        restAssuredExecutor.execute(() -> given().contentType("application/json")
                                                 .body(Map.of("template", generation.get("templateId"), "parameters",
                                                         generation.get("parameters")))
                                                 .when()
                                                 .post("/services/ide/generate/model/" + WORKSPACE + "/" + PROJECT + "?path=" + modelFile)
                                                 .then()
                                                 .statusCode(201));
        assertThat(generated("gen/" + PROJECT + "/api/region/RegionController.java")).contains(
                "isInAnyRole(\"" + REGION_PERSPECTIVE_ROLE + "\")");
    }

    private static String noon(String day, ZoneId zone) {
        return LocalDate.parse(day)
                        .atTime(12, 0)
                        .atZone(zone)
                        .toInstant()
                        .toString();
    }

    private void sale(String soldOn, String paidAt, String city, String channel, String total, String margin, int customer,
            Integer status) {
        create(SALES, FINANCE, PASSWORD,
                "{\"SoldOn\":\"" + soldOn + "\"," + (paidAt == null ? "" : "\"PaidAt\":\"" + paidAt + "\",") + "\"City\":\"" + city
                        + "\",\"Channel\":\"" + channel + "\",\"Total\":" + total + (margin == null ? "" : ",\"Margin\":" + margin)
                        + ",\"Region\":1,\"Customer\":" + customer + (status == null ? "" : ",\"Status\":" + status) + "}");
    }

    /** A group's count and the sum of its totals. */
    private static void assertGroup(Map<String, Object> group, int count, String sumTotal) {
        assertThat(group).containsEntry("Count", count);
        assertThat(decimal(group.get("SumTotal"))).isEqualByComparingTo(sumTotal);
    }

    private static BigDecimal decimal(Object value) {
        assertThat(value).as("the measure")
                         .isNotNull();
        return new BigDecimal(String.valueOf(value));
    }

    private static List<Map<String, Object>> groups(McpSyncClient assistant, String tool, Map<String, Object> arguments) {
        return groups(assistant.tool(tool)
                               .arguments(arguments)
                               .call());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> groups(CallToolResult result) {
        assertThat(result.isError()).as(textOf(result))
                                    .isNotEqualTo(Boolean.TRUE);
        return (List<Map<String, Object>>) structured(result).get("groups");
    }

    /** The properties of one group of a tool that answers {@code { groups: [...] }}. */
    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> groupProperties(Map<String, Object> schema) {
        Map<String, Object> groups = (Map<String, Object>) properties(schema).get("groups")
                                                                             .get("items");
        return properties(groups);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(CallToolResult result) {
        return (Map<String, Object>) result.structuredContent();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> properties(Map<String, Object> schema) {
        assertThat(schema).as("the schema")
                          .isNotNull();
        return (Map<String, Map<String, Object>>) schema.get("properties");
    }

    private static Map<String, Tool> toolsOf(McpSyncClient assistant) {
        Map<String, Tool> tools = new LinkedHashMap<>();
        assistant.listTools()
                 .list()
                 .tools()
                 .forEach(tool -> tools.put(tool.name(), tool));
        return tools;
    }

    /**
     * A tool the server did not list for this user: the client calls by name only what is listed, so
     * the call is made with a definition it did not get from the server, as a client that kept an
     * earlier list would.
     */
    private static Tool unlisted(String name) {
        return Tool.builder(name, Map.of("type", "object"))
                   .build();
    }

    private static String textOf(CallToolResult result) {
        return result.content()
                     .stream()
                     .filter(TextContent.class::isInstance)
                     .map(content -> ((TextContent) content).text())
                     .reduce("", String::concat);
    }

    private McpSyncClient assistant(String user, String password) {
        String basic = "Basic " + Base64.getEncoder()
                                        .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + MCP)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", basic)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private String generated(String relativePath) {
        IResource resource = repository.getResource(PROJECT_PATH + "/" + relativePath);
        assertThat(resource.exists()).as(relativePath)
                                     .isTrue();
        return new String(resource.getContent(), StandardCharsets.UTF_8);
    }

    private int create(String controller, String user, String password, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                user, password, TIMEOUT_SECONDS);
        return id.get();
    }

    private void generateProject() {
        writeProjectFile("app.intent", INTENT_YAML);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post(GENERATE)
                                                          .then()
                                                          .statusCode(200)
                                                          // the tools the model carries are read by the controller templates
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
                                                          // and the lifecycle classifies what an aggregate counts
                                                          .body("warnings", not(hasItem(containsString("aggregates [Sale]"))))
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        codeGenerations = plan.get();
        for (Map<String, Object> codeGeneration : codeGenerations) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publishProject() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private void writeProjectFile(String relativePath, String content) {
        String path = PROJECT_PATH + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void cleanup() {
        restAssuredExecutor.execute(() -> given().when()
                                                 .delete("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT)
                                                 .then()
                                                 .statusCode(greaterThanOrEqualTo(200)));
        if (repository.hasCollection(PROJECT_PATH)) {
            repository.removeCollection(PROJECT_PATH);
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
