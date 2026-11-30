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

import java.io.InputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.apache.commons.io.IOUtils;
import org.eclipse.dirigible.components.api.security.UserFacade;
import org.eclipse.dirigible.components.base.helpers.JsonHelper;
import org.eclipse.dirigible.components.data.sources.manager.DataSourcesManager;
import org.eclipse.dirigible.components.data.store.config.CurrentTenantIdentifierResolverImpl;
import org.eclipse.dirigible.components.data.store.config.MultiTenantConnectionProviderImpl;
import org.eclipse.dirigible.components.data.store.hbm.EntityToHbmMapper;
import org.eclipse.dirigible.components.data.store.hbm.HbmXmlDescriptor;
import org.eclipse.dirigible.components.data.store.model.EntityFieldMetadata;
import org.eclipse.dirigible.components.data.store.model.EntityMetadata;
import org.eclipse.dirigible.components.data.store.parser.EntityParser;
import org.eclipse.dirigible.components.database.params.ParametersSetter;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.Transaction;
import org.hibernate.boot.registry.StandardServiceRegistry;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.cfg.Configuration;
import org.hibernate.cfg.Environment;
import org.hibernate.query.NativeQuery;
import org.hibernate.query.Query;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;
import com.google.gson.JsonElement;

/**
 * The Class DataStore.
 */
@Component
@Scope("singleton")
public class DataStore implements DisposableBean {

    /** The Constant LOGGER. */
    private static final Logger logger = LoggerFactory.getLogger(DataStore.class);
    /** The datasources manager. */
    private final DataSourcesManager datasourcesManager;

    /** The connection provider. */
    private final MultiTenantConnectionProviderImpl connectionProvider;

    /** The tenant identifier resolver. */
    private final CurrentTenantIdentifierResolverImpl tenantIdentifierResolver;
    /** The mappings. */
    private final Map<String, String> mappings = new HashMap<>();

    /** The counter for mapings changes. */
    private final AtomicInteger counter = new AtomicInteger(0);

    /** The default datasource. */
    private final DataSource dataSource;

    /**
     * The session factory. Every factory that is not closed stays in Hibernate's static
     * {@code SessionFactoryRegistry}, and through the connection provider it keeps the whole Spring
     * context reachable - so a replaced one is closed in {@link #recreate()} and the last one in
     * {@link #destroy()}.
     */
    private volatile SessionFactory sessionFactory;

    /**
     * Instantiates a new object store.
     *
     * @param dataSource the data source
     * @param datasourcesManager the datasources manager
     * @param connectionProvider the connection provider
     * @param tenantIdentifierResolver the tenant identifier resolver
     */
    @Autowired
    public DataStore(DataSource dataSource, DataSourcesManager datasourcesManager, MultiTenantConnectionProviderImpl connectionProvider,
            CurrentTenantIdentifierResolverImpl tenantIdentifierResolver) {
        this.dataSource = dataSource;
        this.datasourcesManager = datasourcesManager;
        this.connectionProvider = connectionProvider;
        this.tenantIdentifierResolver = tenantIdentifierResolver;
    }

    /**
     * Gets the datasources manager.
     *
     * @return the datasources manager
     */
    public DataSourcesManager getDatasourcesManager() {
        return datasourcesManager;
    }

    /**
     * Adds the mapping.
     *
     * @param location the location
     * @param content the content
     */
    public void addMapping(String location, String content) {
        mappings.put(location, content);
        incrementCounter();
    }

    /**
     * Increment counter.
     */
    void incrementCounter() {
        counter.incrementAndGet();
    }

    /**
     * Removes the mapping.
     *
     * @param location the location
     */
    public void removeMapping(String location) {
        mappings.remove(location);
        incrementCounter();
    }

    /**
     * Save.
     *
     * @param type the type
     * @param json the json
     * @return the identifier
     */
    public Object save(String type, String json) {
        Map<String, Object> object = JsonHelper.fromJson(json, Map.class);
        return save(type, object);
    }

