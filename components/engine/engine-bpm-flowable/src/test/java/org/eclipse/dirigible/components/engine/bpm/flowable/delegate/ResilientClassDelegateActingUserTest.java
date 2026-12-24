/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.delegate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.context.OriginatingUser;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.eclipse.dirigible.components.engine.bpm.flowable.config.BpmProviderFlowable;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.ExecutionListener;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.bpmn.parser.factory.DefaultListenerFactory;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.impl.delegate.TriggerableJavaDelegate;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.task.service.delegate.DelegateTask;
import org.flowable.task.service.delegate.TaskListener;
import org.flowable.variable.api.delegate.VariableScope;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A client listener and a triggered step act for the process's user, in their language, as a
 * service step does (#9694), and leave the thread's language as they found it (#9693). Every
 * recording class here also sets a language of its own and does not clear it - the deprecated
 * {@code User.setLanguage} a client may still call - so a leak would show on the test thread.
 */
class ResilientClassDelegateActingUserTest {

    private static final String PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="actingUser" name="Acting User" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <serviceTask id="wait" name="Wait" flowable:class="%s" flowable:triggerable="true"></serviceTask>
                        <userTask id="review" name="Review">
                          <extensionElements>
                            <flowable:executionListener event="start" class="%s"></flowable:executionListener>
                            <flowable:taskListener event="create" class="%s"></flowable:taskListener>
                          </extensionElements>
                        </userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_wait" sourceRef="start" targetRef="wait"></sequenceFlow>
                        <sequenceFlow id="flow_wait_review" sourceRef="wait" targetRef="review"></sequenceFlow>
                        <sequenceFlow id="flow_review_end" sourceRef="review" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    /** The language every recording class leaves behind. */
    private static final String LEFT_BEHIND = "de";

    private static ProcessEngine engine;

    /** Waits until triggered, and records whom the trigger acts for. */
    public static class RecordingTriggerable implements JavaDelegate, TriggerableJavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            // waits for its trigger
        }

        @Override
        public void trigger(Context context) {
            record(context.getExecution(), "trigger");
        }
    }

    /** Records whom its execution listener acts for, and fails when asked to. */
    public static class RecordingExecutionListener implements ExecutionListener {

        @Override
        public void notify(DelegateExecution execution) {
            record(execution, "executionListener");
            if (Boolean.TRUE.equals(execution.getVariable("fail"))) {
                throw new IllegalStateException("the listener failed");
            }
        }
    }

    /** Records whom its task listener acts for. */
    public static class RecordingTaskListener implements TaskListener {

        @Override
        public void notify(DelegateTask task) {
            record(task, "taskListener");
        }
    }

    private static void record(VariableScope scope, String entry) {
        scope.setVariable(entry + "User", UserFacade.findName()
                                                    .orElse("none"));
        scope.setVariable(entry + "Language", UserFacade.findLanguage()
                                                        .orElse("none"));
        ThreadLanguage.set(LEFT_BEHIND);
    }

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:class-delegate-acting-user-test;DB_CLOSE_DELAY=-1");
        ResilientClassDelegateFactory classDelegateFactory = new ResilientClassDelegateFactory();
        configuration.setActivityBehaviorFactory(new ResilientActivityBehaviorFactory(classDelegateFactory));
        configuration.setListenerFactory(new DefaultListenerFactory(classDelegateFactory));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("actingUser.bpmn20.xml",
                      PROCESS_XML.formatted(RecordingTriggerable.class.getName(), RecordingExecutionListener.class.getName(),
                              RecordingTaskListener.class.getName()))
              .deploy();
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @AfterEach
    void clearThread() {
        ThreadLanguage.clear();
    }

    @Test
    void withoutAUserOnTheThreadTheyActForTheLatestCompleterInTheirLanguage() {
        Map<String, Object> recorded =
                triggerAndReview(Map.of(BpmProviderFlowable.STARTED_BY, "starter", BpmProviderFlowable.STARTED_LANGUAGE, "en",
                        BpmProviderFlowable.LAST_COMPLETED_BY, "completer", BpmProviderFlowable.LAST_COMPLETED_LANGUAGE, "bg"));

        for (String entry : new String[] {"trigger", "executionListener", "taskListener"}) {
            assertEquals("completer", recorded.get(entry + "User"), entry + " acts for the latest completer");
            assertEquals("bg", recorded.get(entry + "Language"), entry + " runs in the completer's language");
        }
        assertTrue(ThreadLanguage.get()
                                 .isEmpty(),
                "the language a class left behind does not stay on the thread");
    }

    @Test
    void withoutACompleterTheyActForTheStarterInTheirLanguage() {
        Map<String, Object> recorded =
                triggerAndReview(Map.of(BpmProviderFlowable.STARTED_BY, "starter", BpmProviderFlowable.STARTED_LANGUAGE, "bg"));

        for (String entry : new String[] {"trigger", "executionListener", "taskListener"}) {
            assertEquals("starter", recorded.get(entry + "User"), entry + " acts for the starter");
            assertEquals("bg", recorded.get(entry + "Language"), entry + " runs in the starter's language");
        }
    }

    @Test
    void withAUserOnTheThreadTheyActForThatUserAndTheBindingIsBackAfterwards() {
        Map<String, Object> recorded;
        try (OriginatingUser.Binding caller = OriginatingUser.bind("caller", "en")) {
            recorded = triggerAndReview(
                    Map.of(BpmProviderFlowable.LAST_COMPLETED_BY, "completer", BpmProviderFlowable.LAST_COMPLETED_LANGUAGE, "bg"));
            assertEquals("caller", OriginatingUser.get()
                                                  .orElse(null));
            assertEquals("en", ThreadLanguage.get()
                                             .orElse(null),
                    "the caller's binding is back after each class, not the language a class left");
        }
        for (String entry : new String[] {"trigger", "executionListener", "taskListener"}) {
            assertEquals("caller", recorded.get(entry + "User"), entry + " acts for the thread's user");
            assertEquals("en", recorded.get(entry + "Language"), entry + " runs in the thread's language");
        }
    }

    @Test
    void aListenerThatThrowsLeavesTheThreadAsItFoundIt() {
        ProcessInstance instance =
                start(Map.of(BpmProviderFlowable.STARTED_BY, "starter", BpmProviderFlowable.STARTED_LANGUAGE, "bg", "fail", true));

        assertThrows(IllegalStateException.class, () -> trigger(instance));

        assertTrue(ThreadLanguage.get()
                                 .isEmpty(),
                "a listener that failed does not leave its language on the thread");
        assertTrue(OriginatingUser.get()
                                  .isEmpty(),
                "nor the user it acted for");
    }

    /**
     * Starts the process, triggers its waiting step - which creates the review - and reads what ran.
     */
    private static Map<String, Object> triggerAndReview(Map<String, Object> variables) {
        ProcessInstance instance = start(variables);
        trigger(instance);
        return new HashMap<>(engine.getRuntimeService()
                                   .getVariables(instance.getId()));
    }

    private static ProcessInstance start(Map<String, Object> variables) {
        return engine.getRuntimeService()
                     .startProcessInstanceByKey("actingUser", variables);
    }

    private static void trigger(ProcessInstance instance) {
        Execution waiting = engine.getRuntimeService()
                                  .createExecutionQuery()
                                  .processInstanceId(instance.getId())
                                  .activityId("wait")
                                  .singleResult();
        engine.getRuntimeService()
              .trigger(waiting.getId());
    }
}
