/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.engine.pages;

import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.springframework.web.util.pattern.PathPattern;

/**
 * One page of a site: the route it answers and the application's handler behind it.
 *
 * @param project the project the page belongs to
 * @param fqn the class name of the handler
 * @param pattern the route, relative to the site
 * @param handler the handler, a bean of the application
 * @param loader the class loader of the generation the handler was loaded by
 */
record PageRoute(String project, String fqn, PathPattern pattern, PageHandler handler, ClassLoader loader) {
}
