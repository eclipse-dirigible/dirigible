/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages.template;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import org.eclipse.dirigible.repository.api.IEntityInformation;
import org.eclipse.dirigible.repository.api.IRepository;
import org.eclipse.dirigible.repository.api.IRepositoryStructure;
import org.eclipse.dirigible.repository.api.IResource;

/** Reads page files from the published content of the registry. */
final class RegistryTemplateSource implements TemplateSource {

    private final IRepository repository;

    /**
     * Creates the source.
     *
     * @param repository the repository holding the registry
     */
    RegistryTemplateSource(IRepository repository) {
        this.repository = repository;
    }

    @Override
    public Version version(String path) {
        IResource resource = resource(path);
        if (!resource.exists()) {
            return null;
        }
        IEntityInformation information = resource.getInformation();
        Date modified = information.getModifiedAt();
        Long size = information.getSize();
        return new Version(modified == null ? 0 : modified.getTime(), size == null ? 0 : size);
    }

    @Override
    public String read(String path) {
        IResource resource = resource(path);
        if (!resource.exists()) {
            return null;
        }
        byte[] content = resource.getContent();
        return content == null ? "" : new String(content, StandardCharsets.UTF_8);
    }

    private IResource resource(String path) {
        return repository.getResource(IRepositoryStructure.PATH_REGISTRY_PUBLIC + path);
    }
}
