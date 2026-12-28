/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.repository;

import org.eclipse.dirigible.components.base.artefact.ArtefactRepository;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Interface TableRepository.
 */
@Repository("tableRepository")
public interface TableRepository extends ArtefactRepository<Table, Long> {

    /**
     * Sets the running to all.
     *
     * @param running the new running to all
     */
    @Override
    @Modifying
    @Transactional
    @Query(value = "UPDATE Table SET running = :running")
    void setRunningToAll(@Param("running") boolean running);

    /**
     * Whether another artefact is a table of that name.
     *
     * @param name the name, in any case
     * @param key the key of the artefact that does not count
     * @return true, if there is one
     */
    boolean existsByNameIgnoreCaseAndKeyNot(String name, String key);
}
