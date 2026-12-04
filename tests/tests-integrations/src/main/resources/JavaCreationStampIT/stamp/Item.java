/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package stamp;

import java.time.Instant;

import org.eclipse.dirigible.sdk.db.Column;
import org.eclipse.dirigible.sdk.db.CreatedAt;
import org.eclipse.dirigible.sdk.db.CreatedBy;
import org.eclipse.dirigible.sdk.db.Entity;
import org.eclipse.dirigible.sdk.db.GeneratedValue;
import org.eclipse.dirigible.sdk.db.GenerationType;
import org.eclipse.dirigible.sdk.db.Id;
import org.eclipse.dirigible.sdk.db.Table;
import org.eclipse.dirigible.sdk.db.UpdatedAt;
import org.eclipse.dirigible.sdk.db.UpdatedBy;

/** An entity carrying all four audit properties. */
@Entity
@Table(name = "STAMP_ITEM")
public class Item {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "ITEM_ID")
    public Integer Id;

    @Column(name = "ITEM_NAME")
    public String Name;

    @CreatedAt
    @Column(name = "ITEM_CREATED_AT")
    public Instant CreatedAt;

    @CreatedBy
    @Column(name = "ITEM_CREATED_BY", length = 128)
    public String CreatedBy;

    @UpdatedAt
    @Column(name = "ITEM_UPDATED_AT")
    public Instant UpdatedAt;

    @UpdatedBy
    @Column(name = "ITEM_UPDATED_BY", length = 128)
    public String UpdatedBy;
}
