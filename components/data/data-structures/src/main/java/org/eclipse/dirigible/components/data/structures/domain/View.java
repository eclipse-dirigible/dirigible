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

import java.util.Set;
import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.google.gson.annotations.Expose;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;

/**
 * The Class View.
 */
@Entity
@jakarta.persistence.Table(name = "DIRIGIBLE_DATA_VIEWS")
public class View extends Artefact {

    /** The Constant ARTEFACT_TYPE. */
    public static final String ARTEFACT_TYPE = "view";

    /** The id. */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "VIEW_ID", nullable = false)
    private Long id;

    /** The kind. */
    @Column(name = "VIEW_KIND", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    protected String kind;

    /** The schema name. */
    @Column(name = "VIEW_SCHEMA", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @Expose
    protected String schema;

    /** The name. */
    @Column(name = "VIEW_QUERY", columnDefinition = "TEXT", nullable = false)
    @Expose
    protected String query;

    /** The schema reference. */
    @ManyToOne(fetch = FetchType.EAGER, optional = true)
    @JoinColumn(name = "SCHEMA_ID", nullable = true)
    @OnDelete(action = OnDeleteAction.CASCADE)
    @JsonIgnore
    private Schema schemaReference;

    /**
     * The data source this view is still to be dropped from, once its file no longer declares it. Null
     * while it is declared.
     */
    @Column(name = "VIEW_RETIRED_FROM", columnDefinition = "VARCHAR", nullable = true, length = 255)
    @JsonIgnore
    private String retiredFrom;


    /**
     * Instantiates a new view.
     *
     * @param location the location
     * @param name the name
     * @param description the description
     * @param dependencies the dependencies
     * @param kind the kind
     * @param schema the schema name
     * @param query the query
     */
    public View(String location, String name, String description, Set<String> dependencies, String kind, String schema, String query) {
        super(location, name, ARTEFACT_TYPE, description, dependencies);
        this.kind = kind;
        this.schema = schema;
        this.query = query;
    }

    /**
     * Instantiates a new view.
     *
     * @param viewName the view name
     */
    public View(String viewName) {
        this(viewName, viewName, null, null, "VIEW", "", "");
    }

    /**
     * Instantiates a new table.
     */
    public View() {
        super();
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
     * Marks the view as no longer declared by its file. The row is kept until the view is dropped in
     * every tenant's schema (#9857); it leaves its schema, so nothing creates the view again.
     *
     * @param dataSource the name of the data source the view was created in
     */
    public void retire(String dataSource) {
        this.retiredFrom = dataSource;
        this.schemaReference = null;
    }

    /**
     * Gets the data source the view is still to be dropped from.
     *
     * @return the name of the data source, null while the file declares the view
     */
    public String getRetiredFrom() {
        return retiredFrom;
    }

    /**
     * Gets the kind.
     *
     * @return the kind
     */
    public String getKind() {
        return kind;
    }

    /**
     * Sets the kind.
     *
     * @param kind the kind to set
     */
    public void setKind(String kind) {
        this.kind = kind;
    }

    /**
     * Gets the schema name.
     *
     * @return the schema name
     */
    public String getSchema() {
        return schema;
    }

    /**
     * Sets the schema name.
     *
     * @param schema the schema name to set
     */
    public void setSchema(String schema) {
        this.schema = schema;
    }

    /**
     * Gets the query.
     *
     * @return the query
     */
    public String getQuery() {
        return query;
    }

    /**
     * Sets the query.
     *
     * @param query the query to set
     */
    public void setQuery(String query) {
        this.query = query;
    }

    /**
     * Gets the schema reference.
     *
     * @return the schema reference
     */
    public Schema getSchemaReference() {
        return schemaReference;
    }

    /**
     * Sets the schema reference.
     *
     * @param schemaReference the new schema reference
     */
    public void setSchemaReference(Schema schemaReference) {
        this.schemaReference = schemaReference;
    }

    /**
     * To string.
     *
     * @return the string
     */
    @Override
    public String toString() {
        return "View [id=" + id + ", schemaName=" + schema + ", query=" + query + ", location=" + location + ", name=" + name + ", type="
                + type + ", description=" + description + ", key=" + key + ", dependencies=" + dependencies + ", createdBy=" + createdBy
                + ", createdAt=" + createdAt + ", updatedBy=" + updatedBy + ", updatedAt=" + updatedAt + "]";
    }

}
