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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.eclipse.dirigible.components.ide.template.service.model.GlueTemplateRendering;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.parser.IntentParser;
import org.eclipse.dirigible.components.intent.parser.IntentValidationException;
import org.eclipse.dirigible.repository.local.LocalRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.Gson;

/**
 * A schedule runs a delegate (issue #9253): hand-written code gets its clock from the model, per
 * matching row or once per firing, and the cron may be read from a configuration key.
 */
class ScheduleDelegateIntentTest {

    private static final String PROJECT_ROOT = "/users/admin/workspace/sweeps";

    private static final String SWEEPS = """
            name: sweeps
            entities:
              - name: Request
                fields:
                  - { name: id, type: integer, primaryKey: true, generated: true }
                  - { name: title, type: string }
                  - { name: state, type: string }
                  - { name: email, type: string }
            schedules:
              - name: reviewStateSweep
                cron: "@config:SWEEP_CRON"
                entity: Request
                where:
                  - { field: state, op: eq, value: WAITING }
                delegate: custom.requests.ReviewStateSweep
              - name: heartbeat
                cron: "0 0 3 * * *"
                delegate: custom.requests.Heartbeat
              - name: reminders
                cron: "@config:REMINDER_CRON"
                entity: Request
                notify:
                  to: email
                  subject: "Request {title}"
                  body: "still waiting"
            """;

    private static Map<String, Object> schedule(IntentModel model, String name) {
        return GlueIntentGenerator.buildSchedulesForTest(model)
                                  .stream()
                                  .filter(entry -> name.equals(entry.get("name")))
                                  .findFirst()
                                  .orElseThrow();
    }

    @Test
    void aDelegateOverAnEntityIsHandedEveryRowItsWhereSelects() {
        Map<String, Object> sweep = schedule(IntentParser.parse(SWEEPS), "reviewStateSweep");

        assertEquals("custom.requests.ReviewStateSweep", sweep.get(GlueIntentGenerator.SCHEDULE_DELEGATE_CLASS));
        assertEquals(Boolean.TRUE, sweep.get("hasEntity"));
        assertEquals("Request", sweep.get("entity"));
        assertEquals("Id", sweep.get("rowKeyProperty"));
        assertEquals(1, ((List<?>) sweep.get("criteria")).size());
        assertFalse(sweep.containsKey("notifies"), "a delegate is the schedule's whole action: " + sweep);
    }

    @Test
    void aDelegateWithoutAnEntityIsCalledOncePerFiring() {
        Map<String, Object> heartbeat = schedule(IntentParser.parse(SWEEPS), "heartbeat");

        assertEquals(Boolean.FALSE, heartbeat.get("hasEntity"));
        assertFalse(heartbeat.containsKey("entity"));
        assertFalse(heartbeat.containsKey("criteria"));
        assertEquals("0 0 3 * * ?", heartbeat.get("cron"), "an expression keeps its Quartz translation");
        assertFalse(heartbeat.containsKey(GlueIntentGenerator.SCHEDULE_CRON_CONFIG_KEY));
    }

    @Test
    void aConfiguredCronCarriesItsKeyForEveryAction() {
        IntentModel model = IntentParser.parse(SWEEPS);

        assertEquals("SWEEP_CRON", schedule(model, "reviewStateSweep").get(GlueIntentGenerator.SCHEDULE_CRON_CONFIG_KEY));
        assertEquals("", schedule(model, "reviewStateSweep").get("cron"));
        assertEquals("REMINDER_CRON", schedule(model, "reminders").get(GlueIntentGenerator.SCHEDULE_CRON_CONFIG_KEY));
    }

    @Test
    void theDelegateJobInjectsTheClassAndCallsItPerRow() throws IOException {
        String job = GlueTemplateRendering.renderScheduleDelegate(schedule(IntentParser.parse(SWEEPS), "reviewStateSweep"), "sweeps");

        assertTrue(job.contains("public ReviewStateSweepJob(custom.requests.ReviewStateSweep delegate)"), job);
        assertTrue(job.contains("new RequestRepository().findAll(Criteria.create()"), job);
        assertTrue(job.contains(".eq(\"State\", \"WAITING\")"), job);
        assertTrue(job.contains("delegate.accept(entity);"), job);
        assertTrue(job.contains("org.eclipse.dirigible.sdk.core.Configurations.get(\"SWEEP_CRON\")"), job);
        assertFalse(job.contains("return \"\";"), "a configured cron is not emitted as an empty literal: " + job);
    }

    @Test
    void theOncePerFiringJobQueriesNothing() throws IOException {
        String job = GlueTemplateRendering.renderScheduleDelegate(schedule(IntentParser.parse(SWEEPS), "heartbeat"), "sweeps");

        assertTrue(job.contains("public HeartbeatJob(custom.requests.Heartbeat delegate)"), job);
        assertTrue(job.contains("delegate.run();"), job);
        assertTrue(job.contains("return \"0 0 3 * * ?\";"), job);
        assertFalse(job.contains("Criteria"), job);
        assertFalse(job.contains("Repository"), job);
    }

