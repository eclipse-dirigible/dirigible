/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.structures.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.google.gson.annotations.Expose;
import com.google.gson.annotations.SerializedName;
import jakarta.persistence.*;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

/**
 * The Class TableColumn.
 */
@Entity
@jakarta.persistence.Table(name = "DIRIGIBLE_DATA_TABLE_COLUMNS")
public class TableColumn {

    /** The id. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "COLUMN_ID", nullable = false)
    @Expose
    private Long id;

    /** The name. */
    @Column(name = "COLUMN_NAME", columnDefinition = "VARCHAR", nullable = false, length = 255)
    @Expose
    private String name;

    /** The type. */
    @Column(name = "COLUMN_TYPE", columnDefinition = "VARCHAR", nullable = false, length = 255)
    @Expose
    private String type;

    /** The length. */
    @Column(name = "COLUMN_LENGTH", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    private String length;

    /** The nullable. */
    @Column(name = "COLUMN_NULLABLE", columnDefinition = "BOOLEAN", nullable = true)
    @Expose
    private boolean nullable;

    /** The primary key. */
    @Column(name = "COLUMN_PRIMARY_KEY", columnDefinition = "BOOLEAN", nullable = true)
    @Expose
    private boolean primaryKey;

    /** The default value. */
    @Column(name = "COLUMN_DEFAULT_VALUE", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    private String defaultValue;

    /** The scale. */
    @Column(name = "COLUMN_PRECISION", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    private String precision;

    /** The scale. */
    @Column(name = "COLUMN_SCALE", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    private String scale;

    /** The unique. */
    @Column(name = "COLUMN_UNIQUE", columnDefinition = "BOOLEAN", nullable = true)
    @Expose
    private boolean unique;
    @Column(name = "COLUMN_AUTOINCREMENT", columnDefinition = "BOOLEAN", nullable = true)
    @Expose
    @SerializedName(value = "autoincrement", alternate = {"identity"})
    private boolean autoincrement;

    /**
     * The floor of an identity column's generated values (dirigible #9275): the database's counter
     * starts there, and a seed import that writes keys of its own never moves the counter below it - so
     * the keys a seed takes from a lower range never meet one a create gets. Null for the database's
     * default start.
     */
    @Column(name = "COLUMN_IDENTITY_START", nullable = true)
    @Expose
    private Long identityStart;

    /**
     * The name this column had before (#7635): a live column of that name is renamed to this one, with
     * its data, instead of this one being added beside it and that one left undeclared.
     */
    @Column(name = "COLUMN_RENAMED_FROM", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    private String renamedFrom;

    /** The table. */
    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "TABLE_ID", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    @JsonIgnore
    private Table table;

    /**
     * Instantiates a new table column.
     *
     * @param name the name
     * @param type the type
     * @param length the length
     * @param table the table
     */
    public TableColumn(String name, String type, String length, Table table) {
        this(name, type, length, true, false, null, "0", "0", false, table);
    }

    /**
     * Instantiates a new table column.
     *
     * @param name the name
     * @param type the type
     * @param length the length
     * @param nullable the nullable
     * @param primaryKey the primary key
     * @param defaultValue the default value
     * @param precision the precision
     * @param scale the scale
     * @param unique the unique
     * @param table the table
     */
    public TableColumn(String name, String type, String length, boolean nullable, boolean primaryKey, String defaultValue, String precision,
            String scale, boolean unique, Table table) {
        this(name, type, length, nullable, primaryKey, defaultValue, precision, scale, unique, false, table);
    }

    public TableColumn(String name, String type, String length, boolean nullable, boolean primaryKey, String defaultValue, String precision,
            String scale, boolean unique, boolean autoincrement, Table table) {
        super();
        this.name = name;
        this.type = type;
        this.length = length;
        this.nullable = nullable;
        this.primaryKey = primaryKey;
        this.defaultValue = defaultValue;
        this.precision = precision;
        this.scale = scale;
        this.unique = unique;
        this.autoincrement = autoincrement;
        this.table = table;
        this.table.getColumns()
                  .add(this);
    }

    /**
     * Instantiates a new table column.
     *
     * @param name the name
     * @param type the type
     * @param length the length
     * @param nullable the nullable
     * @param primaryKey the primary key
     * @param table the table
     */
    public TableColumn(String name, String type, String length, boolean nullable, boolean primaryKey, Table table) {
        this(name, type, length, nullable, primaryKey, null, "0", "0", false, table);
    }

    /**
     * Instantiates a new table column.
     */
    public TableColumn() {
        super();
    }

    public boolean isAutoincrement() {
        return autoincrement;
    }

    public void setAutoincrement(boolean autoincrement) {
        this.autoincrement = autoincrement;
    }

    /**
     * Gets the id.
     *
     * @return the id
     */
    public Long getId() {
        return id;
    }

    /**
     * Sets the id.
     *
     * @param id the id to set
     */
    public void setId(Long id) {
        this.id = id;
    }

    /**
     * Gets the name.
     *
     * @return the name
     */
    public String getName() {
        return name;
    }

    /**
     * Sets the name.
     *
     * @param name the name to set
     */
    public void setName(String name) {
        this.name = name;
    }

    /**
     * Gets the type.
     *
     * @return the type
     */
    public String getType() {
        return type;
    }

    /**
     * Sets the type.
     *
     * @param type the type to set
     */
    public void setType(String type) {
        this.type = type;
    }

    /**
     * Gets the length.
     *
     * @return the length
     */
    public String getLength() {
        return length;
    }

    /**
     * Sets the length.
     *
     * @param length the length to set
     */
    public void setLength(String length) {
        this.length = length;
    }

    /**
     * Checks if is nullable.
     *
     * @return the nullable
     */
    public boolean isNullable() {
        return nullable;
    }

    /**
     * Sets the nullable.
     *
     * @param nullable the nullable to set
     */
    public void setNullable(boolean nullable) {
        this.nullable = nullable;
    }

    /**
     * Checks if is primary key.
     *
     * @return the primaryKey
     */
    public boolean isPrimaryKey() {
        return primaryKey;
    }

    /**
     * Sets the primary key.
     *
     * @param primaryKey the primaryKey to set
     */
    public void setPrimaryKey(boolean primaryKey) {
        this.primaryKey = primaryKey;
    }

    /**
     * Gets the default value.
     *
     * @return the defaultValue
     */
    public String getDefaultValue() {
        return defaultValue;
    }

    /**
     * Sets the default value.
     *
     * @param defaultValue the defaultValue to set
     */
    public void setDefaultValue(String defaultValue) {
        this.defaultValue = defaultValue;
    }

    /**
     * Gets the precision.
     *
     * @return the precision
     */
    public String getPrecision() {
        return precision;
    }

    /**
     * Sets the precision.
     *
     * @param precision the new precision
     */
    public void setPrecision(String precision) {
        this.precision = precision;
    }

    /**
     * Gets the scale.
     *
     * @return the scale
     */
    public String getScale() {
        return scale;
    }

    /**
     * Sets the scale.
     *
     * @param scale the scale to set
     */
    public void setScale(String scale) {
        this.scale = scale;
    }

    /**
     * Checks if is unique.
     *
     * @return the unique
     */
    public boolean isUnique() {
        return unique;
    }

    /**
     * Sets the unique.
     *
     * @param unique the unique to set
     */
    public void setUnique(boolean unique) {
        this.unique = unique;
    }

    /**
     * Gets the table.
     *
     * @return the table
     */
    public Table getTable() {
        return table;
    }

    /**
     * Sets the table.
     *
     * @param table the table to set
     */
    public void setTable(Table table) {
        this.table = table;
    }

    /**
     * To string.
     *
     * @return the string
     */
    /**
     * Gets the name this column had before.
     *
     * @return the former name, or null when the column was not renamed
     */
    public String getRenamedFrom() {
        return renamedFrom;
    }

    /**
     * Gets the floor of the identity column's generated values.
     *
     * @return the floor, or null for the database's default start
     */
    public Long getIdentityStart() {
        return identityStart;
    }

    /**
     * Sets the floor of the identity column's generated values.
     *
     * @param identityStart the floor, or null for the database's default start
     */
    public void setIdentityStart(Long identityStart) {
        this.identityStart = identityStart;
    }

    /**
     * Sets the name this column had before.
     *
     * @param renamedFrom the former name
     */
    public void setRenamedFrom(String renamedFrom) {
        this.renamedFrom = renamedFrom;
    }

    @Override
    public String toString() {
        return "TableColumn [id=" + id + ", name=" + name + ", type=" + type + ", length=" + length + ", nullable=" + nullable
                + ", primaryKey=" + primaryKey + ", defaultValue=" + defaultValue + ", precision=" + precision + ", scale=" + scale
                + ", unique=" + unique + ", autoincrement=" + autoincrement + ", identityStart=" + identityStart + ", renamedFrom="
                + renamedFrom + ", table=" + (null == table ? null : table.getName()) + "]";
    }

}
