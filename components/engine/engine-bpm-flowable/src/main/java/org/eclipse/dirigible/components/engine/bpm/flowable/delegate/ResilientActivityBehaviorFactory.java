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

import java.util.List;
import java.util.Map;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.flowable.bpmn.model.EndEvent;
import org.flowable.bpmn.model.ErrorEventDefinition;
import org.flowable.bpmn.model.IOParameter;
import org.flowable.bpmn.model.ScriptTask;
import org.flowable.bpmn.model.ServiceTask;
import org.flowable.bpmn.model.StartEvent;
import org.flowable.common.engine.api.FlowableException;
import org.flowable.common.engine.api.delegate.Expression;
import org.flowable.common.engine.impl.scripting.ScriptingEngines;
import org.flowable.common.engine.impl.el.VariableContainerWrapper;
import org.flowable.engine.delegate.BpmnError;
import org.flowable.engine.delegate.DelegateExecution;
import org.flowable.engine.impl.bpmn.behavior.ErrorEndEventActivityBehavior;
import org.flowable.engine.impl.bpmn.behavior.EventSubProcessErrorStartEventActivityBehavior;
import org.flowable.engine.impl.bpmn.behavior.ScriptTaskActivityBehavior;
import org.flowable.engine.impl.bpmn.behavior.ServiceTaskDelegateExpressionActivityBehavior;
import org.flowable.engine.impl.bpmn.behavior.ServiceTaskExpressionActivityBehavior;
import org.flowable.engine.impl.bpmn.helper.ClassDelegateFactory;
import org.flowable.engine.impl.bpmn.parser.factory.DefaultActivityBehaviorFactory;
import org.flowable.engine.impl.persistence.entity.ExecutionEntity;
import org.flowable.engine.impl.util.CommandContextUtil;
import org.flowable.engine.impl.util.IOParameterUtil;

/**
 * The behaviour factory the engine is configured with, so the intent DSL's {@code onError} error
 * routing has its conversion hook on <em>both</em> service-task paths: the {@code flowable:class}
 * one through the {@link ClassDelegateFactory} this is constructed with (which yields
 * {@link ResilientClassDelegate}s), and the {@code flowable:delegateExpression} one through the
 * override below (which yields {@link ResilientServiceTaskDelegateExpressionActivityBehavior}s).
 *
 * <p>
 * Flowable exposes no {@code ClassDelegateFactory} analogue for the delegate-expression path, so
 * the hook has to be the overridable factory method itself. The construction mirrors the
 * superclass's own exactly - only the behaviour type differs - and {@code expressionManager} is the
 * inherited field the engine's {@code initBehaviorFactory} injects into this instance after
 * configuration.
 *
 * <p>
 * Both {@code ${JavaTask}} and {@code ${JSTask}} therefore run through the conversion. That is
 * wider than the DSL currently allows anyone to ask for, and deliberately harmless: the conversion
 * fires only on a task carrying a boundary event catching {@code INTENT_STEP_FAILED}, which nothing
 * but the intent BPMN generator emits, and which shapes may declare an {@code onError:} at all is
 * decided by the intent parser.
 *
 * <p>
 * The service, script and error end event behaviours also give their errors to
 * {@link HandlerErrorPropagation} where the engine's search for the catching event goes wrong, as
 * for an error event subprocess that raises the error it handles (#9901).
 */
public class ResilientActivityBehaviorFactory extends DefaultActivityBehaviorFactory {

    public ResilientActivityBehaviorFactory(ClassDelegateFactory classDelegateFactory) {
        super(classDelegateFactory);
    }

    @Override
    public ServiceTaskDelegateExpressionActivityBehavior createServiceTaskDelegateExpressionActivityBehavior(ServiceTask serviceTask) {
        Expression delegateExpression = expressionManager.createExpression(serviceTask.getImplementation());
        return new ResilientServiceTaskDelegateExpressionActivityBehavior(serviceTask.getId(), delegateExpression,
                getSkipExpressionFromServiceTask(serviceTask), createFieldDeclarations(serviceTask.getFieldExtensions()),
                serviceTask.getMapExceptions(), serviceTask.isTriggerable());
    }

