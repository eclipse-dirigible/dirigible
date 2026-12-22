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

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.eclipse.dirigible.components.base.artefact.Artefact;
import org.eclipse.dirigible.components.base.converters.ArrayOfStringsToCsvConverter;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.annotations.Expose;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

/**
 * The Class CsvFile.
 */
@Entity
@Table(name = "DIRIGIBLE_CSV_FILE")
public class CsvFile extends Artefact {

    /**
     * The Constant ARTEFACT_TYPE.
     */
    public static final String ARTEFACT_TYPE = "csvfile";
    private static final Logger LOGGER = LoggerFactory.getLogger(CsvFile.class);
    /**
     * The id.
     */
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "CSV_FILE_ID", nullable = false)
    private Long id;
    /**
     * The table.
     */
    @Column(name = "CSV_FILE_TABLE", columnDefinition = "VARCHAR", nullable = false)
    @Expose
    private String table;
    /**
     * The schema.
     */
    @Column(name = "CSV_FILE_SCHEMA", columnDefinition = "VARCHAR", nullable = false)
    @Expose
    private String schema;
    @Column(name = "CSV_FILE_LOCALE", columnDefinition = "VARCHAR", nullable = true)
    @Expose
    private String locale;
    /**
     * The file.
     */
    @Column(name = "CSV_FILE_FILE", columnDefinition = "VARCHAR", nullable = false)
    @Expose
    private String file;
    /**
     * The header.
     */
    @Column(name = "CSV_FILE_HEADER", columnDefinition = "BOOLEAN")
    @Expose
    private Boolean header;
    @Column(name = "CSV_FILE_TRIM", columnDefinition = "BOOLEAN")
    @Expose
    private Boolean trim;
    /**
     * The use header names.
     */
    @Column(name = "CSV_FILE_USE_HEADER_NAMES", columnDefinition = "BOOLEAN")
    @Expose
    private Boolean useHeaderNames;
    /**
     * The delim field.
     */
    @Column(name = "CSV_FILE_DELIM_FIELD", columnDefinition = "VARCHAR")
    @Expose
    private String delimField;
    /**
     * The delim enclosing.
     */
    @Column(name = "CSV_FILE_DELIM_ENCLOSING", columnDefinition = "VARCHAR")
    @Expose
    private String delimEnclosing;
    /**
     * The imported.
     */
    @Column(name = "CSV_FILE_IMPORTED", columnDefinition = "BOOLEAN", nullable = false)
    private boolean imported;
    /** The sequence. */
    @Column(name = "CSV_FILE_SEQUENCE", columnDefinition = "VARCHAR")
    @Expose
    private String sequence;
    /**
     * The distinguish empty from null.
     */
    @Column(name = "CSV_FILE_DISTINGUISH_EMPTY_FROM_NULL", columnDefinition = "BOOLEAN")
    @Expose
    private Boolean distinguishEmptyFromNull;
    /**
     * Whether a re-import may UPDATE rows that already exist. Absent from the .csvim this is FALSE: a
     * seed's default job is starter content - INSERT what is missing, never touch a row the user may
     * have edited since. A re-import fires on any artefact hash change (a regenerated .csvim, a new CSV
     * column), and with upsert on it rewrites every seeded PK row with the seed's values - which
     * silently destroyed a production row edited long after its seeding (#6980). Since #7923 an update
     * writes only the columns the CSV header names; the ones it does not carry keep their stored
     * values. Release-maintained reference data (nomenclatures, translations) opts in explicitly with
     * {@code "upsert": true}.
     */
    @Column(name = "CSV_FILE_UPSERT", columnDefinition = "boolean", nullable = false)
    @Expose
    private Boolean upsert = false;
    /**
     * The columns a CSV row is matched by, in place of the primary key (#9595): an existing row is the
     * one whose key columns hold the row's values, and an update's {@code WHERE} binds them. A file
     * whose rows carry no primary key value - a translation table's {@code GUID} is the database's
     * identity - is then still updated rather than inserted again on a re-import. Absent from the
     * .csvim, rows are matched by the primary key, as before. Needs a header naming every key column.
     */
    @Column(name = "CSV_FILE_KEY_COLUMNS", columnDefinition = "VARCHAR", length = 2000)
    @Convert(converter = ArrayOfStringsToCsvConverter.class)
    @Expose
    private String[] keyColumns;
    /**
     * Whether the file is an optional seed pack (#9275): it is not imported on synchronization unless
     * the tenant's Owner chose its {@link #pack} - from then on every synchronization imports it for
     * that tenant like any other seed. Absent from the .csvim this is FALSE: the file is a seed of
     * every tenant, as before.
     */
    @Column(name = "CSV_FILE_OPTIONAL", columnDefinition = "BOOLEAN")
    @Expose
    private Boolean optional;
    /**
     * The optional seed pack the file belongs to - the unit a tenant chooses. Several files (a table
     * and its translations) form one pack by naming the same id.
     */
    @Column(name = "CSV_FILE_PACK", columnDefinition = "VARCHAR", length = 255)
    @Expose
    private String pack;
    /**
     * How the pack reads to a tenant's Owner; the pack's id when absent.
     */
    @Column(name = "CSV_FILE_LABEL", columnDefinition = "VARCHAR", length = 255)
    @Expose
    private String label;
    /**
     * The csvim.
     */
    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "CSVIM_ID", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Csvim csvim;

    /**
     * Instantiates a new csv file.
     *
     * @param location the location
     * @param name the name
     * @param type the type
     * @param description the description
     * @param dependencies the dependencies
     * @param id the id
     * @param table the table
     * @param schema the schema
     * @param file the file
     * @param header the header
     * @param useHeaderNames the use header names
     * @param delimField the delim field
     * @param delimEnclosing the delim enclosing
     * @param sequence the sequence
     * @param distinguishEmptyFromNull the distinguish empty from null
     * @param csvim the csvim
     */
    public CsvFile(String location, String name, String type, String description, Set<String> dependencies, Long id, String table,
            String schema, String file, Boolean header, Boolean useHeaderNames, String delimField, String delimEnclosing, String sequence,
            Boolean distinguishEmptyFromNull, Csvim csvim) {
        super(location, name, type, description, dependencies);
        this.id = id;
        this.table = table;
        this.schema = schema;
        this.file = file;
        this.header = header;
        this.useHeaderNames = useHeaderNames;
        this.delimField = delimField;
        this.delimEnclosing = delimEnclosing;
        this.sequence = sequence;
        this.distinguishEmptyFromNull = distinguishEmptyFromNull;
        this.csvim = csvim;
    }

    /**
     * Instantiates a new csv file.
     *
     * @param id the id
     * @param table the table
     * @param schema the schema
     * @param file the file
     * @param header the header
     * @param useHeaderNames the use header names
     * @param delimField the delim field
     * @param delimEnclosing the delim enclosing
     * @param sequence the sequence
     * @param distinguishEmptyFromNull the distinguish empty from null
     * @param csvim the csvim
     */
    public CsvFile(Long id, String table, String schema, String file, Boolean header, Boolean useHeaderNames, String delimField,
            String delimEnclosing, String sequence, Boolean distinguishEmptyFromNull, Csvim csvim) {
        this.id = id;
        this.table = table;
        this.schema = schema;
        this.file = file;
        this.header = header;
        this.useHeaderNames = useHeaderNames;
        this.delimField = delimField;
        this.delimEnclosing = delimEnclosing;
        this.sequence = sequence;
        this.distinguishEmptyFromNull = distinguishEmptyFromNull;
        this.csvim = csvim;
    }

    /**
     * Instantiates a new csv file.
     */
    public CsvFile() {

    }

    public String getLocale() {
        return locale;
    }

    public void setLocale(String locale) {
        this.locale = locale;
    }

    public Boolean getTrim() {
        return trim;
    }

    public void setTrim(Boolean trim) {
        this.trim = trim;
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
     * Gets the table.
     *
     * @return the table
     */
    public String getTable() {
        return table;
    }

    /**
     * Sets the table.
     *
     * @param table the table to set
     */
    public void setTable(String table) {
        this.table = table;
    }

    /**
     * Gets the schema.
     *
     * @return the schema
     */
    public String getSchema() {
        return schema;
    }

    /**
     * Sets the schema.
     *
     * @param schema the schema to set
     */
    public void setSchema(String schema) {
        this.schema = schema;
    }

    /**
     * Gets the file.
     *
     * @return the file
     */
    public String getFile() {
        return file;
    }

    /**
     * Sets the file.
     *
     * @param file the file to set
     */
    public void setFile(String file) {
        this.file = file;
    }

    /**
     * Gets the header.
     *
     * @return the header
     */
    public Boolean getHeader() {
        return header;
    }

    /**
     * Sets the header.
     *
     * @param header the header to set
     */
    public void setHeader(Boolean header) {
        this.header = header;
    }

    /**
     * Gets the use header names.
     *
     * @return the useHeaderNames
     */
    public Boolean getUseHeaderNames() {
        return useHeaderNames;
    }

    /**
     * Sets the use header names.
     *
     * @param useHeaderNames the useHeaderNames to set
     */
    public void setUseHeaderNames(Boolean useHeaderNames) {
        this.useHeaderNames = useHeaderNames;
    }

    /**
     * Gets the delim field.
     *
     * @return the delimField
     */
    public String getDelimField() {
        return delimField;
    }

    /**
     * Sets the delim field.
     *
     * @param delimField the delimField to set
     */
    public void setDelimField(String delimField) {
        this.delimField = delimField;
    }

    /**
     * Gets the delim enclosing.
     *
     * @return the delimEnclosing
     */
    public String getDelimEnclosing() {
        return delimEnclosing;
    }

    /**
     * Sets the delim enclosing.
     *
     * @param delimEnclosing the delimEnclosing to set
     */
    public void setDelimEnclosing(String delimEnclosing) {
        this.delimEnclosing = delimEnclosing;
    }

    /**
     * Gets the sequence.
     *
     * @return sequence
     */
    public String getSequence() {
        return sequence;
    }

    /**
     * Sets the sequence.
     *
     * @param sequence the sequence to set
     */
    public void setSequence(String sequence) {
        this.sequence = sequence;
    }

    /**
     * Gets the distinguish empty from null.
     *
     * @return the distinguishEmptyFromNull
     */
    public Boolean getDistinguishEmptyFromNull() {
        return distinguishEmptyFromNull;
    }

    /**
     * Sets the distinguish empty from null.
     *
     * @param distinguishEmptyFromNull the distinguishEmptyFromNull to set
     */
    public void setDistinguishEmptyFromNull(Boolean distinguishEmptyFromNull) {
        this.distinguishEmptyFromNull = distinguishEmptyFromNull;
    }

    /**
     * Gets the csvim.
     *
     * @return the csvim
     */
    public Csvim getCsvim() {
        return csvim;
    }

    /**
     * Sets the csvim.
     *
     * @param csvim the new csvim
     */
    public void setCsvim(Csvim csvim) {
        this.csvim = csvim;
    }

    /**
     * Gets the upsert.
     *
     * @return the upsert
     */
    public Boolean getUpsert() {
        return upsert;
    }

    /**
     * Sets the upsert.
     *
     * @param upsert the new upsert
     */
    public void setUpsert(Boolean upsert) {
        this.upsert = upsert;
    }

    /**
     * Gets the columns a row is matched by.
     *
     * @return the key columns, null when rows are matched by the primary key
     */
    public String[] getKeyColumns() {
        return keyColumns;
    }

    /**
     * Sets the columns a row is matched by.
     *
     * @param keyColumns the key columns, null to match rows by the primary key
     */
    public void setKeyColumns(String[] keyColumns) {
        this.keyColumns = keyColumns;
    }

    /**
     * Whether the file belongs to an optional seed pack.
     *
     * @return true for a file of an optional seed pack
     */
    public boolean isOptional() {
        return Boolean.TRUE.equals(optional);
    }

    /**
     * Sets whether the file belongs to an optional seed pack.
     *
     * @param optional whether it does
     */
    public void setOptional(Boolean optional) {
        this.optional = optional;
    }

    /**
     * Gets the optional seed pack the file belongs to.
     *
     * @return the pack id, or null
     */
    public String getPack() {
        return pack;
    }

    /**
     * Sets the optional seed pack the file belongs to.
     *
     * @param pack the pack id
     */
    public void setPack(String pack) {
        this.pack = pack;
    }

    /**
     * Gets how the pack reads to a tenant's Owner.
     *
     * @return the label, or null
     */
    public String getLabel() {
        return label;
    }

    /**
     * Sets how the pack reads to a tenant's Owner.
     *
     * @param label the label
     */
    public void setLabel(String label) {
        this.label = label;
    }

    @Override
    public void updateKey() {
        if ((this.type == null) || (this.location == null) || (this.name == null) || (this.table == null)) {
            String errMessage =
                    String.format("Attempt to generate an artefact key by type=[%s], location=[%s], name=[%s], table [%s], schema=[%s]",
                            this.type, this.location, this.name, this.table, this.schema);
            throw new IllegalArgumentException(errMessage);
        }
        this.key = this.type + KEY_SEPARATOR + this.location + KEY_SEPARATOR + this.name + KEY_SEPARATOR + this.table + KEY_SEPARATOR
                + this.schema;
    }

    public boolean isImported() {
        return imported;
    }

    public void setImported(boolean imported) {
        this.imported = imported;
    }

    public Optional<Locale> getParsedLocale() {
        if (locale == null) {
            return Optional.empty();
        }
        if (!hasValidLocaleConfigured()) {
            throw new IllegalStateException("CSV file " + this + " has invalid locale value " + locale);
        }
        Locale parsedLocale = Locale.forLanguageTag(locale);
        return Optional.of(parsedLocale);
    }

    public boolean hasValidLocaleConfigured() {
        if (locale == null) {
            LOGGER.debug("{} has no locale", this);
            return false;
        }
        Locale parsedLocale = Locale.forLanguageTag(locale);
        return Arrays.stream(Locale.getAvailableLocales())
                     .anyMatch(availableLocale -> Objects.equals(availableLocale, parsedLocale));
    }

    public boolean hasConfiguredLocale() {
        return locale != null;
    }
}
