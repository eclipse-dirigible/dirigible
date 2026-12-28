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
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.repository.TableRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Processing the Tables Service incoming requests.
 */
@Service
@Transactional
public class TableService extends BaseArtefactService<Table, Long> {

    private final TableRepository repository;

    /**
     * Instantiates a new table service.
     *
     * @param repository the repository
     */
    public TableService(TableRepository repository) {
        super(repository);
        this.repository = repository;
    }

    /**
     * Whether another file, or the same one under another key, declares a table of that name. The case
     * does not count: some databases do not tell such tables apart.
     *
     * @param table the table that is no longer declared
     * @return true, if the table in the database is another artefact's
     */
    public boolean isDeclaredElsewhere(Table table) {
        return repository.existsByNameIgnoreCaseAndKeyNot(table.getName(), table.getKey());
    }

}
