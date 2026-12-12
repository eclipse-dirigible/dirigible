/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.nativeapps.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.cloud.gateway.server.mvc.filter.FormFilter;

/**
 * The gateway's form filter is registered on the native app proxy's path, not on every path
 * (#9313).
 */
class NativeAppProxyRouterConfigTest {

    @Test
    void theGatewayFormFilterIsRegisteredOnTheProxyPathOnly() {
        FormFilter formFilter = new FormFilter();
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("formFilter", formFilter);

        FilterRegistrationBean<FormFilter> registration =
                new NativeAppProxyRouterConfig().nativeAppProxyFormFilter(beans.getBeanProvider(FormFilter.class));

        assertSame(formFilter, registration.getFilter());
        assertEquals(List.of("/services/native-apps-proxy/v1/*"), List.copyOf(registration.getUrlPatterns()));
        assertEquals(formFilter.getOrder(), registration.getOrder());
    }

    @Test
    void withoutTheGatewayFormFilterTheRegistrationIsDisabled() {
        FilterRegistrationBean<FormFilter> registration = new NativeAppProxyRouterConfig().nativeAppProxyFormFilter(
                new StaticListableBeanFactory().getBeanProvider(FormFilter.class));

        assertFalse(registration.isEnabled());
    }
}