    /**
     * Save.
     *
     * @param type the type
     * @param object the object
     * @return the identifier
     */
    public Object save(String type, Map<String, Object> object) {
        setAuditFieldsCreate(type, object);
        Map<String, Object> data = JsonTypeConverter.normalizeForEntity(object, type);
        try (Session session = getSessionFactory().openSession()) {
            Transaction transaction = session.beginTransaction();
            // Use merge to retain Hibernate-6 save() semantics: handles both transient and detached entities,
            // including detached associations reached via cascade. persist() is too strict and throws
            // EntityExistsException when a detached entity (e.g. an already-persisted manyToOne target) is
            // passed.
            Object merged = session.merge(type, data);
            transaction.commit();
            if (merged instanceof Map<?, ?> mergedMap) {
                return mergedMap.get("id");
            }
            return data.get("id");
        }
    }

    /**
     * Getter for Session Factory.
     *
     * @return the Session Factory
     */
    SessionFactory getSessionFactory() {
        if (sessionFactory == null) {
            recreate();
        }
        return sessionFactory;
    }

    /**
     * Initialize.
     */
    public synchronized void recreate() {

        if (sessionFactory != null && getCounter() == 0) {
            return;
        }

        Configuration configuration = new Configuration().setProperty(Environment.SHOW_SQL, "true")
                                                         .setProperty("hibernate.hbm2ddl.auto", "update")
                                                         .setProperty("hibernate.current_session_context_class",
                                                                 "org.hibernate.context.internal.ThreadLocalSessionContext");

        String dialect = detectHibernateDialect();
        if (dialect != null) {
            configuration.setProperty("hibernate.dialect", dialect);
        }

        mappings.forEach((k, v) -> addInputStreamToConfig(configuration, k, v));

        StandardServiceRegistryBuilder serviceRegistryBuilder = new StandardServiceRegistryBuilder();
        serviceRegistryBuilder.applySetting(Environment.JAKARTA_JTA_DATASOURCE, getDataSource());
        serviceRegistryBuilder.applySetting(Environment.MULTI_TENANT_CONNECTION_PROVIDER, getConnectionProvider());
        serviceRegistryBuilder.applySetting(Environment.MULTI_TENANT_IDENTIFIER_RESOLVER, getTenantIdentifierResolver());
        serviceRegistryBuilder.applySettings(configuration.getProperties());

        StandardServiceRegistry serviceRegistry = serviceRegistryBuilder.build();

        SessionFactory previous = sessionFactory;
        sessionFactory = configuration.buildSessionFactory(serviceRegistry);
        // closed after the swap, as JavaEntityManager does: no caller keeps a session open across a
        // synchronization pass
        close(previous, "replaced");

        logger.info("Processed {} changes in mappings", getCounter());

        resetCounter();
    }

    /**
     * Closes the session factory on shutdown.
     */
    @Override
    public synchronized void destroy() {
        close(sessionFactory, "current");
        sessionFactory = null;
    }

    private static void close(SessionFactory factory, String role) {
        if (factory == null) {
            return;
        }
        try {
            factory.close();
        } catch (RuntimeException ex) {
            logger.warn("Failed to close the {} session factory", role, ex);
        }
    }

    /**
     * Gets the counter.
     *
     * @return the counter
     */
    int getCounter() {
        return counter.get();
    }

    /**
     * Reset counter.
     */
    void resetCounter() {
        counter.set(0);
    }

    /**
     * Gets the data source.
     *
     * @return the data source
     */
    public DataSource getDataSource() {
        return dataSource;
    }

    private String detectHibernateDialect() {
        try (Connection connection = datasourcesManager.getDefaultDataSource()
                                                       .getConnection()) {
            String productName = connection.getMetaData()
                                           .getDatabaseProductName();
            if (productName == null) {
                return null;
            }
            String name = productName.toLowerCase();
            if (name.contains("h2")) {
                return "org.hibernate.dialect.H2Dialect";
            }
            if (name.contains("postgres")) {
                return "org.hibernate.dialect.PostgreSQLDialect";
            }
            if (name.contains("mariadb")) {
                return "org.hibernate.dialect.MariaDBDialect";
            }
            if (name.contains("mysql")) {
                return "org.hibernate.dialect.MySQLDialect";
            }
            if (name.contains("microsoft sql server") || name.contains("mssql")) {
                return "org.hibernate.dialect.SQLServerDialect";
            }
            if (name.contains("hdb") || name.contains("hana")) {
                return "org.hibernate.dialect.HANADialect";
            }
            if (name.contains("snowflake")) {
                return null;
            }
            return null;
        } catch (SQLException e) {
            logger.warn("Could not detect Hibernate dialect from datasource metadata", e);
            return null;
        }
    }

