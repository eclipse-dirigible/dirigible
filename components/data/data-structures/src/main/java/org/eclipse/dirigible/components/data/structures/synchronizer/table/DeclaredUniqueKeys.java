/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.synchronizer.table;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.dirigible.components.data.structures.domain.Table;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraintUnique;
import org.eclipse.dirigible.components.data.structures.domain.TableConstraints;
import org.eclipse.dirigible.components.data.structures.domain.TableIndex;

/**
 * The unique keys a table declares besides its unique columns (#9761): the entries of
 * {@code constraints.uniqueIndexes}, and the entries of {@code indexes} with {@code unique: true},
 * which say the same thing. Whoever creates, adds, drops or skips a declared key reads them here,
 * so both spellings follow the same rules.
 */
final class DeclaredUniqueKeys {

    private DeclaredUniqueKeys() {}

    /**
     * The declared keys, the ones of {@code constraints.uniqueIndexes} first. A unique entry of
     * {@code indexes} over the columns of a key already listed, in any order, is that key and is left
     * out, as is one that names no columns.
     *
     * @param tableModel the model
     * @return the keys, in the declared order
     */
    static List<TableConstraintUnique> of(Table tableModel) {
        List<TableConstraintUnique> keys = new ArrayList<>();
        TableConstraints constraints = tableModel.getConstraints();
        if (constraints != null && constraints.getUniqueIndexes() != null) {
            keys.addAll(constraints.getUniqueIndexes());
        }
        if (tableModel.getIndexes() == null) {
            return keys;
        }
        Set<Set<String>> declared = new HashSet<>();
        for (TableConstraintUnique key : keys) {
            if (key.getColumns() != null) {
                declared.add(columnSet(key.getColumns()));
            }
        }
        for (TableIndex index : tableModel.getIndexes()) {
            if (!index.isUnique() || index.getColumns() == null || index.getColumns().length == 0
                    || !declared.add(columnSet(index.getColumns()))) {
                continue;
            }
            TableConstraintUnique key = new TableConstraintUnique();
            key.setName(index.getName());
            key.setColumns(index.getColumns());
            keys.add(key);
        }
        return keys;
    }

    private static Set<String> columnSet(String[] columns) {
        return new HashSet<>(TableIndexes.canonical(columns));
    }

}
