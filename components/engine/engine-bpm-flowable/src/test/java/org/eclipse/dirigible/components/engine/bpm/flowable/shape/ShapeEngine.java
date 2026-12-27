/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.shape;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.delegate.JavaDelegate;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.Execution;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.job.api.Job;

/**
 * An engine on a private in-memory database, either as the vendor ships it or with what a test
 * registers, and short names for the BPMN the shape tests are written in.
 */
public final class ShapeEngine implements AutoCloseable {

    /** What a test changes in the configuration of the vendor's engine. */
    public interface Setup {

        void apply(ProcessEngineConfigurationImpl configuration);
    }

    private static final Pattern ASSOCIATION = Pattern.compile("<association[^>]*/>");
    private static int databases;

    /** The steps that ran, across every engine of the test; an item is named after its step. */
    public static final List<String> RAN = new CopyOnWriteArrayList<>();

    /**
     * Records that it ran; an item is named after its step. It takes a moment, as the engine tells
     * which of two steps came first by the millisecond.
     */
    public static class Step implements JavaDelegate {

        @Override
        public void execute(DelegateExecution execution) {
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
            Object item = execution.getVariable("item");
            RAN.add(item == null ? execution.getCurrentActivityId() : execution.getCurrentActivityId() + "-" + item);
        }
    }

    /** Fails for the item or the step the variable {@code failing} names. */
    public static class FailingStep extends Step {

        @Override
        public void execute(DelegateExecution execution) {
            super.execute(execution);
            Object item = execution.getVariable("item");
            if (execution.getVariable("failing")
                         .equals(item == null ? execution.getCurrentActivityId() : item)) {
                throw new IllegalStateException("refused");
            }
        }
    }

    /** Ends in the same moment as the other step of its instance, when both run at once. */
    public static class MeetingStep extends Step {

        static final Map<String, CyclicBarrier> MEETINGS = new java.util.concurrent.ConcurrentHashMap<>();

        @Override
        public void execute(DelegateExecution execution) {
            super.execute(execution);
            try {
                MEETINGS.computeIfAbsent(execution.getProcessInstanceId(), id -> new CyclicBarrier(2))
                        .await(100, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | BrokenBarrierException ex) {
                // the steps ran one after the other, which is what an exclusive step does
            } catch (InterruptedException ex) {
                Thread.currentThread()
                      .interrupt();
            }
        }
    }

    private final ProcessEngine engine;

    public ShapeEngine(boolean asyncExecutor, Setup setup) {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:shapes-" + nextDatabase() + ";DB_CLOSE_DELAY=1000;LOCK_TIMEOUT=30000");
        configuration.setAsyncExecutorActivate(asyncExecutor);
        setup.apply(configuration);
        engine = configuration.buildProcessEngine();
        RAN.clear();
    }

    private static synchronized int nextDatabase() {
        return ++databases;
    }

    public ProcessEngine engine() {
        return engine;
    }

    public ProcessInstance start(String body, Map<String, Object> variables) {
        engine.getRepositoryService()
              .createDeployment()
              .addString("probe.bpmn20.xml", definition(body))
              .deploy();
        return engine.getRuntimeService()
                     .startProcessInstanceByKey("probe", variables);
    }

    public ProcessInstance start(String body) {
        return start(body, Map.of());
    }

    public boolean isOpen(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .createProcessInstanceQuery()
                     .processInstanceId(instance.getId())
                     .count() == 1;
    }

    /** The user tasks of an instance, by the id of their element. */
    public List<String> tasks(ProcessInstance instance) {
        return engine.getTaskService()
                     .createTaskQuery()
                     .processInstanceId(instance.getId())
                     .list()
                     .stream()
                     .map(task -> task.getTaskDefinitionKey())
                     .sorted()
                     .toList();
    }

    public void completeTask(ProcessInstance instance, String elementId) {
        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(instance.getId())
                              .taskDefinitionKey(elementId)
                              .singleResult()
                              .getId());
    }

    public Collection<String> executions(ProcessInstance instance) {
        return engine.getRuntimeService()
                     .createExecutionQuery()
                     .processInstanceId(instance.getId())
                     .onlyChildExecutions()
                     .list()
                     .stream()
                     .map(Execution::getActivityId)
                     .collect(Collectors.toList());
    }

    /** Runs every waiting job once, on this thread, the retries included; a failure is the engine's. */
    public void runJobsOnce(ProcessInstance instance) {
        engine.getManagementService()
              .createTimerJobQuery()
              .processInstanceId(instance.getId())
              .list()
              .forEach(timer -> engine.getManagementService()
                                      .moveTimerToExecutableJob(timer.getId()));
        List<Job> jobs = engine.getManagementService()
                               .createJobQuery()
                               .processInstanceId(instance.getId())
                               .list();
        for (Job job : jobs) {
            try {
                engine.getManagementService()
                      .executeJob(job.getId());
            } catch (RuntimeException ex) {
                if (engine.getManagementService()
                          .createJobQuery()
                          .jobId(job.getId())
                          .count() == 1) {
                    throw ex;
                }
                // the job failed as the test wants, and the engine has put it aside for a retry
            }
        }
    }

    public long deadLetterJobs(ProcessInstance instance) {
        return engine.getManagementService()
                     .createDeadLetterJobQuery()
                     .processInstanceId(instance.getId())
                     .count();
    }

    /** Waits until no instance is open, or no job is left that could end one. */
    public long awaitQuiet(Duration limit) throws InterruptedException {
        long end = System.nanoTime() + limit.toNanos();
        long open = countOpen();
        while (open > 0 && hasJobs() && System.nanoTime() < end) {
            Thread.sleep(50);
            open = countOpen();
        }
        return countOpen();
    }

