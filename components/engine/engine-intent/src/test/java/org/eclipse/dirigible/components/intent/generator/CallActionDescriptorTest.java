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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.intent.generator.action.ActionIntentGenerator;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IResource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.google.gson.Gson;

/**
 * The client descriptor of an action that calls the application's own endpoint (issue #8090): the
 * shell's customActions store builds the request, the dialog, the advisory guard and the toast from
 * it alone, and the views aggregation filters it by its roles.
 */
class CallActionDescriptorTest {

    private static final String YAML = """
            name: helpdesk
            entities:
              - name: TicketStatus
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Ticket
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: subject, type: string }
                relations:
                  - { name: Status, kind: manyToOne, to: TicketStatus, function: EntityStatus, init: 1 }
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
                  body: { kind: MANUAL, level: "{level}", note: "{note}", priority: 2 }
                success: Escalation requested
              - name: ReopenTicket
                forEntity: Ticket
                confirm: Reopen this ticket?
                call: { method: PUT, path: "/services/java/helpdesk/custom/api/TicketApi/tickets/{id}/reopen" }
              - name: OpenNotes
                forEntity: Ticket
                icon: file
                order: 10
                page: /services/web/helpdesk/notes.html
            permissions:
              - role: SupportLead
                can: [Ticket:read, Ticket:escalate]
              - role: Auditor
                can: [Ticket:read]
              - role: Manager
                can: [Ticket:escalate]
            seeds:
              - name: ticket-statuses
                entity: TicketStatus
                rows:
                  - { id: 1, name: OPEN }
                  - { id: 2, name: ON_HOLD }
                  - { id: 3, name: CLOSED }
            """;

    @Test
    void theDescriptorCarriesTheCallTheDialogTheGuardAndTheRoles() {
        String descriptor = compact(descriptor(YAML, "EscalateTicket"));

        assertTrue(descriptor.contains(
                "\"call\":{\"method\":\"POST\",\"path\":\"/services/java/helpdesk/custom/api/TicketApi/tickets/{id}/escalations\","
                        + "\"body\":{\"kind\":\"MANUAL\",\"level\":\"{level}\",\"note\":\"{note}\",\"priority\":2}}"),
                descriptor);
        assertTrue(descriptor.contains("\"prompt\":[{\"name\":\"level\",\"required\":true},{\"name\":\"note\",\"required\":false}]"),
                descriptor);
        assertTrue(descriptor.contains("\"promptColumns\":[{\"name\":\"level\",\"label\":\"Level\",\"widget\":\"NUMBER\"},"
                + "{\"name\":\"note\",\"label\":\"Note\",\"widget\":\"TEXT\"}]"), descriptor);
        assertTrue(descriptor.contains("\"guard\":{\"property\":\"Status\",\"allowed\":[1,2]}"), descriptor);
        assertTrue(descriptor.contains("\"roles\":[\"SupportLead\",\"Manager\"]"), descriptor);
        // Its dialog's texts are translated as a create-from's (#9495): the descriptor says where.
        assertTrue(descriptor.contains("\"texts\":{\"key\":\"proj:helpdesk-model.actionTexts.EscalateTicket\"}"), descriptor);
        assertTrue(descriptor.contains("\"success\":\"Escalationrequested\""), descriptor);
        assertFalse(descriptor.contains("\"path\":\"/services/web"), "a call action opens no page: " + descriptor);
        for (String key : List.of("description", "submit", "recordFields", "help", "default", "options")) {
            assertFalse(descriptor.contains("\"" + key + "\""), "an action without the #8296 keys emits none: " + descriptor);
        }
    }

    /** The "Invite member" example of #8296. */
    private static final String INVITE = """
            name: teams
            entities:
              - name: Team
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: Lead, kind: manyToOne, to: Person }
              - name: Person
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            actions:
              - name: InviteMember
                forEntity: Team
                label: Invite member
                description: "Invite a person to {name}, led by {Lead}. They get an email with a link to the team's workspace."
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
                      - { value: Lead, label: Team lead, help: Manages the team's members }
                  - { name: seats, type: integer, default: 2 }
                call:
                  path: /services/java/teams/custom/api/TeamApi/teams/{id}/invitations
                  body: { email: "{email}", roles: "{roles}" }
                success: Invitation sent
            """;

