/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.endpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.eclipse.dirigible.engine.java.runtime.ClientBeanFactory;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable.RecordInstance;
import org.eclipse.dirigible.engine.java.endpoint.ProcessTriggerRestartEndpoint.RepairedInstance;
import org.eclipse.dirigible.sdk.bpm.ProcessRepair;
import org.eclipse.dirigible.sdk.bpm.ProcessTrigger;
import org.eclipse.dirigible.sdk.db.ConflictException;
import org.eclipse.dirigible.sdk.db.GenerateRefusals.Label;
import org.eclipse.dirigible.sdk.db.RecordRefusals;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;

/**
 * The restart endpoint routes to the trigger of the named process and turns the trigger's two
 * refusals into the two HTTP answers an operator can act on.
 */
class ProcessTriggerRestartEndpointTest {

    private static final String TIMESHEETS = "/services/java/timesheets/gen/timesheets/api/timesheet/TimesheetController";

    private static final class RecordingTrigger implements ProcessTrigger {
        private final String process;
        private final String entityUrl;
        private String restartedId;
        private final List<String> repaired = new ArrayList<>();

        RecordingTrigger(String process) {
            this(process, TIMESHEETS);
        }

        RecordingTrigger(String process, String entityUrl) {
            this.process = process;
            this.entityUrl = entityUrl;
        }

        @Override
        public String entityUrl() {
            return entityUrl;
        }

        @Override
        public String process() {
            return process;
        }

        @Override
        public String entity() {
            return "Timesheet";
        }

        @Override
        public String restart(String id) {
            if ("missing".equals(id)) {
                throw new IllegalArgumentException("No Timesheet [missing]");
            }
            if ("running".equals(id)) {
                throw new ConflictException(RecordRefusals.restartRunning("timesheets:app-model", new Label("Timesheet", null),
                        new Label("Timesheet Approval", null)));
            }
            if ("broken".equals(id)) {
                throw new IllegalStateException("Starting the TimesheetApproval process for Timesheet [broken] failed - see the log");
            }
            restartedId = id;
            return "instance-of-" + id;
        }

        @Override
        public ProcessRepair repair(String id, String processInstanceId) {
            if ("broken".equals(id)) {
                throw new IllegalStateException("The Timesheet table is not there");
            }
            repaired.add(id + "/" + processInstanceId);
            return "gone".equals(id) ? ProcessRepair.CANCELLED : ProcessRepair.STAMPED;
        }
    }

    /** A trigger generated before the repair existed. */
    private static final class OlderTrigger implements ProcessTrigger {

        @Override
        public String process() {
            return "OlderFlow";
        }

        @Override
        public String entity() {
            return "Invoice";
        }

        @Override
        public String restart(String id) {
            return "instance-of-" + id;
        }
    }

    /**
     * #9909: every running instance of every triggered process is handed to its trigger with the record
     * key it was started with; one that fails does not stop the others, and a trigger generated before
     * the repair reports that it does not repair.
     */
    @Test
    void everyRunningInstanceOfEveryTriggeredProcessIsRepairedByItsTrigger() {
        RecordingTrigger timesheets = new RecordingTrigger("TimesheetApproval", TIMESHEETS);
        BpmProviderFlowable bpm = mock(BpmProviderFlowable.class);
        when(bpm.getRecordInstances("TimesheetApproval")).thenReturn(List.of(new RecordInstance("i-1", TIMESHEETS, "42"),
                new RecordInstance("i-2", TIMESHEETS, "broken"), new RecordInstance("i-3", TIMESHEETS, "gone")));
        when(bpm.getRecordInstances("OlderFlow")).thenReturn(List.of(new RecordInstance("i-9", "/invoices", "7")));
        ProcessTriggerRestartEndpoint endpoint = endpoint(bpm, timesheets, new OlderTrigger());

        assertEquals(List.of("TimesheetApproval:42/i-1=STAMPED", "TimesheetApproval:broken/i-2=FAILED",
                "TimesheetApproval:gone/i-3=CANCELLED", "OlderFlow:7/i-9=UNSUPPORTED"), outcomes(endpoint.repair(null)));
        assertEquals(List.of("42/i-1", "gone/i-3"), timesheets.repaired);
    }

    /**
     * #9909: two applications may name a process alike, and so share its definition key - each trigger
     * is handed only the instances started with its own controller URL, never the other's.
     */
    @Test
    void aSameNamedProcessOfAnotherApplicationIsLeftToItsOwnTrigger() {
        RecordingTrigger timesheets = new RecordingTrigger("ApprovalFlow", TIMESHEETS);
        RecordingTrigger invoices =
                new RecordingTrigger("ApprovalFlow", "/services/java/invoices/gen/invoices/api/invoice/InvoiceController");
        BpmProviderFlowable bpm = mock(BpmProviderFlowable.class);
        when(bpm.getRecordInstances("ApprovalFlow")).thenReturn(List.of(new RecordInstance("i-1", TIMESHEETS, "42"),
                new RecordInstance("i-2", invoices.entityUrl(), "42"), new RecordInstance("i-3", "/custom/started", "42")));

        assertEquals(List.of("ApprovalFlow:42/i-1=STAMPED", "ApprovalFlow:42/i-2=STAMPED"),
                outcomes(endpoint(bpm, timesheets, invoices).repair("ApprovalFlow")));
        assertEquals(List.of("42/i-1"), timesheets.repaired);
        assertEquals(List.of("42/i-2"), invoices.repaired, "an instance started from custom code is nobody's");
    }

