/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.service;

import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.components.base.artefact.BaseArtefactService;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.eclipse.dirigible.components.data.structures.repository.ViewRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Processing the Views Service incoming requests.
 */
@Service
@Transactional
public class ViewService extends BaseArtefactService<View, Long> {

    /** The name of the default data source unless one is configured, which a schema may still name. */
    private static final String DEFAULT_DATA_SOURCE = "DefaultDB";

    private final ViewRepository repository;

    /**
     * Instantiates a new view service.
     *
     * @param repository the repository
     */
    public ViewService(ViewRepository repository) {
        super(repository);
        this.repository = repository;
    }

    /**
     * Whether another file, or the same one under another key, declares a view of that name. The case
     * does not count: some databases do not tell such views apart.
     *
     * @param view the view that is no longer declared
     * @return true, if the view in the database is another artefact's
     */
    public boolean isDeclaredElsewhere(View view) {
        return repository.existsByNameIgnoreCaseAndKeyNotAndRetiredFromIsNull(view.getName(), view.getKey());
    }

    /**
     * The views a schema file no longer declares, still to be dropped.
     *
     * @param location the location of the file
     * @param dataSource the name of the data source they were created in
     * @return the views
     */
    public List<View> findRetired(String location, String dataSource) {
        return repository.findByLocationAndRetiredFromAndSchemaReferenceIsNull(location, dataSource);
    }

    /**
     * Whether a file declares a view of exactly that name in a data source: a {@code .view} file's
     * views are in the default one, a {@code .schema} file's in the one the schema names.
     *
     * @param name the name of the view in the database
     * @param dataSource the name of the data source, empty or null for the default one
     * @return true, if a file declares it there
     */
    public boolean isDeclared(String name, String dataSource) {
        return repository.findByNameAndRetiredFromIsNull(name)
                         .stream()
                         .map(view -> view.getSchemaReference() == null ? null
                                 : view.getSchemaReference()
                                       .getDatasource())
                         .anyMatch(declared -> isDefault(dataSource) ? isDefault(declared) : dataSource.equals(declared));
    }

    /**
     * The default data source has its configured name, or none, or its name before it was configured.
     */
    private static boolean isDefault(String dataSource) {
        return dataSource == null || dataSource.isBlank() || DEFAULT_DATA_SOURCE.equals(dataSource)
                || DirigibleConfig.DEFAULT_DATA_SOURCE_NAME.getStringValue()
                                                           .equals(dataSource);
    }

}
