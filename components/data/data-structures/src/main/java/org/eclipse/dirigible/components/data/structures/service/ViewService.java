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

}
