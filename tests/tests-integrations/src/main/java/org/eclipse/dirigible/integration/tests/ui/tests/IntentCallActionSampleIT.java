/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.integration.tests.ui.tests;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.UserInterfaceIntegrationTest;
import org.eclipse.dirigible.tests.framework.browser.HtmlElementType;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.Keys;
import org.springframework.beans.factory.annotation.Autowired;

import com.codeborne.selenide.Condition;
import com.codeborne.selenide.ElementsCollection;
import com.codeborne.selenide.Selenide;
import com.codeborne.selenide.SelenideElement;

/**
 * An intent action that calls the application's OWN endpoint (issue #8090): a hand-written
 * {@code TicketApi} owns the escalation rule, and the generated UI offers the button, collects the
 * prompt, sends the typed request and reports the endpoint's answer - with no page and no generated
 * controller written for it.
 *
 * <p>
 * The roles are checked over HTTP, as the users who hold them: the views aggregation is what drops
 * the button for a caller without the token, so a SupportLead receives it and an Agent does not.
 * The rest runs in the browser, as the administrator, who is offered every button - including the
 * dialog that says what it acts on (issue #8296): a description naming the record, a help line, a
 * multiselect with its default ticked and captions that toggle their boxes, and a named run button
 * - and a multiselect that opens with the clicked row's child rows ticked (issue #8323).
 */
class IntentCallActionSampleIT extends UserInterfaceIntegrationTest {

    private static final String PROJECT = "helpdesk";
    private static final String WORKSPACE = "workspace";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String TICKET_API = "/services/java/" + PROJECT + "/custom/api/TicketApi";
    private static final String ACTIONS = "/services/platform/extensions/views?extensionPoints=" + PROJECT + "-custom-action";
    private static final String PASSWORD = "secret";

