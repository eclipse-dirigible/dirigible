/*
 * Copyright (c) 2010-2026 Eclipse Dirigible contributors
 *
 * All rights reserved. This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v2.0 which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-FileCopyrightText: Eclipse Dirigible contributors SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.dirigible.components.intent.generator;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.dirigible.components.intent.model.CreateItemsIntent;
import org.eclipse.dirigible.components.intent.model.EntityIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesIntent;
import org.eclipse.dirigible.components.intent.model.GeneratesItemsIntent;
import org.eclipse.dirigible.components.intent.model.IntentModel;
import org.eclipse.dirigible.components.intent.model.RelationIntent;

/**
 * An entity's {@code createItems:} block (issue #9194) as the create-from it is: the lines of the
 * document its {@code via} relation names, copied by the same {@code items:} mirror a
 * {@code generates:} declares. The block is turned into that create-from here, once, so the glue
 * generator resolves it - a cross-model source through {@code fromUses} included - exactly as it
 * resolves an authored one, and the {@code .model} names the handler only when one is generated.
 */
public final class CreateItemsSupport {

    private CreateItemsSupport() {}

    /**
     * The class the entity's create controllers hand their save to.
     *
     * @param entity the entity declaring {@code createItems:}
     * @return the simple name of the generated handler, in the model's events package
     */
    public static String handlerName(EntityIntent entity) {
        return IntentNaming.pascalIdentifier(entity.getName()) + "CreateItems";
    }

    /**
     * The to-one relation the block's {@code via} names.
     *
     * @param entity the entity declaring {@code createItems:}
     * @return the relation, or {@code null} when the entity declares no such to-one
     */
    public static RelationIntent viaRelation(EntityIntent entity) {
        CreateItemsIntent declared = entity.getCreateItems();
        if (declared == null || declared.getVia() == null || entity.getRelations() == null) {
            return null;
        }
        for (RelationIntent relation : entity.getRelations()) {
            if (declared.getVia()
                        .equals(relation.getName())
                    && ("manyToOne".equals(relation.getKind()) || "oneToOne".equals(relation.getKind()))) {
                return relation;
            }
        }
        return null;
    }

    /**
     * The create-from an entity's block stands for: from the document {@code via} points at - in the
     * model that relation names - to the entity, with the block as its {@code items:}.
     *
     * @param entity the entity declaring {@code createItems:}
     * @return the create-from, or {@code null} when the entity declares no resolvable block
     */
    public static GeneratesIntent asGenerates(EntityIntent entity) {
        RelationIntent via = viaRelation(entity);
        if (via == null) {
            return null;
        }
        CreateItemsIntent declared = entity.getCreateItems();
        GeneratesItemsIntent items = new GeneratesItemsIntent();
        items.setFrom(declared.getFrom());
        items.setTo(declared.getTo());
        items.setMap(declared.getMap());
        items.setDefaults(declared.getDefaults());
        GeneratesIntent generates = new GeneratesIntent();
        generates.setName(handlerName(entity));
        generates.setFrom(via.getTo());
        if (via.isCrossModel()) {
            generates.setFromUses(via.getModel());
        }
        generates.setTo(entity.getName());
        generates.setForEntity(entity.getName());
        generates.setItems(items);
        return generates;
    }

    /**
     * The create-froms of every {@code createItems:} block of the model.
     *
     * @param model the intent model
     * @return the create-froms, in entity order
     */
    public static List<GeneratesIntent> declared(IntentModel model) {
        List<GeneratesIntent> out = new ArrayList<>();
        for (EntityIntent entity : model.getEntities()) {
            GeneratesIntent generates = asGenerates(entity);
            if (generates != null) {
                out.add(generates);
            }
        }
        return out;
    }

    /**
     * Whether this pass generates the entity's handler. A block whose source model is not there yet in
     * a bootstrap pass is left out, as an authored create-from is - and so must the handler's name in
     * the entity's {@code .model} be.
     *
     * @param entity the entity
     * @param model the intent model
     * @param context the generation context
     * @return {@code true} when the entity's controllers may name the handler
     */
    public static boolean isGenerated(EntityIntent entity, IntentModel model, IntentGenerationContext context) {
        GeneratesIntent generates = asGenerates(entity);
        return generates != null && !GeneratesBootstrap.skipped(generates, model, context);
    }
}
