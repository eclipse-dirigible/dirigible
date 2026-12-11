/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.dirigible.components.engine.template.velocity.VelocityGenerationEngine;

/**
 * Renders the {@code .schema} a Generate writes for a model: the parameters are processed by
 * {@link ModelParameterProcessor} exactly as in the generation pipeline, then the real
 * {@code application.schema.template} the schema module ships is rendered by the Velocity engine.
 * It lives in the processor's package because the processor is package-private.
 */
public final class SchemaTemplateRendering {

    private static final String SCHEMA = "/template-application-schema/data/application.schema.template";

    private static final String ENTITY = "/template-application-dao-java/data/Entity.java.template";

    private SchemaTemplateRendering() {}

    /**
     * Render the schema of one model.
     *
     * @param model the {@code model} object of a {@code .model} file (the one holding {@code entities})
     * @param genFolder the generation folder
     * @return the rendered {@code .schema} JSON
     * @throws IOException when the template cannot be read or rendered
     */
    public static String render(Map<String, Object> model, String genFolder) throws IOException {
        Map<String, Object> parameters = new LinkedHashMap<>(Map.of("genFolderName", genFolder, "tablePrefix", ""));
        ModelParameterProcessor.process(model, parameters);
        parameters.put("models", model.get("entities"));
        return new String(new VelocityGenerationEngine().generate(parameters, SCHEMA, read(SCHEMA)), UTF_8);
    }

    /**
     * Render the Java entity class the DAO template generates for one entity of a model, its parameters
     * processed as for the schema.
     *
     * @param model the {@code model} object of a {@code .model} file (the one holding {@code entities})
     * @param genFolder the generation folder
     * @param entity the entity, one of the model's {@code entities}
     * @return the rendered {@code <Entity>Entity.java}
     * @throws IOException when the template cannot be read or rendered
     */
    public static String renderEntity(Map<String, Object> model, String genFolder, Map<String, Object> entity) throws IOException {
        Map<String, Object> parameters = new LinkedHashMap<>(Map.of("genFolderName", genFolder, "tablePrefix", ""));
        ModelParameterProcessor.process(model, parameters);
        parameters.putAll(entity);
        return new String(new VelocityGenerationEngine().generate(parameters, ENTITY, read(ENTITY)), UTF_8);
    }

    private static byte[] read(String template) throws IOException {
        try (InputStream in = SchemaTemplateRendering.class.getResourceAsStream("/META-INF/dirigible" + template)) {
            if (in == null) {
                throw new IOException("Template [" + template + "] is not on the test classpath");
            }
            return in.readAllBytes();
        }
    }
}
