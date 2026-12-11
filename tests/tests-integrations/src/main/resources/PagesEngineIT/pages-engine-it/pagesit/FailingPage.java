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

import java.util.List;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;
import org.eclipse.dirigible.sdk.pages.SitemapContributor;
import org.eclipse.dirigible.sdk.pages.SitemapEntry;

/** A page whose handler fails with a detail no visitor must ever read. */
@Component
public class FailingPage implements PageHandler, SitemapContributor {

    @Override
    public String path() {
        return "/down";
    }

    @Override
    public PageResult render(PageRequest request) {
        throw new IllegalStateException("the catalogue is down: internal-detail-not-for-visitors");
    }

    /** Not a page for a search engine, so it is kept out of the sitemap. */
    @Override
    public List<SitemapEntry> sitemapEntries() {
        return List.of();
    }
}
