/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant.imp;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

/**
 * What an archive's {@code manifest.json} says, as far as an import reads it.
 *
 * @param format the archive's format
 * @param profile the profile it was exported in
 * @param tenantId the tenant it is an archive of
 * @param platformVersion the platform's version at the export
 * @param applicationVersion the application's version at the export
 * @param tables its tables
 * @param tableOrder the tables in the order of their dependencies, a referenced table first
 * @param sequences the sequences that belong to no column
 * @param documents how many documents it holds
 */
record TenantImportManifest(int format, String profile, String tenantId, String platformVersion, String applicationVersion,
        List<Table> tables, List<String> tableOrder, List<Sequence> sequences, long documents) {

    /**
     * A counter of a table's column.
     *
     * @param column the column
     * @param next the value its next insert gets
     */
    record Counter(String column, long next) {
    }

    /**
     * A table of the archive.
     *
     * @param name its name
     * @param rows how many rows its file holds
     * @param checksum the SHA-256 of its file
     * @param counters its columns' counters
     */
    record Table(String name, long rows, String checksum, List<Counter> counters) {
    }

    /**
     * A sequence that belongs to no column.
     *
     * @param name its name
     * @param next the value it gives next
     */
    record Sequence(String name, long next) {
    }

    /**
     * Reads a manifest.
     *
     * @param json the manifest's text
     * @return what it says
     * @throws IllegalArgumentException when it is not a manifest of an archive
     */
    static TenantImportManifest parse(String json) {
        try {
            JsonObject manifest = JsonParser.parseString(json)
                                            .getAsJsonObject();
            List<Table> tables = new ArrayList<>();
            for (JsonElement element : array(manifest, "tables")) {
                JsonObject table = element.getAsJsonObject();
                List<Counter> counters = new ArrayList<>();
                for (JsonElement counter : array(table, "counters")) {
                    JsonObject entry = counter.getAsJsonObject();
                    counters.add(new Counter(text(entry, "column"), entry.get("next")
                                                                         .getAsLong()));
                }
                tables.add(new Table(text(table, "name"), table.get("rows")
                                                               .getAsLong(),
                        text(table, "checksum"), List.copyOf(counters)));
            }
            List<String> order = new ArrayList<>();
            for (JsonElement element : array(manifest, "tableOrder")) {
                order.add(element.getAsString());
            }
            List<Sequence> sequences = new ArrayList<>();
            for (JsonElement element : array(manifest, "sequences")) {
                JsonObject sequence = element.getAsJsonObject();
                sequences.add(new Sequence(text(sequence, "name"), sequence.get("next")
                                                                           .getAsLong()));
            }
            JsonObject files = manifest.has("files") && manifest.get("files")
                                                                .isJsonObject() ? manifest.getAsJsonObject("files") : new JsonObject();
            return new TenantImportManifest(manifest.has("format") ? manifest.get("format")
                                                                             .getAsInt()
                    : 1, text(manifest, "profile"), text(manifest, "tenantId"), text(manifest, "platformVersion"),
                    text(manifest, "applicationVersion"), List.copyOf(tables), List.copyOf(order), List.copyOf(sequences),
                    files.has("count") ? files.get("count")
                                              .getAsLong()
                            : 0);
        } catch (JsonParseException | IllegalStateException | NullPointerException | UnsupportedOperationException
                | NumberFormatException ex) {
            throw new IllegalArgumentException("The archive's manifest cannot be read", ex);
        }
    }

    private static JsonArray array(JsonObject object, String name) {
        return object.has(name) && object.get(name)
                                         .isJsonArray() ? object.getAsJsonArray(name) : new JsonArray();
    }

    private static String text(JsonObject object, String name) {
        return object.has(name) && !object.get(name)
                                          .isJsonNull() ? object.get(name)
                                                                .getAsString()
                                                  : null;
    }

    /**
     * The archive's tables in the order they are loaded: a referenced table before the ones that
     * reference it, and a table the order does not name after them, by name.
     *
     * @return every table of the archive, once
     */
    List<String> loadOrder() {
        Set<String> names = new LinkedHashSet<>();
        for (Table table : tables) {
            names.add(table.name());
        }
        Set<String> ordered = new LinkedHashSet<>();
        for (String name : tableOrder) {
            if (names.contains(name)) {
                ordered.add(name);
            }
        }
        ordered.addAll(names);
        return List.copyOf(ordered);
    }

    /**
     * One table of the archive.
     *
     * @param name its name
     * @return the table, empty when the archive has none of that name
     */
    Optional<Table> table(String name) {
        return tables.stream()
                     .filter(table -> table.name()
                                           .equals(name))
                     .findFirst();
    }

}
