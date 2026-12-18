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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.flowable.engine.ProcessEngine;
import org.flowable.engine.impl.cfg.StandaloneInMemProcessEngineConfiguration;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.variable.api.history.HistoricVariableInstance;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * A collection variable of any length is kept by a real engine, in the running instance and in its
 * history. The text column of a variable takes 4000 characters, and the schema export keeps the
 * tables of a schema in one such variable: with the system database's table names it once passed
 * that length, and the export failed on the insert of the variable.
 */
class SimpleCollectionVariableTypeEngineTest {

    private static final String PROCESS_XML =
            """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:flowable="http://flowable.org/bpmn" targetNamespace="http://www.flowable.org/processdef">
                      <process id="export" name="Export" isExecutable="true">
                        <startEvent id="start"></startEvent>
                        <userTask id="wait" name="Wait" flowable:assignee="admin"></userTask>
                        <endEvent id="end"></endEvent>
                        <sequenceFlow id="flow_start_wait" sourceRef="start" targetRef="wait"></sequenceFlow>
                        <sequenceFlow id="flow_wait_end" sourceRef="wait" targetRef="end"></sequenceFlow>
                      </process>
                    </definitions>
                    """;

    private static final String VARIABLE = "exportTopology";

    private static ProcessEngine engine;

    @BeforeAll
    static void startEngine() {
        StandaloneInMemProcessEngineConfiguration configuration = new StandaloneInMemProcessEngineConfiguration();
        configuration.setJdbcUrl("jdbc:h2:mem:simple-collection-variable-test;DB_CLOSE_DELAY=-1");
        configuration.setCustomPreVariableTypes(List.of(new SimpleCollectionVariableType()));
        engine = configuration.buildProcessEngine();
        engine.getRepositoryService()
              .createDeployment()
              .addString("export.bpmn20.xml", PROCESS_XML)
              .deploy();
    }

    @AfterAll
    static void stopEngine() {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    void aCollectionLongerThanTheTextColumnIsKeptWhole() {
        List<String> tables = tables(400);
        assertTrue(GsonHelper.toJson(tables)
                             .length() > SimpleCollectionVariableType.MAX_TEXT_LENGTH);

        assertKept(tables);
    }

    @Test
    void aShortCollectionIsKeptAsBefore() {
        assertKept(tables(3));
    }

    @Test
    void aVariableMayGrowPastTheTextColumnAndShrinkAgain() {
        ProcessInstance instance = engine.getRuntimeService()
                                         .startProcessInstanceByKey("export");
        String id = instance.getId();

        for (List<String> tables : List.of(tables(3), tables(400), tables(2))) {
            engine.getRuntimeService()
                  .setVariable(id, VARIABLE, tables);

            assertEquals(tables, engine.getRuntimeService()
                                       .getVariable(id, VARIABLE));
            assertEquals(tables, historic(id).getValue());
        }
    }

    private static void assertKept(List<String> tables) {
        ProcessInstance instance = engine.getRuntimeService()
                                         .startProcessInstanceByKey("export");
        String id = instance.getId();
        engine.getRuntimeService()
              .setVariable(id, VARIABLE, tables);

        assertEquals(tables, engine.getRuntimeService()
                                   .getVariable(id, VARIABLE));
        assertEquals(SimpleCollectionVariableType.TYPE_NAME, historic(id).getVariableTypeName());

        // and after the instance has ended, when only the history has it
        engine.getTaskService()
              .complete(engine.getTaskService()
                              .createTaskQuery()
                              .processInstanceId(id)
                              .singleResult()
                              .getId());
        assertEquals(tables, historic(id).getValue());
    }

    private static HistoricVariableInstance historic(String processInstanceId) {
        return engine.getHistoryService()
                     .createHistoricVariableInstanceQuery()
                     .processInstanceId(processInstanceId)
                     .variableName(VARIABLE)
                     .singleResult();
    }

    private static List<String> tables(int count) {
        return new ArrayList<>(IntStream.range(0, count)
                                        .mapToObj(index -> "DIRIGIBLE_TABLE_" + index)
                                        .toList());
    }
}
