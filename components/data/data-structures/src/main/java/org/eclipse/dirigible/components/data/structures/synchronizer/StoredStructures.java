/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer;

import java.util.Collection;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.eclipse.dirigible.components.data.structures.domain.Schema;
import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableColumn;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintCheck;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintForeignKey;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraints;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;
import org.eclipse.dirigible.components.data.structures.domain.View;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Compares a stored structure with its file, part by part, by name: the releases before #9860 kept
 * the rows of a dropped or renamed column, and a retry or a new tenant would have added it to the
 * database again.
 */
final class StoredStructures {

    private static final Logger logger = LoggerFactory.getLogger(StoredStructures.class);

    private StoredStructures() {}

    /** How often the rows are read and stored again when another instance changes them meanwhile. */
    private static final int ATTEMPTS = 3;

    /**
     * Reads the stored rows and stores what the file declares in their place. Two instances starting on
     * one database do so at the same time, and the statements of the slower one find rows the other has
     * removed (#9860): it reads them again, and finds nothing left to do.
     *
     * @param location the file
     * @param work reads the rows it changes itself, so it can be repeated
     * @return what the work returned
     * @throws RuntimeException the last failure, when every attempt failed
     */
    static <T> T store(String location, Supplier<T> work) {
        for (int attempt = 1;; attempt++) {
            try {
                return work.get();
            } catch (RuntimeException e) {
                if (attempt == ATTEMPTS) {
                    throw e;
                }
                logger.warn("What is stored of [{}] changed while it was brought in line with the file, hence it is read again", location,
                        e);
            }
        }
    }

    /**
     * Whether the stored schema has the tables, their parts and the views its file declares, and no
     * other. A view that waits to be dropped is not a declared one: an earlier release that does not
     * know the mark stores the view as declared again and leaves the mark.
     */
    static boolean match(Schema stored, Schema declared) {
        return match(stored.getTables(), declared.getTables(), Table::getName) //
                && match(stored.getViews(), declared.getViews(), View::getName) //
                && stored.getViews()
                         .stream()
                         .allMatch(view -> view.getRetiredFrom() == null) //
                && stored.getTables()
                         .stream()
                         .allMatch(table -> match(table, declared.findTable(table.getName())));
    }

    /**
     * Whether the stored table has the columns, indexes and constraints its file declares, and no
     * other.
     */
    static boolean match(Table stored, Table declared) {
        return match(stored.getColumns(), declared.getColumns(), TableColumn::getName)
                && match(stored.getIndexes(), declared.getIndexes(), TableIndex::getName)
                && match(stored.getConstraints(), declared.getConstraints());
    }

    /** Gives an artefact read from its file the state of the stored one it replaces. */
    static void carryState(Artefact stored, Artefact declared) {
        declared.setLifecycle(stored.getLifecycle());
        declared.setPhase(stored.getPhase());
        declared.setError(stored.getError());
        declared.setRunning(stored.getRunning());
        declared.setCreatedAt(stored.getCreatedAt());
        declared.setCreatedBy(stored.getCreatedBy());
    }

    private static boolean match(TableConstraints stored, TableConstraints declared) {
        if (stored == null || declared == null) {
            return stored == declared;
        }
        return match(stored.getUniqueIndexes(), declared.getUniqueIndexes(), TableConstraintUnique::getName)
                && match(stored.getChecks(), declared.getChecks(), TableConstraintCheck::getName)
                && match(stored.getForeignKeys(), declared.getForeignKeys(), TableConstraintForeignKey::getName)
                && Objects.isNull(stored.getPrimaryKey()) == Objects.isNull(declared.getPrimaryKey());
    }

    private static <T> boolean match(Collection<T> stored, Collection<T> declared, Function<T, String> name) {
        return names(stored, name).equals(names(declared, name));
    }

    private static <T> Set<String> names(Collection<T> parts, Function<T, String> name) {
        return parts == null ? Set.of()
                : parts.stream()
                       .map(name)
                       .collect(Collectors.toSet());
    }

}
