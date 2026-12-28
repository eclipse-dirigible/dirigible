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

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.eclipse.dirigible.commons.api.helpers.LogSanitizer;
import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.refusal.RefusalBody;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable.RecordInstance;
import org.eclipse.dirigible.engine.java.runtime.ClientBeanResolver;
import org.eclipse.dirigible.engine.java.runtime.ClientBeansHolder;
import org.eclipse.dirigible.sdk.bpm.ProcessRepair;
import org.eclipse.dirigible.sdk.bpm.ProcessTrigger;
import org.eclipse.dirigible.sdk.db.ConflictException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import jakarta.annotation.security.RolesAllowed;

/**
 * Re-runs a generated process trigger for one record - the repair for a record whose stamped
 * process instance the engine no longer has (#7599).
 *
 * <p>
 * {@code POST /services/bpm/bpm-processes/restart?process=<definition key>&id=<record id>} locates
 * the client bean implementing {@link ProcessTrigger} for the process and calls its
 * {@link ProcessTrigger#restart(String)}: the same variables and the same stamping the create path
 * performs, so the two cannot drift. It is refused while the stamped instance is still running - a
 * restart then would be a duplicate approval, not a repair - and once it has completed, since the
 * flow then already moved the record to its final status (#8189). Lives under the monitoring
 * surface of {@code /services/bpm/bpm-processes/**} (operator, developer, administrator), next to
 * the retry and skip actions.
 *
 * <p>
 * {@code POST /services/bpm/bpm-processes/repair[?process=<definition key>]} is the repair from the
 * other side (#9909): every running instance a trigger started, found by the record key it was
 * started with, is handed to {@link ProcessTrigger#repair(String, String)} - stamped back on a
 * record that lost its stamp, cancelled when its record is gone or carries another running
 * instance.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_BPM + "/bpm-processes")
@RolesAllowed({"ADMINISTRATOR", "DEVELOPER", "OPERATOR"})
public class ProcessTriggerRestartEndpoint extends BaseEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProcessTriggerRestartEndpoint.class);

    /** The outcome of an instance whose trigger failed to repair it. */
    private static final String FAILED = "FAILED";

    private final ClientBeansHolder clientBeans;

    private final BpmProviderFlowable bpmProvider;

    public ProcessTriggerRestartEndpoint(ClientBeansHolder clientBeans, BpmProviderFlowable bpmProvider) {
        this.clientBeans = clientBeans;
        this.bpmProvider = bpmProvider;
    }

    /**
     * Restarts the process for the record.
     *
     * @param process the process definition key
     * @param id the record's primary key
     * @return the started process-instance id
     */
    @PostMapping("/restart")
    public ResponseEntity<?> restart(@RequestParam("process") String process, @RequestParam("id") String id) {
        ProcessTrigger trigger = triggerOf(process);
        // both come from the request: logged only as sanitized
        String loggedProcess = LogSanitizer.sanitize(process);
        String loggedId = LogSanitizer.sanitize(id);
        LOGGER.info("Restarting process [{}] for {} [{}] on request", loggedProcess, trigger.entity(), loggedId);
        try {
            String processInstanceId = trigger.restart(id);
            LOGGER.info("Restarted process [{}] for {} [{}] as instance [{}]", loggedProcess, trigger.entity(), loggedId,
                    processInstanceId);
            return ResponseEntity.ok(processInstanceId);
        } catch (ConflictException ex) {
            // the trigger's refusal, already in the request's language from the application's catalog
            LOGGER.info("Restart of process [{}] for {} [{}] refused: {}", loggedProcess, trigger.entity(), loggedId, ex.getMessage(), ex);
            return ResponseEntity.status(HttpStatus.CONFLICT)
                                 .contentType(MediaType.APPLICATION_JSON)
                                 .body(RefusalBody.of(HttpStatus.CONFLICT, ex.getMessage(), ex.getMessageKey(), ex.getMessageParams(),
                                         ex.getField()));
        } catch (IllegalArgumentException ex) {
            LOGGER.info("Restart of process [{}] for {} [{}] found no record", loggedProcess, trigger.entity(), loggedId, ex);
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, null, ex);
        } catch (IllegalStateException ex) {
            LOGGER.error("Restart of process [{}] for {} [{}] failed", loggedProcess, trigger.entity(), loggedId, ex);
            // an operator's endpoint (Monitoring): the reason is what they troubleshoot from (#9125)
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage(), ex);
        }
    }

    /**
     * Repairs the running instances of every process a record event starts, or of the one named.
     *
     * @param process the process definition key, or none for every triggered process
     * @return what was done with each running instance; an instance a trigger failed to repair is
     *         reported {@code FAILED} and the others are still repaired
     */
    @PostMapping("/repair")
    public ResponseEntity<List<RepairedInstance>> repair(@RequestParam(name = "process", required = false) String process) {
        List<ProcessTrigger> triggers = triggers().stream()
                                                  .filter(trigger -> process == null || process.equals(trigger.process()))
                                                  .toList();
        if (process != null && triggers.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No process trigger starts [" + process + "] - the process is not started by a record event");
        }
        List<RepairedInstance> repaired = new ArrayList<>();
        for (ProcessTrigger trigger : triggers) {
            // A same-named process of another application, or one started from custom code, shares the
            // definition key: only the instances started with this trigger's controller URL are its own.
            String entityUrl = trigger.entityUrl();
            for (RecordInstance instance : bpmProvider.getRecordInstances(trigger.process())) {
                if (entityUrl == null) {
                    repaired.add(new RepairedInstance(trigger.process(), trigger.entity(), instance.recordId(),
                            instance.processInstanceId(), ProcessRepair.UNSUPPORTED.name()));
                } else if (entityUrl.equals(instance.entityUrl())) {
                    repaired.add(repair(trigger, instance.processInstanceId(), instance.recordId()));
                }
            }
        }
        LOGGER.info(
                "Repaired the running instances of {}: {}", process == null ? "every triggered process" : LogSanitizer.sanitize(process),
                repaired.stream()
                        .collect(Collectors.groupingBy(RepairedInstance::outcome, Collectors.counting())));
        return ResponseEntity.ok(repaired);
    }

    private static RepairedInstance repair(ProcessTrigger trigger, String processInstanceId, String recordId) {
        String outcome;
        try {
            outcome = trigger.repair(recordId, processInstanceId)
                             .name();
        } catch (RuntimeException ex) {
            LOGGER.error("Could not repair instance [{}] of process [{}] for {} [{}]", processInstanceId, trigger.process(),
                    trigger.entity(), recordId, ex);
            outcome = FAILED;
        }
        return new RepairedInstance(trigger.process(), trigger.entity(), recordId, processInstanceId, outcome);
    }

    /**
     * What the repair did with one running instance.
     *
     * @param process the process definition key
     * @param entity the entity of the record
     * @param recordId the record key the instance was started with
     * @param processInstanceId the instance
     * @param outcome a {@link ProcessRepair} name, or {@code FAILED}
     */
    record RepairedInstance(String process, String entity, String recordId, String processInstanceId, String outcome) {
    }

    private List<ProcessTrigger> triggers() {
        ClientBeanResolver resolver = clientBeans.current();
        return resolver == null ? List.of() : resolver.getAll(ProcessTrigger.class);
    }

    private ProcessTrigger triggerOf(String process) {
        return triggers().stream()
                         .filter(trigger -> process.equals(trigger.process()))
                         .findFirst()
                         .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                                 "No process trigger starts [" + process + "] - the process is not started by a record event"));
    }
}
