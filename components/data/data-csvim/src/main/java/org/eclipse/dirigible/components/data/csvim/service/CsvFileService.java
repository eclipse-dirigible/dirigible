/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.service;

import java.util.Collection;

import org.eclipse.dirigible.components.base.artefact.BaseArtefactService;
import org.eclipse.dirigible.components.data.csvim.domain.CsvFile;
import org.eclipse.dirigible.components.data.csvim.repository.CsvFileRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Class ExtensionsCoreService.
 */
@Service
@Transactional
public class CsvFileService extends BaseArtefactService<CsvFile, Long> {

    /**
     * Instantiates a new csvim service.
     *
     * @param repository the repository
     */
    public CsvFileService(CsvFileRepository repository) {
        super(repository);
    }

    /**
     * Deletes the files with the given ids, in one statement that goes past the persistence context. A
     * file is not deleted through its entity: its csvim holds it in a collection that cascades, and a
     * flush that reaches the csvim takes the deletion back without a word.
     *
     * @param ids the ids of the files; none deletes nothing
     */
    public void deleteByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        getRepo().deleteAllByIdInBatch(ids);
    }

}