    @Override
    public ServiceTaskExpressionActivityBehavior createServiceTaskExpressionActivityBehavior(ServiceTask serviceTask) {
        Expression expression = expressionManager.createExpression(serviceTask.getImplementation());
        return new HandlerAwareExpressionBehavior(serviceTask, expression, getSkipExpressionFromServiceTask(serviceTask));
    }

    @Override
    public ScriptTaskActivityBehavior createScriptTaskActivityBehavior(ScriptTask scriptTask) {
        String language = scriptTask.getScriptFormat() == null ? ScriptingEngines.DEFAULT_SCRIPTING_LANGUAGE : scriptTask.getScriptFormat();
        return new HandlerAwareScriptBehavior(scriptTask, language);
    }

    @Override
    public ErrorEndEventActivityBehavior createErrorEndEventActivityBehavior(EndEvent endEvent, ErrorEventDefinition errorEventDefinition) {
        return new HandlerAwareErrorEndBehavior(errorEventDefinition.getErrorCode(), endEvent.getOutParameters());
    }

    @Override
    public EventSubProcessErrorStartEventActivityBehavior createEventSubProcessErrorStartEventActivityBehavior(StartEvent startEvent) {
        return new ErrorHandlerStartBehavior();
    }

    /** A {@code flowable:expression} service task. */
    private static final class HandlerAwareExpressionBehavior extends ServiceTaskExpressionActivityBehavior {

        private static final long serialVersionUID = 1L;

        HandlerAwareExpressionBehavior(ServiceTask serviceTask, Expression expression, Expression skipExpression) {
            super(serviceTask, expression, skipExpression);
        }

        @Override
        protected void handleException(Throwable failure, DelegateExecution execution) {
            if (!HandlerErrorPropagation.isNeeded(execution) || !HandlerErrorPropagation.raiseFrom(failure, execution, mapExceptions)) {
                super.handleException(failure, execution);
            }
        }
    }

    /** A script task. */
    private static final class HandlerAwareScriptBehavior extends ScriptTaskActivityBehavior {

        private static final long serialVersionUID = 1L;

        HandlerAwareScriptBehavior(ScriptTask task, String language) {
            super(task.getId(), task.getScript(), language, task.getResultVariable(), task.getSkipExpression(),
                    task.isAutoStoreVariables());
        }

        @Override
        protected void safelyExecuteScript(DelegateExecution execution) {
            if (!HandlerErrorPropagation.isNeeded(execution)) {
                super.safelyExecuteScript(execution);
                return;
            }
            try {
                executeScript(execution);
            } catch (FlowableException failure) {
                if (ExceptionUtils.getRootCause(failure) instanceof BpmnError error) {
                    HandlerErrorPropagation.raise(error, execution);
                    return;
                }
                throw failure;
            }
            leave(execution);
        }
    }

    /** An error end event. */
    private static final class HandlerAwareErrorEndBehavior extends ErrorEndEventActivityBehavior {

        private static final long serialVersionUID = 1L;

        HandlerAwareErrorEndBehavior(String errorCode, List<IOParameter> outParameters) {
            super(errorCode, outParameters);
        }

        @Override
        public void execute(DelegateExecution execution) {
            if (!HandlerErrorPropagation.isNeeded(execution)) {
                super.execute(execution);
                return;
            }
            Map<String, Object> payload =
                    IOParameterUtil.extractOutVariables(outParameters, execution, CommandContextUtil.getProcessEngineConfiguration()
                                                                                                    .getExpressionManager());
            Object message = payload.remove("errorMessage");
            BpmnError error = new BpmnError(errorCode, message == null ? null : message.toString());
            if (!payload.isEmpty()) {
                error.setAdditionalDataContainer(new VariableContainerWrapper(payload));
            }
            HandlerErrorPropagation.raise(error, execution);
        }
    }

    /**
     * The start event of an error event subprocess. The engine makes the execution of every other kind
     * of event subprocess a scope and forgets this one, so a subprocess inside it - which may have a
     * handler of its own - ran beside it, and neither ever ended.
     */
    private static final class ErrorHandlerStartBehavior extends EventSubProcessErrorStartEventActivityBehavior {

        private static final long serialVersionUID = 1L;

        @Override
        public void execute(DelegateExecution execution) {
            ((ExecutionEntity) execution).getParent()
                                         .setScope(true);
            super.execute(execution);
        }
    }
}
