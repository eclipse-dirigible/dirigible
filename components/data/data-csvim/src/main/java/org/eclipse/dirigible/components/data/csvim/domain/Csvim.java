/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.csvim.domain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.eclipse.dirigible.components.base.converters.ArrayOfStringsToCsvConverter;

import com.google.gson.annotations.Expose;

import jakarta.annotation.Nullable;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

/**
 * The Csvim Entity.
 */
@Entity
@Table(name = "DIRIGIBLE_CSVIM")
public class Csvim extends Artefact {

    /**
     * The Constant ARTEFACT_TYPE.
     */
    public static final String ARTEFACT_TYPE = "csvim";

    /**
     * The id.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "CSVIM_ID", nullable = false)
    private Long id;

    /**
     * The version.
     */
    @Column(name = "CSVIM_VERSION", columnDefinition = "VARCHAR")
    @Expose
    private String version;

    /**
     * The datasource.
     */
    @Column(name = "CSVIM_DATASOURCE", columnDefinition = "VARCHAR")
    @Expose
    private String datasource;

    /**
     * Which tenants the csvim reaches: absent for every one, {@code emptyTables} for a tenant whose
     * target tables hold no rows yet (#9323).
     */
    @Column(name = "CSVIM_IMPORT_INTO", columnDefinition = "VARCHAR")
    @Expose
    private String importInto;

    /**
     * Further tables, beyond the csvim's own, that must be empty for a csvim limited to
     * {@code emptyTables} to be imported (#9480) - the parent tables of another csvim.
     */
    @Column(name = "CSVIM_ALSO_EMPTY", columnDefinition = "VARCHAR")
    @Convert(converter = ArrayOfStringsToCsvConverter.class)
    @Expose
    private String[] alsoEmpty;

    /**
     * The csv file definitions.
     */
    @OneToMany(mappedBy = "csvim", fetch = FetchType.EAGER, cascade = CascadeType.ALL)
    @Nullable
    @Expose
    private List<CsvFile> files = new ArrayList<CsvFile>();

    /**
     * Instantiates a new csvim.
     *
     * @param id the id
     * @param version the version
     * @param files the files
     */
    public Csvim(Long id, String version, List<CsvFile> files) {
        this.id = id;
        this.version = version;
        this.files = files;
    }

    /**
     * Instantiates a new csvim.
     */
    public Csvim() {

    }

    /**
     * Gets the id.
     *
     * @return get the id of csvim
     */
    public Long getId() {
        return id;
    }

    /**
     * Sets the id.
     *
     * @param id the id of the csvim
     */
    public void setId(Long id) {
        this.id = id;
    }

    /**
     * Gets the version.
     *
     * @return get the version of csvim
     */
    public String getVersion() {
        return version;
    }

    /**
     * Sets the version.
     *
     * @param version the version of the csvim
     */
    public void setVersion(String version) {
        this.version = version;
    }

    /**
     * Gets the datasource.
     *
     * @return the datasource
     */
    public String getDatasource() {
        return datasource;
    }

    /**
     * Sets the datasource.
     *
     * @param datasource the new datasource
     */
    public void setDatasource(String datasource) {
        this.datasource = datasource;
    }

    /**
     * Gets which tenants the csvim reaches.
     *
     * @return {@code emptyTables}, or null for every tenant
     */
    public String getImportInto() {
        return importInto;
    }

    /**
     * Sets which tenants the csvim reaches.
     *
     * @param importInto {@code emptyTables}, or null for every tenant
     */
    public void setImportInto(String importInto) {
        this.importInto = importInto;
    }

    /**
     * Gets the further tables that must be empty.
     *
     * @return the table names, or null for none
     */
    public String[] getAlsoEmpty() {
        return alsoEmpty;
    }

    /**
     * Sets the further tables that must be empty.
     *
     * @param alsoEmpty the table names, or null for none
     */
    public void setAlsoEmpty(String[] alsoEmpty) {
        this.alsoEmpty = alsoEmpty;
    }

    /**
     * Gets the files.
     *
     * @return get list of csvFiles
     */
    @Nullable
    public List<CsvFile> getFiles() {
        return files;
    }

    /**
     * Sets the files.
     *
     * @param csvFile set list of csvFiles
     */
    public void setFiles(@Nullable List<CsvFile> csvFile) {
        this.files = csvFile;
    }

    public Optional<CsvFile> getFileByKey(String key) {
        if (files != null) {
            return files.stream()
                        .filter(f -> Objects.equals(key, f.getKey()))
                        .findFirst();

        }
        return Optional.empty();
    }
}
