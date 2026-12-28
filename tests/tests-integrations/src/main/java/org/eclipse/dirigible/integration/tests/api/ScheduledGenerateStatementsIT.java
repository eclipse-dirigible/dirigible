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

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.initializers.synchronizer.SynchronizationProcessor;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCounter;
import org.eclipse.dirigible.integration.tests.api.perf.StatementCountingDriver;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.tests.base.IntegrationTest;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * What one more child row of a scheduled {@code generate} with {@code children:} costs in
 * statements (dirigible #9525), counted on the thread that runs the job as the difference between a
 * run of {@value #MANY} lines and one of {@value #FEW}. The cost of a row must not depend on how
 * many there are, and a unit of work asks once for what it already knows: the parent is locked and
 * read once, the rows two guards sum are summed once, and the events are recorded in batches. What
 * the job does not wait for is not counted: its events are sent, and cleared, on the outbox's
 * thread.
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ScheduledGenerateStatementsIT extends IntegrationTest {

    private static final Logger LOGGER = LoggerFactory.getLogger(ScheduledGenerateStatementsIT.class);

    private static final String WORKSPACE = "workspace";
    private static final String PROJECT = "schedcost";
    private static final String PROJECT_PATH = IRepositoryStructure.PATH_USERS + "/admin/" + WORKSPACE + "/" + PROJECT;
    private static final String API = "/services/java/" + PROJECT + "/gen/" + PROJECT + "/api";
    private static final String PROJECTS = API + "/project/ProjectController";
    private static final String SLOTS = API + "/slot/SlotController";
    private static final String DAY_LINES = API + "/dayline/DayLineController";
    private static final String SHEETS = API + "/sheet/SheetController";
    private static final String SHEET_ITEMS = API + "/sheet/SheetItemController";
    private static final String TRIGGER = "/services/jobs/trigger/gen.events." + PROJECT + ".";
    private static final int HOURS = 8;
    private static final int FEW = 5;
    private static final int MANY = 15;
    private static final Duration WAIT = Duration.ofSeconds(90);

    private static final String INTENT =
            """
                    name: schedcost
                    description: what one child row of a scheduled generate costs in statements

                    entities:
                      - name: Project
                        fields:
                          - { name: id,   type: integer, primaryKey: true, generated: true }
                          - { name: name, type: string, length: 20 }
                      - name: Slot
                        fields:
                          - { name: id,   type: integer, primaryKey: true, generated: true }
                          - { name: hours, type: decimal, precision: 10, scale: 2 }
                        relations:
                          - { name: Project, kind: manyToOne, to: Project }

                      # The scenario of #9478: a timesheet capped by its hours, its lines plain children.
                      - name: ProjectMonth
                        fields:
                          - { name: id, type: integer, primaryKey: true, generated: true }
                        relations:
                          - { name: Project, kind: manyToOne, to: Project }
                      - name: Timesheet
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: maxHours, type: decimal, precision: 10, scale: 2 }
                          - { name: hours,    type: decimal, precision: 10, scale: 2 }
                        relations:
                          - { name: ProjectMonth, kind: manyToOne, to: ProjectMonth }
                      - name: DayLine
                        fields:
                          - { name: id,    type: integer, primaryKey: true, generated: true }
                          - { name: hours, type: decimal, precision: 10, scale: 2 }
                        relations:
                          - { name: Timesheet, kind: manyToOne, to: Timesheet }

                      # A document whose lines feed its total and three roll-ups.
                      - name: Sheet
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: hours,    type: decimal, precision: 10, scale: 2, aggregate: true }
                          - { name: billable, type: decimal, precision: 10, scale: 2 }
                          - { name: overtime, type: decimal, precision: 10, scale: 2 }
                          - { name: absent,   type: decimal, precision: 10, scale: 2 }
                        relations:
                          - { name: Project, kind: manyToOne, to: Project }
                      - name: SheetItem
                        fields:
                          - { name: id,       type: integer, primaryKey: true, generated: true }
                          - { name: hours,    type: decimal, precision: 10, scale: 2 }
                          - { name: billable, type: decimal, precision: 10, scale: 2 }
                          - { name: overtime, type: decimal, precision: 10, scale: 2 }
                          - { name: absent,   type: decimal, precision: 10, scale: 2 }
                        relations:
                          - { name: Sheet, kind: manyToOne, to: Sheet, composition: true, required: true }

                    rollups:
                      - { name: timesheetHours, entity: DayLine,   via: Timesheet, field: hours,    op: sum, of: hours, capacity: maxHours }
                      - { name: sheetBillable,  entity: SheetItem, via: Sheet,     field: billable, op: sum, of: billable }
                      - { name: sheetOvertime,  entity: SheetItem, via: Sheet,     field: overtime, op: sum, of: overtime }
                      - { name: sheetAbsent,    entity: SheetItem, via: Sheet,     field: absent,   op: sum, of: absent }

                    schedules:
                      - name: months
                        cron: "0 0 3 1 1 ?"
                        entity: Project
                        where: [ { field: name, op: eq, value: due } ]
                        generate:
                          to: ProjectMonth
                          map: { Project: id }
                          children:
                            - to: Timesheet
                              parent: ProjectMonth
                              forEach: { entity: Project, match: { id: id } }
                              defaults: { maxHours: 1000 }
                              children:
                                - { to: DayLine, parent: Timesheet, forEach: { entity: Slot, match: { Project: id } }, map: { hours: hours } }
                      - name: sheets
                        cron: "0 0 3 1 1 ?"
                        entity: Project
                        where: [ { field: name, op: eq, value: due } ]
                        generate:
                          to: Sheet
                          map: { Project: id }
                          children:
                            - { to: SheetItem, parent: Sheet, forEach: { entity: Slot, match: { Project: id } }, map: { hours: hours, billable: hours } }
                    """;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private IRepository repository;

    @Autowired
    private SynchronizationProcessor synchronizationProcessor;

    /**
     * Set before the context starts: every statement on the DefaultDB goes through the counting driver.
     */
    @BeforeAll
    static void countStatements() {
        Configuration.set("DIRIGIBLE_DATASOURCE_DEFAULT_DRIVER", StatementCountingDriver.class.getName());
    }

    @Test
    void a_child_row_costs_a_bounded_number_of_statements() throws Exception {
        deploy();
        generate("MonthsJob", DAY_LINES, FEW); // the first run prepares what every later one finds
        generate("SheetsJob", SHEET_ITEMS, FEW);

        assertAll(() -> assertPerLine("a line under a capped parent", "MonthsJob", DAY_LINES, 2),
                () -> assertPerLine("a line of a document", "SheetsJob", SHEET_ITEMS, 5));

        // The job does not wait for its events, and none of them is lost: the roll-ups they drive catch up.
        Awaitility.await()
                  .atMost(WAIT)
                  .pollInterval(Duration.ofSeconds(1))
                  .untilAsserted(() -> assertEquals(List.of(HOURS * FEW, HOURS * FEW, HOURS * MANY), billableHoursOfSheets()));
    }

    /** What the roll-up made of each generated sheet's lines, ascending. */
    private List<Integer> billableHoursOfSheets() throws Exception {
        List<Integer> hours = new ArrayList<>();
        json(mvc.perform(asAdmin(get(SHEETS)))
                .andExpect(status().isOk())).forEach(
                        sheet -> hours.add(sheet.path("Billable")
                                                .asInt(0)));
        Collections.sort(hours);
        return hours;
    }

    private void assertPerLine(String what, String job, String controller, int expected) throws Exception {
        Map<String, Integer> few = generate(job, controller, FEW);
        Map<String, Integer> many = generate(job, controller, MANY);
        Map<String, Double> perLine = new TreeMap<>();
        many.forEach((sql, count) -> {
            int more = count - few.getOrDefault(sql, 0);
            if (more != 0) {
                perLine.put(sql, more / (double) (MANY - FEW));
            }
        });
        double total = perLine.values()
                              .stream()
                              .mapToDouble(Double::doubleValue)
                              .sum();
        StringBuilder report = new StringBuilder();
        perLine.forEach((sql, count) -> report.append("\n  ")
                                              .append(count)
                                              .append(" x ")
                                              .append(sql));
        LOGGER.info("{} costs [{}] statements:{}", what, total, report);
        assertEquals(expected, total, what + " costs" + report);
    }

    /** Runs a schedule over one project with that many slots, and returns the statements it took. */
    private Map<String, Integer> generate(String job, String controller, int lines) throws Exception {
        int project = create(PROJECTS, "{\"Name\":\"due\"}");
        for (int i = 0; i < lines; i++) {
            create(SLOTS, "{\"Project\":" + project + ",\"Hours\":" + HOURS + "}");
        }
        int before = size(controller);
        StatementCounter.begin();
        Map<String, Integer> statements;
        try {
            send(post(TRIGGER + job), "[]").andExpect(status().isOk());
        } finally {
            statements = StatementCounter.end();
        }
        assertEquals(before + lines, size(controller), "every slot gives one line");
        send(put(PROJECTS + "/" + project), "{\"Name\":\"done\"}").andExpect(status().isOk());
        return statements;
    }

    private int size(String controller) throws Exception {
        return json(mvc.perform(asAdmin(get(controller + "?$limit=1000")))
                       .andExpect(status().isOk())).size();
    }

    private static JsonNode json(ResultActions answered) throws Exception {
        return new ObjectMapper().readTree(answered.andReturn()
                                                   .getResponse()
                                                   .getContentAsString(StandardCharsets.UTF_8));
    }

    private int create(String controller, String body) throws Exception {
        String created = send(post(controller), body).andExpect(status().isOk())
                                                     .andReturn()
                                                     .getResponse()
                                                     .getContentAsString(StandardCharsets.UTF_8);
        return new ObjectMapper().readTree(created)
                                 .get("Id")
                                 .asInt();
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return mvc.perform(asAdmin(request).contentType(MediaType.APPLICATION_JSON)
                                           .content(body));
    }

    private static MockHttpServletRequestBuilder asAdmin(MockHttpServletRequestBuilder request) {
        DirigibleTestTenant tenant = DirigibleTestTenant.createDefaultTenant();
        return request.with(httpBasic(tenant.getUsername(), tenant.getPassword()));
    }

    private void deploy() throws Exception {
        repository.createResource(PROJECT_PATH + "/app.intent", INTENT.getBytes(StandardCharsets.UTF_8));
        String generated = mvc.perform(
                asAdmin(post("/services/ide/intent/generate?workspace=" + WORKSPACE + "&project=" + PROJECT + "&path=app.intent")))
                              .andExpect(status().isOk())
                              .andReturn()
                              .getResponse()
                              .getContentAsString(StandardCharsets.UTF_8);
        new ObjectMapper().readTree(generated)
                          .get("codeGenerations")
                          .forEach(generation -> assertEquals(true, generation.get("generated")
                                                                              .asBoolean(),
                                  generation.toString()));
        mvc.perform(asAdmin(post("/services/ide/publisher/" + WORKSPACE + "/" + PROJECT + "/")))
           .andExpect(status().isOk());
        synchronizationProcessor.forceProcessSynchronizers();
        for (String controller : List.of(PROJECTS, SLOTS, DAY_LINES, SHEET_ITEMS)) {
            Awaitility.await()
                      .atMost(WAIT)
                      .pollInterval(Duration.ofSeconds(1))
                      .until(() -> mvc.perform(asAdmin(get(controller)))
                                      .andReturn()
                                      .getResponse()
                                      .getStatus() == 200);
        }
    }
}
