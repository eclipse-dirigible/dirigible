/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.bpm.flowable.synchronizer;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.common.engine.impl.util.io.InputStreamSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Reads the content of a process definition file without deploying it. */
final class BpmnModels {

    private static final Logger logger = LoggerFactory.getLogger(BpmnModels.class);

    private BpmnModels() {}

    /**
     * Reads a definition.
     *
     * @param location the location of the definition
     * @param content the BPMN XML
     * @return the model, empty when the content cannot be read - the deployment reports that
     */
    static Optional<BpmnModel> read(String location, String content) {
        try {
            return Optional.of(new BpmnXMLConverter().convertToBpmnModel(
                    new InputStreamSource(new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))), false, true));
        } catch (RuntimeException ex) {
            logger.debug("BPMN [{}] could not be read", location, ex);
            return Optional.empty();
        }
    }
}
