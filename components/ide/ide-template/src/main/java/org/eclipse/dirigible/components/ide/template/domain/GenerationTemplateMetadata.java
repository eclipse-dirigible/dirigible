/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.domain;

import java.util.List;

/**
 * The Generation Template Metadata serialization object.
 */
public class GenerationTemplateMetadata {

    /** The id. */
    private String id;

    /** The name. */
    private String name;

    /** The description. */
    private String description;

    /** The preparation of the model the sources are rendered from. */
    private String model;

    /** The sources. */
    private List<GenerationTemplateMetadataSource> sources;

    /** The parameters. */
    private List<GenerationTemplateMetadataParameter> parameters;

    /**
     * Gets the id.
     *
     * @return the id
     */
    public String getId() {
        return id;
    }

    /**
     * Sets the id.
     *
     * @param id the new id
     */
    public void setId(String id) {
        this.id = id;
    }

    /**
     * Gets the name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Sets the name.
     *
     * @param name the new name
     */
    public void setName(String name) {
        this.name = name;
    }

    /**
     * Gets the description.
     *
     * @return the description
     */
    public String getDescription() {
        return description;
    }

    /**
     * Sets the description.
     *
     * @param description the new description
     */
    public void setDescription(String description) {
        this.description = description;
    }

    /**
     * Gets the preparation of the model the sources are rendered from, for a template that generates
     * from a model file.
     *
     * @return the preparation's name, or null when the descriptor declares none
     */
    public String getModel() {
        return model;
    }

    /**
     * Sets the preparation of the model the sources are rendered from.
     *
     * @param model the preparation's name
     */
    public void setModel(String model) {
        this.model = model;
    }

    /**
     * Gets the sources.
     *
     * @return the sources
     */
    public List<GenerationTemplateMetadataSource> getSources() {
        return sources;
    }

    /**
     * Sets the sources.
     *
     * @param sources the new sources
     */
    public void setSources(List<GenerationTemplateMetadataSource> sources) {
        this.sources = sources;
    }

    /**
     * Gets the parameters.
     *
     * @return the parameters
     */
    public List<GenerationTemplateMetadataParameter> getParameters() {
        return parameters;
    }

    /**
     * Sets the parameters.
     *
     * @param parameters the new parameters
     */
    public void setParameters(List<GenerationTemplateMetadataParameter> parameters) {
        this.parameters = parameters;
    }

}
