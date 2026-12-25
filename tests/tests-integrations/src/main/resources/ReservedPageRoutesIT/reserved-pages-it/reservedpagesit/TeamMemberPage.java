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
package reservedpagesit;

import org.eclipse.dirigible.sdk.component.Component;
import org.eclipse.dirigible.sdk.pages.PageHandler;
import org.eclipse.dirigible.sdk.pages.PageRequest;
import org.eclipse.dirigible.sdk.pages.PageResult;

/** A page under a reserved path, reached through a route variable. */
@Component
public class TeamMemberPage implements PageHandler {

    @Override
    public String path() {
        return "/team/{member}";
    }

    @Override
    public PageResult render(PageRequest request) {
        return PageResult.view("pages/team.ssr.html");
    }
}
