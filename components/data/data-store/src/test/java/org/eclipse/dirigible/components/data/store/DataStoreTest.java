/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.apache.commons.io.IOUtils;
import org.eclipse.dirigible.commons.api.helpers.GsonHelper;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.base.tenant.DefaultTenant;
import org.eclipse.dirigible.components.base.tenant.Tenant;
import org.eclipse.dirigible.components.base.tenant.TenantContext;
import org.eclipse.dirigible.components.data.sources.config.DataSourceConfig;
import org.eclipse.dirigible.components.data.sources.domain.DataSource;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.sources.repository.DataSourceRepository;
import org.eclipse.dirigible.components.data.store.config.CurrentTenantIdentifierResolverImpl;
import org.eclipse.dirigible.components.data.store.config.MultiTenantConnectionProviderImpl;
import org.eclipse.dirigible.components.database.DirigibleDataSource;
import org.eclipse.dirigible.components.initializers.SynchronousSpringEventsConfig;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.support.AnnotationConfigContextLoader;
import org.springframework.transaction.annotation.Transactional;

import com.google.gson.JsonElement;
import com.google.gson.JsonSyntaxException;

/**
 * The Class ObjectStoreTest.
 */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ComponentScan(basePackages = {"org.eclipse.dirigible.components"})
@EntityScan("org.eclipse.dirigible.components")
@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = {SynchronousSpringEventsConfig.class, DataSourceConfig.class}, loader = AnnotationConfigContextLoader.class)
@Transactional
@TestInstance(Lifecycle.PER_CLASS)
public class DataStoreTest {

    /** The datasource repository. */
    @Autowired
    private DataSourceRepository datasourceRepository;

    @Autowired
    private DataSourcesManager datasourcesManager;

    /** The object store. */
    private DataStore dataStore;

    private DirigibleDataSource dataSource;

    @MockitoBean
    private TenantContext tenantContext;

    @MockitoBean
    @DefaultTenant
    private Tenant defaultTenant;

    /**
     * Setup.
     *
     * @throws Exception the exception
     */
    @BeforeAll
    public void setup() throws Exception {
        Configuration.set("DIRIGIBLE_DATABASE_DATASOURCE_NAME_DEFAULT", "StoreDB");
        // this runs outside the test transactions, so an earlier run's StoreDB stays in the file-backed
        // SystemDB and saving it again violates its unique key
        datasourceRepository.findByName("StoreDB")
                            .ifPresent(datasourceRepository::delete);
        DataSource datasource = new DataSource("/test/StoreDB.datasource", "StoreDB", "", "org.h2.Driver",
                "jdbc:h2:mem:StoreDB;DB_CLOSE_DELAY=-1", "sa", "");
        datasourceRepository.save(datasource);
        dataSource = datasourcesManager.getDataSource("StoreDB");
        assertNotNull(dataSource);
        setupMocks();
        String mappingCustomer =
                IOUtils.toString(DataStoreTest.class.getResourceAsStream("/typescript/CustomerEntity.ts"), StandardCharsets.UTF_8);
        String mappingCustomerAddress =
                IOUtils.toString(DataStoreTest.class.getResourceAsStream("/typescript/CustomerAddressEntity.ts"), StandardCharsets.UTF_8);
        String mappingOrder =
                IOUtils.toString(DataStoreTest.class.getResourceAsStream("/typescript/OrderEntity.ts"), StandardCharsets.UTF_8);
        String mappingOrderItem =
                IOUtils.toString(DataStoreTest.class.getResourceAsStream("/typescript/OrderItemEntity.ts"), StandardCharsets.UTF_8);

        dataStore.addMapping("Customer", mappingCustomer);
        dataStore.addMapping("CustomerAddress", mappingCustomerAddress);
        dataStore.addMapping("Order", mappingOrder);
        dataStore.addMapping("OrderItem", mappingOrderItem);
        dataStore.addMapping("Audited",
                IOUtils.toString(DataStoreTest.class.getResourceAsStream("/typescript/AuditedEntity.ts"), StandardCharsets.UTF_8));
        dataStore.recreate();
    }