    private boolean hasJobs() {
        return engine.getManagementService()
                     .createJobQuery()
                     .count() > 0
                || engine.getManagementService()
                         .createTimerJobQuery()
                         .count() > 0;
    }

    private long countOpen() {
        return engine.getRuntimeService()
                     .createProcessInstanceQuery()
                     .count();
    }

    @Override
    public void close() {
        engine.close();
    }

    // The BPMN

    public static String definition(String body) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn"
                    targetNamespace="http://www.flowable.org/processdef">
                  <process id="probe" name="Probe" isExecutable="true">
                """ + associationsLast(body) + "</process></definitions>";
    }

    /** The schema wants them after every other element. */
    private static String associationsLast(String body) {
        Matcher matcher = ASSOCIATION.matcher(body);
        StringBuilder associations = new StringBuilder();
        while (matcher.find()) {
            associations.append(matcher.group());
        }
        return matcher.replaceAll("") + associations;
    }

    public static String step(String id) {
        return service(id, Step.class, "");
    }

    public static String service(String id, Class<?> delegate, String attributes) {
        return "<serviceTask id=\"" + id + "\" flowable:class=\"" + delegate.getName() + "\" " + attributes + "/>\n";
    }

    public static String task(String id) {
        return "<userTask id=\"" + id + "\"/>\n";
    }

    public static String handlerStep(String id) {
        return service(id, Step.class, "isForCompensation=\"true\"");
    }

    public static String handlerTask(String id) {
        return "<userTask id=\"" + id + "\" isForCompensation=\"true\"/>\n";
    }

    public static String compensate(String activity, String handler) {
        return "<boundaryEvent id=\"" + activity + "Undo\" attachedToRef=\"" + activity
                + "\"><compensateEventDefinition/></boundaryEvent>\n" + "<association id=\"" + activity + "Link\" sourceRef=\"" + activity
                + "Undo\" targetRef=\"" + handler + "\"/>";
    }

    public static String undo(String id) {
        return "<intermediateThrowEvent id=\"" + id + "\"><compensateEventDefinition/></intermediateThrowEvent>\n";
    }

    public static String undo(String id, String activityRef) {
        return "<intermediateThrowEvent id=\"" + id + "\"><compensateEventDefinition activityRef=\"" + activityRef
                + "\"/></intermediateThrowEvent>\n";
    }

    public static String undoAtEnd(String id) {
        return "<endEvent id=\"" + id + "\"><compensateEventDefinition/></endEvent>\n";
    }

    /** A start event, the content, an end event, and the flows through the given elements. */
    public static String path(String content, String... ids) {
        return "<startEvent id=\"start\"/>\n<endEvent id=\"end\"/>\n" + content + flows("start", ids, "end");
    }

    public static String subProcess(String id, String content, String... ids) {
        return "<subProcess id=\"" + id + "\"><startEvent id=\"" + id + "Start\"/><endEvent id=\"" + id + "End\"/>\n" + content
                + flows(id + "Start", ids, id + "End") + "</subProcess>\n";
    }

    public static String handlerSubProcess(String id, String content, String... ids) {
        return subProcess(id, content, ids).replaceFirst("<subProcess ", "<subProcess isForCompensation=\"true\" ");
    }

    private static String flows(String from, String[] through, String to) {
        StringBuilder flows = new StringBuilder();
        String source = from;
        for (String target : through) {
            flows.append(flow(source, target));
            source = target;
        }
        return flows.append(flow(source, to))
                    .toString();
    }

    public static String flow(String from, String to) {
        return "<sequenceFlow id=\"" + from + "_" + to + "\" sourceRef=\"" + from + "\" targetRef=\"" + to + "\"/>\n";
    }

    /**
     * A start event, the content, an end event that undoes, and the flows through the given elements.
     */
    public static String pathUndoneAtEnd(String content, String... ids) {
        return path(content, ids).replace("<endEvent id=\"end\"/>", undoAtEnd("end"));
    }

    /** A subprocess whose own end event undoes. */
    public static String undoneAtItsEnd(String subProcess, String id) {
        return subProcess.replace("<endEvent id=\"" + id + "End\"/>", undoAtEnd(id + "End"));
    }

    /** A step that is undone by a handler of its name. */
    public static String undoable(String id) {
        return step(id) + compensate(id, "undo-" + id) + handlerStep("undo-" + id);
    }

    /** Two steps beside each other, each to the end of the process. */
    public static String twoPaths(String first, String second, String firstId, String secondId) {
        return "<startEvent id=\"start\"/>\n<endEvent id=\"end\"/>\n<parallelGateway id=\"fork\"/>\n" + first + second
                + flow("start", "fork") + flow("fork", firstId) + flow("fork", secondId) + flow(firstId, "end") + flow(secondId, "end");
    }

    /** A step for every item of the variable {@code names}. */
    public static String eachItem(String step, boolean sequential) {
        int close = step.lastIndexOf("/>");
        String element = step.substring(1, step.indexOf(' '));
        return step.substring(0, close) + "><multiInstanceLoopCharacteristics isSequential=\"" + sequential
                + "\" flowable:collection=\"${names}\" flowable:elementVariable=\"item\"/></" + element + ">\n";
    }

    /** A subprocess for every item of the variable {@code names}. */
    public static String eachItemOfSubProcess(String subProcess, boolean sequential) {
        int content = subProcess.indexOf('>') + 1;
        return subProcess.substring(0, content) + "<multiInstanceLoopCharacteristics isSequential=\"" + sequential
                + "\" flowable:collection=\"${names}\" flowable:elementVariable=\"item\"/>" + subProcess.substring(content);
    }
}
