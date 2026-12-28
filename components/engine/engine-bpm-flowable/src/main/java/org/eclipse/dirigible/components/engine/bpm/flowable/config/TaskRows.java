/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.context.LoginIdentity;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.task.service.delegate.DelegateTask;
import org.flowable.variable.api.delegate.VariableScope;

/**
 * The state of a user task asked once per row of a related entity - an intent's {@code forEach} on
 * a {@code userTask} (issue #9891): an approval by several named people with a quorum.
 *
 * <p>
 * The task is a BPMN multi-instance one. The generated delegate right before it reads the rows and
 * calls {@link #publish}, the {@link TaskRowsAnswers} listener counts the answers, and the task's
 * completion condition ends it when a rule is met. Everything is kept in process variables named
 * after the step, so the decisions that follow read {@code <step>Result} like any other variable:
 * <ul>
 * <li>{@code <step>Rows} - one entry per person asked, the id of (the first of) their rows; the
 * multi-instance collection;</li>
 * <li>{@code __assignees_<step>} and {@code __rows_<step>} - beside it, the login asked (empty when
 * nobody was resolved, which leaves the task to its candidate group) and the comma-separated ids of
 * all rows of that person;</li>
 * <li>{@code __answers_<step>} - who answered what, as JSON;</li>
 * <li>{@code <step>Decided} - whether a rule was met;</li>
 * <li>{@code <step>Result} - {@link #COMPLETE}, {@link #FAILED} or {@link #EXHAUSTED}.</li>
 * </ul>
 */
public final class TaskRows {

    /** The result of a step whose {@code completeWhen} was met. */
    public static final String COMPLETE = "complete";

    /** The result of a step whose {@code failWhen} was met. */
    public static final String FAILED = "failed";

    /** The result of a step everybody answered, or that had nobody to ask, with no rule met. */
    public static final String EXHAUSTED = "exhausted";

    /** The user-task property naming the step whose variables the task's rows are kept in. */
    static final String ROWS_PROPERTY = "taskRows";

    /** The user-task property carrying the rule that completes the step. */
    static final String COMPLETE_WHEN_PROPERTY = "taskCompleteWhen";

    /** The user-task property carrying the rule that fails the step. */
    static final String FAIL_WHEN_PROPERTY = "taskFailWhen";

    /** The task-local variable marking a task that ends without an answer: its rows are gone. */
    static final String WITHDRAWN = "__withdrawn";

    /** The index the engine gives each task of a multi-instance one, in the order of its collection. */
    static final String LOOP_COUNTER = "loopCounter";

    private TaskRows() {}

    /**
     * One answer.
     *
     * @param by the login of who answered, null when it is not known
     * @param action the action they chose, null for none
     * @param withdrawn whether the task ended without an answer, because its rows were deleted
     */
    record Answer(String by, String action, boolean withdrawn) {
    }

    /**
     * Publishes the rows a step asks, at its entry: one task per person, in the order given. A person
     * named by several rows is asked once, for all of them; a row naming nobody is asked on its own,
     * through the task's candidate group. Everything an earlier pass of the same step left is replaced.
     *
     * @param execution the execution of the delegate right before the task
     * @param step the step, as its variables are named
     * @param loginByRow the login each row names, by the row's id, null or blank for nobody
     * @throws IllegalStateException when there are more rows than
     *         {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS} allows
     */
    public static void publish(DelegateExecution execution, String step, Map<? extends Number, String> loginByRow) {
        requireAllowed(execution, step, loginByRow.size());
        List<String> rows = new ArrayList<>();
        List<String> assignees = new ArrayList<>();
        List<String> groups = new ArrayList<>();
        Map<String, Integer> asked = new LinkedHashMap<>();
        loginByRow.forEach((row, login) -> {
            String id = String.valueOf(row);
            boolean named = login != null && !login.isBlank();
            Integer index = named ? asked.get(LoginIdentity.canonical(login)) : null;
            if (index != null) {
                groups.set(index, groups.get(index) + "," + id);
                return;
            }
            if (named) {
                asked.put(LoginIdentity.canonical(login), rows.size());
            }
            rows.add(id);
            assignees.add(named ? login : "");
            groups.add(id);
        });
        execution.setVariable(rowsVariable(step), rows);
        execution.setVariable(assigneesVariable(step), assignees);
        execution.setVariable(groupsVariable(step), groups);
        execution.setVariable(answersVariable(step), "[]");
        execution.setVariable(decidedVariable(step), Boolean.FALSE);
        execution.setVariable(resultVariable(step), EXHAUSTED);
    }

