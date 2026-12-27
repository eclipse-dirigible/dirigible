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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.flowable.bpmn.model.BaseElement;
import org.flowable.bpmn.model.FlowNode;
import org.flowable.bpmn.model.Process;
import org.flowable.engine.impl.bpmn.parser.BpmnParse;
import org.flowable.engine.impl.cfg.ProcessEngineConfigurationImpl;
import org.flowable.engine.parse.BpmnParseHandler;

/**
 * Corrects, while a definition is parsed, the shapes the engine would run wrongly. The engine
 * parses a definition whenever it loads one, so a definition deployed by an earlier version is
 * covered without being published again; its file and its deployment stay as they are.
 */
public final class BpmnShapeCorrections {

    private BpmnShapeCorrections() {}

    /**
     * Registers the corrections with an engine.
     *
     * @param configuration the configuration of the engine, before the engine is built
     */
    public static void register(ProcessEngineConfigurationImpl configuration) {
        configuration.setPreBpmnParseHandlers(append(configuration.getPreBpmnParseHandlers(), new ProcessCorrection()));
    }

    private static List<BpmnParseHandler> append(List<BpmnParseHandler> handlers, BpmnParseHandler handler) {
        List<BpmnParseHandler> all = handlers == null ? new ArrayList<>() : new ArrayList<>(handlers);
        all.add(handler);
        return all;
    }

    /** Runs before the engine reads the elements, some of which copy the settings changed here. */
    private static final class ProcessCorrection implements BpmnParseHandler {

        @Override
        public Collection<Class<? extends BaseElement>> getHandledTypes() {
            return Set.of(Process.class);
        }

        @Override
        public void parse(BpmnParse bpmnParse, BaseElement element) {
            Process process = (Process) element;
            if (BpmnShapes.findPartingElement(process)
                          .isPresent()) {
                process.findFlowElementsOfType(FlowNode.class, true)
                       .forEach(ProcessCorrection::runExclusive);
            }
        }

        /**
         * Two steps of one instance that end in the same moment each see the other one as still running,
         * and neither ends the instance (#9899). Exclusive steps of an instance never run at once.
         */
        private static void runExclusive(FlowNode node) {
            node.setNotExclusive(false);
            node.setAsynchronousLeaveNotExclusive(false);
        }
    }
}