    @Test
    void aNamedProcessRepairsOnlyItsOwnInstances() {
        RecordingTrigger wanted = new RecordingTrigger("TimesheetApproval", TIMESHEETS);
        RecordingTrigger other = new RecordingTrigger("OtherFlow", TIMESHEETS);
        BpmProviderFlowable bpm = mock(BpmProviderFlowable.class);
        when(bpm.getRecordInstances("TimesheetApproval")).thenReturn(List.of(new RecordInstance("i-1", TIMESHEETS, "42")));
        when(bpm.getRecordInstances("OtherFlow")).thenReturn(List.of(new RecordInstance("i-2", TIMESHEETS, "43")));

        endpoint(bpm, other, wanted).repair("TimesheetApproval");

        assertEquals(List.of("42/i-1"), wanted.repaired);
        assertEquals(List.of(), other.repaired, "the other process's instances are left alone");
        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> endpoint(bpm, wanted).repair("NoSuchFlow"));
        assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
    }

    private static List<String> outcomes(ResponseEntity<List<RepairedInstance>> response) {
        return response.getBody()
                       .stream()
                       .map(repaired -> repaired.process() + ":" + repaired.recordId() + "/" + repaired.processInstanceId() + "="
                               + repaired.outcome())
                       .toList();
    }

    @Test
    void theTriggerOfTheNamedProcessIsRestarted() {
        RecordingTrigger other = new RecordingTrigger("OtherFlow");
        RecordingTrigger wanted = new RecordingTrigger("TimesheetApproval");
        ProcessTriggerRestartEndpoint endpoint = endpoint(other, wanted);

        assertEquals("instance-of-42", endpoint.restart("TimesheetApproval", "42")
                                               .getBody());
        assertEquals("42", wanted.restartedId);
        assertEquals(null, other.restartedId, "the other process's trigger is left alone");
    }

    @Test
    void anUnknownProcessIsNotFound() {
        ProcessTriggerRestartEndpoint endpoint = endpoint(new RecordingTrigger("TimesheetApproval"));

        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> endpoint.restart("NoSuchFlow", "42"));
        assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
        assertTrue(refused.getReason()
                          .contains("NoSuchFlow"));
    }

    @Test
    void anUnknownRecordIsNotFoundWithoutItsText() {
        ProcessTriggerRestartEndpoint endpoint = endpoint(new RecordingTrigger("TimesheetApproval"));

        ResponseStatusException refused =
                assertThrows(ResponseStatusException.class, () -> endpoint.restart("TimesheetApproval", "missing"));
        assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
        assertNull(refused.getReason());
    }

    @Test
    void aStillRunningInstanceIsTheTriggersCatalogRefusal() {
        ProcessTriggerRestartEndpoint endpoint = endpoint(new RecordingTrigger("TimesheetApproval"));

        ResponseEntity<?> refused = endpoint.restart("TimesheetApproval", "running");

        assertEquals(HttpStatus.CONFLICT, refused.getStatusCode());
        Map<?, ?> body = (Map<?, ?>) refused.getBody();
        assertEquals("timesheets:app-model.checks.restartRunning", body.get("messageKey"));
        assertEquals("This Timesheet is still in its Timesheet Approval flow - cancel it before restarting", body.get("message"));
        assertEquals("Conflict", body.get("error"));
    }

    /** An operator's endpoint (Monitoring): the reason is what they troubleshoot from (#9125). */
    @Test
    void aFailedStartIsAServerErrorWithItsMessage() {
        ProcessTriggerRestartEndpoint endpoint = endpoint(new RecordingTrigger("TimesheetApproval"));

        ResponseStatusException failed = assertThrows(ResponseStatusException.class, () -> endpoint.restart("TimesheetApproval", "broken"));
        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, failed.getStatusCode());
        assertEquals("Starting the TimesheetApproval process for Timesheet [broken] failed - see the log", failed.getReason());
    }

    @Test
    void beforeAnyClientGenerationThereIsNoTrigger() {
        ClientBeansHolder holder = mock(ClientBeansHolder.class);
        when(holder.current()).thenReturn(null);
        ProcessTriggerRestartEndpoint endpoint = new ProcessTriggerRestartEndpoint(holder, mock(BpmProviderFlowable.class));

        ResponseStatusException refused = assertThrows(ResponseStatusException.class, () -> endpoint.restart("TimesheetApproval", "42"));
        assertEquals(HttpStatus.NOT_FOUND, refused.getStatusCode());
    }

    private static ProcessTriggerRestartEndpoint endpoint(ProcessTrigger... triggers) {
        return endpoint(mock(BpmProviderFlowable.class), triggers);
    }

    private static ProcessTriggerRestartEndpoint endpoint(BpmProviderFlowable bpm, ProcessTrigger... triggers) {
        ClientBeanFactory factory = mock(ClientBeanFactory.class);
        when(factory.getAll(ProcessTrigger.class)).thenReturn(List.of(triggers));
        ClientBeansHolder holder = mock(ClientBeansHolder.class);
        when(holder.current()).thenReturn(factory);
        return new ProcessTriggerRestartEndpoint(holder, bpm);
    }
}
