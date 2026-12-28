/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.data.management.endpoint;

import org.eclipse.dirigible.components.data.sources.domain.DataSource;

/** {@link AbstractSqlEndpointsTest} on H2. */
class SqlEndpointsH2Test extends AbstractSqlEndpointsTest {

    @Override
    DataSource dataSource() {
        return new DataSource("/test/SqlEndpointsH2.datasource", "SqlEndpointsH2", "", "org.h2.Driver",
                "jdbc:h2:mem:sqlendpoints;DB_CLOSE_DELAY=-1", "sa", "");
    }

    @Override
    String changeInDisguise() {
        return "EXECUTE IMMEDIATE 'UPDATE \"PROBE\" SET \"AMOUNT\" = 99'";
    }
}
