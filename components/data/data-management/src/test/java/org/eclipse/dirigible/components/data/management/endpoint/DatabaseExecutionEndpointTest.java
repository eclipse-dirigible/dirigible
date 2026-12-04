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

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.eclipse.dirigible.components.data.sources.domain.DataSource;
import org.eclipse.dirigible.components.data.sources.repository.DataSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * A statement the database refuses is a refusal whose reason is the driver's message (#9059): it
 * surfaces while the result is streamed, and still reaches the person as the platform's error body.
 */
@WithMockUser(roles = {"ADMINISTRATOR"})
@ExtendWith(SpringExtension.class)
@SpringBootTest
@AutoConfigureMockMvc
@ComponentScan(basePackages = {"org.eclipse.dirigible.components"})
@EntityScan("org.eclipse.dirigible.components")
class DatabaseExecutionEndpointTest {

    @Autowired
    private DataSourceRepository datasourceRepository;

    @Autowired
    private MockMvc mockMvc;

    @SpringBootApplication
    static class TestConfiguration {
    }

    /** Committed, not in a test transaction: the statement runs on the request's async thread. */
    @BeforeEach
    void setup() {
        if (datasourceRepository.findByName("ExecutionDB")
                                .isEmpty()) {
            datasourceRepository.save(new DataSource("/test/ExecutionDB.datasource", "ExecutionDB", "", "org.h2.Driver",
                    "jdbc:h2:mem:execution;DB_CLOSE_DELAY=-1", "sa", ""));
        }
    }

    @Test
    void aStatementTheDatabaseRefusesIsARefusalWithTheDriversReason() throws Exception {
        MvcResult started = mockMvc.perform(post("/services/data/{datasource}/update", "ExecutionDB").contentType(MediaType.TEXT_PLAIN)
                                                                                                     .accept(MediaType.APPLICATION_JSON)
                                                                                                     .content("NOT A STATEMENT")
                                                                                                     .with(csrf()))
                                   .andExpect(request().asyncStarted())
                                   .andReturn();

        mockMvc.perform(asyncDispatch(started))
               .andExpect(status().isBadRequest())
               .andExpect(jsonPath("$.messageKey").value("application-core:refusals.dataManagement.statementFailed"))
               .andExpect(jsonPath("$.message").value(startsWith("The statement failed: ")))
               .andExpect(jsonPath("$.messageParams.reason").value(startsWith("Syntax error")));
    }
}