    @Test
    void theDescriptorCarriesTheDialogsDescriptionSubmitAndInputs() {
        Map<?, ?> descriptor = new Gson().fromJson(descriptor(INVITE, "InviteMember"), Map.class);

        assertEquals("Invite a person to {name}, led by {Lead}. They get an email with a link to the team's workspace.",
                descriptor.get("description"));
        assertEquals("Invite", descriptor.get("submit"));
        List<?> columns = (List<?>) descriptor.get("promptColumns");
        assertEquals(Map.of("name", "email", "label", "Email", "widget", "EMAIL", "help", "name@company.com"), columns.get(0));
        assertEquals(Map.of("name", "roles", "label", "Roles", "widget", "MULTISELECT", "options",
                List.of(Map.of("value", "Member", "label", "Member", "help", "Uses the team's workspace"),
                        Map.of("value", "Lead", "label", "Team lead", "help", "Manages the team's members")),
                "default", List.of("Member")), columns.get(1));
        assertEquals(Map.of("name", "seats", "label", "Seats", "widget", "NUMBER", "default", 2.0), columns.get(2));
        assertEquals(List.of(Map.of("name", "email", "required", true), Map.of("name", "roles", "required", true),
                Map.of("name", "seats", "required", false)), descriptor.get("prompt"));
    }

    @Test
    void theRecordFieldsSayWhereEachPlaceholderIsRead() {
        Map<?, ?> descriptor = new Gson().fromJson(descriptor(INVITE, "InviteMember"), Map.class);
        Map<?, ?> fields = (Map<?, ?>) descriptor.get("recordFields");

        assertEquals(List.of("name", "Lead"), List.copyOf(fields.keySet()));
        assertEquals(Map.of("property", "Name"), fields.get("name"));
        Map<?, ?> lead = (Map<?, ?>) fields.get("Lead");
        assertEquals("Lead", lead.get("property"));
        Map<?, ?> lookup = (Map<?, ?>) lead.get("lookup");
        assertTrue(String.valueOf(lookup.get("url"))
                         .startsWith("/services/java/proj/gen/")
                && String.valueOf(lookup.get("url"))
                         .endsWith("/PersonController"),
                "the lead's display text is read from its controller: " + lookup);
        assertEquals("Id", lookup.get("key"));
        assertEquals("Name", lookup.get("text"));
    }

    @Test
    void aDefaultFromTheRecordIsARecordField() {
        Map<?, ?> descriptor = new Gson()
                                         .fromJson(
                                                 descriptor(INVITE.replace("Invite a person to {name}, led by {Lead}.", "Invite a person.")
                                                                  .replace("default: 2 }", "default: \"{id}\" }"),
                                                         "InviteMember"),
                                                 Map.class);

        assertEquals(Map.of("id", Map.of("property", "Id")), descriptor.get("recordFields"));
    }

    /** A team member listing its skills (#8323): the call dialog reads them off the clicked row. */
    private static final String SKILLS = """
            name: team
            entities:
              - name: Skill
                function: Setting
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: TeamMember
                list: [name, skills.skill, skills]
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
                relations:
                  - { name: skills, kind: oneToMany, to: MemberSkill }
              - name: MemberSkill
                label: "{skill.name}"
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                relations:
                  - { name: member, kind: manyToOne, to: TeamMember, composition: true }
                  - { name: skill,  kind: manyToOne, to: Skill }
            actions:
              - name: ChangeSkills
                forEntity: TeamMember
                description: "{name} has {skills}."
                prompt:
                  - { name: skills, type: multiselect, default: "{skills.skill}", options: [Java, SQL, Go] }
                call:
                  path: /services/java/team/custom/api/members/{id}/skills
                  body: { skills: "{skills}" }
            """;

    @Test
    void aListedCollectionPathIsReadAsItsColumnWithoutALookup() {
        Map<?, ?> descriptor = new Gson().fromJson(descriptor(SKILLS, "ChangeSkills"), Map.class);

        assertEquals(
                Map.of("name", Map.of("property", "Name"), "skills", Map.of("property", "Skills"), "skills.skill",
                        Map.of("property", "SkillsSkill")),
                descriptor.get("recordFields"), "the column already holds the child rows' texts, so it needs no lookup");
    }

    @Test
    void aCallWithoutPromptCarriesItsConfirmationAndNoBody() {
        String descriptor = compact(descriptor(YAML, "ReopenTicket"));

        assertTrue(
                descriptor.contains(
                        "\"call\":{\"method\":\"PUT\",\"path\":\"/services/java/helpdesk/custom/api/TicketApi/tickets/{id}/reopen\"}"),
                descriptor);
        assertTrue(descriptor.contains("\"confirm\":\"Reopenthisticket?\""), descriptor);
        assertFalse(descriptor.contains("prompt"), descriptor);
        assertFalse(descriptor.contains("guard"), descriptor);
        assertFalse(descriptor.contains("roles"), "an action bound to no token is offered to everyone: " + descriptor);
    }