    @Test
    void aNotifyJobReadsAConfiguredCronToo() throws IOException {
        String job = GlueTemplateRendering.renderSchedule(schedule(IntentParser.parse(SWEEPS), "reminders"), "sweeps");

        assertTrue(job.contains("org.eclipse.dirigible.sdk.core.Configurations.get(\"REMINDER_CRON\")"), job);
    }

    @Test
    void delegateSchedulesTravelInTheirOwnCollectionAndGetAStub(@TempDir Path root) {
        LocalRepository repository = new LocalRepository(root.toString(), true);
        String existing = "package custom.requests;\n\npublic class Heartbeat implements Runnable { public void run() {} }\n";
        repository.createResource(PROJECT_ROOT + "/custom/requests/Heartbeat.java", existing.getBytes(StandardCharsets.UTF_8));
        IntentModel model = IntentParser.parse(SWEEPS);
        IntentGenerationContext context = TestContexts.context(model, repository, PROJECT_ROOT, "app");
        context.setSettings(IntentSettings.scaffold(model));

        new GlueIntentGenerator().generate(context);
        new ScheduleDelegateStubGenerator().generate(context);

        Map<?, ?> glue = new Gson().fromJson(read(repository, "sweeps.glue"), Map.class);
        assertEquals(List.of("reminders"), names(glue.get("schedules")), "the notify/generate job template renders only those");
        assertEquals(List.of("reviewStateSweep", "heartbeat"), names(glue.get(GlueIntentGenerator.SCHEDULE_DELEGATES)));

        String sweep = read(repository, "custom/requests/ReviewStateSweep.java");
        assertTrue(sweep.contains("package custom.requests;"), sweep);
        assertTrue(sweep.contains("public class ReviewStateSweep implements Consumer<Object>"), sweep);
        assertEquals(existing, read(repository, "custom/requests/Heartbeat.java"), "the developer's class is never overwritten");
    }

    @Test
    void theOncePerFiringStubIsARunnable() {
        String stub = ScheduleDelegateStubGenerator.stub("custom.requests.Heartbeat", "heartbeat", null);

        assertTrue(stub.contains("public class Heartbeat implements Runnable"), stub);
    }

    @Test
    void onlyAClassUnderCustomIsScaffolded() {
        assertEquals("custom/requests/ReviewStateSweep.java", ScheduleDelegateStubGenerator.targetFile("custom.requests.ReviewStateSweep"));
        assertNull(ScheduleDelegateStubGenerator.targetFile("com.acme.shared.Sweep"));
        assertNull(ScheduleDelegateStubGenerator.targetFile(null));
    }

    @Test
    void aSimpleClassNameIsRefused() {
        assertRefused(SWEEPS.replace("delegate: custom.requests.Heartbeat", "delegate: Heartbeat"),
                "schedule [heartbeat] delegate [Heartbeat] is not a fully qualified Java class name");
    }

    @Test
    void aDelegateIsTheWholeAction() {
        assertRefused(SWEEPS.replace("""
                    delegate: custom.requests.Heartbeat
                """, """
                    delegate: custom.requests.Heartbeat
                    entity: Request
                    notify: { to: email, subject: "s", body: "b" }
                """), "schedule [heartbeat] delegate [custom.requests.Heartbeat] cannot be combined with notify/generate/escalate");
    }

    @Test
    void aWhereWithoutAnEntityIsRefused() {
        assertRefused(SWEEPS.replace("""
                    delegate: custom.requests.Heartbeat
                """, """
                    delegate: custom.requests.Heartbeat
                    where:
                      - { field: state, op: eq, value: WAITING }
                """), "schedule [heartbeat] declares where: but no entity:");
    }

    @Test
    void anEmptyConfigKeyIsRefused() {
        assertRefused(SWEEPS.replace("@config:SWEEP_CRON", "@config: "),
                "schedule [reviewStateSweep] cron [@config:] has an empty @config: key");
    }

    @Test
    void aScheduleWithNoActionNamesTheDelegateAmongTheChoices() {
        assertRefused(SWEEPS.replace("""
                    delegate: custom.requests.Heartbeat
                """, ""), "schedule [heartbeat] has no action (add a notify, a generate or a delegate)");
    }

    private static void assertRefused(String yaml, String expected) {
        IntentValidationException ex = assertThrows(IntentValidationException.class, () -> IntentParser.parse(yaml));
        assertTrue(ex.getIssues()
                     .stream()
                     .anyMatch(issue -> issue.startsWith(expected)),
                ex.getIssues()
                  .toString());
    }

    private static List<Object> names(Object entries) {
        return ((List<?>) entries).stream()
                                  .map(entry -> ((Map<?, ?>) entry).get("name"))
                                  .map(Object.class::cast)
                                  .toList();
    }

    private static String read(LocalRepository repository, String fileName) {
        return new String(repository.getResource(PROJECT_ROOT + "/" + fileName)
                                    .getContent(),
                StandardCharsets.UTF_8);
    }
}
