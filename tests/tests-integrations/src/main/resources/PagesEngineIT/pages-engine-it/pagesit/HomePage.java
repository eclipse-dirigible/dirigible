/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors
 * SPDX-License-Identifier: EPL-2.0
 */
package pagesit;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;

/** The home page: the same for every visitor, so a shared cache may keep it for a minute. */
@Component
public class HomePage implements PageHandler {

    private final Catalog catalog;

    public HomePage(Catalog catalog) {
        this.catalog = catalog;
    }

    @Override
    public String path() {
        return "/";
    }

    @Override
    public PageResult render(PageRequest request) {
        return PageResult.view("pages/home.ssr.html")
                         .with("featured", catalog.all()
                                                  .subList(0, 2))
                         .cacheControl("public, max-age=60");
    }
}
