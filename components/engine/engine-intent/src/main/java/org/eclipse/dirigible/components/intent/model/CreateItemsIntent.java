/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An entity's {@code createItems:} block (issue #9194): a plain create of the entity - the New
 * form, or a {@code POST} over REST - that names a source document through the to-one relation
 * {@link #via} copies that document's lines in the same create, the way a {@code generates:}
 * create-from does with its {@code items:} mirror block. {@link #from}, {@link #to}, {@link #map}
 * and {@link #defaults} are that block's own vocabulary ({@link GeneratesItemsIntent}); the source
 * document is not named, it is the target of {@link #via} - in another model when that relation is
 * cross-model.
 *
 * <p>
 * The copy is the create controllers' alone: a record created by the application itself (a
 * {@code generates:} run, an import, a duplicate) is written through the repository and copies
 * nothing here, so a create-from carrying its own {@code items:} never copies twice.
 */
public class CreateItemsIntent {

    /** The to-one relation of this entity that names the source document. */
    private String via;

    /** The source item entity: the child of the document {@link #via} points at. */
    private String from;

    /** The target item entity: the composition child of this entity. */
    private String to;

    /** Target item property -> source item property. */
    private Map<String, String> map = new LinkedHashMap<>();

    /** Target item property -> {@code now} or a literal value. */
    private Map<String, String> defaults = new LinkedHashMap<>();

    public String getVia() {
        return via;
    }

    public void setVia(String via) {
        this.via = via;
    }

    public String getFrom() {
        return from;
    }

    public void setFrom(String from) {
        this.from = from;
    }

    public String getTo() {
        return to;
    }

    public void setTo(String to) {
        this.to = to;
    }

    public Map<String, String> getMap() {
        return map;
    }

    public void setMap(Map<String, String> map) {
        this.map = map == null ? new LinkedHashMap<>() : map;
    }

    public Map<String, String> getDefaults() {
        return defaults;
    }

    public void setDefaults(Map<String, String> defaults) {
        this.defaults = defaults == null ? new LinkedHashMap<>() : defaults;
    }
}
