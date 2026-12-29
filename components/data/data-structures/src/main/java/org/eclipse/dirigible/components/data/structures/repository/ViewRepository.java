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
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * The Interface ViewRepository.
 */
@Repository("viewRepository")
public interface ViewRepository extends ArtefactRepository<View, Long> {

    /**
     * Sets the running to all.
     *
     * @param running the new running to all
     */
    @Override
    @Modifying
    @Transactional
    @Query(value = "UPDATE View SET running = :running")
    void setRunningToAll(@Param("running") boolean running);

    /**
     * Whether another artefact is a view of that name its file declares.
     *
     * @param name the name, in any case
     * @param key the key of the artefact that does not count
     * @return true, if there is one
     */
    boolean existsByNameIgnoreCaseAndKeyNotAndRetiredFromIsNull(String name, String key);

    /**
     * The views of a file that wait to be dropped from a data source and belong to no schema.
     *
     * @param location the location of the file
     * @param dataSource the name of the data source
     * @return the views
     */
    List<View> findByLocationAndRetiredFromAndSchemaReferenceIsNull(String location, String dataSource);

    /**
     * The views of exactly that name their files declare.
     *
     * @param name the name
     * @return the views
     */
    List<View> findByNameAndRetiredFromIsNull(String name);
}
