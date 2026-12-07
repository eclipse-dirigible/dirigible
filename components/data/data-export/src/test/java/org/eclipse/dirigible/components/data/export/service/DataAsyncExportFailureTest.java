/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.export.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.data.export.domain.Export;
import org.eclipse.dirigible.components.data.export.domain.ExportStatus;
import org.eclipse.dirigible.components.data.sources.domain.DataSource;
import org.eclipse.dirigible.components.data.sources.repository.DataSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/**
 * A failed asynchronous export records why it failed as data, never an exception's text (#9099).
 */
@ExtendWith(SpringExtension.class)
@SpringBootTest
@ComponentScan(basePackages = {"org.eclipse.dirigible.components"})
@EntityScan("org.eclipse.dirigible.components")
class DataAsyncExportFailureTest {

    private static final String DATA_SOURCE = "AsyncExportFailureDB";

    @Autowired
    private DataSourceRepository dataSourceRepository;

    @Autowired
    private DataAsyncExportService dataAsyncExportService;

    @Autowired
    private ExportService exportService;

    @SpringBootApplication
    static class TestConfiguration {
    }

    /**
     * Committed, not in a test transaction: the export runs on its own threads. The export records
     * outlive a run in the file-backed system database, so they are cleared first.
     */
    @BeforeEach
    void setup() {
        exportService.deleteAll();
        if (dataSourceRepository.findByName(DATA_SOURCE)
                                .isEmpty()) {
            dataSourceRepository.save(new DataSource("/test/" + DATA_SOURCE + ".datasource", DATA_SOURCE, "", "org.h2.Driver",
                    "jdbc:h2:mem:async-export-failure;DB_CLOSE_DELAY=-1", "sa", ""));
        }
    }

    /**
     * The refused statement leaves an empty stream behind, which the storage takes as a finished
     * document; the export is FAILED all the same, and keeps the database's words only.
     */
    @Test
    void a_statement_the_database_refuses_records_the_drivers_reason() throws Exception {
        dataAsyncExportService.exportStatement(DATA_SOURCE, "SELECT * FROM \"async_export_no_such_table\"", Optional.empty(),
                Optional.of("asyncrefused"));

        Export export = settled("asyncrefused");
        assertThat(export.getStatus()).isEqualTo(ExportStatus.FAILED);
        assertThat(export.getMessage()).contains("async_export_no_such_table")
                                       .doesNotStartWith("The statement failed");
    }

    @Test
    void a_statement_the_database_answers_is_a_finished_export() throws Exception {
        dataAsyncExportService.exportStatement(DATA_SOURCE, "SELECT 1 AS ONE", Optional.empty(), Optional.of("asyncfinished"));

        Export export = settled("asyncfinished");
        assertThat(export.getStatus()).isEqualTo(ExportStatus.FINISHED);
        assertThat(export.getMessage()).isNull();
    }

    /** The export by that name, once it is no longer running. */
    private Export settled(String name) throws InterruptedException {
        for (int attempt = 0; attempt < 100; attempt++) {
            List<Export> exports = exportService.findAll()
                                                .stream()
                                                .filter(export -> export.getName()
                                                                        .contains(name))
                                                .toList();
            if (!exports.isEmpty() && exports.get(0)
                                             .getStatus() != ExportStatus.TRIGGRED) {
                return exports.get(0);
            }
            Thread.sleep(100);
        }
        throw new AssertionError("the export [" + name + "] did not settle");
    }
}
