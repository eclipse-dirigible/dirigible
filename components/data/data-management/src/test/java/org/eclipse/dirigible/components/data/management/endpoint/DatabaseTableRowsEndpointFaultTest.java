/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.management.endpoint;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.eclipse.dirigible.components.data.management.service.DatabaseTableRowsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A failure of the platform itself is answered 500 (#9096), with its message for the developer who
 * reads it in the IDE - and with nothing when it has none, never the exception's class name.
 */
@WithMockUser(roles = {"ADMINISTRATOR"})
@ExtendWith(SpringExtension.class)
@SpringBootTest
@AutoConfigureMockMvc
@ComponentScan(basePackages = {"org.eclipse.dirigible.components"})
@EntityScan("org.eclipse.dirigible.components")
class DatabaseTableRowsEndpointFaultTest {

    private static final String URL = "/services/js/view-databases/js/databaseTable.js/{datasource}/{schema}/{table}";

    @MockitoBean
    private DatabaseTableRowsService rowsService;

    @Autowired
    private MockMvc mockMvc;

    @SpringBootApplication
    static class TestConfiguration {
    }

    @Test
    void a_failure_of_the_platform_is_a_500_with_its_message() throws Exception {
        when(rowsService.findAll(any(), any(), any())).thenThrow(new IllegalStateException("The connection was lost"));

        mockMvc.perform(get(URL, "AnyDB", "PUBLIC", "VA=="))
               .andExpect(status().isInternalServerError())
               .andExpect(jsonPath("$.error").value("Failed to fetch rows"))
               .andExpect(jsonPath("$.details").value("The connection was lost"));
    }

    @Test
    void a_failure_without_a_message_names_no_class() throws Exception {
        when(rowsService.findAll(any(), any(), any())).thenThrow(new NullPointerException());

        mockMvc.perform(get(URL, "AnyDB", "PUBLIC", "VA=="))
               .andExpect(status().isInternalServerError())
               .andExpect(jsonPath("$.error").value("Failed to fetch rows"))
               .andExpect(jsonPath("$.details").doesNotExist());
    }
}