    /**
     * Gets the connection provider.
     *
     * @return the connection provider
     */
    public MultiTenantConnectionProviderImpl getConnectionProvider() {
        return connectionProvider;
    }

    /**
     * Gets the tenant identifier resolver.
     *
     * @return the tenant identifier resolver
     */
    public CurrentTenantIdentifierResolverImpl getTenantIdentifierResolver() {
        return tenantIdentifierResolver;
    }

    /**
     * Adds the input stream to config.
     *
     * @param configuration the configuration
     * @param location the location
     * @param value the value
     */
    private void addInputStreamToConfig(Configuration configuration, String location, String value) {
        String entityDescriptor;
        try {
            EntityParser parser = new EntityParser();
            EntityMetadata metadata = parser.parse(location, value);
            HbmXmlDescriptor hbm = EntityToHbmMapper.map(metadata);
            entityDescriptor = hbm.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        logger.info("Adding entity descriptor:\n{}", entityDescriptor);
        try (InputStream inputStream = IOUtils.toInputStream(entityDescriptor, StandardCharsets.UTF_8)) {
            configuration.addInputStream(inputStream);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to add input stream to configuration for [" + location + "]: [" + value + "]", ex);
        }
    }

    /**
     * Save or update.
     *
     * @param type the type
     * @param json the json
     */
    public void upsert(String type, String json) {
        Map object = JsonHelper.fromJson(json, Map.class);
        upsert(type, object);
    }

    /**
     * Save or update.
     *
     * @param type the type
     * @param object the object
     */
    public void upsert(String type, Map object) {
        setAuditFieldsUpdate(type, object);
        Map<String, Object> data = JsonTypeConverter.normalizeForEntity(object, type);
        try (Session session = getSessionFactory().openSession()) {
            Transaction transaction = session.beginTransaction();
            keepCreateAudit(session, type, data);
            session.merge(type, data);
            transaction.commit();
        }
    }

    /**
     * Update.
     *
     * @param type the type
     * @param json the json
     */
    public void update(String type, String json) {
        Map object = JsonHelper.fromJson(json, Map.class);
        update(type, object);
    }

    /**
     * Update.
     *
     * @param type the type
     * @param object the object
     */
    public void update(String type, Map object) {
        setAuditFieldsUpdate(type, object);
        Map<String, Object> data = JsonTypeConverter.normalizeForEntity(object, type);
        try (Session session = getSessionFactory().openSession()) {
            Transaction transaction = session.beginTransaction();
            keepCreateAudit(session, type, data);
            session.merge(type, data);
            transaction.commit();
        }
    }

    /**
     * Delete.
     *
     * @param type the type
     * @param id the id
     */
    public void delete(String type, Serializable id) {
        try (Session session = getSessionFactory().openSession()) {
            Transaction transaction = session.beginTransaction();
            Object object = get(type, id);
            session.remove(object);
            transaction.commit();
        }
    }

    /**
     * Gets the.
     *
     * @param type the type
     * @param id the id
     * @return the map
     */
    public Map get(String type, Serializable id) {
        try (Session session = getSessionFactory().openSession()) {
            return (Map) session.get(type, id);
        }
    }

    /**
     * Contains.
     *
     * @param type the type
     * @param json the json
     * @return true, if successful
     */
    public boolean contains(String type, String json) {
        try (Session session = getSessionFactory().openSession()) {
            Map object = JsonHelper.fromJson(json, Map.class);
            return session.contains(type, object);
        }
    }

    /**
     * List.
     *
     * @param type the type
     * @return the list
     */
    public List<Map> list(String type) {
        try (Session session = getSessionFactory().openSession()) {

            Query<Map> query = session.createQuery("from " + type + " c", Map.class);
            return query.getResultList();
        }
    }

    /**
     * Count.
     *
     * @param type the type
     * @return the count
     */
    public long count(String type) {
        try (Session session = getSessionFactory().openSession()) {
            Query<Map> query = session.createQuery("from " + type + " c", Map.class);
            return query.getResultCount();
        }
    }

    /**
     * List with filter.
     *
     * @param type the type
     * @param options the options
     * @return the list
     */
    public List<Map> list(String type, DynamicQueryFilter.QueryOptions options) {
        try (Session session = getSessionFactory().openSession()) {
            List<Map> matchingItems = DynamicQueryFilter.list(session, type, options);
            return matchingItems;
        }
    }

    /**
     * List with filter.
     *
     * @param type the type
     * @param options the options
     * @return the list
     */
    public List<Map> list(String type, String options) {
        if (options != null) {
            DynamicQueryFilter.QueryOptions queryOptions = JsonHelper.fromJson(options, DynamicQueryFilter.QueryOptions.class);
            return list(type, queryOptions);
        }
        return list(type);
    }

    /**
     * Count with filter.
     *
     * @param type the type
     * @param options the options
     * @return the count
     */
    public long count(String type, DynamicQueryFilter.QueryOptions options) {
        try (Session session = getSessionFactory().openSession()) {
            long count = DynamicQueryFilter.count(session, type, options);
            return count;
        }
    }

    /**
     * Count with filter.
     *
     * @param type the type
     * @param options the options
     * @return the count
     */
    public long count(String type, String options) {
        if (options != null) {
            DynamicQueryFilter.QueryOptions queryOptions = JsonHelper.fromJson(options, DynamicQueryFilter.QueryOptions.class);
            return count(type, queryOptions);
        }
        return count(type);
    }

    /**
     * Find by example.
     *
     * @param type the type
     * @param json the json
     * @param limit the limit
     * @param offset the offset
     * @return the list
     */
    public List<Map> findByExample(String type, String json, int limit, int offset) {
        Map object = JsonHelper.fromJson(json, Map.class);
        List result = DynamicCriteriaFinder.findByExampleDynamic(getSessionFactory(), type, object, limit, offset);
        return result;
    }

    /**
     * Query with indexed parameters.
     *
     * @param query the query
     * @param parameters the query parameters
     * @param limit the limit
     * @param offset the offset
     * @return the list
     * @throws SQLException the SQL exception
     */
    public List<Map> query(String query, Optional<JsonElement> parameters, int limit, int offset) throws SQLException {
        try (Session session = getSessionFactory().openSession()) {
            Query<Map> queryObject = session.createQuery(query, Map.class);
            if (parameters != null && parameters.isPresent()) {
                ParametersSetter.setIndexedParameters(parameters.get(), new ParameterizedByIndexQuery(queryObject));
            }
            if (limit > 0) {
                queryObject.setMaxResults(limit);
            }
            if (offset >= 0) {
                queryObject.setFirstResult(offset);
            }
            return queryObject.getResultList();
        }
    }

    /**
     * Query with named parameters.
     *
     * @param query the query
     * @param parameters the query parameters
     * @param limit the limit
     * @param offset the offset
     * @return the list
     * @throws SQLException the SQL exception
     */
    public List<Map> queryNamed(String query, Optional<JsonElement> parameters, int limit, int offset) throws SQLException {
        try (Session session = getSessionFactory().openSession()) {
            Query<Map> queryObject = session.createQuery(query, Map.class);
            if (parameters != null && parameters.isPresent()) {
                ParametersSetter.setNamedParameters(parameters.get(), new ParameterizedByNameQuery(queryObject));
            }
            if (limit > 0) {
                queryObject.setMaxResults(limit);
            }
            if (offset >= 0) {
                queryObject.setFirstResult(offset);
            }
            return queryObject.getResultList();
        }
    }

    /**
     * Query native with indexed parameters.
     *
     * @param query the query
     * @param parameters the parameters
     * @param limit the limit
     * @param offset the offset
     * @return the list
     * @throws SQLException the SQL exception
     */
    public List<Map> queryNative(String query, Optional<JsonElement> parameters, int limit, int offset) throws SQLException {
        try (Session session = getSessionFactory().openSession()) {
            NativeQuery<Map> nativeQuery = session.createNativeQuery(query, Map.class);
            if (parameters != null && parameters.isPresent()) {
                ParametersSetter.setIndexedParameters(parameters.get(), new ParameterizedByIndexQuery(nativeQuery));
            }
            if (limit > 0) {
                nativeQuery.setMaxResults(limit);
            }
            if (offset >= 0) {
                nativeQuery.setFirstResult(offset);
            }
            return nativeQuery.list();
        }
    }

    /**
     * Query native with named parameters.
     *
     * @param query the query
     * @param parameters the parameters
     * @param limit the limit
     * @param offset the offset
     * @return the list
     * @throws SQLException the SQL exception
     */
    public List<Map> queryNativeNamed(String query, Optional<JsonElement> parameters, int limit, int offset) throws SQLException {
        try (Session session = getSessionFactory().openSession()) {
            NativeQuery<Map> nativeQuery = session.createNativeQuery(query, Map.class);
            if (parameters != null && parameters.isPresent()) {
                ParametersSetter.setNamedParameters(parameters.get(), new ParameterizedByNameQuery(nativeQuery));
            }
            if (limit > 0) {
                nativeQuery.setMaxResults(limit);
            }
            if (offset >= 0) {
                nativeQuery.setFirstResult(offset);
            }
            return nativeQuery.list();
        }
    }

    private static void setAuditFieldsCreate(String entityName, Map data) {
        EntityMetadata metadata = EntityParser.ENTITIES.get(entityName);

        if (metadata == null) {
            return;
        }

        for (EntityFieldMetadata field : metadata.getFields()) {
            if (field.isCreatedAt()) {
                String propertyName = field.getPropertyName();
                data.put(propertyName, Timestamp.from(Instant.now()));
            } else if (field.isCreatedBy()) {
                String propertyName = field.getPropertyName();
                data.put(propertyName, UserFacade.getName());
            }
        }
    }

    /**
     * Puts the stored creation stamp back on a row about to be merged: the store is the only writer of
     * the {@code @CreatedAt} / {@code @CreatedBy} properties, so neither a payload that omits them nor
     * one that sends other values reaches the row. A row that does not exist yet is inserted by the
     * merge, so it is stamped as a create.
     */
    private static void keepCreateAudit(Session session, String entityName, Map<String, Object> data) {
        EntityMetadata metadata = EntityParser.ENTITIES.get(entityName);
        if (metadata == null) {
            return;
        }
        List<String> stamps = metadata.getFields()
                                      .stream()
                                      .filter(field -> field.isCreatedAt() || field.isCreatedBy())
                                      .map(EntityFieldMetadata::getPropertyName)
                                      .toList();
        if (stamps.isEmpty()) {
            return;
        }
        Object id = metadata.getFields()
                            .stream()
                            .filter(EntityFieldMetadata::isIdentifier)
                            .findFirst()
                            .map(field -> data.get(field.getPropertyName()))
                            .orElse(null);
        Map<?, ?> stored = id == null ? null : (Map<?, ?>) session.find(entityName, id);
        if (stored == null) {
            setAuditFieldsCreate(entityName, data);
            return;
        }
        for (String stamp : stamps) {
            data.put(stamp, stored.get(stamp));
        }
    }

    private static void setAuditFieldsUpdate(String entityName, Map data) {
        EntityMetadata metadata = EntityParser.ENTITIES.get(entityName);

        if (metadata == null) {
            return;
        }

        for (EntityFieldMetadata field : metadata.getFields()) {
            if (field.isUpdatedAt()) {
                String propertyName = field.getPropertyName();
                data.put(propertyName, Timestamp.from(Instant.now()));
            } else if (field.isUpdatedBy()) {
                String propertyName = field.getPropertyName();
                data.put(propertyName, UserFacade.getName());
            }
        }
    }

}
