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
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.components.security.domain.Role;
import org.eclipse.dirigible.components.security.service.RoleService;
import org.eclipse.dirigible.components.tenants.service.UserService;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.restassured.RestAssuredExecutor;
import org.eclipse.dirigible.tests.framework.security.SecurityUtil;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * A list column over a record's child rows ({@code list: [skills.skill]}, #8295) is answered only
 * to a caller who may read what it shows (#9825): the child rows, and for a to-one its target, of
 * this model or of another one. Whoever may not gets {@code null}, as for any withheld property -
 * not the empty array of a record without child rows.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class IntentCollectionColumnReadGateIT extends IntegrationTest {

    private static final String WORKSPACE = "workspace";
    private static final String OWNER = "column-places";
    private static final String PROJECT = "staffing";
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String MEMBERS = API + "/member/MemberController";
    private static final String SKILLS = API + "/memberskill/MemberSkillController";
    private static final String PASSWORD = "collection-column-it-password";
    private static final String MEMBER_READ = PROJECT + ".Member.MemberReadOnly";
    private static final String CHILD_READ = PROJECT + ".MemberSkill.MemberSkillReadOnly";
    private static final String SKILL_READ = PROJECT + ".Skill.SkillReadOnly";
    private static final String BADGE_READ = PROJECT + ".Badge.BadgeReadOnly";
    private static final String AGENT_READ = PROJECT + ".Agent.AgentReadOnly";
    private static final String COUNTRY_READ = OWNER + ".Country.CountryReadOnly";
    private static final String BADGE_PERSPECTIVE_ROLE = "Badges";
    private static final String DISPATCH = "Dispatch";
    private static final long TIMEOUT_SECONDS = 90;

    /** Every collection column of a member, and what it shows of the member with child rows. */
    private static final Map<String, List<String>> ALL =
            Map.of("SkillsSkill", List.of("Java, core", "SQL"), "SkillsBadge", List.of("Gold_Badge"), "SkillsAgent", List.of("Agent_One"),
                    "SkillsCountry", List.of("Côte d'Ivoire"), "SkillsGrantedBy", List.of("lead", "cto"), "SkillsNote", List.of("secret"));

    private static final String OWNER_YAML = """
            name: places
            description: the places a skill was certified in

            entities:
              - name: Country
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }

            seeds:
              - name: countries
                entity: Country
                rows:
                  - { id: 1, name: "Côte d'Ivoire" }
            """;

    private static final String INTENT_YAML = """
            name: staffing
            description: members whose list shows their child rows

            uses:
              - { model: places, project: column-places }

            entities:
              - name: Skill
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Badge
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80 }
              - name: Agent
                fields:
                  - { name: id,   type: integer, primaryKey: true, generated: true }
                  - { name: name, type: string, required: true, length: 80, visibleTo: [Dispatch] }
              - name: Member
                list: [email, skills.skill, skills.badge, skills.agent, skills.country, skills.grantedBy, skills.note]
                fields:
                  - { name: id,    type: integer, primaryKey: true, generated: true }
                  - { name: email, type: string, required: true, length: 80 }
                relations:
                  - { name: skills, kind: oneToMany, to: MemberSkill }
              - name: MemberSkill
                fields:
                  - { name: id,        type: integer, primaryKey: true, generated: true }
                  - { name: grantedBy, type: string, length: 80 }
                  - { name: note,      type: string, length: 80, visibleTo: [Dispatch] }
                relations:
                  - { name: member,  kind: manyToOne, to: Member, required: true }
                  - { name: skill,   kind: manyToOne, to: Skill }
                  - { name: badge,   kind: manyToOne, to: Badge }
                  - { name: agent,   kind: manyToOne, to: Agent }
                  - { name: country, kind: manyToOne, to: Country, model: places }

            seeds:
              - name: skills
                entity: Skill
                rows:
                  - { id: 1, name: "Java, core" }
                  - { id: 2, name: SQL }
              - name: badges
                entity: Badge
                rows:
                  - { id: 1, name: Gold_Badge }
              - name: agents
                entity: Agent
                rows:
                  - { id: 1, name: Agent_One }

            permissions:
              - { role: Dispatch, description: Sees who granted a skill and why, can: [Agent:read], additive: true }
            """;

    @Autowired
    private IRepository repository;

    @Autowired
    private RestAssuredExecutor restAssuredExecutor;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    @Autowired
    private SecurityUtil securityUtil;

    @Autowired
    private RoleService roleService;

    @Autowired
    private UserService userService;

    @Autowired
    private MockMvc mvc;

    /** Set before the context starts: every statement on the DefaultDB goes through it. */
    @BeforeAll
    static void countStatements() {
        Configuration.set("DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER", StatementCountingDriver.class.getName());
    }

    @Test
    void a_collection_column_is_answered_to_who_may_read_what_it_shows() throws Exception {
        generate(OWNER, OWNER_YAML);
        List<Map<String, Object>> codeGenerations = generate(PROJECT, INTENT_YAML);
        requirePerspectiveRoleOfBadge(codeGenerations);
        publish(OWNER);
        publish(PROJECT);
        synchronizationProcessor.forceProcessSynchronizers();
        restAssuredExecutor.execute(() -> given().when()
                                                 .get("/services/ide/problems")
                                                 .then()
                                                 .statusCode(200)
                                                 .body("findAll { it.location.startsWith('/" + PROJECT + "/') }", empty()));
        securityUtil.ensureRole(BADGE_PERSPECTIVE_ROLE);

        int ann = create(MEMBERS, "{\"Email\":\"ann@example.com\"}");
        int bob = create(MEMBERS, "{\"Email\":\"bob@example.com\"}");
        create(SKILLS,
                "{\"Member\":" + ann + ",\"Skill\":1,\"Badge\":1,\"Agent\":1,\"Country\":1,\"GrantedBy\":\"lead\",\"Note\":\"secret\"}");
        create(SKILLS, "{\"Member\":" + ann + ",\"Skill\":2,\"GrantedBy\":\"cto\"}");

        // who may read everything gets every column, and an empty array for a record without child rows
        user("column-all", MEMBER_READ, CHILD_READ, SKILL_READ, BADGE_READ, BADGE_PERSPECTIVE_ROLE, AGENT_READ, COUNTRY_READ, DISPATCH);
        assertColumns("column-all", ann, ALL.keySet());
        assertThat(record("column-all", bob)).containsEntry("SkillsSkill", List.of())
                                             .containsEntry("SkillsGrantedBy", List.of());

        // the write role reads too: of the target and of the child rows
        user("column-writer", MEMBER_READ, PROJECT + ".MemberSkill.MemberSkillFullAccess", PROJECT + ".Skill.SkillFullAccess");
        assertColumns("column-writer", ann, List.of("SkillsSkill", "SkillsGrantedBy"));

        // the parent alone: nothing of the child rows, and that is not "has none"
        user("column-parent", MEMBER_READ);
        assertColumns("column-parent", ann, List.of());
        assertColumns("column-parent", bob, List.of());

        // the targets without the child rows that point at them
        user("column-no-child", MEMBER_READ, SKILL_READ, BADGE_READ, BADGE_PERSPECTIVE_ROLE, AGENT_READ, COUNTRY_READ, DISPATCH);
        assertColumns("column-no-child", ann, List.of());

        // the child rows without what they point at: their own field, no target's name
        user("column-no-target", MEMBER_READ, CHILD_READ);
        assertColumns("column-no-target", ann, List.of("SkillsGrantedBy"));

        // the target's read role without its perspective's, and a label and a child field `visibleTo:`
        // another role
        user("column-restricted", MEMBER_READ, CHILD_READ, BADGE_READ, AGENT_READ);
        assertColumns("column-restricted", ann, List.of("SkillsGrantedBy"));

        // a target of another model, whose gate is that model's
        user("column-country", MEMBER_READ, CHILD_READ, COUNTRY_READ);
        assertColumns("column-country", ann, List.of("SkillsCountry", "SkillsGrantedBy"));

        // more records are not more statements: a column is one read of its rows and one of its targets a
        // page
        Map<String, Integer> few = statementsOfList();
        assertThat(few.keySet()).anyMatch(sql -> sql.contains("STAFFING_SKILL"));
        for (int i = 0; i < 12; i++) {
            int member = create(MEMBERS, "{\"Email\":\"more" + i + "@example.com\"}");
            create(SKILLS, "{\"Member\":" + member + ",\"Skill\":" + (1 + i % 2) + ",\"Badge\":1,\"Agent\":1,\"Country\":1}");
        }
        assertEquals(total(few), total(statementsOfList()), "a page reads each column once, however many records it answers");
    }

    /**
     * Asserts that the list, the search and the read of one record answer the user the readable columns
     * as the member has them, and every other one as {@code null}.
     */
    private void assertColumns(String user, int member, java.util.Collection<String> readable) {
        Map<String, List<String>> expected = new LinkedHashMap<>();
        ALL.forEach((column, texts) -> expected.put(column, readable.contains(column) ? texts : null));
        for (Map<String, Object> record : List.of(record(user, member), listed(user, member), found(user, member))) {
            Map<String, Object> answered = new LinkedHashMap<>();
            ALL.keySet()
               .forEach(column -> answered.put(column, record.get(column)));
            assertThat(answered).as(user)
                                .isEqualTo(expected);
        }
    }

    private Map<String, Object> record(String user, int member) {
        AtomicReference<Map<String, Object>> record = new AtomicReference<>();
        restAssuredExecutor.execute(() -> record.set(given().when()
                                                            .get(MEMBERS + "/" + member)
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getMap("$")),
                user, PASSWORD);
        return record.get();
    }

    private Map<String, Object> listed(String user, int member) {
        AtomicReference<Map<String, Object>> record = new AtomicReference<>();
        restAssuredExecutor.execute(() -> record.set(given().when()
                                                            .get(MEMBERS + "?$limit=100")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getMap("find { it.Id == " + member + " }")),
                user, PASSWORD);
        return record.get();
    }

    private Map<String, Object> found(String user, int member) {
        AtomicReference<Map<String, Object>> record = new AtomicReference<>();
        restAssuredExecutor.execute(() -> record.set(given().contentType("application/json")
                                                            .body(Map.of("equals", Map.of("Id", member)))
                                                            .when()
                                                            .post(MEMBERS + "/search")
                                                            .then()
                                                            .statusCode(200)
                                                            .extract()
                                                            .jsonPath()
                                                            .getMap("[0]")),
                user, PASSWORD);
        return record.get();
    }

    private void user(String name, String... roles) {
        userService.assignUserRoles(securityUtil.createUserInDefaultTenant(name, PASSWORD), Stream.of(roles)
                                                                                                  .map(roleService::findByName)
                                                                                                  .toArray(Role[]::new));
    }

    private static int total(Map<String, Integer> statements) {
        return statements.values()
                         .stream()
                         .mapToInt(Integer::intValue)
                         .sum();
    }

    private Map<String, Integer> statementsOfList() throws Exception {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        Map<String, Integer> statements;
        StatementCounter.begin();
        try {
            mvc.perform(MockMvcRequestBuilders.get(MEMBERS + "?$limit=100")
                                              .with(httpBasic(tenant.getUsername(), tenant.getPassword())))
               .andExpect(status().isOk());
        } finally {
            statements = StatementCounter.end();
        }
        return statements;
    }

    private int create(String controller, String body) {
        AtomicInteger id = new AtomicInteger();
        restAssuredExecutor.execute(() -> id.set(given().contentType("application/json")
                                                        .body(body)
                                                        .when()
                                                        .post(controller)
                                                        .then()
                                                        .statusCode(200)
                                                        .extract()
                                                        .path("Id")),
                TIMEOUT_SECONDS);
        return id.get();
    }

    /**
     * Gives the perspective of the badges a role of its own, as the entity modeler does - the intent
     * declares none - and generates the code from the model again.
     */
    private void requirePerspectiveRoleOfBadge(List<Map<String, Object>> codeGenerations) {
        String modelFile = PROJECT + ".model";
        IResource resource = repository.getResource(projectPath(PROJECT) + "/" + modelFile);
        JsonObject model = JsonParser.parseString(new String(resource.getContent(), StandardCharsets.UTF_8))
                                     .getAsJsonObject();
        for (JsonElement entity : model.getAsJsonObject("model")
                                       .getAsJsonArray("entities")) {
            if ("Badge".equals(entity.getAsJsonObject()
                                     .get("name")
                                     .getAsString())) {
                entity.getAsJsonObject()
                      .addProperty("perspectiveRole", BADGE_PERSPECTIVE_ROLE);
            }
        }
        resource.setContent(model.toString()
                                 .getBytes(StandardCharsets.UTF_8));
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
    }

    private List<Map<String, Object>> generate(String project, String intent) {
        String path = projectPath(project) + "/app.intent";
        IResource existing = repository.getResource(path);
        if (existing.exists()) {
            existing.setContent(intent.getBytes(StandardCharsets.UTF_8));
        } else {
            repository.createResource(path, intent.getBytes(StandardCharsets.UTF_8));
        }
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
        for (Map<String, Object> codeGeneration : plan.get()) {
            assertEquals(Boolean.TRUE, codeGeneration.get("generated"),
                    "generating code from " + codeGeneration.get("path") + " failed: " + codeGeneration.get("error"));
        }
        return plan.get();
    }

    private void publish(String project) {
        restAssuredExecutor.execute(() -> given().when()
                                                 .post("/services/ide/publisher/" + WORKSPACE + "/" + project + "/")
                                                 .then()
                                                 .statusCode(200));
    }

    private static String projectPath(String project) {
        return IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + project;
    }

    @AfterEach
    void cleanup() {
        for (String project : List.of(PROJECT, OWNER)) {
            restAssuredExecutor.execute(() -> given().when()
                                                     .delete("/services/ide/publisher/" + WORKSPACE + "/" + project)
                                                     .then()
                                                     .statusCode(greaterThanOrEqualTo(200)));
            if (repository.hasCollection(projectPath(project))) {
                repository.removeCollection(projectPath(project));
            }
        }
        synchronizationProcessor.forceProcessSynchronizers();
    }
}