    private static final String INTENT_YAML =
            """
                    name: helpdesk
                    entities:
                      - name: TicketStatus
                        function: Setting
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string }
                      - name: EscalationStatus
                        function: Setting
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string }
                      - name: WatcherStatus
                        function: Setting
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string }
                      - name: Ticket
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: subject, type: string, required: true }
                        relations:
                          - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }
                          - { name: watchers, kind: oneToMany, to: Watcher }
                        related:
                          - { entity: Escalation, show: [id, reason, Status] }
                      - name: Escalation
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: reason, type: string }
                        relations:
                          - { name: Ticket, kind: manyToOne, to: Ticket }
                          - { name: Status, kind: manyToOne, to: EscalationStatus, function: EntityStatus, init: 1 }
                      - name: Team
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string }
                          - { name: capacity, type: integer }
                        relations:
                          - { name: members, kind: oneToMany, to: TeamMember }
                      - name: Skill
                        function: Setting
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string }
                      - name: TeamMember
                        list: [name, skills.skill]
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string }
                        relations:
                          - { name: team,   kind: manyToOne, to: Team, composition: true }
                          - { name: skills, kind: oneToMany, to: MemberSkill }
                      - name: MemberSkill
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                        relations:
                          - { name: member, kind: manyToOne, to: TeamMember, composition: true }
                          - { name: skill,  kind: manyToOne, to: Skill }
                      - name: Watcher
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                          - { name: email, type: string }
                        relations:
                          - { name: Ticket, kind: manyToOne, to: Ticket, composition: true }
                          - { name: Status, kind: manyToOne, to: WatcherStatus, function: EntityStatus, init: 1 }
                    actions:
                      - name: EscalateTicket
                        forEntity: Ticket
                        label: Escalate
                        icon: arrow-up
                        fromStatus: [OPEN, ON_HOLD]
                        can: Ticket:escalate
                        prompt:
                          - { name: level, type: integer, label: Level, required: true }
                          - { name: note,  type: text,    label: Note }
                        call:
                          method: POST
                          path: /services/java/helpdesk/custom/api/TicketApi/tickets/{id}/escalations
                          body: { kind: MANUAL, level: "{level}", note: "{note}" }
                        success: Escalation requested
                      - name: PurgeTicket
                        forEntity: Ticket
                        label: Purge
                        fromStatus: [CLOSED]
                        can: Ticket:purge
                        destructive: true
                        confirm: "Purge every message of {subject}?"
                        call:
                          method: POST
                          path: /services/java/helpdesk/custom/api/TicketApi/tickets/{id}/purge
                      - name: AssignTicket
                        forEntity: Ticket
                        label: Assign
                        can: Ticket:assign
                        submit: Assign
                        prompt:
                          - { name: team, type: lookup, entity: Team, label: Team, required: true }
                          - { name: email, type: email, label: Assignee, required: true }
                          - { name: priority, type: select, label: Priority, options: [Low, High], default: Low }
                        call:
                          path: /services/java/helpdesk/custom/api/TicketApi/tickets/{id}/assignments
                          body: { teamId: "{team}", email: "{email}", priority: "{priority}" }
                        success: Ticket assigned
                      - name: RetryEscalation
                        forEntity: Escalation
                        label: Retry
                        fromStatus: [FAILED]
                        can: Escalation:retry
                        confirm: Run this escalation again?
                        primary: true
                        call:
                          method: POST
                          path: /services/java/helpdesk/custom/api/TicketApi/escalations/{id}/retry
                      - name: MuteWatcher
                        forEntity: Watcher
                        label: Mute
                        fromStatus: [ACTIVE]
                        can: Watcher:mute
                        call:
                          method: POST
                          path: /services/java/helpdesk/custom/api/TicketApi/watchers/{id}/mute
                      - name: InviteMember
                        forEntity: Team
                        label: Invite member
                        can: Team:invite
                        description: "Invite a person to {name}. They get an email with a link to the team's workspace."
                        submit: Invite
                        prompt:
                          - { name: email, type: email, label: Email, required: true, help: "name@company.com" }
                          - name: roles
                            type: multiselect
                            label: Roles
                            required: true
                            default: [Member]
                            options:
                              - { value: Member, help: Uses the team's workspace }
                              - { value: Lead,   help: Manages the team's members }
                        call:
                          path: /services/java/helpdesk/custom/api/TicketApi/teams/{id}/invitations
                          body: { email: "{email}", roles: "{roles}" }
                        success: Invitation sent
                      - name: ChangeSkills
                        forEntity: TeamMember
                        label: Change skills
                        can: TeamMember:changeSkills
                        description: "Change the skills of {name} - now {skills.skill}."
                        submit: Change
                        prompt:
                          - name: skills
                            type: multiselect
                            label: Skills
                            required: true
                            default: "{skills.skill}"
                            options: [Java, SQL, Go]
                        call:
                          path: /services/java/helpdesk/custom/api/TicketApi/members/{id}/skills
                          body: { skills: "{skills}" }
                        success: Skills changed
                      - name: SetCapacity
                        forEntity: Team
                        label: Set capacity
                        can: Team:setCapacity
                        prompt:
                          - { name: capacity, type: integer, label: Capacity, default: "{capacity}" }
                        call:
                          path: /services/java/helpdesk/custom/api/TicketApi/teams/{id}/capacity
                          body: { capacity: "{capacity}" }
                        success: Capacity set
                    permissions:
                      - role: SupportLead
                        can: [Ticket:read, Ticket:escalate, Ticket:purge, Ticket:assign, Escalation:read, Escalation:retry, Watcher:read, Watcher:mute, Team:read, Team:invite,
                              Team:setCapacity, TeamMember:read, TeamMember:changeSkills]
                      - role: Agent
                        can: [Ticket:read, Escalation:read, Watcher:read, Team:read, TeamMember:read]
                    seeds:
                      - name: ticket-statuses
                        entity: TicketStatus
                        rows:
                          - { id: 1, name: OPEN }
                          - { id: 2, name: ON_HOLD }
                          - { id: 3, name: CLOSED }
                      - name: escalation-statuses
                        entity: EscalationStatus
                        rows:
                          - { id: 1, name: PENDING }
                          - { id: 2, name: DONE }
                          - { id: 3, name: FAILED }
                      - name: tickets
                        entity: Ticket
                        rows:
                          - { id: 1, subject: Printer jammed, Status: 1 }
                          - { id: 2, subject: Password reset, Status: 3 }
                      - name: escalations
                        entity: Escalation
                        rows:
                          - { id: 1, reason: Pager down, Ticket: 1, Status: 3 }
                      - name: teams
                        entity: Team
                        rows:
                          - { id: 1, name: Platform, capacity: 5 }
                      - name: skills
                        entity: Skill
                        rows:
                          - { id: 1, name: Java }
                          - { id: 2, name: SQL }
                          - { id: 3, name: Go }
                      - name: team-members
                        entity: TeamMember
                        rows:
                          - { id: 1, name: Ann, team: 1 }
                      - name: member-skills
                        entity: MemberSkill
                        rows:
                          - { id: 1, member: 1, skill: 1 }
                          - { id: 2, member: 1, skill: 2 }
                      - name: watcher-statuses
                        entity: WatcherStatus
                        rows:
                          - { id: 1, name: ACTIVE }
                          - { id: 2, name: MUTED }
                      - name: watchers
                        entity: Watcher
                        rows:
                          - { id: 1, email: ann@example.com, Ticket: 1, Status: 1 }
                          - { id: 2, email: bob@example.com, Ticket: 1, Status: 2 }
                    """;

