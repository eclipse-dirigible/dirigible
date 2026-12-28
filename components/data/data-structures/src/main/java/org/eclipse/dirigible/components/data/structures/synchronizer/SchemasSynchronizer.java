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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.artefact.ArtefactLifecycle;
import org.eclipse.dirigible.components.base.artefact.ArtefactPhase;
import org.eclipse.dirigible.components.base.artefact.ArtefactService;
import org.eclipse.dirigible.components.base.artefact.topology.TopologyWrapper;
import org.eclipse.dirigible.components.base.synchronizer.MultitenantBaseSynchronizer;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizerCallback;
import org.eclipse.dirigible.components.base.synchronizer.SynchronizersOrder;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.config.DefaultDataSourceName;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.structures.domain.*;
import org.eclipse.dirigible.components.data.structures.service.SchemaService;
import org.eclipse.dirigible.components.data.structures.service.TableService;
import org.eclipse.dirigible.components.data.structures.service.ViewService;
import org.eclipse.dirigible.components.data.structures.synchronizer.schema.RefusedStructuresException;
import org.eclipse.dirigible.components.data.structures.synchronizer.schema.SchemaCreateProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.schema.SchemaPassConnection;
import org.eclipse.dirigible.components.data.structures.synchronizer.schema.SchemaViews;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableAlterProcessor;
import org.eclipse.dirigible.components.data.structures.synchronizer.table.TableIndexes;
import org.eclipse.dirigible.components.data.structures.synchronizer.schema.SchemaUpdateProcessor;
import org.eclipse.dirigible.database.sql.SqlFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static java.text.MessageFormat.format;

/**
 * The Class SchemasSynchronizer.
 */
@Component
@Order(SynchronizersOrder.SCHEMA)
public class SchemasSynchronizer extends MultitenantBaseSynchronizer<Schema, Long> {

    /**
     * The Constant logger.
     */
    private static final Logger logger = LoggerFactory.getLogger(SchemasSynchronizer.class);

    /**
     * The Constant FILE_EXTENSION_SCHEMA.
     */
    private static final String FILE_EXTENSION_SCHEMA = ".schema";

    /**
     * Appended to the content a schema with foreign keys is checksummed from, see
     * {@link #checksumContent}.
     */
    private static final String RELATION_INDEXES_MARKER = "\nrelation-indexes:1";

    /**
     * Appended to the content a schema with a large-text column is checksummed from, see
     * {@link #checksumContent}.
     */
    private static final String LARGE_TEXT_MARKER = "\nlarge-text-widening:1";

    /** A column declared as a large text, in a schema file. */
    private static final Pattern LARGE_TEXT_COLUMN =
            Pattern.compile("\"type\"\\s*:\\s*\"(CLOB|NCLOB|TEXT|CHARACTER LARGE OBJECT)\"", Pattern.CASE_INSENSITIVE);

    /**
     * The schema service.
     */
    private final SchemaService schemaService;

    /**
     * The table service.
     */
    private final TableService tableService;

    /**
     * The view service.
     */
    private final ViewService viewService;
    private final String defaultDataSourceName;

    /**
     * The datasources manager.
     */
    private final DataSourcesManager datasourcesManager;

    /**
     * The synchronization callback.
     */
    private SynchronizerCallback callback;

    /** What each tenant's database refuses of the failed schemas. */
    private final TenantRefusals refusals;

    /** The schemas and the views this instance parsed. */
    private final InstanceArtefacts instanceArtefacts = new InstanceArtefacts();

    /**
     * Instantiates a new schema synchronizer.
     *
     * @param schemaService the schema service
     * @param datasourcesManager the datasources manager
     * @param tableService the table service
     * @param viewService the view service
     * @param defaultDataSourceName the name of the default data source
     * @param tenantContext the tenant context
     */
    @Autowired
    public SchemasSynchronizer(SchemaService schemaService, DataSourcesManager datasourcesManager, TableService tableService,
            ViewService viewService, @DefaultDataSourceName String defaultDataSourceName, TenantContext tenantContext) {
        this.schemaService = schemaService;
        this.datasourcesManager = datasourcesManager;
        this.tableService = tableService;
        this.viewService = viewService;
        this.defaultDataSourceName = defaultDataSourceName;
        this.refusals = new TenantRefusals(tenantContext);
    }

    /**
     * Checks if is accepted.
     *
     * @param type the type
     * @return true, if is accepted
     */
    @Override
    public boolean isAccepted(String type) {
        return Schema.ARTEFACT_TYPE.equals(type);
    }

