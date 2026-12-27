/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.database.sql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Named.named;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.Named;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class SqlScriptTest {

    @Test
    void semicolonsCutAScript() {
        assertEquals(List.of("SELECT 1", "SELECT 2", "SELECT 3"), split("SELECT 1; SELECT 2;; \n SELECT 3 ;\n"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SELECT 'a;b'", "SELECT 'it''s; one'", "SELECT 'a\\' || ';'", "SELECT E'it\\'s; one'", "SELECT 1 AS \"a;b\"",
            "SELECT 1 AS `a;b`", "SELECT 1 -- one; it's\n + 1", "SELECT /* one; it's */ 1", "SELECT /* a /* b */ ; */ 1", "SELECT $$a;b$$",
            "SELECT $x$a;$$;b$x$", "SELECT 'open; ended"})
    void aSemicolonThatIsNotCodeEndsNothing(String statement) {
        assertEquals(List.of(statement), split(statement));
    }

    /** The rest is not passed over in silence: the database gets it and refuses it. */
    @Test
    void anUnterminatedCommentIsLeftForTheDatabase() {
        assertEquals(List.of("SELECT 1", "/* open", "SELECT 2"), split("SELECT 1; /* open; SELECT 2"));
    }

    @Test
    void theStatementAfterAQuotedSemicolonIsItsOwn() {
        assertEquals(List.of("SELECT 'a;b'", "SELECT \"c;d\"", "SELECT $$e;f$$", "SELECT a$1", "SELECT b$1"),
                split("SELECT 'a;b'; SELECT \"c;d\"; SELECT $$e;f$$; SELECT a$1; SELECT b$1"));
    }

    @Test
    void aPartWithNothingButCommentsIsNotAStatement() {
        assertEquals(List.of("SELECT 1"), split("SELECT 1; -- done; really\n /* and; done */"));
        assertEquals(List.of(), split(" \n"));
    }

    @Test
    void aScriptOfProceduresIsCutByLinesOfDashes() {
        String first = "CREATE PROCEDURE one AS BEGIN SELECT 3 - 1; SELECT '--'; -- a note\n END;";
        String second = "CREATE PROCEDURE two AS BEGIN SELECT 2; END;";

        assertEquals(List.of(first, second), split(first + "\n--\n" + second + " -- \n"));
    }

    @Test
    void aProcedureNamedInALiteralDoesNotChangeTheDelimiter() {
        assertEquals(List.of("SELECT 'create procedure'", "SELECT 2"), split("SELECT 'create procedure'; SELECT 2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"UPDATE t SET a = 1", "-- note\n delete from t", "insert into t values (1) returning id",
            "CREATE TABLE t (a int)", "WITH gone AS (DELETE FROM t RETURNING id) SELECT * FROM gone"})
    void aChangeIsKnownByItsWords(String statement) {
        assertEquals(true, isChange(statement));
    }

    @ParameterizedTest
    @ValueSource(strings = {"SELECT * FROM t FOR UPDATE", "SELECT 'update t'", "/* update */ SELECT 1", "VALUES (1)", "SHOW TABLES",
            "WITH a AS (SELECT '(delete from t)' AS x) SELECT * FROM a FOR UPDATE", "SELECT update_date FROM t", "{\"find\": \"t\"}"})
    void aQueryIsNotAChange(String statement) {
        assertEquals(false, isChange(statement));
    }

    /** The text comes from a request: none may take more than linear time. */
    @ParameterizedTest
    @MethodSource("longTexts")
    void aLongTextIsReadInLinearTime(String text) {
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> SqlScript.split(text)
                                                                        .forEach(SqlScript.Statement::isChange));
    }

    static Stream<Named<String>> longTexts() {
        int times = 200_000;
        return Stream.of(named("expressions without WITH", "WITHb" + "(UPDATE ".repeat(times)),
                named("expressions without a change", "WITH " + "(UPDATE".repeat(times)),
                named("parentheses", "WITH " + "( ".repeat(times)), named("white space", "WITH (INSERT" + " ".repeat(times) + "x"),
                named("open comments", "/*".repeat(times)), named("open comments between quotes", "/*" + "'/*' */*".repeat(times)),
                named("open dollar quotes", IntStream.range(0, times)
                                                     .mapToObj(i -> "$a" + i + "$ ")
                                                     .collect(Collectors.joining())),
                named("quotes", "'\"`".repeat(times)), named("statements", "SELECT 1;".repeat(times)));
    }

    private static boolean isChange(String statement) {
        return SqlScript.split(statement)
                        .get(0)
                        .isChange();
    }

    private static List<String> split(String text) {
        return SqlScript.split(text)
                        .stream()
                        .map(statement -> statement.sql()
                                                   .trim())
                        .toList();
    }
}