    /** Refuses a step with more rows than {@code DIRIGIBLE_BPM_FOR_EACH_MAX_ROWS} allows. */
    static void requireAllowed(DelegateExecution execution, String step, int rows) {
        int limit = DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.getIntValue();
        if (rows > limit) {
            throw new IllegalStateException("Step [" + step + "] of process instance [" + execution.getProcessInstanceId() + "] has " + rows
                    + " rows, more than the " + limit + " " + DirigibleConfig.BPM_FOR_EACH_MAX_ROWS.getKey() + " allows");
        }
    }

    /**
     * The ids of the rows a task is about - several when one person is named by several rows, none when
     * they have all been deleted meanwhile.
     *
     * @param task the task
     * @param step the step, as its variables are named
     * @return the row ids
     */
    public static List<Long> keys(DelegateTask task, String step) {
        return group(task, step).stream()
                                .map(Long::valueOf)
                                .toList();
    }

    /**
     * Whether the task is ending without an answer, because its rows were deleted.
     *
     * @param task the task
     * @return true when nothing may be written for it
     */
    public static boolean isWithdrawn(DelegateTask task) {
        return Boolean.TRUE.equals(task.getVariableLocal(WITHDRAWN));
    }

    /**
     * Marks a task whose completion found none of its rows any more: it ends, and counts as not
     * answered.
     *
     * @param task the task
     */
    public static void markWithdrawn(DelegateTask task) {
        task.setVariableLocal(WITHDRAWN, Boolean.TRUE);
    }

    static List<String> group(VariableScope scope, String step) {
        return scope.getVariable(LOOP_COUNTER) instanceof Integer index ? groupAt(scope.getVariable(groupsVariable(step)), index)
                : List.of();
    }

    static List<String> groupAt(Object groups, int index) {
        if (!(groups instanceof List<?> list) || index < 0 || index >= list.size()) {
            return List.of();
        }
        return Arrays.stream(String.valueOf(list.get(index))
                                   .split(","))
                     .filter(id -> !id.isBlank())
                     .toList();
    }

    static String rowsVariable(String step) {
        return step + "Rows";
    }

    static String decidedVariable(String step) {
        return step + "Decided";
    }

    static String resultVariable(String step) {
        return step + "Result";
    }

    static String assigneesVariable(String step) {
        return "__assignees_" + step;
    }

    static String groupsVariable(String step) {
        return "__rows_" + step;
    }

    static String answersVariable(String step) {
        return "__answers_" + step;
    }

    static List<Answer> answers(Object json) {
        return json instanceof String text && !text.isBlank() ? new ArrayList<>(List.of(GsonHelper.fromJson(text, Answer[].class)))
                : new ArrayList<>();
    }

    static String toJson(List<Answer> answers) {
        return GsonHelper.toJson(answers);
    }

    /**
     * Whether the user is among those who answered.
     *
     * @param answers the {@code __answers_<step>} variable
     * @param user the user
     * @return true when one of the answers is theirs
     */
    static boolean answeredBy(Object answers, String user) {
        String login = LoginIdentity.canonical(user);
        return answers(answers).stream()
                               .filter(answer -> !answer.withdrawn() && answer.by() != null)
                               .anyMatch(answer -> LoginIdentity.canonical(answer.by())
                                                                .equals(login));
    }

    /**
     * A rule over the answers, as its user-task property carries it:
     * {@code <action or *>:<count|percent>:<number>}. {@code all} is {@code *:percent:100} and
     * {@code any} is {@code *:count:1}.
     *
     * @param action the action it counts, or {@code *} for any answer
     * @param percent whether the number is a percentage of the people asked
     * @param number how many of them
     */
    record Rule(String action, boolean percent, int number) {

        static final String ANY_ACTION = "*";

        static Optional<Rule> parse(Optional<String> property) {
            return property.map(text -> {
                String[] parts = text.split(":");
                if (parts.length != 3) {
                    throw new IllegalArgumentException("Not a rule over a task's rows: [" + text + "]");
                }
                return new Rule(parts[0], "percent".equals(parts[1]), Integer.parseInt(parts[2]));
            });
        }

        boolean isMet(List<Answer> answers, int asked) {
            long counted = answers.stream()
                                  .filter(answer -> !answer.withdrawn())
                                  .filter(answer -> ANY_ACTION.equals(action) || action.equals(answer.action()))
                                  .count();
            // Rounded up: 50 percent of three people is two of them.
            long needed = percent ? Math.max(1, ((long) asked * number + 99) / 100) : number;
            return counted >= needed;
        }
    }
}
