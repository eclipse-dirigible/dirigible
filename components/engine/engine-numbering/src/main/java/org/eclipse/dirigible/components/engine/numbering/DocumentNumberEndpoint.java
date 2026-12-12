/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.numbering;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.dirigible.components.base.endpoint.BaseEndpoint;
import org.eclipse.dirigible.components.base.http.roles.ApplicationRoles;
import org.eclipse.dirigible.components.base.http.roles.Roles.RoleNames;
import org.eclipse.dirigible.components.base.refusal.Refusal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.annotation.security.RolesAllowed;

/**
 * Management surface for the current tenant's document-number series, backing the application
 * shell's "Document Numbering" settings page. Lists every series the tenant has - each declared by
 * a {@code .numbers} artefact and provisioned per tenant by its synchronizer - and lets the
 * tenant's {@link ApplicationRoles#OWNER} or platform staff set its shape (prefix + total width)
 * and the next value it will allocate. Every series here belongs to the current tenant, so an owner
 * changes only their own tenant's numbering.
 *
 * <p>
 * Configuring the shape here is what lets one application serve jurisdictions with different
 * numbering conventions without forking or regenerating it, and setting prefix + next together is
 * how a market that restarts numbering every January does so.
 */
@RestController
@RequestMapping(BaseEndpoint.PREFIX_ENDPOINT_CORE + "numbering")
@RolesAllowed({ApplicationRoles.OWNER, RoleNames.ADMINISTRATOR, RoleNames.OPERATOR})
public class DocumentNumberEndpoint extends BaseEndpoint {

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentNumberEndpoint.class);

    private static final String LABEL_SEPARATOR = " / ";

    private final DocumentNumberService service;
    private final NumberSeriesDeclarationService declarationService;

    DocumentNumberEndpoint(DocumentNumberService service, NumberSeriesDeclarationService declarationService) {
        this.service = service;
        this.declarationService = declarationService;
    }

    /** The current tenant's series. */
    @GetMapping
    public ResponseEntity<List<SeriesView>> list() {
        try {
            List<DocumentNumberStore.Series> rows = service.list();
            // The declared PARTITION SOURCES: which physical table a series' partition values come
            // from, keyed by series. What lets a partition row be labeled by the entity's display
            // name and lets every value appear BEFORE its first allocation (a virtual row), so an
            // operator can seed a company's starting number before its first document.
            Map<String, NumberSeriesDeclaration> partitionSources = new LinkedHashMap<>();
            for (NumberSeriesDeclaration declaration : declarationService.getAll()) {
                if (!declaration.getPartitionSources()
                                .isEmpty()) {
                    partitionSources.putIfAbsent(declaration.getName(), declaration);
                }
            }
            Map<String, Map<String, String>> labelsBySeries = new LinkedHashMap<>();
            for (Map.Entry<String, NumberSeriesDeclaration> source : partitionSources.entrySet()) {
                Map<String, String> labels = partitionLabels(source.getValue()
                                                                   .getPartitionSources());
                labelsBySeries.put(source.getKey(), labels);
            }

            // A series is PARTITIONED once any of its partition rows exists OR its declaration names
            // a partition source. The base ("") row of a partitioned series is only the shape template
            // partitions inherit at birth - allocation never draws from it - so the settings page must
            // not offer its counter for editing.
            Set<String> partitionedSeries = rows.stream()
                                                .filter(row -> !row.partition()
                                                                   .isEmpty())
                                                .map(DocumentNumberStore.Series::series)
                                                .collect(Collectors.toCollection(HashSet::new));
            partitionedSeries.addAll(labelsBySeries.keySet());

            List<SeriesView> views = new ArrayList<>();
            Map<String, DocumentNumberStore.Series> baseRows = new LinkedHashMap<>();
            Set<String> materialized = new HashSet<>();
            for (DocumentNumberStore.Series row : rows) {
                if (row.partition()
                       .isEmpty()) {
                    baseRows.put(row.series(), row);
                }
                materialized.add(row.series() + "|" + row.partition());
                Map<String, String> labels = labelsBySeries.getOrDefault(row.series(), Map.of());
                views.add(new SeriesView(row.series(), row.partition(), labels.get(row.partition()), row.prefix(), row.size(),
                        row.counter(), row.counter() + 1, DocumentNumberService.render(row.prefix(), row.size(), row.counter() + 1),
                        partitionedSeries.contains(row.series()), false));
            }
            // VIRTUAL rows: every declared partition value with no materialized row yet, rendered
            // with the base row's shape and a fresh sequence - saving one provisions it.
            for (Map.Entry<String, Map<String, String>> entry : labelsBySeries.entrySet()) {
                DocumentNumberStore.Series base = baseRows.get(entry.getKey());
                if (base == null) {
                    continue; // the series is declared but not provisioned for this tenant yet
                }
                for (Map.Entry<String, String> value : entry.getValue()
                                                            .entrySet()) {
                    if (materialized.contains(entry.getKey() + "|" + value.getKey())) {
                        continue;
                    }
                    // A virtual row previews exactly what its first allocation will materialize: the
                    // base row's shape AND counter (the base is the tenant's seedable template).
                    views.add(new SeriesView(entry.getKey(), value.getKey(), value.getValue(), base.prefix(), base.size(), base.counter(),
                            base.counter() + 1, DocumentNumberService.render(base.prefix(), base.size(), base.counter() + 1), true, true));
                }
            }
            return ResponseEntity.ok(views);
        } catch (SQLException ex) {
            LOGGER.error("Failed to list the document-number series", ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /**
     * Every partition value a series can be partitioned by, with its label. A series partitioned by
     * several relations (#9322) has one value per combination of the sources' values, keyed by the
     * components joined the way an allocation joins them and labelled by the components' labels joined
     * with a slash - "Main desk / Cash receipt order".
     */
    private Map<String, String> partitionLabels(List<NumberSeriesDeclaration.PartitionSource> sources) throws SQLException {
        Map<String, String> combined = null;
        for (NumberSeriesDeclaration.PartitionSource source : sources) {
            Map<String, String> next = new LinkedHashMap<>();
            for (DocumentNumberStore.PartitionValue value : service.partitionSource(source.table(), source.key(), source.label())) {
                if (combined == null) {
                    next.put(value.value(), value.label());
                    continue;
                }
                for (Map.Entry<String, String> prefix : combined.entrySet()) {
                    next.put(prefix.getKey() + DocumentNumberService.PARTITION_SEPARATOR + value.value(),
                            prefix.getValue() + LABEL_SEPARATOR + value.label());
                }
            }
            combined = next;
        }
        return combined;
    }

    /** Set the next value a series will allocate. */
    @PutMapping
    public ResponseEntity<Void> setNext(@RequestBody SetNextRequest request) {
        requireSeries(request == null ? null : request.series());
        try {
            service.setNext(request.series(), request.partition(), request.next());
            return ResponseEntity.noContent()
                                 .build();
        } catch (IllegalStateException ex) {
            throw notDeclared(request.series(), ex);
        } catch (SQLException ex) {
            LOGGER.error("Failed to set the counter of the document-number series [{}]", request.series(), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /** Set a series' shape: the literal prefix and the total rendered width. */
    @PutMapping("/shape")
    public ResponseEntity<Void> setShape(@RequestBody SetShapeRequest request) {
        requireSeries(request == null ? null : request.series());
        requireShape(request.prefix(), request.size());
        try {
            service.setShape(request.series(), request.partition(), request.prefix(), request.size());
            return ResponseEntity.noContent()
                                 .build();
        } catch (IllegalStateException ex) {
            throw notDeclared(request.series(), ex);
        } catch (SQLException ex) {
            LOGGER.error("Failed to set the shape of the document-number series [{}]", request.series(), ex);
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    private static void requireSeries(String series) {
        if (series == null || series.isBlank()) {
            throw Refusal.badRequest("application-core:refusals.numbering.seriesRequired", "Choose a number series.")
                         .about("series");
        }
    }

    /**
     * The settings page's own wording of {@link DocumentNumberService#validateShape}, which words it
     * for the {@code .numbers} artefact it also validates.
     */
    private static void requireShape(String prefix, int size) {
        int prefixLength = prefix == null ? 0 : prefix.length();
        if (size <= prefixLength) {
            throw Refusal.badRequest("application-core:refusals.numbering.sizeTooSmall",
                    "Make the total width larger than the prefix, so the number has room for its digits.")
                         .about("size");
        }
        if (size > DocumentNumberService.MAX_SIZE) {
            throw Refusal.badRequest("application-core:refusals.numbering.sizeTooLarge", "The total width may be at most {max}.", "max",
                    DocumentNumberService.MAX_SIZE)
                         .about("size");
        }
    }

    /** A partition of a series this tenant has no base row of: the series is not declared here. */
    private static Refusal notDeclared(String series, IllegalStateException cause) {
        return Refusal.conflict("application-core:refusals.numbering.seriesNotDeclared",
                "The number series {series} is not declared for this tenant.", "series", series)
                      .causedBy(cause);
    }

    /**
     * Request body for setting a series' next value.
     *
     * @param series the series identity
     * @param partition the partition value ({@code ""}/{@code null} when unpartitioned)
     * @param next the next value the series should allocate
     */
    record SetNextRequest(String series, String partition, long next) {
    }

    /**
     * Request body for setting a series' shape.
     *
     * @param series the series identity
     * @param partition the partition value ({@code ""}/{@code null} when unpartitioned)
     * @param prefix the literal prefix - an EMPTY string is meaningful (no prefix at all)
     * @param size the total rendered width
     */
    record SetShapeRequest(String series, String partition, String prefix, int size) {
    }

    /**
     * One series as the settings page sees it.
     *
     * @param series the series identity
     * @param partition the partition value
     * @param prefix the literal prefix
     * @param size the total rendered width
     * @param counter the last allocated value
     * @param next the value the next document will get
     * @param example the next number as it will actually render - so an administrator sees the effect
     *        of a prefix or width change without issuing a document
     * @param partitionLabel the partition's display label from the declared partition source, or
     *        {@code null} when the series declares none / the value is not in the source
     * @param partitioned whether the series has partition rows or declares a partition source - the
     *        base row of a partitioned series is only the shape template new partitions inherit, so its
     *        counter is not editable
     * @param virtual whether the row is not materialized yet - a declared partition value that has
     *        never allocated; saving it provisions the row (an operator seeds a partition's starting
     *        number BEFORE its first document)
     */
    record SeriesView(String series, String partition, String partitionLabel, String prefix, int size, long counter, long next,
            String example, boolean partitioned, boolean virtual) {
    }
}
