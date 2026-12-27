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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import org.eclipse.dirigible.components.data.management.TestConfig;
import org.eclipse.dirigible.components.data.sources.domain.DataSource;
import org.eclipse.dirigible.components.data.sources.repository.DataSourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * What the SQL endpoints answer and what they leave in the database (#9888), the same on every
 * database: a subclass gives the data source.
 */
@WithMockUser(roles = {"ADMINISTRATOR"})
@SpringBootTest(classes = AbstractSqlEndpointsTest.TestConfiguration.class)
@AutoConfigureMockMvc
abstract class AbstractSqlEndpointsTest {

    private static final String KEYS = "application-core:refusals.dataManagement.";

    private static final String INSERT = "INSERT INTO \"PROBE\" (\"NAME\", \"AMOUNT\") VALUES ";

    @Autowired
    private DataSourceRepository datasourceRepository;

    @Autowired
    private MockMvc mockMvc;

    @SpringBootApplication(scanBasePackages = "org.eclipse.dirigible.components")
    @Import(TestConfig.class)
    @EntityScan("org.eclipse.dirigible.components")
    static class TestConfiguration {
    }

    /** The data source under test, by a name of its own. */
    abstract DataSource dataSource();

    /** Committed, not in a test transaction: the statement runs on the request's async thread. */
    @BeforeEach
    void setup() throws Exception {
        DataSource dataSource = dataSource();
        Optional<DataSource> registered = datasourceRepository.findByName(dataSource.getName());
        if (registered.isEmpty()) {
            datasourceRepository.save(dataSource);
        } else if (!dataSource.getUrl()
                              .equals(registered.get()
                                                .getUrl())) {
            // the registration outlives the run, a container's port does not
            registered.get()
                      .setUrl(dataSource.getUrl());
            datasourceRepository.save(registered.get());
        }
        ok("update", "DROP TABLE IF EXISTS \"PROBE\"; DROP TABLE IF EXISTS \"PROBE_OTHER\"; "
                + "CREATE TABLE \"PROBE\" (\"NAME\" VARCHAR(20), \"AMOUNT\" INTEGER); " + INSERT + "('first', 1)");
    }

    @Test
    void aQueryAskedForAsTextAnswersATable() throws Exception {
        String table = ok("query", "SELECT \"NAME\", \"AMOUNT\" AS \"HOW_MANY\" FROM \"PROBE\"", MediaType.TEXT_PLAIN);

        List<String> lines = table.lines()
                                  .toList();
        assertEquals(3, lines.size(), table);
        assertTrue(lines.get(0)
                        .matches("\\|NAME +\\|HOW_MANY *\\|"),
                table);
        assertTrue(lines.get(2)
                        .matches("\\|first +\\|1 +\\|"),
                table);
    }

    @Test
    void aSemicolonInsideALiteralANameOrACommentDoesNotEndTheStatement() throws Exception {
        assertEquals("[{\"X;Y\":\"a;b\"}]", ok("query", "SELECT /* one; */ 'a;b' AS \"X;Y\" -- two; three"));

        ok("update", INSERT + "('ok', 2); " + INSERT + "('a;b', 3);");

        assertEquals("first,ok,a;b", names());
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE \"PROBE\" SET \"AMOUNT\" = 99", "/* raise */ update \"PROBE\" SET \"AMOUNT\" = 99",
            "DROP TABLE \"PROBE\"", "SELECT 1; DELETE FROM \"PROBE\""})
    void aChangeSentAsAQueryIsRefusedBeforeAnythingRuns(String change) throws Exception {
        send("query", change, MediaType.APPLICATION_JSON).andExpect(status().isBadRequest())
                                                         .andExpect(jsonPath("$.messageKey").value(KEYS + "notAQuery"));

        assertEquals("1", amounts());
    }

    /** Not known by its first word, so the database is asked - and what it did is taken back. */
    @Test
    void aStatementThatTurnsOutNotToBeAQueryLeavesTheDataAsItWas() throws Exception {
        send("query", changeInDisguise(), MediaType.APPLICATION_JSON).andExpect(status().isBadRequest())
                                                                     .andExpect(jsonPath("$.messageKey").value(KEYS + "statementFailed"));

        assertEquals("1", amounts());
    }

    /** A change of PROBE.AMOUNT that does not start with a verb of change and gives no result set. */
    abstract String changeInDisguise();

    @Test
    void executeRunsAChangeAndAnswersTheNumberOfRows() throws Exception {
        ok("update", INSERT + "('second', 1)");

        assertEquals("2", ok("execute", "UPDATE \"PROBE\" SET \"AMOUNT\" = 99"));

        assertEquals("99,99", amounts());
    }

    @Test
    void executeRunsADefinitionAndAQuery() throws Exception {
        assertEquals("0", ok("execute", "CREATE TABLE \"PROBE_OTHER\" (\"ID\" INTEGER)"));
        assertEquals("[]", ok("execute", "SELECT \"ID\" FROM \"PROBE_OTHER\""));
    }

    @Test
    void executeAnswersTheRowsOfAScriptAndThenTheNumberOfRowsChanged() throws Exception {
        assertEquals("3", ok("execute", INSERT + "('second', 2); UPDATE \"PROBE\" SET \"AMOUNT\" = 5"));
        assertEquals("[{\"AMOUNT\":5},{\"AMOUNT\":5}]2",
                ok("execute", "SELECT \"AMOUNT\" FROM \"PROBE\"; DELETE FROM \"PROBE\"").replace("\"5\"", "5"));
    }

    @Test
    void aScriptThatFailsInTheMiddleSaysWhichStatementsWereApplied() throws Exception {
        for (String operation : List.of("update", "execute")) {
            send(operation, INSERT + "('second', 2); " + INSERT + "('bad', 'x'); " + INSERT + "('third', 3)",
                    MediaType.APPLICATION_JSON).andExpect(status().isBadRequest())
                                               .andExpect(jsonPath("$.messageKey").value(KEYS + "scriptPartlyApplied"))
                                               .andExpect(jsonPath("$.messageParams.applied").value("1, 3"))
                                               .andExpect(jsonPath("$.messageParams.failed").value("2"))
                                               .andExpect(jsonPath("$.messageParams.reason").isNotEmpty());
        }

        assertEquals("first,second,third,second,third", names());
    }

    @Test
    void aScriptWithNothingAppliedSaysSo() throws Exception {
        String script = INSERT + "('bad', 'x'); " + INSERT + "('bad', 'y')";

        send("update", script, MediaType.APPLICATION_JSON).andExpect(status().isBadRequest())
                                                          .andExpect(jsonPath("$.messageKey").value(KEYS + "scriptNotApplied"));

        assertEquals("first", names());
    }

    /** The first statement's rows must not go out as a success before the second one is known. */
    @Test
    void aFailureAfterAStatementThatGaveRowsIsStillARefusal() throws Exception {
        send("query", "SELECT \"NAME\" FROM \"PROBE\"; SELECT * FROM \"NO_SUCH_TABLE\"",
                MediaType.APPLICATION_JSON).andExpect(status().isBadRequest())
                                           .andExpect(jsonPath("$.messageParams.failed").value("2"));
    }

    private String names() throws Exception {
        return column("NAME");
    }

    private String amounts() throws Exception {
        return column("AMOUNT");
    }

    /** The column's values in the order they were written, as CSV without its header and quotes. */
    private String column(String name) throws Exception {
        return String.join(",", ok("query", "SELECT \"" + name + "\" FROM \"PROBE\"", new MediaType("text", "csv")).replace("\"", "")
                                                                                                                   .lines()
                                                                                                                   .skip(1)
                                                                                                                   .toList());
    }

    private String ok(String operation, String sql) throws Exception {
        return ok(operation, sql, MediaType.APPLICATION_JSON);
    }

    private String ok(String operation, String sql, MediaType accept) throws Exception {
        return send(operation, sql, accept).andExpect(status().isOk())
                                           .andReturn()
                                           .getResponse()
                                           .getContentAsString(StandardCharsets.UTF_8);
    }

    private ResultActions send(String operation, String sql, MediaType accept) throws Exception {
        MvcResult started = mockMvc.perform(
                post("/services/data/{datasource}/{operation}", dataSource().getName(), operation).contentType(MediaType.TEXT_PLAIN)
                                                                                                  .accept(accept)
                                                                                                  .content(sql)
                                                                                                  .with(csrf()))
                                   .andExpect(request().asyncStarted())
                                   .andReturn();
        return mockMvc.perform(asyncDispatch(started));
    }
}
