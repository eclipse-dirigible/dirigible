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

import java.math.BigDecimal;
import java.time.Instant;

/** A product of the demo shop, read by the pages through its record accessors. */
public record Product(String slug, String name, String summary, String descriptionHtml, BigDecimal price, String currency, int stock,
        Instant updated) {
}