    @Test
    void aPageActionIsByteIdenticalToTodays() {
        assertEquals("""
                {
                  "id": "proj-Ticket-OpenNotes",
                  "label": "Open Notes",
                  "path": "/services/web/helpdesk/notes.html",
                  "view": "Ticket",
                  "type": "entity",
                  "icon": "file",
                  "order": 10
                }""", descriptor(YAML, "OpenNotes"));
    }

    /** The descriptor's JSON with its pretty-printing whitespace removed, for readable assertions. */
    /** The descriptor carries {@code primary} when it is declared, and only then (#8119). */
    @Test
    void aPrimaryActionCarriesTheFlagOnlyWhenDeclared() {
        String primary = compact(
                descriptor(YAML.replace("    success: Escalation requested", "    success: Escalation requested\n    primary: true"),
                        "EscalateTicket"));
        assertTrue(primary.contains("\"primary\":true"), primary);
        String plain = compact(descriptor(YAML, "EscalateTicket"));
        assertTrue(!plain.contains("\"primary\""), plain);
    }

    /** The "Send trial" example of #8366. */
    private static final String TRIAL = """
            name: shop
            entities:
              - name: Product
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
              - name: Customer
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string }
            actions:
              - name: SendTrial
                forEntity: Customer
                prompt:
                  - { name: product, type: lookup, entity: Product, label: Product, required: true }
                  - { name: email,   type: email,  label: Recipient, required: true }
                  - name: plan
                    type: select
                    label: Plan
                    default: Basic
                    options:
                      - { value: Basic }
                      - { value: Pro, help: Includes priority support }
                call:
                  path: /services/java/shop/custom/api/TrialApi/customers/{id}/trials
                  body: { productId: "{product}", email: "{email}", plan: "{plan}" }
            """;

    @Test
    void anEmailInputIsTheEmailWidget() {
        assertEquals(Map.of("name", "email", "label", "Recipient", "widget", "EMAIL"), promptColumns(TRIAL, "SendTrial").get(1));
    }

    @Test
    void aSelectIsADropdownOfItsOptions() {
        assertEquals(
                Map.of("name", "plan", "label", "Plan", "widget", "DROPDOWN", "default", "Basic", "options",
                        List.of(Map.of("value", "Basic", "label", "Basic"),
                                Map.of("value", "Pro", "label", "Pro", "help", "Includes priority support"))),
                promptColumns(TRIAL, "SendTrial").get(2), "options and no lookup");
    }

    @Test
    void aLookupIsADropdownOfTheEntitysRecords() {
        assertEquals(
                Map.of("name", "product", "label", "Product", "widget", "DROPDOWN", "lookup",
                        Map.of("url", "/services/java/proj/gen/shop/api/product/ProductController", "key", "Id", "text", "Name"), "keyType",
                        "number"),
                promptColumns(TRIAL, "SendTrial").get(0), "the entity's controller, key and label, and the key typed as a number");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> promptColumns(String yaml, String action) {
        return (List<Map<String, Object>>) new Gson().fromJson(descriptor(yaml, action), Map.class)
                                                     .get("promptColumns");
    }

    /** The descriptor carries {@code destructive} when it is declared, and only then (#8364). */
    @Test
    void aDestructiveActionCarriesTheFlagOnlyWhenDeclared() {
        String destructive = compact(
                descriptor(YAML.replace("    success: Escalation requested", "    success: Escalation requested\n    destructive: true"),
                        "EscalateTicket"));
        assertTrue(destructive.contains("\"destructive\":true"), destructive);
        String plain = compact(descriptor(YAML, "EscalateTicket"));
        assertFalse(plain.contains("\"destructive\""), plain);
    }

    private static String compact(String descriptor) {
        return descriptor.replaceAll("\\s+", "");
    }

    /** The written {@code <action>-action.json} descriptor module. */
    private static String descriptor(String yaml, String action) {
        IntentModel model = IntentParser.parse(yaml);
        IRepository repository = mock(IRepository.class);
        IResource missing = mock(IResource.class);
        when(repository.getResource(anyString())).thenReturn(missing);
        when(missing.exists()).thenReturn(false);
        IntentGenerationContext context = new IntentGenerationContext(model, "/proj", "proj", "workspace", "helpdesk", repository);

        new ActionIntentGenerator().generate(context);

        ArgumentCaptor<String> paths = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> contents = ArgumentCaptor.forClass(byte[].class);
        verify(repository, atLeastOnce()).createResource(paths.capture(), contents.capture());
        for (int i = 0; i < paths.getAllValues()
                                 .size(); i++) {
            if (paths.getAllValues()
                     .get(i)
                     .endsWith("/" + action + "-action.json")) {
                return new String(contents.getAllValues()
                                          .get(i),
                        StandardCharsets.UTF_8);
            }
        }
        return fail("the action descriptor was not written: " + paths.getAllValues());
    }
}
