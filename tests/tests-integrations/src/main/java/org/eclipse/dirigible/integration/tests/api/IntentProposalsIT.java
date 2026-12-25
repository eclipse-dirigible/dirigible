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
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.endsWith;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.eclipse.dirigible.components.base.callable.CallableNoResultAndNoException;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.engine.mcp.administration.McpTenantAccessService;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.components.security.service.RoleService;
import org.eclipse.dirigible.components.tenants.domain.User;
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
import io.restassured.path.json.JsonPath;
import io.restassured.response.ValidatableResponse;
import io.modelcontextprotocol.modern.McpSchema.CallToolResult;
import io.modelcontextprotocol.modern.McpSchema.TextContent;
import io.modelcontextprotocol.modern.McpSchema.Tool;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import io.modelcontextprotocol.modern.client.transport.McpHttpRequestCustomizer;

/**
 * A tool that changes data only proposes: a person confirms in the application (#9353).
 *
 * <p>
 * An intent with a create, an update and a transition tool is generated and published together with
 * one hand-written proposing endpoint, and the protocol's reference client calls them as a user who
 * may write the entity. Every call stores a proposal and changes nothing. The proposal is read,
 * confirmed and dismissed only by the person it was made for, by an ordinary signed-in request of
 * the application: another person is answered 404, a request another site made is refused, and no
 * tool confirms. A confirmed proposal is the application's own write - its validations refuse it,
 * its history records it under the person's name with its origin kept - and one its person may no
 * longer make is refused when it is confirmed: after the role was taken away, after the record
 * moved on. A proposal nobody confirmed in time no longer waits, and one whose confirmation was
 * started and did not end is not confirmed again.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentProposalsIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "proposaldesk";
    private static final String TICKETS = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api/ticket/TicketController";
    private static final String TRANSITIONS = "/services/java/" + PROJECT + "/gen/events/" + PROJECT + "/";
    private static final String PROPOSALS = "/services/security/mcp/proposals";
    private static final String CALLS = "/services/security/mcp/administration/calls";
    private static final String PASSWORD = "intent-proposals-it-password";
    private static final String ADMIN = "admin";
    private static final String CLERK = "ticket-clerk";
    private static final String READER = "ticket-reader";
    private static final String WRITE_ROLE = PROJECT + ".Ticket.TicketFullAccess";
    private static final String READ_ROLE = PROJECT + ".Ticket.TicketReadOnly";
    private static final String URGENT_REFUSAL = "An urgent ticket needs a note";
    private static final String SECRET = "kept-from-assistants";
    private static final long TIMEOUT_SECONDS = 90;

    private static final String INTENT_YAML = """
            name: proposaldesk
            description: tickets an assistant may propose changes to

            entities:
              - name: TicketStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }

              - name: Ticket
                history: true
                checks:
                  - { kind: requiredWhen, field: note, when: "priority == 1", message: "An urgent ticket needs a note" }
                fields:
                  - { name: id,           type: integer, primaryKey: true, generated: true }
                  - { name: subject,      type: string, required: true, length: 80, description: What the ticket is about }
                  - { name: note,         type: string, length: 200 }
                  - { name: priority,     type: integer }
                  - { name: closeReason,  type: string, length: 200, label: Reason for closing, readOnly: true }
                  - { name: internalNote, type: string, length: 100, tools: false }
                relations:
                  - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }

            transitions:
              - name: CloseTicket
                forEntity: Ticket
                from: [1]
                setStatus: 2
                label: Close
                prompt:
                  - { field: closeReason, required: true }

            tools:
              - name: open_ticket
                title: New ticket
                description: Opens a ticket.
                create: Ticket
                fields: [subject, note, priority]
              - name: change_ticket
                title: Change of a ticket
                description: Changes the note or the priority of a ticket.
                update: Ticket
                fields: [note, priority]
              - name: close_ticket
                title: Closing a ticket
                description: Closes a ticket with a reason.
                action: CloseTicket

            seeds:
              - name: ticket-statuses
                entity: TicketStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Closed }
            """;

    /** A proposing tool written by hand: the verb is what makes it one. */
    private static final String ESCALATE_JAVA = """
            package custom.tools;

            import org.eclipse.dirigible.sdk.http.Body;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Put;
            import org.eclipse.dirigible.sdk.mcp.Tool;
            import org.eclipse.dirigible.sdk.security.Roles;

            import gen.proposaldesk.data.ticket.TicketEntity;
            import gen.proposaldesk.data.ticket.TicketRepository;

            @Controller
            public class Escalate {

                public record Escalation(String Note) {
                }

                private final TicketRepository tickets;

                public Escalate(TicketRepository tickets) {
                    this.tickets = tickets;
                }

                @Put("/escalate/{id}")
                @Tool(name = "escalate_ticket", value = "Makes a ticket urgent, with the note that says why.")
                @Roles({"proposaldesk.Ticket.TicketFullAccess"})
                public TicketEntity escalate(@PathParam("id") Integer id, @Body Escalation escalation) {
                    TicketEntity ticket = tickets.findById(id);
                    ticket.Priority = 1;
                    ticket.Note = escalation.Note();
                    return tickets.update(ticket);
                }
            }
            """;

    private static final String REVIEW_PROJECT = "reviewdesk";
    private static final String REVIEW_TICKETS =
            "/services/java/" + REVIEW_PROJECT + "/gen/" + REVIEW_PROJECT + "/api/ticket/TicketController";
    private static final String PEOPLE_PROJECT = "review-people";
    private static final String REVIEWER = "review-clerk";
    private static final String TICKETS_ONLY = "review-tickets-only";

    /** Another model's target; its label is kept from assistants, not from the person who confirms. */
    private static final String PEOPLE_YAML = """
            name: people
            description: who a ticket is given to

            entities:
              - name: Engineer
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80, tools: false }

            seeds:
              - name: engineers
                entity: Engineer
                rows:
                  - { id: 1, name: "O'Neil, Ada" }
                  - { id: 2, name: Grace_Hopper }
            """;

    /** Tools that propose a relation: of this model and of another one, by each of the three verbs. */
    private static final String REVIEW_YAML = """
            name: reviewdesk
            description: tickets whose proposed changes are reviewed by name
            languages: [en, bg]

            uses:
              - { model: people, project: review-people }

            entities:
              - name: TicketStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Category
                multilingual: true
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Agent
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80, visibleTo: [Dispatch] }
              - name: Ticket
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: category, kind: manyToOne, to: Category }
                  - { name: engineer, kind: manyToOne, to: Engineer, model: people }
                  - { name: agent, kind: manyToOne, to: Agent }
                  - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }

            transitions:
              - name: AssignTicket
                forEntity: Ticket
                from: [1]
                setStatus: 2
                label: Assign
                prompt:
                  - { field: engineer, required: true }
                  - { field: category }
                  - { field: agent }

            permissions:
              - { role: Dispatch, description: Sees who a ticket is given to, can: [Agent:write], additive: true }

            tools:
              - { name: open_ticket, description: Opens a ticket., create: Ticket, fields: [title, category, engineer] }
              - { name: change_ticket, description: Changes a ticket., update: Ticket, fields: [title, category, engineer, agent] }
              - { name: assign_ticket, description: Assigns a ticket., action: AssignTicket }

            seeds:
              - name: ticket-statuses
                entity: TicketStatus
                rows:
                  - { id: 1, name: Open }
                  - { id: 2, name: Assigned }
              - name: agents
                entity: Agent
                rows:
                  - { id: 1, name: Withheld One }
                  - { id: 2, name: Withheld Two }
              - name: categories
                entity: Category
                rows:
                  - { id: 1, name: "Water, cold" }
                  - { id: 2, name: Power }
              - name: categories-bg
                entity: Category
                language: bg
                rows:
                  - { id: 2, name: "Ток" }
            """;

    private static final String LONG_KEYS_PROJECT = "longkeydesk";
    private static final String CARRIERS_PROJECT = "longkey-carriers";
    private static final String DISPATCHER = "long-key-dispatcher";
    /** The first key of the long-keyed targets: no int holds it. */
    private static final long KEY_FLOOR = 3_000_000_000L;

    /** Another model's target with a long key (#9797). */
    private static final String CARRIERS_YAML = """
            name: carriers
            description: who carries a parcel

            entities:
              - name: Carrier
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: { from: 3000000000 } }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Booking
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: carrier, kind: manyToOne, to: Carrier }
            """;

    /**
     * A move, create-froms and an export asked for relations, to targets of a long key and of an
     * integer one.
     */
    private static final String LONG_KEYS_YAML = """
            name: longkeydesk
            description: parcels sent to depots whose keys no int holds

            uses:
              - { model: carriers, project: longkey-carriers }

            entities:
              - name: ParcelStatus
                kind: setting
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 100 }
              - name: Depot
                fields:
                  - { name: id,   type: long, primaryKey: true, generated: { from: 3000000000 } }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Zone
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Parcel
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: depot, kind: manyToOne, to: Depot }
                  - { name: carrier, kind: manyToOne, to: Carrier, model: carriers }
                  - { name: zone, kind: manyToOne, to: Zone }
                  - { name: Status, kind: manyToOne, to: ParcelStatus, function: EntityStatus, init: 1 }
              - name: Pickup
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string, length: 80 }
                relations:
                  - { name: parcel, kind: manyToOne, to: Parcel }
                  - { name: depot, kind: manyToOne, to: Depot }
              - name: ExportRun

            transitions:
              - name: SendParcel
                forEntity: Parcel
                from: [1]
                setStatus: 2
                label: Send
                prompt:
                  - { field: depot, required: true }
                  - { field: carrier }
                  - { field: zone }

            generates:
              - name: RequestPickup
                from: Parcel
                to: Pickup
                map: { parcel: id, title: title }
                prompt:
                  - { field: depot, required: true }
              - name: BookCarrier
                from: Parcel
                to: Booking
                uses: carriers
                map: { title: title }
                prompt:
                  - { field: carrier, required: true }

            exports:
              - name: ParcelsOfDepot
                source: Parcel
                format: delimited
                lineEnding: lf
                ledger: ExportRun
                parameters: [{ name: depot }]
                records:
                  - type: line
                    fields: [{ from: title }]

            tools:
              - { name: send_parcel, description: Sends a parcel to a depot., action: SendParcel }

            seeds:
              - name: parcel-statuses
                entity: ParcelStatus
                rows:
                  - { id: 1, name: New }
                  - { id: 2, name: Sent }
            """;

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
    void a_tool_that_changes_data_stores_a_proposal_only_its_person_confirms() throws Exception {
        writeProjectFile("custom/tools/Escalate.java", ESCALATE_JAVA);
        generateProject();
        assertThat(generated("gen/" + PROJECT + "/api/ticket/TicketController.java")).contains("@Post(\"/tools/open_ticket\")")
                                                                                     .contains("@Put(\"/tools/change_ticket/{id}\")")
                                                                                     .contains("@Tool(name = \"open_ticket\"");
        assertThat(generated("gen/events/" + PROJECT + "/CloseTicketTransition.java")).contains("@Post(\"/tools/close_ticket/{id}\")");
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));

        User clerk = securityUtil.createUserInDefaultTenant(CLERK, PASSWORD);
        securityUtil.assignRoleToUser(CLERK, clerk.getTenant()
                                                  .getId(),
                WRITE_ROLE);
        securityUtil.createUserInDefaultTenant(READER, PASSWORD, READ_ROLE);

        int existing = create("{\"Subject\":\"Printer\",\"Note\":\"out of toner\",\"Priority\":3,\"InternalNote\":\"" + SECRET + "\"}");

        // --- what the assistant of a person who may write is offered: tools that say they only propose
        McpSyncClient assistant = assistant(CLERK, PASSWORD);
        Map<String, Tool> tools = toolsOf(assistant);
        assertThat(tools).containsOnlyKeys("open_ticket", "change_ticket", "close_ticket", "escalate_ticket");
        for (Tool tool : tools.values()) {
            assertThat(tool.annotations()
                           .readOnlyHint()).as(tool.name())
                                           .isFalse();
            assertThat(tool.description()).as(tool.name())
                                          .startsWith("Proposes a change and does not make it")
                                          .contains("confirms it in the application");
            assertThat(properties(tool.outputSchema())).as(tool.name())
                                                       .containsKeys("proposalId", "status", "expiresAt", "reviewUrl");
        }
        assertThat(tools.get("open_ticket")
                        .description()).endsWith("Opens a ticket.");
        assertThat(List.of(tools.get("open_ticket")
                                .title(),
                tools.get("change_ticket")
                     .title(),
                tools.get("close_ticket")
                     .title(),
                tools.get("escalate_ticket")
                     .title())).containsExactly("New ticket", "Change of a ticket", "Closing a ticket", "Escalate ticket");
        // only the fields the tool names: never the key, the status, the read-only one or the one kept out
        assertThat(properties(tools.get("open_ticket")
                                   .inputSchema())).containsOnlyKeys("Subject", "Note", "Priority");
        assertThat(properties(tools.get("change_ticket")
                                   .inputSchema())).containsOnlyKeys("id", "Note", "Priority");
        assertThat(properties(tools.get("close_ticket")
                                   .inputSchema())).containsOnlyKeys("id", "CloseReason");
        // a person who may only read is offered none of them, and answered by none
        McpSyncClient readerAssistant = assistant(READER, PASSWORD);
        assertThat(toolsOf(readerAssistant)).isEmpty();
        assertThat(readerAssistant.tool(unlisted("open_ticket"))
                                  .arguments(Map.of("Subject", "Not mine to open"))
                                  .call()
                                  .isError()).isTrue();

        // --- a call stores a proposal and changes nothing
        CallToolResult proposed = assistant.tool("open_ticket")
                                           .arguments(Map.of("Subject", "Scanner", "Note", "jams on every page", "Priority", 2))
                                           .call();
        assertThat(proposed.isError()).as(textOf(proposed))
                                      .isNotEqualTo(Boolean.TRUE);
        long opening = idOf(proposed);
        assertThat(structured(proposed)).containsEntry("status", "proposed");
        assertThat((String) structured(proposed).get("reviewUrl")).endsWith("/services/web/application/#/proposals/" + opening);
        assertThat(ticketCount()).isEqualTo(1);

        // an argument the tool does not declare is refused at the call: nothing unreviewed rides along
        for (Map<String, Object> smuggled : List.of(Map.<String, Object>of("Subject", "x", "InternalNote", "y"),
                Map.<String, Object>of("Subject", "x", "Status", 2), Map.<String, Object>of("Subject", "x", "Id", 99))) {
            CallToolResult refused = assistant.tool("open_ticket")
                                              .arguments(smuggled)
                                              .call();
            assertThat(refused.isError()).as(smuggled.toString())
                                         .isTrue();
        }
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .statusCode(200)
                                     .body("id", equalTo(List.of((int) opening)))
                                     .body("[0].tool", equalTo("open_ticket"))
                                     .body("[0].application", equalTo(PROJECT)));

        // --- the proposal is its person's: another person is shown none, and can decide none
        asPerson(ADMIN, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .statusCode(200)
                                     .body("$", empty()));
        for (String decision : List.of("", "/confirm", "/dismiss")) {
            asPerson(ADMIN, () -> (decision.isEmpty() ? given().when()
                                                               .get(PROPOSALS + "/" + opening)
                    : given().when()
                             .post(PROPOSALS + "/" + opening + decision)).then()
                                                                         .statusCode(404));
        }
        // a read never confirms, and a request another site made in the person's browser is refused
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + opening + "/confirm")
                                     .then()
                                     .statusCode(not(equalTo(200))));
        asPerson(CLERK, () -> given().header("Sec-Fetch-Site", "cross-site")
                                     .when()
                                     .post(PROPOSALS + "/" + opening + "/confirm")
                                     .then()
                                     .statusCode(403));
        assertThat(ticketCount()).isEqualTo(1);

        // --- what the person reviews: every value the proposal would write, under the application's labels
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + opening)
                                     .then()
                                     .statusCode(200)
                                     .body("tool", equalTo("open_ticket"))
                                     .body("description", containsString("Opens a ticket."))
                                     .body("available", equalTo(true))
                                     .body("fields.name", equalTo(List.of("Subject", "Note", "Priority")))
                                     .body("fields.find { it.name == 'Subject' }.proposed", equalTo("Scanner"))
                                     .body("fields.find { it.name == 'Priority' }.proposed", equalTo(2))
                                     .body("fields.changed", everyItem(equalTo(true))));

        // --- confirmed, it is the application's own write, made by the person, with its origin kept
        AtomicInteger opened = new AtomicInteger();
        asPersonOnce(CLERK, () -> opened.set(given().when()
                                                    .post(PROPOSALS + "/" + opening + "/confirm")
                                                    .then()
                                                    .statusCode(200)
                                                    .extract()
                                                    .path("Id")));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + opened.get())
                                     .then()
                                     .statusCode(200)
                                     .body("Subject", equalTo("Scanner"))
                                     .body("Note", equalTo("jams on every page"))
                                     .body("Priority", equalTo(2))
                                     .body("Status", equalTo(1))
                                     .body("InternalNote", nullValue()));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + opened.get() + "/history")
                                     .then()
                                     .statusCode(200)
                                     .body("$", not(empty()))
                                     .body("Source", everyItem(equalTo("ASSIST")))
                                     .body("ChangedBy", everyItem(equalTo(CLERK))));
        // the same change made by hand is recorded as the person's own
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + existing + "/history")
                                     .then()
                                     .statusCode(200)
                                     .body("Source", everyItem(equalTo("USER"))));
        // a confirmed proposal no longer waits: it cannot be confirmed twice
        asPerson(CLERK, () -> given().when()
                                     .post(PROPOSALS + "/" + opening + "/confirm")
                                     .then()
                                     .statusCode(404));
        assertThat(ticketCount()).isEqualTo(2);

        // --- the application's validations hold at confirmation, in its own words, and the proposal waits
        // on
        long urgent = idOf(assistant.tool("open_ticket")
                                    .arguments(Map.of("Subject", "Outage", "Priority", 1))
                                    .call());
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + urgent + "/confirm")
                                         .then()
                                         .statusCode(400)
                                         .body("message", containsString(URGENT_REFUSAL)));
        assertThat(ticketCount()).isEqualTo(2);
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .body("id", hasItem((int) urgent)));
        // dismissed, it is gone and nothing was changed
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + urgent + "/dismiss")
                                         .then()
                                         .statusCode(204));
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .body("$", empty()));
        assertThat(ticketCount()).isEqualTo(2);

        // --- an update shows what the record holds now beside what is proposed, and writes only that
        long change = idOf(assistant.tool("change_ticket")
                                    .arguments(Map.of("id", existing, "Priority", 5))
                                    .call());
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + change)
                                     .then()
                                     .statusCode(200)
                                     .body("target.id", equalTo(existing))
                                     .body("fields.name", equalTo(List.of("Priority")))
                                     .body("fields[0].current", equalTo(3))
                                     .body("fields[0].proposed", equalTo(5))
                                     .body("fields[0].changed", equalTo(true))
                                     .body("toString()", not(containsString(SECRET))));
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + change + "/confirm")
                                         .then()
                                         .statusCode(200));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + existing)
                                     .then()
                                     .body("Priority", equalTo(5))
                                     .body("Note", equalTo("out of toner"))
                                     .body("Subject", equalTo("Printer"))
                                     .body("InternalNote", equalTo(SECRET)));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + existing + "/history")
                                     .then()
                                     .body("findAll { it.Property == 'Priority' && it.NewValue == '5' }.Source", equalTo(List.of("ASSIST")))
                                     .body("findAll { it.Property == 'Priority' && it.NewValue == '5' }.ChangedBy",
                                             equalTo(List.of(CLERK))));

        // --- the hand-written proposing tool: stored, shown as the proposal carries it, written on
        // confirmation
        long escalation = idOf(assistant.tool("escalate_ticket")
                                        .arguments(Map.of("id", existing, "Note", "customer is waiting"))
                                        .call());
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + existing)
                                     .then()
                                     .body("Priority", equalTo(5)));
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + escalation)
                                     .then()
                                     .statusCode(200)
                                     .body("fields.name", equalTo(List.of("Note")))
                                     .body("fields[0].proposed", equalTo("customer is waiting")));
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + escalation + "/confirm")
                                         .then()
                                         .statusCode(200));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + existing)
                                     .then()
                                     .body("Priority", equalTo(1))
                                     .body("Note", equalTo("customer is waiting")));

        // --- a record that moved on: the transition is refused at confirmation, as on its own button
        long closing = idOf(assistant.tool("close_ticket")
                                     .arguments(Map.of("id", opened.get(), "CloseReason", "duplicate"))
                                     .call());
        long closingExisting = idOf(assistant.tool("close_ticket")
                                             .arguments(Map.of("id", existing, "CloseReason", "replaced the printer"))
                                             .call());
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + opened.get())
                                     .then()
                                     .body("Status", equalTo(1)));
        // somebody closes the first ticket by hand while its proposal waits
        asPersonOnce(ADMIN, () -> given().contentType("application/json")
                                         .body("{\"id\":" + opened.get() + ",\"values\":{\"CloseReason\":\"closed by hand\"}}")
                                         .when()
                                         .post(TRANSITIONS + "CloseTicketTransition/run")
                                         .then()
                                         .statusCode(200));
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + closing + "/confirm")
                                         .then()
                                         .statusCode(409));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + opened.get())
                                     .then()
                                     .body("Status", equalTo(2))
                                     .body("CloseReason", equalTo("closed by hand")));
        // the other one is still open, so its proposal is the move itself, with the reason it carries
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + closingExisting + "/confirm")
                                         .then()
                                         .statusCode(200));
        asPerson(ADMIN, () -> given().when()
                                     .get(TICKETS + "/" + existing)
                                     .then()
                                     .body("Status", equalTo(2))
                                     .body("CloseReason", equalTo("replaced the printer")));

        // --- a proposal nobody confirmed in time no longer waits
        long late = idOf(assistant.tool("open_ticket")
                                  .arguments(Map.of("Subject", "Too late"))
                                  .call());
        expire(late);
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .body("id", not(hasItem((int) late))));
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + late)
                                     .then()
                                     .statusCode(404));
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + late + "/confirm")
                                         .then()
                                         .statusCode(409)
                                         .body("messageKey", equalTo("application-core:refusals.mcp.proposalExpired")));
        assertThat(ticketCount()).isEqualTo(2);

        // --- a confirmation that was started and did not end - an instance that stopped - is not run
        // again:
        // the change may have been made, so its person is told and can only dismiss the proposal
        long interrupted = idOf(assistant.tool("open_ticket")
                                         .arguments(Map.of("Subject", "Perhaps already opened"))
                                         .call());
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + interrupted)
                                     .then()
                                     .statusCode(200)
                                     .body("confirmationStartedAt", nullValue()));
        startConfirmation(interrupted);
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS)
                                     .then()
                                     .body("find { it.id == " + interrupted + " }.confirmationStartedAt", notNullValue()));
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + interrupted + "/confirm")
                                         .then()
                                         .statusCode(409)
                                         .body("messageKey", equalTo("application-core:refusals.mcp.proposalStarted")));
        assertThat(ticketCount()).isEqualTo(2);
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + interrupted + "/dismiss")
                                         .then()
                                         .statusCode(200)
                                         .body("mayHaveChanged", equalTo(true)));
        asPerson(CLERK, () -> given().when()
                                     .get(PROPOSALS + "/" + interrupted)
                                     .then()
                                     .statusCode(404));

        // --- two confirmations at the same moment make one change
        long twice = idOf(assistant.tool("open_ticket")
                                   .arguments(Map.of("Subject", "Opened once"))
                                   .call());
        assertThat(confirmTwiceAtOnce(twice)).containsOnlyOnce(200)
                                             .allMatch(status -> status == 200 || status == 404 || status == 409);
        assertThat(ticketCount()).isEqualTo(3);

        // --- a role taken away: what the person may no longer do is refused when it is confirmed
        long afterwards = idOf(assistant.tool("open_ticket")
                                        .arguments(Map.of("Subject", "Proposed while still a clerk"))
                                        .call());
        takeRolesAway(clerk);
        asPersonOnce(CLERK, () -> given().when()
                                         .post(PROPOSALS + "/" + afterwards + "/confirm")
                                         .then()
                                         .statusCode(403));
        assertThat(ticketCount()).isEqualTo(3);
        // and the assistant is no longer offered what the person may no longer do
        assertThat(toolsOf(assistant(CLERK, PASSWORD))).isEmpty();

        // --- every proposal and what became of it is in the tenant's call record, without its values
        asPerson(ADMIN, () -> given().when()
                                     .get(CALLS)
                                     .then()
                                     .statusCode(200)
                                     .body("calls.findAll { it.proposalId == " + opening + " }.outcome",
                                             equalTo(List.of("CONFIRMED", "PROPOSED")))
                                     .body("calls.findAll { it.proposalId == " + urgent + " }.outcome",
                                             equalTo(List.of("DISMISSED", "REFUSED", "PROPOSED")))
                                     .body("calls.findAll { it.proposalId == " + interrupted + " }.outcome",
                                             equalTo(List.of("INTERRUPTED", "PROPOSED")))
                                     .body("calls.findAll { it.proposalId == " + closing + " }.outcome",
                                             equalTo(List.of("REFUSED", "PROPOSED")))
                                     .body("calls.findAll { it.proposalId == " + afterwards + " }.outcome",
                                             equalTo(List.of("REFUSED", "PROPOSED")))
                                     .body("calls.findAll { it.proposalId == " + opening + " }.person", everyItem(equalTo(CLERK)))
                                     .body("toString()", not(containsString("jams on every page"))));
    }

    /**
     * The person who confirms reads what a relation points at, not its id (#9728): of this model and of
     * another one, for a create, an update and a transition - and which record is changed. What they
     * may not read, and a record that does not exist, stays the id that was proposed.
     */
    @Test
    void a_review_names_the_record_and_what_its_relations_point_at() {
        generateProject(PEOPLE_PROJECT, PEOPLE_YAML);
        generateProject(REVIEW_PROJECT, REVIEW_YAML);
        publishProject(PEOPLE_PROJECT);
        publishProject(REVIEW_PROJECT);
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + REVIEW_PROJECT + "/') }", empty()));
        userService.assignUserRoles(securityUtil.createUserInDefaultTenant(REVIEWER, PASSWORD),
                roleService.findByName(REVIEW_PROJECT + ".Ticket.TicketFullAccess"),
                roleService.findByName(REVIEW_PROJECT + ".Category.CategoryReadOnly"),
                roleService.findByName(REVIEW_PROJECT + ".Agent.AgentReadOnly"),
                roleService.findByName(PEOPLE_PROJECT + ".Engineer.EngineerReadOnly"));
        securityUtil.createUserInDefaultTenant(TICKETS_ONLY, PASSWORD, REVIEW_PROJECT + ".Ticket.TicketFullAccess");
        int leak = create(REVIEW_TICKETS, "{\"Title\":\"Leak_1, north\",\"Category\":1,\"Engineer\":1,\"Agent\":1}");
        int untitled = create(REVIEW_TICKETS, "{\"Category\":1}");

        McpSyncClient assistant = assistant(REVIEW_PROJECT, REVIEWER, PASSWORD);
        long opening = proposalOf(assistant, "open_ticket", Map.of("Title", "Outage", "Category", 2, "Engineer", 2));
        asPerson(REVIEWER, () -> review(opening).body("subject", equalTo("Ticket"))
                                                .body(field("Category", "proposed"), equalTo(2))
                                                .body(field("Category", "current"), nullValue())
                                                .body(field("Category", "currentText"), nullValue())
                                                .body(field("Category", "proposedText"), equalTo("Power"))
                                                .body(field("Engineer", "proposedText"), equalTo("Grace_Hopper"))
                                                .body(field("Title", "proposedText"), nullValue()));

        long change = proposalOf(assistant, "change_ticket", Map.of("id", leak, "Category", 2, "Engineer", 2));
        asPerson(REVIEWER, () -> review(change).body("subject", equalTo("Ticket Leak_1, north"))
                                               .body(field("Category", "current"), equalTo(1))
                                               .body(field("Category", "currentText"), equalTo("Water, cold"))
                                               .body(field("Category", "proposedText"), equalTo("Power"))
                                               .body(field("Engineer", "currentText"), equalTo("O'Neil, Ada"))
                                               .body(field("Engineer", "proposedText"), equalTo("Grace_Hopper")));
        // in the language of the person who reads it
        asPerson(REVIEWER, () -> given().header("Accept-Language", "bg")
                                        .when()
                                        .get(PROPOSALS + "/" + change)
                                        .then()
                                        .statusCode(200)
                                        .body(field("Category", "proposedText"), equalTo("Ток")));

        long assigning = proposalOf(assistant, "assign_ticket", Map.of("id", leak, "Engineer", 2, "Category", 2));
        asPerson(REVIEWER, () -> review(assigning).body("subject", equalTo("Assign Leak_1, north"))
                                                  .body(field("Engineer", "current"), equalTo(1))
                                                  .body(field("Engineer", "currentText"), equalTo("O'Neil, Ada"))
                                                  .body(field("Engineer", "proposedText"), equalTo("Grace_Hopper"))
                                                  .body(field("Category", "currentText"), equalTo("Water, cold"))
                                                  .body(field("Category", "proposedText"), equalTo("Power")));

        // a label the person may read the record of, but not itself
        for (String tool : List.of("change_ticket", "assign_ticket")) {
            long withheld = proposalOf(assistant, tool, Map.of("id", leak, "Engineer", 2, "Agent", 2));
            asPerson(REVIEWER, () -> review(withheld).body(field("Agent", "current"), equalTo(1))
                                                     .body(field("Agent", "proposed"), equalTo(2))
                                                     .body(field("Agent", "currentText"), nullValue())
                                                     .body(field("Agent", "proposedText"), nullValue())
                                                     .body(field("Engineer", "proposedText"), equalTo("Grace_Hopper")));
        }

        // a record without a label is named by its id, and one that does not exist by the id proposed
        for (String tool : List.of("change_ticket", "assign_ticket")) {
            long missing = proposalOf(assistant, tool, Map.of("id", untitled, "Category", 99, "Engineer", 99));
            asPerson(REVIEWER, () -> review(missing).body("subject", endsWith(" " + untitled))
                                                    .body(field("Category", "currentText"), equalTo("Water, cold"))
                                                    .body(field("Category", "proposed"), equalTo(99))
                                                    .body(field("Category", "proposedText"), nullValue())
                                                    .body(field("Engineer", "proposed"), equalTo(99))
                                                    .body(field("Engineer", "proposedText"), nullValue()));
        }

        // who may write the tickets and read nothing they point at reviews the ids
        McpSyncClient limited = assistant(REVIEW_PROJECT, TICKETS_ONLY, PASSWORD);
        for (String tool : List.of("change_ticket", "assign_ticket")) {
            long blind = proposalOf(limited, tool, Map.of("id", leak, "Category", 2, "Engineer", 2));
            asPerson(TICKETS_ONLY, () -> review(blind).body("subject", endsWith(" Leak_1, north"))
                                                      .body(field("Category", "current"), equalTo(1))
                                                      .body("fields.currentText", everyItem(nullValue()))
                                                      .body("fields.proposedText", everyItem(nullValue())));
        }
    }

    /**
     * #9797: an input that asks for a relation takes the key of its target whatever the key's type - by
     * the button, by a confirmed proposal and by a create-from.
     */
    @Test
    void a_relation_input_takes_a_key_no_int_holds() {
        generateProject(CARRIERS_PROJECT, CARRIERS_YAML);
        generateProject(LONG_KEYS_PROJECT, LONG_KEYS_YAML);
        publishProject(CARRIERS_PROJECT);
        publishProject(LONG_KEYS_PROJECT);
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + LONG_KEYS_PROJECT + "/') }", empty()));
        userService.assignUserRoles(securityUtil.createUserInDefaultTenant(DISPATCHER, PASSWORD),
                roleService.findByName(LONG_KEYS_PROJECT + ".Parcel.ParcelFullAccess"),
                roleService.findByName(LONG_KEYS_PROJECT + ".Depot.DepotReadOnly"));
        String api = "/services/java/" + LONG_KEYS_PROJECT + "/gen/" + LONG_KEYS_PROJECT + "/api/";
        String events = "/services/java/" + LONG_KEYS_PROJECT + "/gen/events/" + LONG_KEYS_PROJECT + "/";
        String parcels = api + "parcel/ParcelController";
        long depot = createKey(api + "depot/DepotController", "{\"Name\":\"North\"}");
        long carrier =
                createKey("/services/java/" + CARRIERS_PROJECT + "/gen/carriers/api/carrier/CarrierController", "{\"Name\":\"Post\"}");
        int zone = create(api + "zone/ZoneController", "{\"Name\":\"A\"}");
        assertThat(List.of(depot, carrier)).allMatch(key -> key >= KEY_FLOOR);

        // the button: a key as the dialog's dropdown sends it, as text, and as a number
        int byButton = create(parcels, "{\"Title\":\"By button\"}");
        run(events + "SendParcelTransition/run", "{\"id\":" + byButton + ",\"values\":{\"Depot\":\"" + depot + "\",\"Carrier\":" + carrier
                + ",\"Zone\":\"" + zone + "\"}}").statusCode(200);
        sent(parcels, byButton, depot, carrier, zone);

        // an integer key still takes none beyond its range, and a key of no record is still refused
        int refused = create(parcels, "{\"Title\":\"Refused\"}");
        run(events + "SendParcelTransition/run",
                "{\"id\":" + refused + ",\"values\":{\"Depot\":" + depot + ",\"Zone\":" + KEY_FLOOR + "}}").statusCode(400)
                                                                                                           .body("field", equalTo("Zone"));
        run(events + "SendParcelTransition/run", "{\"id\":" + refused + ",\"values\":{\"Depot\":" + (depot + 99) + "}}").statusCode(400)
                                                                                                                        .body("field",
                                                                                                                                equalTo("Depot"));

        // the tool: its schema names the type of each key, and the confirmed proposal writes it
        McpSyncClient assistant = assistant(LONG_KEYS_PROJECT, DISPATCHER, PASSWORD);
        Map<String, Map<String, Object>> inputs = properties(toolsOf(assistant).get("send_parcel")
                                                                               .inputSchema());
        assertThat(inputs.get("Depot")).containsEntry("format", "int64");
        assertThat(inputs.get("Carrier")).containsEntry("format", "int64");
        assertThat(inputs.get("Zone")).containsEntry("format", "int32");
        int byProposal = create(parcels, "{\"Title\":\"By proposal\"}");
        long proposal = proposalOf(assistant, "send_parcel", Map.of("id", byProposal, "Depot", depot, "Carrier", carrier, "Zone", zone));
        asPerson(DISPATCHER, () -> review(proposal).body(field("Depot", "proposed"), equalTo(depot))
                                                   .body(field("Depot", "proposedText"), equalTo("North")));
        asPersonOnce(DISPATCHER, () -> given().when()
                                              .post(PROPOSALS + "/" + proposal + "/confirm")
                                              .then()
                                              .statusCode(200));
        sent(parcels, byProposal, depot, carrier, zone);

        // a create-from asks for its target's relations by the same grammar
        assertThat(
                created(events + "RequestPickupGenerate/run", "{\"id\":" + byButton + ",\"values\":{\"Depot\":\"" + depot + "\"}}").getLong(
                        "Depot")).isEqualTo(depot);
        assertThat(created(events + "BookCarrierGenerate/run",
                "{\"id\":" + byButton + ",\"values\":{\"Carrier\":\"" + carrier + "\"}}").getLong("Carrier")).isEqualTo(carrier);

        // and an export filtered by a relation compares the whole key, not the int it is cut to
        create(parcels, "{\"Title\":\"Elsewhere\"}");
        AtomicReference<String> file = new AtomicReference<>();
        asPersonOnce(ADMIN, () -> file.set(given().when()
                                                  .get(events + "ParcelsOfDepotExport/download?depot=" + depot)
                                                  .then()
                                                  .statusCode(200)
                                                  .extract()
                                                  .asString()));
        assertThat(file.get()
                       .lines()).containsExactly("By button", "By proposal");
    }

    private void sent(String parcels, int parcel, long depot, long carrier, int zone) {
        asPerson(ADMIN, () -> given().when()
                                     .get(parcels + "/" + parcel)
                                     .then()
                                     .statusCode(200)
                                     .body("Status", equalTo(2))
                                     .body("Depot", equalTo(depot))
                                     .body("Carrier", equalTo(carrier))
                                     .body("Zone", equalTo(zone)));
    }

    /** One run of an action by the administrator, made exactly once. */
    private ValidatableResponse run(String endpoint, String body) {
        AtomicReference<ValidatableResponse> response = new AtomicReference<>();
        asPersonOnce(ADMIN, () -> response.set(given().contentType("application/json")
                                                      .body(body)
                                                      .when()
                                                      .post(endpoint)
                                                      .then()));
        return response.get();
    }

    /** The record a create-from answers. */
    private JsonPath created(String endpoint, String body) {
        return JsonPath.from(run(endpoint, body).statusCode(200)
                                                .extract()
                                                .asString());
    }

    private static long proposalOf(McpSyncClient assistant, String tool, Map<String, Object> arguments) {
        return idOf(assistant.tool(tool)
                             .arguments(arguments)
                             .call());
    }

    /** What the signed-in person is shown of a proposal, read without a failure of the application. */
    private static ValidatableResponse review(long proposal) {
        return given().when()
                      .get(PROPOSALS + "/" + proposal)
                      .then()
                      .statusCode(200)
                      .body("reviewError", nullValue());
    }

    private static String field(String name, String property) {
        return "fields.find { it.name == '" + name + "' }." + property;
    }

    /**
     * A request of a signed-in person that only reads, retried until the application answers as
     * expected.
     */
    private void asPerson(String user, CallableNoResultAndNoException request) {
        restAssuredExecutor.execute(request, user, ADMIN.equals(user) ? ADMIN : PASSWORD, TIMEOUT_SECONDS);
    }

    /** A request of a signed-in person that decides something, made exactly once. */
    private void asPersonOnce(String user, CallableNoResultAndNoException request) {
        restAssuredExecutor.execute(request, user, ADMIN.equals(user) ? ADMIN : PASSWORD);
    }

    private int ticketCount() {
        AtomicInteger count = new AtomicInteger();
        asPerson(ADMIN, () -> count.set(given().when()
                                               .get(TICKETS)
                                               .then()
                                               .statusCode(200)
                                               .extract()
                                               .jsonPath()
                                               .getList("$")
                                               .size()));
        return count.get();
    }

    /** Moves the moment a proposal stops waiting into the past, as the passing of its hours would. */
    private void expire(long proposalId) throws SQLException {
        try (Connection connection = dataSourcesManager.getSystemDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "UPDATE DIRIGIBLE_MCP_PROPOSALS SET MCPPROPOSAL_EXPIRES_AT = ? WHERE MCPPROPOSAL_ID = ?")) {
            // a day back: JDBC writes the timestamp in the JVM's zone and the entity reads the
            // column as UTC, so a minute back is still ahead on a machine east of UTC
            statement.setTimestamp(1, Timestamp.from(Instant.now()
                                                            .minus(1, ChronoUnit.DAYS)));
            statement.setLong(2, proposalId);
            assertEquals(1, statement.executeUpdate(), "the proposal's row");
        }
    }

    /** Leaves a proposal as an instance does that stopped while the application made the change. */
    private void startConfirmation(long proposalId) throws SQLException {
        try (Connection connection = dataSourcesManager.getSystemDataSource()
                                                       .getConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "UPDATE DIRIGIBLE_MCP_PROPOSALS SET MCPPROPOSAL_CONFIRMATION_STARTED_AT = ? WHERE MCPPROPOSAL_ID = ?")) {
            statement.setTimestamp(1, Timestamp.from(Instant.now()));
            statement.setLong(2, proposalId);
            assertEquals(1, statement.executeUpdate(), "the proposal's row");
        }
    }

    /** Confirms a proposal with two requests sent together, and answers their statuses. */
    private List<Integer> confirmTwiceAtOnce(long proposalId) {
        HttpRequest confirmation =
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + PROPOSALS + "/" + proposalId + "/confirm"))
                           .header("Authorization", basic(CLERK, PASSWORD))
                           .POST(HttpRequest.BodyPublishers.noBody())
                           .build();
        HttpClient person = HttpClient.newHttpClient();
        List<CompletableFuture<Integer>> answers = Stream
                                                         .generate(
                                                                 () -> person.sendAsync(confirmation, HttpResponse.BodyHandlers.ofString())
                                                                             .thenApply(HttpResponse::statusCode))
                                                         .limit(2)
                                                         .toList();
        return answers.stream()
                      .map(CompletableFuture::join)
                      .toList();
    }

    private static String basic(String user, String password) {
        return "Basic " + Base64.getEncoder()
                                .encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
    }

    private void takeRolesAway(User user) throws SQLException {
        try (Connection connection = dataSourcesManager.getSystemDataSource()
                                                       .getConnection();
                PreparedStatement statement =
                        connection.prepareStatement("DELETE FROM DIRIGIBLE_USER_ROLE_ASSIGNMENTS WHERE USER_ID = ?")) {
            statement.setString(1, user.getId());
            assertEquals(1, statement.executeUpdate(), "the role assignment of the user");
        }
    }

    private static long idOf(CallToolResult proposed) {
        assertThat(proposed.isError()).as(textOf(proposed))
                                      .isNotEqualTo(Boolean.TRUE);
        return ((Number) structured(proposed).get("proposalId")).longValue();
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
     * A tool the server did not list for this user, called as a client that kept an earlier list would.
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
        return assistant(PROJECT, user, password);
    }

    private McpSyncClient assistant(String project, String user, String password) {
        String basic = basic(user, password);
        HttpClientMcpTransport transport = HttpClientMcpTransport.builder("http://localhost:" + port + "/services/mcp/" + project)
                                                                 .requestCustomizer(McpHttpRequestCustomizer.fromSync((request, headers,
                                                                         context) -> headers.set("Authorization", basic)))
                                                                 .build();
        return McpClient.sync(transport)
                        .build();
    }

    private String generated(String relativePath) {
        IResource resource = repository.getResource(projectPath(PROJECT) + "/" + relativePath);
        assertThat(resource.exists()).as(relativePath)
                                     .isTrue();
        return new String(resource.getContent(), StandardCharsets.UTF_8);
    }

    private int create(String body) {
        return create(TICKETS, body);
    }

    private int create(String controller, String body) {
        return Math.toIntExact(createKey(controller, body));
    }

    private long createKey(String controller, String body) {
        AtomicReference<Number> id = new AtomicReference<>();
        asPersonOnce(ADMIN, () -> id.set(given().contentType("application/json")
                                                .body(body)
                                                .when()
                                                .post(controller)
                                                .then()
                                                .statusCode(200)
                                                .extract()
                                                .path("Id")));
        return id.get()
                 .longValue();
    }

    private void generateProject() {
        generateProject(PROJECT, INTENT_YAML);
    }

    private void generateProject(String project, String intent) {
        writeProjectFile(project, "app.intent", intent);
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + project + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .body("warnings", not(hasItem(containsString("no generation stage claims it"))))
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        assertThat(plan.get()).isNotEmpty();
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
    }

    private void publishProject() {
        publishProject(PROJECT);
    }

    private void publishProject(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    private void writeProjectFile(String relativePath, String content) {
        writeProjectFile(PROJECT, relativePath, content);
    }

    private void writeProjectFile(String project, String relativePath, String content) {
        String path = projectPath(project) + "/" + relativePath;
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(content.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, content.getBytes(StandardCharsets.UTF_8));
        }
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(PROJECT, REVIEW_PROJECT, PEOPLE_PROJECT, LONG_KEYS_PROJECT, CARRIERS_PROJECT)) {
            if (!repository.hasCollection(projectPath(project))) {
                continue;
            }
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            repository.removeCollection(projectPath(project));
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