    @AfterAll
    public void cleanup() {
        Configuration.set("DIRIGIBLE_DATABASE_DATASOURCE_NAME_DEFAULT", "DefaultDB");
    }

    private void setupMocks() {
        CurrentTenantIdentifierResolverImpl tenantIdentifier = new CurrentTenantIdentifierResolverImpl(tenantContext);
        MultiTenantConnectionProviderImpl connectionProvider =
                new MultiTenantConnectionProviderImpl(this.datasourcesManager, this.dataSource);
        dataStore = new DataStore(this.dataSource, this.datasourcesManager, connectionProvider, tenantIdentifier);
    }

    /**
     * Save object.
     */
    @Test
    public void save() {
        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";

            dataStore.save("Customer", json);

            List list = dataStore.list("Customer");
            System.err.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertThat(list).hasSize(1);
            assertNotNull(list.get(0));
            assertEquals("John", ((Map) list.get(0)).get("name"));

            Map object = dataStore.get("Customer", ((Long) ((Map) list.get(0)).get("id")));
            System.out.println(JsonHelper.toJson(object));

            assertNotNull(object);
            assertEquals("John", object.get("name"));
        } finally {
            cleanupCustomers();
        }


    }

    /**
     * An update keeps the stored creation stamp, whether the payload omits it or sends another one.
     */
    @Test
    public void updateKeepsTheCreationStamp() {
        try {
            Long id = (Long) dataStore.save("Audited", "{\"name\":\"original\"}");
            Map stored = dataStore.get("Audited", id);
            Object createdAt = stored.get("createdAt");
            Object createdBy = stored.get("createdBy");
            assertNotNull(createdAt);
            assertNotNull(createdBy);

            dataStore.update("Audited", "{\"id\":" + id + ",\"name\":\"omitted\"}");
            Map omitted = dataStore.get("Audited", id);
            assertEquals("omitted", omitted.get("name"));
            assertEquals(createdAt, omitted.get("createdAt"));
            assertEquals(createdBy, omitted.get("createdBy"));

            dataStore.update("Audited",
                    "{\"id\":" + id + ",\"name\":\"sent\",\"createdAt\":\"2000-01-01T00:00:00Z\",\"createdBy\":\"someone-else\"}");
            Map sent = dataStore.get("Audited", id);
            assertEquals("sent", sent.get("name"));
            assertEquals(createdAt, sent.get("createdAt"));
            assertEquals(createdBy, sent.get("createdBy"));
        } finally {
            dataStore.list("Audited")
                     .forEach(row -> dataStore.delete("Audited", (Long) ((Map) row).get("id")));
        }
    }

    /**
     * Criteria.
     */
    @Test
    public void criteria() {
        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\"}";
            dataStore.save("Customer", json);

            List list = dataStore.list("Customer");
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(3, list.size());
        } finally {
            cleanupCustomers();
        }
    }

    public void cleanupCustomers() {
        List list;
        list = dataStore.list("Customer");
        for (Object element : list) {
            dataStore.delete("Customer", ((Long) ((Map) element).get("id")));
        }
        list = dataStore.list("Customer");
        assertNotNull(list);
        assertEquals(0, list.size());
    }

    public void cleanupCustomerAddresses() {
        List list;
        list = dataStore.list("CustomerAddress");
        for (Object element : list) {
            dataStore.delete("CustomerAddress", ((Long) ((Map) element).get("id")));
        }
        list = dataStore.list("CustomerAddress");
        assertNotNull(list);
        assertEquals(0, list.size());
    }

    /**
     * ManyToOne use in object.
     */
    @Test
    public void manyToOne() {
        try {
            String customer = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";

            Object customerId = dataStore.save("Customer", customer);

            customer = "{\"id\":" + Long.parseLong(customerId.toString()) + ",\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";

            String customerAddress = "{\"customer\":" + customer + ",\"city\":\"Sofia\"}";

            dataStore.save("CustomerAddress", customerAddress);

            List listCustomers = dataStore.list("Customer");
            System.err.println(JsonHelper.toJson(listCustomers));

            assertNotNull(listCustomers);
            assertThat(listCustomers).hasSize(1);
            assertNotNull(listCustomers.get(0));
            assertEquals("John", ((Map) listCustomers.get(0)).get("name"));

            Map object = dataStore.get("Customer", ((Long) ((Map) listCustomers.get(0)).get("id")));
            System.out.println(JsonHelper.toJson(object));

            assertNotNull(object);
            assertEquals("John", object.get("name"));

            List listAddresses = dataStore.list("CustomerAddress");
            // System.err.println(JsonHelper.toJson(listAddresses));

            assertNotNull(listAddresses);
            assertThat(listAddresses).hasSize(1);
            assertNotNull(listAddresses.get(0));
            assertEquals("Sofia", ((Map) listAddresses.get(0)).get("city"));

        } finally {
            cleanupCustomerAddresses();
            cleanupCustomers();
        }
    }

    /**
     * OneToMany with a Bag in object.
     */
    @Test
    public void oneToMany() {

        try {

            String json = "{\"number\":\"001\",\"items\":[{\"name\":\"TV\"},{\"name\":\"Fridge\"}]}";
            dataStore.save("Order", json);

            List list = dataStore.list("Order");
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
            assertEquals("001", ((Map) list.get(0)).get("number"));
            assertEquals(2, ((List) ((Map) list.get(0)).get("items")).size());
            Map order001 = dataStore.get("Order", (Long) ((Map) list.get(0)).get("id"));
            System.out.println(JsonHelper.toJson(order001));
            assertEquals("TV", ((Map) ((List) order001.get("items")).get(0)).get("name"));
            dataStore.delete("Order", ((Long) ((Map) list.get(0)).get("id")));
        } finally {
            cleanupOrders();
        }
    }

    public void cleanupOrders() {
        List list;
        list = dataStore.list("Order");
        for (Object element : list) {
            dataStore.delete("Order", ((Long) ((Map) element).get("id")));
        }
        list = dataStore.list("Order");
        assertNotNull(list);
        assertEquals(0, list.size());
    }

    /**
     * Query object.
     *
     * @throws SQLException
     */
    @Test
    public void query() throws SQLException {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";

            dataStore.save("Customer", json);

            List list = dataStore.query("from Customer", null, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
            assertNotNull(list.get(0));
            assertEquals("John", ((Map) list.get(0)).get("name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Query native object.
     *
     * @throws SQLException
     */
    @Test
    public void queryNative() throws SQLException {
        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";

            dataStore.save("Customer", json);

            List list = dataStore.queryNative("select * from \"CUSTOMER\"", null, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
            assertNotNull(list.get(0));
            assertEquals("John", ((Map) list.get(0)).get("customer_name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Find by example.
     */
    @Test
    public void findByExample() {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\"}";
            dataStore.save("Customer", json);

            String example = "{\"name\":\"John\"}";

            List list = dataStore.findByExample("Customer", example, 10, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
        } finally {
            cleanupCustomers();
        }
    }

    /**
     * List with options.
     */
    @Test
    public void listWithOptions() {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\"}";
            dataStore.save("Customer", json);

            String options = "{\"conditions\":[{\"propertyName\":\"name\",\"operator\":\"LIKE\",\"value\":\"J%\"}],"
                    + "\"sorts\":[{\"propertyName\":\"name\",\"direction\":\"ASC\"}],\"limit\":\"100\"}";

            List list = dataStore.list("Customer", options);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(2, list.size());
        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Query object.
     *
     * @throws SQLException
     */
    @Test
    public void queryWithPrimitiveParameters() throws SQLException {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\"}";
            dataStore.save("Customer", json);

            Optional<JsonElement> params = parseOptionalJson("['M%']");

            List list = dataStore.query("from Customer where name like ?1", params, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
            assertNotNull(list.get(0));
            assertEquals("Matthias", ((Map) list.get(0)).get("name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Query object.
     *
     * @throws SQLException
     */
    @Test
    public void queryWithTypedParameters() throws SQLException {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\"}";
            dataStore.save("Customer", json);

            Optional<JsonElement> params = parseOptionalJson("[{'type':'VARCHAR','value':'M%'}]");

            List list = dataStore.query("from Customer where name like ?1", params, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
            assertNotNull(list.get(0));
            assertEquals("Matthias", ((Map) list.get(0)).get("name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Query object.
     *
     * @throws SQLException
     */
    @Test
    public void queryWithNamedParameters() throws SQLException {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\"}";
            dataStore.save("Customer", json);

            Optional<JsonElement> params = parseOptionalJson("[{'name':'customer_name','type':'VARCHAR','value':'M%'}]");

            List list = dataStore.queryNamed("from Customer where name like :customer_name", params, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(1, list.size());
            assertNotNull(list.get(0));
            assertEquals("Matthias", ((Map) list.get(0)).get("name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Query object.
     *
     * @throws SQLException
     */
    @Test
    public void queryWithParametersArray() throws SQLException {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\",\"industry\":\"Retail\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\",\"industry\":\"Utilities\"}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\",\"industry\":\"Wholesale\"}";
            dataStore.save("Customer", json);

            Optional<JsonElement> params = parseOptionalJson("[[\"Retail\", \"Wholesale\"]]");

            List list = dataStore.query("from Customer where industry in ?1", params, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(2, list.size());
            assertNotNull(list.get(0));
            assertEquals("John", ((Map) list.get(0)).get("name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * Query object.
     *
     * @throws SQLException
     */
    @Test
    public void queryWithParametersArrayNumbers() throws SQLException {

        try {
            String json = "{\"name\":\"John\",\"address\":\"Sofia, Bulgaria\",\"industry\":\"Retail\", \"segment\":1}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Jane\",\"address\":\"Varna, Bulgaria\",\"industry\":\"Utilities\", \"segment\":2}";
            dataStore.save("Customer", json);
            json = "{\"name\":\"Matthias\",\"address\":\"Berlin, Germany\",\"industry\":\"Wholesale\", \"segment\":3}";
            dataStore.save("Customer", json);

            Optional<JsonElement> params = parseOptionalJson("[[2, 3]]");

            List list = dataStore.query("from Customer where segment in ?1", params, 100, 0);
            System.out.println(JsonHelper.toJson(list));

            assertNotNull(list);
            assertEquals(2, list.size());
            assertNotNull(list.get(0));
            assertEquals("Jane", ((Map) list.get(0)).get("name"));

        } finally {
            cleanupCustomers();
        }
    }

    /**
     * A session factory left open stays in Hibernate's static registry and keeps the Spring context
     * reachable after it is closed (#7868).
     */
    @Test
    public void recreateAndDestroyCloseTheFactoriesTheyRelease() {
        SessionFactory replaced = dataStore.getSessionFactory();
        dataStore.incrementCounter();
        dataStore.recreate();
        SessionFactory current = dataStore.getSessionFactory();

        assertThat(replaced.isClosed()).isTrue();
        assertThat(current.isClosed()).isFalse();

        dataStore.destroy();

        assertThat(current.isClosed()).isTrue();
        // rebuilt on demand, so the other tests of this class still have a store
        assertThat(dataStore.getSessionFactory()
                            .isClosed()).isFalse();
    }

    static Optional<JsonElement> parseOptionalJson(String json) {
        try {
            return Optional.ofNullable(null == json ? null : GsonHelper.parseJson(json));
        } catch (JsonSyntaxException ex) {
            throw new IllegalArgumentException("Invalid json: " + json, ex);
        }
    }



    /**
     * The Class TestConfiguration.
     */
    @SpringBootApplication
    static class TestConfiguration {
    }

}
