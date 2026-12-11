/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.database.sql.dialects.h2;

import java.util.Arrays;
import java.util.stream.Stream;

import org.eclipse.dirigible.database.sql.DataType;
import org.eclipse.dirigible.database.sql.ISqlDialect;
import org.eclipse.dirigible.database.sql.builders.table.CreateTableBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The Class H2CreateTableBuilder.
 */
public class H2CreateTableBuilder extends CreateTableBuilder<H2CreateTableBuilder> {

    /** The Constant logger. */
    private static final Logger logger = LoggerFactory.getLogger(H2CreateTableBuilder.class);

    /**
     * Instantiates a new h 2 create table builder.
     *
     * @param dialect the dialect
     * @param table the table
     */
    public H2CreateTableBuilder(ISqlDialect dialect, String table) {
        super(dialect, table);
    }

    /**
     * Column.
     *
     * @param name the name
     * @param type the type
     * @param isPrimaryKey the is primary key
     * @param isNullable the is nullable
     * @param isUnique the is unique
     * @param isAutoincrement the is autoincrement
     * @param autoincrementStart the first value an autoincrement column generates, or null for the
     *        database's default start
     * @param isIdentity the is identity
     * @param isFuzzyIndexEnabled the is fuzzy index enabled
     * @param args the args
     * @return the h 2 create table builder
     */
    @Override
    public H2CreateTableBuilder column(String name, DataType type, Boolean isPrimaryKey, Boolean isNullable, Boolean isUnique,
            Boolean isAutoincrement, Long autoincrementStart, Boolean isIdentity, Boolean isFuzzyIndexEnabled, String... args) {
        if (logger.isTraceEnabled()) {
            logger.trace("column: " + name + ", type: " + (type != null ? type.name() : null) + ", isPrimaryKey: " + isPrimaryKey
                    + ", isNullable: " + isNullable + ", isUnique: " + isUnique + ", isIdentity: " + isIdentity + ", args: "
                    + Arrays.toString(args));
        }
        String[] definition;
        if (isIdentity) {
            definition = new String[] {name};
        } else {
            definition = new String[] {name, getDialect().getDataTypeName(type)};
        }
        String[] column;
        if (isIdentity) {
            column = Stream.of(definition, args, new String[] {getDialect().getIdentityArgument()})
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        } else {
            column = Stream.of(definition, args)
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        }
        if (!isNullable) {
            column = Stream.of(column, new String[] {getDialect().getNotNullArgument()})
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        }

        if (isAutoincrement) {
            column = Stream.of(column, new String[] {autoincrementArgument(autoincrementStart)})
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        }

        if (isPrimaryKey) {
            column = Stream.of(column, new String[] {getDialect().getPrimaryKeyArgument()})
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        }
        if (isUnique && !isPrimaryKey) {
            column = Stream.of(column, new String[] {getDialect().getUniqueArgument()})
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        }
        if (isFuzzyIndexEnabled) {
            column = Stream.of(column, new String[] {getDialect().getFuzzySearchIndex()})
                           .flatMap(Stream::of)
                           .toArray(String[]::new);
        }

        this.columns.add(column);
        return this;
    }

}
