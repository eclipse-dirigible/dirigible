/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.sdk.bpm;

import java.util.Map;
import org.eclipse.dirigible.components.api.bpm.BpmFacade;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;

/**
 * Start, inspect, and steer Flowable process instances from Java code. The static helpers cover the
 * everyday surface — starting a process by definition key, reading and writing instance variables,
 * correlating message events; anything else (sub-process trees, history queries, advanced delegate
 * state) is one step away through the underlying Flowable {@link BpmProviderFlowable} returned by
 * {@link #getEngine()}.
 * <p>
 * Variables are exchanged as native Java values — strings, numbers, booleans, and JSON-friendly
 * {@link Map}s land in Flowable's variable store unchanged. Use this together with the
 * {@code .bpmn} synchronizer for steady-state processes; the {@link Deployer} helper covers
 * programmatic deployment when you need it.
 */
public final class Process {

    private Process() {}

    public static BpmProviderFlowable getEngine() {
        return BpmFacade.getEngine();
    }

    /**
     * Starts a new instance of the process definition with the given key. {@code businessKey} is the
     * application-level correlation id (often a primary key from another table); {@code parametersJson}
     * is a JSON document whose top-level fields become the initial process variables. Returns the new
     * instance id.
     */
    public static String start(String key, String businessKey, String parametersJson) {
        return BpmFacade.startProcess(key, businessKey, parametersJson);
    }

    public static void setProcessInstanceName(String processInstanceId, String name) {
        BpmFacade.setProcessInstanceName(processInstanceId, name);
    }

    public static void updateBusinessKey(String processInstanceId, String businessKey) {
        BpmFacade.updateBusinessKey(processInstanceId, businessKey);
    }

    public static void updateBusinessStatus(String processInstanceId, String businessStatus) {
        BpmFacade.updateBusinessStatus(processInstanceId, businessStatus);
    }

    /**
     * Cancels a running process instance, recording {@code reason} in Flowable's history (visible in
     * the BPM perspective). Use it to undo a start whose follow-up work failed: an instance no business
     * record points at is invisible to the application, yet its user tasks still reach someone's inbox.
     * <p>
     * Throws {@link IllegalArgumentException} when no <em>running</em> instance with that id exists in
     * the current tenant - a process without a wait state runs to its end inside
     * {@link #start(String, String, String)}, and a completed instance has nothing left to cancel.
     *
     * @param processInstanceId the instance to cancel
     * @param reason the cancellation reason, kept in the process history
     */
    public static void cancel(String processInstanceId, String reason) {
        BpmFacade.deleteProcess(processInstanceId, reason);
    }

    /**
     * Whether the instance is still running - live in the runtime, not ended. The read a reaction asks
     * before {@link #cancel(String, String)}, and the one a guard asks before refusing a write over a
     * record a flow still works on. A blank, unknown or completed id is simply {@code false}.
     *
     * @param processInstanceId the instance to look up
     * @return true while the instance is in flight
     */
    public static boolean isRunning(String processInstanceId) {
        return BpmFacade.isProcessRunning(processInstanceId);
    }

    /**
     * Whether the engine knows the instance at all - still running, or finished and recorded in the
     * history. The read a stamp guard asks before trusting a record's {@code ProcessIds}: an instance
     * that is neither is gone (cancelled with its deployment, lost with the database), and a record
     * stamped with it would otherwise never get its process again. A blank or unknown id is
     * {@code false}. With the history level configured to {@code none} a finished instance cannot be
     * told from a lost one, so an instance that is not running counts as finished.
     *
     * @param processInstanceId the instance to look up
     * @return true while the instance is running or recorded in the history
     */
    public static boolean exists(String processInstanceId) {
        return BpmFacade.isProcessKnown(processInstanceId);
    }

    /**
     * Whether the instance ran to its end - finished by the flow itself, not cancelled. The read a
     * restart asks before starting a record's process again: a flow that completed has already moved
     * its record to the status it ends in, and a fresh instance would run every step again over it,
     * while a cancelled instance (a stuck or dead-lettered one an operator cleared) left the work
     * undone. A blank, unknown, running or cancelled id is {@code false}. With the history level
     * configured to {@code none} an instance that is not running counts as completed.
     *
     * @param processInstanceId the instance to look up
     * @return true when the instance completed
     */
    public static boolean isCompleted(String processInstanceId) {
        return BpmFacade.isProcessCompleted(processInstanceId);
    }

    public static Object getVariable(String processInstanceId, String variableName) {
        return BpmFacade.getVariable(processInstanceId, variableName);
    }

    public static Map<String, Object> getVariables(String processInstanceId) {
        return BpmFacade.getVariables(processInstanceId);
    }

    public static void setVariable(String processInstanceId, String variableName, Object value) {
        BpmFacade.setVariable(processInstanceId, variableName, value);
    }

    public static void removeVariable(String processInstanceId, String variableName) {
        BpmFacade.removeVariable(processInstanceId, variableName);
    }

    /**
     * Delivers a message with payload variables to the process instance waiting for it: at a message
     * event, or at a receive task that names the message ({@code messageRef}). The execution is resumed
     * transactionally.
     *
     * @param processInstanceId the instance to correlate the message on
     * @param messageName the name of the message the event or the receive task refers to
     * @param variables the variables to deliver with the message
     * @throws IllegalArgumentException the expected miss - the instance has ended, is outside the
     *         current tenant, or is not waiting on a message with this name. Any other runtime
     *         exception is a real fault (a database or Flowable failure, a permission), so a caller
     *         that treats the miss as a no-op must still report the rest.
     */
    public static void correlateMessageEvent(String processInstanceId, String messageName, Map<String, Object> variables) {
        BpmFacade.correlateMessageEvent(processInstanceId, messageName, variables);
    }

    /**
     * Delivers a message to the instance's intermediate-message catch event - or, when the instance is
     * running but has not reached that catch event yet, keeps it there, and the catch event continues
     * on it the moment it is armed. A message is kept only until the instance completes a user task:
     * what arrived before a person acted does not resume a wait the process reaches after it. The catch
     * event consumes a kept message only when it carries the platform's {@code EarlyMessages} execution
     * listeners, as every catch event of an intent {@code wait} step does. A receive task that names
     * the message does the same with the same listeners.
     *
     * @param processInstanceId the instance to deliver the message to
     * @param messageName the message name declared by the catch event
     * @throws IllegalArgumentException the expected miss - the instance has ended or is outside the
     *         current tenant. Any other runtime exception is a real fault.
     */
    public static void deliverMessageEvent(String processInstanceId, String messageName) {
        BpmFacade.deliverMessageEvent(processInstanceId, messageName);
    }

    /**
     * Run an action after the current BPMN execution chain COMMITS - i.e. after the current service
     * task and every service task that follows it up to the next wait state have completed. Use it from
     * a delegate to publish an event about a workflow transition: an asynchronous consumer that
     * re-loads the entity on receive is then guaranteed to observe every write the chain performed (a
     * number stamped by a later step), instead of racing it. Outside a BPMN execution the action runs
     * immediately. The action runs in the tenant, and acts for the user and in the language, of the
     * moment it was registered, so what a consumer writes in reaction names the user the step ran for.
     *
     * @param action the action to run on commit
     */
    public static void executeAfterCommit(Runnable action) {
        BpmFacade.executeAfterCommit(action);
    }
}
