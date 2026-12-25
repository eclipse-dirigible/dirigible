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
package publicsitetenant;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.core.Tenant;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;

/** A page the project's access constraint reserves for a role: no page of the public site, on any host. */
@Component
public class StaffPage implements PageHandler {

    @Override
    public String path() {
        return "/staff";
    }

    @Override
    public PageResult render(PageRequest request) {
        return PageResult.view("pages/tenant.ssr.html")
                         .with("tenant", Tenant.getId());
    }
}
