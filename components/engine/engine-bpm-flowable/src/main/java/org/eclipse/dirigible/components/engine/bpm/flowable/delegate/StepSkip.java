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

import static org.eclipse.dirigible.components.engine.bpm.flowable.service.BpmService.DIRIGIBLE_BPM_INTERNAL_SKIP_STEP;

import org.eclipse.dirigible.components.engine.bpm.flowable.dto.ActionData;
import org.flowable.bpmn.model.FlowElement;
import org.flowable.bpmn.model.ImplementationType;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.UserTask;
import org.flowable.task.service.delegate.BaseTaskListener;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.impl.jobexecutor.AsyncContinuationJobHandler;
import org.flowable.job.api.Job;

/**
 * The mark that makes a failed step be passed over when its job is repeated: a variable of the
 * step's own execution, taken by the step before it does anything (dirigible #9891).
 *
 * <p>
 * The mark must never reach another step, so three things hold. It is set on the execution of the
 * failed job alone, where no step beside it sees it. It is set only for a step that takes it
 * ({@link #isSupported}) - on any other it would wait for whichever step comes next. And a repeated
 * attempt that fails rolls back to the mark, so a retry, which has to run the step, clears it
 * ({@link #clear}).
 */
public final class StepSkip {

    /** The delegate expression of a script listener, the one kind of task listener that is skipped. */
    private static final String SCRIPT_LISTENER = "${JSListener}";

    private static final String MARKED = ActionData.Action.SKIP.getActionName();

    private StepSkip() {}

    /**
     * Whether the step a failed job belongs to takes the mark.
     *
     * @param element the element of the job
     * @param job the failed job
     * @return false when the step can only be retried
     */
    public static boolean isSupported(FlowElement element, Job job) {
        if (!AsyncContinuationJobHandler.TYPE.equals(job.getJobHandlerType())) {
            return false; // a timer, or the way out of a step that already ran
        }
        if (element instanceof UserTask userTask) {
            return userTask.getTaskListeners()
                           .stream()
                           .anyMatch(listener -> BaseTaskListener.EVENTNAME_CREATE.equals(listener.getEvent())
                                   && SCRIPT_LISTENER.equals(listener.getImplementation()));
        }
        if (!(element instanceof ServiceTask serviceTask)) {
            return false;
        }
        // The engine runs the items of a multi-instance class step past the behaviour that takes the mark.
        return ImplementationType.IMPLEMENTATION_TYPE_DELEGATEEXPRESSION.equals(serviceTask.getImplementationType())
                || ImplementationType.IMPLEMENTATION_TYPE_CLASS.equals(serviceTask.getImplementationType())
                        && !serviceTask.hasMultiInstanceLoopCharacteristics();
    }

    /**
     * Marks the step of a failed job to be passed over.
     *
     * @param execution the execution of the job
     */
    public static void mark(DelegateExecution execution) {
        clear(execution);
        execution.setVariableLocal(DIRIGIBLE_BPM_INTERNAL_SKIP_STEP, MARKED);
    }

    /**
     * Removes every mark the step of a failed job could read: its own, and those earlier versions left
     * on the process instance.
     *
     * @param execution the execution of the job
     */
    public static void clear(DelegateExecution execution) {
        for (DelegateExecution scope = execution; scope != null; scope = scope.getParent()) {
            scope.removeVariableLocal(DIRIGIBLE_BPM_INTERNAL_SKIP_STEP);
        }
    }

    /**
     * Takes the mark of the step about to run.
     *
     * @param execution the execution of the step
     * @return true when the step is to be passed over
     */
    static boolean take(DelegateExecution execution) {
        boolean marked = MARKED.equals(execution.getVariableLocal(DIRIGIBLE_BPM_INTERNAL_SKIP_STEP));
        if (marked) {
            execution.removeVariableLocal(DIRIGIBLE_BPM_INTERNAL_SKIP_STEP);
        }
        return marked;
    }
}
