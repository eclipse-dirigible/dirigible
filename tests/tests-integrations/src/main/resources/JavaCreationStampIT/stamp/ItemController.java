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

import org.eclipse.dirigible.sdk.http.Body;
import org.eclipse.dirigible.sdk.http.Controller;
import org.eclipse.dirigible.sdk.http.Get;
import org.eclipse.dirigible.sdk.http.PathParam;
import org.eclipse.dirigible.sdk.http.Post;
import org.eclipse.dirigible.sdk.http.Put;

/** The plain create / update(entity) / read shape a hand-written controller has. */
@Controller
public class ItemController {

    private final ItemRepository items;

    public ItemController(ItemRepository items) {
        this.items = items;
    }

    @Post
    public Item create(@Body Item item) {
        return items.save(item);
    }

    @Put("/{id}")
    public Item update(@PathParam("id") Integer id, @Body Item item) {
        item.Id = id;
        return items.update(item);
    }

    @Get("/{id}")
    public Item get(@PathParam("id") Integer id) {
        return items.findById(id);
    }
}