    /**
     * The application's own endpoint: it owns the rule (a CLOSED ticket cannot be escalated, answered
     * with a 409 written for people), answers 202, and records what it received for the test to read.
     */
    private static final String TICKET_API_JAVA = """
            package custom.api;

            import java.util.List;
            import java.util.Map;
            import java.util.concurrent.CopyOnWriteArrayList;

            import org.eclipse.dirigible.sdk.component.Component;
            import org.eclipse.dirigible.sdk.http.Body;
            import org.eclipse.dirigible.sdk.http.Controller;
            import org.eclipse.dirigible.sdk.http.Get;
            import org.eclipse.dirigible.sdk.http.PathParam;
            import org.eclipse.dirigible.sdk.http.Post;
            import org.eclipse.dirigible.sdk.http.Request;
            import org.eclipse.dirigible.sdk.http.Response;
            import org.springframework.http.HttpStatus;
            import org.springframework.web.server.ResponseStatusException;

            import gen.helpdesk.data.ticket.TicketEntity;
            import gen.helpdesk.data.ticket.TicketRepository;

            @Controller
            @Component
            public class TicketApi {

                private static final int CLOSED = 3;

                private final TicketRepository tickets;

                private final List<Map<String, Object>> received = new CopyOnWriteArrayList<>();

                public TicketApi(TicketRepository tickets) {
                    this.tickets = tickets;
                }

                @Post("/tickets/{id}/escalations")
                public void escalate(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    TicketEntity ticket = tickets.findById(id);
                    if (ticket.Status != null && ticket.Status == CLOSED) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, "Ticket [" + id + "] is CLOSED");
                    }
                    received.add(Map.of("call", "escalate " + id, "body", body));
                    Response.getNative().setStatus(202);
                }

                @Post("/tickets/{id}/purge")
                public void purge(@PathParam("id") Integer id) {
                    received.add(Map.of("call", "purge " + id));
                    Response.getNative().setStatus(202);
                }

                @Post("/tickets/{id}/assignments")
                public void assign(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    received.add(Map.of("call", "assign " + id, "body", body));
                    Response.getNative().setStatus(202);
                }

                @Post("/escalations/{id}/retry")
                public void retry(@PathParam("id") Integer id) {
                    received.add(Map.of("call", "retry " + id, "contentLength", Request.getNative().getContentLengthLong()));
                    Response.getNative().setStatus(202);
                }

                @Post("/watchers/{id}/mute")
                public void mute(@PathParam("id") Integer id) {
                    received.add(Map.of("call", "mute " + id));
                    Response.getNative().setStatus(202);
                }

                @Post("/teams/{id}/invitations")
                public void invite(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    received.add(Map.of("call", "invite " + id, "body", body));
                    Response.getNative().setStatus(202);
                }

                @Post("/teams/{id}/capacity")
                public void setCapacity(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    received.add(Map.of("call", "capacity " + id, "body", body));
                    Response.getNative().setStatus(202);
                }

                @Post("/members/{id}/skills")
                public void changeSkills(@PathParam("id") Integer id, @Body Map<String, Object> body) {
                    received.add(Map.of("call", "skills " + id, "body", body));
                    Response.getNative().setStatus(202);
                }

                @Get("/received")
                public List<Map<String, Object>> received() {
                    return received;
                }
            }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SecurityUtil securityUtil;

    @Test
    void a_call_action_sends_the_typed_request_to_the_applications_own_endpoint_and_reports_its_answer() {
        deploy();

        // Who is offered the buttons is decided by the server: the SupportLead receives both, an Agent -
        // whose role lists neither token - receives neither.
        securityUtil.createUserInDefaultTenant("lead", PASSWORD, "SupportLead");
        securityUtil.createUserInDefaultTenant("agent", PASSWORD, "Agent");
        assertEquals(List.of("helpdesk-Escalation-RetryEscalation", "helpdesk-Team-InviteMember", "helpdesk-Team-SetCapacity",
                "helpdesk-TeamMember-ChangeSkills", "helpdesk-Ticket-AssignTicket", "helpdesk-Ticket-EscalateTicket",
                "helpdesk-Ticket-PurgeTicket", "helpdesk-Watcher-MuteWatcher"), actionIds("lead"));
        assertEquals(List.of(), actionIds("agent"));

        // The administrator escalates the OPEN ticket through the dialog.
        ide.openHomePage();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket");
        browser.clickOnElementContainingText("td", "Printer jammed");
        Selenide.$("[x-h-sheet] button[aria-label='More actions']")
                .shouldBe(Condition.visible)
                .click();
        browser.clickOnElementContainingText(HtmlElementType.LI, "Escalate");
        browser.assertElementExistsByTypeAndText(HtmlElementType.HEADER2, "Escalate");
        Selenide.switchTo()
                .defaultContent();
        // The values are entered through the store the dialog's controls bind (see
        // GeneratesPromptHarmoniaIT for why a synthesized pointer cannot drive the Harmonia popups);
        // promptRun() is what the dialog's Run button invokes - the required check, then the call.
        assertEquals("level:NUMBER,note:TEXT",
                Selenide.executeJavaScript("return Alpine.store('customActions').promptCols.map(c => c.name + ':' + c.widget).join(',');"));
        Selenide.executeJavaScript("var s = Alpine.store('customActions'); s.promptValues.level = 2;"
                + " s.promptValues.note = 'VIP customer'; s.promptRun();");
        awaitAnnouncement("Escalation requested");
        List<Map<String, Object>> escalations = received();
        assertEquals(1, escalations.size(), "one escalation reached the controller: " + escalations);
        assertEquals("escalate 1", escalations.get(0)
                                              .get("call"));
        assertEquals(Map.of("kind", "MANUAL", "level", 2, "note", "VIP customer"), escalations.get(0)
                                                                                              .get("body"),
                "the controller receives the templated body, the level as a number");

        // The same action is offered in the two other menus a user opens on a record (#8116): the row's
        // own menu in the list, and the record page's - for the OPEN ticket, not for the CLOSED one.
        // The escalation above left the ticket's sheet open over the list: close it, and load the list
        // afresh.
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket");
        Selenide.refresh();
        List<String> open = rowMenu("Printer jammed");
        assertTrue(open.contains("Escalate"), "the OPEN ticket's row menu offers Escalate: " + open);
        List<String> closed = rowMenu("Password reset");
        assertFalse(closed.contains("Escalate"), "the CLOSED ticket's row menu does not: " + closed);
        List<String> openPage = pageMenu(1);
        assertTrue(openPage.contains("Escalate"), "the OPEN ticket's page offers Escalate in its More actions: " + openPage);
        List<String> closedPage = pageMenu(2);
        assertFalse(closedPage.contains("Escalate"), "the CLOSED ticket's page does not: " + closedPage);

        // The ticket's Escalations register offers the FAILED escalation's Retry beside Open (#8118).
        List<String> register = registerRowMenu(1, "Pager down");
        assertTrue(register.contains("Retry"), "the register row of a FAILED escalation offers Retry: " + register);

        // A composition child's detail panel offers its rows' actions (#8289). On the ticket's preview the
        // ACTIVE watcher's menu offers Mute and Preview - not Edit or Delete, which stay withheld there -
        // and
        // the MUTED watcher, with no action allowed, has no menu at all. On the ticket's edit the actions
        // come
        // first, before the panel's own Preview, Edit and Delete.
        assertEquals(List.of("Mute", "Preview"), panelRowMenu("/Ticket/1/preview", "ann@example.com"),
                "the ACTIVE watcher's row on the ticket's preview");
        assertEquals(List.of(), panelRowMenu("/Ticket/1/preview", "bob@example.com"), "the MUTED watcher's row on the ticket's preview");
        assertEquals(List.of("Mute", "Preview", "Edit", "Delete"), panelRowMenu("/Ticket/1/edit", "ann@example.com"),
                "the ACTIVE watcher's row on the ticket's edit");
        // Running it from the panel asks for the confirmation a call action without a prompt always gets,
        // then
        // posts the call, as from any other menu.
        openPanelRowMenu("/Ticket/1/preview", "ann@example.com");
        Selenide.$$("li[x-h-menu-item]")
                .filterBy(Condition.visible)
                .findBy(Condition.exactText("Mute"))
                .click();
        assertEquals("Mute", Selenide.executeJavaScript("var a = Alpine.store('customActions').confirmAction; return a ? a.label : null;"),
                "the panel row's Mute asks for its confirmation");
        Selenide.executeJavaScript("Alpine.store('customActions').confirmRun();");
        awaitAnnouncement("Mute completed");
        List<Map<String, Object>> muted = received();
        assertEquals("mute 1", muted.get(muted.size() - 1)
                                    .get("call"));

        // Retry is declared primary (#8119): on the FAILED escalation it is the filled button - in the
        // list's sheet and on its page - and Edit steps down.
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Escalation");
        Selenide.refresh();
        browser.clickOnElementContainingText("td", "Pager down");
        Selenide.$$("[x-h-sheet] button[data-variant='primary']")
                .findBy(Condition.exactText("Retry"))
                .shouldBe(Condition.visible);
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Escalation/1/preview");
        Selenide.refresh();
        Selenide.$$("button[data-variant='primary']")
                .filterBy(Condition.visible)
                .findBy(Condition.exactText("Retry"))
                .shouldBe(Condition.visible);
        Selenide.$$("button[data-variant='outline']")
                .filterBy(Condition.visible)
                .findBy(Condition.exactText("Edit"))
                .shouldBe(Condition.visible);

        // A CLOSED ticket is offered no Escalate button; forced anyway, the endpoint's own refusal is
        // what the run resolves to (aRefusedEscalationKeepsTheDialogAndItsInputs shows it in the dialog).
        assertEquals(Boolean.FALSE,
                Selenide.executeJavaScript("return Alpine.store('customActions').getActions('Ticket', 'entity', { Id: 2, Status: 3 })"
                        + ".some(a => a.label === 'Escalate');"));
        assertEquals("Ticket [2] is CLOSED", Selenide.executeAsyncJavaScript("var done = arguments[arguments.length - 1];"
                + " var s = Alpine.store('customActions');"
                + " s.runCall(s.actions.find(a => a.label === 'Escalate'), 2, { level: 1 }).then(o => done(o.ok ? 'ok' : o.message));"));

        // Retry on a FAILED escalation: a confirm, then a POST with no body. The action's texts are in the
        // model's catalog (#9495), so the confirm opens only once they are read in the user's language.
        Selenide.executeJavaScript("var s = Alpine.store('customActions'); s.trigger(s.actions.find(a => a.label === 'Retry'), 1);");
        await().pollInSameThread() // the browser driver is bound to the test thread
               .atMost(Duration.ofSeconds(30))
               .until(() -> Selenide.executeJavaScript("var a = Alpine.store('customActions').confirmAction; return a ? a.confirm : null;"),
                       "Run this escalation again?"::equals);
        Selenide.executeJavaScript("Alpine.store('customActions').confirmRun();");
        awaitAnnouncement("Retry completed");
        List<Map<String, Object>> received = received();
        assertEquals("retry 1", received.get(received.size() - 1)
                                        .get("call"));
        assertTrue(((Number) received.get(received.size() - 1)
                                     .get("contentLength")).longValue() <= 0,
                "a call without a body sends none: " + received);

        // The dialog says what it acts on (#8296): the description names the team, the email's help line
        // shows, Member is ticked by default, the caption Lead ticks its box, and the run button reads
        // Invite. The controller receives the roles as a list, in the options' order.
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Team");
        Selenide.refresh();
        browser.clickOnElementContainingText("td", "Platform");
        Selenide.$("[x-h-sheet] button[aria-label='More actions']")
                .shouldBe(Condition.visible)
                .click();
        browser.clickOnElementContainingText(HtmlElementType.LI, "Invite member");
        SelenideElement dialog = Selenide.$("[data-prompt-dialog]")
                                         .shouldBe(Condition.visible);
        dialog.$("[data-slot='dialog-description']")
              .shouldHave(Condition.exactText("Invite a person to Platform. They get an email with a link to the team's workspace."));
        dialog.$$("[data-slot='field-description']")
              .findBy(Condition.exactText("name@company.com"))
              .shouldBe(Condition.visible);
        dialog.$$("[data-slot='field-description']")
              .findBy(Condition.exactText("Manages the team's members"))
              .shouldBe(Condition.visible);
        dialog.$("#prompt-roles-0")
              .shouldBe(Condition.checked);
        dialog.$("#prompt-roles-1")
              .shouldNotBe(Condition.checked);
        dialog.$("label[for='prompt-roles-1']")
              .shouldHave(Condition.exactText("Lead"))
              .click();
        dialog.$("#prompt-roles-1")
              .shouldBe(Condition.checked);
        dialog.$("input[data-prompt-field='email']")
              .setValue("new@example.com");
        dialog.$$("button")
              .findBy(Condition.exactText("Invite"))
              .shouldBe(Condition.visible)
              .click();
        awaitAnnouncement("Invitation sent");
        List<Map<String, Object>> invitations = received();
        Map<String, Object> invitation = invitations.get(invitations.size() - 1);
        assertEquals("invite 1", invitation.get("call"));
        assertEquals(Map.of("email", "new@example.com", "roles", List.of("Member", "Lead")), invitation.get("body"),
                "the controller receives the ticked roles as a list, in the options' order");

        // A dialog may open with the record's child rows ticked (#8323): Change skills, opened from Ann's
        // row in the team's members panel, ticks her Java and SQL and leaves Go, and its description
        // lists them. Changed to Java and Go, the controller receives exactly those.
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        openPanelRowMenu("/Team/1/preview", "Ann");
        Selenide.$$("li[x-h-menu-item]")
                .filterBy(Condition.visible)
                .findBy(Condition.exactText("Change skills"))
                .click();
        SelenideElement skills = Selenide.$("[data-prompt-dialog]")
                                         .shouldBe(Condition.visible);
        skills.$("[data-slot='dialog-description']")
              .shouldHave(Condition.exactText("Change the skills of Ann - now Java, SQL."));
        skills.$("#prompt-skills-0")
              .shouldBe(Condition.checked);
        skills.$("#prompt-skills-1")
              .shouldBe(Condition.checked);
        skills.$("#prompt-skills-2")
              .shouldNotBe(Condition.checked);
        skills.$("label[for='prompt-skills-1']")
              .click();
        skills.$("label[for='prompt-skills-2']")
              .click();
        skills.$$("button")
              .findBy(Condition.exactText("Change"))
              .shouldBe(Condition.visible)
              .click();
        awaitAnnouncement("Skills changed");
        List<Map<String, Object>> changes = received();
        Map<String, Object> change = changes.get(changes.size() - 1);
        assertEquals("skills 1", change.get("call"));
        assertEquals(Map.of("skills", List.of("Java", "Go")), change.get("body"), "the ticked skills, in the options' order");
    }

    /**
     * A destructive action (#8364) leaves the actions group for the destructive one: a CLOSED ticket's
     * row menu, its sheet's and its page's list Purge beside Delete, both in red, at the bottom.
     */
    @Test
    void aDestructiveActionSitsBesideDelete() {
        deploy();
        ide.openHomePage();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket");
        Selenide.refresh();
        assertEquals(List.of("Assign", "Preview", "Edit", "Purge (negative)", "Delete (negative)"), rowMenuEntries("Password reset"),
                "a CLOSED ticket's row menu");
        assertEquals(List.of("Assign", "Escalate", "Preview", "Edit", "Delete (negative)"), rowMenuEntries("Printer jammed"),
                "an OPEN ticket's row menu has no destructive action");

        browser.clickOnElementContainingText("td", "Password reset");
        SelenideElement more = Selenide.$("[x-h-sheet] button[aria-label='More actions']")
                                       .shouldBe(Condition.visible);
        more.click();
        ElementsCollection sheetItems = Selenide.$$("ul[aria-labelledby='" + more.getAttribute("id") + "'] li[x-h-menu-item]")
                                                .filterBy(Condition.visible);
        sheetItems.findBy(Condition.exactText("Delete"))
                  .shouldBe(Condition.visible);
        List<String> sheet = entries(sheetItems);
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        assertEquals(List.of("Purge (negative)", "Delete (negative)"), sheet.subList(sheet.size() - 2, sheet.size()),
                "the sheet's menu ends with the destructive group: " + sheet);

        List<String> page = pageMenu(2);
        assertEquals(List.of("Purge", "Delete"), page.subList(page.size() - 2, page.size()),
                "the record page's menu ends with the destructive group: " + page);
    }

    /**
     * A destructive action's dialog runs from a red button (#8364), and any other's from the filled
     * primary.
     */
    @Test
    void aDestructiveActionRunsFromARedButton() {
        deploy();
        ide.openHomePage();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket");
        Selenide.refresh();
        clickRowMenuItem("Password reset", "Purge");
        // Harmonia sets the dialog's role itself, so the confirm dialog is found by what it says.
        SelenideElement confirm = Selenide.$$("[data-slot='dialog']")
                                          .findBy(Condition.text("Purge every message of Password reset?"))
                                          .shouldBe(Condition.visible);
        confirm.$$("button")
               .findBy(Condition.exactText("Run"))
               .shouldHave(Condition.attribute("data-variant", "negative"))
               .click();
        awaitAnnouncement("Purge completed");
        List<Map<String, Object>> received = received();
        assertEquals("purge 2", received.get(received.size() - 1)
                                        .get("call"));

        clickRowMenuItem("Printer jammed", "Escalate");
        Selenide.$("[data-prompt-dialog]")
                .shouldBe(Condition.visible)
                .$$("button")
                .findBy(Condition.exactText("Run"))
                .shouldHave(Condition.attribute("data-variant", "primary"));
    }

    /**
     * A refused prompt keeps its dialog (#8365): Escalate on a ticket closed between the menu and the
     * click - the dialog opened on the row as the menu had it, OPEN - stays open with Level and Note as
     * typed and the endpoint's reason inside it, and nothing is announced.
     */
    @Test
    void aRefusedEscalationKeepsTheDialogAndItsInputs() {
        deploy();
        ide.openHomePage();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket");
        Selenide.refresh();
        // The store reads the contributed actions once the page has loaded.
        String loaded = "return Alpine.store('customActions').actions.some(a => a.label === 'Escalate');";
        for (int i = 0; i < 40 && !Boolean.TRUE.equals(Selenide.executeJavaScript(loaded)); i++) {
            Selenide.sleep(250);
        }
        Selenide.executeJavaScript("var s = Alpine.store('customActions');"
                + " s.trigger(s.actions.find(a => a.label === 'Escalate'), 2, { Id: 2, subject: 'Password reset', Status: 1 });");
        SelenideElement dialog = Selenide.$("[data-prompt-dialog]")
                                         .shouldBe(Condition.visible);
        dialog.$("[data-prompt-field='level']")
              .setValue("3");
        dialog.$("input[data-prompt-field='note']")
              .setValue("VIP customer");
        int announced = ((Number) Selenide.executeJavaScript("return Alpine.store('notifications').items.length;")).intValue();
        dialog.$$("button")
              .findBy(Condition.exactText("Run"))
              .click();

        dialog.$("[data-prompt-refusal]")
              .shouldBe(Condition.visible)
              .shouldHave(Condition.exactText("Ticket [2] is CLOSED"));
        dialog.shouldBe(Condition.visible);
        dialog.$("[data-prompt-field='level']")
              .shouldHave(Condition.value("3"));
        dialog.$("input[data-prompt-field='note']")
              .shouldHave(Condition.value("VIP customer"));
        dialog.$$("button")
              .findBy(Condition.exactText("Run"))
              .shouldBe(Condition.enabled);
        assertEquals(announced, ((Number) Selenide.executeJavaScript("return Alpine.store('notifications').items.length;")).intValue(),
                "a failure shown in the dialog is not also announced");
    }

    /**
     * A call dialog's inputs fit their values (#8366): the Team dropdown lists the teams by name, an
     * address the forms refuse disables Assign and says so, and the endpoint receives the team's key as
     * a number, the address and the chosen priority.
     */
    @Test
    void assignPicksATeamAnEmailAndAPriority() {
        deploy();
        ide.openHomePage();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket");
        Selenide.refresh();
        browser.clickOnElementContainingText("td", "Printer jammed");
        Selenide.$("[x-h-sheet] button[aria-label='More actions']")
                .shouldBe(Condition.visible)
                .click();
        browser.clickOnElementContainingText(HtmlElementType.LI, "Assign");
        SelenideElement dialog = Selenide.$("[data-prompt-dialog]")
                                         .shouldBe(Condition.visible);
        String options = "return JSON.stringify(Alpine.store('customActions').promptOptionsFor('team').map(o => o.text));";
        for (int i = 0; i < 40 && !"[\"Platform\"]".equals(Selenide.executeJavaScript(options)); i++) {
            Selenide.sleep(250);
        }
        assertEquals("[\"Platform\"]", Selenide.executeJavaScript(options), "the Team dropdown lists the teams by name");
        assertEquals("Low", Selenide.executeJavaScript("return Alpine.store('customActions').promptValues.priority;"));

        SelenideElement email = dialog.$("input[type='email'][data-prompt-field='email']");
        email.setValue("jane@");
        email.pressTab();
        dialog.$$("[data-slot='field-error']")
              .findBy(Condition.exactText("Enter a valid email address."))
              .shouldBe(Condition.visible);
        SelenideElement assign = dialog.$$("button")
                                       .findBy(Condition.exactText("Assign"));
        assign.shouldBe(Condition.disabled);

        email.setValue(" jane@example.com ");
        // The team is picked through the store the dropdown binds (see GeneratesPromptHarmoniaIT).
        Selenide.executeJavaScript(
                "var s = Alpine.store('customActions'); s.promptValues.team = String(s.promptOptionsFor('team')[0].value);");
        assign.shouldBe(Condition.enabled)
              .click();
        awaitAnnouncement("Ticket assigned");
        List<Map<String, Object>> received = received();
        Map<String, Object> assignment = received.get(received.size() - 1);
        assertEquals("assign 1", assignment.get("call"));
        assertEquals(Map.of("teamId", 1, "email", "jane@example.com", "priority", "Low"), assignment.get("body"),
                "the team's key as a number, the address trimmed, the chosen priority");
    }

    /**
     * A record default that arrives after the user changed its input leaves the input as the user left
     * it (#8598): Set capacity's input, emptied while the team's capacity is still being read, stays
     * empty and is sent as null. Left alone, it shows the team's capacity once the read arrives.
     */
    @Test
    void aLateRecordDefaultSparesAnInputTheUserEmptied() {
        deploy();
        ide.openHomePage();
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Team");
        Selenide.refresh();
        String loaded = "return Alpine.store('customActions').actions.some(a => a.label === 'Set capacity');";
        for (int i = 0; i < 40 && !Boolean.TRUE.equals(Selenide.executeJavaScript(loaded)); i++) {
            Selenide.sleep(250);
        }
        // Every record read the store starts is held until released: the dialog opens before its
        // record default arrives, as it does for a person faster than the read.
        Selenide.executeJavaScript("var s = Alpine.store('customActions'); var read = s.recordValue; window.__held = [];"
                + " s.recordValue = function (action, record, name) { var self = this, release;"
                + "   var held = new Promise(function (resolve) {"
                + "     release = function () { resolve(read.call(self, action, record, name)); return held; }; });"
                + "   window.__held.push(release); return held; };");

        clickRowMenuItem("Platform", "Set capacity");
        SelenideElement dialog = Selenide.$("[data-prompt-dialog]")
                                         .shouldBe(Condition.visible);
        SelenideElement capacity = dialog.$("[data-prompt-field='capacity']")
                                         .shouldHave(Condition.exactValue(""));
        capacity.sendKeys("7");
        capacity.sendKeys(Keys.BACK_SPACE);
        capacity.shouldHave(Condition.exactValue(""));
        assertEquals(1L, releaseRecordReads(), "the capacity read was held");
        capacity.shouldHave(Condition.exactValue(""));
        assertEquals(Boolean.TRUE,
                Selenide.executeJavaScript("var s = Alpine.store('customActions'); return s.isEmptyInput(s.promptValues.capacity);"),
                "the input the user emptied stays empty");
        dialog.$$("button")
              .findBy(Condition.exactText("Run"))
              .click();
        awaitAnnouncement("Capacity set");
        List<Map<String, Object>> received = received();
        Map<String, Object> setting = received.get(received.size() - 1);
        assertEquals("capacity 1", setting.get("call"));
        assertNull(((Map<?, ?>) setting.get("body")).get("capacity"),
                "the emptied input is sent as null, not the team's capacity: " + setting);

        // Left alone, the input receives the record's value, however late it arrives.
        clickRowMenuItem("Platform", "Set capacity");
        capacity = Selenide.$("[data-prompt-dialog]")
                           .shouldBe(Condition.visible)
                           .$("[data-prompt-field='capacity']")
                           .shouldHave(Condition.exactValue(""));
        assertEquals(1L, releaseRecordReads(), "the capacity read was held");
        capacity.shouldHave(Condition.exactValue("5"));
    }

    /**
     * Releases the record reads held since the dialog opened, once the dialog has applied them, and
     * answers how many there were.
     */
    private static long releaseRecordReads() {
        Number released = Selenide.executeAsyncJavaScript("var done = arguments[arguments.length - 1];"
                + " var held = window.__held.splice(0); Promise.all(held.map(function (release) { return release(); }))"
                + "   .then(function () { setTimeout(function () { done(held.length); }, 0); });");
        return released.longValue();
    }

    private void deploy() {
        writeProjectFile("app.intent", INTENT_YAML);
        generateProject();
        writeProjectFile("custom/api/TicketApi.java", TICKET_API_JAVA);
        publishProject();
        synchronizationProcessor.forceProcessSynchronizers();
    }

    /** Opens a list row's own menu and clicks the item with the text. */
    private static void clickRowMenuItem(String subject, String item) {
        SelenideElement trigger = Selenide.$$("tbody tr")
                                          .findBy(Condition.text(subject))
                                          .shouldBe(Condition.visible)
                                          .$("button[aria-label='Row actions']");
        trigger.click();
        Selenide.$$("ul[aria-labelledby='" + trigger.getAttribute("id") + "'] li[x-h-menu-item]")
                .filterBy(Condition.visible)
                .findBy(Condition.exactText(item))
                .click();
    }

    /** A list row's own menu, each item's text followed by " (negative)" when it is in red. */
    private static List<String> rowMenuEntries(String subject) {
        SelenideElement trigger = Selenide.$$("tbody tr")
                                          .findBy(Condition.text(subject))
                                          .shouldBe(Condition.visible)
                                          .$("button[aria-label='Row actions']");
        trigger.click();
        ElementsCollection items = Selenide.$$("ul[aria-labelledby='" + trigger.getAttribute("id") + "'] li[x-h-menu-item]")
                                           .filterBy(Condition.visible);
        items.first()
             .shouldBe(Condition.visible);
        List<String> entries = entries(items);
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        return entries;
    }

    private static List<String> entries(ElementsCollection items) {
        List<String> entries = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            SelenideElement item = items.get(i);
            entries.add(item.getText() + ("negative".equals(item.getAttribute("data-variant")) ? " (negative)" : ""));
        }
        return entries;
    }

    /**
     * The items of a list row's own menu (its ⋯ cell), opened on the row whose text contains the
     * subject.
     */
    private static List<String> rowMenu(String subject) {
        SelenideElement row = Selenide.$$("tbody tr")
                                      .findBy(Condition.text(subject))
                                      .shouldBe(Condition.visible);
        SelenideElement trigger = row.$("button[aria-label='Row actions']");
        trigger.click();
        // The menu that trigger opened - the menu component renders it outside the row and names its
        // trigger, and a menu opened earlier may still be on screen.
        ElementsCollection items = Selenide.$$("ul[aria-labelledby='" + trigger.getAttribute("id") + "'] li[x-h-menu-item]")
                                           .filterBy(Condition.visible);
        items.first()
             .shouldBe(Condition.visible);
        List<String> texts = items.texts();
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        return texts;
    }

    /**
     * The items of a record page's More actions menu, in preview, once the page has loaded its record.
     */
    private List<String> pageMenu(int id) {
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket/" + id + "/preview");
        Selenide.refresh();
        // The page's own record, once loaded: the actions' status guards read it.
        String loaded = "var el = document.querySelector('[x-data=\"TicketFormPage\"]');"
                + " var page = el && window.Alpine ? Alpine.$data(el) : null;"
                + " return !!(page && page.loadedRecord && page.loadedRecord.Id == " + id + ");";
        for (int i = 0; i < 40 && !Boolean.TRUE.equals(Selenide.executeJavaScript(loaded)); i++) {
            Selenide.sleep(250);
        }
        assertEquals(Boolean.TRUE, Selenide.executeJavaScript(loaded), "ticket " + id + "'s page loaded its record");
        SelenideElement trigger = Selenide.$$("button[aria-label='More actions']")
                                          .filterBy(Condition.visible)
                                          .first()
                                          .shouldBe(Condition.visible);
        trigger.click();
        ElementsCollection items = Selenide.$$("ul[aria-labelledby='" + trigger.getAttribute("id") + "'] li[x-h-menu-item]")
                                           .filterBy(Condition.visible);
        items.first()
             .shouldBe(Condition.visible);
        List<String> texts = items.texts();
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        return texts;
    }

    /**
     * The items of a related register row's menu, on the given ticket's page, opened on the row with
     * the text.
     */
    private List<String> registerRowMenu(int ticket, String text) {
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#/Ticket/" + ticket + "/preview");
        Selenide.refresh();
        SelenideElement row = Selenide.$$("div[x-data^='relatedPanel'] tbody tr")
                                      .findBy(Condition.text(text))
                                      .shouldBe(Condition.visible);
        SelenideElement trigger = row.$("button[aria-label='Row actions']")
                                     .shouldBe(Condition.visible);
        trigger.click();
        ElementsCollection items = Selenide.$$("ul[aria-labelledby='" + trigger.getAttribute("id") + "'] li[x-h-menu-item]")
                                           .filterBy(Condition.visible);
        items.first()
             .shouldBe(Condition.visible);
        List<String> texts = items.texts();
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        return texts;
    }

    /**
     * The items of a detail panel row's menu, on the given ticket route, opened on the row with the
     * text - empty when the row offers no menu there.
     */
    private List<String> panelRowMenu(String route, String text) {
        SelenideElement trigger = openPanelRowMenu(route, text);
        if (trigger == null) {
            return List.of();
        }
        ElementsCollection items = Selenide.$$("ul[aria-labelledby='" + trigger.getAttribute("id") + "'] li[x-h-menu-item]")
                                           .filterBy(Condition.visible);
        items.first()
             .shouldBe(Condition.visible);
        List<String> texts = items.texts();
        Selenide.actions()
                .sendKeys(Keys.ESCAPE)
                .perform();
        return texts;
    }

    /**
     * Opens a detail panel row's menu and answers its trigger, or answers null when the row shows none.
     */
    private SelenideElement openPanelRowMenu(String route, String text) {
        browser.openPath("/services/web/" + PROJECT + "/gen/helpdesk/index.html#" + route);
        Selenide.refresh();
        SelenideElement row = Selenide.$$("div[x-data^='detailPanel'] tbody tr")
                                      .findBy(Condition.text(text))
                                      .shouldBe(Condition.visible);
        // The panel's rows render with the store's actions already loaded; give the guards a moment.
        Selenide.sleep(500);
        SelenideElement trigger = row.$("button[aria-label='Row actions']");
        if (!trigger.isDisplayed()) {
            return null;
        }
        trigger.click();
        return trigger;
    }

    /** The custom-action descriptors the given user is offered, by id. */
    private List<String> actionIds(String user) {
        AtomicReference<List<String>> ids = new AtomicReference<>();
        restAssuredExecutor.execute(() -> ids.set(given().when()
                                                         .get(ACTIONS)
                                                         .then()
                                                         .statusCode(200)
                                                         .extract()
                                                         .jsonPath()
                                                         .getList("id", String.class)
                                                         .stream()
                                                         .sorted()
                                                         .toList()),
                user, PASSWORD, 60);
        return ids.get();
    }

    private List<Map<String, Object>> received() {
        AtomicReference<List<Map<String, Object>>> received = new AtomicReference<>();
        restAssuredExecutor.execute(() -> received.set(given().when()
                                                              .get(TICKET_API + "/received")
                                                              .then()
                                                              .statusCode(200)
                                                              .extract()
                                                              .jsonPath()
                                                              .getList("$")),
                30);
        return received.get();
    }

    /** Waits for the shell to announce an outcome whose description contains the text. */
    private static void awaitAnnouncement(String text) {
        String descriptions = "";
        for (int i = 0; i < 40; i++) {
            descriptions = Selenide.executeJavaScript("return Alpine.store('notifications').items.map(n => n.description).join(' | ');");
            if (descriptions != null && descriptions.contains(text)) {
                return;
            }
            Selenide.sleep(250);
        }
        fail("expected an announcement containing [" + text + "], got [" + descriptions + "]");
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

    private void generateProject() {
        AtomicReference<List<Map<String, Object>>> plan = new AtomicReference<>();
        restAssuredExecutor.execute(() -> plan.set(given().when()
                                                          .post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project="
                                                                  + PROJECT + "&path=app.intent")
                                                          .then()
                                                          .statusCode(200)
                                                          .extract()
                                                          .jsonPath()
                                                          .getList("codeGenerations")));
        for (Map<String, Object> codeGeneration : plan.get()) {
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
