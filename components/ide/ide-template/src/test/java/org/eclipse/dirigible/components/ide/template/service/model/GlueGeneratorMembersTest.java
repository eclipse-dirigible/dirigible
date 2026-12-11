/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.ide.template.service.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

/**
 * The Java an identity entity's {@code members:} values become (#9180): the descriptor carries
 * data, and the expression is decided here.
 */
class GlueGeneratorMembersTest {

    @Test
    void aMemberFactReadsTheFirstFactWithAValue() {
        assertThat(expression(Map.of("field", "Name", "dataType", "VARCHAR", "kind", "fact", "facts", List.of("name", "email")))).isEqualTo(
                "member.firstOf(\"name\", \"email\")");
    }

    @Test
    void aLiteralIsWrittenInTheFieldsOwnJavaType() {
        assertThat(expression(Map.of("field", "Active", "dataType", "BOOLEAN", "kind", "literal", "value", "false"))).isEqualTo(
                "Boolean.FALSE");
        assertThat(expression(Map.of("field", "Grade", "dataType", "INTEGER", "kind", "literal", "value", "3"))).isEqualTo(
                "Integer.valueOf(\"3\")");
        assertThat(expression(Map.of("field", "Name", "dataType", "VARCHAR", "kind", "literal", "value", "Say \"hi\""))).isEqualTo(
                "\"Say \\\"hi\\\"\"");
    }

    @Test
    void nullEmptiesAndErasedIsUniqueToTheRecord() {
        assertThat(expression(Map.of("field", "Email", "dataType", "VARCHAR", "kind", "null"))).isEqualTo("null");
        assertThat(expression(Map.of("field", "Username", "dataType", "VARCHAR", "kind", "erased"))).isEqualTo("\"erased-\" + current.Id");
    }

    @Test
    void theAuthoredOrderIsKept() {
        List<Map<String, Object>> rendered =
                GlueGenerator.memberAssignments(List.of(Map.of("field", "B", "dataType", "VARCHAR", "kind", "null"),
                        Map.of("field", "A", "dataType", "VARCHAR", "kind", "null")), "Id");

        assertThat(rendered).extracting(member -> member.get("field"))
                            .containsExactly("B", "A");
    }

    private static Object expression(Map<String, Object> assignment) {
        return GlueGenerator.memberAssignments(List.of(assignment), "Id")
                            .get(0)
                            .get("expression");
    }
}
