/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.tests.base;

import org.awaitility.Awaitility;
import org.eclipse.dirigible.commons.config.Configuration;
import org.eclipse.dirigible.commons.config.DirigibleConfig;
import org.eclipse.dirigible.tests.framework.tenant.DirigibleTestTenant;
import org.eclipse.dirigible.tests.framework.util.PortUtil;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.annotation.DirtiesContext;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

// enforce spring application cleanup between test method executions
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@AutoConfigureMockMvc
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
// A method that never returns must cost its own class, not the whole CI shard (#7283): without a
// bound here the shard ran into the job's timeout-minutes, was cancelled, and left neither a
// failsafe report nor a thread dump behind. The bound is per test AND per lifecycle method (the
// Spring context start is an extension callback and is not counted); the slowest method in the
// suite measured 7.6 minutes, so 15 leaves roughly twice that. A method that needs a different
// bound declares its own @Timeout, which overrides this one - JavaLspIT, JavaDebugIT and
// SchemaTemplateForeignKeyIT each declare a tighter one.
@Timeout(value = 15, unit = TimeUnit.MINUTES)
// ... and the watchdog photographs the stall a few minutes before that bound fires, because the
// interrupt @Timeout uses cannot land on a blocking socket read or a monitor deadlock.
@ExtendWith(TestStallWatchdog.class)
public abstract class IntegrationTest {

    // set config to false if you want to disable the headless mode
    // private static final boolean headlessExecution = false;
    private static final boolean headlessExecution = Boolean.parseBoolean(System.getProperty("selenide.headless", Boolean.TRUE.toString()));

    @Autowired
    private TenantCreator tenantCreator;

    public static boolean isHeadlessExecution() {
        return headlessExecution;
    }

    @BeforeAll
    static void useRandomPortForSftp() {
        Configuration.set("DIRIGIBLE_SFTP_PORT", Integer.toString(PortUtil.getFreeRandomPort()));
    }

    /**
     * Every test runs on an installation offering the languages the platform ships catalogs for. A
     * request's {@code Accept-Language} is negotiated against the offered languages (#9376), so on the
     * shipped default ({@code en}) a test asking for Bulgarian would read English. Set before each
     * method, not once per class: a test that offers other languages sets them in its own
     * {@code @BeforeEach} or method, which runs after this one, and removes them again afterwards.
     */
    @BeforeEach
    void offerTheShippedLanguages() {
        Configuration.set(DirigibleConfig.APPLICATION_LANGUAGES.getKey(), "en,bg");
    }

    @BeforeAll
    static void useIsolatedDependenciesFolders() {
        // keep the boot-time maven dependency resolution off the developer's real ~/.dirigible
        // and ~/.m2 - both land under the dirigible folder the cleaner wipes
        Configuration.set("DIRIGIBLE_DEPENDENCIES_DIR", "target/dirigible/resolved-modules");
        Configuration.set("DIRIGIBLE_MAVEN_LOCAL_REPO", "target/dirigible/m2");
    }

    /**
     * A race on a Flowable async-executor thread must not fail whichever test happens to be inside an
     * {@code await()} (issue #7581).
     *
     * <p>
     * Awaitility catches uncaught exceptions from EVERY thread while an await runs and rethrows them on
     * the test thread, so a job the executor could not lock - which Flowable recovers from on the next
     * acquire cycle - failed an IT whose only connection to it was the clock. An assertion should fail
     * a test; a background retry should not. The whitelist is narrow on purpose: the one exception
     * type, raised from the one class that acquires jobs. Everything else still fails the test, from
     * any thread, and so does anything thrown inside an await's own condition.
     */
    @BeforeAll
    static void toleratePollingJobAcquisitionRaces() {
        Awaitility.ignoreExceptionsByDefaultMatching(IntegrationTest::isJobAcquisitionRace);
    }

    private static boolean isJobAcquisitionRace(Throwable throwable) {
        for (Throwable cause = throwable; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            // matched by NAME: the test framework does not depend on Flowable, and this is the only
            // thing it ever needs to know about it
            if (!cause.getClass()
                      .getName()
                      .endsWith("FlowableOptimisticLockingException")) {
                continue;
            }
            for (StackTraceElement frame : cause.getStackTrace()) {
                if (frame.getClassName()
                         .endsWith("ExecuteAsyncRunnable")) {
                    return true;
                }
            }
        }
        return false;
    }

    @BeforeAll
    static void cleanBeforeTestClassExecution() {
        DirigibleCleaner.deleteDirigibleFolder();
    }

    @AfterAll
    public static void reloadConfigurations() {
        Configuration.reloadConfigurations();
    }

    protected void createTenants(DirigibleTestTenant... tenants) {
        createTenants(Arrays.asList(tenants));
    }

    protected void createTenants(List<DirigibleTestTenant> tenants) {
        tenants.forEach(tenantCreator::createTenant);
    }

    /**
     * Provisions the given tenants and waits until every one of them is {@code PROVISIONED}.
     *
     * <p>
     * Creating a tenant only stores it in status {@code INITIAL}; provisioning happens in the Quartz
     * {@code TenantsProvisioningJob}, whose schedule is 15 minutes wide by default. The job is
     * therefore triggered explicitly here rather than waited for - otherwise a tenant created after the
     * job's single boot firing could never be provisioned within the timeout below, and the failure
     * would surface as a bare {@code ConditionTimeoutException} that reads like a product bug.
     */
    protected void waitForTenantsProvisioning(List<DirigibleTestTenant> tenants) {
        tenantCreator.triggerTenantsProvisioning();
        tenants.forEach(this::awaitTenantProvisioned);
    }

    /**
     * Provisions the given tenant and waits until it is {@code PROVISIONED}.
     *
     * @see #waitForTenantsProvisioning(List)
     */
    protected void waitForTenantProvisioning(DirigibleTestTenant tenant) {
        waitForTenantsProvisioning(List.of(tenant));
    }

    private void awaitTenantProvisioned(DirigibleTestTenant tenant) {
        Awaitility.await()
                  .pollInterval(3, TimeUnit.SECONDS)
                  .atMost(35, TimeUnit.SECONDS)
                  .until(() -> tenantCreator.isTenantProvisioned(tenant));
    }

}
