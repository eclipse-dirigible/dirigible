/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.engine.java.controller.schema;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.CreatedAt;
import org.eclipse.dirigible.sdk.db.Entity;
import org.eclipse.dirigible.sdk.db.GeneratedValue;
import org.eclipse.dirigible.sdk.db.GenerationType;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.Transient;
import org.eclipse.dirigible.sdk.platform.Documentation;
import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class JsonSchemasTest {

    /** What the controller invoker answers with: ISO dates, as it is configured by default. */
    private static final ObjectMapper WIRE = JsonMapper.builder()
                                                       .build();

    @Test
    void anEntityIsDescribedByItsColumnsWithTypesRequiredOnesAndDescriptions() {
        ObjectNode schema = JsonSchemas.of(CustomerEntity.class);

        assertThat(schema.path("type")
                         .asString()).isEqualTo("object");
        assertThat(schema.path("description")
                         .asString()).isEqualTo("A customer of the shop");
        assertThat(names(schema.path("required"))).containsExactly("Id", "Name");

        JsonNode id = schema.path("properties")
                            .path("Id");
        assertThat(id.path("type")
                     .asString()).isEqualTo("integer");
        assertThat(id.path("format")
                     .asString()).isEqualTo("int32");
        assertThat(id.path("readOnly")
                     .asBoolean()).isTrue();

        JsonNode name = schema.path("properties")
                              .path("Name");
        // a response withholds a role-scoped value with null, also in a column that is not nullable
        assertThat(names(name.path("type"))).containsExactly("string", "null");
        assertThat(name.path("maxLength")
                       .asInt()).isEqualTo(100);
        assertThat(name.path("description")
                       .asString()).isEqualTo("The name the customer trades under");

        assertThat(schema.at("/properties/Balance/type/0")
                         .asString()).isEqualTo("number");
        assertThat(schema.at("/properties/Since/format")
                         .asString()).isEqualTo("date");
        assertThat(schema.at("/properties/CreatedAt/format")
                         .asString()).isEqualTo("date-time");
        assertThat(schema.at("/properties/CreatedAt/readOnly")
                         .asBoolean()).isTrue();
        assertThat(schema.at("/properties/Tags/type/0")
                         .asString()).isEqualTo("array");
        assertThat(schema.at("/properties/Tags/readOnly")
                         .asBoolean()).isTrue();
        assertThat(names(schema.at("/properties/Status/enum"))).containsExactly("ACTIVE", "BLOCKED", null);
    }

    @Test
    void theSchemaNamesExactlyThePropertiesTheInvokerWrites() {
        CustomerEntity customer = new CustomerEntity();
        customer.Id = 1;
        customer.Name = "Ada";
        assertThat(names(WIRE.valueToTree(customer)
                             .propertyNames())).containsExactlyInAnyOrderElementsOf(names(JsonSchemas.of(CustomerEntity.class)
                                                                                                     .path("properties")
                                                                                                     .propertyNames()));

        Order order = new Order(UUID.randomUUID(), List.of(new Line("tea", 2)), Instant.now(), true);
        assertThat(names(WIRE.valueToTree(order)
                             .propertyNames())).containsExactlyInAnyOrderElementsOf(names(JsonSchemas.of(Order.class)
                                                                                                     .path("properties")
                                                                                                     .propertyNames()));
    }

    @Test
    void aRecordRequiresEveryComponentAndDescribesNestedRecords() {
        ObjectNode schema = JsonSchemas.of(Order.class);

        assertThat(names(schema.path("required"))).containsExactly("number", "lines", "placedAt", "paid");
        assertThat(schema.at("/properties/number/format")
                         .asString()).isEqualTo("uuid");
        assertThat(schema.at("/properties/number/description")
                         .asString()).isEqualTo("The number printed on the invoice");
        // a primitive is never null
        assertThat(schema.at("/properties/paid/type")
                         .asString()).isEqualTo("boolean");
        JsonNode line = schema.at("/properties/lines/items");
        assertThat(line.path("type")
                       .asString()).isEqualTo("object");
        assertThat(line.at("/properties/quantity/type")
                       .asString()).isEqualTo("integer");
    }

    @Test
    void collectionsMapsAndOptionalsFollowTheirTypeArguments() {
        ObjectNode list = JsonSchemas.of(new TypeReference<List<CustomerEntity>>() {}.getType());
        assertThat(list.path("type")
                       .asString()).isEqualTo("array");
        assertThat(list.at("/items/properties/Id/type")
                       .asString()).isEqualTo("integer");

        ObjectNode counts = JsonSchemas.of(new TypeReference<Map<String, Long>>() {}.getType());
        assertThat(counts.at("/additionalProperties/type")
                         .asString()).isEqualTo("integer");
        assertThat(JsonSchemas.isOpen(counts)).isFalse();

        assertThat(names(JsonSchemas.of(new TypeReference<Optional<String>>() {}.getType())
                                    .path("type"))).containsExactly("string", "null");
    }

    @Test
    void aDateParameterIsAnIsoDate() {
        ObjectNode date = JsonSchemas.ofParameter(LocalDate.class);
        assertThat(date.path("type")
                       .asString()).isEqualTo("string");
        assertThat(date.path("format")
                       .asString()).isEqualTo("date");
        assertThat(JsonSchemas.ofParameter(Integer.class)).isEqualTo(JsonSchemas.of(Integer.class));
    }

    @Test
    void aTypeThatSaysNothingOfItsShapeIsOpen() {
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(Object.class))).isTrue();
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(new TypeReference<Map<String, Object>>() {}.getType()))).isTrue();
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(new TypeReference<List<Map<String, Object>>>() {}.getType()))).isTrue();
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(JsonNode.class))).isTrue();
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(ArrayList.class))).isTrue();

        assertThat(JsonSchemas.isOpen(JsonSchemas.of(String.class))).isFalse();
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(Status.class))).isFalse();
        assertThat(JsonSchemas.isOpen(JsonSchemas.of(Order.class))).isFalse();
    }

    @Test
    void aTypeContainingItselfEndsInAnObject() {
        ObjectNode schema = JsonSchemas.of(Category.class);

        assertThat(schema.at("/properties/name/type/0")
                         .asString()).isEqualTo("string");
        JsonNode parent = schema.at("/properties/parent");
        assertThat(names(parent.path("type"))).containsExactly("object", "null");
        assertThat(parent.has("properties")).isFalse();
    }

    private static List<String> names(JsonNode node) {
        List<String> names = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(element -> names.add(element.isNull() ? null : element.asString()));
        } else {
            names.add(node.asString());
        }
        return names;
    }

    private static List<String> names(Iterable<String> names) {
        List<String> list = new ArrayList<>();
        names.forEach(list::add);
        return list;
    }

    enum Status {
        ACTIVE, BLOCKED
    }

    @Entity(name = "CustomerEntity")
    @Documentation("A customer of the shop")
    public static class CustomerEntity {

        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        @Column(name = "CUSTOMER_ID")
        public Integer Id;

        @Column(name = "CUSTOMER_NAME", length = 100, nullable = false)
        @Documentation("The name the customer trades under")
        public String Name;

        @Column(name = "CUSTOMER_BALANCE", precision = 16, scale = 2, nullable = true)
        public BigDecimal Balance;

        @Column(name = "CUSTOMER_SINCE")
        public LocalDate Since;

        @CreatedAt
        @Column(name = "CUSTOMER_CREATED_AT")
        public Instant CreatedAt;

        @Column(name = "CUSTOMER_STATUS")
        public Status Status;

        @Transient
        public List<String> Tags;

        /** Not a property: static, and it takes an argument. */
        public static boolean isWithheldFromCaller(String property) {
            return "Status".equals(property);
        }
    }

    record Order(@Documentation("The number printed on the invoice") UUID number, List<Line> lines, Instant placedAt, boolean paid) {
    }

    record Line(String product, int quantity) {
    }

    public static class Category {

        public String name;

        public Category parent;
    }

}