    /**
     * Load.
     *
     * @param location the location
     * @param content the content
     * @return the list
     * @throws ParseException the parse exception
     */
    @Override
    protected List<Schema> parseImpl(String location, byte[] content) throws ParseException {
        final Schema schema = read(location, content);
        refusals.forget(schema.getKey());
        rememberParsed(schema);
        try {
            return List.of(StoredStructures.store(location, () -> replaceStored(read(location, content))));
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }
            if (logger.isErrorEnabled()) {
                logger.error("schema: {}", schema);
            }
            if (logger.isErrorEnabled()) {
                logger.error("content: {}", new String(content));
            }
            throw new ParseException(e.getMessage(), 0);
        }
    }

    private void rememberParsed(Schema schema) {
        instanceArtefacts.parsed(schema);
        schema.getViews()
              .forEach(instanceArtefacts::parsed);
    }

    /**
     * Stores the declared schema in the place of the stored one, if there is one.
     */
    private Schema replaceStored(Schema schema) {
        Schema stored = getService().findByKey(schema.getKey());
        if (stored == null) {
            forgetWaitingViews(schema);
        } else {
            schema.setCreatedAt(stored.getCreatedAt());
            keepAnothersViews(stored, schema);
            adoptStored(schema, stored);
        }
        return getService().save(schema);
    }

    /**
     * Forgets the views of a removed schema file that wait to be dropped, once the file is there again
     * and declares them: they are replaced where they stand.
     */
    private void forgetWaitingViews(Schema schema) {
        schema.getViews()
              .stream()
              .map(view -> getViewService().findByKey(view.getKey()))
              .filter(Objects::nonNull)
              .forEach(getViewService()::delete);
    }

    /**
     * Gives the declared schema the identity of the stored one, so it is saved in its place, and
     * retires the views it does not declare. The stored tables and views are taken from the schema at
     * hand: reading one from the database reads its whole schema with it (#9860).
     */
    private void adoptStored(Schema schema, Schema stored) {
        schema.setId(stored.getId());
        Map<String, Table> storedTables = stored.getTables()
                                                .stream()
                                                .collect(Collectors.toMap(Table::getName, Function.identity()));
        schema.getTables()
              .forEach(table -> {
                  Table m = storedTables.get(table.getName());
                  if (m != null) {
                      table.setId(m.getId());
                      TablesSynchronizer.reassignIds(table, m);
                  }
              });
        Map<String, View> storedViews = stored.getViews()
                                              .stream()
                                              .collect(Collectors.toMap(View::getName, Function.identity()));
        schema.getViews()
              .forEach(view -> {
                  // one that waits to be dropped belongs to no schema
                  View m = storedViews.containsKey(view.getName()) ? storedViews.get(view.getName())
                          : getViewService().findByKey(view.getKey());
                  if (m != null) {
                      view.setId(m.getId());
                      view.setCreatedAt(m.getCreatedAt());
                  }
              });
        retireUndeclaredViews(stored, schema);
    }

    /**
     * Counts the stored views another instance of a rolling deployment declares as declared here too,
     * so they stay.
     */
    private void keepAnothersViews(Schema stored, Schema declared) {
        Set<String> names = viewNames(declared);
        for (View view : stored.getViews()) {
            if (!names.contains(view.getName()) && instanceArtefacts.isAnothers(view)) {
                view.setSchemaReference(declared);
                declared.getViews()
                        .add(view);
            }
        }
    }

    /**
     * Retires the stored views the file does not declare, which the {@link ViewsSynchronizer} then
     * drops in every tenant's schema (#9857).
     */
    private void retireUndeclaredViews(Schema stored, Schema declared) {
        Set<String> names = viewNames(declared);
        stored.getViews()
              .stream()
              .filter(view -> !names.contains(view.getName()))
              .forEach(view -> retire(view, stored));
    }

    private static Set<String> viewNames(Schema schema) {
        return schema.getViews()
                     .stream()
                     .map(View::getName)
                     .collect(Collectors.toSet());
    }

    private void retire(View view, Schema schema) {
        logger.info("View [{}] is no longer declared by [{}] and will be dropped", view.getName(), schema.getLocation());
        view.retire(schema.getDatasource());
        getViewService().save(view);
    }

    /**
     * The schema as its file declares it, before it is compared with what is stored.
     */
    private Schema read(String location, byte[] content) {
        final Schema schema = parseSchema(location, new String(content, StandardCharsets.UTF_8));
        Configuration.configureObject(schema);
        schema.setLocation(location);
        if (schema.getName() == null) {
            schema.setName("PUBLIC");
        }
        schema.setType(Schema.ARTEFACT_TYPE);
        schema.updateKey();

        schema.getTables()
              .forEach(t -> {
                  t.setSchemaReference(schema);
                  // t.setSchema(schema.getName());
                  indexForeignKeys(t);
                  t.setConstraints(carryConstraints(t));
                  TablesSynchronizer.assignParent(t);
              });
        schema.getViews()
              .forEach(v -> v.setSchemaReference(schema));
        return schema;
    }

    /**
     * Parses the schema.
     *
     * @param location the location
     * @param content the content
     * @return the schema
     */
    public Schema parseSchema(String location, String content) {
        Schema result = new Schema();

        JsonElement root = GsonHelper.parseJson(content);
        JsonObject rootJsonObject = root.getAsJsonObject();
        JsonElement schemaElement = rootJsonObject.get("schema");
        JsonObject schemaJsonObject = schemaElement.getAsJsonObject();
        JsonElement strs = schemaJsonObject.get("structures");
        JsonArray structures = strs.getAsJsonArray();

        JsonElement datasourceJsonElement = rootJsonObject.get("datasource");

        String dataSource = datasourceJsonElement != null ? datasourceJsonElement.getAsString() : defaultDataSourceName;
        result.setDataSource(dataSource);
        for (int i = 0; i < structures.size(); i++) {
            JsonObject structure = structures.get(i)
                                             .getAsJsonObject();
            String type = structure.get("type")
                                   .getAsString();
            if ("table".equalsIgnoreCase(type)) {
                Table table = new Table();
                setTableAttributes(location, result, structure, type, table);
                result.getTables()
                      .add(table);
            } else if ("view".equalsIgnoreCase(type)) {
                View view = new View();
                setViewAttributes(location, result, structure, type, view);
                result.getViews()
                      .add(view);
            } else if ("foreignKey".equalsIgnoreCase(type)) {
                // skip for now
            } else {
                throw new IllegalArgumentException(format("Unknown data structure type [{0}] loaded from schema [{1}]", type, location));
            }
        }
        for (int i = 0; i < structures.size(); i++) {
            JsonObject structure = structures.get(i)
                                             .getAsJsonObject();
            String type = structure.get("type")
                                   .getAsString();
            if ("foreignKey".equals(type)) {
                TableConstraintForeignKey foreignKey = new TableConstraintForeignKey();
                foreignKey.setName(structure.get("name")
                                            .getAsString());
                foreignKey.setColumns(structure.get("columns")
                                               .getAsString()
                                               .split(","));
                foreignKey.setReferencedTable(structure.get("referencedTable")
                                                       .getAsString());
                foreignKey.setReferencedColumns(structure.get("referencedColumns")
                                                         .getAsString()
                                                         .split(","));
                String tableName = structure.get("table")
                                            .getAsString();
                for (Table table : result.getTables()) {
                    if (table.getName()
                             .equals(tableName)) {
                        // add the foreign key
                        List<TableConstraintForeignKey> list = new ArrayList<TableConstraintForeignKey>();
                        if (table.getConstraints()
                                 .getForeignKeys() != null) {
                            list.addAll(table.getConstraints()
                                             .getForeignKeys());
                        }
                        list.add(foreignKey);
                        table.getConstraints()
                             .getForeignKeys()
                             .addAll(list);
                        // add the dependency for the topological sorting later
                        table.addDependency(location, foreignKey.getReferencedTable(), "TABLE");
                        break;
                    }
                }
            }
        }

        return result;
    }

    /**
     * Sets the table attributes.
     *
     * @param location the location
     * @param result the result
     * @param structure the structure
     * @param type the type
     * @param table the table
     */
    private static void setTableAttributes(String location, Schema result, JsonObject structure, String type, Table table) {
        table.setLocation(location);
        table.setName(structure.get("name")
                               .getAsString());
        table.setKind(type);
        table.setType(Table.ARTEFACT_TYPE);
        table.updateKey();
        JsonElement columnElement = structure.get("columns");
        if (columnElement.isJsonObject()) {
            JsonObject column = columnElement.getAsJsonObject();
            TableColumn columnModel = new TableColumn();
            setColumnAttributes(column, columnModel);
            columnModel.setTable(table);
            table.getColumns()
                 .add(columnModel);
        } else if (columnElement.isJsonArray()) {
            JsonArray columns = columnElement.getAsJsonArray();
            for (int j = 0; j < columns.size(); j++) {
                JsonObject column = columns.get(j)
                                           .getAsJsonObject();
                TableColumn columnModel = new TableColumn();
                setColumnAttributes(column, columnModel);
                columnModel.setTable(table);
                table.getColumns()
                     .add(columnModel);
            }
        } else {
            throw new IllegalArgumentException(
                    format("Error in parsing columns of table [{0}] in schema [{1}]", table.getName(), location));
        }
        setUniqueConstraints(location, structure, table);
        setCheckConstraints(location, structure, table);
        table.setDropped(droppedColumns(structure));
    }

    /**
     * The table's {@code dropped} list (#7635) - the columns a re-publish removes from the live table.
     * Written as a JSON array or as one comma-separated string.
     *
     * @param structure the table structure
     * @return the dropped column names, or null when the structure declares none
     */
    private static String[] droppedColumns(JsonObject structure) {
        JsonElement element = structure.get("dropped");
        if (element == null || element.isJsonNull()) {
            return null;
        }
        List<String> names = new ArrayList<>();
        if (element.isJsonArray()) {
            for (JsonElement name : element.getAsJsonArray()) {
                names.add(name.getAsString());
            }
        } else {
            names.addAll(List.of(element.getAsString()
                                        .split(",")));
        }
        String[] dropped = names.stream()
                                .map(String::trim)
                                .filter(name -> !name.isEmpty())
                                .toArray(String[]::new);
        return dropped.length == 0 ? null : dropped;
    }

    /**
     * Declares a plain index for each foreign key of the table (#9488). The key itself never reaches
     * the database (see {@link #carryConstraints}), and the index a database would keep for it went
     * with it: every read of "the rows of this parent" scanned the child table. The index is over the
     * key's columns, named by {@link TableIndexes#nameOf}, and is created with the table or added to
     * one that exists - never dropped again, see {@link TableIndexes}.
     *
     * @param table the parsed table, its foreign keys still attached
     */
    static void indexForeignKeys(Table table) {
        TableConstraints parsed = table.getConstraints();
        if (parsed == null || parsed.getForeignKeys() == null) {
            return;
        }
        for (TableConstraintForeignKey foreignKey : parsed.getForeignKeys()) {
            if (foreignKey.getColumns() == null || foreignKey.getColumns().length == 0) {
                continue;
            }
            String[] columns = Arrays.stream(foreignKey.getColumns())
                                     .map(String::trim)
                                     .toArray(String[]::new);
            String name = TableIndexes.nameOf(table.getName(), columns);
            if (table.getIndex(name) != null) {
                continue;
            }
            TableIndex index = new TableIndex();
            index.setName(name);
            index.setType("");
            index.setColumns(columns);
            index.setTable(table);
            table.getIndexes()
                 .add(index);
        }
    }

    /**
     * The bytes a schema's change detection is computed from. A schema that declares a foreign key is
     * told apart from the same file as a release before #9488 processed it, so the first pass after an
     * upgrade parses it again and its alter adds the relation indexes to the tables that already exist,
     * in every tenant - with no regeneration and no republish. A schema that declares a large-text
     * column is told apart likewise from a release before #9910, so its alter widens a column an entity
     * mapping cut to {@code VARCHAR(255)} before #9886.
     *
     * @param location the schema location
     * @param content the schema file
     * @return the content, followed by the markers of what the schema declares
     */
    @Override
    public byte[] checksumContent(String location, byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        String markers = (text.contains("\"foreignKey\"") ? RELATION_INDEXES_MARKER : "") + (LARGE_TEXT_COLUMN.matcher(text)
                                                                                                              .find() ? LARGE_TEXT_MARKER
                                                                                                                      : "");
        if (markers.isEmpty()) {
            return content;
        }
        byte[] marker = markers.getBytes(StandardCharsets.UTF_8);
        byte[] marked = Arrays.copyOf(content, content.length + marker.length);
        System.arraycopy(marker, 0, marked, content.length, marker.length);
        return marked;
    }

    /**
     * The table's constraints, attached to the artefact tree.
     *
     * <p>
     * The attachment is a fresh {@link TableConstraints} carrying the table back-reference, which used
     * to mean discarding whatever the parse had just built. That silently emptied the composite unique
     * keys a schema declares - they reached the file and went no further, so the business rule was
     * created nowhere. They are carried over here.
     *
     * <p>
     * The foreign keys a {@code .schema} declares are dropped here, and that is the design, not a gap
     * waiting to be closed: <b>a foreign key never becomes a database constraint</b>. Referential
     * integrity is checked at the business layer - the generated repository and controller - because a
     * constraint in the schema binds insert and delete ORDER into the database, where seeds, imports,
     * regeneration and deletes would all have to obey an ordering nothing in the model asked for.
     *
     * <p>
     * A unique key is the opposite case and does belong in the database: it says what a row
     * <em>is</em>, so it has to hold for every writer at once - including the ones that never route
     * through the application. A check is carried for the same reason: it says what a stored value may
     * be (#8794).
     *
     * @param table the parsed table
     * @return the constraints to attach
     */
    private static TableConstraints carryConstraints(Table table) {
        TableConstraints attached = new TableConstraints(table);
        TableConstraints parsed = table.getConstraints();
        if (parsed != null && parsed.getUniqueIndexes() != null) {
            for (TableConstraintUnique unique : parsed.getUniqueIndexes()) {
                unique.setConstraints(attached);
                attached.getUniqueIndexes()
                        .add(unique);
            }
        }
        if (parsed != null && parsed.getChecks() != null) {
            for (TableConstraintCheck check : parsed.getChecks()) {
                check.setConstraints(attached);
                attached.getChecks()
                        .add(check);
            }
        }
        return attached;
    }

    /**
     * Reads a table's composite unique constraints. A single-column key rides on the column itself
     * ({@code "unique": true}); a key spanning several columns - the business key that says what a row
     * IS - has no other expression in a schema, and without this it could only be added to the database
     * by hand, outside anything the next generation knows about.
     *
     * @param location the schema location
     * @param structure the table structure
     * @param table the table being built
     */
    private static void setUniqueConstraints(String location, JsonObject structure, Table table) {
        JsonElement constraintsElement = structure.get("constraints");
        if (constraintsElement == null || !constraintsElement.isJsonObject()) {
            return;
        }
        JsonElement uniqueElement = constraintsElement.getAsJsonObject()
                                                      .get("uniqueIndexes");
        if (uniqueElement == null || !uniqueElement.isJsonArray()) {
            return;
        }
        JsonArray uniqueIndexes = uniqueElement.getAsJsonArray();
        for (int i = 0; i < uniqueIndexes.size(); i++) {
            JsonObject uniqueIndex = uniqueIndexes.get(i)
                                                  .getAsJsonObject();
            JsonElement columnsElement = uniqueIndex.get("columns");
            if (columnsElement == null || !columnsElement.isJsonArray()) {
                throw new IllegalArgumentException(format("Unique constraint [{0}] of table [{1}] in schema [{2}] names no columns",
                        uniqueIndex.get("name"), table.getName(), location));
            }
            JsonArray columnsArray = columnsElement.getAsJsonArray();
            String[] columns = new String[columnsArray.size()];
            for (int j = 0; j < columnsArray.size(); j++) {
                columns[j] = columnsArray.get(j)
                                         .getAsString();
            }
            TableConstraintUnique unique = new TableConstraintUnique();
            unique.setName(uniqueIndex.get("name")
                                      .getAsString());
            unique.setColumns(columns);
            unique.setConstraints(table.getConstraints());
            table.getConstraints()
                 .getUniqueIndexes()
                 .add(unique);
        }
    }

    /**
     * Reads a table's CHECK constraints ({@code constraints.checks}: a {@code name} and an
     * {@code expression} each, the shape a {@code .table} declares them in). A check is compared with
     * the live table by its name, so both are required.
     *
     * @param location the schema location
     * @param structure the table structure
     * @param table the table being built
     */
    private static void setCheckConstraints(String location, JsonObject structure, Table table) {
        JsonElement constraintsElement = structure.get("constraints");
        if (constraintsElement == null || !constraintsElement.isJsonObject()) {
            return;
        }
        JsonElement checksElement = constraintsElement.getAsJsonObject()
                                                      .get("checks");
        if (checksElement == null || !checksElement.isJsonArray()) {
            return;
        }
        for (JsonElement checkElement : checksElement.getAsJsonArray()) {
            JsonObject checkObject = checkElement.getAsJsonObject();
            String name = getJsonElementValue(checkObject, "name", null);
            String expression = getJsonElementValue(checkObject, "expression", null);
            if (name == null || name.isBlank() || expression == null || expression.isBlank()) {
                throw new IllegalArgumentException(format(
                        "A check constraint of table [{0}] in schema [{1}] needs a name and an expression", table.getName(), location));
            }
            TableConstraintCheck check = new TableConstraintCheck();
            check.setName(name);
            check.setExpression(expression);
            check.setConstraints(table.getConstraints());
            table.getConstraints()
                 .getChecks()
                 .add(check);
        }
    }

    /**
     * Sets the column attributes.
     *
     * @param column the column
     * @param columnModel the column model
     */
    private static void setColumnAttributes(JsonObject column, TableColumn columnModel) {
        String nameValue = getJsonElementValue(column, "name", "unknown");
        columnModel.setName(nameValue);

        String typeValue = getJsonElementValue(column, "type", "unknown");
        columnModel.setType(typeValue);

        String lengthValue = getJsonElementValue(column, "length", null);
        columnModel.setLength(lengthValue);

        columnModel.setPrimaryKey(column.get("primaryKey") != null && !column.get("primaryKey")
                                                                             .isJsonNull()
                && column.get("primaryKey")
                         .getAsBoolean());
        columnModel.setUnique(column.get("unique") != null && !column.get("unique")
                                                                     .isJsonNull()
                && column.get("unique")
                         .getAsBoolean());
        columnModel.setNullable(column.get("nullable") != null && !column.get("nullable")
                                                                         .isJsonNull()
                && column.get("nullable")
                         .getAsBoolean());

        // The .table parser deserialises this field via Gson's @SerializedName(value="autoincrement",
        // alternate={"identity"}); the .schema parser is hand-rolled and needs to honour both
        // spellings explicitly. "identity" is the canonical name in every existing .schema fixture.
        JsonElement identityElement = column.get("identity");
        if (identityElement == null || identityElement.isJsonNull()) {
            identityElement = column.get("autoincrement");
        }
        columnModel.setAutoincrement(identityElement != null && !identityElement.isJsonNull() && identityElement.getAsBoolean());
        JsonElement identityStartElement = column.get("identityStart");
        columnModel.setIdentityStart(
                identityStartElement == null || identityStartElement.isJsonNull() ? null : identityStartElement.getAsLong());

        String defaultValue = getJsonElementValue(column, "defaultValue", null);
        columnModel.setDefaultValue(defaultValue);

        String scaleValue = getJsonElementValue(column, "scale", null);
        columnModel.setScale(scaleValue);

        String precisionValue = getJsonElementValue(column, "precision", null);
        columnModel.setPrecision(precisionValue);

        String renamedFromValue = getJsonElementValue(column, "renamedFrom", null);
        columnModel.setRenamedFrom(renamedFromValue == null || renamedFromValue.isBlank() ? null : renamedFromValue.trim());
    }

    private static String getJsonElementValue(JsonObject jsonObject, String memberName, String defaultValue) {
        JsonElement jsonElement = jsonObject.get(memberName);
        return (jsonElement != null && !jsonElement.isJsonNull()) ? jsonElement.getAsString() : defaultValue;
    }

    /**
     * Sets the view attributes.
     *
     * @param location the location
     * @param result the result
     * @param structure the structure
     * @param type the type
     * @param view the view
     */
    private static void setViewAttributes(String location, Schema result, JsonObject structure, String type, View view) {
        view.setLocation(location);
        view.setName(structure.get("name")
                              .getAsString());
        view.setKind(type);
        view.setType(View.ARTEFACT_TYPE);
        JsonElement columns = structure.get("columns");
        view.setQuery(columns.getAsJsonArray()
                             .get(0)
                             .getAsJsonObject()
                             .get("query")
                             .getAsString());
        view.updateKey();
    }

    /**
     * Gets the service.
     *
     * @return the service
     */
    @Override
    public ArtefactService<Schema, Long> getService() {
        return schemaService;
    }

    /**
     * Gets the table service.
     *
     * @return the table service
     */
    public TableService getTableService() {
        return tableService;
    }

    /**
     * Gets the view service.
     *
     * @return the view service
     */
    public ViewService getViewService() {
        return viewService;
    }

    /**
     * Stores the schema again as its file declares it where the rows hold other structures, in the
     * state it was in. No statement reaches the described tables.
     *
     * @param location the location
     * @param content the file, which the stored schema was parsed from
     */
    @Override
    public void followFile(String location, byte[] content) throws ParseException {
        rememberParsed(StoredStructures.readAgain(() -> read(location, content)));
        StoredStructures.store(location, () -> bringInLine(read(location, content)));
    }

    /**
     * Every pass comes here for every unchanged file: a schema that is as declared costs reading it
     * once.
     */
    private Schema bringInLine(Schema declared) {
        Schema stored = getService().findByKey(declared.getKey());
        if (stored == null) {
            return null;
        }
        keepAnothersViews(stored, declared);
        if (StoredStructures.match(stored, declared)) {
            return stored;
        }
        logger.info("The stored schema of [{}] differs from its file and is brought in line with it", declared.getLocation());
        adoptStored(declared, stored);
        StoredStructures.carryState(stored, declared);
        refusals.forget(declared.getKey());
        return getService().save(declared);
    }

    /**
     * Retrieve.
     *
     * @param location the location
     * @return the list
     */
    @Override
    public List<Schema> retrieve(String location) {
        return getService().findByLocation(location);
    }

    /**
     * Sets the status.
     *
     * @param artefact the artefact
     * @param lifecycle the lifecycle
     * @param error the error
     */
    @Override
    public void setStatus(Schema artefact, ArtefactLifecycle lifecycle, String error) {
        artefact.setLifecycle(lifecycle);
        artefact.setError(error);
        getService().save(artefact);
    }

    /**
     * Complete impl.
     *
     * @param wrapper the wrapper
     * @param flow the flow
     * @return true, if successful
     */
    @Override
    protected boolean completeImpl(TopologyWrapper<Schema> wrapper, ArtefactPhase flow) {
        Schema schema = wrapper.getArtefact();

        DataSource dataSource = null;
        try {
            String dataSourceName = schema.getDatasource();
            if (dataSourceName == null || "".equals(dataSourceName.trim()) || "DefaultDB".equals(dataSourceName)) {
                dataSource = datasourcesManager.getDefaultDataSource();
            } else {
                dataSource = datasourcesManager.getDataSource(dataSourceName);
            }
        } catch (Exception e) {
            if (logger.isErrorEnabled()) {
                logger.error(e.getMessage(), e);
            }

            // FAILED and retried, never FATAL (#7248): the data source a schema names may be an
            // artefact of a project published on a later pass, and FATAL stripped the schema from
            // every later pass until its file's bytes changed.
            registerRefusal(wrapper, flow, e);
            return false;
        }

        try (SchemaPassConnection connection = new SchemaPassConnection(dataSource)) {
            switch (flow) {
                case CREATE:
                    // A FAILED schema is retried, as a FAILED view is (#6942): CREATED-with-error parked
                    // a schema whose tables the database refused, so nothing ever attempted them again
                    // (#7766).
                    if (ArtefactLifecycle.NEW.equals(schema.getLifecycle()) || ArtefactLifecycle.FAILED.equals(schema.getLifecycle())) {
                        try {
                            if (attempt(connection, schema)) {
                                callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                            }
                        } catch (SQLException | RuntimeException e) {
                            logger.error("Failed to create schema [{}]", schema.getName(), e);
                            registerRefusal(wrapper, flow, e);
                            return false;
                        }
                    }
                    break;
                case UPDATE:
                    if (schema.getLifecycle()
                              .equals(ArtefactLifecycle.MODIFIED)) {
                        run(connection, schema, () -> executeSchemaUpdate(connection, schema));
                        callback.registerState(this, wrapper, ArtefactLifecycle.UPDATED);
                    }
                    if (schema.getLifecycle()
                              .equals(ArtefactLifecycle.MODIFIED)) {
                        return false;
                    }
                    break;
                case DELETE:
                    if (ArtefactLifecycle.CREATED.equals(schema.getLifecycle()) || ArtefactLifecycle.UPDATED.equals(schema.getLifecycle())
                            || ArtefactLifecycle.FAILED.equals(schema.getLifecycle())) {
                        executeSchemaDrop(connection, schema);
                        callback.registerState(this, wrapper, ArtefactLifecycle.DELETED);
                    }
                    break;
                case START:
                    // the only phase of an idle instance's retry, which a FAILED schema heals in too (#9860)
                    if (ArtefactLifecycle.FAILED.equals(schema.getLifecycle())) {
                        if (attempt(connection, schema)) {
                            callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
                        }
                        break;
                    }
                    // a declared unique key or check the alter could not add is attempted again (#8317, #8794)
                    if (ArtefactLifecycle.CREATED.equals(schema.getLifecycle())
                            || ArtefactLifecycle.UPDATED.equals(schema.getLifecycle())) {
                        for (Table table : schema.getTables()) {
                            TableAlterProcessor.retryConstraints(connection.get(), table);
                        }
                    }
                    break;
                case STOP:
            }

            return true;

        } catch (SQLException | RuntimeException e) {
            registerRefusal(wrapper, flow, e);
            return false;
        }
    }

    /**
     * Registers the refusal. An idle instance's retry that is refused for the reason it was refused for
     * before changes nothing, and storing the state writes the whole schema, for each tenant: the row
     * is left as it is.
     */
    private void registerRefusal(TopologyWrapper<Schema> wrapper, ArtefactPhase flow, Exception refusal) {
        Schema schema = wrapper.getArtefact();
        callback.addError(refusal.getMessage());
        boolean repeated = refusals.isRepeated(schema.getKey(), refusal.getMessage());
        if (repeated && ArtefactPhase.START == flow && ArtefactLifecycle.FAILED == schema.getLifecycle()) {
            logger.debug("Schema [{}] is refused again", schema.getLocation(), refusal);
            schema.setError(refusal.getMessage());
        } else {
            callback.registerState(this, wrapper, ArtefactLifecycle.FAILED, refusal);
        }
    }

    /**
     * Completes the phase in every tenant. A failed schema none of whose tenants has anything left to
     * attempt is created: no tenant registered that, as each registers only what it attempted.
     */
    @Override
    public boolean complete(TopologyWrapper<Schema> wrapper, ArtefactPhase flow) {
        boolean completed = super.complete(wrapper, flow);
        if (completed && (ArtefactPhase.CREATE == flow || ArtefactPhase.START == flow) && ArtefactLifecycle.FAILED == wrapper.getArtefact()
                                                                                                                             .getLifecycle()) {
            callback.registerState(this, wrapper, ArtefactLifecycle.CREATED);
        }
        return completed;
    }

    /**
     * Creates the schema in the current tenant, or what this tenant's database refused of a failed one.
     *
     * @return true, if there was something to attempt
     */
    private boolean attempt(SchemaPassConnection connection, Schema schema) throws SQLException {
        Optional<Set<String>> refusedBefore =
                ArtefactLifecycle.FAILED.equals(schema.getLifecycle()) ? refusals.of(schema.getKey()) : Optional.empty();
        if (refusedBefore.isEmpty()) {
            run(connection, schema, () -> executeSchemaCreate(connection, schema));
        } else if (refusedBefore.get()
                                .isEmpty()) {
            return false;
        } else {
            run(connection, schema, () -> SchemaCreateProcessor.retry(connection, schema, refusedBefore.get()));
        }
        return true;
    }

    private void run(SchemaPassConnection connection, Schema schema, SchemaPass pass) throws SQLException {
        SchemaViews.dropRetired(connection, viewService.findRetired(schema.getLocation(), schema.getDatasource())
                                                       .stream()
                                                       .filter(view -> !viewService.isDeclaredElsewhere(view))
                                                       .toList());
        try {
            pass.run();
            refusals.record(schema.getKey(), Set.of());
        } catch (RefusedStructuresException e) {
            refusals.record(schema.getKey(), e.getNames());
            throw e;
        }
    }

    /** The statements of one pass over a schema. */
    @FunctionalInterface
    private interface SchemaPass {
        void run() throws SQLException;
    }

    /**
     * Execute schema create.
     *
     * @param connection the connection
     * @param schemaModel the schema model
     * @throws SQLException the SQL exception
     */
    public void executeSchemaCreate(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        SchemaCreateProcessor.execute(connection, schemaModel);
    }

    /**
     * Execute schema update.
     *
     * @param connection the connection
     * @param schemaModel the schema model
     * @throws SQLException the SQL exception
     */
    public void executeSchemaUpdate(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        if (logger.isInfoEnabled()) {
            logger.info("Processing Update Schema: " + schemaModel.getName());
        }
        if (SqlFactory.getNative(connection.get())
                      .existsSchema(connection.get(), schemaModel.getName())) {
            SchemaUpdateProcessor.execute(connection, schemaModel);
        } else {
            executeSchemaCreate(connection, schemaModel);
        }
    }

    /**
     * Execute schema drop.
     *
     * @param connection the connection
     * @param schemaModel the schema model
     * @throws SQLException the SQL exception
     */
    public void executeSchemaDrop(SchemaPassConnection connection, Schema schemaModel) throws SQLException {
        // SchemaDropProcessor.execute(connection, schemaModel);
    }

    /**
     * Forgets the schema of a removed file. Its tables stay in the database, with or without rows; its
     * views are retired, so the {@link ViewsSynchronizer} drops them in every tenant's schema later in
     * the same cleanup (#9857). During a rolling deployment the schema of a file only the newer
     * instance has is left to that instance.
     *
     * @param schema the schema
     */
    @Override
    public void cleanup(Schema schema) {
        if (instanceArtefacts.isAnothers(schema)) {
            logger.info("Schema [{}] was created by another instance after this one started, hence it is left to it", schema.getLocation());
            return;
        }
        schema.getViews()
              .forEach(view -> retire(view, schema));
        // read again, without the views: deleting the one at hand would delete them with it
        Schema stored = getService().findByKey(schema.getKey());
        if (stored != null) {
            cleanupImpl(stored);
        }
    }

    /**
     * Cleanup.
     *
     * @param schema the schema
     */
    @Override
    public void cleanupImpl(Schema schema) {
        try {
            getService().delete(schema);
            refusals.forget(schema.getKey());
        } catch (Exception e) {
            callback.addError(e.getMessage());
            callback.registerState(this, schema, ArtefactLifecycle.DELETED, e);
        }
    }

    /**
     * Sets the callback.
     *
     * @param callback the new callback
     */
    @Override
    public void setCallback(SynchronizerCallback callback) {
        this.callback = callback;
    }

    /**
     * Gets the file extension.
     *
     * @return the file extension
     */
    @Override
    public String getFileExtension() {
        return FILE_EXTENSION_SCHEMA;
    }

    /**
     * Gets the artefact type.
     *
     * @return the artefact type
     */
    @Override
    public String getArtefactType() {
        return Schema.ARTEFACT_TYPE;
    }

}
