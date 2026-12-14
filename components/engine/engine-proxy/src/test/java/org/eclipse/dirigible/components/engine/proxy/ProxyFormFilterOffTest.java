/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.cloud.gateway.server.mvc.filter.FormFilter;
import org.springframework.context.ApplicationContext;

/**
 * With the gateway's form filter switched off there is no filter to keep on the proxy path (#9313):
 * the application starts all the same, and registers none.
 */
@SpringBootTest(classes = ProxyFormFilterTest.App.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.cloud.gateway.server.webmvc.form-filter.enabled=false")
class ProxyFormFilterOffTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void noFormFilterIsRegistered() {
        assertNull(context.getBeanProvider(FormFilter.class)
                          .getIfAvailable());
        assertFalse(context.getBean("proxyFormFilter", FilterRegistrationBean.class)
                           .isEnabled());
    }
}
