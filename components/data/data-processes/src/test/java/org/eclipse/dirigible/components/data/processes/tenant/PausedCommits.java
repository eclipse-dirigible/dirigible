/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.processes.tenant;

import java.util.UUID;

import org.h2.jdbcx.JdbcDataSource;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import jakarta.persistence.EntityManagerFactory;

/**
 * One entity's table on a real H2 behind a real Hibernate, whose transactions a test can stop right
 * before they commit. Hibernate writes a changed row at the commit, so a transaction stopped there
 * has read the row and not written it yet - the moment another writer's change can be lost.
 */
public final class PausedCommits implements AutoCloseable {

    private final LocalContainerEntityManagerFactoryBean factoryBean = new LocalContainerEntityManagerFactoryBean();
    private final ThreadLocal<Runnable> beforeCommit = new ThreadLocal<>();
    private final EntityManagerFactory entityManagerFactory;
    private final PlatformTransactionManager transactionManager;

    /**
     * Creates the entity's table in a database of its own.
     *
     * @param entity the entity
     */
    public PausedCommits(Class<?> entity) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        HibernateJpaVendorAdapter vendorAdapter = new HibernateJpaVendorAdapter();
        vendorAdapter.setGenerateDdl(true);
        factoryBean.setDataSource(dataSource);
        factoryBean.setJpaVendorAdapter(vendorAdapter);
        factoryBean.setPackagesToScan(entity.getPackageName());
        factoryBean.afterPropertiesSet();
        entityManagerFactory = factoryBean.getObject();
        transactionManager = new JpaTransactionManager(entityManagerFactory) {

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
                Runnable action = beforeCommit.get();
                if (action != null) {
                    beforeCommit.remove();
                    action.run();
                }
                super.doCommit(status);
            }
        };
    }

    /**
     * The entity's repository.
     *
     * @param <R> its type
     * @param type its type
     * @return the repository
     */
    public <R> R repository(Class<R> type) {
        return new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(entityManagerFactory)).getRepository(type);
    }

    /**
     * The transaction manager to give to the service under test.
     *
     * @return the transaction manager
     */
    public PlatformTransactionManager transactionManager() {
        return transactionManager;
    }

    /**
     * Runs an action when the current thread's next transaction is about to commit.
     *
     * @param action the action
     */
    public void beforeNextCommit(Runnable action) {
        beforeCommit.set(action);
    }

    @Override
    public void close() {
        factoryBean.destroy();
    }
}
