/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.base.endpoint;

import java.io.IOException;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.eclipse.dirigible.components.base.context.ContextException;
import org.eclipse.dirigible.components.base.context.ThreadContextFacade;
import org.eclipse.dirigible.components.base.context.ThreadLanguage;
import org.springframework.stereotype.Component;

/**
 * The HTTP Context Filter.
 */
@Component
public class HttpContextFilter implements Filter {

    /**
     * Do filter.
     *
     * @param request the request
     * @param response the response
     * @param chain the chain
     * @throws IOException Signals that an I/O exception has occurred.
     * @throws ServletException the servlet exception
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        // A request never starts in a language bound before it, and a language it binds to its pooled
        // worker thread (User.setLanguage) ends with it, cleared or not (#9043). Cleared, not restored:
        // a language the thread arrived with leaked from work this filter does not wrap, and restoring
        // it would hand it to every later request on the thread (#9375). The filter runs on REQUEST
        // dispatches only, so it never wraps another request whose binding it would have to keep.
        ThreadLanguage.clear();
        try {
            ThreadContextFacade.setUp();
            try {
                ThreadContextFacade.set(HttpServletRequest.class.getCanonicalName(), request);
                ThreadContextFacade.set(HttpServletResponse.class.getCanonicalName(), response);

                chain.doFilter(request, response);
            } finally {
                ThreadContextFacade.tearDown();
            }
        } catch (ContextException e) {
            throw new ServletException(e);
        } finally {
            ThreadLanguage.clear();
        }
    }

}
